package dev.ringlab.core.science

import kotlin.random.Random

data class TagEffect(val tagged: Int, val comparison: Int, val diff: Double?, val ciLow: Double?, val ciHigh: Double?,
    val reportable: Boolean)

/**
 * Difference of means between tagged nights and a comparison group, with a bootstrap 99% interval.
 * 99% because each tag is tested against several metrics [D].
 *
 * A percentile bootstrap with few tagged nights under-covers (with 5 tagged nights about 6% of null effects
 * looked "reportable"), so an effect is reportable only when the interval excludes 0 AND a two-sided
 * permutation test gives p < 0.01, with at least [MIN_EACH] nights in each group. The permutation test is
 * exact under the null of no difference, so chance findings stay near 1 in 100 per tag and metric.
 */
object TagEffectCalc {
    const val MIN_EACH = 10
    const val RESAMPLES = 5_000
    const val PERMUTATIONS = 5_000
    const val LOW_P = 0.005
    const val HIGH_P = 0.995
    const val MAX_P = 0.01
    /** The seed the engine passes, so results are reproducible. */
    const val SEED = 12345

    fun compute(tagged: List<Double>, comparison: List<Double>, rng: Random): TagEffect {
        val a = tagged.filter { !it.isNaN() }
        val b = comparison.filter { !it.isNaN() }
        if (a.size < MIN_EACH || b.size < MIN_EACH) return TagEffect(a.size, b.size, null, null, null, false)
        val diff = a.average() - b.average()
        val diffs = ArrayList<Double>(RESAMPLES)
        repeat(RESAMPLES) { diffs.add(resampleMean(a, rng) - resampleMean(b, rng)) }
        val lo = Stats.percentile(diffs, LOW_P)!!
        val hi = Stats.percentile(diffs, HIGH_P)!!
        val p = permutationP(a, b, diff, rng)
        return TagEffect(a.size, b.size, diff, lo, hi, (lo > 0.0 || hi < 0.0) && p < MAX_P)
    }

    /** Two-sided permutation p-value of the difference of means, (count + 1) / (permutations + 1). */
    fun permutationP(a: List<Double>, b: List<Double>, observed: Double, rng: Random): Double {
        val pooled = (a + b).toDoubleArray()
        val na = a.size
        val total = pooled.sum()
        val target = kotlin.math.abs(observed) - 1e-12
        var extreme = 0
        repeat(PERMUTATIONS) {
            // partial Fisher-Yates: the first na positions become the "tagged" group
            var sa = 0.0
            for (i in 0 until na) {
                val j = i + rng.nextInt(pooled.size - i)
                val t = pooled[i]; pooled[i] = pooled[j]; pooled[j] = t
                sa += pooled[i]
            }
            val d = sa / na - (total - sa) / (pooled.size - na)
            if (kotlin.math.abs(d) >= target) extreme++
        }
        return (extreme + 1).toDouble() / (PERMUTATIONS + 1)
    }

    private fun resampleMean(x: List<Double>, rng: Random): Double {
        var s = 0.0
        repeat(x.size) { s += x[rng.nextInt(x.size)] }
        return s / x.size
    }
}
