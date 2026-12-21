package dev.ringlab.app.data

import dev.ringlab.app.sensors.RawCsv
import dev.ringlab.core.Sample
import dev.ringlab.core.SleepSession
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.ScienceTags
import dev.ringlab.core.science.ValueTag
import kotlinx.datetime.toJavaLocalDateTime
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/*
 * Storage as the sync sees it, plus the time helpers. No Android classes.
 * Same three layers and the same schema idea as tools/ringlab/ringlab/store.py:
 *   raw_packets   every tx/rx, append-only
 *   samples / sleep_sessions / sleep_stages   what the ring said, decoded
 *
 * Times are stored as ISO-8601 UTC text ("2026-11-30T18:04:05Z") with the
 * local UTC offset in minutes alongside. The ring runs on local wall-clock
 * time, so each timestamp is converted on its own with the device time zone
 * (a week that spans a clock change gets the right offset on each side).
 */

data class UpsertStats(val new: Int = 0, val changed: Int = 0, val unchanged: Int = 0, val collided: Int = 0)

data class StoredDevice(
    val id: Long,
    val address: String,
    val name: String?,
    val model: String?,
    val hardware: String?,
    val firmware: String?,
)

data class StoredSample(
    val metric: String,
    val startUtc: String,
    val durationS: Int,
    val value: Double,
    val localOffsetMin: Int,
    /** "measured" / "may_be_estimated" / "estimate" / "synthetic_split"; null when unknown. */
    val quality: String? = null,
    /** [Provenance.key] stored with the row; null for rows written by the Python tool. */
    val provenance: String? = null,
    /** "A" / "B" / "C" / "X"; null when not stored. */
    val grade: String? = null,
    /** Short reason of the provenance, or null. */
    val provReason: String? = null,
) {
    /** The tag of this row; a row without a stored provenance (written by the Python tool) is tagged from its value. */
    val tag: ValueTag get() = Provenance.fromKey(provenance)?.let { ValueTag(it, Grade.fromKey(grade) ?: Grade.C, provReason) }
        ?: ScienceTags.initial(metric, value)
}

data class StoredStage(val stage: String, val startUtc: String, val minutes: Int)

data class StoredSleep(
    val startUtc: String,
    val endUtc: String,
    val localOffsetMin: Int,
    val endOffsetMin: Int,
    val stages: List<StoredStage>,
    /** "main" (night sleep) or "nap". Superseded rows are never read back. */
    val kind: String = "main",
)

data class Coverage(val name: String, val first: String, val last: String, val count: Int)

/** An earlier sync run: when it started (UTC text) and the phone's UTC offset then. */
data class PreviousSync(val startedUtc: String, val tzOffsetMin: Int?)

/** What the sync writes. */
interface RingStore {
    /** Create the device or refresh it. Null never erases a stored value. Returns its id. */
    fun upsertDevice(address: String, name: String?, model: String?, hardware: String?, firmware: String?): Long

    fun startSync(deviceId: Long, tzOffsetMin: Int): Long

    /** The newest sync run of this device started before run [beforeRunId], or null. */
    fun previousSync(deviceId: Long, beforeRunId: Long): PreviousSync?

    /** Stamp the end of a run; [note] is null for a complete run, else why it was cut short. */
    fun finishSync(runId: Long, note: String?)

    /** Append one packet with the current UTC time. [direction] is "tx" or "rx". */
    fun addRaw(deviceId: Long, runId: Long?, direction: String, char: String?, data: ByteArray)

    /** Upsert decoded samples keyed by (device, metric, start UTC). The newest value wins. */
    fun addSamples(deviceId: Long, runId: Long?, samples: List<Sample>, zone: ZoneId): UpsertStats

    /**
     * Upsert sleep sessions; a changed session has its stages replaced. The SQL store matches
     * on (device, start UTC) first, then on (device, kind, wake date).
     */
    fun addSleep(deviceId: Long, runId: Long?, sessions: List<SleepSession>, zone: ZoneId): UpsertStats

    /**
     * Write the raw packets buffered by [addRaw] now. Call it on every
     * disconnect and when the service is destroyed. A store that writes at once does nothing.
     */
    fun flushRaw() {}
}

/** What the Data screen reads. */
interface RingStoreReader {
    fun devices(): List<StoredDevice>

    /** Samples with loUtc <= start < hiUtc, ordered by start. */
    fun samplesBetween(deviceId: Long, loUtc: String, hiUtc: String): List<StoredSample>

    /** Sleep sessions and naps (not superseded rows) with loUtc <= end < hiUtc, ordered by start, with their stages. */
    fun sleepEndingBetween(deviceId: Long, loUtc: String, hiUtc: String): List<StoredSleep>

    /** Newest [limit] samples of one metric, newest first. */
    fun latestSamples(deviceId: Long, metric: String, limit: Int): List<StoredSample>

    fun coverage(deviceId: Long): List<Coverage>
}

/**
 * The SQL of the app's own raw_samples table (the decoded raw sensor stream),
 * kept free of Android classes so the JVM tests can check its text.
 *
 * One row per raw-stream packet (kind spo2 / ppg / accel / unknown), per
 * heart-rate packet of the experiment (hr) and per mark the user dropped
 * (mark). The numeric columns are [RawCsv.FIELDS]: a column a kind does not
 * have is NULL. Names are quoted: "max" and "min" are also SQL functions.
 */
object RawSamplesTable {
    /** Whole-number columns; the rest of [RawCsv.FIELDS] are REAL. */
    val INTEGER_FIELDS: Set<String> = setOf(
        "raw", "max", "min", "diff", "b5", "b7", "b9", "x12", "y12", "z12", "x16", "y16", "z16", "sub", "bpm", "u16", "mark",
    )

    val CREATE: String = "CREATE TABLE IF NOT EXISTS raw_samples (" +
        "id INTEGER PRIMARY KEY, " +
        "device_id INTEGER NOT NULL REFERENCES devices(id), " +
        "t_utc TEXT NOT NULL, " +
        "elapsed_ms INTEGER NOT NULL, " +
        "kind TEXT NOT NULL, " +
        "hex TEXT NOT NULL, " +
        RawCsv.FIELDS.joinToString(", ") { "\"$it\" " + if (it in INTEGER_FIELDS) "INTEGER" else "REAL" } +
        ")"

    const val CREATE_INDEX = "CREATE INDEX IF NOT EXISTS raw_samples_time ON raw_samples(device_id, t_utc)"

    /** Bind order: device_id, t_utc, elapsed_ms, kind, hex, then [RawCsv.FIELDS]. */
    val INSERT: String = "INSERT INTO raw_samples (device_id, t_utc, elapsed_ms, kind, hex, " +
        RawCsv.FIELDS.joinToString(", ") { "\"$it\"" } + ") VALUES (?, ?, ?, ?, ?, " +
        RawCsv.FIELDS.joinToString(", ") { "?" } + ")"
}

object UtcTime {
    private val SECONDS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
    private val MICROS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'")

    /** UTC date-time -> "2026-11-30T18:04:05Z" (microseconds only if non-zero). */
    fun format(utc: LocalDateTime): String = if (utc.nano != 0) MICROS.format(utc) else SECONDS.format(utc)

    fun parse(text: String): LocalDateTime =
        LocalDateTime.parse(text, if ('.' in text) MICROS else SECONDS)

    /** Now, always with microseconds (what the Python tool writes for packet times). */
    fun now(instant: Instant = Instant.now()): String =
        MICROS.format(LocalDateTime.ofInstant(instant, ZoneOffset.UTC))

    /**
     * Local wall-clock time -> (UTC text, UTC offset in minutes used).
     *
     * The offset returned is always (local wall clock - UTC instant), so the
     * pair converts back to exactly the local time that was given.
     * - Repeated hour (clocks go back): the first occurrence is assumed.
     * - Skipped hour (clocks go forward): read with the offset from BEFORE the
     *   change, which is what a ring that was not re-synced yet means by it.
     * Both are what java.time's atZone() does, and what store.py does.
     */
    fun localToUtc(local: LocalDateTime, zone: ZoneId): Pair<String, Int> {
        val utc = LocalDateTime.ofInstant(local.atZone(zone).toInstant(), ZoneOffset.UTC)
        val offsetMin = Math.round(Duration.between(utc, local).seconds / 60.0).toInt()
        return format(utc) to offsetMin
    }

    fun localToUtc(local: kotlinx.datetime.LocalDateTime, zone: ZoneId): Pair<String, Int> =
        localToUtc(local.toJavaLocalDateTime(), zone)

    /** Stored UTC text + stored offset -> local wall-clock time. */
    fun toLocal(utcText: String, offsetMin: Int): LocalDateTime = parse(utcText).plusMinutes(offsetMin.toLong())
}

/** The newest device_status row (battery / hardware state). */
data class StoredDeviceStatus(
    val tUtc: String,
    val source: String,
    val percent: Int?,
    val charging: Boolean?,
    val millivolts: Int?,
)

/** The newest today_totals row. */
data class StoredTodayTotals(
    val tUtc: String,
    val localDate: String,
    val source: String,
    val steps: Int?,
    val caloriesCal: Int?,
    val distanceM: Int?,
    val activeMin: Int?,
)

data class StoredWorkout(
    val startRaw: Long,
    val sportType: Int,
    val startUtc: String,
    val localOffsetMin: Int,
    val durationS: Int?,
    val distanceM: Int?,
    val caloriesCal: Int?,
    val hrAvg: Int?,
    val hrMin: Int?,
    val hrMax: Int?,
    val steps: Int?,
    val hrFetched: Boolean,
    val hrSamples: Int,
)

/** What the UI reads from the store's tables. */
interface RingExtraReader : FirmwareHistoryReader {
    /** The newest status row, of one [source] ("03", "a0", "730c") or of any when null. */
    fun latestDeviceStatus(deviceId: Long, source: String? = null): StoredDeviceStatus?
    fun latestTodayTotals(deviceId: Long): StoredTodayTotals?

    /** Newest [limit] workouts, newest first. */
    fun recentWorkouts(deviceId: Long, limit: Int): List<StoredWorkout>
}
