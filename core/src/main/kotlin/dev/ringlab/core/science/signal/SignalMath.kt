package dev.ringlab.core.science.signal

import dev.ringlab.core.science.Stats
import kotlin.math.floor

/**
 * DoubleArray adapters for the raw-PPG pipeline over [Stats], so every formula
 * has one implementation. Only [percentileSorted] is local: an index lookup on input that is already
 * sorted, which [Stats] has no form of (same interpolation rule as [Stats.percentile]).
 */
internal object SignalMath {
    /** Linear interpolation at position p * (n - 1) of the sorted values; null when empty. */
    fun percentile(x: DoubleArray, p: Double): Double? = Stats.percentile(x.asList(), p.coerceIn(0.0, 1.0))

    /** [percentile] on values the caller has already sorted ascending (no copy, no sort). */
    fun percentileSorted(s: DoubleArray, p: Double): Double {
        if (s.size == 1) return s[0]
        val pos = p.coerceIn(0.0, 1.0) * (s.size - 1)
        val lo = floor(pos).toInt()
        val hi = minOf(lo + 1, s.size - 1)
        return s[lo] + (s[hi] - s[lo]) * (pos - lo)
    }

    fun median(x: DoubleArray): Double? = Stats.median(x.asList())

    fun median(x: List<Double>): Double? = Stats.median(x)

    /** Quartile deviation (Q3 - Q1) / 2. */
    fun quartileDeviation(x: DoubleArray): Double {
        if (x.isEmpty()) return 0.0
        val l = x.asList()
        return (Stats.percentile(l, 0.75)!! - Stats.percentile(l, 0.25)!!) / 2.0
    }

    fun mean(x: DoubleArray): Double? = Stats.mean(x.asList())

    /** Sample SD (n - 1); null when n < 2. */
    fun sd(x: DoubleArray): Double? = Stats.sd(x.asList())

    /** 1.4826 x median absolute deviation; null when empty. */
    fun robustSd(x: DoubleArray): Double? = Stats.robustSd(x.asList())
}
