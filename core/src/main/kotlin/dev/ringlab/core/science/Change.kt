package dev.ringlab.core.science

import kotlin.math.abs
import kotlin.math.sqrt

data class Change(val nights: Int, val mean7: Double?, val delta: Double?, val ratio: Double?, val tier: ChangeTier,
    val direction: Direction, val nightsBeyond: Int, val messageOk: Boolean, val blockedBy: String?)

/**
 * Change tiers of the 7-night mean against the personal baseline (algo [Algo.CHANGE]).
 * se = TE x sqrt(1 / nights + 1.57 / baseline nights); tiers at 1, 1.5 and 2.77; error floor always; stricter rule for
 * sleep timing; a message only with an established baseline.
 */
object ChangeCalc {
    const val MEDIAN_SE_FACTOR = 1.57     // variance of a sample median relative to a mean, normal data (pi / 2)
    const val SLEEP_MIN_DELTA_MIN = 30.0
    const val WINDOW_DAYS = 7
    const val MIN_NIGHTS = 3
    const val POSSIBLE_RATIO = 1.0
    const val LIKELY_RATIO = 1.5
    const val VERY_LIKELY_RATIO = 2.77
    /** Temperature is reported in 0.8 °C steps below 37.0: the error of one step (0.8 / sqrt 12) floors its TE. */
    const val TEMP_STEP_SE_C = 0.23

    const val BLOCKED_LEARNING = "learning"
    const val BLOCKED_TOO_FEW = "too few nights"
    const val BLOCKED_FLOOR = "inside the error floor"
    const val BLOCKED_SLEEP = "sleep rule"
    const val BLOCKED_PROVISIONAL = "provisional"

    fun tierFor(ratio: Double): ChangeTier = when {
        ratio < POSSIBLE_RATIO -> ChangeTier.NONE
        ratio < LIKELY_RATIO -> ChangeTier.POSSIBLE
        ratio < VERY_LIKELY_RATIO -> ChangeTier.LIKELY
        else -> ChangeTier.VERY_LIKELY
    }

    /**
     * recent: OK nights (tagged ones included); only those with asOf - 6 <= day <= asOf are used.
     * deviceLoaHalfWidth: 95% limits half-width of a validation for this metric, else null.
     * meanEdgeUncMin: mean of (onsetUnc + wakeUnc) / 2 over the nights in the window (sleep metrics only).
     */
    fun compute(metric: String, recent: List<NightPoint>, asOf: EpochDay, baseline: Baseline,
        deviceLoaHalfWidth: Double?, meanEdgeUncMin: Double?): Change {
        val window = recent.filter { it.day in (asOf - (WINDOW_DAYS - 1))..asOf && !it.value.isNaN() }.distinctBy { it.day }
        val nights = window.size
        val median = baseline.median
        val sd = baseline.robustSd
        val te = baseline.te
        if (baseline.state == BaselineState.NONE || median == null || sd == null || te == null) {
            return Change(nights, null, null, null, ChangeTier.NONE, Direction.SAME, 0, false, BLOCKED_LEARNING)
        }
        if (nights < MIN_NIGHTS) {
            return Change(nights, null, null, null, ChangeTier.NONE, Direction.SAME, 0, false, BLOCKED_TOO_FEW)
        }
        val mean7 = Stats.mean(window.map { it.value })!!
        val delta = mean7 - median
        val teEff = if (metric == Metrics.TEMP) maxOf(te, TEMP_STEP_SE_C) else te
        val se = teEff * sqrt(1.0 / nights + MEDIAN_SE_FACTOR / baseline.n)
        val ratio = when {
            se > 0.0 -> abs(delta) / se
            delta == 0.0 -> 0.0
            else -> Double.POSITIVE_INFINITY
        }
        var tier = tierFor(ratio)
        var blockedBy: String? = null

        // Error floor, validation or not.
        // Temperature: no tier for a change inside the band shown with a deviation (validated limits, else 0.4 °C).
        val floor = if (metric == Metrics.TEMP) dev.ringlab.core.science.night.NightTemperatureCalc.displayBand(te, deviceLoaHalfWidth)
            else BaselineCalc.floorFor(metric)
        val loaCap = deviceLoaHalfWidth?.let { it / sqrt(nights.toDouble()) }
        if (tier != ChangeTier.NONE && (abs(delta) < floor || (loaCap != null && abs(delta) <= loaCap))) {
            tier = ChangeTier.NONE
            blockedBy = BLOCKED_FLOOR
        }
        // Sleep timing: stricter rule above POSSIBLE.
        if (metric in Metrics.SLEEP && tier > ChangeTier.POSSIBLE) {
            val need = maxOf(SLEEP_MIN_DELTA_MIN, meanEdgeUncMin ?: 0.0)
            if (abs(delta) < 2.0 * sd || abs(delta) < need) {
                tier = ChangeTier.POSSIBLE
                blockedBy = BLOCKED_SLEEP
            }
        }
        val direction = when {
            tier == ChangeTier.NONE -> Direction.SAME
            delta > 0 -> Direction.ABOVE
            else -> Direction.BELOW
        }
        val nightsBeyond = nightsBeyond(window, median, sd, delta)
        val strong = tier == ChangeTier.LIKELY || tier == ChangeTier.VERY_LIKELY
        val messageOk = strong && baseline.state == BaselineState.ESTABLISHED
        if (strong && !messageOk) blockedBy = BLOCKED_PROVISIONAL
        return Change(nights, mean7, delta, ratio, tier, direction, nightsBeyond, messageOk, blockedBy)
    }

    /** Consecutive most recent OK nights (newest first, missing nights not imputed) beyond median +/- 1 robust SD on the side of delta. */
    private fun nightsBeyond(window: List<NightPoint>, median: Double, sd: Double, delta: Double): Int {
        if (delta == 0.0) return 0
        var count = 0
        for (p in window.sortedByDescending { it.day }) {
            val beyond = if (delta > 0) p.value > median + sd else p.value < median - sd
            if (!beyond) break
            count++
        }
        return count
    }
}
