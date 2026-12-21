package dev.ringlab.core.science.signal

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArtifactCorrectionTest {
    /**
     * A clean, physiologically smooth interval series (breathing and slower waves plus small noise). White-noise
     * intervals are not used here: with them the 5.2 x QD thresholds flag about 1% of beats as ectopic by chance.
     */
    private fun base(seed: Int = 11, n: Int = 200): DoubleArray {
        val rng = Random(seed)
        return DoubleArray(n) {
            800.0 + 30.0 * kotlin.math.sin(2 * Math.PI * it / 4.5) + 20.0 * kotlin.math.sin(2 * Math.PI * it / 37.0 + 1.0) +
                4.0 * SyntheticPpg.gaussian(rng)
        }
    }

    private fun correctRr(rr: DoubleArray) = ArtifactCorrection.correct(SyntheticPpg.beatTimes(rr, 1.0))

    private fun consistent(c: Corrected) {
        assertEquals(c.beatTimesS.size - 1, c.rrMs.size)
        assertEquals(c.rrMs.size, c.valid.size)
    }

    @Test
    fun cleanSeriesUntouched() {
        val rr = base()
        val c = correctRr(rr)
        consistent(c)
        assertEquals(0, c.correctedBeats)
        assertEquals(0, c.ectopicBeats)
        assertEquals(rr.size + 1, c.totalBeats)
        for (i in rr.indices) assertEquals(rr[i], c.rrMs[i], 1e-6)
        assertTrue(c.valid.all { it })
    }

    @Test
    fun missedBeatIsSplit() {
        val clean = base()
        val rr = (clean.take(100) + (clean[100] + clean[101]) + clean.drop(102)).toDoubleArray()
        val c = correctRr(rr)
        consistent(c)
        assertEquals(1, c.correctedBeats)
        assertEquals(0, c.ectopicBeats)
        assertEquals(rr.size + 1, c.totalBeats)
        assertEquals(rr.size + 1, c.rrMs.size)
        val half = (clean[100] + clean[101]) / 2
        assertEquals(half, c.rrMs[100], 1e-6)
        assertEquals(half, c.rrMs[101], 1e-6)
        assertEquals(c.beatTimesS[100] + half / 1000.0, c.beatTimesS[101], 1e-9)
    }

    @Test
    fun extraBeatIsMerged() {
        val clean = base()
        val total = clean[100]
        val rr = (clean.take(100) + listOf(total * 0.45, total * 0.55) + clean.drop(101)).toDoubleArray()
        val c = correctRr(rr)
        consistent(c)
        assertEquals(2, c.correctedBeats)
        assertEquals(rr.size - 1, c.rrMs.size)
        assertEquals(total, c.rrMs[100], 1e-6)
        assertEquals(clean[101], c.rrMs[101], 1e-6)
    }

    @Test
    fun ectopicPairReplacedByLocalMedian() {
        val clean = base()
        val rr = clean.copyOf()
        rr[100] = 520.0
        rr[101] = 1080.0
        val c = correctRr(rr)
        consistent(c)
        assertEquals(2, c.correctedBeats)
        assertEquals(2, c.ectopicBeats)
        val med = SignalMath.median(rr.copyOfRange(95, 106))!!
        assertEquals(med, c.rrMs[100], 1e-9)
        assertEquals(med, c.rrMs[101], 1e-9)
        // beat times are kept for an ectopic pair
        assertContentEquals(SyntheticPpg.beatTimes(rr, 1.0), c.beatTimesS)
        assertEquals(2.0 / (rr.size + 1), c.correctedShare, 1e-12)
        assertEquals(2.0 / (rr.size + 1), c.ectopicShare, 1e-12)
    }

    @Test
    fun longIntervalReplaced() {
        val clean = base()
        val rr = clean.copyOf()
        rr[100] = 1150.0
        rr[101] = 1150.0
        val c = correctRr(rr)
        consistent(c)
        assertEquals(1, c.correctedBeats)
        assertEquals(0, c.ectopicBeats)
        assertEquals(SignalMath.median(rr.copyOfRange(95, 106))!!, c.rrMs[100], 1e-9)
    }

    @Test
    fun outOfRangeIntervalsAreGapsNotInterpolated() {
        val clean = base()
        val rr = clean.copyOf()
        rr[50] = 3500.0
        rr[120] = 250.0
        val c = correctRr(rr)
        consistent(c)
        assertFalse(c.valid[50])
        assertFalse(c.valid[120])
        assertEquals(3500.0, c.rrMs[50], 1e-9)
        assertEquals(250.0, c.rrMs[120], 1e-9)
        assertEquals(2, c.valid.count { !it })
        assertEquals(0, c.correctedBeats)
    }

    @Test
    fun countsAddUpWithSeveralArtifacts() {
        val clean = base(n = 300)
        val list = clean.toMutableList()
        list[200] = 520.0; list[201] = 1080.0                    // ectopic pair: 2 corrected, 2 ectopic
        val t = list[150]; list[150] = t * 0.4; list.add(151, t * 0.6)   // extra beat: 2 corrected
        list[50] = list[50] + list[51]; list.removeAt(51)       // missed beat: 1 corrected
        val c = correctRr(list.toDoubleArray())
        consistent(c)
        assertEquals(5, c.correctedBeats)
        assertEquals(2, c.ectopicBeats)
        assertEquals(list.size + 1, c.totalBeats)
    }

    @Test
    fun tinyInputs() {
        val none = ArtifactCorrection.correct(DoubleArray(0))
        assertEquals(0, none.totalBeats)
        val one = ArtifactCorrection.correct(doubleArrayOf(1.0))
        assertEquals(1, one.totalBeats)
        assertEquals(0, one.rrMs.size)
        val two = ArtifactCorrection.correct(doubleArrayOf(1.0, 1.8))
        assertEquals(800.0, two.rrMs[0], 1e-9)
        assertTrue(two.valid[0])
    }
}
