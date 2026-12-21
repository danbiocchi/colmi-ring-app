package dev.ringlab.core.science

import kotlin.math.abs
import kotlin.math.sqrt

data class Pair2(val ring: Double, val reference: Double)
data class Agreement(val n: Int, val bias: Double, val sdDiff: Double, val loaLow: Double, val loaHigh: Double,
    val mape: Double?, val demingSlope: Double?, val demingIntercept: Double?, val fewPairs: Boolean,
    /** SD and range of the reference values over the pairs (how much the reference itself varied). */
    val refSd: Double? = null, val refRange: Double? = null)

/**
 * Ring against a reference device, one pair per night (algo [Algo.AGREEMENT]):
 * Bland-Altman bias and 95% limits, MAPE, Deming regression. Never OLS, never a correlation coefficient.
 */
object AgreementCalc {
    const val MIN_PAIRS = 5; const val FEW_PAIRS = 10
    const val LOA_Z = 1.96
    const val TEMP_ACCEPT_NIGHTS = 7; const val TEMP_ACCEPT_HALF_WIDTH_C = 0.4
    private const val EPS = 1e-9

    /** Referee pairs: the only (kind, metric) combinations that may be called accuracy. */
    val REFEREES: Set<Pair<String, String>> = setOf(
        "chest_strap" to Metrics.RHR, "chest_strap" to Metrics.LN_RMSSD,
        "logger" to Metrics.TEMP, "counted" to Metrics.STEPS,
    )

    /** null below [MIN_PAIRS]. lambda = error-variance ratio ring / reference. */
    fun compute(pairs: List<Pair2>, lambda: Double = 1.0): Agreement? {
        val p = pairs.filter { !it.ring.isNaN() && !it.reference.isNaN() }
        if (p.size < MIN_PAIRS) return null
        val d = p.map { it.ring - it.reference }
        val bias = Stats.mean(d)!!
        val sdDiff = Stats.sd(d)!!
        val mape = if (p.any { it.reference == 0.0 }) null else p.sumOf { abs(it.ring - it.reference) / abs(it.reference) } / p.size * 100.0
        val xm = p.sumOf { it.reference } / p.size
        val ym = p.sumOf { it.ring } / p.size
        val sxx = p.sumOf { (it.reference - xm) * (it.reference - xm) }
        val syy = p.sumOf { (it.ring - ym) * (it.ring - ym) }
        val sxy = p.sumOf { (it.reference - xm) * (it.ring - ym) }
        val slope: Double?
        val intercept: Double?
        if (sxy == 0.0) {
            slope = null; intercept = null
        } else {
            val a = syy - lambda * sxx
            slope = (a + sqrt(a * a + 4.0 * lambda * sxy * sxy)) / (2.0 * sxy)
            intercept = ym - slope * xm
        }
        val refs = p.map { it.reference }
        return Agreement(p.size, bias, sdDiff, bias - LOA_Z * sdDiff, bias + LOA_Z * sdDiff, mape, slope, intercept, p.size < FEW_PAIRS,
            Stats.sd(refs), refs.max() - refs.min())
    }

    /** True only for a reference that is a referee for that metric: chest_strap for rhr_night and ln_rmssd, logger for temp_nft, counted for steps_day. */
    fun isAccuracy(referenceKind: String, metric: String): Boolean = (referenceKind to metric) in REFEREES

    /** Half-width of the 95% limits. */
    fun halfWidth(a: Agreement): Double = (a.loaHigh - a.loaLow) / 2.0

    const val TEMP_MIN_REF_SD_C = 0.3; const val TEMP_MIN_REF_RANGE_C = 0.6
    const val TEMP_SLOPE_MIN = 0.5; const val TEMP_SLOPE_MAX = 1.5
    const val R_TEMP_FEW = "fewer than 7 nights"
    const val R_TEMP_COARSE = "too coarse to trust small changes"
    const val R_TEMP_FLAT = "too little variation to check"
    const val R_TEMP_NOT_TRACKING = "does not follow the logger's night-to-night changes"

    /**
     * Why a temperature comparison is not accepted, or null when it is. Small differences alone are not enough:
     * the logger must have varied (SD >= 0.3 °C or range >= 0.6 °C), the differences must be smaller than that
     * variation, and the ring must follow it (Deming slope 0.5-1.5). A constant or anti-correlated ring never passes.
     */
    fun temperatureRejectReason(a: Agreement): String? {
        val refSd = a.refSd
        val slope = a.demingSlope
        return when {
            a.n < TEMP_ACCEPT_NIGHTS -> R_TEMP_FEW
            halfWidth(a) > TEMP_ACCEPT_HALF_WIDTH_C + EPS -> R_TEMP_COARSE
            refSd == null || (refSd < TEMP_MIN_REF_SD_C - EPS && (a.refRange ?: 0.0) < TEMP_MIN_REF_RANGE_C - EPS) -> R_TEMP_FLAT
            a.sdDiff >= refSd -> R_TEMP_NOT_TRACKING
            slope == null || slope < TEMP_SLOPE_MIN || slope > TEMP_SLOPE_MAX -> R_TEMP_NOT_TRACKING
            else -> null
        }
    }

    /** Temperature acceptance: enough nights, limits narrow enough to trust changes of 0.2-0.4 C, and real tracking. */
    fun temperatureAccepted(a: Agreement): Boolean = temperatureRejectReason(a) == null
}
