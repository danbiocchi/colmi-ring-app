package dev.ringlab.app.data

import dev.ringlab.core.science.ValueTag

/*
 * The science tables and the reads the science engine needs.
 * Implemented by SqlScienceStore (over SqlExec, so the JVM tests run the very same SQL)
 * and doubled by MemoryScienceStore in the test source set. A contract test runs the
 * same cases against both.
 *
 * Times named *Utc are ISO UTC text as everywhere in the store. `day` is ISO local date
 * text ("2026-12-04"): the wake date for night metrics, the calendar date for day metrics.
 *
 * Derived tables (nightly_metrics, baselines, data_gaps, feature_gates) are caches the
 * engine may replace freely. User data (tags, imports, calibrations, baseline_epochs) is
 * only removed by the user's explicit "remove" action on that row.
 */

/** One nightly_metrics row (a night value keyed by wake date, or a day value keyed by calendar date). */
data class NightlyRow(
    val deviceId: Long,
    val day: String,
    val metric: String,
    val value: Double?,
    val value2: Double?,
    val n: Int?,
    val coverage: Double?,
    val provenance: String,
    val grade: String?,
    val status: String,
    val reason: String?,
    val algo: String,
    val detailJson: String?,
    val computedUtc: String,
)

/** One baselines row: the personal baseline of [metric] as of [asOfDay]. */
data class BaselineRow(
    val deviceId: Long,
    val metric: String,
    val asOfDay: String,
    val median: Double?,
    val robustSd: Double?,
    val te: Double?,
    val n: Int,
    val state: String,
    val madFloor: Boolean,
    val epochStart: String?,
    val algo: String,
    val computedUtc: String,
)

/** One baseline_epochs row: nights before [startDay] are ignored by every baseline. */
data class EpochRow(val id: Long, val deviceId: Long, val startDay: String, val reason: String, val createdUtc: String)

/** One calibrations row. [id] is ignored by [ScienceStore.addCalibration]. */
data class CalibrationRow(
    val id: Long = 0,
    val deviceId: Long,
    val kind: String,
    val metric: String?,
    val day: String?,
    val tUtc: String,
    val payloadJson: String,
    val active: Boolean = true,
)

/** One tags row (tags describe the user, not a device). */
data class TagRow(val id: Long, val day: String, val tag: String, val value: Double?, val note: String?, val createdUtc: String)

/** One imports row. [id] is ignored by [ScienceStore.putImport]. */
data class ImportRow(
    val id: Long = 0,
    val sourceDevice: String,
    val sourceKind: String,
    val metric: String,
    val day: String,
    val context: String = "night",
    val value: Double,
    val unit: String?,
    val provenance: String,
    val batch: String?,
    val note: String?,
    val createdUtc: String,
)

/** One feature_gates row. */
data class GateRow(
    val deviceId: Long,
    val gate: String,
    val status: String,
    val evidenceJson: String,
    val decidedUtc: String,
    val decidedBy: String,
    val algo: String?,
)

/** One data_gaps row. */
data class GapRow(val deviceId: Long, val startUtc: String, val endUtc: String, val kind: String, val algo: String)

/** A run of raw_samples rows of one device with no gap over [ScienceStore.RAW_SESSION_GAP_S] seconds. */
data class RawSessionInfo(val startUtc: String, val endUtc: String, val rows: Int, val kinds: Map<String, Int>)

/**
 * One contextual tag for a sample row and the value it was computed for ([ScienceStore.setValueTags]).
 * A NaN [value] stands for a stored NULL.
 */
data class TagUpdate(val startUtc: String, val value: Double, val tag: ValueTag)

/**
 * Size and newest time of a device's raw_samples rows: changes whenever a row is added or removed, so a
 * result derived from the raw rows (the capture check) can be cached on it. One COUNT / MAX query.
 */
data class RawStamp(val rows: Long, val lastUtc: String?)

/** One raw_samples row: its non-null numeric fields by their RawCsv name. */
data class RawSampleRow(val tUtc: String, val elapsedMs: Long, val kind: String, val fields: Map<String, Double>)

interface ScienceStore {
    // ---- samples and provenance

    /**
     * Tag every sample row of the device that has no provenance yet (rows the Python tool wrote). Returns rows tagged.
     * Cheap when there is nothing to do: one indexed probe, no transaction.
     */
    fun fillMissingProvenance(deviceId: Long): Int

    /**
     * Set provenance/prov_reason/grade/prov_algo of existing rows. Never changes value or quality. Returns rows changed;
     * a row whose stored tag and prov_algo already match is not written. NOT value-guarded: a value that changed since
     * the tag was computed gets the tag anyway. The engine uses [setValueTags]; this stays for callers without values.
     */
    fun setTags(deviceId: Long, metric: String, tags: List<Pair<String /*startUtc*/, ValueTag>>, algo: String): Int

    /**
     * [setTags] guarded by value: a row is only written while it still holds [TagUpdate.value], so a value a sync or
     * push stored after the engine's read keeps the tag addSamples gave it. Rows whose stored tag and prov_algo already
     * match are not written. Committed in batches of [TAG_BATCH] rows, so the store lock is released between batches.
     * Returns rows changed.
     */
    fun setValueTags(deviceId: Long, metric: String, updates: List<TagUpdate>, algo: String): Int

    /** First and last local day (ISO text) with any sample, each from the row's own offset; null without samples. */
    fun sampleDayRange(deviceId: Long): Pair<String, String>?

    /**
     * Firmware strings over time, oldest first: device_info rows of kind KIND_FW ("dis_fw", what SyncEngine writes).
     * Only when the device has no such row at all: rows of kind KIND_FW_FALLBACK ("fw_93"). The two kinds are never mixed.
     */
    fun firmwareHistory(deviceId: Long): List<Pair<String /*tUtc*/, String /*value*/>>

    /** Samples of the given metrics only, loUtc <= start < hiUtc, by start time. The engine never reads all metrics of a span at once. */
    fun samples(deviceId: Long, loUtc: String, hiUtc: String, metrics: Set<String>): List<StoredSample>

    /** hr_live rows within +/- windowMin of any of the given times (windows merged before querying). Never a whole-table read. */
    fun liveHrAround(deviceId: Long, centresUtc: List<String>, windowMin: Int): List<StoredSample>

    /**
     * The newest last_ok_utc of a finished sync (quick, regular or full) of the device, or null. Every sync fetches the
     * activity history of today, so hours before it without a step row had no steps (the ring stores no row for them).
     */
    fun lastSyncUtc(deviceId: Long): String? = null

    /** t_utc of device_status rows with charging = 1, loUtc <= t < hiUtc, oldest first. */
    fun chargingTimes(deviceId: Long, loUtc: String, hiUtc: String): List<String>

    /** Main and nap rows (not superseded) with loUtc <= end < hiUtc, by end time, with their stages. */
    fun vendorSleep(deviceId: Long, loUtc: String, hiUtc: String): List<StoredSleep>

    /**
     * Start/end UTC of workouts (start + duration) and sport sessions (ended, else start + last elapsed) that overlap
     * [loUtc, hiUtc), by start. A workout without a duration or a session without an end is left out.
     */
    fun workoutSpans(deviceId: Long, loUtc: String, hiUtc: String): List<Pair<String, String>>

    /** The raw sessions of the device, oldest first. Read page by page, never the whole table at once. */
    fun rawSessions(deviceId: Long): List<RawSessionInfo>

    /** raw_samples rows with loUtc <= t < hiUtc, by time. */
    fun rawSamples(deviceId: Long, loUtc: String, hiUtc: String): List<RawSampleRow>

    /** Row count and newest t_utc of the device's raw_samples: the cache key of anything derived from them. */
    fun rawStamp(deviceId: Long): RawStamp

    // ---- derived caches

    /** Upsert on (device, day, metric). */
    fun putNightly(rows: List<NightlyRow>)

    /** Inclusive day range, by day. */
    fun nightly(deviceId: Long, metric: String, loDay: String, hiDay: String): List<NightlyRow>

    /** Every metric of one day, by metric. */
    fun nightlyOn(deviceId: Long, day: String): List<NightlyRow>

    /** Upsert on (device, metric, as_of_day). */
    fun putBaseline(row: BaselineRow)

    /** [putBaseline] for every row, in one transaction. */
    fun putBaselines(rows: List<BaselineRow>) = rows.forEach(::putBaseline)
    fun baseline(deviceId: Long, metric: String, asOfDay: String): BaselineRow?

    /** Deletes the cached gaps starting in [loUtc, hiUtc) first, then inserts [gaps]. */
    fun replaceGaps(deviceId: Long, loUtc: String, hiUtc: String, gaps: List<GapRow>)

    /** Gaps overlapping [loUtc, hiUtc) (start < hi and end > lo), by start. */
    fun gaps(deviceId: Long, loUtc: String, hiUtc: String): List<GapRow>

    /** Upsert on (device, gate). */
    fun putGate(row: GateRow)

    /** [putGate] for every row, in one transaction. */
    fun putGates(rows: List<GateRow>) = rows.forEach(::putGate)

    /** By gate name. */
    fun gates(deviceId: Long): List<GateRow>

    // ---- user data

    /** True when the epoch is new (unique on device, start day, reason). */
    fun addEpoch(deviceId: Long, startDay: String, reason: String): Boolean

    /** By start day, then id. */
    fun epochs(deviceId: Long): List<EpochRow>

    /** Upsert on (day, tag): an existing row keeps its id and created time. */
    fun putTag(day: String, tag: String, value: Double?, note: String?)
    fun removeTag(day: String, tag: String)

    /** Inclusive day range, by day then tag. */
    fun tags(loDay: String, hiDay: String): List<TagRow>

    /** Returns the new row's id. */
    fun addCalibration(row: CalibrationRow): Long
    fun setCalibrationActive(id: Long, active: Boolean)

    /** Newest first (by t_utc, then id). */
    fun calibrations(deviceId: Long, kind: String): List<CalibrationRow>

    /** Upsert on (source device, metric, day, context); an existing row keeps its id and created time. True when new. */
    fun putImport(row: ImportRow): Boolean
    fun removeImport(id: Long)

    /** Filtered by metric and/or source device when given; by day, then id. */
    fun imports(metric: String?, sourceDevice: String?): List<ImportRow>

    fun meta(key: String): String?
    fun setMeta(key: String, value: String)

    companion object {
        const val KIND_FW = "dis_fw"
        const val KIND_FW_FALLBACK = "fw_93"

        /** A gap longer than this (seconds) between raw_samples rows starts a new raw session. */
        const val RAW_SESSION_GAP_S = 60L

        /** Rows per transaction of [setValueTags] / [setTags]: the store lock is released between batches. */
        const val TAG_BATCH = 300
    }
}
