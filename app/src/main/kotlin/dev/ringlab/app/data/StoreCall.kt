package dev.ringlab.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Runs one blocking store call on [context] (Dispatchers.IO in the app), so the calling
 * thread suspends instead of blocking while the store lock is held elsewhere (v0.9 ANR fix:
 * a sync on the main thread waited for the science pass).
 *
 * Otherwise it acts like a plain call: the call always runs to its end, its result or
 * error is always handed back, and it adds no cancellation point. An empty [context]
 * runs [block] right here (the tests with virtual time).
 */
suspend fun <T> storeCall(context: CoroutineContext, block: () -> T): T {
    if (context == EmptyCoroutineContext) return block()
    var result: Result<T>? = null
    try {
        withContext(context + NonCancellable) { result = runCatching(block) }
    } catch (e: CancellationException) {
        // Only the hop back to a cancelled caller ends here; the call itself has finished.
        if (result == null) throw e
    }
    return result!!.getOrThrow()
}

/**
 * Where the store calls of the ring conversation run (v0.9). The app uses one serial
 * queue on Dispatchers.IO, so the main thread never waits on the store lock, and the calls still
 * run one at a time in the order the main thread made them:
 * - [call] waits for one store call and returns its result (as [storeCall]);
 * - [post] hands over one write that nobody waits for (push rows, workout ticks). Its values
 *   (device id, time stamps) are taken by the caller before it posts.
 *
 * [Inline] (no scope) runs everything right where it is called, which the virtual-time tests use.
 * In queue mode an error of a posted write goes to [onError] (the write's own catch comes first).
 */
class StoreQueue(
    val context: CoroutineContext,
    private val scope: CoroutineScope? = null,
    private val onError: (Exception) -> Unit = {},
) {
    suspend fun <T> call(block: () -> T): T = storeCall(if (scope == null) EmptyCoroutineContext else context, block)

    fun post(block: () -> Unit) {
        val s = scope
        if (s == null) {
            block()
            return
        }
        s.launch(context) {
            try {
                block()
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    companion object {
        /** Every call right here, on the caller's thread (the old behaviour). */
        val Inline = StoreQueue(EmptyCoroutineContext)
    }
}
