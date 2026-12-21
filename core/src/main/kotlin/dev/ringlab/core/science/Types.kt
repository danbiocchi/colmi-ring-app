package dev.ringlab.core.science

typealias EpochDay = Long
typealias LocalMin = Long

/** Where a value came from. [key] is what the store writes. */
enum class Provenance(val key: String) {
    APP_COMPUTED("app_computed"),
    RING_REPORTED("ring_reported_unverified"),
    LIKELY_SUBSTITUTED("likely_substituted"),
    VENDOR_SYNTHETIC("vendor_synthetic"),
    EXTERNAL_IMPORT("external_import"),
    USER_ENTERED("user_entered"),
    NO_DATA("no_data"),
    /**
     * Firmware 1.0 only: a ring number that is not made up, but not validated either
     * (HRV and stress derived from heart rate, SpO2 from an unvalidated library). Never used, like the vendor's.
     */
    RING_NOT_VALIDATED("ring_not_validated");

    /** True only for values that may enter the ring's own nightly metrics, baselines, trends and messages. */
    val usable: Boolean get() = this == APP_COMPUTED || this == RING_REPORTED

    companion object {
        fun fromKey(key: String?): Provenance? = entries.firstOrNull { it.key == key }
    }
}

/** Confidence grade shown in the UI. X = likely substituted or fabricated. */
enum class Grade(val key: String) {
    A("A"), B("B"), C("C"), X("X");

    companion object {
        fun fromKey(key: String?): Grade? = entries.firstOrNull { it.key == key }
    }
}

data class ValueTag(val provenance: Provenance, val grade: Grade, val reason: String?)

/** One heart-rate value on the local time line. */
data class HrPoint(val t: LocalMin, val bpm: Double)

/** What the contextual screen knows besides the stored series. Built by the engine. */
data class ScreenContext(
    val live: List<HrPoint>,                       // usable hr_live values (non-frozen), any order
    val sleepState: List<LongRange>,               // LocalMin spans in which the ring was in its ASLEEP state (VendorScreen.sleepStateSpans)
    val workouts: List<LongRange>,                 // LocalMin spans of workouts / sport sessions
    val hourSteps: Map<Long, Int>,                 // LocalMin / 60 -> vendor steps in that hour (absent = no record)
    val intervalMin: Int,                          // inferred spacing of stored hr samples (Wear.inferIntervalMin)
    /**
     * Firmware 1.0: true for a time whose value 1.0 wrote. 1.0 stores "no value"
     * instead of a fill, so the fallback-band and stale-run rules do not apply there. Default: never (old rules).
     */
    val firmware10: (LocalMin) -> Boolean = { false },
)

/** One night (or day) value in a history. excluded = kept out of baselines (tag or carry-over); invalid nights are simply absent. */
data class NightPoint(val day: EpochDay, val value: Double, val excluded: Boolean)

/** A personal baseline. median, robustSd and te are null when state is NONE. */
data class Baseline(val state: BaselineState, val n: Int, val median: Double?, val robustSd: Double?, val madFloor: Boolean, val te: Double?)

enum class BaselineState { NONE, PROVISIONAL, ESTABLISHED }
enum class ChangeTier { NONE, POSSIBLE, LIKELY, VERY_LIKELY }
enum class Direction { ABOVE, BELOW, SAME }
/** ANNOTATED = an illness or vaccination night (or its carry-over nights): shown with the tag, never coloured. */
enum class NightFlag { LEARNING, NO_DATA, GREEN, YELLOW, RED, ANNOTATED }

/** Status of one derived night or day value. */
enum class MetricStatus(val key: String) {
    OK("ok"), INSUFFICIENT("insufficient"), NO_DATA("no_data"), NOT_INTERPRETED("not_interpreted"), LOCKED("locked");

    companion object {
        fun fromKey(key: String?): MetricStatus? = entries.firstOrNull { it.key == key }
    }
}

/** Names of derived metrics (nightly_metrics.metric, baselines.metric). */
object Metrics {
    const val SLEEP_ONSET = "sleep_onset_min"       // minutes from local midnight of the wake date; negative = before midnight
    const val SLEEP_WAKE = "sleep_wake_min"         // minutes from local midnight of the wake date
    const val SLEEP_TIB = "sleep_tib_min"           // wake - onset
    const val SLEEP_ASLEEP = "sleep_asleep_min"     // value = high end of the range, value2 = low end
    const val SLEEP_MID = "sleep_mid_min"           // onset + tib / 2
    const val RHR = "rhr_night"                     // value = median, value2 = 10th percentile (null under 20 readings)
    const val TEMP = "temp_nft"                     // value = 20% trimmed mean of skin estimates, value2 = upper-quartile mean
    const val LN_RMSSD = "ln_rmssd"                 // value = median ln RMSSD, value2 = RMSSD in ms
    const val BREATHING = "breathing_rate"
    const val STEPS = "steps_day"                   // value = vendor steps, value2 = calibrated steps (null if not calibrated)
    const val ENERGY = "energy_day"                 // value = total kcal estimate, value2 = active kcal estimate
    val BASELINED: List<String> = listOf(RHR, TEMP, LN_RMSSD, BREATHING, SLEEP_TIB, SLEEP_ONSET, SLEEP_WAKE, SLEEP_MID, STEPS)
    /** Sleep timing metrics: the stricter change rule applies. */
    val SLEEP: Set<String> = setOf(SLEEP_ONSET, SLEEP_WAKE, SLEEP_TIB, SLEEP_MID, SLEEP_ASLEEP)
}

/** Algorithm versions stored with every derived value. Bump one when its rule changes. */
object Algo {
    const val SCREEN = "vs1"
    const val GAPS = "gp1"
    const val SLEEP_WINDOW = "sw2"
    const val RHR = "nhr2"
    const val TEMP = "nt1"
    const val STEPS = "st2"
    const val ENERGY = "en1"
    const val BASELINE = "bl1"
    const val CHANGE = "ch1"
    const val NIGHT_FLAG = "ns1"
    const val HRV = "hrv1"
    const val BREATHING = "br1"
    const val ACTIVATION = "ac1"
    const val CAPTURE = "cc1"
    const val AGREEMENT = "ag2"
    /** One string that changes when any version changes; the engine stores it and recomputes history on a change. */
    val FINGERPRINT: String = listOf(SCREEN, GAPS, SLEEP_WINDOW, RHR, TEMP, STEPS, ENERGY, BASELINE, CHANGE, NIGHT_FLAG,
        HRV, BREATHING, ACTIVATION, CAPTURE, AGREEMENT).joinToString("+")
}

/** Tags that keep a night out of every baseline. */
object TagNames {
    const val ALCOHOL = "alcohol"; const val ILLNESS = "illness"; const val VACCINATION = "vaccination"
    const val TRAVEL = "travel"; const val HOT_ROOM = "hot_room"
    const val HARD_TRAINING = "hard_training"; const val LATE_MEAL = "late_meal"; const val CAFFEINE_LATE = "caffeine_late"
    const val SHORT_SLEEP = "short_sleep"; const val PERIOD = "period"; const val FELT_STRESS = "felt_stress"; const val OTHER = "other"
    val EXCLUDE_FROM_BASELINE: Set<String> = setOf(ALCOHOL, ILLNESS, VACCINATION, TRAVEL, HOT_ROOM)
    /** Tags whose exclusion carries over to the following nights and whose nights are annotated, not coloured. */
    val CARRY_OVER: Set<String> = setOf(ILLNESS, VACCINATION)
    val ALL: List<String> = listOf(ALCOHOL, ILLNESS, VACCINATION, TRAVEL, HOT_ROOM, HARD_TRAINING, LATE_MEAL,
        CAFFEINE_LATE, SHORT_SLEEP, PERIOD, FELT_STRESS, OTHER)
}

/**
 * The context-free tag of one stored sample: what can be said from the metric and value alone.
 * The store writes it on insert and the migration uses it for old rows. The contextual screen
 * (VendorScreen, run by the engine) may later change `hr` rows only.
 */
object ScienceTags {
    const val R_SYNTHETIC = "made up by the ring's software every time"
    const val R_HR_BAND = "inside a fallback band (40-49 or 95-104), not yet corroborated"
    const val R_IMPLAUSIBLE = "outside the plausible range"
    const val R_SPO2_SPOT = "the ring's software cannot report values below 93%"
    const val R_TEMP_FALLBACK = "36.0/36.1 is what the ring stores when a reading fails"
    const val R_TEMP_CLAMP = "clamped value: not worn, or 16 C or colder"
    const val R_TEMP_LIVE = "live temperature is replaced by random values below 35.0"
    const val R_FROZEN = "frozen during the ring's SpO2 job"
    const val R_FORMULA = "vendor formula on steps and profile"
    const val R_UNKNOWN = "unknown metric: not screened"

    val SYNTHETIC_METRICS: Set<String> = setOf("hrv", "hrv_spot", "stress", "stress_spot", "spo2_min", "spo2_max", "spo2")

    fun initial(metric: String, value: Double): ValueTag = when (metric) {
        in SYNTHETIC_METRICS -> ValueTag(Provenance.VENDOR_SYNTHETIC, Grade.X, R_SYNTHETIC)
        "hr", "heart_rate" -> when {
            value.isNaN() || value < 30.0 || value > 220.0 -> ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, R_IMPLAUSIBLE)
            (value >= 40.0 && value <= 49.0) || (value >= 95.0 && value <= 104.0) ->
                ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, R_HR_BAND)
            else -> ValueTag(Provenance.RING_REPORTED, Grade.B, null)
        }
        "hr_live" ->
            if (value.isNaN() || value < 30.0 || value > 220.0) ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, R_IMPLAUSIBLE)
            else ValueTag(Provenance.RING_REPORTED, Grade.B, null)
        "spo2_spot" -> ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, R_SPO2_SPOT)
        "skin_temp_c", "temperature", "skin_temp", "temp" -> {
            val t = Math.round(value * 10)
            when {
                t == 360L || t == 361L -> ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, R_TEMP_FALLBACK)
                t <= 345L -> ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, R_TEMP_CLAMP)
                else -> ValueTag(Provenance.RING_REPORTED, Grade.C, null)
            }
        }
        "skin_temp_est_c" -> {
            val h = Math.round(value * 100)   // 28.00 and 29.15 are the inverse remap of 36.0 and 36.1
            if (h == 2800L || h == 2915L) ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, R_TEMP_FALLBACK)
            else ValueTag(Provenance.RING_REPORTED, Grade.C, null)
        }
        "skin_temp_spot_c" -> ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, R_TEMP_LIVE)
        "distance_m", "distance", "calories" -> ValueTag(Provenance.RING_REPORTED, Grade.C, R_FORMULA)
        "steps", "movement", "active_min" -> ValueTag(Provenance.RING_REPORTED, Grade.C, null)
        // Safe default: a new or misspelt metric is not usable until it gets its own rule here.
        else -> ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, R_UNKNOWN)
    }

    /** The tag for an `hr_live` value inside a frozen run (LiveSession marks these after saving). */
    val FROZEN: ValueTag = ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, R_FROZEN)
}
