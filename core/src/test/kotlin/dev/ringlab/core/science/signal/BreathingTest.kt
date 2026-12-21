package dev.ringlab.core.science.signal

import dev.ringlab.core.science.MetricStatus
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BreathingTest {
    private val fs = 25.0

    private fun night(windows: Int, seed: Int, respHz: Double, respAmpMs: Double, noiseSdMs: Double): List<WindowAnalysis> {
        val rng = Random(seed)
        return (0 until windows).map { w ->
            val rr = SyntheticPpg.rrWithBreathing(302.0, 900.0, respHz, respAmpMs, noiseSdMs, rng)
            val ppg = SyntheticPpg.ppg(SyntheticPpg.beatTimes(rr, 0.4), fs, 300.0, rng, 0.01)
            HrvCalc.analyse(ppg, null, fs, w * 300.0)
        }
    }

    @Test
    fun quarterHertzModulationGives15PerMinute() {
        for (seed in listOf(1, 2)) {
            val ws = night(8, seed, 0.25, 40.0, 8.0)
            assertTrue(ws.all { it.window.valid }, ws.map { it.window.reason }.toString())
            val b = BreathingCalc.night(ws)
            assertEquals(MetricStatus.OK, b.status, "seed $seed snr ${b.snr}")
            assertEquals(15.0, b.breathsPerMin!!, 1.0)
            assertTrue(b.snr!! >= BreathingCalc.MIN_SNR)
            assertEquals(8, b.windowsUsed)
            assertEquals(1.0, b.shareUsed, 1e-12)
        }
    }

    @Test
    fun otherRatesAreFound() {
        val b = BreathingCalc.night(night(8, 3, 0.2, 40.0, 8.0))
        assertEquals(MetricStatus.OK, b.status)
        assertEquals(12.0, b.breathsPerMin!!, 1.0)
    }

    @Test
    fun noiseOnlyGivesNoEstimate() {
        // Two hours of 5-minute windows of white interval noise. (With only 6-8 windows the SNR >= 2.5 rule
        // still lets an occasional noise peak through; a full night averages far more windows.)
        for (seed in listOf(4, 5, 6)) {
            val ws = night(24, seed, 0.25, 0.0, 30.0)
            assertTrue(ws.count { it.window.valid } >= 6)
            val b = BreathingCalc.night(ws)
            assertEquals(MetricStatus.INSUFFICIENT, b.status, "seed $seed snr ${b.snr} peak ${b.peakHz}")
            assertNull(b.breathsPerMin)
            assertEquals(BreathingCalc.R_LOW_SNR, b.reason)
        }
    }

    @Test
    fun fewerThanSixWindowsGiveNoEstimate() {
        val ws = night(5, 7, 0.25, 40.0, 8.0)
        val b = BreathingCalc.night(ws)
        assertEquals(MetricStatus.INSUFFICIENT, b.status)
        assertNull(b.breathsPerMin)
        assertEquals(5, b.windowsUsed)
        assertEquals(BreathingCalc.R_FEW_WINDOWS, b.reason)
        assertEquals(MetricStatus.NO_DATA, BreathingCalc.night(emptyList()).status)
    }

    @Test
    fun invalidWindowsDoNotContributeAndShareIsReported() {
        val good = night(6, 8, 0.25, 40.0, 8.0)
        val rng = Random(9)
        val moving = night(3, 10, 0.25, 40.0, 8.0).map { a ->
            // same signal, but rejected on motion
            val ppgLen = 300 * 25
            WindowAnalysis(HrvCalc.window(DoubleArray(ppgLen) { kotlin.math.sin(it * 0.25) }, SyntheticPpg.movingAccel(ppgLen, rng), fs, a.window.startS), a.corrected)
        }
        assertTrue(moving.none { it.window.valid })
        val b = BreathingCalc.night(good + moving)
        assertEquals(6, b.windowsUsed)
        assertEquals(9, b.windows)
        assertEquals(6.0 / 9.0, b.shareUsed, 1e-12)
        assertEquals(MetricStatus.OK, b.status)
    }

    @Test
    fun gridIsPointOneToPointFiveInHalfCentiHertz() {
        assertEquals(81, BreathingCalc.GRID.size)
        assertEquals(0.10, BreathingCalc.GRID.first(), 1e-12)
        assertEquals(0.50, BreathingCalc.GRID.last(), 1e-12)
    }
}
