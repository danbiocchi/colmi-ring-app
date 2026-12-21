package dev.ringlab.core.science.signal

import dev.ringlab.core.science.Baseline
import dev.ringlab.core.science.BaselineState
import java.io.File
import kotlin.math.abs
import kotlin.math.ln
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActivationTest {
    private val fs = 25.0

    private fun spotPpg(seconds: Double, meanRr: Double, rmssd: Double, seed: Int): Pair<DoubleArray, DoubleArray> {
        val rng = Random(seed)
        val rr = SyntheticPpg.rrWithRmssd((seconds * 1000 / meanRr).toInt() + 2, meanRr, rmssd, rng)
        return SyntheticPpg.ppg(SyntheticPpg.beatTimes(rr, 0.4), fs, seconds, rng, 0.01) to rr
    }

    @Test
    fun validSpotOf120Seconds() {
        val (ppg, _) = spotPpg(120.0, 800.0, 40.0, 1)
        val s = ActivationCalc.spot(ppg, SyntheticPpg.stillAccel(ppg.size, Random(1)), fs, 0.0)
        assertTrue(s.valid, s.reason)
        assertEquals(75.0, s.meanHr!!, 1.5)
        assertTrue(abs(s.lnRmssd!! - ln(40.0)) < 0.2, "ln rmssd ${s.lnRmssd}")
        assertTrue(s.beats >= 140)
        assertTrue(s.validBeatShare >= 0.8)
    }

    @Test
    fun spotRules() {
        val (short, _) = spotPpg(59.0, 800.0, 40.0, 2)
        assertEquals(ActivationCalc.R_SHORT, ActivationCalc.spot(short, null, fs, 0.0).reason)
        // 60 s at 75 bpm gives about 75 beats: valid
        val (minimum, _) = spotPpg(60.0, 800.0, 40.0, 3)
        assertTrue(ActivationCalc.spot(minimum, null, fs, 0.0).valid)
        // 70 s at 40 bpm: under 50 beats
        val (slow, _) = spotPpg(70.0, 1500.0, 40.0, 4)
        val s = ActivationCalc.spot(slow, null, fs, 0.0)
        assertFalse(s.valid)
        assertEquals(ActivationCalc.R_BEATS, s.reason)
        // motion
        val (ppg, _) = spotPpg(120.0, 800.0, 40.0, 5)
        val moved = ActivationCalc.spot(ppg, SyntheticPpg.movingAccel(ppg.size, Random(5)), fs, 0.0)
        assertEquals(HrvCalc.R_MOTION, moved.reason)
        assertNull(moved.meanHr)
    }

    @Test
    fun spotWithManyArtifactsIsInvalid() {
        val (clean, _) = spotPpg(120.0, 800.0, 40.0, 6)
        val ppg = SyntheticPpg.dropout(clean, fs, 40.0, 70.0)   // 30 s without pulses: about 25% of the spot
        val s = ActivationCalc.spot(ppg, null, fs, 0.0)
        assertFalse(s.valid)
        assertEquals(ActivationCalc.R_VALID, s.reason)
        assertTrue(s.validBeatShare < 0.8)
    }

    @Test
    fun binsAreThreeHours() {
        assertEquals(0, ActivationCalc.bin(0))
        assertEquals(0, ActivationCalc.bin(179))
        assertEquals(1, ActivationCalc.bin(180))
        assertEquals(7, ActivationCalc.bin(1439))
        assertEquals(0, ActivationCalc.bin(1440))
        assertEquals(7, ActivationCalc.bin(-1))
    }

    @Test
    fun binBaselineNeeds14Spots() {
        val b13 = ActivationCalc.binBaseline(List(13) { 60.0 + it }, ActivationCalc.FLOOR_HR)
        assertEquals(BaselineState.NONE, b13.state)
        assertNull(b13.median)
        val b14 = ActivationCalc.binBaseline(List(14) { 60.0 + it }, ActivationCalc.FLOOR_HR)
        assertEquals(66.5, b14.median!!, 1e-12)
        assertEquals(1.4826 * 3.5, b14.robustSd!!, 1e-9)
        val flat = ActivationCalc.binBaseline(List(20) { 3.5 }, ActivationCalc.FLOOR_LN_RMSSD)
        assertEquals(0.05, flat.robustSd!!, 1e-12)
        assertTrue(flat.madFloor)
    }

    private fun spot(hr: Double, ln: Double) = ActivationSpot(0.0, true, null, hr, ln, 120, 1.0)
    private val hrB = Baseline(BaselineState.PROVISIONAL, 20, 60.0, 4.0, false, 4.0)
    private val lnB = Baseline(BaselineState.PROVISIONAL, 20, 3.6, 0.2, false, 0.2)

    @Test
    fun activationFormulaAndLevels() {
        // z(HR) = +2, z(ln) = -1 -> (2 + 1) / 2 = 1.5 elevated
        val up = ActivationCalc.activation(spot(68.0, 3.4), hrB, lnB)
        assertEquals(1.5, up.value!!, 1e-12)
        assertEquals(ActivationLevel.ELEVATED, up.level)
        // exactly 1.0 is not above 1.0
        val edge = ActivationCalc.activation(spot(68.0, 3.6), hrB, lnB)
        assertEquals(1.0, edge.value!!, 1e-12)
        assertEquals(ActivationLevel.USUAL, edge.level)
        // z(HR) = -1, z(ln) = +1 -> -1 calm; -0.5 exactly is usual
        assertEquals(ActivationLevel.CALM, ActivationCalc.activation(spot(56.0, 3.8), hrB, lnB).level)
        assertEquals(ActivationLevel.USUAL, ActivationCalc.activation(spot(56.0, 3.6), hrB, lnB).level)
    }

    @Test
    fun noValueWithoutABinBaselineOrAValidSpot() {
        val none = Baseline(BaselineState.NONE, 13, null, null, false, null)
        assertNull(ActivationCalc.activation(spot(68.0, 3.4), none, lnB).value)
        assertNull(ActivationCalc.activation(spot(68.0, 3.4), hrB, null).value)
        assertEquals(ActivationCalc.R_NO_BASELINE, ActivationCalc.activation(spot(68.0, 3.4), null, lnB).reason)
        val thin = Baseline(BaselineState.PROVISIONAL, 10, 60.0, 4.0, false, 4.0)
        assertNull(ActivationCalc.activation(spot(68.0, 3.4), thin, lnB).value)
        val bad = ActivationSpot(0.0, false, HrvCalc.R_MOTION, null, null, 0, 0.0)
        assertEquals(ActivationCalc.R_INVALID_SPOT, ActivationCalc.activation(bad, hrB, lnB).reason)
    }

    @Test
    fun theWordStressIsNotUsedInSignalTexts() {
        val dir = File("src/main/kotlin/dev/ringlab/core/science/signal")
        val literal = Regex("\"([^\"\\\\]|\\\\.)*\"")
        for (f in dir.listFiles()!!.filter { it.extension == "kt" }) {
            for (m in literal.findAll(f.readText())) {
                assertFalse(m.value.contains("stress", ignoreCase = true), "${f.name}: ${m.value}")
            }
        }
    }
}
