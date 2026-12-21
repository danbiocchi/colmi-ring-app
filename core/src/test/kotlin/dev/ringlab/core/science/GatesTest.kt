package dev.ringlab.core.science

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Each gate on both sides; gates pass on results. */
class GatesTest {
    private val none = GateEvidence(
        capturePassed = false, captureRateHz = 1.0, chestStrapHrvNights = 0, chestStrapHrvMornings = 0,
        rhrBaselineNights = 0, flagBaselineNights = 0, hasTemperature = true, tempBaselineNights = 0, loggerTempNights = 0,
        loggerTempLoaHalfWidth = null, stepPacesCalibrated = 0, stepPacesAgree = false, sriValidShare = null,
        sleepWindowDaysInARow = 0, sleepWindowNights28 = 0, freeNights28 = 0, workNights28 = 0,
    )
    private val all = GateEvidence(
        capturePassed = true, captureRateHz = 25.0, chestStrapHrvNights = 10, chestStrapHrvMornings = 10,
        rhrBaselineNights = 14, flagBaselineNights = 30, hasTemperature = true, tempBaselineNights = 14, loggerTempNights = 7,
        loggerTempLoaHalfWidth = 0.4, stepPacesCalibrated = 3, stepPacesAgree = true, sriValidShare = 0.8,
        sleepWindowDaysInARow = 7, sleepWindowNights28 = 14, freeNights28 = 2, workNights28 = 5,
    )

    private fun passed(e: GateEvidence): Map<String, Boolean> = Gates.evaluate(e).associate { it.gate to it.passed }

    @Test
    fun everyGateBothSides() {
        assertEquals(Gates.ALL, Gates.evaluate(none).map { it.gate })
        assertTrue(passed(none).values.none { it })
        assertTrue(passed(all).values.all { it }, passed(all).toString())
        for (s in Gates.evaluate(none)) {
            assertTrue(s.have.isNotBlank() && s.need.isNotBlank() && s.unlocks.isNotBlank(), s.gate)
        }
    }

    @Test
    fun eachGateJustBelowItsThreshold() {
        fun off(e: GateEvidence, gate: String) = assertFalse(passed(e).getValue(gate), gate)
        off(all.copy(capturePassed = false), Gates.RAW_25HZ)
        off(all.copy(capturePassed = false), Gates.HRV_ABSOLUTE)
        off(all.copy(chestStrapHrvNights = 9), Gates.HRV_ABSOLUTE)
        off(all.copy(chestStrapHrvMornings = 9), Gates.HRV_ABSOLUTE)
        off(all.copy(rhrBaselineNights = 13), Gates.TRENDS)
        off(all.copy(flagBaselineNights = 29), Gates.NIGHT_FLAGS)
        off(all.copy(tempBaselineNights = 13), Gates.TEMP_DEVIATION)
        off(all.copy(hasTemperature = false), Gates.TEMP_DEVIATION)
        off(all.copy(hasTemperature = false), Gates.TEMP_VALIDATED)
        off(all.copy(loggerTempNights = 6), Gates.TEMP_VALIDATED)
        off(all.copy(loggerTempLoaHalfWidth = 0.41), Gates.TEMP_VALIDATED)
        off(all.copy(loggerTempLoaHalfWidth = null), Gates.TEMP_VALIDATED)
        off(all.copy(stepPacesCalibrated = 2), Gates.STEPS_CALIBRATED)
        off(all.copy(sriValidShare = 0.79), Gates.SRI)
        off(all.copy(sriValidShare = null), Gates.SRI)
        off(all.copy(sleepWindowDaysInARow = 6), Gates.SRI)
        off(all.copy(sleepWindowNights28 = 13), Gates.SOCIAL_JETLAG)
        off(all.copy(freeNights28 = 1), Gates.SOCIAL_JETLAG)
        off(all.copy(workNights28 = 4), Gates.SOCIAL_JETLAG)
    }

    @Test
    fun temperatureValidatedStaysLockedWithWideLimits() {
        val s = Gates.evaluate(all.copy(loggerTempNights = 7, loggerTempLoaHalfWidth = 0.6)).first { it.gate == Gates.TEMP_VALIDATED }
        assertFalse(s.passed)
        assertTrue(s.have.contains("too coarse to trust small changes"), s.have)
    }

    @Test
    fun stepsCalibratedStaysLockedWhenPacesDisagree() {
        val s = Gates.evaluate(all.copy(stepPacesCalibrated = 3, stepPacesAgree = false)).first { it.gate == Gates.STEPS_CALIBRATED }
        assertFalse(s.passed)
        assertEquals("calibrated, paces disagree", s.have)
    }

    @Test
    fun gateTextsPassTheClaimsLint() {
        for (e in listOf(none, all, all.copy(hasTemperature = false), all.copy(loggerTempLoaHalfWidth = 0.6))) {
            for (s in Gates.evaluate(e)) for (t in listOf(s.have, s.need, s.unlocks)) {
                assertEquals(emptyList(), ClaimsLint.check(t), t)
            }
        }
    }
}
