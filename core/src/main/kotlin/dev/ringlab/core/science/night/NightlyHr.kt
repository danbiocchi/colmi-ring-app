package dev.ringlab.core.science.night

import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.HrPoint
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.Stats

data class NightlyHr(val status: MetricStatus, val median: Double?, val p10: Double?, val mean: Double?,
    val n: Int, val nCounted: Int, val expected: Int, val coverage: Double, val highBandShare: Double,
    val grade: Grade?, val reason: String?, val flagEligible: Boolean) {
    /** Always `ring_reported_unverified`. */
    val provenance: Provenance get() = NightProvenance.PROVENANCE
}

/**
 * Nightly resting heart rate from stored ring values (algo `nhr1`).
 * Never the single minimum. Input is usable-only by contract: the engine passes screened values.
 */
object NightlyHrCalc {
    const val MIN_N = 6; const val MIN_N_FLAG = 12; const val MIN_N_P10 = 20; const val MAX_HIGH_BAND_SHARE = 0.25
    const val HIGH_BAND_LOW = 95.0
    const val HIGH_BAND_HIGH = 104.0
    const val COVERAGE_GRADE_B = 0.5
    const val REASON_NO_WINDOW = "no sleep window"
    /** Share of in-window readings the screen rejected for a fallback band above which the median may be biased. */
    const val MAX_REJECTED_BAND_SHARE = 0.10
    /** Above this share the night gives no resting heart rate at all. */
    const val MAX_REJECTED_BAND_SHARE_ANY = 0.25
    const val REASON_REJECTED_BAND =
        "many readings in the 40-49 or 95-104 band could not be checked: the median may read high or low"

    /**
     * [rejectedBandTimes]: times of stored readings the screen rejected because they sat in a fallback band
     * (40-49 or 95-104) without support. Dropping them truncates one side of the distribution, so a large share
     * makes the median biased: over [MAX_REJECTED_BAND_SHARE] the night is grade C and not flag-eligible, over
     * [MAX_REJECTED_BAND_SHARE_ANY] it gives no value.
     */
    fun compute(window: SleepWindow?, usableHr: List<HrPoint>, hourStates: Map<Long, HourState>, intervalMin: Int,
        rejectedBandTimes: List<Long> = emptyList()): NightlyHr {
        if (window == null) {
            return NightlyHr(MetricStatus.NO_DATA, null, null, null, 0, 0, 0, 0.0, 0.0, null, REASON_NO_WINDOW, false)
        }
        val samples = usableHr
            .filter { it.t >= window.onset && it.t <= window.wake && hourStates[Math.floorDiv(it.t, 60L)] == HourState.STILL }
            .sortedBy { it.t }
        val values = samples.map { it.bpm }
        val n = values.size
        // An exact repeat of the sample just before it may be a stale value: used, not counted.
        val repeats = (1 until n).count { values[it] == values[it - 1] }
        val nCounted = n - repeats
        val covered = (window.tibMin - window.gapMin).coerceAtLeast(0)
        val expected = if (intervalMin > 0) covered / intervalMin else 0
        val coverage = if (expected > 0) minOf(1.0, nCounted.toDouble() / expected) else 0.0
        val highBandShare = if (n > 0) values.count { it in HIGH_BAND_LOW..HIGH_BAND_HIGH }.toDouble() / n else 0.0
        val rejected = rejectedBandTimes.count { it >= window.onset && it <= window.wake && hourStates[Math.floorDiv(it, 60L)] == HourState.STILL }
        val rejectedShare = if (n + rejected > 0) rejected.toDouble() / (n + rejected) else 0.0
        val biased = rejectedShare > MAX_REJECTED_BAND_SHARE
        val grade = if (coverage >= COVERAGE_GRADE_B && window.grade == Grade.B && !biased) Grade.B else Grade.C
        val ok = nCounted >= MIN_N && rejectedShare <= MAX_REJECTED_BAND_SHARE_ANY
        val status = if (ok) MetricStatus.OK else MetricStatus.INSUFFICIENT
        val reason = when {
            rejectedShare > MAX_REJECTED_BAND_SHARE_ANY -> REASON_REJECTED_BAND
            !ok -> "only $nCounted usable readings in the sleep window (need $MIN_N)"
            biased -> REASON_REJECTED_BAND
            else -> null
        }
        val median = if (ok) Stats.median(values) else null
        val mean = if (ok) Stats.mean(values) else null
        val p10 = if (ok && nCounted >= MIN_N_P10) Stats.percentile(values, 0.1) else null
        val flagEligible = ok && !biased && nCounted >= MIN_N_FLAG && grade == Grade.B && highBandShare <= MAX_HIGH_BAND_SHARE
        return NightlyHr(status, median, p10, mean, n, nCounted, expected, coverage, highBandShare, grade, reason, flagEligible)
    }
}
