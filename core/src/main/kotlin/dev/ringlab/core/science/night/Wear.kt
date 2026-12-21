package dev.ringlab.core.science.night

import dev.ringlab.core.science.EpochDay
import dev.ringlab.core.science.LocalMin
import dev.ringlab.core.science.Provenance

/**
 * Data gaps and hour states (algo `gp1`).
 *
 * Everything in `science/night/` is built from stored ring values, so its provenance is
 * [NightProvenance.PROVENANCE] (`ring_reported_unverified`, "ring estimate").
 */
enum class HourState { STILL, MOVING, UNKNOWN }

/** A stretch without stored `hr` samples. [kind] is [Gap.CHARGING] or [Gap.NO_READINGS]. [end] is exclusive. */
data class Gap(val start: LocalMin, val end: LocalMin, val kind: String) {
    companion object {
        const val CHARGING = "charging"
        const val NO_READINGS = "no_readings"
    }
}

/** Provenance of every value this package produces. */
object NightProvenance {
    val PROVENANCE: Provenance = Provenance.RING_REPORTED
}

object Wear {
    const val STILL_MAX_GAP_MIN = 20
    /** An hour with more vendor steps than this is MOVING. */
    const val STILL_MAX_STEPS = 20
    const val MIN_INTERVAL = 5
    const val MAX_INTERVAL = 60
    const val GAP_MIN_FLOOR = 30

    /** Gap threshold: a stretch between samples longer than this many minutes is a gap. */
    fun gapThreshold(intervalMin: Int): Int = maxOf(3 * intervalMin, GAP_MIN_FLOOR)

    /**
     * Median spacing of consecutive stored `hr` samples (any provenance), clamped to 5..60;
     * 5 when there are fewer than 3 samples.
     */
    fun inferIntervalMin(hrTimes: List<LocalMin>): Int {
        val t = hrTimes.distinct().sorted()
        if (t.size < 3) return MIN_INTERVAL
        val d = (1 until t.size).map { (t[it] - t[it - 1]).toDouble() }
        val med = medianOf(d)
        return Math.round(med).toInt().coerceIn(MIN_INTERVAL, MAX_INTERVAL)
    }

    /**
     * Gaps inside [spanStart, spanEnd). A gap is a stretch between consecutive `hr` samples (and from
     * [spanStart] to the first sample, and from the last sample to [spanEnd]) longer than
     * `max(3 x interval, 30)` minutes. It runs from `previous + interval` to `next` (from [spanStart]
     * when there is no earlier sample). A sample just outside the span still counts as a neighbour.
     * Kind `charging` when a charging time falls inside the gap.
     */
    fun gaps(hrTimes: List<LocalMin>, chargingTimes: List<LocalMin>, spanStart: LocalMin, spanEnd: LocalMin, intervalMin: Int): List<Gap> {
        if (spanEnd <= spanStart) return emptyList()
        val interval = intervalMin.coerceAtLeast(1)
        val threshold = gapThreshold(interval)
        val all = hrTimes.distinct().sorted()
        val prevOutside = all.lastOrNull { it < spanStart }
        val nextOutside = all.firstOrNull { it > spanEnd }
        val inner = all.filter { it in spanStart..spanEnd }
        val charging = chargingTimes.sorted()
        val out = ArrayList<Gap>()

        fun add(start: LocalMin, end: LocalMin) {
            val s = maxOf(start, spanStart)
            val e = minOf(end, spanEnd)
            if (e <= s) return
            val kind = if (charging.any { it >= start && it < end }) Gap.CHARGING else Gap.NO_READINGS
            out += Gap(s, e, kind)
        }

        // Left edge.
        val first = inner.firstOrNull() ?: nextOutside
        if (prevOutside != null) {
            val next = first ?: spanEnd
            if (next - prevOutside > threshold) add(prevOutside + interval, next)
        } else {
            val next = first ?: spanEnd
            if (next - spanStart > threshold) add(spanStart, next)
        }
        // Between samples inside the span.
        for (i in 1 until inner.size) {
            val a = inner[i - 1]
            val b = inner[i]
            if (b - a > threshold) add(a + interval, b)
        }
        // Right edge (only when there was at least one sample at or after the left anchor inside the span).
        val last = inner.lastOrNull()
        if (last != null) {
            if (nextOutside != null) {
                if (nextOutside - last > threshold) add(last + interval, nextOutside)
            } else if (spanEnd - last > threshold) {
                add(last + interval, spanEnd)
            }
        }
        return out.sortedBy { it.start }
    }

    /** Minutes of [from, to) covered by [gaps] (overlapping gaps are counted once). */
    fun gapMinutes(gaps: List<Gap>, from: LocalMin, to: LocalMin): Int {
        if (to <= from) return 0
        var total = 0L
        var cursor = from
        for (g in gaps.sortedBy { it.start }) {
            val s = maxOf(g.start, cursor)
            val e = minOf(g.end, to)
            if (e > s) {
                total += e - s
                cursor = e
            }
            if (cursor >= to) break
        }
        return total.toInt()
    }

    /**
     * The state of each hour in [hours] (hour index = LocalMin / 60).
     * - MOVING: the hour's vendor steps are over 20.
     * - STILL: steps <= 20, or no activity record for the hour while the activity history is known to cover it
     *   (its day is in [activityDays], or the hour ended before [activityKnownUntil]: the end of the last finished
     *   sync, or the newest stored step record; the ring stores no row for an hour without steps);
     *   at least one stored `hr` sample in the hour; under 20 gap minutes in the hour.
     * - UNKNOWN otherwise. UNKNOWN is never read as still, sedentary, asleep or awake.
     */
    fun hourStates(
        hours: LongRange, hourSteps: Map<Long, Int>, hrTimes: List<LocalMin>,
        gaps: List<Gap>, activityDays: Set<EpochDay>, activityKnownUntil: LocalMin? = null,
    ): Map<Long, HourState> {
        val times = hrTimes.sorted()
        val out = LinkedHashMap<Long, HourState>()
        for (h in hours) {
            val from = h * 60
            val to = from + 60
            val steps = hourSteps[h]
            if (steps != null && steps > STILL_MAX_STEPS) {
                out[h] = HourState.MOVING
                continue
            }
            val day = Math.floorDiv(from, 1440L)
            val quietSteps = steps != null || day in activityDays || (activityKnownUntil != null && to <= activityKnownUntil)
            val hasHr = hasSampleIn(times, from, to)
            val fewGaps = gapMinutes(gaps, from, to) < STILL_MAX_GAP_MIN
            out[h] = if (quietSteps && hasHr && fewGaps) HourState.STILL else HourState.UNKNOWN
        }
        return out
    }

    private fun hasSampleIn(sorted: List<LocalMin>, from: LocalMin, to: LocalMin): Boolean {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] < from) lo = mid + 1 else hi = mid
        }
        return lo < sorted.size && sorted[lo] < to
    }

    private fun medianOf(x: List<Double>): Double = dev.ringlab.core.science.Stats.median(x) ?: 0.0
}
