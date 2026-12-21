package dev.ringlab.core

import kotlin.math.round

/*
 * Data-quality flags. The firmware invents values in several
 * cases; these rules mark
 * the stored values that may be such inventions. Pure logic.
 */
object DataQuality {
    const val REASON_HR_LOW = "fw rand 40-49 on failed awake reading"
    const val REASON_HR_HIGH = "fw rand 95-104 when > 120 at rest"
    const val REASON_SPO2_BACKGROUND = "background SpO2 replaced by 96-99"
    const val REASON_SPO2_SPOT = "fw reports 95-98 for a failed reading"
    const val REASON_SYNTHETIC_RR = "synthetic RR"
    const val REASON_STRESS_SUBSTITUTE = "synthetic RR; 30-49 substitution"
    const val REASON_HRV = "synthetic RR; 30-49 substitution"
    const val REASON_TEMP_NO_READING = "no reading by 50 s"
    const val REASON_TEMP_REMAPPED = "remapped"
    const val REASON_TEMP_ESTIMATE = "inverse of the firmware remap"
    const val REASON_TEMP_SPOT = "fw rand 36.0-36.9 for readings below 35.0"
    const val REASON_PROFILE_MODEL = "profile model"
    const val REASON_FROZEN = "frozen during SpO2 mode"
    const val REASON_SLEEP_STAGES = "light/deep/rem split is synthetic"

    /** The run length LiveSession uses with [flagRuns] for `hr_live` (reason [REASON_FROZEN]). */
    const val HR_LIVE_FROZEN_RUN = 30

    private val MEASURED = QualityFlag(Quality.MEASURED, null)

    private fun maybe(reason: String) = QualityFlag(Quality.MAY_BE_ESTIMATED, reason)

    /** The value in tenths, rounded, so 36.0 / 36.1 compare exactly. */
    private fun tenths(value: Double): Long = round(value * 10).toLong()

    /** The flag for one stored value of [metric]. Unknown metrics are measured, reason null. */
    fun classify(metric: String, value: Double): QualityFlag = when (metric) {
        "hr" -> when {
            value >= 40.0 && value <= 49.0 -> maybe(REASON_HR_LOW)
            value >= 95.0 && value <= 104.0 -> maybe(REASON_HR_HIGH)
            else -> MEASURED
        }
        "hr_live" -> MEASURED
        "spo2_min", "spo2_max" -> QualityFlag(Quality.ESTIMATE, REASON_SPO2_BACKGROUND)
        "spo2_spot" -> if (value >= 95.0 && value <= 98.0) maybe(REASON_SPO2_SPOT) else MEASURED
        "stress", "stress_spot" ->
            if (value >= 30.0 && value <= 49.0) maybe(REASON_STRESS_SUBSTITUTE)
            else QualityFlag(Quality.MEASURED, REASON_SYNTHETIC_RR)
        "hrv", "hrv_spot" -> maybe(REASON_HRV)
        "skin_temp_c" ->
            if (tenths(value) == 360L || tenths(value) == 361L) maybe(REASON_TEMP_NO_READING)
            else QualityFlag(Quality.MEASURED, REASON_TEMP_REMAPPED)
        "skin_temp_est_c" -> QualityFlag(Quality.ESTIMATE, REASON_TEMP_ESTIMATE)
        "skin_temp_spot_c" -> if (tenths(value) in 360L..369L) maybe(REASON_TEMP_SPOT) else MEASURED
        "steps", "active_min", "movement" -> MEASURED
        "distance_m", "calories" -> QualityFlag(Quality.ESTIMATE, REASON_PROFILE_MODEL)
        else -> MEASURED
    }

    /** The flag of the light/deep/rem split of every sleep session (sleep_sessions.stages_quality). */
    val SLEEP_STAGES: QualityFlag = QualityFlag(Quality.SYNTHETIC_SPLIT, REASON_SLEEP_STAGES)

    /**
     * The command family a metric comes from (samples.source). Only the metric is known
     * here, so a metric fed by two commands gets both ("12|43"); exact provenance is in
     * raw_packets. Null for an unknown metric.
     */
    fun sourceOf(metric: String): String? = when (metric) {
        "hr" -> "15"
        "hr_live" -> "1e|69"
        "stress" -> "37|73"
        "hrv" -> "39|73"
        "spo2_min", "spo2_max" -> "2a"
        "skin_temp_c", "skin_temp_est_c" -> "25|73"
        "steps", "calories", "distance_m" -> "12|43"
        "active_min", "movement" -> "12"
        "spo2_spot", "stress_spot", "hrv_spot", "skin_temp_spot_c" -> "69"
        else -> null
    }

    /**
     * Indices of [values] (one metric, in time order) that lie inside a run of at least
     * [minRun] consecutive identical values. A minRun of 1 or less marks every index.
     */
    fun flagRuns(values: List<Double>, minRun: Int): Set<Int> {
        val out = mutableSetOf<Int>()
        var start = 0
        while (start < values.size) {
            var end = start + 1
            while (end < values.size && values[end] == values[start]) end++
            if (end - start >= minRun) for (i in start until end) out.add(i)
            start = end
        }
        return out
    }
}

/** Skin temperature: the firmware remaps the sensor value before storing it. */
object Temperature {
    /**
     * The sensor (finger-skin) temperature behind a reported value: the centre of the
     * inverse of the remap, with n = round((reported - 36.0) x 10):
     *
     *     reported >= 37.0       reported - 1.0 (exact)
     *     n = 0 (36.0)           28.0  (27.3..28.7)
     *     n = 1..9 (36.1..36.9)  28.35 + 0.8 n
     *     n = -14..-1            27.65 + 0.8 n
     *     34.5                   null: "16.0 C or colder" (clamped)
     *
     * Null as well for anything below 34.5 (the remap never reports it) and for NaN.
     */
    fun skinEstimate(reported: Double): Double? {
        if (reported.isNaN() || reported.isInfinite()) return null
        val tenths = round(reported * 10).toLong()
        if (tenths >= 370) return round2(tenths / 10.0 - 1.0)
        val n = tenths - 360
        return when {
            n == 0L -> 28.0
            n in 1L..9L -> round2(28.35 + 0.8 * n)
            n in -14L..-1L -> round2(27.65 + 0.8 * n)
            else -> null
        }
    }

    private fun round2(x: Double): Double = round(x * 100) / 100.0
}
