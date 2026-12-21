package dev.ringlab.app

import dev.ringlab.app.data.Coverage
import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.app.data.RingExtraReader
import dev.ringlab.app.data.RingExtraStore
import dev.ringlab.app.data.RingStore
import dev.ringlab.app.data.RingStoreReader
import dev.ringlab.app.data.StoredDeviceStatus
import dev.ringlab.app.data.StoredSleep
import dev.ringlab.app.data.StoredStage
import dev.ringlab.app.data.StoredTodayTotals
import dev.ringlab.app.data.StoredWorkout
import dev.ringlab.app.data.SyncStateRow
import dev.ringlab.app.data.UpsertStats
import dev.ringlab.app.data.UtcTime
import dev.ringlab.core.DataQuality
import dev.ringlab.core.DeviceStatus
import dev.ringlab.core.Protocol
import dev.ringlab.core.QualityFlag
import dev.ringlab.core.Sample
import dev.ringlab.core.SleepRecord
import dev.ringlab.core.SleepSession
import dev.ringlab.core.SportStatus
import dev.ringlab.core.TodayTotals
import dev.ringlab.core.Workout
import dev.ringlab.core.WorkoutHr
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toJavaLocalDateTime
import java.time.ZoneId

/*
 * In-memory doubles of the store, with the same rules as
 * SqlRingStore / SqliteStore. ExtraStoreContractTest runs the same scenarios
 * against both, so the two stay in sync.
 */

/** One sleep_sessions row as the SQL store keeps it. */
class MemorySleepRow(
    val id: Long,
    val deviceId: Long,
    var startUtc: String,
    var endUtc: String,
    var offset: Int,
    var endOffset: Int,
    var kind: String,
    var wakeDate: String,
    var source: String,
    var stages: List<StoredStage>,
    var runId: Long?,
) {
    var state: Int? = null
    var segments: Int? = null
    var hrBaseline: Int? = null
    var fwTotalMin: Int? = null
    var fwDeepMin: Int? = null
    var fwLightMin: Int? = null
    var fwAwakeMin: Int? = null

    fun fw(): List<Int?> = listOf(state, segments, hrBaseline, fwTotalMin, fwDeepMin, fwLightMin, fwAwakeMin)
}

/**
 * [MemoryStore] with the sleep identity rule: match on (device, start) first,
 * then on (device, kind, wake date); a stale holder of the key becomes "superseded".
 * Nothing is ever removed. Samples also get their quality flag, as in the SQL store.
 */
open class MemorySleepStore(val base: MemoryStore = MemoryStore()) : RingStore by base, RingStoreReader by base {
    val sleepRows = mutableListOf<MemorySleepRow>()

    override fun addSamples(deviceId: Long, runId: Long?, samples: List<Sample>, zone: ZoneId): UpsertStats {
        val keys = samples.map { Triple(deviceId, it.metric, UtcTime.localToUtc(it.start, zone).first) }
        val before = keys.associateWith { base.samples[it]?.value }
        val stats = base.addSamples(deviceId, runId, samples, zone)
        // MemoryStore keeps no quality: set it where a value was written, as SqlRingStore does.
        for ((i, key) in keys.withIndex()) {
            val stored = base.samples[key] ?: continue
            if (before[key] == null || before[key] != stored.value) {
                base.samples[key] = stored.copy(quality = DataQuality.classify(samples[i].metric, stored.value).quality.key)
            }
        }
        return stats
    }

    private var nextSleepId = 1L

    protected fun byStart(deviceId: Long, startUtc: String) = sleepRows.firstOrNull { it.deviceId == deviceId && it.startUtc == startUtc }

    /** Winner order of the SQL store: highest run id (null lowest), then highest id. */
    protected fun byKey(deviceId: Long, kind: String, wakeDate: String, startUtc: String, endUtc: String, exceptId: Long = -1) = sleepRows
        .filter {
            it.deviceId == deviceId && it.kind == kind && it.wakeDate == wakeDate && it.id != exceptId &&
                it.startUtc < endUtc && it.endUtc > startUtc // same night only (overlapping spans)
        }
        .sortedWith(compareBy<MemorySleepRow>({ it.runId == null }, { -(it.runId ?: 0) }, { -it.id }))
        .firstOrNull()

    protected fun supersedeOthers(deviceId: Long, keep: MemorySleepRow) {
        for (r in sleepRows) {
            if (r.deviceId == deviceId && r.id != keep.id && r.kind == keep.kind && r.wakeDate == keep.wakeDate &&
                r.startUtc < keep.endUtc && r.endUtc > keep.startUtc
            ) {
                r.kind = SUPERSEDED
            }
        }
    }

    protected fun insertSleep(
        deviceId: Long, runId: Long?, sess: SleepSession, kind: String, source: String, zone: ZoneId,
    ): MemorySleepRow {
        val c = Converted(sess, zone)
        val row = MemorySleepRow(nextSleepId++, deviceId, c.startUtc, c.endUtc, c.offset, c.endOffset, kind, c.wakeDate, source, c.stages, runId)
        sleepRows.add(row)
        return row
    }

    protected class Converted(sess: SleepSession, zone: ZoneId) {
        val startUtc: String
        val offset: Int
        val endUtc: String
        val endOffset: Int
        val wakeDate = sess.end.date.toString()
        val stages = sess.stages.map { StoredStage(it.stage, UtcTime.localToUtc(it.start, zone).first, it.minutes) }

        init {
            val (s, o) = UtcTime.localToUtc(sess.start, zone)
            val (e, eo) = UtcTime.localToUtc(sess.end, zone)
            startUtc = s
            offset = o
            endUtc = e
            endOffset = eo
        }
    }

    override fun addSleep(deviceId: Long, runId: Long?, sessions: List<SleepSession>, zone: ZoneId): UpsertStats {
        var new = 0
        var changed = 0
        var unchanged = 0
        for (sess in sessions) {
            val kind = if (sess.kind == NAP) NAP else MAIN
            val source = if (kind == NAP) "3e" else "27"
            val c = Converted(sess, zone)
            val start = byStart(deviceId, c.startUtc)
            val match = start ?: byKey(deviceId, kind, c.wakeDate, c.startUtc, c.endUtc)
            if (match == null) {
                insertSleep(deviceId, runId, sess, kind, source, zone)
                new++
                continue
            }
            if (start != null && match.kind == kind && match.wakeDate == c.wakeDate && match.endUtc == c.endUtc && match.stages == c.stages) {
                unchanged++
            } else {
                match.startUtc = c.startUtc
                match.endUtc = c.endUtc
                match.offset = c.offset
                match.endOffset = c.endOffset
                match.runId = runId
                match.kind = kind
                match.wakeDate = c.wakeDate
                match.source = source
                match.stages = c.stages
                changed++
            }
            supersedeOthers(deviceId, match)
        }
        return UpsertStats(new, changed, unchanged)
    }

    override fun sleepEndingBetween(deviceId: Long, loUtc: String, hiUtc: String): List<StoredSleep> = sleepRows
        .filter { it.deviceId == deviceId && it.kind != SUPERSEDED && it.endUtc >= loUtc && it.endUtc < hiUtc }
        .sortedBy { it.startUtc }
        .map { StoredSleep(it.startUtc, it.endUtc, it.offset, it.endOffset, it.stages, it.kind) }

    override fun coverage(deviceId: Long): List<Coverage> {
        val out = base.coverage(deviceId).filter { it.name != "sleep" }.toMutableList()
        val nights = sleepRows.filter { it.deviceId == deviceId && it.kind != SUPERSEDED }
        if (nights.isNotEmpty()) out.add(Coverage("sleep", nights.minOf { it.startUtc }, nights.maxOf { it.startUtc }, nights.size))
        return out
    }

    companion object {
        const val MAIN = "main"
        const val NAP = "nap"
        const val SUPERSEDED = "superseded"
    }
}

/** [RingExtraStore] as plain collections, on top of [MemorySleepStore]. */
class MemoryExtraStore(base: MemoryStore = MemoryStore()) : MemorySleepStore(base), RingExtraStore, RingExtraReader {
    data class StatusRow(val deviceId: Long, val runId: Long?, val tUtc: String, val source: String, val status: DeviceStatus)
    data class TotalsRow(val deviceId: Long, val tUtc: String, val localDate: LocalDate, val source: String, val totals: TodayTotals)
    data class InfoRow(val deviceId: Long, val tUtc: String, val kind: String, val value: String, val rawHex: String?)
    data class SettingRow(val deviceId: Long, val tUtc: String, val kind: String, val action: String, val valueJson: String, val rawHex: String?)
    class WorkoutRow(val id: Long, val deviceId: Long, var workout: Workout, var startUtc: String, var offset: Int, var runId: Long?) {
        var hrFetched = false
        var hr: List<Triple<String, Int, Int>> = emptyList() // (t_utc, bpm, interval_s)
    }
    class SportRow(val id: Long, val deviceId: Long, val sportType: Int, val startedUtc: String, val startRaw: Long?) {
        var endedUtc: String? = null
        var endReason: String? = null
        var last: SportStatus? = null
        val ticks = LinkedHashMap<Int, SportStatus>()
    }

    val statusRows = mutableListOf<StatusRow>()
    val totalsRows = mutableListOf<TotalsRow>()
    val infoRows = mutableListOf<InfoRow>()
    val settingRows = mutableListOf<SettingRow>()
    val workoutRows = mutableListOf<WorkoutRow>()
    val sportRows = mutableListOf<SportRow>()
    val gestureRows = mutableListOf<GestureEventRow>()
    val syncStates = LinkedHashMap<Pair<Long, String>, SyncStateRow>()
    val metaValues = LinkedHashMap<String, String>()

    override fun addDeviceStatus(deviceId: Long, runId: Long?, tUtc: String, source: String, status: DeviceStatus) {
        statusRows.add(StatusRow(deviceId, runId, tUtc, source, status))
    }

    override fun addTodayTotals(deviceId: Long, tUtc: String, localDate: LocalDate, source: String, totals: TodayTotals) {
        totalsRows.add(TotalsRow(deviceId, tUtc, localDate, source, totals))
    }

    override fun recordDeviceInfo(deviceId: Long, tUtc: String, kind: String, value: String, rawHex: String?): Boolean {
        if (latestDeviceInfo(deviceId, kind) == value) return false
        infoRows.add(InfoRow(deviceId, tUtc, kind, value, rawHex))
        return true
    }

    override fun latestDeviceInfo(deviceId: Long, kind: String): String? =
        infoRows.withIndex().filter { it.value.deviceId == deviceId && it.value.kind == kind }
            .maxWithOrNull(compareBy({ it.value.tUtc }, { it.index }))?.value?.value

    override fun logSettingSnapshot(deviceId: Long, tUtc: String, kind: String, action: String, valueJson: String, rawHex: String?) {
        settingRows.add(SettingRow(deviceId, tUtc, kind, action, valueJson, rawHex))
    }

    override fun addSleepRecords(deviceId: Long, runId: Long?, records: List<SleepRecord>, zone: ZoneId): UpsertStats {
        var new = 0
        var changed = 0
        var unchanged = 0
        for (r in records) {
            val sess = recordSession(r) ?: continue
            val c = Converted(sess, zone)
            val fw = listOf<Int?>(r.state, r.segments, r.hrBaseline, r.totalMin, r.deepMin, r.lightMin, r.awakeMin)
            val start = byStart(deviceId, c.startUtc)
            val match = start ?: byKey(deviceId, MAIN, c.wakeDate, c.startUtc, c.endUtc)
            if (match == null) {
                val row = insertSleep(deviceId, runId, sess, MAIN, "11", zone)
                setFw(row, fw)
                new++
                continue
            }
            val own = match.source == "11"
            val spanSame = !own || (start != null && match.kind == MAIN && match.wakeDate == c.wakeDate &&
                match.endUtc == c.endUtc && match.stages == c.stages)
            if (match.fw() == fw && spanSame && (own || match.kind == MAIN)) {
                unchanged++
            } else {
                setFw(match, fw)
                if (own) {
                    match.startUtc = c.startUtc
                    match.endUtc = c.endUtc
                    match.offset = c.offset
                    match.endOffset = c.endOffset
                    match.runId = runId
                    match.kind = MAIN
                    match.wakeDate = c.wakeDate
                    match.stages = c.stages
                } else if (match.kind != MAIN) {
                    match.kind = MAIN
                }
                changed++
            }
            supersedeOthers(deviceId, match)
        }
        return UpsertStats(new, changed, unchanged)
    }

    private fun setFw(row: MemorySleepRow, fw: List<Int?>) {
        row.state = fw[0]
        row.segments = fw[1]
        row.hrBaseline = fw[2]
        row.fwTotalMin = fw[3]
        row.fwDeepMin = fw[4]
        row.fwLightMin = fw[5]
        row.fwAwakeMin = fw[6]
    }

    /** Same fallback as SqlRingStore: no stages -> the wake date (2000-01-01 + dayNumber) at the end minute. */
    private fun recordSession(r: SleepRecord): SleepSession? {
        r.session?.let { return it.copy(kind = MAIN) }
        if (r.startMinute !in 0 until 1440 || r.endMinute !in 0 until 1440) return null
        val wake = java.time.LocalDate.of(2000, 1, 1).plusDays(r.dayNumber)
        val end = wake.atStartOfDay().plusMinutes(r.endMinute.toLong())
        val start = (if (r.startMinute > r.endMinute) wake.minusDays(1) else wake).atStartOfDay().plusMinutes(r.startMinute.toLong())
        fun k(t: java.time.LocalDateTime) = LocalDateTime(t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, t.second)
        return SleepSession(k(start), k(end), emptyList(), MAIN)
    }

    override fun addWorkouts(deviceId: Long, runId: Long?, workouts: List<Workout>, zone: ZoneId): UpsertStats {
        var new = 0
        var changed = 0
        var unchanged = 0
        var collided = 0
        val seen = HashSet<Long>()
        for (w in workouts) {
            if (!seen.add(w.startRaw)) {
                collided++
                continue
            }
            val (startUtc, offset) = UtcTime.localToUtc(w.startLocal, zone)
            val old = workoutRows.firstOrNull { it.deviceId == deviceId && it.workout.startRaw == w.startRaw }
            when {
                old == null -> {
                    workoutRows.add(WorkoutRow(workoutRows.size + 1L, deviceId, w, startUtc, offset, runId))
                    new++
                }
                old.workout.sportType == w.sportType && old.workout.tlvHex == w.tlvHex && old.startUtc == startUtc -> unchanged++
                else -> {
                    old.workout = w
                    old.startUtc = startUtc
                    old.offset = offset
                    old.runId = runId
                    changed++
                }
            }
        }
        return UpsertStats(new, changed, unchanged, collided)
    }

    override fun addWorkoutHr(deviceId: Long, hr: WorkoutHr, zone: ZoneId): Int {
        val row = workoutRows.firstOrNull { it.deviceId == deviceId && it.workout.startRaw == hr.startRaw } ?: return 0
        val start = Protocol.workoutLocalStart(hr.startRaw).toJavaLocalDateTime()
        val (offsets, interval) = dev.ringlab.core.workoutHrOffsets(hr.bpm.size, hr.intervalS, row.workout.durationS)
        row.hr = hr.bpm.mapIndexed { i, bpm ->
            Triple(UtcTime.localToUtc(start.plusSeconds(offsets[i]), zone).first, bpm, interval)
        }
        row.hrFetched = true
        return hr.bpm.size
    }

    override fun newestWorkoutStartRaw(deviceId: Long): Long? =
        workoutRows.filter { it.deviceId == deviceId }.maxOfOrNull { it.workout.startRaw }

    override fun workoutsWithoutHr(deviceId: Long): List<Pair<Int, Long>> =
        workoutRows.filter { it.deviceId == deviceId && !it.hrFetched }.sortedBy { it.workout.startRaw }
            .map { it.workout.sportType to it.workout.startRaw }

    override fun recentWorkouts(deviceId: Long, limit: Int): List<StoredWorkout> =
        workoutRows.filter { it.deviceId == deviceId }.sortedByDescending { it.workout.startRaw }.take(limit).map {
            val w = it.workout
            StoredWorkout(
                w.startRaw, w.sportType, it.startUtc, it.offset, w.durationS, w.distanceM, w.caloriesCal,
                w.hrAvg, w.hrMin, w.hrMax, w.steps, it.hrFetched, it.hr.size,
            )
        }

    override fun startSportSession(deviceId: Long, sportType: Int, startedUtc: String, startRaw: Long?): Long {
        sportRows.add(SportRow(sportRows.size + 1L, deviceId, sportType, startedUtc, startRaw))
        return sportRows.last().id
    }

    override fun addSportTick(sessionId: Long, status: SportStatus): Boolean {
        val row = sportRows.first { it.id == sessionId }
        if (status.elapsedS in row.ticks) return false
        row.ticks[status.elapsedS] = status
        val last = row.last
        if (last == null || last.elapsedS <= status.elapsedS) row.last = status
        return true
    }

    override fun finishSportSession(sessionId: Long, endedUtc: String, endReason: String) {
        val row = sportRows.first { it.id == sessionId }
        row.endedUtc = endedUtc
        row.endReason = endReason
    }

    override fun addGestureEvent(row: GestureEventRow): Long {
        val id = gestureRows.size + 1L
        gestureRows.add(row.copy(id = id))
        return id
    }

    override fun recentGestureEvents(limit: Int): List<GestureEventRow> = gestureRows.asReversed().take(limit)

    override fun syncState(deviceId: Long, kind: String): SyncStateRow? = syncStates[deviceId to kind]

    override fun setSyncState(deviceId: Long, kind: String, lastOkUtc: String, value: String?) {
        syncStates[deviceId to kind] = SyncStateRow(kind, lastOkUtc, value)
    }

    override fun meta(key: String): String? = metaValues[key]

    override fun setMeta(key: String, value: String) {
        metaValues[key] = value
    }

    /** The reasons set by [markQuality], by sample key (MemoryStore's StoredSample has no reason field). */
    val qualityReasons = LinkedHashMap<Triple<Long, String, String>, String?>()

    override fun markQuality(deviceId: Long, metric: String, starts: List<LocalDateTime>, zone: ZoneId, flag: QualityFlag): Int {
        var count = 0
        for (start in starts.distinct()) {
            val key = Triple(deviceId, metric, UtcTime.localToUtc(start, zone).first)
            val stored = base.samples[key] ?: continue
            base.samples[key] = stored.copy(quality = flag.quality.key)
            qualityReasons[key] = flag.reason
            count++
        }
        return count
    }

    override fun latestDeviceStatus(deviceId: Long, source: String?): StoredDeviceStatus? =
        statusRows.withIndex().filter { it.value.deviceId == deviceId && (source == null || it.value.source == source) }
            .maxWithOrNull(compareBy({ it.value.tUtc }, { it.index }))?.value
            ?.let { StoredDeviceStatus(it.tUtc, it.source, it.status.percent, it.status.charging, it.status.millivolts) }

    override fun latestTodayTotals(deviceId: Long): StoredTodayTotals? =
        totalsRows.withIndex().filter { it.value.deviceId == deviceId }
            .maxWithOrNull(compareBy({ it.value.tUtc }, { it.index }))?.value
            ?.let {
                StoredTodayTotals(
                    it.tUtc, it.localDate.toString(), it.source, it.totals.steps, it.totals.caloriesCal, it.totals.distanceM,
                    it.totals.activeMinutes,
                )
            }
}
