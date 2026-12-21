package dev.ringlab.core.science.night

import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Steps and counted-walk calibration. */
class StepsTest {
    private fun walk(pace: String, trueSteps: Int, ringSteps: Int) = CountedWalk(pace, trueSteps, ringSteps)

    @Test
    fun walkAcceptanceBounds() {
        val short = walk("normal", 199, 210)
        assertNull(StepsCalc.walkRatio(short))
        assertEquals("too short: count at least 200 steps", StepsCalc.rejectReason(short))
        assertEquals(1.05, assertNotNull(StepsCalc.walkRatio(walk("normal", 200, 210))), 1e-12)
        assertEquals(StepsCalc.REASON_NO_RING_STEPS, StepsCalc.rejectReason(walk("slow", 300, 0)))
        assertEquals(0.5, StepsCalc.walkRatio(walk("slow", 400, 200)))
        assertEquals(2.0, StepsCalc.walkRatio(walk("slow", 400, 800)))
        assertEquals(StepsCalc.REASON_RATIO, StepsCalc.rejectReason(walk("slow", 400, 199)))
        assertEquals(StepsCalc.REASON_RATIO, StepsCalc.rejectReason(walk("slow", 400, 801)))
        assertEquals(StepsCalc.REASON_PACE, StepsCalc.rejectReason(walk("run", 400, 400)))
    }

    @Test
    fun perPaceMediansAndCalibrationNeedsThreePaces() {
        val two = StepsCalc.calibrate(listOf(walk("slow", 200, 220), walk("normal", 200, 210)))
        assertFalse(two.calibrated)
        assertNull(two.ratio)
        assertNull(StepsCalc.calibrated(10000.0, two))
        assertEquals(2, two.perPace.size)

        val walks = listOf(
            walk("slow", 200, 220), walk("slow", 200, 230), walk("slow", 200, 240),   // median 1.15
            walk("normal", 400, 420),                                                 // 1.05
            walk("brisk", 300, 300), walk("brisk", 300, 306),                         // median 1.01
            walk("brisk", 100, 300),                                                  // rejected: too short
        )
        val cal = StepsCalc.calibrate(walks)
        assertTrue(cal.calibrated)
        assertEquals(1.15, cal.perPace.getValue("slow"), 1e-12)
        assertEquals(1.05, cal.perPace.getValue("normal"), 1e-12)
        assertEquals(1.01, cal.perPace.getValue("brisk"), 1e-12)
        assertEquals(1.05, assertNotNull(cal.ratio), 1e-12)
        assertEquals(1.01, assertNotNull(cal.ratioLow), 1e-12)
        assertEquals(1.15, assertNotNull(cal.ratioHigh), 1e-12)
        assertEquals(mapOf("slow" to 3, "normal" to 1, "brisk" to 2), cal.walksByPace)
        assertEquals(Math.round(10500 / 1.05).toDouble(), StepsCalc.calibrated(10500.0, cal))
    }

    private fun cal(slow: Double, normal: Double, brisk: Double) =
        StepsCalc.calibrate(listOf(walk("slow", 1000, Math.round(slow * 1000).toInt()), walk("normal", 1000, Math.round(normal * 1000).toInt()),
            walk("brisk", 1000, Math.round(brisk * 1000).toInt())))

    @Test
    fun threePercentCheck() {
        assertTrue(StepsCalc.withinWalkTolerance(cal(1.07, 1.10, 1.13)))       // overall 1.10: 0.03 off is 2.7%
        assertTrue(StepsCalc.withinWalkTolerance(cal(1.00, 1.00, 1.03)))       // exactly 3%
        assertFalse(StepsCalc.withinWalkTolerance(cal(1.00, 1.00, 1.031)))
        assertFalse(StepsCalc.withinWalkTolerance(cal(0.90, 1.00, 1.00)))
        assertFalse(StepsCalc.withinWalkTolerance(StepCalibration.NONE))
    }

    @Test
    fun dayCompleteness() {
        val none = StepCalibration.NONE
        val ok = StepsCalc.day(8000.0, 120, finished = true, cal = none)
        assertEquals(MetricStatus.OK, ok.status)
        assertNull(ok.reason)
        val gappy = StepsCalc.day(8000.0, 121, finished = true, cal = none)
        assertEquals(MetricStatus.INSUFFICIENT, gappy.status)
        assertEquals("2 h without data", gappy.reason)
        assertEquals("3.5 h without data", StepsCalc.day(8000.0, 210, true, none).reason)
        val today = StepsCalc.day(3000.0, 0, finished = false, cal = none)
        assertEquals(MetricStatus.INSUFFICIENT, today.status)
        assertEquals(StepsCalc.REASON_NOT_FINISHED, today.reason)
        assertEquals("ring_reported_unverified", ok.provenance.key)
    }

    @Test
    fun aNightGapDoesNotCountTowardTheDaytimeGap() {
        val night = Gap(at(D, 2), at(D, 6), Gap.CHARGING)
        assertEquals(0, StepsCalc.daytimeGapMinutes(listOf(night), D))
        val morning = Gap(at(D, 6), at(D, 9), Gap.NO_READINGS)                  // 07:00-09:00 counts
        assertEquals(120, StepsCalc.daytimeGapMinutes(listOf(morning), D))
        val evening = Gap(at(D, 21), at(D, 23, 30), Gap.NO_READINGS)            // 21:00-22:00 counts
        assertEquals(60, StepsCalc.daytimeGapMinutes(listOf(evening), D))
        assertEquals(MetricStatus.OK, StepsCalc.day(9000.0, StepsCalc.daytimeGapMinutes(listOf(night), D), true, StepCalibration.NONE).status)
    }

    @Test
    fun gradeBOnlyWhenCalibratedAndPacesAgree() {
        assertEquals(Grade.C, StepsCalc.day(8000.0, 0, true, StepCalibration.NONE).grade)
        val agree = StepsCalc.day(8000.0, 0, true, cal(1.0, 1.0, 1.02))
        assertEquals(Grade.B, agree.grade)
        assertEquals(8000.0, agree.vendorSteps)
        assertEquals(8000.0, agree.calibratedSteps)
        val disagree = StepsCalc.day(8000.0, 0, true, cal(0.9, 1.0, 1.1))
        assertEquals(Grade.C, disagree.grade)
        assertEquals(MetricStatus.OK, disagree.status)
        assertEquals(StepsCalc.REASON_PACES_DISAGREE, disagree.reason)
        assertEquals(Math.round(8000 / 1.0).toDouble(), disagree.calibratedSteps)
        assertEquals(8000.0, disagree.stepsForEnergy)
        assertEquals(8000.0, StepsCalc.day(8000.0, 0, true, StepCalibration.NONE).stepsForEnergy)
    }

    @Test
    fun hoursText() {
        assertEquals("2", StepsCalc.hoursText(120))
        assertEquals("2.5", StepsCalc.hoursText(150))
        assertEquals("2.1", StepsCalc.hoursText(125))
        assertEquals("0.5", StepsCalc.hoursText(30))
    }
}
