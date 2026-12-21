package dev.ringlab.app.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Persistent-mode reconnect: while RingService runs, keep the
 * remembered ring connected.
 *
 * [attempt] opens the ring and returns true once the link is up (in the app it uses
 * `connectGatt(autoConnect = true)`, which waits for the ring in the background as long
 * as it takes, so with no ring in range the loop simply waits inside one attempt: no scan,
 * no polling). Then [awaitGone] suspends until the link is lost, and the loop starts over.
 * An attempt that fails quickly (Bluetooth off, a GATT error) is retried after a growing
 * pause from [retryDelaysMs].
 */
class ReconnectLoop(
    private val scope: CoroutineScope,
    private val attempt: suspend () -> Boolean,
    private val awaitGone: suspend () -> Unit,
    private val retryDelaysMs: List<Long> = listOf(5_000L, 30_000L, 120_000L, 600_000L),
    private val log: (String) -> Unit = {},
) {
    private var job: Job? = null

    /** Attempts started since the loop was created (for tests and the log). */
    var attempts: Int = 0
        private set

    val running: Boolean get() = job?.isActive == true

    /** True while the loop sits in a retry pause (coroutine delays stall in deep sleep). */
    var inBackoff: Boolean = false
        private set

    /** Start over at once with the backoff reset (Bluetooth came back on). */
    fun restart() {
        stop()
        start()
    }

    /** Screen on / user present: a loop stuck in a retry pause tries again now. */
    fun retryNowIfWaiting() {
        if (running && inBackoff) restart()
    }

    fun start() {
        if (running) return
        job = scope.launch {
            var failures = 0
            while (isActive) {
                attempts++
                val ok = try {
                    attempt()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("reconnect attempt failed: ${e.message ?: e.javaClass.simpleName}")
                    false
                }
                if (ok) {
                    failures = 0
                    awaitGone()
                } else {
                    val pause = retryDelaysMs[minOf(failures, retryDelaysMs.size - 1)]
                    failures++
                    log("ring not reached; next try in ${pause / 1000} s")
                    inBackoff = true
                    try {
                        delay(pause)
                    } finally {
                        inBackoff = false
                    }
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        inBackoff = false
    }
}
