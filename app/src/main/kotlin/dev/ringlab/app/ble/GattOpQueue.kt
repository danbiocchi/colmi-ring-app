package dev.ringlab.app.ble

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** A GATT operation that could not be started, timed out, or was cut off by a disconnect. */
class GattOpException(message: String, val timedOut: Boolean = false) : Exception(message)

/**
 * Strict serial queue for GATT operations. No Android classes: unit-tested on the JVM.
 *
 * Android's BluetoothGatt silently drops an operation that is started while
 * another one is still waiting for its callback. So every read, write,
 * descriptor write, MTU request and service discovery goes through [run]:
 * it waits its turn (first come, first served), starts the operation, and
 * holds the queue until the matching callback reports through [complete], or
 * the per-operation timeout passes, or [close] is called.
 *
 * Threading: [run], [complete] and [close] must all be called on ONE thread
 * (the app uses the main thread: GATT callbacks are delivered there through
 * the Handler given to connectGatt).
 *
 * Known limit: Android callbacks carry no token, so a callback that arrives
 * AFTER its operation timed out can be taken for the answer to a later
 * operation with the same key (and below Android 13 BluetoothGatt stays
 * "busy" until that callback comes, refusing every later write). So a timeout
 * CLOSES the queue: the operation fails with [GattOpException.timedOut] set,
 * nothing waiting or later is started, and no later callback is accepted.
 * The owner must then drop the connection. The one exception is an operation
 * run with timeoutClosesQueue = false (the optional MTU request, whose key is
 * never used again).
 */
class GattOpQueue(private val log: (String) -> Unit = {}) {
    /** What the callback reported: the GATT status and, for reads, the value. */
    class Result(val status: Int, val value: ByteArray?)

    private class Pending(val key: String, val done: CompletableDeferred<Result>)

    private val mutex = Mutex() // kotlinx Mutex is fair: waiters get it in arrival order
    private var current: Pending? = null
    private var closedReason: String? = null

    /** Key of the operation in flight, or null. For tests and logs. */
    val currentKey: String? get() = current?.key

    /** True once [close] was called or an operation timed out: nothing runs any more. */
    val isClosed: Boolean get() = closedReason != null

    /**
     * Run one operation. [start] must kick it off and return false if Android
     * refused to start it. Returns what the callback reported.
     * Throws [GattOpException] on refusal, timeout, or when the queue is closed.
     * A timeout also closes the queue for good, unless [timeoutClosesQueue] is false.
     */
    suspend fun run(
        key: String,
        timeoutMs: Long,
        timeoutClosesQueue: Boolean = true,
        start: () -> Boolean,
    ): Result {
        closedReason?.let { throw GattOpException(it) }
        return mutex.withLock {
            closedReason?.let { throw GattOpException(it) }
            val pending = Pending(key, CompletableDeferred())
            current = pending
            try {
                if (!start()) throw GattOpException("$key: Android refused to start the operation")
                val result = withTimeoutOrNull(timeoutMs) { pending.done.await() }
                if (result == null) {
                    val message = "$key: no callback within $timeoutMs ms"
                    if (timeoutClosesQueue && closedReason == null) closedReason = message
                    throw GattOpException(message, timedOut = true)
                }
                result
            } finally {
                if (current === pending) current = null
            }
        }
    }

    /**
     * Report a callback. Returns true if it completed the operation in flight;
     * a callback nobody is waiting for is logged and ignored.
     */
    fun complete(key: String, status: Int, value: ByteArray? = null): Boolean {
        val pending = current
        if (pending == null || pending.key != key || pending.done.isCompleted) {
            log("ignored GATT callback $key (status $status): waiting for ${pending?.key ?: "nothing"}")
            return false
        }
        pending.done.complete(Result(status, value))
        return true
    }

    /** Fail the operation in flight and every waiting or later one with [reason]. */
    fun close(reason: String) {
        if (closedReason == null) closedReason = reason
        current?.done?.completeExceptionally(GattOpException(reason))
    }
}
