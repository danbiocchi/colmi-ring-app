package dev.ringlab.core.science.night

import dev.ringlab.core.FirmwareRules
import dev.ringlab.core.FwEra
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.LocalMin
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.ScienceTags
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Nightly temperature on firmware 1.0 (app v0.11): raw skin values, never mixed. */
class NightTemperatureV1Test {
    private val onset = at(D - 1, 23)
    private val wake = at(D, 7)
    private val window = SleepWindow(
        onset = onset, wake = wake, onsetUncMin = 60, wakeUncMin = 60, tibMin = 480, gapMin = 0,
        asleepHighMin = null, asleepLowMin = null, source = "app", hrConfirmed = true, edgeDisagrees = false,
        grade = Grade.B, stillStart = onset, stillEnd = wake, vendorStart = null, vendorEnd = null,
    )

    private fun raw(t: LocalMin, v: Double) =
        TempSlot(t, v, FirmwareRules.tag("skin_temp_c", v, FwEra.V1).provenance.usable, TempKind.RAW)
    private fun old(t: LocalMin, v: Double) = TempSlot(t, v, ScienceTags.initial("skin_temp_c", v).provenance.usable)
    private fun every30(values: List<Double>, make: (LocalMin, Double) -> TempSlot) = values.mapIndexed { i, v -> make(at(D, 0) + 30L * i, v) }

    @Test
    fun aV1NightIsTheRawSkinValueNotTheInverseRemap() {
        // real finger skin: 33-34.5 C. Old rules would drop every one as "clamped" and give "check the ring's fit".
        val values = listOf(33.4, 33.6, 33.8, 34.0, 34.2, 34.4, 34.5, 34.3, 34.1, 33.9, 34.0)
        val nt = NightTemperatureCalc.compute(window, every30(values, ::raw))
        assertEquals(MetricStatus.OK, nt.status)
        assertTrue(nt.raw)
        assertFalse(nt.fitHint)
        assertFalse(nt.oneBucket, "the 0.8 C bucket is a property of the vendor remap only")
        assertEquals(values.size, nt.n)
        val mean = assertNotNull(nt.trimmedMean)
        assertTrue(mean in 33.4..34.5, "the raw scale: $mean")
        // the same reported numbers under the old rules: all clamped fills, so no value (as before)
        val oldNt = NightTemperatureCalc.compute(window, every30(values, ::old))
        assertEquals(MetricStatus.INSUFFICIENT, oldNt.status)
        assertFalse(oldNt.raw)
    }

    @Test
    fun exactly36And361AreRealOn10() {
        val values = listOf(36.0, 36.1, 36.0, 36.1, 36.0, 36.1, 36.0, 36.1, 36.0)
        val nt = NightTemperatureCalc.compute(window, every30(values, ::raw))
        assertEquals(MetricStatus.OK, nt.status)
        assertEquals(36.05, assertNotNull(nt.trimmedMean), 0.06)
    }

    @Test
    fun aNightWithBothRulesOrAnUnknownOneHasNoValue() {
        val mixed = every30(List(6) { 36.6 }, ::old) + (6 until 12).map { raw(at(D, 0) + 30L * it, 34.0) }
        val nt = NightTemperatureCalc.compute(window, mixed)
        assertEquals(MetricStatus.INSUFFICIENT, nt.status)
        assertEquals(NightTemperatureCalc.REASON_FW_CHANGED, nt.reason)
        val unknown = every30(List(10) { 34.0 }) { t, v -> TempSlot(t, v, false, TempKind.UNKNOWN) }
        assertEquals(NightTemperatureCalc.REASON_FW_CHANGED, NightTemperatureCalc.compute(window, unknown).reason)
    }

    @Test
    fun oldNightsAreUnchanged() {
        val values = listOf(36.4, 36.5, 36.6, 36.5, 36.4, 36.6, 36.7, 36.5, 36.6)
        val slots = every30(values, ::old)
        val nt = NightTemperatureCalc.compute(window, slots)
        assertEquals(MetricStatus.OK, nt.status)
        assertFalse(nt.raw)
        // the default kind is REMAPPED: a slot built the old way is read the old way
        assertEquals(TempKind.REMAPPED, slots.first().kind)
    }
}
