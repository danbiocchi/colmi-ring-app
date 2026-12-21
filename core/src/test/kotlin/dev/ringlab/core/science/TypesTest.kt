package dev.ringlab.core.science

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Initial value tags through ScienceTags.initial. */
class TypesTest {
    private fun tag(metric: String, v: Double) = ScienceTags.initial(metric, v)
    private val ringB = ValueTag(Provenance.RING_REPORTED, Grade.B, null)
    private val ringC = ValueTag(Provenance.RING_REPORTED, Grade.C, null)

    @Test
    fun syntheticMetricsAlwaysVendorSynthetic() {
        for (m in listOf("hrv", "hrv_spot", "stress", "stress_spot", "spo2_min", "spo2_max", "spo2")) {
            for (v in listOf(0.0, 50.0, 98.0, -1.0, Double.NaN)) {
                assertEquals(ValueTag(Provenance.VENDOR_SYNTHETIC, Grade.X, ScienceTags.R_SYNTHETIC), tag(m, v), "$m $v")
            }
        }
    }

    @Test
    fun spotValuesAlwaysSubstituted() {
        for (v in listOf(90.0, 93.0, 97.0, 100.0)) {
            assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_SPO2_SPOT), tag("spo2_spot", v))
        }
        for (v in listOf(33.0, 36.5, 37.2)) {
            assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_TEMP_LIVE), tag("skin_temp_spot_c", v))
        }
    }

    @Test
    fun heartRateBoundaries() {
        val band = ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_HR_BAND)
        val bad = ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_IMPLAUSIBLE)
        for ((v, expected) in listOf(
            29.9 to bad, 30.0 to ringB, 39.9 to ringB, 40.0 to band, 45.0 to band, 49.0 to band, 49.1 to ringB,
            94.9 to ringB, 95.0 to band, 104.0 to band, 104.1 to ringB, 220.0 to ringB, 220.1 to bad, Double.NaN to bad,
        )) {
            assertEquals(expected, tag("hr", v), "hr $v")
            assertEquals(expected, tag("heart_rate", v), "heart_rate $v")
        }
    }

    @Test
    fun liveHeartRateHasNoBandRule() {
        for (v in listOf(30.0, 45.0, 97.0, 220.0)) assertEquals(ringB, tag("hr_live", v), "hr_live $v")
        for (v in listOf(29.0, 221.0, Double.NaN)) assertEquals(Provenance.LIKELY_SUBSTITUTED, tag("hr_live", v).provenance)
        assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_FROZEN), ScienceTags.FROZEN)
    }

    @Test
    fun temperatureRules() {
        for (m in listOf("skin_temp_c", "temperature", "skin_temp", "temp")) {
            assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_TEMP_FALLBACK), tag(m, 36.0), m)
            assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_TEMP_FALLBACK), tag(m, 36.1), m)
            assertEquals(ringC, tag(m, 36.2), m)
            assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_TEMP_CLAMP), tag(m, 34.5), m)
            assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_TEMP_CLAMP), tag(m, 30.0), m)
            assertEquals(ringC, tag(m, 34.6), m)
            assertEquals(ringC, tag(m, 37.4), m)
        }
        assertEquals(Provenance.LIKELY_SUBSTITUTED, tag("skin_temp_est_c", 28.0).provenance)
        assertEquals(Provenance.LIKELY_SUBSTITUTED, tag("skin_temp_est_c", 29.15).provenance)
        assertEquals(ringC, tag("skin_temp_est_c", 29.95))
    }

    @Test
    fun activityAndFormulaMetrics() {
        for (m in listOf("steps", "movement", "active_min")) {
            assertEquals(ringC, tag(m, 120.0), m)
            assertTrue(tag(m, 0.0).provenance.usable)
        }
        for (m in listOf("distance_m", "distance", "calories")) {
            assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.C, ScienceTags.R_FORMULA), tag(m, 300.0), m)
        }
    }

    @Test
    fun unknownOrMisspeltMetricIsNotUsable() {
        for (m in listOf("hrr", "Heart_Rate", "stepz", "bp", "glucose", "", "spo2_avg")) {
            assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_UNKNOWN), tag(m, 60.0), m)
        }
    }

    @Test
    fun provenanceUsableAndKeys() {
        val usable = Provenance.entries.filter { it.usable }.toSet()
        assertEquals(setOf(Provenance.APP_COMPUTED, Provenance.RING_REPORTED), usable)
        for (p in Provenance.entries) assertEquals(p, Provenance.fromKey(p.key))
        assertNull(Provenance.fromKey("measured"))
        assertNull(Provenance.fromKey(null))
        for (g in Grade.entries) assertEquals(g, Grade.fromKey(g.key))
        assertNull(Grade.fromKey("D"))
        for (s in MetricStatus.entries) assertEquals(s, MetricStatus.fromKey(s.key))
        assertEquals("ring_reported_unverified", Provenance.RING_REPORTED.key)
    }

    @Test
    fun fingerprintChangesWithAVersion() {
        val parts = listOf(Algo.SCREEN, Algo.GAPS, Algo.SLEEP_WINDOW, Algo.RHR, Algo.TEMP, Algo.STEPS, Algo.ENERGY,
            Algo.BASELINE, Algo.CHANGE, Algo.NIGHT_FLAG, Algo.HRV, Algo.BREATHING, Algo.ACTIVATION, Algo.CAPTURE, Algo.AGREEMENT)
        assertEquals(parts.joinToString("+"), Algo.FINGERPRINT)
        val bumped = parts.toMutableList().also { it[0] = "vs2" }.joinToString("+")
        assertNotEquals(Algo.FINGERPRINT, bumped)
        assertEquals(parts.size, parts.toSet().size, "every version string is distinct")
    }

    @Test
    fun metricAndTagSets() {
        assertTrue(Metrics.SLEEP.all { it.startsWith("sleep_") })
        assertFalse(Metrics.RHR in Metrics.SLEEP)
        assertTrue(TagNames.EXCLUDE_FROM_BASELINE.containsAll(TagNames.CARRY_OVER))
        assertTrue(TagNames.ALL.containsAll(TagNames.EXCLUDE_FROM_BASELINE))
        assertEquals(12, TagNames.ALL.size)
    }
}
