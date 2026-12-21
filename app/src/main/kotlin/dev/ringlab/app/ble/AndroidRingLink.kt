package dev.ringlab.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import dev.ringlab.core.Protocol
import dev.ringlab.core.UnsafeOpcodeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * The GATT link to one ring, on android.bluetooth.BluetoothGatt directly.
 *
 * - ONE GATT operation at a time: everything goes through [GattOpQueue].
 * - All callbacks are handled on the main thread, and every suspend function
 *   here runs on the main thread, so no state is shared between threads.
 *   Android 8.1+ delivers them there itself (Handler given to connectGatt).
 *   Android 8.0 (API 26) is different, see [callbackHandler].
 * - A GATT operation whose callback does not come in time ends the
 *   connection ([linkBroken]): after that, callbacks can no longer be matched
 *   to operations.
 * - SAFETY: gatt.writeCharacteristic is called in exactly two places,
 *   [writeV1] and [writeV2], each right after its allowlist check.
 * - The GATT is disconnected and closed on every exit path ([close]).
 *
 * MissingPermission is suppressed because the UI only gets here after
 * BLUETOOTH_CONNECT (API 31+) was granted; a SecurityException is still
 * caught and reported as a RingError.
 */
@SuppressLint("MissingPermission")
class AndroidRingLink private constructor(
    private val context: Context,
    private val device: BluetoothDevice,
    advertisedName: String?,
    private val log: (String) -> Unit,
) : RingLink {

    companion object {
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val OP_TIMEOUT_MS = 5_000L
        const val DISCOVER_TIMEOUT_MS = 15_000L
        const val DISCONNECT_WAIT_MS = 1_500L
        const val RETRY_DELAY_MS = 1_000L
        const val GATT_ERROR_133 = 133
        const val REQUESTED_MTU = 247 // what the PC negotiated when the Python tool was proven
        const val MTU_RETRY_DELAY_MS = 300L // one more MTU request after this pause if the first failed
        private const val STATUS_LINK_ENDED = -1

        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val DEVICE_INFORMATION: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")

        private fun notFoundMessage(address: String) =
            "Could not connect to $address. Is the QRing app or another phone still connected to it? " +
                "Is it on the charger / awake? (An R09 stops advertising about 30 s after a disconnect.)"

        /**
         * Connect, discover services, read hardware + firmware, switch the
         * notifications on. Throws RingError (after closing the GATT) on any failure.
         *
         * [connectTimeoutMs]: how long to wait for the ring to accept the
         * connection. A short value is used for the "is it there right now?"
         * attempt by address when the app opens. [onConnected] is called once
         * the ring has accepted, before the services are read.
         *
         * [autoConnect] (keep-connected mode): connectGatt with
         * autoConnect = true, so Android waits for the ring in the background as long
         * as it takes. [connectTimeoutMs] is then ignored; cancel the coroutine to stop.
         */
        suspend fun open(
            context: Context,
            device: BluetoothDevice,
            advertisedName: String?,
            connectTimeoutMs: Long = CONNECT_TIMEOUT_MS,
            onConnected: (() -> Unit)? = null,
            autoConnect: Boolean = false,
            log: (String) -> Unit,
        ): AndroidRingLink = withContext(Dispatchers.Main.immediate) {
            val link = AndroidRingLink(context.applicationContext, device, advertisedName, log)
            try {
                link.connect(connectTimeoutMs, autoConnect)
                onConnected?.invoke()
                link.setup()
            } catch (t: Throwable) {
                withContext(NonCancellable) { link.close() }
                throw when (t) {
                    is CancellationException, is RingError -> t
                    is SecurityException -> RingError("Android did not allow Bluetooth access (permission missing).")
                    else -> RingError("Error talking to ${device.address}: ${t.message ?: t.javaClass.simpleName}")
                }
            }
            link
        }
    }

    override val address: String = device.address
    override var name: String? = advertisedName
        private set
    override var hardware: String? = null
        private set
    override var firmware: String? = null
        private set
    override val hasCommandWrite: Boolean get() = writeV1Char != null
    override val hasBigDataWrite: Boolean get() = writeV2Char != null
    override val notifyChars: MutableList<String> = mutableListOf()
    override var listener: RingLink.Listener? = null

    /** The MTU Android reported in its last successful onMtuChanged; null until then. */
    override var mtu: Int? = null
        private set

    private val handler = Handler(Looper.getMainLooper())

    /**
     * The Handler given to connectGatt. Null on Android 8.0 (API 26) only.
     *
     * On 8.0, BluetoothGatt.onNotify() stores the notification's bytes on the
     * shared characteristic object on a binder thread BEFORE it posts the
     * callback to the Handler. In a burst (every history reply is one) the next
     * packet overwrites the value before the main thread has read the first:
     * one packet is lost and the next seen twice, both with a valid checksum.
     * Android 8.1 moved the setValue into the posted Runnable.
     * With a null Handler, 8.0 calls us directly on the binder thread, in
     * order; we copy the value there and post the copy to the main thread
     * ourselves ([onMain]).
     */
    private val callbackHandler: Handler? = if (Build.VERSION.SDK_INT == Build.VERSION_CODES.O) null else handler

    /** Run [block] on the main thread: at once if we are on it, else posted (order is kept). */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post(block)
    }
    private val queue = GattOpQueue(log)
    private var gatt: BluetoothGatt? = null
    private var connected = false
    private var connectResult: CompletableDeferred<Int>? = null
    private var disconnectDone: CompletableDeferred<Unit>? = null
    private var writeV1Char: BluetoothGattCharacteristic? = null
    private var writeV2Char: BluetoothGattCharacteristic? = null

    // ------------------------------------------------------------ connect

    private suspend fun connect(timeoutMs: Long, autoConnect: Boolean) {
        for (attempt in 1..2) {
            val result = CompletableDeferred<Int>()
            connectResult = result
            log("connecting to $address (attempt $attempt${if (autoConnect) ", autoConnect" else ""})")
            gatt = device.connectGatt(
                context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, callbackHandler,
            ) ?: throw RingError("Android could not start a Bluetooth connection.")
            // autoConnect: Android keeps waiting for the ring by itself; no timeout of ours.
            val status = if (autoConnect) result.await() else withTimeoutOrNull(timeoutMs) { result.await() }
            connectResult = null
            if (status == BluetoothGatt.GATT_SUCCESS) {
                connected = true
                log("connected")
                return
            }
            releaseGatt()
            if (status == null) throw RingError(notFoundMessage(address))
            log("connect failed with GATT status $status")
            if (status == GATT_ERROR_133 && attempt == 1) {
                // 133 is Android's catch-all connect failure; one more try often works.
                delay(RETRY_DELAY_MS)
                continue
            }
            throw RingError(
                if (status == GATT_ERROR_133) {
                    "Could not connect to $address (Android error 133, twice). Wake the ring (put it on the " +
                        "charger), make sure no other phone or app holds it, then try again. " +
                        "Switching Bluetooth off and on can also help."
                } else {
                    "Could not connect to $address (Android GATT status $status)."
                }
            )
        }
    }

    private suspend fun setup() {
        val g = gatt ?: throw RingError("not connected")
        if (name == null) name = device.name

        // MTU 247, retried once after MTU_RETRY_DELAY_MS. Big-data
        // replies need MTU >= 185 (the ring's 2f answer to 01 decides whether DE5B is used,
        // see RingConnection.bulkOk); 16-byte commands work at any MTU. Android 14+ sends
        // 517 on the first request whatever is asked and ignores later ones; [mtu] holds
        // what was really negotiated.
        for (attempt in 1..2) {
            val ok = try {
                // A timeout here does not close the queue: the key "mtu" is used for nothing else.
                val result = queue.run("mtu", OP_TIMEOUT_MS, timeoutClosesQueue = false) { g.requestMtu(REQUESTED_MTU) }
                log("MTU request finished with status ${result.status} (MTU ${mtu ?: "?"})")
                result.status == BluetoothGatt.GATT_SUCCESS
            } catch (e: GattOpException) {
                log("MTU request failed: ${e.message}")
                if (!connected) throw RingError(DISCONNECTED_MESSAGE)
                false
            }
            if (ok || attempt == 2) break
            delay(MTU_RETRY_DELAY_MS)
        }

        val discovered = op("discover", DISCOVER_TIMEOUT_MS) { g.discoverServices() }
        if (discovered.status != BluetoothGatt.GATT_SUCCESS) {
            throw RingError("Could not read the ring's services (GATT status ${discovered.status}).")
        }
        hardware = readString(g, Protocol.CHAR_HW_REV)
        firmware = readString(g, Protocol.CHAR_FW_REV)
        log("device info: hardware=$hardware firmware=$firmware")

        writeV1Char = find(g, Protocol.CHAR_WRITE_V1)
        writeV2Char = find(g, Protocol.CHAR_WRITE_V2)
        if (writeV1Char == null) {
            // RingConnection.start() refuses this ring with the full message;
            // no notifications are switched on for it.
            log("command characteristic 6e400002 is missing")
            return
        }
        enableNotifications(g, Protocol.CHAR_NOTIFY_V1, required = true)
        enableNotifications(g, Protocol.CHAR_NOTIFY_V2, required = false)
    }

    /** The characteristic [uuid]; if several services have one, the one in [preferService] wins. */
    private fun find(g: BluetoothGatt, uuid: String, preferService: UUID? = null): BluetoothGattCharacteristic? {
        val wanted = UUID.fromString(uuid)
        val matches = g.services.mapNotNull { it.getCharacteristic(wanted) }
        if (matches.size > 1) {
            log("$uuid exists in ${matches.size} services: " + matches.joinToString(", ") { it.service.uuid.toString() })
        }
        return matches.firstOrNull { preferService != null && it.service.uuid == preferService } ?: matches.firstOrNull()
    }

    /** Run one queued operation; a failure of the queue becomes a RingError. */
    private suspend fun op(key: String, timeoutMs: Long, start: () -> Boolean): GattOpQueue.Result =
        try {
            queue.run(key, timeoutMs, start = start)
        } catch (e: GattOpException) {
            if (e.timedOut) throw linkBroken(e)
            throw RingError(if (!connected) DISCONNECTED_MESSAGE else "Bluetooth operation failed: ${e.message}")
        }

    /**
     * An operation got no callback in time. The queue has closed itself (a late
     * callback could be taken for the next operation's, and below Android 13
     * BluetoothGatt refuses every further write until it comes). So the
     * connection ends here: GATT disconnected and closed, the listener told.
     * Returns the error to throw.
     */
    private fun linkBroken(e: GattOpException): RingError {
        log("closing the connection: ${e.message}")
        val wasConnected = connected
        queue.close(DISCONNECTED_MESSAGE)
        releaseGatt()
        if (wasConnected) listener?.onDisconnected()
        return RingError(
            "The ring did not confirm a Bluetooth operation in time (${e.message}). " +
                "The connection was closed; connect again."
        )
    }

    private suspend fun readString(g: BluetoothGatt, uuid: String): String? {
        val ch = find(g, uuid, DEVICE_INFORMATION) ?: return null
        return try {
            val result = queue.run("read:$uuid", OP_TIMEOUT_MS) { g.readCharacteristic(ch) }
            if (result.status != BluetoothGatt.GATT_SUCCESS) {
                log("could not read $uuid: GATT status ${result.status}")
                null
            } else {
                // The raw bytes go to the log so a wrong-looking string can be checked against them.
                log("read $uuid: ${result.value?.size ?: 0} bytes, hex ${result.value?.let { Protocol.toHex(it) } ?: "-"}")
                DeviceInfoText.decode(result.value)
            }
        } catch (e: GattOpException) {
            log("could not read $uuid: ${e.message}")
            if (e.timedOut) throw linkBroken(e)
            if (!connected) throw RingError(DISCONNECTED_MESSAGE)
            null
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun enableNotifications(g: BluetoothGatt, uuid: String, required: Boolean) {
        val problem = run {
            val ch = find(g, uuid) ?: return@run "characteristic is missing"
            if (!g.setCharacteristicNotification(ch, true)) return@run "Android refused setCharacteristicNotification"
            val descriptor = ch.getDescriptor(CCCD) ?: return@run "it has no client configuration descriptor"
            val notify = ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
            val value = if (notify) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            val result = try {
                queue.run("descriptor:$uuid", OP_TIMEOUT_MS) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        g.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
                    } else {
                        descriptor.value = value
                        g.writeDescriptor(descriptor)
                    }
                }
            } catch (e: GattOpException) {
                if (e.timedOut) throw linkBroken(e)
                if (!connected) throw RingError(DISCONNECTED_MESSAGE)
                return@run e.message
            }
            if (result.status != BluetoothGatt.GATT_SUCCESS) return@run "GATT status ${result.status}"
            notifyChars.add(uuid)
            null
        }
        if (problem == null) {
            log("notifications on: $uuid")
        } else {
            log("notifications NOT on for $uuid: $problem")
            if (required) throw RingError("Could not switch on the ring's notifications ($problem).")
        }
    }

    // -------------------------------------------------------------- write

    override suspend fun writeCommand(packet: ByteArray) = writeV1(packet)

    override suspend fun writeBigData(data: ByteArray) = writeV2(data)

    private fun writeTypeFor(ch: BluetoothGattCharacteristic): Int =
        if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE // like the Python tool (response=False)
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }

    /** THE ONLY FUNCTION THAT WRITES TO CHAR_WRITE_V1 (6e400002). Checks the allowlist first. */
    @Suppress("DEPRECATION")
    private suspend fun writeV1(packet: ByteArray) {
        val bytes = packet.copyOf()
        if (!Protocol.isPermittedV1(bytes)) {
            throw UnsafeOpcodeException("${Protocol.toHex(bytes)} is not a permitted command; refusing to send")
        }
        val g = gatt
        val ch = writeV1Char
        if (g == null || ch == null || !connected) throw RingError(DISCONNECTED_MESSAGE)
        check(ch.uuid.toString() == Protocol.CHAR_WRITE_V1)
        val type = writeTypeFor(ch)
        // Not cancellable: a write that was started holds the queue until its callback
        // came (or OP_TIMEOUT_MS passed). If a cancelled write let go at once, the next
        // write (the live stop packet, typically) would be started while Android's
        // BluetoothGatt is still busy with this one, and be refused.
        val result = withContext(NonCancellable) {
            op("write:${Protocol.CHAR_WRITE_V1}", OP_TIMEOUT_MS) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeCharacteristic(ch, bytes, type) == BluetoothStatusCodes.SUCCESS
                } else {
                    ch.writeType = type
                    ch.value = bytes
                    g.writeCharacteristic(ch)
                }
            }
        }
        if (result.status != BluetoothGatt.GATT_SUCCESS) throw RingError("The write failed (GATT status ${result.status}).")
    }

    /** THE ONLY FUNCTION THAT WRITES TO CHAR_WRITE_V2 (de5bf72a). Checks the allowlist first. */
    @Suppress("DEPRECATION")
    private suspend fun writeV2(data: ByteArray) {
        val bytes = data.copyOf()
        if (!Protocol.isPermittedV2(bytes)) {
            throw UnsafeOpcodeException("${Protocol.toHex(bytes)} is not a permitted big-data request; refusing to send")
        }
        val g = gatt
        val ch = writeV2Char
        if (g == null || ch == null || !connected) throw RingError(DISCONNECTED_MESSAGE)
        check(ch.uuid.toString() == Protocol.CHAR_WRITE_V2)
        val type = writeTypeFor(ch)
        // Not cancellable: a write that was started holds the queue until its callback
        // came (or OP_TIMEOUT_MS passed). If a cancelled write let go at once, the next
        // write (the live stop packet, typically) would be started while Android's
        // BluetoothGatt is still busy with this one, and be refused.
        val result = withContext(NonCancellable) {
            op("write:${Protocol.CHAR_WRITE_V2}", OP_TIMEOUT_MS) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeCharacteristic(ch, bytes, type) == BluetoothStatusCodes.SUCCESS
                } else {
                    ch.writeType = type
                    ch.value = bytes
                    g.writeCharacteristic(ch)
                }
            }
        }
        if (result.status != BluetoothGatt.GATT_SUCCESS) throw RingError("The write failed (GATT status ${result.status}).")
    }

    // -------------------------------------------------------------- close

    override suspend fun close() = withContext(Dispatchers.Main.immediate + NonCancellable) {
        queue.close(DISCONNECTED_MESSAGE)
        val g = gatt
        if (g != null) {
            if (connected) {
                val done = CompletableDeferred<Unit>()
                disconnectDone = done
                try {
                    g.disconnect()
                    withTimeoutOrNull(DISCONNECT_WAIT_MS) { done.await() }
                } catch (e: Exception) {
                    // v0.14: a dead Bluetooth stack throws a RuntimeException here, not only a
                    // SecurityException; releaseGatt() (gatt.close()) must still run, or Android leaks the client slot.
                    log("disconnect failed: ${e.message}")
                }
                disconnectDone = null
            }
            releaseGatt()
            log("disconnected and closed")
        }
    }

    /** disconnect() + close() on the GATT object. Without close() Android leaks the client slot. */
    private fun releaseGatt() {
        val g = gatt ?: return
        gatt = null
        connected = false
        try {
            g.disconnect()
        } catch (e: Exception) {
            log("disconnect failed: ${e.message}")
        }
        try {
            g.close()
        } catch (e: Exception) {
            log("close failed: ${e.message}")
        }
    }

    // ----------------------------------------------------------- callbacks

    // Every callback goes through onMain: on Android 8.1+ that runs it in place
    // (we are already on the main thread); on 8.0 it posts it there.
    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = onMain {
            connectionStateChanged(g, status, newState)
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) = onMain {
            if (g === gatt) {
                log("MTU is $newMtu (status $status)")
                if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
                queue.complete("mtu", status)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = onMain {
            if (g === gatt) queue.complete("discover", status)
        }

        // API 33+: the value comes as a parameter.
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            val copy = value.copyOf()
            onMain { if (g === gatt) queue.complete("read:${ch.uuid}", status, copy) }
        }

        // Below API 33: the value sits on the characteristic object. Copy it on
        // the thread Android calls us on, before anything is posted.
        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            val copy = ch.value?.copyOf()
            onMain { if (g === gatt) queue.complete("read:${ch.uuid}", status, copy) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) = onMain {
            if (g === gatt) queue.complete("write:${ch.uuid}", status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) = onMain {
            if (g === gatt) queue.complete("descriptor:${descriptor.characteristic.uuid}", status)
        }

        // API 33+: the value comes as a parameter.
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            val copy = value.copyOf()
            onMain { if (g === gatt) listener?.onNotification(ch.uuid.toString(), copy) }
        }

        // Below API 33: the value sits on the characteristic object.
        // Android 8.1-12 set it on the Handler (main) thread right before this
        // call. Android 8.0 sets it on the binder thread; there we are called on
        // that same thread (null Handler, see callbackHandler). Either way the
        // copy is taken here, on the thread that set the value, before the next
        // notification can replace it.
        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            val copy = ch.value?.copyOf() ?: return
            onMain { if (g === gatt) listener?.onNotification(ch.uuid.toString(), copy) }
        }
    }

    private fun connectionStateChanged(g: BluetoothGatt, status: Int, newState: Int) {
        if (g !== gatt) return // a GATT we already let go of
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            connectResult?.complete(BluetoothGatt.GATT_SUCCESS)
            return
        }
        if (newState != BluetoothProfile.STATE_DISCONNECTED) return
        val connecting = connectResult
        if (connecting != null && !connecting.isCompleted) {
            connecting.complete(if (status == BluetoothGatt.GATT_SUCCESS) STATUS_LINK_ENDED else status)
            return
        }
        val wasConnected = connected
        connected = false
        queue.close(DISCONNECTED_MESSAGE)
        val closing = disconnectDone
        if (closing != null) {
            closing.complete(Unit) // close() releases the GATT
        } else {
            if (wasConnected) log("connection lost (GATT status $status)")
            releaseGatt()
        }
        listener?.onDisconnected()
    }
}
