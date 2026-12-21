package dev.ringlab.core.science

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Contextual screen for stored `hr` values (algo [Algo.SCREEN]).
 *
 * Firmware facts [F]: the ring fills a failed or low reading with random 40-49 only while its motion
 * state is awake, and a vendor sleep session starts 20-60 minutes before the ring enters its ASLEEP
 * state. So an in-band value is kept only when something independent supports it. Pure and
 * deterministic: running it twice gives the same tags.
 */
object VendorScreen {
    const val SLEEP_STATE_LEAD_MIN = 60

    val LOW: ClosedFloatingPointRange<Double> = 40.0..49.0
    val HIGH: ClosedFloatingPointRange<Double> = 95.0..104.0
    /** The `69` live measurement's own fallback band. */
    val LIVE_FALLBACK: ClosedFloatingPointRange<Double> = 95.0..98.0
    const val NEIGHBOUR_MIN = 20
    const val NEIGHBOUR_INTERVAL_FACTOR = 2.5
    const val NEIGHBOURS_EACH_SIDE = 2
    const val LIVE_WINDOW_MIN = 3
    const val LIVE_MIN_VALUES = 3
    const val LIVE_TOL = 8.0
    const val LOW_TOL = 8.0
    const val HIGH_TOL = 6.0
    const val STALE_RUN = 3
    const val MOVING_STEPS_PER_HOUR = 20
    val SPO2_JOB_MINUTES: IntRange = 30..34
    const val PLAUSIBLE_MIN = 30.0
    const val PLAUSIBLE_MAX = 220.0

    const val R_REPEAT_IN_BAND = "in a fallback band and repeats the previous value"
    const val R_LOW_LIVE = "low band, matches live heart rate"
    const val R_LOW_SLEEP = "low band, ring in its sleep state (low fallback not active there)"
    const val R_LOW_FLAGGED = "40-49 without corroboration: may be filled in by the ring's software"
    const val R_HIGH_LIVE = "high band, matches live heart rate"
    const val R_HIGH_WORKOUT = "high band, during a workout"
    const val R_HIGH_CONTINUOUS = "high band, continuous with out-of-band neighbours"
    const val R_HIGH_FLAGGED = "95-104 without corroboration: may be filled in by the ring's software"
    const val R_STALE = "repeats an earlier value (possibly stale)"
    const val R_MOVING = "taken while moving"
    const val R_WORKOUT = "taken during a workout"

    /** Spans in which the ring was in its ASLEEP state: [start + SLEEP_STATE_LEAD_MIN, end] of each vendor main sleep session; shorter sessions give nothing. */
    fun sleepStateSpans(vendorSessions: List<LongRange>): List<LongRange> =
        vendorSessions.mapNotNull { s ->
            val start = s.first + SLEEP_STATE_LEAD_MIN
            if (s.last > start) start..s.last else null
        }

    /** Share of values that may not enter metrics (`!provenance.usable`). A description, never a quality score. */
    fun fallbackShare(values: List<ValueTag>): Double =
        if (values.isEmpty()) 0.0 else values.count { !it.provenance.usable }.toDouble() / values.size

    fun inLow(v: Double): Boolean = v >= LOW.start && v <= LOW.endInclusive
    fun inHigh(v: Double): Boolean = v >= HIGH.start && v <= HIGH.endInclusive
    private fun plausible(v: Double): Boolean = !v.isNaN() && v >= PLAUSIBLE_MIN && v <= PLAUSIBLE_MAX

    /** Minutes within which a stored sample counts as a neighbour: max(20, round(2.5 x interval)). */
    fun neighbourWindowMin(intervalMin: Int): Long =
        maxOf(NEIGHBOUR_MIN.toLong(), (NEIGHBOUR_INTERVAL_FACTOR * intervalMin).roundToLong())

    /** One tag per input, same order; input sorted by t. */
    fun screenHr(series: List<HrPoint>, ctx: ScreenContext): List<ValueTag> {
        val live = ctx.live.filter { plausible(it.bpm) }.sortedBy { it.t }
        val liveTimes = live.map { it.t }.toLongArray()
        val window = neighbourWindowMin(ctx.intervalMin)
        val runStart = IntArray(series.size)
        val runLen = IntArray(series.size)
        run {
            var i = 0
            while (i < series.size) {
                var j = i
                while (j + 1 < series.size && series[j + 1].bpm == series[i].bpm) j++
                for (k in i..j) { runStart[k] = i; runLen[k] = j - i + 1 }
                i = j + 1
            }
        }
        return series.indices.map { i -> tagOne(series, i, ctx, live, liveTimes, window, runStart[i], runLen[i]) }
    }

    private fun tagOne(
        series: List<HrPoint>, i: Int, ctx: ScreenContext, live: List<HrPoint>, liveTimes: LongArray,
        window: Long, runStart: Int, runLen: Int,
    ): ValueTag {
        val p = series[i]
        val v = p.bpm
        val t = p.t
        // Rule 1 (firmware 1.0 makes nothing up: its implausible value is "not validated", as the store tags it)
        if (!plausible(v)) {
            val p = if (ctx.firmware10(t)) Provenance.RING_NOT_VALIDATED else Provenance.LIKELY_SUBSTITUTED
            return ValueTag(p, Grade.X, ScienceTags.R_IMPLAUSIBLE)
        }
        // Firmware 1.0: no fills, so no band (rules 2-6) and no stale-run (rule 7) screen; rule 8 only.
        if (ctx.firmware10(t)) return movingTag(t, ctx)

        // Rule 2: neighbours
        val neighbours = neighbours(series, i, window)
        val outOfBand = neighbours.filter { !inLow(it.bpm) && !inHigh(it.bpm) }
        val medOut = if (outOfBand.size >= 2) Stats.median(outOfBand.map { it.bpm }) else null

        val low = inLow(v)
        val high = inHigh(v)
        val supported = (low || high) && liveSupport(v, t, live, liveTimes)

        // Rule 4
        if ((low || high) && i > 0 && series[i - 1].bpm == v && !supported) {
            return flagged(R_REPEAT_IN_BAND)
        }
        // Rule 5
        if (low) {
            if (supported) return kept(R_LOW_LIVE)
            val span = ctx.sleepState.firstOrNull { t in it }
            if (span != null) {
                val inSpan = neighbours.filter { it.t in span }
                if (inSpan.size >= 2) {
                    val m = Stats.median(inSpan.map { it.bpm })!!
                    if (abs(v - m) <= LOW_TOL) return kept(R_LOW_SLEEP)
                }
            }
            return flagged(R_LOW_FLAGGED)
        }
        // Rule 6
        if (high) {
            if (supported) return kept(R_HIGH_LIVE)
            if (ctx.workouts.any { t in it }) return kept(R_HIGH_WORKOUT)
            if (medOut != null && abs(v - medOut) <= HIGH_TOL) return kept(R_HIGH_CONTINUOUS)
            return flagged(R_HIGH_FLAGGED)
        }
        // Rule 7: run of STALE_RUN or more identical values, 2nd member onward
        if (runLen >= STALE_RUN && i > runStart) return flagged(R_STALE)
        // Rule 8
        return movingTag(t, ctx)
    }

    /** Rule 8: grade C while moving or in a workout, else B. */
    private fun movingTag(t: Long, ctx: ScreenContext): ValueTag {
        val inWorkout = ctx.workouts.any { t in it }
        val steps = ctx.hourSteps[Math.floorDiv(t, 60L)]
        val moving = inWorkout || (steps != null && steps > MOVING_STEPS_PER_HOUR)
        return if (moving) ValueTag(Provenance.RING_REPORTED, Grade.C, if (inWorkout) R_WORKOUT else R_MOVING)
        else ValueTag(Provenance.RING_REPORTED, Grade.B, null)
    }

    private fun kept(reason: String) = ValueTag(Provenance.RING_REPORTED, Grade.C, reason)
    private fun flagged(reason: String) = ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, reason)

    /** Up to 2 plausible samples on each side of i, within [window] minutes of its time. */
    private fun neighbours(series: List<HrPoint>, i: Int, window: Long): List<HrPoint> {
        val t = series[i].t
        val out = ArrayList<HrPoint>(4)
        var found = 0
        var k = i - 1
        while (k >= 0 && found < NEIGHBOURS_EACH_SIDE && t - series[k].t <= window) {
            if (plausible(series[k].bpm)) { out.add(series[k]); found++ }
            k--
        }
        found = 0
        k = i + 1
        while (k < series.size && found < NEIGHBOURS_EACH_SIDE && series[k].t - t <= window) {
            if (plausible(series[k].bpm)) { out.add(series[k]); found++ }
            k++
        }
        return out
    }

    /** Rule 3: independent live heart rate near t. */
    private fun liveSupport(v: Double, t: Long, live: List<HrPoint>, liveTimes: LongArray): Boolean {
        if (live.isEmpty()) return false
        var lo = java.util.Arrays.binarySearch(liveTimes, t - LIVE_WINDOW_MIN)
        if (lo < 0) lo = -lo - 1
        while (lo > 0 && liveTimes[lo - 1] >= t - LIVE_WINDOW_MIN) lo--
        val values = ArrayList<Double>()
        var k = lo
        while (k < live.size && live[k].t <= t + LIVE_WINDOW_MIN) {
            val minute = Math.floorMod(live[k].t, 60L).toInt()
            if (minute !in SPO2_JOB_MINUTES) values.add(live[k].bpm)
            k++
        }
        if (values.size < LIVE_MIN_VALUES) return false
        if (values.all { it == values[0] }) return false
        if (values.all { it >= LIVE_FALLBACK.start && it <= LIVE_FALLBACK.endInclusive }) return false
        val m = Stats.median(values)!!
        return abs(m - v) <= LIVE_TOL
    }
}
