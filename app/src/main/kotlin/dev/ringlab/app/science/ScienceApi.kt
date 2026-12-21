package dev.ringlab.app.science

import dev.ringlab.core.science.*
import java.time.LocalDate
import java.time.ZoneId

/** One derived value with everything the UI must show next to it. Null value = nothing to show (see status). */
data class MetricView(
    val metric: String,
    val day: LocalDate,
    val status: MetricStatus,
    val value: Double? = null,
    val value2: Double? = null,
    val n: Int? = null,
    val coverage: Double? = null,            // 0..1
    val provenance: Provenance = Provenance.NO_DATA,
    val grade: Grade? = null,
    val reason: String? = null,              // why insufficient / no data / locked; plain words
    val detail: Map<String, String> = emptyMap(),
    val baseline: BaselineView? = null,
    val validation: ValidationView? = null,  // null = "Not validated on this ring"
)

data class BaselineView(
    val state: BaselineState, val nights: Int, val median: Double?, val robustSd: Double?, val te: Double?,
    val deviation: Double?,                  // value - median
    val z: Double?,
)

data class ChangeView(
    val metric: String, val day: LocalDate,
    val nightsInMean: Int, val mean7: Double?, val delta: Double?,
    val tier: ChangeTier, val direction: Direction,
    val nightsBeyond: Int,                   // consecutive most recent valid nights beyond median +/- 1 robust SD, same direction
    val provisional: Boolean,                // baseline state PROVISIONAL
    val mayMessage: Boolean,                 // Change.messageOk and every night in the mean has grade A or B
    val blockedBy: String? = null,           // plain words why no message: "provisional", "inside the error floor", "sleep rule", "grade C"
    val usualSpread: Double? = null,         // the baseline's robust SD (the user's own night-to-night spread), for "your usual 54 bpm ±2"
)

data class NightReport(
    val day: LocalDate,
    val hasData: Boolean,                    // false = a visible gap night
    val window: MetricView?,                 // SLEEP_TIB with detail keys: onset, wake, onsetUnc, wakeUnc, source, gapMin,
                                             // edgeDisagrees, stillStart, stillEnd, vendorStart, vendorEnd (local "HH:mm" or minutes as text)
    val asleep: MetricView?,                 // SLEEP_ASLEEP
    val rhr: MetricView?,
    val temp: MetricView?,                   // null when the device has no temperature sensor
    val hrv: MetricView,                     // LOCKED in v0.6
    val breathing: MetricView,               // LOCKED in v0.6
    val flag: NightFlag, val flagDetail: Map<String, String>,   // rhrDelta, baselineNights, needNights, corroborating, annotation
    val tags: List<String>,
    val gapsText: List<Pair<String, String>>,   // local "HH:mm" start and end of each gap inside the night span
)

data class DayReport(
    val day: LocalDate,
    val hrCount: Int, val hrFlagged: Int, val hrMin: Double?, val hrMax: Double?, val hrMedian: Double?,   // usable values only
    val steps: MetricView?, val energy: MetricView?,             // status INSUFFICIENT = a lower bound only ("at least")
    val gaps: List<Pair<String, String>>,
    val soFar: Boolean = false,              // true for today: shown as "so far", never in a mean or baseline
    val gapHoursDaytime: Double = 0.0,       // hours without data between 07:00 and 22:00
)

data class GateView(val gate: String, val passed: Boolean, val have: String, val need: String, val unlocks: String)

data class ValidationView(
    val metric: String, val referenceDevice: String, val referenceKind: String,
    val isAccuracy: Boolean,                 // AgreementCalc.isAccuracy(kind, metric): only the metric's own reference; else "consistency"
    val n: Int, val bias: Double, val loaLow: Double, val loaHigh: Double, val mape: Double?,
    val demingSlope: Double?, val demingIntercept: Double?, val fewPairs: Boolean,
    val accepted: Boolean? = null,           // temperature only: AgreementCalc.temperatureAccepted; null = no acceptance rule
    val deviationsOnly: Boolean = false,     // temperature: night-to-night deviations compared; absolute values never compared
    val note: String? = null,                // temperature: why not accepted (AgreementCalc.temperatureRejectReason)
)

data class WalkResult(val accepted: Boolean, val ratio: Double?, val reason: String?, val calibration: StepCalibrationView)
data class StepCalibrationView(val calibrated: Boolean, val ratio: Double?, val ratioLow: Double?, val ratioHigh: Double?,
    val walksByPace: Map<String, Int>, val pacesAgree: Boolean = false)
data class UserProfile(val sexMale: Boolean, val birthYear: Int, val heightCm: Int, val weightKg: Double)
data class ImportReport(val added: Int, val updated: Int, val rejected: List<String>)
/** One stored reference entry, for the per-device list with its remove button. */
data class ReferenceEntryView(val id: Long, val sourceDevice: String, val sourceKind: String, val metric: String, val day: LocalDate,
    val context: String, val value: Double, val unit: String?, val provenance: String)
data class CaptureCheckView(val sessions: Int, val seconds: Double, val rateHz: Double?, val passed: Boolean, val verdict: String)
data class TimingView(val sri: Double?, val sriDays: Int, val midSleepMin: Double?, val socialJetlagMin: Double?, val nights: Int,
    val sriValidShare: Double? = null)
/** How past yellow/red nights turned out: the user's own record, shown in the explainer. */
data class FlagStats(val flagged: Int, val flaggedWithTag: Int, val sinceDay: LocalDate?)
data class TagEffectView(val tag: String, val metric: String, val tagged: Int, val untagged: Int,
    val diff: Double?, val ciLow: Double?, val ciHigh: Double?, val reportable: Boolean)
data class RecomputeReport(val days: Int, val retagged: Int, val nights: Int, val millis: Long)

interface ScienceFacade {
    /** Idempotent. Runs the screen, gaps, night and day metrics, baselines and gates for the last [days] days (0 = all history). Call off the main thread. */
    fun recompute(deviceId: Long, today: LocalDate, zone: ZoneId, days: Int = 16): RecomputeReport
    /** Recompute everything if the stored Algo.FINGERPRINT differs. Returns null when nothing was needed. */
    fun recomputeIfStale(deviceId: Long, today: LocalDate, zone: ZoneId): RecomputeReport?

    fun night(deviceId: Long, day: LocalDate): NightReport
    fun nights(deviceId: Long, lastDay: LocalDate, count: Int): List<NightReport>     // newest first, gap nights included
    fun day(deviceId: Long, day: LocalDate): DayReport
    fun change(deviceId: Long, metric: String, day: LocalDate): ChangeView?
    fun timing(deviceId: Long, day: LocalDate): TimingView
    fun gates(deviceId: Long): List<GateView>
    fun validations(deviceId: Long): List<ValidationView>
    fun tagEffects(deviceId: Long): List<TagEffectView>
    fun captureCheck(deviceId: Long): CaptureCheckView
    fun hasTemperature(deviceId: Long): Boolean
    fun flagStats(deviceId: Long): FlagStats

    // ---- user actions (each triggers the needed recompute itself)
    fun setTag(day: LocalDate, tag: String, value: Double?, note: String?)
    fun removeTag(day: LocalDate, tag: String)
    fun tagsOn(day: LocalDate): List<Pair<String, Double?>>
    /**
     * [beforeAgeS]/[afterAgeS]: ages in seconds of the ring totals taken at Start and Stop (null = typed by hand). Both
     * are stored with the walk; a walk with either age above ScienceEngine.WALK_MAX_AGE_S, or with either age null, is
     * stored as inactive and not accepted: only live totals calibrate.
     */
    fun addCountedWalk(deviceId: Long, pace: String, trueSteps: Int, ringBefore: Int, ringAfter: Int,
        beforeAgeS: Long? = null, afterAgeS: Long? = null): WalkResult
    fun stepCalibration(deviceId: Long): StepCalibrationView
    fun addReference(sourceDevice: String, sourceKind: String, metric: String, day: LocalDate, context: String, value: Double): Boolean
    fun importReferenceCsv(text: String): ImportReport
    fun references(): List<String>                                                   // distinct source devices
    fun setProfile(profile: UserProfile)
    fun profile(): UserProfile?
    fun setFreeWeekdays(isoWeekdays: Set<Int>)                                       // default {6, 7}
    fun resetBaseline(deviceId: Long, fromDay: LocalDate, reason: String)            // e.g. "finger changed"
    fun setExperimental(feature: String, on: Boolean)
    fun experimental(feature: String): Boolean

    // Defaults keep facade doubles compiling; ScienceEngine overrides all three.
    /** Every stored reference entry, by device then night. */
    fun referenceEntries(): List<ReferenceEntryView> = emptyList()
    /** Removes one reference entry the user typed or imported, then re-runs the comparisons. Never touches ring data. */
    fun removeReference(id: Long): Unit = throw UnsupportedOperationException("removeReference")
    /** The stored free weekdays (ISO 1..7); {6, 7} until the user saves others. */
    fun freeWeekdays(): Set<Int> = setOf(6, 7)
    /**
     * "Data honesty": per stored metric (hr, steps, finger temperature where the ring has the sensor; never
     * hr_live), the share of values over the last 14 days whose tag is not usable. A description, never a quality
     * score. Null when the facade cannot tell.
     */
    fun fallbackShares(deviceId: Long): Map<String, Double>? = null
}
