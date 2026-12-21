package dev.ringlab.app.data

import dev.ringlab.core.DeviceStatus
import dev.ringlab.core.QualityFlag
import dev.ringlab.core.SleepRecord
import dev.ringlab.core.SportStatus
import dev.ringlab.core.TodayTotals
import dev.ringlab.core.Workout
import dev.ringlab.core.WorkoutHr
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import java.time.ZoneId

/*
 * Store methods added on top of RingStore.
 *
 * Kept apart from RingStore so the existing MemoryStore test double compiles
 * unchanged. Implemented by SqliteStore and doubled by MemoryExtraStore
 * (test source). Times named tUtc are ISO UTC strings, as in RingStore.
 */
interface RingExtraStore : FirmwareHistoryReader {
    fun addDeviceStatus(deviceId: Long, runId: Long?, tUtc: String, source: String, status: DeviceStatus)
    fun addTodayTotals(deviceId: Long, tUtc: String, localDate: LocalDate, source: String, totals: TodayTotals)

    /** Inserts only when the latest row of [kind] has a different value. Returns true when a row was written. */
    fun recordDeviceInfo(deviceId: Long, tUtc: String, kind: String, value: String, rawHex: String?): Boolean
    fun latestDeviceInfo(deviceId: Long, kind: String): String?
    fun logSettingSnapshot(deviceId: Long, tUtc: String, kind: String, action: String, valueJson: String, rawHex: String?)
    fun addSleepRecords(deviceId: Long, runId: Long?, records: List<SleepRecord>, zone: ZoneId): UpsertStats
    fun addWorkouts(deviceId: Long, runId: Long?, workouts: List<Workout>, zone: ZoneId): UpsertStats

    /** Returns the rows written; sets hr_fetched = 1 on the workout. */
    fun addWorkoutHr(deviceId: Long, hr: WorkoutHr, zone: ZoneId): Int
    fun newestWorkoutStartRaw(deviceId: Long): Long?

    /** (sportType, startRaw) of every workout whose HR series has not been fetched yet. */
    fun workoutsWithoutHr(deviceId: Long): List<Pair<Int, Long>>
    fun startSportSession(deviceId: Long, sportType: Int, startedUtc: String, startRaw: Long?): Long

    /** Returns false when the tick is a duplicate (same elapsed_s). */
    fun addSportTick(sessionId: Long, status: SportStatus): Boolean
    fun finishSportSession(sessionId: Long, endedUtc: String, endReason: String)
    fun addGestureEvent(row: GestureEventRow): Long
    fun recentGestureEvents(limit: Int): List<GestureEventRow>
    fun syncState(deviceId: Long, kind: String): SyncStateRow?
    fun setSyncState(deviceId: Long, kind: String, lastOkUtc: String, value: String?)

    // app_meta access for SyncEngine
    fun meta(key: String): String?
    fun setMeta(key: String, value: String)

    /**
     * Post-save quality flag for LiveSession.
     * Sets quality/quality_reason of existing samples of [metric] at the given local starts. Returns rows changed.
     */
    fun markQuality(deviceId: Long, metric: String, starts: List<LocalDateTime>, zone: ZoneId, flag: QualityFlag): Int

    /**
     * Firmware 1.0 (app v0.11): bring the stored rows of the device's 1.0 and changeover times up to the 1.0 rules
     * (quality, provenance, the raw `skin_temp_est_c`, "asleep" stage names). Rows of OLD times are not touched; a
     * device that never showed 1.0 is not touched at all. Returns rows changed. Default: nothing to do.
     */
    fun applyFirmwareRules(deviceId: Long): Int = 0

    /**
     * Firmware 1.0 boundary (app v0.11): note in the run's sync_runs row the DIS firmware string the run
     * read at its start ([FirmwareEras.RUN_FW_PREFIX]). Only such a run counts as proof of which firmware ran then.
     * Default: nothing stored.
     */
    fun recordRunFirmware(deviceId: Long, runId: Long, firmware: String) {}
}

data class GestureEventRow(
    val deviceId: Long?,
    val tUtc: String,
    val kind: String,
    val rawHex: String?,
    val gesture: String?,
    val foregroundPkg: String?,
    val actionId: String?,
    val transport: String?,
    val result: String,
    val latencyMs: Long?,
    val id: Long = 0,
)

data class SyncStateRow(val kind: String, val lastOkUtc: String, val value: String?)
