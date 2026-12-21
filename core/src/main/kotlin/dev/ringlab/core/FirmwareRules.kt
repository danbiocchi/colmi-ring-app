package dev.ringlab.core

import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.ScienceTags
import dev.ringlab.core.science.ValueTag
import kotlin.math.round

/*
 * Firmware 1.0 rules. Pure logic.
 *
 * A custom R09 firmware "1.0" (marker RL1.xx in the DIS and 93 strings) reports a failure as "no value"
 * instead of a made-up number, stores the RAW skin temperature (no remap), has no random sleep-stage split, and
 * derives HRV and stress from heart-rate changes. History survives an install, so the rules switch by SAMPLE TIME,
 * per device: [FirmwareTimeline] says, for one moment, which firmware wrote the value.
 *
 *   OLD      stock, h1, the R12, anything without the marker: every rule exactly as before
 *   V1       firmware 1.0: the rules below
 *   UNKNOWN  between the last moment the app knew the old firmware ran and the first sync that saw 1.0 (or before
 *            the first sync, when the very first firmware seen was 1.0): old rules, except that temperature is not
 *            used at all (its quantity, remapped or raw, is not known)
 */

/** Which firmware wrote a value. */
enum class FwEra { OLD, V1, UNKNOWN }

/** One firmware string the app saw for a device, at [tSec] (UTC epoch seconds). */
data class FwObservation(val tSec: Long, val firmware: String)

/**
 * The firmware era of every moment of one device. Built from the firmware strings the app saw (change-only rows, and
 * the DIS string each sync run recorded at its start) and the start times of its sync runs. Spans are (from, era): an
 * era holds from its start until the next start.
 */
class FirmwareTimeline private constructor(val spans: List<Pair<Long, FwEra>>) {

    /** The era at [tSec] (UTC epoch seconds). With equal starts the later span wins. */
    fun eraAt(tSec: Long): FwEra {
        var era = FwEra.OLD
        for ((from, e) in spans) {
            if (from <= tSec) era = e else break
        }
        return era
    }

    /** True when any moment is not OLD (the device ran, or may have run, firmware 1.0). */
    val anyNew: Boolean get() = spans.any { it.second != FwEra.OLD }

    /** The first moment that is not OLD; null when every moment is OLD. */
    val firstNotOld: Long? get() = spans.firstOrNull { it.second != FwEra.OLD }?.first

    /** The moments where the era changes, oldest first, as (moment, new era). The first span is left out. */
    val changes: List<Pair<Long, FwEra>> get() = spans.drop(1)

    /** The spans as text ("from:ERA;..."): equal texts mean equal timelines. */
    val signature: String get() = spans.joinToString(";") { "${it.first}:${it.second}" }

    companion object {
        /** Every moment OLD: a device that never showed the 1.0 marker. */
        val ALL_OLD = FirmwareTimeline(listOf(Long.MIN_VALUE to FwEra.OLD))

        /**
         * The timeline from [observations] (firmware strings with the time the app saw them) and [runStarts]
         * (start times of the device's sync runs). Without any 1.0 string: [ALL_OLD].
         *
         * At a change of family between two stored strings (old, then 1.0, or back):
         *  - S = the start of the sync run that stored the new string (the latest run start at or before it; the
         *    string's own time when there is none). From S on the new firmware ran for sure.
         *  - L = the latest moment the old string was known to run: the time of its latest observation. A sync run
         *    start alone is not proof (a run may not have read the string, or read it and stored nothing): only a
         *    run that recorded the string it read is passed in as an observation.
         *  - [L, S) is UNKNOWN: the install happened somewhere in it.
         * Before the first string: OLD when that string is old; UNKNOWN when it is 1.0 (that history may be older).
         */
        fun build(observations: List<FwObservation>, runStarts: List<Long>): FirmwareTimeline {
            val obs = observations.filter { it.firmware.isNotBlank() }.sortedBy { it.tSec }
            if (obs.none { FirmwareRules.isV1(it.firmware) }) return ALL_OLD
            val runs = runStarts.sorted()
            fun runOf(t: Long): Long = runs.lastOrNull { it <= t } ?: t
            fun fam(o: FwObservation): FwEra = if (FirmwareRules.isV1(o.firmware)) FwEra.V1 else FwEra.OLD
            val out = ArrayList<Pair<Long, FwEra>>()
            fun add(from: Long, era: FwEra) {
                val at = maxOf(from, out.lastOrNull()?.first ?: Long.MIN_VALUE)
                out.add(at to era)
            }
            if (fam(obs[0]) == FwEra.OLD) {
                add(Long.MIN_VALUE, FwEra.OLD)
            } else {
                add(Long.MIN_VALUE, FwEra.UNKNOWN)
                add(runOf(obs[0].tSec), FwEra.V1)
            }
            for (k in 1 until obs.size) {
                val now = fam(obs[k])
                if (now == fam(obs[k - 1])) continue
                val s = runOf(obs[k].tSec)
                // The latest observation of the old family (consecutive same-family observations are skipped above,
                // so obs[k - 1] is it). Never a bare run start: that would push L past an install it did not see.
                val l = obs[k - 1].tSec.coerceAtMost(s)
                add(l, FwEra.UNKNOWN)
                add(s, now)
            }
            return FirmwareTimeline(out)
        }
    }
}

/** The 1.0 rules: names, quality flags, provenance tags and the temperature value. */
object FirmwareRules {
    /** The 1.0 marker: `RT09CR2_3.00.03_RL1.00` (DIS), `3.00.03_RL1.00` (93). Any RL1.x counts. */
    private val V1_MARK = Regex("""(^|_)RL1\.\d""")

    fun isV1(firmware: String?): Boolean = firmware != null && V1_MARK.containsMatchIn(firmware)

    /** Stage 2 of a 1.0 night: every asleep minute (no split). */
    const val STAGE_ASLEEP = "asleep"

    /** The stage names of a 1.0 night: as [SLEEP_STAGES], but 2 is "asleep". */
    val SLEEP_STAGES_V1: Map<Int, String> = SLEEP_STAGES + (0x02 to STAGE_ASLEEP)

    fun stageName(id: Int, v1: Boolean): String = (if (v1) SLEEP_STAGES_V1 else SLEEP_STAGES)[id] ?: "unknown_$id"

    /** sleep_sessions.stages_quality of a 1.0 night: there is no stage split at all. */
    const val STAGES_NO_SPLIT = "no_split"

    /** The range 1.0 stores a temperature in (outside it, it stores "no value"). */
    const val TEMP_MIN_C = 20.1
    const val TEMP_MAX_C = 44.9

    fun tempInRange(value: Double): Boolean {
        if (value.isNaN() || value.isInfinite()) return false
        val t = round(value * 10).toLong()
        return t in 201L..449L
    }

    const val R_RAW_TEMP = "raw skin temperature (firmware 1.0)"
    const val R_DERIVED = "derived from heart rate, not used"
    const val R_SPO2 = "not validated, not used"
    const val R_FW_UNKNOWN = "taken while the firmware changed: not used"
    /** The tag reasons that only 1.0 rules give (the Data tab shows them next to the provenance words). */
    val REASONS: Set<String> = setOf(R_RAW_TEMP, R_DERIVED, R_SPO2, R_FW_UNKNOWN)
    const val Q_DERIVED = "derived from heart-rate changes (firmware 1.0), not beat-to-beat"
    const val Q_SPO2 = "library output, not validated (firmware 1.0)"

    private val TEMPS = setOf("skin_temp_c", "skin_temp_est_c", "skin_temp_spot_c", "temperature", "skin_temp", "temp")
    private val HR = setOf("hr", "heart_rate", "hr_live")
    private val DERIVED = setOf("hrv", "hrv_spot", "stress", "stress_spot")
    private val SPO2 = setOf("spo2_min", "spo2_max", "spo2", "spo2_spot")

    /**
     * The `skin_temp_est_c` of a stored reading: OLD the inverse of the vendor remap (as before), V1 the raw value
     * itself (1.0 does not remap), UNKNOWN none (neither rule is known to apply).
     */
    fun skinEstimate(reported: Double, era: FwEra): Double? = when (era) {
        FwEra.OLD -> Temperature.skinEstimate(reported)
        FwEra.V1 -> reported.takeIf { tempInRange(it) }
        FwEra.UNKNOWN -> null
    }

    /** The quality flag (samples.quality) of a value: OLD and UNKNOWN as [DataQuality.classify]. */
    fun quality(metric: String, value: Double, era: FwEra): QualityFlag {
        if (era != FwEra.V1) return DataQuality.classify(metric, value)
        return when (metric) {
            in HR -> QualityFlag(Quality.MEASURED, null)
            in TEMPS -> QualityFlag(Quality.MEASURED, R_RAW_TEMP)
            in DERIVED -> QualityFlag(Quality.ESTIMATE, Q_DERIVED)
            in SPO2 -> QualityFlag(Quality.ESTIMATE, Q_SPO2)
            else -> DataQuality.classify(metric, value)
        }
    }

    /**
     * The context-free provenance tag of a value. OLD: [ScienceTags.initial], as before. UNKNOWN: as OLD, but a
     * history temperature is not usable (its quantity is not known). V1: no fallback-band, clamp or 36.0/36.1 screens
     * (1.0 stores "no value" instead), so no "may be filled in" words; an implausible value or one that is not
     * validated is [Provenance.RING_NOT_VALIDATED]; HRV, stress and SpO2 stay out of use with their own words.
     */
    fun tag(metric: String, value: Double, era: FwEra): ValueTag = when (era) {
        FwEra.OLD -> ScienceTags.initial(metric, value)
        FwEra.UNKNOWN ->
            if (metric == "skin_temp_c" || metric == "skin_temp_est_c") {
                ValueTag(Provenance.RING_NOT_VALIDATED, Grade.X, R_FW_UNKNOWN)
            } else {
                ScienceTags.initial(metric, value)
            }
        FwEra.V1 -> when (metric) {
            in HR ->
                if (value.isNaN() || value < 30.0 || value > 220.0) ValueTag(Provenance.RING_NOT_VALIDATED, Grade.X, ScienceTags.R_IMPLAUSIBLE)
                else ValueTag(Provenance.RING_REPORTED, Grade.B, null)
            in TEMPS ->
                if (tempInRange(value)) ValueTag(Provenance.RING_REPORTED, Grade.C, R_RAW_TEMP)
                else ValueTag(Provenance.RING_NOT_VALIDATED, Grade.X, ScienceTags.R_IMPLAUSIBLE)
            in DERIVED -> ValueTag(Provenance.RING_NOT_VALIDATED, Grade.X, R_DERIVED)
            in SPO2 -> ValueTag(Provenance.RING_NOT_VALIDATED, Grade.X, R_SPO2)
            else -> ScienceTags.initial(metric, value)
        }
    }

    /**
     * Live `69 t s v` status words for a 1.0 ring: 03 is "no value" (the ring gave up; the session closes on its
     * own). Null: use the old words (Protocol.liveHrErrorText).
     */
    fun liveStatusText(status: Int?, v1: Boolean): String? = if (v1 && status == STATUS_NO_VALUE) "no value" else null

    /** `69 t 03 00` on 1.0: no value; the session closes by itself next tick. */
    const val STATUS_NO_VALUE = 3
}
