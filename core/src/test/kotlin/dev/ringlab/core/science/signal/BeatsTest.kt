package dev.ringlab.core.science.signal

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BeatsTest {
    private val fs = 25.0

    /** Mean absolute timing error (ms) of detected beats matched to the true beats, plus the match count. */
    private fun timingError(interpolate: Boolean, seed: Int): Pair<Double, Int> {
        val rng = Random(seed)
        val rr = SyntheticPpg.rrWithRmssd(300, 950.0, 40.0, rng)
        val truth = SyntheticPpg.beatTimes(rr, 0.73)
        val x = SyntheticPpg.ppg(truth, fs, 280.0)
        val beats = BeatDetector.detect(Filters.bandpass(x, fs), fs, interpolate)
        var sum = 0.0
        var matched = 0
        for (b in beats) {
            if (b.timeS < 2.0 || b.timeS > 278.0) continue
            val nearest = truth.minBy { abs(it - b.timeS) }
            val err = abs(nearest - b.timeS) * 1000.0
            assertTrue(err < 100.0, "beat at ${b.timeS} has no true beat near it")
            sum += err
            matched++
        }
        return sum / matched to matched
    }

    @Test
    fun interpolatedTimesWithin5MsAndAtLeastTwiceBetter() {
        for (seed in listOf(1, 2, 3)) {
            val (withInterp, n) = timingError(true, seed)
            val (without, _) = timingError(false, seed)
            assertTrue(n > 270, "found $n beats")
            assertTrue(withInterp < 5.0, "interpolated error $withInterp ms")
            assertTrue(without in 6.0..14.0, "uninterpolated error $without ms (about 10 expected)")
            assertTrue(withInterp * 2.0 <= without, "interpolation $withInterp vs none $without")
        }
    }

    @Test
    fun oneBeatPerPulse() {
        val rr = DoubleArray(40) { 800.0 }
        val truth = SyntheticPpg.beatTimes(rr, 1.0)
        val x = SyntheticPpg.ppg(truth, fs, 34.0, Random(5), noiseSd = 0.02)
        val beats = BeatDetector.detect(Filters.bandpass(x, fs), fs)
        val inside = truth.count { it > 0.5 && it < 33.5 }
        assertEquals(inside, beats.size)
    }

    @Test
    fun noBeatsBelow10Hz() {
        val truth = SyntheticPpg.beatTimes(DoubleArray(30) { 1000.0 })
        val x = SyntheticPpg.ppg(truth, 9.0, 30.0)
        assertTrue(BeatDetector.detect(x, 9.0).isEmpty())
        assertTrue(BeatDetector.detect(x, 9.99).isEmpty())
    }

    @Test
    fun parabolaOffsetRules() {
        assertEquals(0.0, BeatDetector.parabolicOffset(1.0, 2.0, 1.0), 1e-12)
        assertEquals(1.0 / 6.0, BeatDetector.parabolicOffset(1.0, 2.0, 1.5), 1e-12)
        // vertex of y = -(t - 0.2)^2 sampled at -1, 0, 1
        val f = { t: Double -> -(t - 0.2) * (t - 0.2) }
        assertEquals(0.2, BeatDetector.parabolicOffset(f(-1.0), f(0.0), f(1.0)), 1e-12)
        // flat denominator and |delta| > 0.5 give 0
        assertEquals(0.0, BeatDetector.parabolicOffset(1.0, 1.0, 1.0), 0.0)
        assertEquals(0.0, BeatDetector.parabolicOffset(0.0, 1.0, 1.5), 0.0)
    }
}
