package dev.ringlab.core.science

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tag effects ([TagEffectCalc]): seeded, and reportable only with enough samples. */
class TagEffectTest {
    private fun rng() = Random(TagEffectCalc.SEED)

    @Test
    fun deterministicWithTheSeed() {
        val tagged = listOf(55.0, 56.0, 57.0, 54.0, 58.0, 56.0, 55.5, 56.5, 57.5, 54.5)
        val other = (0 until 31).map { 52.0 + (it % 4) - 1.5 }
        val a = TagEffectCalc.compute(tagged, other, rng())
        val b = TagEffectCalc.compute(tagged, other, rng())
        assertEquals(a, b)
        assertEquals(tagged.average() - other.average(), a.diff!!, 1e-12)
        assertTrue(a.reportable)
        assertTrue(a.ciLow!! > 0 && a.ciHigh!! > a.ciLow!!)
        assertEquals(10, a.tagged)
        assertEquals(31, a.comparison)
    }

    @Test
    fun underTenNotReportable() {
        val r = TagEffectCalc.compute((0 until 9).map { 60.0 + it }, (1..20).map { 50.0 }, rng())
        assertFalse(r.reportable)
        assertNull(r.diff)
        assertFalse(TagEffectCalc.compute((1..20).map { 60.0 }, (0 until 9).map { 50.0 }, rng()).reportable)
    }

    @Test
    fun anEffectInside95ButNot99IsNotReportable() {
        // Search a deterministic family of samples for one whose 95% interval excludes 0 and whose 99% interval does not.
        var found = false
        for (shift in 1..40) {
            val s = shift * 0.1
            val tagged = listOf(-1.0, 0.0, 1.0, 2.0, -2.0, 0.5, -0.5, 1.5, -1.5, 0.0).map { it * 2 + s }
            val other = listOf(-1.0, 0.0, 1.0, 2.0, -2.0, 0.5, -0.5, 1.5, -1.5, 0.0, 1.0, -1.0).map { it * 2 }
            val r = TagEffectCalc.compute(tagged, other, rng())
            val diffs = bootstrapDiffs(tagged, other)
            val lo95 = Stats.percentile(diffs, 0.025)!!
            val hi95 = Stats.percentile(diffs, 0.975)!!
            if ((lo95 > 0 || hi95 < 0) && !(r.ciLow!! > 0 || r.ciHigh!! < 0)) {
                assertFalse(r.reportable, "shift $s: 95% excludes 0 but 99% does not")
                found = true
                break
            }
        }
        assertTrue(found, "the family should contain such a case")
    }

    @Test
    fun falseFindingsStayNearOnePercentAtTheMinimum() {
        // no real effect: both groups from the same normal distribution, at the minimum sample size
        val data = java.util.Random(777)
        val r = Random(4242)
        val trials = 400
        var reportable = 0
        repeat(trials) {
            val tagged = (0 until TagEffectCalc.MIN_EACH).map { 54.0 + 2.0 * data.nextGaussian() }
            val other = (0 until 30).map { 54.0 + 2.0 * data.nextGaussian() }
            if (TagEffectCalc.compute(tagged, other, r).reportable) reportable++
        }
        assertTrue(reportable.toDouble() / trials <= 0.025, "false-reportable rate ${reportable.toDouble() / trials}")
    }

    @Test
    fun aRealEffectIsFound() {
        val data = java.util.Random(99)
        val tagged = (0 until 12).map { 57.0 + 1.5 * data.nextGaussian() }
        val other = (0 until 30).map { 54.0 + 1.5 * data.nextGaussian() }
        assertTrue(TagEffectCalc.compute(tagged, other, rng()).reportable)
    }

    /** The same resampling as TagEffectCalc with the same seed. */
    private fun bootstrapDiffs(a: List<Double>, b: List<Double>): List<Double> {
        val r = rng()
        fun m(x: List<Double>): Double { var s = 0.0; repeat(x.size) { s += x[r.nextInt(x.size)] }; return s / x.size }
        return (0 until TagEffectCalc.RESAMPLES).map { m(a) - m(b) }
    }
}
