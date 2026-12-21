package dev.ringlab.core.science.night

import dev.ringlab.core.science.EpochDay
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.Stats
import kotlin.math.abs

data class CountedWalk(val pace: String /* "slow" | "normal" | "brisk" */, val trueSteps: Int, val ringSteps: Int)

data class StepCalibration(val calibrated: Boolean, val ratio: Double?, val ratioLow: Double?, val ratioHigh: Double?,
    val perPace: Map<String, Double>, val walksByPace: Map<String, Int>) {
    companion object {
        val NONE = StepCalibration(false, null, null, null, emptyMap(), emptyMap())
    }
}

data class DaySteps(val status: MetricStatus, val vendorSteps: Double, val calibratedSteps: Double?, val gapMinDaytime: Int,
    val reason: String?, val grade: Grade) {
    /** Always `ring_reported_unverified`. */
    val provenance: Provenance get() = NightProvenance.PROVENANCE
    /** The steps the energy estimate uses: calibrated when calibrated, else the vendor count. */
    val stepsForEnergy: Double get() = calibratedSteps ?: vendorSteps
}

/** Daily steps and the user's counted-walk calibration (algo `st1`). */
object StepsCalc {
    const val MIN_TRUE_STEPS = 200; const val DAY_FROM_MIN = 7 * 60; const val DAY_TO_MIN = 22 * 60; const val MAX_DAY_GAP_MIN = 120
    const val MIN_RATIO = 0.5
    const val MAX_RATIO = 2.0
    const val PACE_TOLERANCE = 0.03

    const val PACE_SLOW = "slow"
    const val PACE_NORMAL = "normal"
    const val PACE_BRISK = "brisk"
    val PACES: List<String> = listOf(PACE_SLOW, PACE_NORMAL, PACE_BRISK)

    const val REASON_SHORT = "too short: count at least 200 steps"
    const val REASON_NO_RING_STEPS = "the ring counted no steps for this walk"
    const val REASON_RATIO = "the ring's count is too far from yours (ratio outside 0.5-2.0): count again"
    const val REASON_PACE = "unknown pace"
    const val REASON_NOT_FINISHED = "so far today"
    const val REASON_PACES_DISAGREE = "calibrated, paces disagree"

    /** ringSteps / trueSteps, or null when the walk is rejected. */
    fun walkRatio(w: CountedWalk): Double? = if (rejectReason(w) == null) w.ringSteps.toDouble() / w.trueSteps else null

    fun rejectReason(w: CountedWalk): String? = when {
        w.pace !in PACES -> REASON_PACE
        w.trueSteps < MIN_TRUE_STEPS -> REASON_SHORT
        w.ringSteps <= 0 -> REASON_NO_RING_STEPS
        (w.ringSteps.toDouble() / w.trueSteps) !in MIN_RATIO..MAX_RATIO -> REASON_RATIO
        else -> null
    }

    /**
     * Per-pace ratio = median of that pace's accepted ratios. Calibrated only when all three paces have an
     * accepted walk; then ratio = median of the three per-pace ratios, low/high = their min and max.
     */
    fun calibrate(walks: List<CountedWalk>): StepCalibration {
        val accepted = walks.mapNotNull { w -> walkRatio(w)?.let { w.pace to it } }.groupBy({ it.first }, { it.second })
        val perPace = PACES.mapNotNull { p -> accepted[p]?.let { r -> Stats.median(r)?.let { p to it } } }.toMap()
        val byPace = PACES.associateWith { accepted[it]?.size ?: 0 }.filterValues { it > 0 }
        if (perPace.size < PACES.size) return StepCalibration(false, null, null, null, perPace, byPace)
        val r = perPace.values.toList()
        return StepCalibration(true, Stats.median(r), r.min(), r.max(), perPace, byPace)
    }

    /** round(vendor / ratio), or null when not calibrated. The vendor value is always kept next to it. */
    fun calibrated(vendorSteps: Double, cal: StepCalibration): Double? {
        val r = cal.ratio
        if (!cal.calibrated || r == null || r <= 0.0) return null
        return Math.round(vendorSteps / r).toDouble()
    }

    /** Every per-pace ratio within +/-3% of the overall ratio. */
    fun withinWalkTolerance(cal: StepCalibration): Boolean {
        val r = cal.ratio ?: return false
        if (!cal.calibrated) return false
        return cal.perPace.values.all { abs(it - r) <= PACE_TOLERANCE * r + 1e-12 }
    }

    /** Gap minutes between 07:00 and 22:00 local on [day]. */
    fun daytimeGapMinutes(gaps: List<Gap>, day: EpochDay): Int =
        Wear.gapMinutes(gaps, day * 1440 + DAY_FROM_MIN, day * 1440 + DAY_TO_MIN)

    /**
     * OK only for a finished day (a calendar day before today) with at most 120 gap minutes between 07:00 and 22:00.
     * Otherwise INSUFFICIENT: the count is a lower bound ("at least") and the day stays out of the baseline, the
     * 7-day mean and tag effects. Grade C before calibration; B only when calibrated and the paces agree.
     */
    fun day(vendorSteps: Double, gapMinDaytime: Int, finished: Boolean, cal: StepCalibration): DaySteps {
        val ok = finished && gapMinDaytime <= MAX_DAY_GAP_MIN
        val reasons = ArrayList<String>()
        if (!finished) reasons += REASON_NOT_FINISHED
        if (gapMinDaytime > MAX_DAY_GAP_MIN) reasons += "${hoursText(gapMinDaytime)} h without data"
        val grade = when {
            !cal.calibrated -> Grade.C
            withinWalkTolerance(cal) -> Grade.B
            else -> { reasons += REASON_PACES_DISAGREE; Grade.C }
        }
        return DaySteps(
            status = if (ok) MetricStatus.OK else MetricStatus.INSUFFICIENT,
            vendorSteps = vendorSteps, calibratedSteps = calibrated(vendorSteps, cal), gapMinDaytime = gapMinDaytime,
            reason = reasons.takeIf { it.isNotEmpty() }?.joinToString("; "), grade = grade,
        )
    }

    /** Hours with one decimal when needed: 120 -> "2", 150 -> "2.5", 125 -> "2.1". Locale-free. */
    fun hoursText(minutes: Int): String {
        val tenths = Math.round(minutes / 6.0)
        return if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
    }
}
