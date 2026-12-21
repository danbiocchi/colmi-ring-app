package dev.ringlab.core.science

import kotlin.math.floor
import kotlin.math.sqrt

/** Small robust statistics shared by the science code. Pure; NaN values are the caller's concern. */
object Stats {
    const val MAD_TO_SD = 1.4826

    /** Median; null when empty. */
    fun median(x: List<Double>): Double? = percentile(x, 0.5)

    /** p in 0..1, linear interpolation at position p * (n - 1) of the sorted list; null when empty. */
    fun percentile(x: List<Double>, p: Double): Double? {
        if (x.isEmpty()) return null
        require(p in 0.0..1.0) { "p must be in 0..1" }
        val s = x.sorted()
        val pos = p * (s.size - 1)
        val lo = floor(pos).toInt()
        val hi = minOf(lo + 1, s.size - 1)
        val frac = pos - lo
        return s[lo] + (s[hi] - s[lo]) * frac
    }

    /** Median absolute deviation from the median (unscaled). */
    fun mad(x: List<Double>): Double? {
        val m = median(x) ?: return null
        return median(x.map { kotlin.math.abs(it - m) })
    }

    /** 1.4826 * MAD. */
    fun robustSd(x: List<Double>): Double? = mad(x)?.let { MAD_TO_SD * it }

    fun mean(x: List<Double>): Double? = if (x.isEmpty()) null else x.sum() / x.size

    /** Sample SD (n - 1); null when n < 2. */
    fun sd(x: List<Double>): Double? {
        if (x.size < 2) return null
        val m = x.sum() / x.size
        return sqrt(x.sumOf { (it - m) * (it - m) } / (x.size - 1))
    }

    /** Mean after dropping floor(share * n) values at each end; null when empty or when nothing is left. */
    fun trimmedMean(x: List<Double>, share: Double): Double? {
        if (x.isEmpty()) return null
        require(share in 0.0..0.5) { "share must be in 0..0.5" }
        val k = floor(share * x.size).toInt()
        val s = x.sorted()
        val kept = s.subList(k, s.size - k)
        return mean(kept)
    }
}
