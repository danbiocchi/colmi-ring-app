package dev.ringlab.app.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.ringlab.app.sensors.RawCsv
import dev.ringlab.app.sensors.RawRow
import dev.ringlab.core.DataQuality
import dev.ringlab.core.DeviceStatus
import dev.ringlab.core.FirmwareRules
import dev.ringlab.core.FirmwareTimeline
import dev.ringlab.core.FwEra
import dev.ringlab.core.Protocol
import dev.ringlab.core.Quality
import dev.ringlab.core.QualityFlag
import dev.ringlab.core.Sample
import dev.ringlab.core.SleepRecord
import dev.ringlab.core.SleepSession
import dev.ringlab.core.SportStatus
import dev.ringlab.core.TodayTotals
import dev.ringlab.core.Workout
import dev.ringlab.core.WorkoutHr
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.ScienceTags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.datetime.toJavaLocalDateTime
import java.io.File
import java.time.ZoneId

/**
 * Every query and upsert of the app's database, written against [SqlExec] only, so the
 * very same code runs on Android ([SqliteStore]) and on the JVM tests (sqlite-jdbc).
 *
 * Calls are serialized on this object. Raw packets go through [RawPacketWriter] when a
 * [rawScope] is given (the app), else they are inserted at once (tests, tools).
 * Lock order: the raw writer's lock is never taken while this object's lock is held
 * ([flushRaw], [finishSync] and [close] flush BEFORE they lock), so the background flush
 * (writer lock, then this lock) cannot deadlock with them.
 */
class SqlRingStore(
    private val db: SqlExec,
    rawScope: CoroutineScope? = null,
    private val appVersion: String = SqliteStore.APP_VERSION,
    private val clock: () -> String = { UtcTime.now() },
) : RingStore, RingStoreReader, RingExtraStore, RingExtraReader {

    private companion object {
        /** The metrics whose stored rows [applyFirmwareRules] brings up to the 1.0 rules (hr_live keeps its own marks). */
        val FIX_METRICS: Set<String> = setOf(
            "hr", "skin_temp_c", "skin_temp_est_c", "skin_temp_spot_c", "stress", "stress_spot", "hrv", "hrv_spot",
            "spo2_min", "spo2_max", "spo2_spot",
        )
    }

    private val lock = Any()
    private val raw: RawPacketWriter? = rawScope?.let { RawPacketWriter(it, ::writeRawRows, clock = clock) }

    private fun <T> locked(block: () -> T): T = synchronized(lock, block)

    /** One transaction under the lock. Never nested. */
    private fun <T> tx(block: () -> T): T = locked {
        db.exec("BEGIN")
        val result = try {
            block()
        } catch (e: Throwable) {
            try {
                db.exec("ROLLBACK")
            } catch (rollback: Throwable) {
                e.addSuppressed(rollback)
            }
            throw e
        }
        db.exec("COMMIT")
        result
    }

    private fun q(sql: String, vararg args: Any?): List<List<Any?>> = db.query(sql, args.toList())
    private fun x(sql: String, vararg args: Any?) = db.exec(sql, args.toList())
    private fun one(sql: String, vararg args: Any?): List<Any?>? = db.query(sql, args.toList()).firstOrNull()
    private fun lastId(): Long = (db.query("SELECT last_insert_rowid()").first()[0] as Number).toLong()

    private fun Any?.long(): Long? = (this as Number?)?.toLong()
    private fun Any?.int(): Int? = (this as Number?)?.toInt()
    private fun Any?.dbl(): Double? = (this as Number?)?.toDouble()
    private fun Any?.str(): String? = this as String?
    private fun Boolean?.bit(): Long? = this?.let { if (it) 1L else 0L }

    // ------------------------------------------------------------- devices and runs

    override fun upsertDevice(address: String, name: String?, model: String?, hardware: String?, firmware: String?): Long = tx {
        val now = clock()
        val id = one("SELECT id FROM devices WHERE address = ?", address)?.get(0).long()
        if (id == null) {
            x(
                "INSERT INTO devices (address, name, model, hardware, firmware, first_seen_utc, last_seen_utc)" +
                    " VALUES (?, ?, ?, ?, ?, ?, ?)",
                address, name, model, hardware, firmware, now, now,
            )
            lastId()
        } else {
            x(
                "UPDATE devices SET name = COALESCE(?, name), model = COALESCE(?, model)," +
                    " hardware = COALESCE(?, hardware), firmware = COALESCE(?, firmware)," +
                    " last_seen_utc = ? WHERE id = ?",
                name, model, hardware, firmware, now, id,
            )
            id
        }
    }

    override fun startSync(deviceId: Long, tzOffsetMin: Int): Long = tx {
        x(
            "INSERT INTO sync_runs (device_id, started_utc, tz_offset_min, ringlab_version) VALUES (?, ?, ?, ?)",
            deviceId, clock(), tzOffsetMin, appVersion,
        )
        lastId()
    }

    override fun previousSync(deviceId: Long, beforeRunId: Long): PreviousSync? = locked {
        one(
            "SELECT started_utc, tz_offset_min FROM sync_runs WHERE device_id = ? AND id < ? ORDER BY id DESC LIMIT 1",
            deviceId, beforeRunId,
        )?.let { PreviousSync(it[0] as String, it[1].int()) }
    }

    override fun finishSync(runId: Long, note: String?) {
        flushRaw()
        locked {
            // A given note replaces the stored one, as before; only the run's DIS marker (v0.11) is kept in front of it.
            val stored = one("SELECT note FROM sync_runs WHERE id = ?", runId)?.get(0).str()
            val merged = if (note == null) stored else {
                FirmwareEras.runFirmwareOf(stored)?.let { FirmwareEras.RUN_FW_PREFIX + it + FirmwareEras.RUN_FW_SEPARATOR + note } ?: note
            }
            x("UPDATE sync_runs SET finished_utc = ?, note = ? WHERE id = ?", clock(), merged, runId)
        }
    }

    // ------------------------------------------------------------- raw packets

    override fun addRaw(deviceId: Long, runId: Long?, direction: String, char: String?, data: ByteArray) {
        require(direction == "tx" || direction == "rx") { "direction must be 'tx' or 'rx', got $direction" }
        val writer = raw
        if (writer != null) {
            writer.add(deviceId, runId, direction, char, data)
        } else {
            writeRawRows(listOf(RawPacketRow(deviceId, runId, clock(), direction, char, Protocol.toHex(data))))
        }
    }

    /** Write raw rows in one transaction, in order. */
    fun writeRawRows(rows: List<RawPacketRow>) {
        if (rows.isEmpty()) return
        tx {
            for (r in rows) {
                x(
                    "INSERT INTO raw_packets (device_id, sync_run_id, t_utc, dir, char, hex) VALUES (?, ?, ?, ?, ?, ?)",
                    r.deviceId, r.runId, r.tUtc, r.direction, r.char, r.hex,
                )
            }
        }
    }

    override fun flushRaw() {
        raw?.flush()
    }

    /** Rows waiting in the raw buffer (0 without a buffer). */
    val rawPending: Int get() = raw?.pending ?: 0

    /** Run [block] with no other store call in between (e.g. copying the file). */
    fun <T> exclusive(block: () -> T): T = locked(block)

    /** v0.14 (RunPrune): one transaction under the lock, on this store's executor. Rolled back if [block] throws. */
    fun <T> inTransaction(block: (SqlExec) -> T): T = tx { block(db) }

    /** v0.14 (RunPrune): this store's executor under the lock, outside any transaction (VACUUM must run there). */
    fun <T> withExec(block: (SqlExec) -> T): T = locked { block(db) }

    /** Flush the raw buffer; the caller then closes the connection. */
    fun close() {
        flushRaw()
    }

    // ------------------------------------------------------------- samples

    override fun addSamples(deviceId: Long, runId: Long?, samples: List<Sample>, zone: ZoneId): UpsertStats = tx {
        val timeline = if (samples.isEmpty()) null else timelineOrNull(deviceId)
        var new = 0
        var changed = 0
        var unchanged = 0
        var collided = 0
        val seen = HashSet<Pair<String, String>>()
        for (s in samples) {
            val (startUtc, offset) = UtcTime.localToUtc(s.start, zone)
            if (!seen.add(s.metric to startUtc)) {
                collided++
                continue
            }
            // Firmware 1.0 (v0.11): the rules of the sample's own time. A device that never showed 1.0 has no
            // timeline, and OLD is exactly DataQuality.classify / ScienceTags.initial, as before.
            val era = timeline?.let { FirmwareEras.eraOfUtc(it, startUtc) } ?: FwEra.OLD
            val flag = FirmwareRules.quality(s.metric, s.value, era)
            val source = DataQuality.sourceOf(s.metric)
            val tag = FirmwareRules.tag(s.metric, s.value, era)
            val row = one(
                "SELECT duration_s, value FROM samples WHERE device_id = ? AND metric = ? AND start_utc = ?",
                deviceId, s.metric, startUtc,
            )
            when {
                row == null -> {
                    x(
                        "INSERT INTO samples (device_id, metric, start_utc, duration_s, value, local_offset_min, sync_run_id," +
                            " quality, quality_reason, source, provenance, prov_reason, grade, prov_algo)" +
                            " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)",
                        deviceId, s.metric, startUtc, s.durationS, s.value, offset, runId,
                        flag.quality.key, flag.reason, source, tag.provenance.key, tag.reason, tag.grade.key,
                    )
                    new++
                }
                row[1].dbl() == s.value && row[0].int() == s.durationS -> unchanged++
                else -> {
                    x(
                        "UPDATE samples SET duration_s = ?, value = ?, local_offset_min = ?, sync_run_id = ?," +
                            " quality = ?, quality_reason = ?, source = ?," +
                            " provenance = ?, prov_reason = ?, grade = ?, prov_algo = NULL" +
                            " WHERE device_id = ? AND metric = ? AND start_utc = ?",
                        s.durationS, s.value, offset, runId, flag.quality.key, flag.reason, source,
                        tag.provenance.key, tag.reason, tag.grade.key,
                        deviceId, s.metric, startUtc,
                    )
                    changed++
                }
            }
        }
        UpsertStats(new, changed, unchanged, collided)
    }

    override fun markQuality(
        deviceId: Long, metric: String, starts: List<kotlinx.datetime.LocalDateTime>, zone: ZoneId, flag: QualityFlag,
    ): Int = tx {
        // A frozen live run: its values are not the ring's measurement.
        // Keyed to the frozen reason (DataQuality.REASON_FROZEN), the same rule as Schema.fillProvenance.
        val frozen = metric == "hr_live" && flag.quality == Quality.MAY_BE_ESTIMATED &&
            (flag.reason?.startsWith("frozen", ignoreCase = true) ?: true)
        var count = 0
        for (start in starts.distinct()) {
            val startUtc = UtcTime.localToUtc(start, zone).first
            val exists = one(
                "SELECT 1 FROM samples WHERE device_id = ? AND metric = ? AND start_utc = ?", deviceId, metric, startUtc,
            ) != null
            if (!exists) continue
            x(
                "UPDATE samples SET quality = ?, quality_reason = ? WHERE device_id = ? AND metric = ? AND start_utc = ?",
                flag.quality.key, flag.reason, deviceId, metric, startUtc,
            )
            if (frozen) {
                x(
                    "UPDATE samples SET provenance = ?, prov_reason = ?, grade = ? WHERE device_id = ? AND metric = ? AND start_utc = ?",
                    ScienceTags.FROZEN.provenance.key, ScienceTags.FROZEN.reason, ScienceTags.FROZEN.grade.key,
                    deviceId, metric, startUtc,
                )
            }
            count++
        }
        count
    }

    // ------------------------------------------------------------- sleep

    private class SleepRow(val id: Long, val kind: String, val wakeDate: String?, val endUtc: String, val source: String?)

    private fun sleepRow(r: List<Any?>) = SleepRow(r[0].long()!!, r[1] as String, r[2].str(), r[3] as String, r[4].str())

    private val sleepCols = "id, kind, wake_date, end_utc, source"

    private fun sleepByStart(deviceId: Long, startUtc: String): SleepRow? =
        one("SELECT $sleepCols FROM sleep_sessions WHERE device_id = ? AND start_utc = ?", deviceId, startUtc)?.let(::sleepRow)

    /**
     * Matching rule 2: the holder of (kind, wake date) whose span OVERLAPS [startUtc, endUtc),
     * i.e. the same night seen again. An evening partial shares its wake date with the night
     * that ended this morning but not its time span, so it never overwrites that night.
     */
    private fun sleepByKey(deviceId: Long, kind: String, wakeDate: String, startUtc: String, endUtc: String, exceptId: Long = -1): SleepRow? = one(
        "SELECT $sleepCols FROM sleep_sessions WHERE device_id = ? AND kind = ? AND wake_date = ? AND id <> ?" +
            " AND start_utc < ? AND end_utc > ?" +
            " ORDER BY ${Schema.SLEEP_WINNER_ORDER} LIMIT 1",
        deviceId, kind, wakeDate, exceptId, endUtc, startUtc,
    )?.let(::sleepRow)

    private fun stagesOf(sessionId: Long): List<StoredStage> = q(
        "SELECT stage, start_utc, minutes FROM sleep_stages WHERE session_id = ? ORDER BY seq", sessionId,
    ).map { StoredStage(it[0] as String, it[1] as String, it[2].int()!!) }

    private fun writeStages(sessionId: Long, stages: List<StoredStage>) {
        x("DELETE FROM sleep_stages WHERE session_id = ?", sessionId)
        for ((seq, st) in stages.withIndex()) {
            x(
                "INSERT INTO sleep_stages (session_id, seq, stage, start_utc, minutes) VALUES (?, ?, ?, ?, ?)",
                sessionId, seq, st.stage, st.startUtc, st.minutes,
            )
        }
    }

    private class SleepIn(
        val startUtc: String, val offset: Int, val endUtc: String, val endOffset: Int,
        val kind: String, val wakeDate: String, val stages: List<StoredStage>,
    )

    private fun sleepIn(sess: SleepSession, kind: String, zone: ZoneId): SleepIn {
        val (startUtc, offset) = UtcTime.localToUtc(sess.start, zone)
        val (endUtc, endOffset) = UtcTime.localToUtc(sess.end, zone)
        val stages = sess.stages.map { StoredStage(it.stage, UtcTime.localToUtc(it.start, zone).first, it.minutes) }
        return SleepIn(startUtc, offset, endUtc, endOffset, kind, sess.end.date.toString(), stages)
    }

    /**
     * Re-label the other holder of [kind]/[wakeDate], if any, as superseded (the stale partial
     * of the same night). Only a row whose span overlaps the kept one: another night with the
     * same wake date (last night vs. tonight's partial) is left alone.
     */
    private fun supersedeOthers(deviceId: Long, keepId: Long, kind: String, wakeDate: String) {
        x(
            "UPDATE sleep_sessions SET kind = '${Schema.KIND_SUPERSEDED}' WHERE device_id = ? AND kind = ? AND wake_date = ? AND id <> ?" +
                " AND start_utc < (SELECT end_utc FROM sleep_sessions WHERE id = ?)" +
                " AND end_utc > (SELECT start_utc FROM sleep_sessions WHERE id = ?)",
            deviceId, kind, wakeDate, keepId, keepId, keepId,
        )
    }

    /**
     * The matching: (1) same start -> update in place; (2) else same
     * (kind, wake_date) -> update in place; (3) else insert. Nothing is deleted.
     */
    override fun addSleep(deviceId: Long, runId: Long?, sessions: List<SleepSession>, zone: ZoneId): UpsertStats = tx {
        val timeline = if (sessions.isEmpty()) null else timelineOrNull(deviceId)
        var new = 0
        var changed = 0
        var unchanged = 0
        for (sess in sessions) {
            val kind = if (sess.kind == Schema.KIND_NAP) Schema.KIND_NAP else Schema.KIND_MAIN
            val s = sleepIn(sess, kind, zone)
            val source = if (kind == Schema.KIND_NAP) "3e" else "27"
            val stagesQuality = stagesQualityOf(timeline, s.startUtc)
            val byStart = sleepByStart(deviceId, s.startUtc)
            val match = byStart ?: sleepByKey(deviceId, kind, s.wakeDate, s.startUtc, s.endUtc)
            if (match == null) {
                x(
                    "INSERT INTO sleep_sessions (device_id, start_utc, end_utc, local_offset_min, end_offset_min, sync_run_id," +
                        " kind, wake_date, stages_quality, source, provenance) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    deviceId, s.startUtc, s.endUtc, s.offset, s.endOffset, runId, kind, s.wakeDate,
                    stagesQuality, source, Provenance.RING_REPORTED.key,
                )
                writeStages(lastId(), s.stages)
                new++
                continue
            }
            val same = match.kind == kind && match.wakeDate == s.wakeDate && match.endUtc == s.endUtc &&
                byStart != null && stagesOf(match.id) == s.stages
            if (same) {
                unchanged++
            } else {
                x(
                    "UPDATE sleep_sessions SET start_utc = ?, end_utc = ?, local_offset_min = ?, end_offset_min = ?," +
                        " sync_run_id = ?, kind = ?, wake_date = ?, source = ? WHERE id = ?",
                    s.startUtc, s.endUtc, s.offset, s.endOffset, runId, kind, s.wakeDate, source, match.id,
                )
                writeStages(match.id, s.stages)
                changed++
            }
            supersedeOthers(deviceId, match.id, kind, s.wakeDate)
        }
        UpsertStats(new, changed, unchanged)
    }

    /** The span of a `11` record without stages: the wake date at the end minute, the start the evening before if later. */
    private fun recordSession(r: SleepRecord): SleepSession? {
        r.session?.let { return it.copy(kind = Schema.KIND_MAIN) }
        if (r.startMinute !in 0 until 1440 || r.endMinute !in 0 until 1440) return null
        val wake = java.time.LocalDate.of(2000, 1, 1).plusDays(r.dayNumber)
        val end = wake.atStartOfDay().plusMinutes(r.endMinute.toLong())
        val startDay = if (r.startMinute > r.endMinute) wake.minusDays(1) else wake
        val start = startDay.atStartOfDay().plusMinutes(r.startMinute.toLong())
        return SleepSession(start.toKotlin(), end.toKotlin(), emptyList(), Schema.KIND_MAIN)
    }

    private fun java.time.LocalDateTime.toKotlin() = kotlinx.datetime.LocalDateTime(year, monthValue, dayOfMonth, hour, minute, second)

    override fun addSleepRecords(deviceId: Long, runId: Long?, records: List<SleepRecord>, zone: ZoneId): UpsertStats = tx {
        val timeline = if (records.isEmpty()) null else timelineOrNull(deviceId)
        var new = 0
        var changed = 0
        var unchanged = 0
        for (r in records) {
            val sess = recordSession(r) ?: continue
            val s = sleepIn(sess, Schema.KIND_MAIN, zone)
            val fw = listOf<Any?>(r.state, r.segments, r.hrBaseline, r.totalMin, r.deepMin, r.lightMin, r.awakeMin)
            val byStart = sleepByStart(deviceId, s.startUtc)
            val match = byStart ?: sleepByKey(deviceId, Schema.KIND_MAIN, s.wakeDate, s.startUtc, s.endUtc)
            if (match == null) {
                x(
                    "INSERT INTO sleep_sessions (device_id, start_utc, end_utc, local_offset_min, end_offset_min, sync_run_id," +
                        " kind, wake_date, stages_quality, source, state, segments, hr_baseline," +
                        " fw_total_min, fw_deep_min, fw_light_min, fw_awake_min, provenance)" +
                        " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    *(listOf<Any?>(
                        deviceId, s.startUtc, s.endUtc, s.offset, s.endOffset, runId, Schema.KIND_MAIN, s.wakeDate,
                        stagesQualityOf(timeline, s.startUtc), "11",
                    ) + fw + listOf<Any?>(Provenance.RING_REPORTED.key)).toTypedArray(),
                )
                writeStages(lastId(), s.stages)
                new++
                continue
            }
            val oldFw = one(
                "SELECT state, segments, hr_baseline, fw_total_min, fw_deep_min, fw_light_min, fw_awake_min" +
                    " FROM sleep_sessions WHERE id = ?", match.id,
            )!!.map { it.long() }
            val fwSame = oldFw == fw.map { (it as Int).toLong() }
            val ownRow = match.source == "11"
            val spanSame = !ownRow || (byStart != null && match.kind == Schema.KIND_MAIN && match.wakeDate == s.wakeDate &&
                match.endUtc == s.endUtc && stagesOf(match.id) == s.stages)
            if (fwSame && spanSame && (ownRow || match.kind == Schema.KIND_MAIN)) {
                unchanged++
            } else {
                x(
                    "UPDATE sleep_sessions SET state = ?, segments = ?, hr_baseline = ?, fw_total_min = ?, fw_deep_min = ?," +
                        " fw_light_min = ?, fw_awake_min = ? WHERE id = ?",
                    *(fw + match.id).toTypedArray(),
                )
                if (ownRow) {
                    x(
                        "UPDATE sleep_sessions SET start_utc = ?, end_utc = ?, local_offset_min = ?, end_offset_min = ?," +
                            " sync_run_id = ?, kind = ?, wake_date = ? WHERE id = ?",
                        s.startUtc, s.endUtc, s.offset, s.endOffset, runId, Schema.KIND_MAIN, s.wakeDate, match.id,
                    )
                    writeStages(match.id, s.stages)
                } else if (match.kind != Schema.KIND_MAIN) {
                    // A `27`/`3e` row seen as a nap or superseded: `11` says it is the main sleep of that night.
                    x("UPDATE sleep_sessions SET kind = ? WHERE id = ?", Schema.KIND_MAIN, match.id)
                }
                changed++
            }
            val wake = one("SELECT wake_date FROM sleep_sessions WHERE id = ?", match.id)?.get(0).str()
            if (wake != null) supersedeOthers(deviceId, match.id, Schema.KIND_MAIN, wake)
        }
        UpsertStats(new, changed, unchanged)
    }

    // ------------------------------------------------------------- firmware 1.0 (app v0.11)

    private val fwKinds = FirmwareEras.FW_KINDS.joinToString(", ") { "'$it'" }

    private fun fwObs(deviceId: Long): List<Pair<String, String>> = q(
        "SELECT t_utc, value FROM device_info WHERE device_id = ? AND kind IN ($fwKinds) ORDER BY t_utc, id", deviceId,
    ).map { it[0] as String to it[1] as String }

    private fun runStarts(deviceId: Long): List<String> =
        q("SELECT started_utc FROM sync_runs WHERE device_id = ? ORDER BY started_utc, id", deviceId).map { it[0] as String }

    private fun runFw(deviceId: Long): List<Pair<String, String>> = q(
        "SELECT started_utc, note FROM sync_runs WHERE device_id = ? AND substr(note, 1, ?) = ? ORDER BY started_utc, id",
        deviceId, FirmwareEras.RUN_FW_PREFIX.length, FirmwareEras.RUN_FW_PREFIX,
    ).mapNotNull { r -> FirmwareEras.runFirmwareOf(r[1].str())?.let { r[0] as String to it } }

    override fun syncRunFirmware(deviceId: Long): List<Pair<String, String>> = locked { runFw(deviceId) }

    override fun recordRunFirmware(deviceId: Long, runId: Long, firmware: String) {
        if (firmware.isBlank()) return
        locked {
            x(
                "UPDATE sync_runs SET note = ? WHERE id = ? AND device_id = ? AND note IS NULL",
                FirmwareEras.RUN_FW_PREFIX + firmware, runId, deviceId,
            )
        }
    }

    override fun firmwareObservations(deviceId: Long): List<Pair<String, String>> = locked { fwObs(deviceId) }

    override fun syncRunStarts(deviceId: Long): List<String> = locked { runStarts(deviceId) }

    private val ownHistory = object : FirmwareHistoryReader {
        override fun firmwareObservations(deviceId: Long) = fwObs(deviceId)
        override fun syncRunStarts(deviceId: Long) = runStarts(deviceId)
        override fun syncRunFirmware(deviceId: Long) = runFw(deviceId)
    }

    /**
     * The device's firmware timeline, or null when it never showed firmware 1.0: then one cheap query and the old
     * code path, unchanged. Called under the lock.
     */
    private fun timelineOrNull(deviceId: Long): FirmwareTimeline? {
        one("SELECT 1 FROM device_info WHERE device_id = ? AND kind IN ($fwKinds) AND value LIKE '%RL1.%' LIMIT 1", deviceId)
            ?: return null
        return FirmwareEras.timeline(ownHistory, deviceId).takeIf { it.anyNew }
    }

    /** sleep_sessions.stages_quality of a new row: "no_split" for a 1.0 night, else the old "synthetic_split". */
    private fun stagesQualityOf(timeline: FirmwareTimeline?, startUtc: String): String =
        if (timeline != null && FirmwareEras.eraOfUtc(timeline, startUtc) == FwEra.V1) FirmwareRules.STAGES_NO_SPLIT
        else Quality.SYNTHETIC_SPLIT.key

    override fun applyFirmwareRules(deviceId: Long): Int = tx {
        val timeline = timelineOrNull(deviceId) ?: return@tx 0
        val from = timeline.firstNotOld ?: return@tx 0
        // One day of margin: the text comparison below is only a pre-filter; the era decides.
        var loSec = maxOf(from, 86_400L) - 86_400L
        // Bounded work: the whole span since the boundary only when the boundary is new or moved (the first sync of
        // v0.11, an install or a return to older firmware). Otherwise only the days a sync or the Python tool can
        // still write (the ring keeps about a week): rows this version stored already have the rules of their time.
        val signature = timeline.signature
        if (latestInfo(deviceId, FirmwareEras.KIND_FW_RULES) == signature) {
            val nowSec = runCatching { FirmwareEras.utcSec(clock()) }.getOrNull()
            if (nowSec != null) loSec = maxOf(loSec, nowSec - FirmwareEras.RECHECK_DAYS * 86_400L)
        }
        val lo = UtcTime.format(java.time.LocalDateTime.ofEpochSecond(loSec, 0, java.time.ZoneOffset.UTC))
        var changed = 0
        val names = FIX_METRICS.sorted()
        val rows = q(
            "SELECT rowid, metric, start_utc, value, quality, quality_reason, provenance, prov_reason, grade, prov_algo" +
                " FROM samples WHERE device_id = ? AND start_utc >= ? AND metric IN (${names.joinToString(", ") { "?" }})",
            *(listOf<Any?>(deviceId, lo) + names).toTypedArray(),
        )
        val rawTemp = HashMap<String, Double>()
        for (r in rows) if (r[1] == "skin_temp_c") rawTemp[r[2] as String] = r[3].dbl()!!
        for (r in rows) {
            val metric = r[1] as String
            val start = r[2] as String
            val era = FirmwareEras.eraOfUtc(timeline, start)
            if (era == FwEra.OLD) continue
            val old = r[3].dbl()!!
            // 1.0 stores the raw skin temperature: its "estimate" is that reading itself (never the inverse remap).
            val value = if (metric == "skin_temp_est_c" && era == FwEra.V1) rawTemp[start] ?: old else old
            val flag = FirmwareRules.quality(metric, value, era)
            // hr tags of a screened row belong to the engine's contextual screen (it applies the 1.0 rules itself).
            val screened = metric == "hr" && r[9] != null
            val tag = FirmwareRules.tag(metric, value, era)
            val sameValue = value == old
            val sameFlag = r[4] == flag.quality.key && r[5] == flag.reason
            val sameTag = screened || (r[6] == tag.provenance.key && r[7] == tag.reason && r[8] == tag.grade.key)
            if (sameValue && sameFlag && sameTag) continue
            if (screened) {
                x("UPDATE samples SET value = ?, quality = ?, quality_reason = ? WHERE rowid = ?", value, flag.quality.key, flag.reason, r[0])
            } else {
                x(
                    "UPDATE samples SET value = ?, quality = ?, quality_reason = ?, provenance = ?, prov_reason = ?, grade = ?," +
                        " prov_algo = NULL WHERE rowid = ?",
                    value, flag.quality.key, flag.reason, tag.provenance.key, tag.reason, tag.grade.key, r[0],
                )
            }
            changed++
        }
        // Sleep: a 1.0 night has no stage split; its stage 2 is "asleep" (older versions stored it as "light").
        val sessions = q("SELECT id, start_utc, stages_quality FROM sleep_sessions WHERE device_id = ? AND start_utc >= ?", deviceId, lo)
        for (row in sessions) {
            if (FirmwareEras.eraOfUtc(timeline, row[1] as String) != FwEra.V1) continue
            val light = (q("SELECT COUNT(*) FROM sleep_stages WHERE session_id = ? AND stage = 'light'", row[0]).first()[0] as Number).toInt()
            if (light > 0) {
                x("UPDATE sleep_stages SET stage = ? WHERE session_id = ? AND stage = 'light'", FirmwareRules.STAGE_ASLEEP, row[0])
                changed += light
            }
            if (row[2] != FirmwareRules.STAGES_NO_SPLIT) {
                x("UPDATE sleep_sessions SET stages_quality = ? WHERE id = ?", FirmwareRules.STAGES_NO_SPLIT, row[0])
                changed++
            }
        }
        // Change-only: the boundary these rows now follow (the next pass then checks only the recent days).
        if (latestInfo(deviceId, FirmwareEras.KIND_FW_RULES) != signature) {
            x(
                "INSERT INTO device_info (device_id, t_utc, kind, value, raw_hex) VALUES (?, ?, ?, ?, NULL)",
                deviceId, clock(), FirmwareEras.KIND_FW_RULES, signature,
            )
        }
        changed
    }

    // ------------------------------------------------------------- device status, identity, totals, settings

    override fun addDeviceStatus(deviceId: Long, runId: Long?, tUtc: String, source: String, status: DeviceStatus) = locked {
        x(
            "INSERT INTO device_status (device_id, t_utc, source, percent, charging, millivolts, charger_id, sensor_a," +
                " sensor_b, ppg_cal_a, ppg_cal_b, raw_hex, sync_run_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            deviceId, tUtc, source, status.percent, status.charging.bit(), status.millivolts, status.chargerId,
            status.sensorA, status.sensorB, status.ppgCalA, status.ppgCalB, status.rawHex, runId,
        )
    }

    override fun addTodayTotals(deviceId: Long, tUtc: String, localDate: kotlinx.datetime.LocalDate, source: String, totals: TodayTotals) =
        locked {
            x(
                "INSERT INTO today_totals (device_id, t_utc, local_date, source, steps, calories_cal, distance_m, active_min, raw_hex)" +
                    " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                deviceId, tUtc, localDate.toString(), source, totals.steps, totals.caloriesCal, totals.distanceM,
                totals.activeMinutes, totals.rawHex,
            )
        }

    override fun recordDeviceInfo(deviceId: Long, tUtc: String, kind: String, value: String, rawHex: String?): Boolean = locked {
        if (latestInfo(deviceId, kind) == value) return@locked false
        x(
            "INSERT INTO device_info (device_id, t_utc, kind, value, raw_hex) VALUES (?, ?, ?, ?, ?)",
            deviceId, tUtc, kind, value, rawHex,
        )
        true
    }

    private fun latestInfo(deviceId: Long, kind: String): String? = one(
        "SELECT value FROM device_info WHERE device_id = ? AND kind = ? ORDER BY t_utc DESC, id DESC LIMIT 1", deviceId, kind,
    )?.get(0).str()

    override fun latestDeviceInfo(deviceId: Long, kind: String): String? = locked { latestInfo(deviceId, kind) }

    override fun logSettingSnapshot(deviceId: Long, tUtc: String, kind: String, action: String, valueJson: String, rawHex: String?) =
        locked {
            x(
                "INSERT INTO settings_log (device_id, t_utc, kind, action, value_json, raw_hex) VALUES (?, ?, ?, ?, ?, ?)",
                deviceId, tUtc, kind, action, valueJson, rawHex,
            )
        }

    /** A monitor setting as read from the ring (the older row, now with action 'read'). Append-only. */
    fun logSetting(deviceId: Long, kind: String, enabled: Boolean, intervalMinutes: Int?, rawHex: String) = locked {
        x(
            "INSERT INTO settings_log (device_id, t_utc, kind, enabled, interval_minutes, raw_hex, action) VALUES (?, ?, ?, ?, ?, ?, 'read')",
            deviceId, clock(), kind, if (enabled) 1 else 0, intervalMinutes, rawHex,
        )
    }

    // ------------------------------------------------------------- workouts

    override fun addWorkouts(deviceId: Long, runId: Long?, workouts: List<Workout>, zone: ZoneId): UpsertStats = tx {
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
            val values = listOf<Any?>(
                w.sportType, startUtc, offset, w.durationS, w.distanceM, w.caloriesCal, w.avgSpeed, w.maxSpeedCms,
                w.hrAvg, w.hrMin, w.hrMax, w.cadence, w.steps, w.tlvHex,
            )
            val old = one(
                "SELECT id, sport_type, tlv_hex, start_utc FROM workouts WHERE device_id = ? AND start_raw = ?", deviceId, w.startRaw,
            )
            when {
                old == null -> {
                    x(
                        "INSERT INTO workouts (sport_type, start_utc, local_offset_min, duration_s, distance_m, calories_cal," +
                            " avg_speed, max_speed_cms, hr_avg, hr_min, hr_max, cadence, steps, tlv_hex, device_id, start_raw," +
                            " sync_run_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        *(values + listOf(deviceId, w.startRaw, runId)).toTypedArray(),
                    )
                    new++
                }
                old[1].int() == w.sportType && old[2] == w.tlvHex && old[3] == startUtc -> unchanged++
                else -> {
                    x(
                        "UPDATE workouts SET sport_type = ?, start_utc = ?, local_offset_min = ?, duration_s = ?, distance_m = ?," +
                            " calories_cal = ?, avg_speed = ?, max_speed_cms = ?, hr_avg = ?, hr_min = ?, hr_max = ?, cadence = ?," +
                            " steps = ?, tlv_hex = ?, sync_run_id = ? WHERE id = ?",
                        *(values + listOf(runId, old[0])).toTypedArray(),
                    )
                    changed++
                }
            }
        }
        UpsertStats(new, changed, unchanged, collided)
    }

    override fun addWorkoutHr(deviceId: Long, hr: WorkoutHr, zone: ZoneId): Int = tx {
        val row = one("SELECT id, duration_s FROM workouts WHERE device_id = ? AND start_raw = ?", deviceId, hr.startRaw)
            ?: return@tx 0
        val id = row[0].long() ?: return@tx 0
        x("DELETE FROM workout_hr WHERE workout_id = ?", id)
        val start = Protocol.workoutLocalStart(hr.startRaw).toJavaLocalDateTime()
        // Anchored to the workout end; interval byte 0 = 256 (dev.ringlab.core.workoutHrOffsets).
        val (offsets, interval) = dev.ringlab.core.workoutHrOffsets(hr.bpm.size, hr.intervalS, row[1].int())
        for ((i, bpm) in hr.bpm.withIndex()) {
            val t = UtcTime.localToUtc(start.plusSeconds(offsets[i]), zone).first
            x(
                "INSERT INTO workout_hr (workout_id, idx, t_utc, bpm, interval_s) VALUES (?, ?, ?, ?, ?)",
                id, i, t, bpm, interval,
            )
        }
        x("UPDATE workouts SET hr_fetched = 1 WHERE id = ?", id)
        hr.bpm.size
    }

    override fun newestWorkoutStartRaw(deviceId: Long): Long? = locked {
        one("SELECT MAX(start_raw) FROM workouts WHERE device_id = ?", deviceId)?.get(0).long()
    }

    override fun workoutsWithoutHr(deviceId: Long): List<Pair<Int, Long>> = locked {
        q("SELECT sport_type, start_raw FROM workouts WHERE device_id = ? AND hr_fetched = 0 ORDER BY start_raw", deviceId)
            .map { it[0].int()!! to it[1].long()!! }
    }

    override fun recentWorkouts(deviceId: Long, limit: Int): List<StoredWorkout> = locked {
        q(
            "SELECT w.start_raw, w.sport_type, w.start_utc, w.local_offset_min, w.duration_s, w.distance_m, w.calories_cal," +
                " w.hr_avg, w.hr_min, w.hr_max, w.steps, w.hr_fetched," +
                " (SELECT COUNT(*) FROM workout_hr h WHERE h.workout_id = w.id)" +
                " FROM workouts w WHERE w.device_id = ? ORDER BY w.start_raw DESC LIMIT ?",
            deviceId, limit,
        ).map {
            StoredWorkout(
                it[0].long()!!, it[1].int()!!, it[2] as String, it[3].int()!!, it[4].int(), it[5].int(), it[6].int(),
                it[7].int(), it[8].int(), it[9].int(), it[10].int(), it[11].int() == 1, it[12].int()!!,
            )
        }
    }

    // ------------------------------------------------------------- sport sessions

    override fun startSportSession(deviceId: Long, sportType: Int, startedUtc: String, startRaw: Long?): Long = tx {
        x(
            "INSERT INTO sport_sessions (device_id, sport_type, started_utc, start_raw) VALUES (?, ?, ?, ?)",
            deviceId, sportType, startedUtc, startRaw,
        )
        lastId()
    }

    override fun addSportTick(sessionId: Long, status: SportStatus): Boolean = tx {
        val dup = one("SELECT 1 FROM sport_ticks WHERE session_id = ? AND elapsed_s = ?", sessionId, status.elapsedS) != null
        if (dup) return@tx false
        x(
            "INSERT INTO sport_ticks (session_id, elapsed_s, state, hr, steps, distance_m, calories_cal) VALUES (?, ?, ?, ?, ?, ?, ?)",
            sessionId, status.elapsedS, status.state, status.hr, status.steps, status.distanceM, status.caloriesCal,
        )
        x(
            "UPDATE sport_sessions SET last_elapsed_s = ?, steps = ?, distance_m = ?, calories_cal = ?" +
                " WHERE id = ? AND (last_elapsed_s IS NULL OR last_elapsed_s <= ?)",
            status.elapsedS, status.steps, status.distanceM, status.caloriesCal, sessionId, status.elapsedS,
        )
        true
    }

    override fun finishSportSession(sessionId: Long, endedUtc: String, endReason: String) = locked {
        x("UPDATE sport_sessions SET ended_utc = ?, end_reason = ? WHERE id = ?", endedUtc, endReason, sessionId)
    }

    // ------------------------------------------------------------- gestures, cursors, meta

    override fun addGestureEvent(row: GestureEventRow): Long = tx {
        x(
            "INSERT INTO gesture_events (device_id, t_utc, kind, raw_hex, gesture, foreground_pkg, action_id, transport, result," +
                " latency_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            row.deviceId, row.tUtc, row.kind, row.rawHex, row.gesture, row.foregroundPkg, row.actionId, row.transport,
            row.result, row.latencyMs,
        )
        lastId()
    }

    override fun recentGestureEvents(limit: Int): List<GestureEventRow> = locked {
        q(
            "SELECT device_id, t_utc, kind, raw_hex, gesture, foreground_pkg, action_id, transport, result, latency_ms, id" +
                " FROM gesture_events ORDER BY id DESC LIMIT ?",
            limit,
        ).map {
            GestureEventRow(
                it[0].long(), it[1] as String, it[2] as String, it[3].str(), it[4].str(), it[5].str(), it[6].str(), it[7].str(),
                it[8] as String, it[9].long(), it[10].long()!!,
            )
        }
    }

    override fun syncState(deviceId: Long, kind: String): SyncStateRow? = locked {
        one("SELECT kind, last_ok_utc, value FROM sync_state WHERE device_id = ? AND kind = ?", deviceId, kind)
            ?.let { SyncStateRow(it[0] as String, it[1] as String, it[2].str()) }
    }

    override fun setSyncState(deviceId: Long, kind: String, lastOkUtc: String, value: String?) = locked {
        x(
            "INSERT OR REPLACE INTO sync_state (device_id, kind, last_ok_utc, value) VALUES (?, ?, ?, ?)",
            deviceId, kind, lastOkUtc, value,
        )
    }

    override fun meta(key: String): String? = locked { db.meta(key) }

    override fun setMeta(key: String, value: String) = locked { db.setMeta(key, value) }

    // ------------------------------------------------------------- raw sensor stream

    /** Append the rows of a raw session in one transaction. Call it off the main thread. Returns the rows written. */
    fun addRawSamples(deviceId: Long, rows: List<RawRow>): Int = tx {
        for (row in rows) {
            val args = ArrayList<Any?>(5 + RawCsv.FIELDS.size)
            args.add(deviceId)
            args.add(row.tUtc)
            args.add(row.elapsedMs)
            args.add(row.kind)
            args.add(row.hex)
            for (name in RawCsv.FIELDS) {
                val value = row.fields[name]
                args.add(
                    when {
                        value == null -> null
                        name in RawSamplesTable.INTEGER_FIELDS -> value.toLong()
                        else -> value.toDouble()
                    },
                )
            }
            db.exec(RawSamplesTable.INSERT, args)
        }
        rows.size
    }

    fun rawSampleCount(deviceId: Long): Int = locked {
        one("SELECT COUNT(*) FROM raw_samples WHERE device_id = ?", deviceId)?.get(0).int() ?: 0
    }

    // ------------------------------------------------------------- reading

    internal val sampleCols = "metric, start_utc, duration_s, value, local_offset_min, quality, provenance, grade, prov_reason"

    internal fun sample(r: List<Any?>) = StoredSample(
        r[0] as String, r[1] as String, r[2].int()!!, r[3].dbl()!!, r[4].int()!!, r[5].str(), r[6].str(), r[7].str(), r[8].str(),
    )

    /** The SQL executor, for [SqlScienceStore]; use it only inside [exclusive]. */
    internal val exec: SqlExec get() = db

    override fun devices(): List<StoredDevice> = locked {
        q("SELECT id, address, name, model, hardware, firmware FROM devices ORDER BY id")
            .map { StoredDevice(it[0].long()!!, it[1] as String, it[2].str(), it[3].str(), it[4].str(), it[5].str()) }
    }

    override fun samplesBetween(deviceId: Long, loUtc: String, hiUtc: String): List<StoredSample> = locked {
        q(
            "SELECT $sampleCols FROM samples WHERE device_id = ? AND start_utc >= ? AND start_utc < ? ORDER BY start_utc",
            deviceId, loUtc, hiUtc,
        ).map(::sample)
    }

    override fun latestSamples(deviceId: Long, metric: String, limit: Int): List<StoredSample> = locked {
        q(
            "SELECT $sampleCols FROM samples WHERE device_id = ? AND metric = ? ORDER BY start_utc DESC LIMIT ?",
            deviceId, metric, limit,
        ).map(::sample)
    }

    override fun sleepEndingBetween(deviceId: Long, loUtc: String, hiUtc: String): List<StoredSleep> = locked {
        q(
            "SELECT id, start_utc, end_utc, local_offset_min, end_offset_min, kind FROM sleep_sessions" +
                " WHERE device_id = ? AND end_utc >= ? AND end_utc < ? AND kind <> '${Schema.KIND_SUPERSEDED}' ORDER BY start_utc",
            deviceId, loUtc, hiUtc,
        ).map {
            val offset = it[3].int()!!
            StoredSleep(it[1] as String, it[2] as String, offset, it[4].int() ?: offset, stagesOf(it[0].long()!!), it[5] as String)
        }
    }

    override fun coverage(deviceId: Long): List<Coverage> = locked {
        val out = q(
            "SELECT metric, MIN(start_utc), MAX(start_utc), COUNT(*) FROM samples WHERE device_id = ? GROUP BY metric ORDER BY metric",
            deviceId,
        ).map { Coverage(it[0] as String, it[1] as String, it[2] as String, it[3].int()!!) }.toMutableList()
        one(
            "SELECT MIN(start_utc), MAX(start_utc), COUNT(*) FROM sleep_sessions WHERE device_id = ? AND kind <> '${Schema.KIND_SUPERSEDED}'",
            deviceId,
        )?.let { if (it[2].int()!! > 0) out.add(Coverage("sleep", it[0] as String, it[1] as String, it[2].int()!!)) }
        out
    }

    override fun latestDeviceStatus(deviceId: Long, source: String?): StoredDeviceStatus? = locked {
        val cols = "t_utc, source, percent, charging, millivolts"
        val row = if (source == null) {
            one("SELECT $cols FROM device_status WHERE device_id = ? ORDER BY t_utc DESC, id DESC LIMIT 1", deviceId)
        } else {
            one("SELECT $cols FROM device_status WHERE device_id = ? AND source = ? ORDER BY t_utc DESC, id DESC LIMIT 1", deviceId, source)
        }
        row?.let { StoredDeviceStatus(it[0] as String, it[1] as String, it[2].int(), it[3].int()?.let { c -> c != 0 }, it[4].int()) }
    }

    override fun latestTodayTotals(deviceId: Long): StoredTodayTotals? = locked {
        one(
            "SELECT t_utc, local_date, source, steps, calories_cal, distance_m, active_min FROM today_totals" +
                " WHERE device_id = ? ORDER BY t_utc DESC, id DESC LIMIT 1",
            deviceId,
        )?.let { StoredTodayTotals(it[0] as String, it[1] as String, it[2] as String, it[3].int(), it[4].int(), it[5].int(), it[6].int()) }
    }
}

/** [SqlExec] over an Android database. BEGIN / COMMIT / ROLLBACK map onto the framework's transaction calls. */
class AndroidSqlExec(private val db: SQLiteDatabase) : BaseSqlExec() {
    override fun exec(sql: String, args: List<Any?>) {
        when (sql.trim().uppercase()) {
            "BEGIN" -> db.beginTransaction()
            "COMMIT" -> {
                db.setTransactionSuccessful()
                db.endTransaction()
            }
            "ROLLBACK" -> db.endTransaction()
            else -> if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, args.map(::bindable).toTypedArray())
        }
    }

    private fun bindable(a: Any?): Any? = when (a) {
        is Int -> a.toLong()
        is Short -> a.toLong()
        is Byte -> a.toLong()
        is Float -> a.toDouble()
        is Boolean -> if (a) 1L else 0L
        else -> a
    }

    override fun query(sql: String, args: List<Any?>): List<List<Any?>> {
        // Bind with real types (rawQuery would bind every argument as text, and cannot bind null).
        val factory = SQLiteDatabase.CursorFactory { _, driver, editTable, query ->
            for ((i, a) in args.withIndex()) {
                when (val v = bindable(a)) {
                    null -> query.bindNull(i + 1)
                    is Long -> query.bindLong(i + 1, v)
                    is Double -> query.bindDouble(i + 1, v)
                    is ByteArray -> query.bindBlob(i + 1, v)
                    else -> query.bindString(i + 1, v.toString())
                }
            }
            SQLiteCursor(driver, editTable, query)
        }
        return db.rawQueryWithFactory(factory, sql, null, "").use { c ->
            val out = ArrayList<List<Any?>>(c.count)
            while (c.moveToNext()) {
                out.add(
                    List(c.columnCount) { i ->
                        when (c.getType(i)) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                            Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                            else -> c.getString(i)
                        }
                    },
                )
            }
            out
        }
    }
}

/**
 * The app's database. Same tables and column meanings as the Python tool's store.py
 * (schema version 1), so the shared file can be read on the PC; the app's additions
 * ([Schema]) are new tables and nullable columns, which the Python tool ignores.
 *
 * Every query lives in [SqlRingStore]; this class only opens the file and runs the
 * schema. Call [open] once from a coroutine: the first open after an update runs the
 * migration (a backfill over every sample) and must not run on the main thread.
 */
class SqliteStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_FILENAME, null, SCHEMA_VERSION),
    RingStore, RingStoreReader, RingExtraStore, RingExtraReader {

    companion object {
        const val DB_FILENAME = "ringlab.sqlite"
        const val SCHEMA_VERSION = Schema.SCHEMA_VERSION
        const val APP_VERSION = "android-0.6"
    }

    private val rawScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val sqlLazy = lazy { SqlRingStore(AndroidSqlExec(writableDatabase), rawScope, APP_VERSION) }
    private val sql: SqlRingStore by sqlLazy

    private val scienceSql: SqlScienceStore by lazy { SqlScienceStore(sql) }

    /**
     * The science tables. A thin delegate: taking this reference opens nothing;
     * each method call resolves the database (opening and migrating it on the very first use).
     */
    val science: ScienceStore = DelegatingScienceStore { scienceSql }

    /** Open (and on the first run after an update, migrate) the database on Dispatchers.IO. */
    suspend fun open() {
        withContext(Dispatchers.IO) { sql }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        Schema.create(AndroidSqlExec(db))
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Only version 1 exists. Growth happens in onOpen (Schema.migrate), never here.
    }

    override fun onOpen(db: SQLiteDatabase) {
        if (!db.isReadOnly) {
            // raw_samples: added in app 0.3 without a schema version change.
            db.execSQL(RawSamplesTable.CREATE)
            db.execSQL(RawSamplesTable.CREATE_INDEX)
            Schema.migrate(AndroidSqlExec(db))
        }
    }

    // RingStore
    override fun upsertDevice(address: String, name: String?, model: String?, hardware: String?, firmware: String?) =
        sql.upsertDevice(address, name, model, hardware, firmware)
    override fun startSync(deviceId: Long, tzOffsetMin: Int) = sql.startSync(deviceId, tzOffsetMin)
    override fun previousSync(deviceId: Long, beforeRunId: Long) = sql.previousSync(deviceId, beforeRunId)
    override fun finishSync(runId: Long, note: String?) = sql.finishSync(runId, note)
    override fun addRaw(deviceId: Long, runId: Long?, direction: String, char: String?, data: ByteArray) =
        sql.addRaw(deviceId, runId, direction, char, data)
    override fun addSamples(deviceId: Long, runId: Long?, samples: List<Sample>, zone: ZoneId) =
        sql.addSamples(deviceId, runId, samples, zone)
    override fun addSleep(deviceId: Long, runId: Long?, sessions: List<SleepSession>, zone: ZoneId) =
        sql.addSleep(deviceId, runId, sessions, zone)
    override fun flushRaw() = sql.flushRaw()

    // RingStoreReader
    override fun devices() = sql.devices()
    override fun samplesBetween(deviceId: Long, loUtc: String, hiUtc: String) = sql.samplesBetween(deviceId, loUtc, hiUtc)
    override fun sleepEndingBetween(deviceId: Long, loUtc: String, hiUtc: String) = sql.sleepEndingBetween(deviceId, loUtc, hiUtc)
    override fun latestSamples(deviceId: Long, metric: String, limit: Int) = sql.latestSamples(deviceId, metric, limit)
    override fun coverage(deviceId: Long) = sql.coverage(deviceId)

    // RingExtraStore
    override fun addDeviceStatus(deviceId: Long, runId: Long?, tUtc: String, source: String, status: DeviceStatus) =
        sql.addDeviceStatus(deviceId, runId, tUtc, source, status)
    override fun addTodayTotals(deviceId: Long, tUtc: String, localDate: kotlinx.datetime.LocalDate, source: String, totals: TodayTotals) =
        sql.addTodayTotals(deviceId, tUtc, localDate, source, totals)
    override fun recordDeviceInfo(deviceId: Long, tUtc: String, kind: String, value: String, rawHex: String?) =
        sql.recordDeviceInfo(deviceId, tUtc, kind, value, rawHex)
    override fun latestDeviceInfo(deviceId: Long, kind: String) = sql.latestDeviceInfo(deviceId, kind)
    override fun logSettingSnapshot(deviceId: Long, tUtc: String, kind: String, action: String, valueJson: String, rawHex: String?) =
        sql.logSettingSnapshot(deviceId, tUtc, kind, action, valueJson, rawHex)
    override fun addSleepRecords(deviceId: Long, runId: Long?, records: List<SleepRecord>, zone: ZoneId) =
        sql.addSleepRecords(deviceId, runId, records, zone)
    override fun addWorkouts(deviceId: Long, runId: Long?, workouts: List<Workout>, zone: ZoneId) =
        sql.addWorkouts(deviceId, runId, workouts, zone)
    override fun addWorkoutHr(deviceId: Long, hr: WorkoutHr, zone: ZoneId) = sql.addWorkoutHr(deviceId, hr, zone)
    override fun newestWorkoutStartRaw(deviceId: Long) = sql.newestWorkoutStartRaw(deviceId)
    override fun workoutsWithoutHr(deviceId: Long) = sql.workoutsWithoutHr(deviceId)
    override fun startSportSession(deviceId: Long, sportType: Int, startedUtc: String, startRaw: Long?) =
        sql.startSportSession(deviceId, sportType, startedUtc, startRaw)
    override fun addSportTick(sessionId: Long, status: SportStatus) = sql.addSportTick(sessionId, status)
    override fun finishSportSession(sessionId: Long, endedUtc: String, endReason: String) =
        sql.finishSportSession(sessionId, endedUtc, endReason)
    override fun addGestureEvent(row: GestureEventRow) = sql.addGestureEvent(row)
    override fun recentGestureEvents(limit: Int) = sql.recentGestureEvents(limit)
    override fun syncState(deviceId: Long, kind: String) = sql.syncState(deviceId, kind)
    override fun setSyncState(deviceId: Long, kind: String, lastOkUtc: String, value: String?) =
        sql.setSyncState(deviceId, kind, lastOkUtc, value)
    override fun meta(key: String) = sql.meta(key)
    override fun setMeta(key: String, value: String) = sql.setMeta(key, value)
    override fun markQuality(
        deviceId: Long, metric: String, starts: List<kotlinx.datetime.LocalDateTime>, zone: ZoneId, flag: QualityFlag,
    ) = sql.markQuality(deviceId, metric, starts, zone, flag)
    override fun firmwareObservations(deviceId: Long) = sql.firmwareObservations(deviceId)
    override fun syncRunStarts(deviceId: Long) = sql.syncRunStarts(deviceId)
    override fun syncRunFirmware(deviceId: Long) = sql.syncRunFirmware(deviceId)
    override fun recordRunFirmware(deviceId: Long, runId: Long, firmware: String) = sql.recordRunFirmware(deviceId, runId, firmware)
    override fun applyFirmwareRules(deviceId: Long) = sql.applyFirmwareRules(deviceId)

    // RingExtraReader
    override fun latestDeviceStatus(deviceId: Long, source: String?) = sql.latestDeviceStatus(deviceId, source)
    override fun latestTodayTotals(deviceId: Long) = sql.latestTodayTotals(deviceId)
    override fun recentWorkouts(deviceId: Long, limit: Int) = sql.recentWorkouts(deviceId, limit)

    // App-only
    /** v0.14: the store the one-time prune (RunPrune) works on. Opens the database on first use: call it off main. */
    fun ringSql(): SqlRingStore = sql

    /** v0.14: the database file (its size, and the free space next to it, decide whether VACUUM may run). */
    fun databaseFile(): File = File(writableDatabase.path)

    fun addRawSamples(deviceId: Long, rows: List<RawRow>): Int = sql.addRawSamples(deviceId, rows)
    fun rawSampleCount(deviceId: Long): Int = sql.rawSampleCount(deviceId)
    fun logSetting(deviceId: Long, kind: String, enabled: Boolean, intervalMinutes: Int?, rawHex: String) =
        sql.logSetting(deviceId, kind, enabled, intervalMinutes, rawHex)

    /**
     * Copy the whole database into one file (for sharing). Buffered raw packets are written
     * and the write-ahead log is folded into the main file first, so the copy is complete.
     */
    fun exportTo(target: File) {
        sql.flushRaw()
        // Taken before the store lock: writableDatabase locks the helper, and close() holds the helper while it flushes.
        val db = writableDatabase
        sql.exclusive {
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            target.parentFile?.mkdirs()
            File(db.path).copyTo(target, overwrite = true)
        }
    }

    /** Write buffered raw packets, then close. Not synchronized here: the flush must not hold the helper's lock. */
    override fun close() {
        try {
            if (sqlLazy.isInitialized()) sql.close()
        } catch (_: Exception) {
            // A failed final flush must not keep the database open.
        }
        super.close()
    }
}
