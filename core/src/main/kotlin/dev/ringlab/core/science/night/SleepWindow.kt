package dev.ringlab.core.science.night

import dev.ringlab.core.science.EpochDay
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.HrPoint
import dev.ringlab.core.science.LocalMin
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.Stats
import kotlin.math.abs
import kotlin.math.roundToInt

/** The vendor's main sleep session (a hint only). [awakeMin] = minutes of 'awake' stages in it. */
data class VendorNight(val start: LocalMin, val end: LocalMin, val awakeMin: Int)

data class SleepWindowInput(
    val day: EpochDay,                              // wake date
    val hourStates: Map<Long, HourState>,           // for the search span
    val hourSteps: Map<Long, Int>,
    val usableHr: List<HrPoint>,                    // screened, usable only
    val daytimeMedianHr: Double?,                   // median of usable hr 10:00-20:00 in STILL hours over 14 days (>= 20 values), else null
    val vendor: List<VendorNight>,                  // sessions that pass the existing sleep sanity rule and overlap the span
    val gaps: List<Gap>,                            // for the search span
)

data class SleepWindow(
    val onset: LocalMin, val wake: LocalMin, val onsetUncMin: Int, val wakeUncMin: Int,
    val tibMin: Int, val gapMin: Int, val asleepHighMin: Int?, val asleepLowMin: Int?,   // asleep range null when gaps cover over half the window
    val source: String,                             // "app" | "app+vendor_hint" | "vendor_only"
    val hrConfirmed: Boolean, val edgeDisagrees: Boolean, val grade: Grade,
    val stillStart: LocalMin?, val stillEnd: LocalMin?,     // edges of the still block (null for vendor_only)
    val vendorStart: LocalMin?, val vendorEnd: LocalMin?,   // edges of the vendor session that overlaps the window, if any
) {
    /** Always `ring_reported_unverified`; the asleep range is always grade C. */
    val provenance: Provenance get() = NightProvenance.PROVENANCE
    val asleepGrade: Grade get() = Grade.C
    /** Minutes of the window with data. Gap minutes are never sleep and never wake. */
    val coveredMin: Int get() = tibMin - gapMin
    val midSleep: Double get() = onset + tibMin / 2.0
}

/** App sleep window from hourly stillness, heart rate and the vendor record as a hint (algo `sw2`). */
object SleepWindowFinder {
    const val SPAN_START_MIN = 18 * 60          // of D-1
    const val SPAN_END_MIN = 14 * 60            // of D
    const val MIN_BLOCK_H = 3
    const val MERGE_MAX_STEPS = 150
    const val HR_MARGIN = 3.0
    const val EDGE_HR_TOL = 8.0
    const val HINT_EDGE_MIN = 60
    const val UNC_HINT = 30
    const val UNC_BIN = 60
    const val UNC_VENDOR_ONLY = 45
    const val UNC_MAX = 240
    const val GRADE_B_MAX_GAP_MIN = 60
    const val VENDOR_ONLY_MIN_MIN = 180
    const val ASLEEP_MIN_MARGIN = 45
    const val ASLEEP_MARGIN_SHARE = 0.12

    const val SOURCE_APP = "app"
    const val SOURCE_APP_HINT = "app+vendor_hint"
    const val SOURCE_VENDOR_ONLY = "vendor_only"

    fun spanStart(day: EpochDay): LocalMin = (day - 1) * 1440 + SPAN_START_MIN
    fun spanEnd(day: EpochDay): LocalMin = day * 1440 + SPAN_END_MIN
    /** Hour indices (LocalMin / 60) of the search span of night [day]. */
    fun spanHours(day: EpochDay): LongRange = (spanStart(day) / 60) until (spanEnd(day) / 60)

    private class Block(var first: Long, var last: Long, var confirmed: Boolean = false) {
        val hours: Int get() = (last - first + 1).toInt()
        val start: LocalMin get() = first * 60
        val end: LocalMin get() = (last + 1) * 60
    }

    fun find(input: SleepWindowInput): SleepWindow? {
        val hours = spanHours(input.day)
        val spanStart = spanStart(input.day)
        val spanEnd = spanEnd(input.day)
        val vendor = input.vendor.filter { it.end > it.start && overlap(it.start, it.end, spanStart, spanEnd) > 0 }
        fun state(h: Long): HourState = input.hourStates[h] ?: HourState.UNKNOWN

        // 1. Candidate blocks: maximal runs of STILL hours.
        val runs = ArrayList<Block>()
        var cur: Block? = null
        for (h in hours) {
            if (state(h) == HourState.STILL) {
                val c = cur
                if (c != null && c.last == h - 1) c.last = h else { val nb = Block(h, h); cur = nb; runs += nb }
            } else cur = null
        }

        // 2. Merge runs separated by exactly one bridging hour.
        val merged = ArrayList<Block>()
        for (b in runs) {
            val prev = merged.lastOrNull()
            if (prev != null && b.first - prev.last == 2L && bridges(prev.last + 1, state(prev.last + 1), input.hourSteps, vendor)) {
                prev.last = b.last
            } else merged += Block(b.first, b.last)
        }

        // Usable HR, sorted, inside the span.
        val hr = input.usableHr.filter { it.t in spanStart until spanEnd }.sortedBy { it.t }
        fun hrIn(from: LocalMin, to: LocalMin): List<Double> = hr.filter { it.t >= from && it.t < to }.map { it.bpm }
        fun hourMed(h: Long): Double? = Stats.median(hrIn(h * 60, h * 60 + 60))
        val daytime = input.daytimeMedianHr

        // 3. Trim edges hour by hour by heart rate. 4. Drop short blocks. 5. HR confirmation.
        // "Is this the sleep period" is kept apart from "is the heart rate low": an hour that the vendor record
        // covers (within HINT_EDGE_MIN) is not trimmed for being near the daytime level, and a block the vendor
        // record supports is kept (unconfirmed) even when its median is at the daytime level. Otherwise a night
        // with a raised heart rate (illness, alcohol) would vanish or shrink, and resting HR would read low.
        fun vendorCovers(h: Long): Boolean = vendor.any { it.start - HINT_EDGE_MIN <= h * 60 && it.end + HINT_EDGE_MIN >= h * 60 + 60 }
        val kept = ArrayList<Block>()
        for (b in merged) {
            val central = if (b.hours < 5) Stats.median(hrIn(b.start, b.end))
            else Stats.median(hrIn((b.first + 2) * 60, b.last * 60))
            fun trim(h: Long): Boolean {
                val m = hourMed(h) ?: return false
                if (central != null && m > central + EDGE_HR_TOL) return true
                return daytime != null && m >= daytime - HR_MARGIN && !vendorCovers(h)
            }
            while (b.first <= b.last && trim(b.first)) b.first++
            while (b.last >= b.first && trim(b.last)) b.last--
            if (b.last < b.first || b.hours < MIN_BLOCK_H) continue
            val med = Stats.median(hrIn(b.start, b.end))
            val vendorSupported = vendor.any { overlap(it.start, it.end, b.start, b.end) * 2 >= (b.end - b.start) }
            if (daytime != null && med != null) {
                if (med >= daytime && !vendorSupported) continue
                b.confirmed = med < daytime - HR_MARGIN
            } else b.confirmed = false
            kept += b
        }

        // 6. Choose: longest; then more vendor overlap; then later.
        val chosen = kept.maxWithOrNull(
            compareBy<Block> { it.hours }
                .thenBy { b -> vendor.sumOf { overlap(it.start, it.end, b.start, b.end) } }
                .thenBy { it.first }
        )

        if (chosen == null) {
            // 8. Vendor-only fallback.
            val v = vendor.filter { it.end - it.start >= VENDOR_ONLY_MIN_MIN }
                .maxWithOrNull(compareBy<VendorNight> { it.end - it.start }.thenBy { it.start }) ?: return null   // 9.
            return build(input, v.start, v.end, UNC_VENDOR_ONLY, UNC_VENDOR_ONLY, SOURCE_VENDOR_ONLY,
                hrConfirmed = false, edgeDisagrees = false, stillStart = null, stillEnd = null, vendor = v)
        }

        // 7. Edges.
        val blockStart = chosen.start
        val blockEnd = chosen.end
        val v = vendor.filter { overlap(it.start, it.end, blockStart, blockEnd) > 0 }
            .maxByOrNull { overlap(it.start, it.end, blockStart, blockEnd) }
        val onset: Edge = edge(blockStart, v?.start)
        val wake: Edge = edge(blockEnd, v?.end)
        val source = if (onset.hinted || wake.hinted) SOURCE_APP_HINT else SOURCE_APP
        return build(input, onset.at, wake.at, onset.unc, wake.unc, source,
            hrConfirmed = chosen.confirmed, edgeDisagrees = onset.disagrees || wake.disagrees,
            stillStart = blockStart, stillEnd = blockEnd, vendor = v)
    }

    private data class Edge(val at: LocalMin, val unc: Int, val hinted: Boolean, val disagrees: Boolean)

    private fun edge(block: LocalMin, vendorEdge: LocalMin?): Edge {
        if (vendorEdge == null) return Edge(block, UNC_BIN, hinted = false, disagrees = false)
        val diff = abs(vendorEdge - block)
        return if (diff <= HINT_EDGE_MIN) Edge(vendorEdge, UNC_HINT, hinted = true, disagrees = false)
        else Edge(block, minOf(UNC_MAX.toLong(), maxOf(UNC_BIN.toLong(), diff)).toInt(), hinted = false, disagrees = true)
    }

    private fun bridges(h: Long, state: HourState, hourSteps: Map<Long, Int>, vendor: List<VendorNight>): Boolean = when (state) {
        HourState.MOVING -> (hourSteps[h] ?: Int.MAX_VALUE) <= MERGE_MAX_STEPS
        HourState.UNKNOWN -> vendor.any { it.start <= h * 60 && it.end >= h * 60 + 60 }
        HourState.STILL -> false   // cannot happen between two maximal runs
    }

    private fun build(
        input: SleepWindowInput, onset: LocalMin, wake: LocalMin, onsetUnc: Int, wakeUnc: Int, source: String,
        hrConfirmed: Boolean, edgeDisagrees: Boolean, stillStart: LocalMin?, stillEnd: LocalMin?, vendor: VendorNight?,
    ): SleepWindow {
        val tib = (wake - onset).toInt()
        val gapMin = Wear.gapMinutes(input.gaps, onset, wake)
        val (high, low) = asleepRange(tib, gapMin, onsetUnc, wakeUnc, vendorAwakeInside(vendor, onset, wake))
        // Grade B: the still block with either a low heart rate or both edges agreeing with the vendor record.
        val vendorAgrees = source == SOURCE_APP_HINT && vendor != null &&
            abs(vendor.start - onset) <= HINT_EDGE_MIN && abs(vendor.end - wake) <= HINT_EDGE_MIN
        val grade = if (source.startsWith(SOURCE_APP) && (hrConfirmed || vendorAgrees) && !edgeDisagrees && gapMin <= GRADE_B_MAX_GAP_MIN) Grade.B else Grade.C
        return SleepWindow(
            onset = onset, wake = wake, onsetUncMin = onsetUnc, wakeUncMin = wakeUnc,
            tibMin = tib, gapMin = gapMin, asleepHighMin = high, asleepLowMin = low,
            source = source, hrConfirmed = hrConfirmed, edgeDisagrees = edgeDisagrees, grade = grade,
            stillStart = stillStart, stillEnd = stillEnd, vendorStart = vendor?.start, vendorEnd = vendor?.end,
        )
    }

    /**
     * Vendor awake minutes inside [onset, wake): the session's awake minutes, pro-rated by the share of the
     * session that lies inside the window (the vendor record gives only a total). 0 without a session.
     */
    fun vendorAwakeInside(v: VendorNight?, onset: LocalMin, wake: LocalMin): Int {
        if (v == null || v.end <= v.start || v.awakeMin <= 0) return 0
        val inside = overlap(v.start, v.end, onset, wake)
        if (inside <= 0) return 0
        return (v.awakeMin.toDouble() * inside / (v.end - v.start)).roundToInt()
    }

    /**
     * Two-sided asleep range over the covered time (step 11). Returns (high, low), both null when gaps
     * cover over half the window. Nothing is claimed about the direction of the error.
     */
    fun asleepRange(tib: Int, gapMin: Int, onsetUnc: Int, wakeUnc: Int, awakeMin: Int): Pair<Int?, Int?> {
        if (gapMin * 2 > tib) return null to null
        val covered = tib - gapMin
        val u = (onsetUnc + wakeUnc) / 2.0
        val base = (covered - awakeMin).toDouble()
        val margin = maxOf(ASLEEP_MIN_MARGIN, (ASLEEP_MARGIN_SHARE * covered).roundToInt())
        // The window edges are uncertain, so the high end may pass the covered time, but by at most one hour bin:
        // a large edge disagreement (up to 4 h) points one way and is never added in full to the high end.
        val high = maxOf(0, minOf(covered + UNC_BIN, Math.round(base + u).toInt()))
        val low = maxOf(0, Math.round(base - margin - u).toInt())
        return high to low
    }

    internal fun overlap(a0: Long, a1: Long, b0: Long, b1: Long): Long = maxOf(0L, minOf(a1, b1) - maxOf(a0, b0))
}
