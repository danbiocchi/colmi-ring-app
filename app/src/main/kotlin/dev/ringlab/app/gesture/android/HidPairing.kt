package dev.ringlab.app.gesture.android

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** How the OS sees the ring after bonding. */
enum class HidMap { KEYBOARD, TOUCHSCREEN, MOUSE, OTHER }

sealed interface HidPairResult {
    /** Bonded and the ring's input device is present. [map] MOUSE means fault HID_MOUSE_MAP (harmless for modes 1/5/6). */
    data class Ready(val map: HidMap, val alreadyBonded: Boolean) : HidPairResult

    /** Bonded, but no input device appeared: "enable Input device in Bluetooth settings" (HID_ABSENT). */
    data object HidAbsent : HidPairResult

    data class Failed(val why: String) : HidPairResult
}

/**
 * The one-time "Pair once" bond for `camera.phone` and Ring-only.
 * The caller makes sure the link is up, >= 2 s have passed since
 * connect, `04 02` has been sent, and sends no other request meanwhile
 * (bonding fails if the ring disconnects).
 *
 * The ring is NoInputNoOutput without MITM, so Android shows a Just Works
 * consent dialog that the user confirms. Unpairing is done in the system
 * Bluetooth settings only (removeBond is hidden API).
 */
class HidPairing(context: Context) {
    companion object {
        const val BOND_TIMEOUT_MS = 60_000L
        const val INPUT_TIMEOUT_MS = 30_000L

        fun classify(device: InputDevice): HidMap = classifySources(device.sources)

        /** The map from the OR of the sources of every ring input node (the kernel may split the ring into several). */
        fun classifySources(s: Int): HidMap {
            fun has(src: Int) = (s and src) == src
            return when {
                has(InputDevice.SOURCE_MOUSE) -> HidMap.MOUSE
                has(InputDevice.SOURCE_TOUCHSCREEN) -> HidMap.TOUCHSCREEN
                has(InputDevice.SOURCE_KEYBOARD) -> HidMap.KEYBOARD
                else -> HidMap.OTHER
            }
        }
    }

    private val app = context.applicationContext

    @SuppressLint("MissingPermission") // BLUETOOTH_CONNECT is checked first
    suspend fun pair(address: String, ringName: String?): HidPairResult {
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            return HidPairResult.Failed("no_bluetooth_permission")
        }
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return HidPairResult.Failed("no_bluetooth")
        val device = try {
            adapter.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            return HidPairResult.Failed("bad_address")
        }
        val already = device.bondState == BluetoothDevice.BOND_BONDED
        if (!already) {
            val bonded = CompletableDeferred<Boolean>()
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: Intent?) {
                    if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                    @Suppress("DEPRECATION")
                    val d: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    if (d?.address?.equals(address, ignoreCase = true) != true) return
                    when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                        BluetoothDevice.BOND_BONDED -> bonded.complete(true)
                        BluetoothDevice.BOND_NONE -> bonded.complete(false)
                    }
                }
            }
            // Bond broadcasts come from the system; they need an exported registration.
            ContextCompat.registerReceiver(
                app,
                receiver,
                IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
                ContextCompat.RECEIVER_EXPORTED,
            )
            try {
                if (!device.createBond()) {
                    if (device.bondState != BluetoothDevice.BOND_BONDED) return HidPairResult.Failed("create_bond_refused")
                } else {
                    val ok = withTimeoutOrNull(BOND_TIMEOUT_MS) { bonded.await() }
                    when (ok) {
                        null -> return HidPairResult.Failed("bond_timeout")
                        false -> return HidPairResult.Failed("bond_rejected")
                        true -> Unit
                    }
                }
            } finally {
                try {
                    app.unregisterReceiver(receiver)
                } catch (_: Exception) {
                }
            }
        }
        val input = findInputDevice(app, ringName) ?: waitForInputDevice(ringName)
        if (input == null) return HidPairResult.HidAbsent
        val union = findInputDevices(app, ringName).fold(input.sources) { acc, d -> acc or d.sources }
        return HidPairResult.Ready(classifySources(union), already)
    }

    private suspend fun waitForInputDevice(ringName: String?): InputDevice? {
        if (ringName.isNullOrBlank()) return null
        val im = app.getSystemService(InputManager::class.java) ?: return null
        val found = CompletableDeferred<InputDevice>()
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) {
                val d = im.getInputDevice(deviceId) ?: return
                if (!d.isVirtual && ringInputName(d.name, ringName)) found.complete(d)
            }

            override fun onInputDeviceRemoved(deviceId: Int) = Unit
            override fun onInputDeviceChanged(deviceId: Int) = onInputDeviceAdded(deviceId)
        }
        im.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        return try {
            findInputDevice(app, ringName) ?: withTimeoutOrNull(INPUT_TIMEOUT_MS) { found.await() }
        } finally {
            im.unregisterInputDeviceListener(listener)
        }
    }
}
