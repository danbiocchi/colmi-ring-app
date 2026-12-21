package dev.ringlab.app.gesture.engine

/**
 * One straight swipe, as fractions of the screen size (0.0 = left / top,
 * 1.0 = right / bottom), and its duration. Pure data: the accessibility
 * service turns it into a GestureDescription with the real pixel size.
 */
data class Stroke(
    val fromX: Float,
    val fromY: Float,
    val toX: Float,
    val toY: Float,
    val durationMs: Long,
) {
    init {
        require(fromX in 0f..1f && fromY in 0f..1f && toX in 0f..1f && toY in 0f..1f) { "stroke outside the screen" }
        require(durationMs in 1..2000) { "stroke duration $durationMs ms" }
    }

    fun reversed(): Stroke = Stroke(toX, toY, fromX, fromY, durationMs)
}

/**
 * Stroke geometry of the swipe actions. Constants, tuned
 * after a hardware test (YouTube Shorts / Reels / TikTok, an e-book app).
 *
 * The vertical feed swipe starts below the middle and ends above it, so it
 * stays clear of the status bar and the gesture-navigation bar at the bottom.
 * 150 ms is a fling: feeds snap to the next item instead of dragging.
 */
object GestureStrokes {
    const val SWIPE_MS = 150L

    /** Swipe up: the next video / the feed scrolls on. */
    val FEED_NEXT = Stroke(0.5f, 0.75f, 0.5f, 0.25f, SWIPE_MS)

    /** Swipe down: the previous video. */
    val FEED_PREVIOUS = FEED_NEXT.reversed()

    /** Swipe right to left: the next page. */
    val PAGE_NEXT = Stroke(0.85f, 0.5f, 0.15f, 0.5f, SWIPE_MS)

    /** Swipe left to right: the previous page. */
    val PAGE_PREVIOUS = PAGE_NEXT.reversed()
}
