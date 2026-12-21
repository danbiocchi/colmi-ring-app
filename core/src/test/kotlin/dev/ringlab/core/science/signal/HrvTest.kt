package dev.ringlab.core.science.signal

import dev.ringlab.core.science.Baseline
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.MetricStatus
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HrvTest {
    private val fs = 25.0

    /** RMSSD of the true intervals whose both beats fall inside the 300 s window. */
    private fun trueRmssd(rr: DoubleArray, t0: Double = 0.4): Double {
        val t = SyntheticPpg.beatTimes(rr, t0)
        val inside = rr.indices.filter { t[it + 1] < 300.0 }.map { rr[it] }.toDoubleArray()
        return SyntheticPpg.rmssd(inside)
    }

    @Test
    fun knownRmssdRecoveredWithin15PercentAt25Hz() {
        for (target in listOf(20.0, 40.0, 80.0)) {
            for (seed in listOf(1, 2, 3)) {
                val (ppg, rr) = SyntheticPpg.window(target, seed)
                val w = HrvCalc.window(ppg, SyntheticPpg.stillAccel(ppg.size, Random(seed)), fs, 0.0)
                assertTrue(w.valid, "rmssd $target seed $seed: ${w.reason}")
                val truth = trueRmssd(rr)
                val got = w.rmssdMs!!
                assertTrue(abs(got - truth) / truth <= 0.15, "target $target seed $seed: truth $truth got $got")
                assertEquals(ln(got), w.lnRmssd!!, 1e-12)
                assertNull(w.reason)
                assertNotNull(w.sdnnMs)
                assertEquals(1000.0, w.meanRrMs!!, 15.0)
                assertEquals(60.0, w.meanHr!!, 1.0)
            }
        }
    }

    @Test
    fun noAccelerometerSkipsTheGateWithANote() {
        val (ppg, _) = SyntheticPpg.window(40.0, 4)
        val w = HrvCalc.window(ppg, null, fs, 600.0)
        assertTrue(w.valid)
        assertEquals(HrvCalc.NOTE_NO_ACCEL, w.reason)
        assertEquals(600.0, w.startS)
    }

    @Test
    fun rejectedOnMotion() {
        val (ppg, _) = SyntheticPpg.window(40.0, 5)
        val w = HrvCalc.window(ppg, SyntheticPpg.movingAccel(ppg.size, Random(1)), fs, 0.0)
        assertFalse(w.valid)
        assertEquals(HrvCalc.R_MOTION, w.reason)
        assertNull(w.rmssdMs)
        assertNull(w.lnRmssd)
    }

    @Test
    fun motionIndexUsesPerAxisDifferences() {
        // A pure rotation keeps |a| = 1 but moves every axis: the index must see it.
        val n = 100
        val x = DoubleArray(n) { kotlin.math.cos(it * 0.1) }
        val y = DoubleArray(n) { kotlin.math.sin(it * 0.1) }
        val z = DoubleArray(n)
        val m = HrvCalc.motionIndex(arrayOf(x, y, z))
        assertEquals(2 * kotlin.math.sin(0.05), m, 1e-9)
        assertEquals(0.0, HrvCalc.motionIndex(arrayOf(DoubleArray(5) { 0.1 }, DoubleArray(5), DoubleArray(5) { 1.0 })), 1e-12)
        assertTrue(HrvCalc.motionIndex(arrayOf(doubleArrayOf(1.0), doubleArrayOf(1.0), doubleArrayOf(1.0))).isNaN())
    }

    @Test
    fun rejectedOnOver5PercentCorrected() {
        val rng = Random(8)
        val rr = SyntheticPpg.rrWithRmssd(305, 1000.0, 30.0, rng)
        var k = 10
        while (k < rr.size - 1) { rr[k] = 600.0; rr[k + 1] = 1400.0; k += 30 }   // 2 of every 30 beats: about 6.7%
        val ppg = SyntheticPpg.ppg(SyntheticPpg.beatTimes(rr, 0.4), fs, 300.0, rng, 0.01)
        val w = HrvCalc.window(ppg, null, fs, 0.0)
        assertFalse(w.valid)
        assertEquals(HrvCalc.R_CORRECTED, w.reason)
        assertTrue(w.correctedShare > 0.05, "corrected ${w.correctedShare}")
        assertTrue(w.ectopicShare > 0.05)
    }

    @Test
    fun rejectedOnOver20PercentUnusable() {
        val (ppg, _) = SyntheticPpg.window(40.0, 9)
        val dropped = SyntheticPpg.dropout(ppg, fs, 100.0, 175.0)
        val w = HrvCalc.window(dropped, null, fs, 0.0)
        assertFalse(w.valid)
        assertEquals(HrvCalc.R_UNUSABLE, w.reason)
        assertTrue(w.unusableShare > 0.2, "unusable ${w.unusableShare}")
        // a short drop stays valid
        val small = HrvCalc.window(SyntheticPpg.dropout(ppg, fs, 100.0, 130.0), null, fs, 0.0)
        assertTrue(small.valid, "${small.reason} unusable ${small.unusableShare}")
        assertTrue(small.unusableShare in 0.05..0.2)
    }

    @Test
    fun rejectedOnTooFewBeatsAndLowRate() {
        val (ppg, _) = SyntheticPpg.window(40.0, 10)
        val w = HrvCalc.window(ppg.copyOf(ppg.size / 3), null, fs, 0.0)   // 100 s: about 100 beats
        assertFalse(w.valid)
        assertEquals(HrvCalc.R_BEATS, w.reason)
        val slow = HrvCalc.window(DoubleArray(2700) { 0.0 }, null, 9.0, 0.0)
        assertFalse(slow.valid)
        assertEquals(HrvCalc.R_RATE, slow.reason)
    }

    private fun valid(ln: Double, ectopic: Double = 0.0, corrected: Double = 0.0, start: Double = 0.0) =
        HrvWindow(start, true, null, exp(ln), ln, 50.0, 1000.0, 60.0, 300, corrected, ectopic, 0.02)

    private fun invalid(start: Double = 0.0) =
        HrvWindow(start, false, HrvCalc.R_MOTION, null, null, null, null, null, 300, 0.0, 0.0, 0.02)

    @Test
    fun nightIsMedianOfSixValidWindows() {
        val lns = listOf(3.0, 3.4, 3.1, 3.8, 3.2, 3.3)
        val night = HrvCalc.night(lns.map { valid(it) } + invalid(), null)
        assertEquals(MetricStatus.OK, night.status)
        assertEquals((3.2 + 3.3) / 2, night.lnRmssd!!, 1e-12)
        assertEquals(exp(night.lnRmssd!!), night.rmssdMs!!, 1e-9)
        assertEquals(6, night.validWindows)
        assertEquals(7, night.windows)
        assertNull(night.reason)
    }

    @Test
    fun fiveValidWindowsAreInsufficient() {
        val night = HrvCalc.night(List(5) { valid(3.5) } + List(4) { invalid() }, null)
        assertEquals(MetricStatus.INSUFFICIENT, night.status)
        assertNull(night.lnRmssd)
        assertNull(night.rmssdMs)
        assertEquals(5, night.validWindows)
        assertEquals(MetricStatus.NO_DATA, HrvCalc.night(emptyList(), null).status)
    }

    @Test
    fun irregularGuardOnEctopicShare() {
        // 2 of 6 windows (one third) with ectopic share over 2% -> not interpreted
        val ws = List(4) { valid(3.5) } + List(2) { valid(3.5, ectopic = 0.03) }
        val night = HrvCalc.night(ws, null)
        assertEquals(MetricStatus.NOT_INTERPRETED, night.status)
        assertEquals(HrvCalc.TEXT_NOT_INTERPRETED, night.reason)
        assertNull(night.lnRmssd)
        // 1 of 6 is under one third -> OK
        val ok = HrvCalc.night(List(5) { valid(3.5) } + valid(3.5, ectopic = 0.03), null)
        assertEquals(MetricStatus.OK, ok.status)
        // exactly 2% is not over 2%
        assertEquals(MetricStatus.OK, HrvCalc.night(List(6) { valid(3.5, ectopic = 0.02) }, null).status)
    }

    @Test
    fun irregularGuardOnHighValueWithCorrections() {
        val b = Baseline(BaselineState.ESTABLISHED, 40, 3.5, 0.1, false, 0.1)
        val high = List(6) { valid(3.9, corrected = 0.04) }
        assertEquals(MetricStatus.NOT_INTERPRETED, HrvCalc.night(high, b).status)
        // same value, few corrections -> OK
        assertEquals(MetricStatus.OK, HrvCalc.night(List(6) { valid(3.9, corrected = 0.02) }, b).status)
        // not above median + 3 robust SD -> OK
        assertEquals(MetricStatus.OK, HrvCalc.night(List(6) { valid(3.79, corrected = 0.04) }, b).status)
        // no baseline (state NONE) -> rule not applied
        val none = Baseline(BaselineState.NONE, 3, null, null, false, null)
        assertEquals(MetricStatus.OK, HrvCalc.night(high, none).status)
        assertEquals(MetricStatus.OK, HrvCalc.night(high, null).status)
    }

    @Test
    fun noFrequencyDomainHrvInTheSignalPackage() {
        val dir = File("src/main/kotlin/dev/ringlab/core/science/signal")
        assertTrue(dir.isDirectory, "run from the :core module folder")
        val banned = Regex("""\b(LF|HF|lf|hf|Lf|Hf)\b|LF/HF|lfhf|LfHf|lowFrequencyPower|highFrequencyPower""")
        for (f in dir.listFiles()!!.filter { it.extension == "kt" }) {
            val hit = banned.find(f.readText())
            assertNull(hit, "${f.name} mentions ${hit?.value}")
        }
    }
}
