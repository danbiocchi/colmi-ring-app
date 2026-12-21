package dev.ringlab.core.science.signal

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FiltersTest {
    private val fs = 25.0

    private fun sine(f: Double, seconds: Double = 60.0) = DoubleArray((seconds * fs).toInt()) { sin(2 * PI * f * it / fs) }

    /** RMS over the middle half, so edge effects do not count. */
    private fun midRms(x: DoubleArray): Double {
        val a = x.size / 4
        val b = 3 * x.size / 4
        var ss = 0.0
        for (i in a until b) ss += x[i] * x[i]
        return sqrt(ss / (b - a))
    }

    private fun gainDb(f: Double): Double {
        val x = sine(f)
        return 20 * log10(midRms(Filters.bandpass(x, fs)) / midRms(x))
    }

    @Test
    fun passesPulseBand() {
        assertTrue(gainDb(1.2) > -1.0, "1.2 Hz gain ${gainDb(1.2)} dB")
    }

    @Test
    fun attenuatesOutOfBandByAtLeast20Db() {
        assertTrue(gainDb(0.1) <= -20.0, "0.1 Hz gain ${gainDb(0.1)} dB")
        assertTrue(gainDb(8.0) <= -20.0, "8 Hz gain ${gainDb(8.0)} dB")
    }

    @Test
    fun zeroPhaseKeepsPeakPositions() {
        val rng = Random(7)
        val rr = SyntheticPpg.rrWithRmssd(60, 900.0, 40.0, rng)
        val beats = SyntheticPpg.beatTimes(rr, 1.0)
        val x = SyntheticPpg.ppg(beats, fs, 50.0, wander = 0.0)
        val y = Filters.bandpass(x, fs)
        // Raw local maxima of the clean pulse train vs the filtered signal, away from the ends.
        for (tb in beats.filter { it > 3.0 && it < 47.0 }) {
            val c = Math.round(tb * fs).toInt()
            val rawPeak = (c - 3..c + 3).maxBy { x[it] }
            val filtPeak = (c - 5..c + 5).maxBy { y[it] }
            assertTrue(kotlin.math.abs(rawPeak - filtPeak) <= 1, "peak at $tb s: raw $rawPeak, filtered $filtPeak")
        }
    }

    @Test
    fun shortInputComesBackUnchangedAndNotOk() {
        val x = DoubleArray(49) { it.toDouble() }   // under 2 s at 25 Hz
        val r = Filters.bandpassChecked(x, fs)
        assertFalse(r.ok)
        assertContentEquals(x, r.signal)
        assertTrue(Filters.bandpassChecked(DoubleArray(50) { sin(it * 0.7) }, fs).ok)
    }

    @Test
    fun twoAndAHalfSecondsAreFilteredWithAShorterPad() {
        // 62 samples at 25 Hz: the 3 s pad (75 samples) would index past the array; it is cut to n - 1 (missed finding S12)
        val x = DoubleArray(62) { sin(2 * PI * 1.2 * it / fs) }
        val r = Filters.bandpassChecked(x, fs)
        assertTrue(r.ok)
        assertEquals(62, r.signal.size)
        assertTrue(r.signal.all { it.isFinite() })
    }

    @Test
    fun rateTooLowForTheLowPassIsNotOk() {
        assertFalse(Filters.bandpassChecked(DoubleArray(100) { sin(it * 0.7) }, 8.0).ok)
    }

    @Test
    fun biquadCoefficientsMatchRbjForm() {
        val lp = Filters.lowPass(4.0, 25.0)
        // DC gain of a low-pass is 1; Nyquist gain of a high-pass is 1.
        assertEquals(1.0, (lp.b0 + lp.b1 + lp.b2) / (1 + lp.a1 + lp.a2), 1e-12)
        val hp = Filters.highPass(0.5, 25.0)
        assertEquals(1.0, (hp.b0 - hp.b1 + hp.b2) / (1 - hp.a1 + hp.a2), 1e-12)
        assertEquals(0.0, hp.b0 + hp.b1 + hp.b2, 1e-12)
    }
}
