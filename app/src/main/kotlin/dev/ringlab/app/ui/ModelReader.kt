package dev.ringlab.app.ui

/**
 * How a screen model read stands. [pending]: no read has finished yet. [failed]: the newest read failed (the value
 * of an earlier read, if any, is kept). Else [value] is what was read; null = no ring is stored on this phone.
 */
data class ModelRead<out T>(val value: T?, val pending: Boolean, val failed: Boolean) {
    companion object {
        const val FAILED = "Could not read the stored data."
        const val FAILED_HINT = "Tap Refresh on the Health tab or open the screen again."
    }
}

/**
 * The read trigger of one screen (pure, main thread only): at most one read is in flight; a [request] that arrives
 * during it marks the result stale, which is then dropped and read once more. So N quick changes cost at most two
 * reads, and a queue of reads never builds up behind the science section.
 * [read] starts one read and calls back once with (value, failed). [publish] gets every result that is still current.
 */
class ModelReader<T>(
    private val read: (then: (T?, Boolean) -> Unit) -> Unit,
    private val publish: (ModelRead<T>) -> Unit,
) {
    private var running = false
    private var stale = false
    private var closed = false
    private var last: T? = null

    /** How many reads were started (for tests). */
    var reads = 0
        private set

    fun request() {
        if (closed) return
        if (running) {
            stale = true
            return
        }
        start()
    }

    /** The screen is gone: a result that still arrives is dropped and nothing is read again. */
    fun close() {
        closed = true
    }

    private fun start() {
        running = true
        stale = false
        reads++
        read { value, failed ->
            running = false
            when {
                closed -> Unit
                stale -> start()
                failed -> publish(ModelRead(last, pending = false, failed = true))
                else -> {
                    last = value
                    publish(ModelRead(value, pending = false, failed = false))
                }
            }
        }
    }
}
