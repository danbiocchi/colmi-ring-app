package dev.ringlab.core.science.night

import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.HrPoint
import dev.ringlab.core.science.LocalMin
import dev.ringlab.core.science.MetricStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Nightly resting HR. */
class NightlyHrTest {
    private val onset = at(D, 0)
    private val wake = at(D, 6)

    private fun window(grade: Grade = Grade.B, gapMin: Int = 0) = SleepWindow(
        onset = onset, wake = wake, onsetUncMin = 60, wakeUncMin = 60, tibMin = 360, gapMin = gapMin,
        asleepHighMin = null, asleepLowMin = null, source = "app", hrConfirmed = grade == Grade.B, edgeDisagrees = false,
        grade = grade, stillStart = onset, stillEnd = wake, vendorStart = null, vendorEnd = null,
    )

    private val allStill: Map<Long, HourState> = (hourOf(D, 0)..hourOf(D, 6)).associateWith { HourState.STILL }

    /** Samples every [step] minutes from onset with the given values. */
    private fun samples(values: List<Double>, step: Int = 5, from: LocalMin = onset): List<HrPoint> =
        values.mapIndexed { i, v -> HrPoint(from + i * step.toLong(), v) }

    @Test
    fun fiveVersusSixCountedSamples() {
        val five = NightlyHrCalc.compute(window(), samples(listOf(50.0, 51.0, 52.0, 53.0, 54.0)), allStill, 5)
        assertEquals(MetricStatus.INSUFFICIENT, five.status)
        assertEquals("only 5 usable readings in the sleep window (need 6)", five.reason)
        assertNull(five.median)
        val six = NightlyHrCalc.compute(window(), samples(listOf(50.0, 51.0, 52.0, 53.0, 54.0, 55.0)), allStill, 5)
        assertEquals(MetricStatus.OK, six.status)
        assertEquals(52.5, six.median)
        assertEquals(52.5, six.mean)
        assertNull(six.reason)
        assertEquals("ring_reported_unverified", six.provenance.key)
    }

    @Test
    fun anExactRepeatIsUsedButNotCounted() {
        val r = NightlyHrCalc.compute(window(), samples(listOf(50.0, 50.0, 51.0, 52.0, 53.0, 54.0)), allStill, 5)
        assertEquals(6, r.n); assertEquals(5, r.nCounted)
        assertEquals(MetricStatus.INSUFFICIENT, r.status)
        val r2 = NightlyHrCalc.compute(window(), samples(listOf(50.0, 50.0, 51.0, 52.0, 53.0, 54.0, 55.0)), allStill, 5)
        assertEquals(7, r2.n); assertEquals(6, r2.nCounted)
        assertEquals(MetricStatus.OK, r2.status)
        assertEquals(52.0, r2.median)                    // all 7 values
        assertEquals(365.0 / 7, assertNotNull(r2.mean), 1e-9)
        // a repeat that is not adjacent is counted
        val r3 = NightlyHrCalc.compute(window(), samples(listOf(50.0, 51.0, 50.0)), allStill, 5)
        assertEquals(3, r3.nCounted)
    }

    @Test
    fun p10NeedsTwentyCountedReadings() {
        val nineteen = NightlyHrCalc.compute(window(), samples((50..68).map { it.toDouble() }), allStill, 5)
        assertEquals(19, nineteen.nCounted)
        assertNull(nineteen.p10)
        val twenty = NightlyHrCalc.compute(window(), samples((50..69).map { it.toDouble() }), allStill, 5)
        assertEquals(51.9, assertNotNull(twenty.p10), 1e-9)          // position 0.1 x 19 = 1.9
        // never the single minimum
        assertTrue(twenty.p10!! > 50.0)
    }

    @Test
    fun movingHoursAndSamplesOutsideTheWindowAreExcluded() {
        val states = allStill + (hourOf(D, 1) to HourState.MOVING) + (hourOf(D, 2) to HourState.UNKNOWN)
        val inside = samples(List(36) { 50.0 + it % 2 }, step = 5)         // 00:00 .. 02:55
        val outside = listOf(HrPoint(onset - 5, 40.0), HrPoint(wake + 5, 40.0))
        val r = NightlyHrCalc.compute(window(), inside + outside, states, 5)
        assertEquals(12, r.n)                                               // only hour 0 is still
        assertEquals(50.5, r.median)
    }

    @Test
    fun coverageUsesTheCoveredTime() {
        val vals = List(10) { 50.0 + it % 2 }
        val withGap = NightlyHrCalc.compute(window(gapMin = 60), samples(vals, step = 30), allStill, 30)
        assertEquals(10, withGap.expected)                                  // (360 - 60) / 30
        assertEquals(1.0, withGap.coverage, 1e-9)
        val noGap = NightlyHrCalc.compute(window(), samples(vals, step = 30), allStill, 30)
        assertEquals(12, noGap.expected)
        assertEquals(10.0 / 12, noGap.coverage, 1e-9)
        // coverage is capped at 1
        val many = NightlyHrCalc.compute(window(), samples(List(70) { 50.0 + it % 2 }), allStill, 30)
        assertEquals(1.0, many.coverage, 1e-9)
    }

    @Test
    fun gradeNeedsHalfCoverageAndAGradeBWindow() {
        val vals = List(30) { 50.0 + it % 2 }
        assertEquals(Grade.B, NightlyHrCalc.compute(window(), samples(vals), allStill, 10).grade)   // 30 / 36
        assertEquals(Grade.C, NightlyHrCalc.compute(window(), samples(vals), allStill, 5).grade)    // 30 / 72
        assertEquals(Grade.C, NightlyHrCalc.compute(window(Grade.C), samples(vals), allStill, 10).grade)
    }

    @Test
    fun flagEligibility() {
        val alternating = List(30) { 50.0 + it % 2 }
        // a grade C night with 30 readings
        val c = NightlyHrCalc.compute(window(Grade.C), samples(alternating, step = 10), allStill, 10)
        assertEquals(MetricStatus.OK, c.status)
        assertFalse(c.flagEligible)
        // 26% high-band share on a grade B night (50 readings, 13 in 95-104)
        val vals = List(37) { 55.0 + it % 2 } + List(13) { 97.0 + it % 2 }
        val high = NightlyHrCalc.compute(window(), samples(vals, step = 5), allStill, 5)
        assertEquals(Grade.B, high.grade)
        assertEquals(0.26, high.highBandShare, 1e-9)
        assertFalse(high.flagEligible)
        // 12 counted readings on a grade B night
        val twelve = NightlyHrCalc.compute(window(), samples(List(12) { 50.0 + it % 2 }, step = 30), allStill, 30)
        assertEquals(12, twelve.nCounted)
        assertEquals(Grade.B, twelve.grade)
        assertTrue(twelve.flagEligible)
        // 11 counted is not enough
        val eleven = NightlyHrCalc.compute(window(), samples(List(11) { 50.0 + it % 2 }, step = 30), allStill, 30)
        assertFalse(eleven.flagEligible)
    }

    @Test
    fun noWindowIsNoData() {
        val r = NightlyHrCalc.compute(null, samples(listOf(50.0, 51.0)), allStill, 5)
        assertEquals(MetricStatus.NO_DATA, r.status)
        assertNull(r.grade)
        assertFalse(r.flagEligible)
    }

    @Test
    fun inputIsUsableOnlyByType() {
        // HrPoint carries no provenance: the engine passes screened, usable values only; nothing here can re-admit
        // a substituted value. A low-band night is not capped (a person may sleep in the 40s).
        val r = NightlyHrCalc.compute(window(), samples(List(12) { 45.0 + it % 2 }, step = 30), allStill, 30)
        assertEquals(MetricStatus.OK, r.status)
        assertEquals(45.5, r.median)
        assertTrue(r.flagEligible)
    }

    // ---- one-sided loss of fallback-band readings

    @Test
    fun manyRejectedLowBandReadingsGiveNoValue() {
        // sleeping HR spread evenly over 44..56 (true median 50); without a vendor session 44-49 are rejected
        val all = samples((0 until 65).map { 44.0 + (it % 13) })
        val kept = all.filter { it.bpm >= 50.0 }
        val rejected = all.filter { it.bpm < 50.0 }.map { it.t }
        val withVendor = NightlyHrCalc.compute(window(), all, allStill, 5)
        assertEquals(50.0, withVendor.median)
        val without = NightlyHrCalc.compute(window(), kept, allStill, 5, rejected)
        assertEquals(MetricStatus.INSUFFICIENT, without.status)
        assertEquals(NightlyHrCalc.REASON_REJECTED_BAND, without.reason)
        assertFalse(without.flagEligible)
        assertNull(without.median)
    }

    @Test
    fun aModerateRejectedShareIsGradeCAndNotFlagEligible() {
        val kept = samples((0 until 60).map { 52.0 + (it % 5) })
        val rejected = (0 until 9).map { onset + 300 + it * 5L }   // 9 of 69 = 13%
        val r = NightlyHrCalc.compute(window(), kept, allStill, 5, rejected)
        assertEquals(MetricStatus.OK, r.status)
        assertEquals(Grade.C, r.grade)
        assertFalse(r.flagEligible)
        assertEquals(NightlyHrCalc.REASON_REJECTED_BAND, r.reason)
        // a small share (3 of 63 = 5%) changes nothing
        val r2 = NightlyHrCalc.compute(window(), kept, allStill, 5, rejected.take(3))
        assertEquals(Grade.B, r2.grade)
        assertTrue(r2.flagEligible)
        assertNull(r2.reason)
    }
}
