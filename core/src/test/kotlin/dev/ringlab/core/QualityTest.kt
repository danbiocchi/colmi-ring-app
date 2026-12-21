package dev.ringlab.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** DataQuality and Temperature. */
class QualityTest {
    private val q = DataQuality
    private fun quality(metric: String, value: Double): Quality = q.classify(metric, value).quality

    private val measured = Quality.MEASURED
    private val maybe = Quality.MAY_BE_ESTIMATED
    private val estimate = Quality.ESTIMATE

    @Test
    fun heartRateBoundaries() {
        for ((v, expected) in listOf(
            39.0 to measured, 40.0 to maybe, 45.0 to maybe, 49.0 to maybe, 50.0 to measured,
            94.0 to measured, 95.0 to maybe, 100.0 to maybe, 104.0 to maybe, 105.0 to measured, 160.0 to measured,
        )) {
            assertEquals(expected, quality("hr", v), "hr $v")
        }
        assertEquals(q.REASON_HR_LOW, q.classify("hr", 44.0).reason)
        assertEquals(q.REASON_HR_HIGH, q.classify("hr", 99.0).reason)
        assertNull(q.classify("hr", 60.0).reason)
        // hr_live is measured by value; frozen runs are flagged after saving (markQuality)
        for (v in listOf(45.0, 99.0, 60.0)) assertEquals(QualityFlag(measured, null), q.classify("hr_live", v))
    }

    @Test
    fun spo2() {
        for (metric in listOf("spo2_min", "spo2_max")) {
            for (v in listOf(80.0, 96.0, 99.0)) {
                assertEquals(QualityFlag(estimate, q.REASON_SPO2_BACKGROUND), q.classify(metric, v))
            }
        }
        for ((v, expected) in listOf(94.0 to measured, 95.0 to maybe, 98.0 to maybe, 99.0 to measured)) {
            assertEquals(expected, quality("spo2_spot", v), "spo2_spot $v")
        }
    }

    @Test
    fun stressAndHrv() {
        for (metric in listOf("stress", "stress_spot")) {
            for ((v, expected) in listOf(29.0 to measured, 30.0 to maybe, 49.0 to maybe, 50.0 to measured)) {
                assertEquals(expected, quality(metric, v), "$metric $v")
            }
            assertEquals(q.REASON_SYNTHETIC_RR, q.classify(metric, 20.0).reason)
        }
        for (metric in listOf("hrv", "hrv_spot")) {
            for (v in listOf(10.0, 35.0, 120.0)) assertEquals(QualityFlag(maybe, q.REASON_HRV), q.classify(metric, v))
        }
    }

    @Test
    fun temperature() {
        for ((v, expected) in listOf(35.9 to measured, 36.0 to maybe, 36.1 to maybe, 36.2 to measured, 37.4 to measured)) {
            assertEquals(expected, quality("skin_temp_c", v), "skin_temp_c $v")
        }
        assertEquals(q.REASON_TEMP_REMAPPED, q.classify("skin_temp_c", 36.8).reason)
        assertEquals(q.REASON_TEMP_NO_READING, q.classify("skin_temp_c", 36.0).reason)
        // floating noise around the boundary does not move it: 36.0 computed as 160 / 10 + 20
        assertEquals(maybe, quality("skin_temp_c", 160 / 10.0 + 20))
        assertEquals(estimate, quality("skin_temp_est_c", 30.0))
        for ((v, expected) in listOf(35.9 to measured, 36.0 to maybe, 36.5 to maybe, 36.9 to maybe, 37.0 to measured)) {
            assertEquals(expected, quality("skin_temp_spot_c", v), "skin_temp_spot_c $v")
        }
    }

    @Test
    fun activityAndUnknown() {
        for (metric in listOf("steps", "active_min", "movement")) assertEquals(QualityFlag(measured, null), q.classify(metric, 5.0))
        for (metric in listOf("distance_m", "calories")) {
            assertEquals(QualityFlag(estimate, q.REASON_PROFILE_MODEL), q.classify(metric, 5.0))
        }
        assertEquals(QualityFlag(measured, null), q.classify("something_new", 1.0))
        assertEquals(Quality.SYNTHETIC_SPLIT, q.SLEEP_STAGES.quality)
        assertEquals(listOf("measured", "may_be_estimated", "estimate", "synthetic_split"), Quality.entries.map { it.key })
    }

    @Test
    fun sourceOf() {
        val expected = mapOf(
            "hr" to "15", "hr_live" to "1e|69", "stress" to "37|73", "hrv" to "39|73", "spo2_min" to "2a",
            "spo2_max" to "2a", "skin_temp_c" to "25|73", "skin_temp_est_c" to "25|73", "steps" to "12|43",
            "calories" to "12|43", "distance_m" to "12|43", "active_min" to "12", "movement" to "12",
            "spo2_spot" to "69", "stress_spot" to "69", "hrv_spot" to "69", "skin_temp_spot_c" to "69",
        )
        for ((metric, source) in expected) assertEquals(source, q.sourceOf(metric), metric)
        assertNull(q.sourceOf("nope"))
        // every metric the history decoders emit has a source
        for (metric in METRICS + listOf("active_min", "movement", "skin_temp_est_c")) assertEquals(true, q.sourceOf(metric) != null, metric)
    }

    @Test
    fun flagRuns() {
        val values = listOf(70.0, 71.0) + List(30) { 88.0 } + listOf(72.0) + List(29) { 90.0 }
        val flagged = q.flagRuns(values, q.HR_LIVE_FROZEN_RUN)
        assertEquals((2 until 32).toSet(), flagged)
        assertEquals(emptySet(), q.flagRuns(emptyList(), 30))
        assertEquals(setOf(0, 1, 2), q.flagRuns(listOf(5.0, 5.0, 5.0), 3))
        assertEquals(emptySet(), q.flagRuns(listOf(5.0, 5.0, 6.0), 3))
        assertEquals(setOf(0, 1, 2), q.flagRuns(listOf(1.0, 2.0, 3.0), 1))
        assertEquals(setOf(0, 1, 2), q.flagRuns(listOf(1.0, 2.0, 3.0), 0))
    }

    // --- Temperature.skinEstimate: the inverse of the firmware remap ---

    @Test
    fun skinEstimateInverseTable() {
        assertEquals(34.75, Temperature.skinEstimate(36.8)) // 28.35 + 0.8 x 8
        assertEquals(28.0, Temperature.skinEstimate(36.0))
        assertEquals(29.15, Temperature.skinEstimate(36.1))
        assertEquals(35.55, Temperature.skinEstimate(36.9))
        assertEquals(36.0, Temperature.skinEstimate(37.0)) // >= 37.0: reported - 1.0
        assertEquals(37.5, Temperature.skinEstimate(38.5))
        assertEquals(26.85, Temperature.skinEstimate(35.9)) // 27.65 - 0.8
        assertEquals(16.45, Temperature.skinEstimate(34.6)) // n = -14
        assertNull(Temperature.skinEstimate(34.5)) // "16 C or colder" (clamped)
        assertNull(Temperature.skinEstimate(30.0))
        assertNull(Temperature.skinEstimate(Double.NaN))
        assertNull(Temperature.skinEstimate(Double.POSITIVE_INFINITY))
        // the decoder's own doubles: (raw + 200) / 10.0 for every raw value the ring can report
        for (raw in 146..255) {
            val reported = (raw + 200) / 10.0
            val est = Temperature.skinEstimate(reported)
            if (raw == 145) assertNull(est) else assertEquals(true, est != null && est < reported, "raw $raw")
        }
        // monotonic: a higher reported value never gives a lower estimate
        val ests = (146..255).map { Temperature.skinEstimate((it + 200) / 10.0)!! }
        assertEquals(ests.sorted(), ests)
    }
}
