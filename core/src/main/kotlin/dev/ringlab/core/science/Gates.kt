package dev.ringlab.core.science

import kotlin.math.roundToInt

data class GateEvidence(
    val capturePassed: Boolean, val captureRateHz: Double?,
    val chestStrapHrvNights: Int, val chestStrapHrvMornings: Int,
    val rhrBaselineNights: Int, val flagBaselineNights: Int,
    val hasTemperature: Boolean, val tempBaselineNights: Int, val loggerTempNights: Int, val loggerTempLoaHalfWidth: Double?,
    val stepPacesCalibrated: Int, val stepPacesAgree: Boolean,
    val sriValidShare: Double?, val sleepWindowDaysInARow: Int, val sleepWindowNights28: Int,
    val freeNights28: Int, val workNights28: Int,
    /** Why the logger comparison is not accepted ([AgreementCalc.temperatureRejectReason]); null = accepted or none. */
    val loggerTempRejectReason: String? = null,
)
data class GateState(val gate: String, val passed: Boolean, val have: String, val need: String, val unlocks: String)

/**
 * Feature gates. A gate passes on a result, never on the existence of a comparison,
 * and never by typing a value. Evaluated from scratch from stored evidence each time.
 */
object Gates {
    const val RAW_25HZ = "raw_25hz"; const val HRV_ABSOLUTE = "hrv_absolute_ms"; const val TRENDS = "trends_14_nights"
    const val NIGHT_FLAGS = "unusual_night_flags"; const val TEMP_DEVIATION = "temperature_deviation"
    const val TEMP_VALIDATED = "temperature_validated"; const val STEPS_CALIBRATED = "steps_calibrated"
    const val SRI = "sleep_regularity"; const val SOCIAL_JETLAG = "social_jetlag"

    val ALL: List<String> = listOf(RAW_25HZ, HRV_ABSOLUTE, TRENDS, NIGHT_FLAGS, TEMP_DEVIATION, TEMP_VALIDATED,
        STEPS_CALIBRATED, SRI, SOCIAL_JETLAG)

    const val HRV_REF_NIGHTS = 10; const val HRV_REF_MORNINGS = 10
    const val TREND_NIGHTS = BaselineCalc.MIN_NIGHTS
    const val FLAG_NIGHTS = UnusualNightCalc.MIN_BASELINE_NIGHTS
    const val TEMP_NIGHTS = 14
    const val STEP_PACES = 3
    const val SRI_DAYS = 7; const val SRI_SHARE = 0.8
    const val JETLAG_NIGHTS = 14; const val JETLAG_FREE = 2; const val JETLAG_WORK = 5
    private const val EPS = 1e-9

    private fun c1(x: Double): String = String.format(java.util.Locale.ROOT, "%.1f", x)

    fun evaluate(e: GateEvidence): List<GateState> {
        val raw = e.capturePassed
        val tempHalf = e.loggerTempLoaHalfWidth
        val tempValidated = e.hasTemperature && e.loggerTempNights >= AgreementCalc.TEMP_ACCEPT_NIGHTS &&
            tempHalf != null && tempHalf <= AgreementCalc.TEMP_ACCEPT_HALF_WIDTH_C + EPS && e.loggerTempRejectReason == null
        val sriShare = e.sriValidShare
        return listOf(
            GateState(RAW_25HZ, raw,
                have = if (raw) "raw capture checked" else e.captureRateHz?.let { "about ${it.roundToInt()} samples per second" } ?: "no raw capture checked yet",
                need = "3 raw captures at 25 samples per second with no dropped samples, 30 minutes in all",
                unlocks = "relative HRV; breathing rate and activation as experimental features"),
            GateState(HRV_ABSOLUTE, raw && e.chestStrapHrvNights >= HRV_REF_NIGHTS && e.chestStrapHrvMornings >= HRV_REF_MORNINGS,
                have = "${e.chestStrapHrvNights} chest-strap nights and ${e.chestStrapHrvMornings} mornings" + if (raw) "" else "; raw capture locked",
                need = "the 25 Hz raw capture and chest-strap HRV on $HRV_REF_NIGHTS nights and $HRV_REF_MORNINGS mornings",
                unlocks = "HRV in milliseconds"),
            GateState(TRENDS, e.rhrBaselineNights >= TREND_NIGHTS,
                have = "${e.rhrBaselineNights} of $TREND_NIGHTS nights",
                need = "$TREND_NIGHTS valid nights of resting heart rate",
                unlocks = "deviations, trends and change text"),
            GateState(NIGHT_FLAGS, e.flagBaselineNights >= FLAG_NIGHTS,
                have = "${e.flagBaselineNights} of $FLAG_NIGHTS nights",
                need = "$FLAG_NIGHTS valid nights that are good enough for the calendar",
                unlocks = "green, yellow and red calendar"),
            GateState(TEMP_DEVIATION, e.hasTemperature && e.tempBaselineNights >= TEMP_NIGHTS,
                have = if (e.hasTemperature) "${e.tempBaselineNights} of $TEMP_NIGHTS nights" else "no temperature sensor on this ring",
                need = "a temperature sensor and $TEMP_NIGHTS valid temperature nights",
                unlocks = "nightly finger temperature deviation"),
            GateState(TEMP_VALIDATED, tempValidated,
                have = when {
                    !e.hasTemperature -> "no temperature sensor on this ring"
                    tempHalf == null -> "${e.loggerTempNights} logger nights; not validated on this ring"
                    tempValidated -> "${e.loggerTempNights} logger nights, limits ±${c1(tempHalf)} °C"
                    e.loggerTempRejectReason != null && tempHalf <= AgreementCalc.TEMP_ACCEPT_HALF_WIDTH_C + EPS ->
                        "${e.loggerTempNights} logger nights, limits ±${c1(tempHalf)} °C: ${e.loggerTempRejectReason}"
                    else -> "${e.loggerTempNights} logger nights, limits ±${c1(tempHalf)} °C: too coarse to trust small changes"
                },
                need = "a logger comparison on ${AgreementCalc.TEMP_ACCEPT_NIGHTS} nights with limits within ±${c1(AgreementCalc.TEMP_ACCEPT_HALF_WIDTH_C)} °C, over nights when the logger's reading varied, with the ring following it",
                unlocks = "grade B temperature with the measured band, and change text"),
            GateState(STEPS_CALIBRATED, e.stepPacesCalibrated >= STEP_PACES && e.stepPacesAgree,
                have = when {
                    e.stepPacesCalibrated >= STEP_PACES && !e.stepPacesAgree -> "calibrated, paces disagree"
                    else -> "${e.stepPacesCalibrated} of $STEP_PACES paces; not calibrated"
                },
                need = "counted walks of at least 200 steps at $STEP_PACES paces that agree within ±3%",
                unlocks = "grade B steps and context bands"),
            GateState(SRI, e.sleepWindowDaysInARow >= SRI_DAYS && sriShare != null && sriShare >= SRI_SHARE - EPS,
                have = "${e.sleepWindowDaysInARow} days in a row" + (sriShare?.let { ", ${(it * 100).roundToInt()}% valid" } ?: ""),
                need = "$SRI_DAYS days in a row with few gaps",
                unlocks = "sleep regularity index"),
            GateState(SOCIAL_JETLAG, e.sleepWindowNights28 >= JETLAG_NIGHTS && e.freeNights28 >= JETLAG_FREE && e.workNights28 >= JETLAG_WORK,
                have = "${e.sleepWindowNights28} nights in 28 (${e.freeNights28} free, ${e.workNights28} work)",
                need = "$JETLAG_NIGHTS nights in 28 with $JETLAG_FREE free and $JETLAG_WORK work nights",
                unlocks = "social jetlag"),
        )
    }
}
