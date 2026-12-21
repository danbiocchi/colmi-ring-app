package dev.ringlab.core.science.night

import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.LocalMin
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.ScienceTags
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Nightly finger temperature, R09 only. */
class NightTemperatureTest {
    private val onset = at(D - 1, 23)
    private val wake = at(D, 7)
    private val window = SleepWindow(
        onset = onset, wake = wake, onsetUncMin = 60, wakeUncMin = 60, tibMin = 480, gapMin = 0,
        asleepHighMin = null, asleepLowMin = null, source = "app", hrConfirmed = true, edgeDisagrees = false,
        grade = Grade.B, stillStart = onset, stillEnd = wake, vendorStart = null, vendorEnd = null,
    )

    /** Slot usability as the store tags it (ScienceTags.initial). */
    private fun slot(t: LocalMin, reported: Double) = TempSlot(t, reported, ScienceTags.initial("skin_temp_c", reported).provenance.usable)
    /** Slots every 30 min from 00:00 (the first in-window slot) with the given reported values. */
    private fun slots(values: List<Double>): List<TempSlot> = values.mapIndexed { i, v -> slot(at(D, 0) + 30L * i, v) }

    @Test
    fun inverseRemapTable() {
        for ((reported, est) in listOf(37.5 to 36.5, 37.0 to 36.0, 36.0 to 28.0, 36.1 to 29.15, 36.5 to 32.35,
            36.9 to 35.55, 35.9 to 26.85, 34.6 to 16.45)) {
            assertEquals(est, assertNotNull(TempRemap.skinEstimate(reported)), 1e-9, "reported $reported")
        }
        assertNull(TempRemap.skinEstimate(34.5))
        assertNull(TempRemap.skinEstimate(Double.NaN))
        assertEquals(0.4, TempRemap.bucketHalfWidth(36.9))
        assertEquals(0.05, TempRemap.bucketHalfWidth(37.0))
    }

    @Test
    fun edgeTrimming60And30() {
        val s = listOf(slot(onset + 59, 36.5), slot(onset + 60, 36.5), slot(wake - 30, 36.5), slot(wake - 29, 36.5))
        val r = NightTemperatureCalc.compute(window, s)
        assertEquals(2, r.inWindowSlots)
    }

    @Test
    fun fallbackValuesAreExcludedAndCounted() {
        val vals = List(9) { 36.5 } + listOf(36.0, 36.1, 34.5)                 // 3 of 12 not usable = 25%
        val r = NightTemperatureCalc.compute(window, slots(vals))
        assertEquals(12, r.inWindowSlots)
        assertEquals(9, r.n)
        assertEquals(0.25, r.fallbackShare, 1e-12)
        assertEquals(MetricStatus.OK, r.status)                                  // 25% is allowed
        assertFalse(r.fitHint)
        // 4 of 12 (33%) -> fit hint, no temperature
        val r2 = NightTemperatureCalc.compute(window, slots(List(8) { 36.5 } + listOf(36.0, 36.1, 36.0, 36.1)))
        assertEquals(MetricStatus.INSUFFICIENT, r2.status)
        assertTrue(r2.fitHint)
        assertNull(r2.trimmedMean)
        assertEquals(NightTemperatureCalc.REASON_FIT, r2.reason)
    }

    @Test
    fun jumpFilter() {
        // 36.5 -> 32.35; one 36.8 -> 34.75 differs by 2.4 from both neighbours and is dropped
        val vals = List(4) { 36.5 } + 36.8 + List(4) { 36.5 }
        val r = NightTemperatureCalc.compute(window, slots(vals))
        assertEquals(8, r.n)
        assertEquals(MetricStatus.OK, r.status)
        assertEquals(32.35, assertNotNull(r.trimmedMean), 1e-9)
        // a first slot with one neighbour is checked against that one
        val r2 = NightTemperatureCalc.compute(window, slots(listOf(36.8) + List(8) { 36.5 }))
        assertEquals(8, r2.n)
        // a step change: each slot has one neighbour within 1.0, nothing is dropped
        val r3 = NightTemperatureCalc.compute(window, slots(List(4) { 36.5 } + List(4) { 36.6 }))
        assertEquals(8, r3.n)                                                    // 32.35 vs 33.15: 0.8 apart
    }

    @Test
    fun plausibilityFloor() {
        // 35.9 -> 26.85 is plausible, 35.7 -> 25.25 too, 35.6 -> 24.45 is below 25 and dropped
        val r = NightTemperatureCalc.compute(window, slots(List(8) { 35.7 } + 35.6))
        assertEquals(8, r.n)
        assertEquals(0.0, r.fallbackShare)                                       // the floor does not count as fallback
    }

    @Test
    fun sevenVersusEightSlots() {
        val seven = NightTemperatureCalc.compute(window, slots(List(7) { 36.5 }))
        assertEquals(MetricStatus.INSUFFICIENT, seven.status)
        assertEquals("only 7 valid temperature readings in the sleep window (need 8)", seven.reason)
        assertFalse(seven.fitHint)
        val eight = NightTemperatureCalc.compute(window, slots(List(8) { 36.5 }))
        assertEquals(MetricStatus.OK, eight.status)
    }

    @Test
    fun trimmedMeanAndUpperQuartileMeanByHand() {
        // reported 37.0..37.9 -> skin estimates 36.0..36.9
        val r = NightTemperatureCalc.compute(window, slots((0..9).map { 37.0 + it / 10.0 }))
        assertEquals(10, r.n)
        // drop 2 at each end: mean of 36.2..36.7
        assertEquals(36.45, assertNotNull(r.trimmedMean), 1e-9)
        // p75 = 36.675 -> mean of 36.7, 36.8, 36.9
        assertEquals(36.8, assertNotNull(r.upperQuartileMean), 1e-9)
        // p25 = 36.225
        assertEquals(0.45, assertNotNull(r.iqr), 1e-9)
        assertFalse(r.oneBucket)
        assertEquals("ring_reported_unverified", r.provenance.key)
        assertEquals(Grade.C, r.grade(temperatureValidated = false))
        assertEquals(Grade.B, r.grade(temperatureValidated = true))
    }

    @Test
    fun oneBucket() {
        val r = NightTemperatureCalc.compute(window, slots(List(10) { 36.5 } + 36.0))
        assertTrue(r.oneBucket)                                                  // the fallback slot is not valid
        assertFalse(NightTemperatureCalc.compute(window, slots(List(9) { 36.5 } + 36.6)).oneBucket)
    }

    @Test
    fun noWindowOrNoSlots() {
        assertEquals(MetricStatus.NO_DATA, NightTemperatureCalc.compute(null, slots(List(10) { 36.5 })).status)
        assertEquals(MetricStatus.NO_DATA, NightTemperatureCalc.compute(window, emptyList()).status)
    }

    @Test
    fun displayBand() {
        assertEquals(0.4, NightTemperatureCalc.displayBand(0.0, null))
        assertEquals(0.4, NightTemperatureCalc.displayBand(0.2, null))
        assertEquals(0.4, NightTemperatureCalc.displayBand(null, null))
        assertEquals(0.55, NightTemperatureCalc.displayBand(0.55, null))
        assertEquals(0.3, NightTemperatureCalc.displayBand(0.2, 0.3))           // validated half-width after a pass
        assertEquals(0.3, NightTemperatureCalc.displayBand(0.0, 0.3))
        assertEquals(0.5, NightTemperatureCalc.displayBand(0.5, 0.3))
    }
}
