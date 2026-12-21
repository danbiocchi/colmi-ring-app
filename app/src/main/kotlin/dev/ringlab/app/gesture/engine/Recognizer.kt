package dev.ringlab.app.gesture.engine

import dev.ringlab.app.gesture.GestureEvent
import dev.ringlab.app.gesture.GestureKind
import dev.ringlab.app.gesture.QuietHours

/**
 * Turns raw ring events (one push = one knock or one shake) into gestures.
 * Pure; time is passed in by the caller.
 *
 * - SINGLE TAP fires at once when no DOUBLE_TAP binding exists
 *   ([onTap] with doubleEnabled = false). Otherwise it is held until the
 *   double window has closed ([pendingDeadline] / [flush]).
 * - DOUBLE TAP: two taps [DOUBLE_MIN_MS]..[DOUBLE_MAX_MS] apart. The ring
 *   itself has a cooldown of about 1 s after each accepted tap, so a fast
 *   double is impossible; the window starts just below that.
 * - A second tap closer than [DOUBLE_MIN_MS] is a duplicate (the same knock
 *   seen twice) and is ignored.
 * - SHAKE is passed through.
 *
 * A held single keeps the time of its own knock, so the latency of a delayed
 * single honestly includes the wait.
 */
class Recognizer(
    private val doubleMinMs: Long = DOUBLE_MIN_MS,
    private val doubleMaxMs: Long = DOUBLE_MAX_MS,
) {
    companion object {
        const val DOUBLE_MIN_MS = 900L
        const val DOUBLE_MAX_MS = 2500L
    }

    private var pending: GestureEvent? = null

    /** When the held single tap must fire, or null when none is held. */
    fun pendingDeadline(): Long? = pending?.let { it.receivedAtMs + doubleMaxMs }

    val hasPending: Boolean get() = pending != null

    /** One knock at [atMs]. Returns the gestures that are complete now (0, 1 or 2 of them). */
    fun onTap(atMs: Long, rawHex: String, doubleEnabled: Boolean): List<GestureEvent> {
        val out = mutableListOf<GestureEvent>()
        val held = pending
        if (held != null) {
            val gap = atMs - held.receivedAtMs
            when {
                gap < doubleMinMs -> return out // duplicate of the held knock
                gap <= doubleMaxMs && doubleEnabled -> {
                    pending = null
                    out += GestureEvent(GestureKind.DOUBLE_TAP, rawHex, atMs)
                    return out
                }
                else -> {
                    // The window closed (or double was switched off): the held one was a single.
                    pending = null
                    out += held.copy(kind = GestureKind.TAP)
                }
            }
        }
        val event = GestureEvent(GestureKind.TAP, rawHex, atMs)
        if (doubleEnabled) pending = event else out += event
        return out
    }

    fun onShake(atMs: Long, rawHex: String): GestureEvent = GestureEvent(GestureKind.SHAKE, rawHex, atMs)

    /** The held single, once its window has closed at [nowMs]. */
    fun flush(nowMs: Long): List<GestureEvent> {
        val held = pending ?: return emptyList()
        if (nowMs < held.receivedAtMs + doubleMaxMs) return emptyList()
        pending = null
        return listOf(held)
    }

    /** Forget a held tap (link lost, engine off). */
    fun reset() {
        pending = null
    }
}

/**
 * The "ignore while walking" filter: a tap within [windowMs] after a
 * LiveActivity push whose step count went up is dropped. The first push only
 * sets the baseline; a lower count (the ring's midnight reset) is a new
 * baseline, not a step.
 */
class WalkingFilter(private val windowMs: Long = WINDOW_MS) {
    companion object {
        const val WINDOW_MS = 5_000L
    }

    private var lastSteps: Int? = null
    private var lastIncreaseAt: Long? = null

    fun onSteps(steps: Int, atMs: Long) {
        val before = lastSteps
        if (before != null && steps > before) lastIncreaseAt = atMs
        lastSteps = steps
    }

    fun walking(atMs: Long): Boolean {
        val t = lastIncreaseAt ?: return false
        return atMs - t in 0..windowMs
    }

    fun reset() {
        lastSteps = null
        lastIncreaseAt = null
    }
}

/** At most one action per [minGapMs] (800 ms by default). Only executed actions count. */
class RateLimiter(private val minGapMs: Long = MIN_GAP_MS) {
    companion object {
        const val MIN_GAP_MS = 800L
    }

    private var lastAt: Long? = null

    fun allowed(atMs: Long): Boolean {
        val t = lastAt ?: return true
        return atMs - t >= minGapMs
    }

    fun took(atMs: Long) {
        lastAt = atMs
    }
}

object QuietHoursRule {
    const val MINUTES_PER_DAY = 1440

    /**
     * True when [minuteOfDay] lies in [q]: start inclusive, end exclusive, and
     * the span may cross midnight (22:00-07:00). start == end is an empty span.
     */
    fun isQuiet(q: QuietHours?, minuteOfDay: Int): Boolean {
        if (q == null) return false
        val s = q.startMinute
        val e = q.endMinute
        if (s !in 0 until MINUTES_PER_DAY || e !in 0 until MINUTES_PER_DAY || s == e) return false
        val m = ((minuteOfDay % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY
        return if (s < e) m in s until e else m >= s || m < e
    }
}
