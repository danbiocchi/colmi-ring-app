package dev.ringlab.app.data

import dev.ringlab.app.sensors.RawCsv
import dev.ringlab.core.science.ScienceTags
import dev.ringlab.core.science.ValueTag
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * [ScienceStore] over [SqlExec]: the same code on Android and in the
 * JVM tests. Every call runs inside [SqlRingStore.exclusive], so it is serialized with the
 * sync's writes on the same lock. No database work at construction.
 */
class SqlScienceStore(
    private val ring: SqlRingStore,
    private val tagOf: TagProvider = ScienceTags::initial,
    private val clock: () -> String = { UtcTime.now() },
) : ScienceStore {

    private fun <T> locked(block: (SqlExec) -> T): T = ring.exclusive { block(ring.exec) }

    /** One transaction under the store lock. Never nested. */
    private fun <T> tx(block: (SqlExec) -> T): T = ring.exclusive {
        val db = ring.exec
        db.exec("BEGIN")
        val result = try {
            block(db)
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

    private fun Any?.long(): Long? = (this as Number?)?.toLong()
    private fun Any?.int(): Int? = (this as Number?)?.toInt()
    private fun Any?.dbl(): Double? = (this as Number?)?.toDouble()
    private fun Any?.str(): String? = this as String?
    private fun marks(n: Int) = List(n) { "?" }.joinToString(", ")

    // ------------------------------------------------------------- samples and provenance

    override fun fillMissingProvenance(deviceId: Long): Int {
        // Cheap probe first (the partial index samples_unprov), so a recompute with nothing to tag opens no transaction.
        val pending = locked { db ->
            db.query("SELECT 1 FROM samples WHERE device_id = ? AND provenance IS NULL LIMIT 1", listOf(deviceId)).isNotEmpty() ||
                db.query("SELECT 1 FROM sleep_sessions WHERE device_id = ? AND provenance IS NULL LIMIT 1", listOf(deviceId)).isNotEmpty()
        }
        if (!pending) return 0
        return tx { Schema.fillProvenance(it, tagOf, deviceId) }
    }

    override fun setTags(deviceId: Long, metric: String, tags: List<Pair<String, ValueTag>>, algo: String): Int =
        writeTags(deviceId, metric, tags.map { Triple(it.first, null, it.second) }, algo)

    override fun setValueTags(deviceId: Long, metric: String, updates: List<TagUpdate>, algo: String): Int =
        writeTags(deviceId, metric, updates.map { Triple(it.startUtc, it.value, it.tag) }, algo)

    /**
     * (start, value or null for no guard, tag). Per batch of [ScienceStore.TAG_BATCH]: one SELECT of the stored rows,
     * then an UPDATE only for rows that exist, still hold the value, and carry a different tag or prov_algo. The UPDATE
     * repeats the value condition. Each batch is its own transaction; the lock is free between batches.
     */
    private fun writeTags(deviceId: Long, metric: String, items: List<Triple<String, Double?, ValueTag>>, algo: String): Int {
        var count = 0
        for (batch in items.chunked(ScienceStore.TAG_BATCH)) {
            val starts = batch.map { it.first }.distinct()
            count += tx { db ->
                val stored = HashMap<String, List<Any?>>()
                for (r in db.query(
                    "SELECT start_utc, value, provenance, prov_reason, grade, prov_algo FROM samples" +
                        " WHERE device_id = ? AND metric = ? AND start_utc IN (${marks(starts.size)})",
                    listOf<Any?>(deviceId, metric) + starts,
                )) stored[r[0] as String] = r
                var n = 0
                for ((start, value, tag) in batch) {
                    val row = stored[start] ?: continue
                    val have = row[1].dbl()
                    if (value != null && !sameValue(have, value)) continue
                    if (row[2] == tag.provenance.key && row[3] == tag.reason && row[4] == tag.grade.key && row[5] == algo) continue
                    val args = mutableListOf<Any?>(tag.provenance.key, tag.reason, tag.grade.key, algo, deviceId, metric, start)
                    val guard = if (value == null) "" else {
                        args += if (value.isNaN()) null else value
                        " AND value IS ?"
                    }
                    db.exec(
                        "UPDATE samples SET provenance = ?, prov_reason = ?, grade = ?, prov_algo = ?" +
                            " WHERE device_id = ? AND metric = ? AND start_utc = ?$guard",
                        args,
                    )
                    // The row now carries this tag: a duplicate start later in the batch compares against it.
                    stored[start] = listOf(start, have, tag.provenance.key, tag.reason, tag.grade.key, algo)
                    n++
                }
                n
            }
        }
        return count
    }

    private fun sameValue(stored: Double?, value: Double): Boolean = if (value.isNaN()) stored == null || stored.isNaN() else stored == value

    override fun sampleDayRange(deviceId: Long): Pair<String, String>? = locked { db ->
        fun end(order: String) = db.query(
            "SELECT start_utc, local_offset_min FROM samples WHERE device_id = ? ORDER BY start_utc $order LIMIT 1", listOf(deviceId),
        ).firstOrNull()?.let { parseUtc(it[0] as String).plusMinutes(it[1].long()!!).toLocalDate().toString() }
        val first = end("ASC") ?: return@locked null
        first to (end("DESC") ?: first)
    }

    override fun firmwareHistory(deviceId: Long): List<Pair<String, String>> = locked { db ->
        fun of(kind: String) = db.query(
            "SELECT t_utc, value FROM device_info WHERE device_id = ? AND kind = ? ORDER BY t_utc, id", listOf(deviceId, kind),
        ).map { it[0] as String to it[1] as String }
        of(ScienceStore.KIND_FW).ifEmpty { of(ScienceStore.KIND_FW_FALLBACK) }
    }

    override fun samples(deviceId: Long, loUtc: String, hiUtc: String, metrics: Set<String>): List<StoredSample> {
        if (metrics.isEmpty()) return emptyList()
        val names = metrics.sorted()
        return locked { db ->
            db.query(
                "SELECT ${ring.sampleCols} FROM samples WHERE device_id = ? AND metric IN (${marks(names.size)})" +
                    " AND start_utc >= ? AND start_utc < ? ORDER BY start_utc, metric",
                listOf<Any?>(deviceId) + names + listOf(loUtc, hiUtc),
            ).map(ring::sample)
        }
    }

    override fun liveHrAround(deviceId: Long, centresUtc: List<String>, windowMin: Int): List<StoredSample> {
        val windows = mergeWindows(centresUtc, windowMin)
        if (windows.isEmpty()) return emptyList()
        // The lock is taken per window, not across all of them, so a sync's store calls are not held up for long.
        val out = ArrayList<StoredSample>()
        for ((lo, hi) in windows) {
            out += locked { db ->
                db.query(
                    "SELECT ${ring.sampleCols} FROM samples WHERE device_id = ? AND metric = 'hr_live'" +
                        " AND start_utc >= ? AND start_utc <= ? ORDER BY start_utc",
                    listOf(deviceId, lo, hi),
                ).map(ring::sample)
            }
        }
        return out
    }

    override fun lastSyncUtc(deviceId: Long): String? = locked { db ->
        db.query(
            "SELECT MAX(last_ok_utc) FROM sync_state WHERE device_id = ? AND kind IN ('quick', 'regular', 'full')",
            listOf(deviceId),
        ).firstOrNull()?.get(0) as String?
    }

    override fun chargingTimes(deviceId: Long, loUtc: String, hiUtc: String): List<String> = locked { db ->
        db.query(
            "SELECT t_utc FROM device_status WHERE device_id = ? AND charging = 1 AND t_utc >= ? AND t_utc < ? ORDER BY t_utc, id",
            listOf(deviceId, loUtc, hiUtc),
        ).map { it[0] as String }
    }

    override fun vendorSleep(deviceId: Long, loUtc: String, hiUtc: String): List<StoredSleep> = locked { db ->
        db.query(
            "SELECT id, start_utc, end_utc, local_offset_min, end_offset_min, kind FROM sleep_sessions" +
                " WHERE device_id = ? AND end_utc >= ? AND end_utc < ? AND kind <> '${Schema.KIND_SUPERSEDED}'" +
                " ORDER BY end_utc, id",
            listOf(deviceId, loUtc, hiUtc),
        ).map {
            val offset = it[3].int()!!
            val stages = db.query(
                "SELECT stage, start_utc, minutes FROM sleep_stages WHERE session_id = ? ORDER BY seq", listOf(it[0]),
            ).map { s -> StoredStage(s[0] as String, s[1] as String, s[2].int()!!) }
            StoredSleep(it[1] as String, it[2] as String, offset, it[4].int() ?: offset, stages, it[5] as String)
        }
    }

    override fun workoutSpans(deviceId: Long, loUtc: String, hiUtc: String): List<Pair<String, String>> = locked { db ->
        val spans = ArrayList<Pair<String, String>>()
        // A workout overlapping the span starts before hi; one that started more than a day before lo cannot reach it
        // in practice, but the end is checked exactly below.
        for (r in db.query(
            "SELECT start_utc, duration_s FROM workouts WHERE device_id = ? AND duration_s IS NOT NULL AND start_utc < ?" +
                " ORDER BY start_utc",
            listOf(deviceId, hiUtc),
        )) {
            val start = r[0] as String
            spans += start to plusSeconds(start, r[1].long()!!)
        }
        for (r in db.query(
            "SELECT started_utc, ended_utc, last_elapsed_s FROM sport_sessions WHERE device_id = ? AND started_utc < ?" +
                " ORDER BY started_utc",
            listOf(deviceId, hiUtc),
        )) {
            val start = r[0] as String
            val end = r[1].str() ?: r[2].long()?.let { plusSeconds(start, it) } ?: continue
            spans += start to end
        }
        spans.filter { it.first < hiUtc && it.second > loUtc }.sortedWith(compareBy({ it.first }, { it.second }))
    }

    /** rawSessions by device, valid while the device's [RawStamp] is unchanged. Guarded by the store lock. */
    private val sessionCache = HashMap<Long, Pair<RawStamp, List<RawSessionInfo>>>()

    override fun rawStamp(deviceId: Long): RawStamp = locked { db -> stampOf(db, deviceId) }

    private fun stampOf(db: SqlExec, deviceId: Long): RawStamp {
        val r = db.query("SELECT COUNT(*), MAX(t_utc) FROM raw_samples WHERE device_id = ?", listOf(deviceId)).first()
        return RawStamp(r[0].long() ?: 0L, r[1].str())
    }

    override fun rawSessions(deviceId: Long): List<RawSessionInfo> = locked { db ->
        val stamp = stampOf(db, deviceId)
        sessionCache[deviceId]?.takeIf { it.first == stamp }?.let { return@locked it.second }
        scanSessions(db, deviceId).also { sessionCache[deviceId] = stamp to it }
    }

    private fun scanSessions(db: SqlExec, deviceId: Long): List<RawSessionInfo> {
        val out = ArrayList<RawSessionInfo>()
        var start: String? = null
        var last: String? = null
        var lastInstant: Instant? = null
        var rows = 0
        var kinds = LinkedHashMap<String, Int>()
        fun close() {
            if (start != null) out += RawSessionInfo(start!!, last!!, rows, kinds)
        }
        var afterT = ""
        var afterId = -1L
        while (true) {
            val page = db.query(
                "SELECT id, t_utc, kind FROM raw_samples WHERE device_id = ? AND (t_utc > ? OR (t_utc = ? AND id > ?))" +
                    " ORDER BY t_utc, id LIMIT ${Schema.PAGE}",
                listOf(deviceId, afterT, afterT, afterId),
            )
            for (r in page) {
                val t = r[1] as String
                val instant = parseInstant(t)
                if (lastInstant == null || instant.epochSecond - lastInstant!!.epochSecond > ScienceStore.RAW_SESSION_GAP_S) {
                    close()
                    start = t
                    rows = 0
                    kinds = LinkedHashMap()
                }
                rows++
                kinds.merge(r[2] as String, 1, Int::plus)
                last = t
                lastInstant = instant
            }
            if (page.size < Schema.PAGE) break
            afterT = page.last()[1] as String
            afterId = page.last()[0].long()!!
        }
        close()
        return out
    }

    override fun rawSamples(deviceId: Long, loUtc: String, hiUtc: String): List<RawSampleRow> = locked { db ->
        val fields = RawCsv.FIELDS
        db.query(
            "SELECT t_utc, elapsed_ms, kind, " + fields.joinToString(", ") { "\"$it\"" } +
                " FROM raw_samples WHERE device_id = ? AND t_utc >= ? AND t_utc < ? ORDER BY t_utc, id",
            listOf(deviceId, loUtc, hiUtc),
        ).map { r ->
            val values = LinkedHashMap<String, Double>()
            for ((i, name) in fields.withIndex()) r[3 + i].dbl()?.let { values[name] = it }
            RawSampleRow(r[0] as String, r[1].long()!!, r[2] as String, values)
        }
    }

    // ------------------------------------------------------------- derived caches

    override fun putNightly(rows: List<NightlyRow>) {
        if (rows.isEmpty()) return
        tx { db ->
            for (r in rows) {
                db.exec(
                    "INSERT OR REPLACE INTO nightly_metrics (device_id, day, metric, value, value2, n, coverage, provenance, grade," +
                        " status, reason, algo, detail_json, computed_utc) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    listOf(
                        r.deviceId, r.day, r.metric, r.value, r.value2, r.n, r.coverage, r.provenance, r.grade,
                        r.status, r.reason, r.algo, r.detailJson, r.computedUtc,
                    ),
                )
            }
        }
    }

    private val nightlyCols = "device_id, day, metric, value, value2, n, coverage, provenance, grade, status, reason, algo," +
        " detail_json, computed_utc"

    private fun nightlyRow(r: List<Any?>) = NightlyRow(
        r[0].long()!!, r[1] as String, r[2] as String, r[3].dbl(), r[4].dbl(), r[5].int(), r[6].dbl(), r[7] as String,
        r[8].str(), r[9] as String, r[10].str(), r[11] as String, r[12].str(), r[13] as String,
    )

    override fun nightly(deviceId: Long, metric: String, loDay: String, hiDay: String): List<NightlyRow> = locked { db ->
        db.query(
            "SELECT $nightlyCols FROM nightly_metrics WHERE device_id = ? AND metric = ? AND day >= ? AND day <= ? ORDER BY day",
            listOf(deviceId, metric, loDay, hiDay),
        ).map(::nightlyRow)
    }

    override fun nightlyOn(deviceId: Long, day: String): List<NightlyRow> = locked { db ->
        db.query("SELECT $nightlyCols FROM nightly_metrics WHERE device_id = ? AND day = ? ORDER BY metric", listOf(deviceId, day))
            .map(::nightlyRow)
    }

    override fun putBaseline(row: BaselineRow) = locked { db -> insertBaseline(db, row) }

    override fun putBaselines(rows: List<BaselineRow>) {
        if (rows.isEmpty()) return
        tx { db -> rows.forEach { insertBaseline(db, it) } }
    }

    private fun insertBaseline(db: SqlExec, row: BaselineRow) {
        db.exec(
            "INSERT OR REPLACE INTO baselines (device_id, metric, as_of_day, median, robust_sd, te, n, state, mad_floor," +
                " epoch_start, algo, computed_utc) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            listOf(
                row.deviceId, row.metric, row.asOfDay, row.median, row.robustSd, row.te, row.n, row.state,
                if (row.madFloor) 1L else 0L, row.epochStart, row.algo, row.computedUtc,
            ),
        )
    }

    override fun baseline(deviceId: Long, metric: String, asOfDay: String): BaselineRow? = locked { db ->
        db.query(
            "SELECT device_id, metric, as_of_day, median, robust_sd, te, n, state, mad_floor, epoch_start, algo, computed_utc" +
                " FROM baselines WHERE device_id = ? AND metric = ? AND as_of_day = ?",
            listOf(deviceId, metric, asOfDay),
        ).firstOrNull()?.let {
            BaselineRow(
                it[0].long()!!, it[1] as String, it[2] as String, it[3].dbl(), it[4].dbl(), it[5].dbl(), it[6].int()!!,
                it[7] as String, it[8].int() == 1, it[9].str(), it[10] as String, it[11] as String,
            )
        }
    }

    override fun replaceGaps(deviceId: Long, loUtc: String, hiUtc: String, gaps: List<GapRow>) = tx { db ->
        db.exec("DELETE FROM data_gaps WHERE device_id = ? AND start_utc >= ? AND start_utc < ?", listOf(deviceId, loUtc, hiUtc))
        for (g in gaps) {
            db.exec(
                "INSERT OR REPLACE INTO data_gaps (device_id, start_utc, end_utc, kind, algo) VALUES (?, ?, ?, ?, ?)",
                listOf(g.deviceId, g.startUtc, g.endUtc, g.kind, g.algo),
            )
        }
    }

    override fun gaps(deviceId: Long, loUtc: String, hiUtc: String): List<GapRow> = locked { db ->
        db.query(
            "SELECT device_id, start_utc, end_utc, kind, algo FROM data_gaps WHERE device_id = ? AND start_utc < ? AND end_utc > ?" +
                " ORDER BY start_utc",
            listOf(deviceId, hiUtc, loUtc),
        ).map { GapRow(it[0].long()!!, it[1] as String, it[2] as String, it[3] as String, it[4] as String) }
    }

    override fun putGate(row: GateRow) = locked { db -> insertGate(db, row) }

    override fun putGates(rows: List<GateRow>) {
        if (rows.isEmpty()) return
        tx { db -> rows.forEach { insertGate(db, it) } }
    }

    private fun insertGate(db: SqlExec, row: GateRow) {
        db.exec(
            "INSERT OR REPLACE INTO feature_gates (device_id, gate, status, evidence_json, decided_utc, decided_by, algo)" +
                " VALUES (?, ?, ?, ?, ?, ?, ?)",
            listOf(row.deviceId, row.gate, row.status, row.evidenceJson, row.decidedUtc, row.decidedBy, row.algo),
        )
    }

    override fun gates(deviceId: Long): List<GateRow> = locked { db ->
        db.query(
            "SELECT device_id, gate, status, evidence_json, decided_utc, decided_by, algo FROM feature_gates WHERE device_id = ?" +
                " ORDER BY gate",
            listOf(deviceId),
        ).map { GateRow(it[0].long()!!, it[1] as String, it[2] as String, it[3] as String, it[4] as String, it[5] as String, it[6].str()) }
    }

    // ------------------------------------------------------------- user data

    override fun addEpoch(deviceId: Long, startDay: String, reason: String): Boolean = locked { db ->
        val exists = db.query(
            "SELECT 1 FROM baseline_epochs WHERE device_id = ? AND start_day = ? AND reason = ?", listOf(deviceId, startDay, reason),
        ).isNotEmpty()
        if (exists) return@locked false
        db.exec(
            "INSERT INTO baseline_epochs (device_id, start_day, reason, created_utc) VALUES (?, ?, ?, ?)",
            listOf(deviceId, startDay, reason, clock()),
        )
        true
    }

    override fun epochs(deviceId: Long): List<EpochRow> = locked { db ->
        db.query(
            "SELECT id, device_id, start_day, reason, created_utc FROM baseline_epochs WHERE device_id = ? ORDER BY start_day, id",
            listOf(deviceId),
        ).map { EpochRow(it[0].long()!!, it[1].long()!!, it[2] as String, it[3] as String, it[4] as String) }
    }

    override fun putTag(day: String, tag: String, value: Double?, note: String?) = locked { db ->
        val id = db.query("SELECT id FROM tags WHERE day = ? AND tag = ?", listOf(day, tag)).firstOrNull()?.get(0)
        if (id == null) {
            db.exec(
                "INSERT INTO tags (day, tag, value, note, created_utc) VALUES (?, ?, ?, ?, ?)",
                listOf(day, tag, value, note, clock()),
            )
        } else {
            db.exec("UPDATE tags SET value = ?, note = ? WHERE id = ?", listOf(value, note, id))
        }
    }

    override fun removeTag(day: String, tag: String) = locked { db ->
        db.exec("DELETE FROM tags WHERE day = ? AND tag = ?", listOf(day, tag))
    }

    override fun tags(loDay: String, hiDay: String): List<TagRow> = locked { db ->
        db.query(
            "SELECT id, day, tag, value, note, created_utc FROM tags WHERE day >= ? AND day <= ? ORDER BY day, tag",
            listOf(loDay, hiDay),
        ).map { TagRow(it[0].long()!!, it[1] as String, it[2] as String, it[3].dbl(), it[4].str(), it[5] as String) }
    }

    override fun addCalibration(row: CalibrationRow): Long = tx { db ->
        db.exec(
            "INSERT INTO calibrations (device_id, kind, metric, day, t_utc, payload_json, active) VALUES (?, ?, ?, ?, ?, ?, ?)",
            listOf(row.deviceId, row.kind, row.metric, row.day, row.tUtc, row.payloadJson, if (row.active) 1L else 0L),
        )
        db.query("SELECT last_insert_rowid()").first()[0].long()!!
    }

    override fun setCalibrationActive(id: Long, active: Boolean) = locked { db ->
        db.exec("UPDATE calibrations SET active = ? WHERE id = ?", listOf(if (active) 1L else 0L, id))
    }

    override fun calibrations(deviceId: Long, kind: String): List<CalibrationRow> = locked { db ->
        db.query(
            "SELECT id, device_id, kind, metric, day, t_utc, payload_json, active FROM calibrations WHERE device_id = ? AND kind = ?" +
                " ORDER BY t_utc DESC, id DESC",
            listOf(deviceId, kind),
        ).map {
            CalibrationRow(
                it[0].long()!!, it[1].long()!!, it[2] as String, it[3].str(), it[4].str(), it[5] as String, it[6] as String, it[7].int() == 1,
            )
        }
    }

    override fun putImport(row: ImportRow): Boolean = locked { db ->
        val id = db.query(
            "SELECT id FROM imports WHERE source_device = ? AND metric = ? AND day = ? AND context = ?",
            listOf(row.sourceDevice, row.metric, row.day, row.context),
        ).firstOrNull()?.get(0)
        if (id == null) {
            db.exec(
                "INSERT INTO imports (source_device, source_kind, metric, day, context, value, unit, provenance, batch, note, created_utc)" +
                    " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                listOf(
                    row.sourceDevice, row.sourceKind, row.metric, row.day, row.context, row.value, row.unit, row.provenance,
                    row.batch, row.note, row.createdUtc,
                ),
            )
            true
        } else {
            db.exec(
                "UPDATE imports SET source_kind = ?, value = ?, unit = ?, provenance = ?, batch = ?, note = ? WHERE id = ?",
                listOf(row.sourceKind, row.value, row.unit, row.provenance, row.batch, row.note, id),
            )
            false
        }
    }

    override fun removeImport(id: Long) = locked { db -> db.exec("DELETE FROM imports WHERE id = ?", listOf(id)) }

    override fun imports(metric: String?, sourceDevice: String?): List<ImportRow> = locked { db ->
        val where = ArrayList<String>()
        val args = ArrayList<Any?>()
        if (metric != null) {
            where += "metric = ?"
            args += metric
        }
        if (sourceDevice != null) {
            where += "source_device = ?"
            args += sourceDevice
        }
        val clause = if (where.isEmpty()) "" else " WHERE " + where.joinToString(" AND ")
        db.query(
            "SELECT id, source_device, source_kind, metric, day, context, value, unit, provenance, batch, note, created_utc" +
                " FROM imports$clause ORDER BY day, id",
            args,
        ).map {
            ImportRow(
                it[0].long()!!, it[1] as String, it[2] as String, it[3] as String, it[4] as String, it[5] as String, it[6].dbl()!!,
                it[7].str(), it[8] as String, it[9].str(), it[10].str(), it[11] as String,
            )
        }
    }

    override fun meta(key: String): String? = locked { it.meta(key) }

    override fun setMeta(key: String, value: String) = locked { it.setMeta(key, value) }

    companion object {
        /** UTC text + seconds -> UTC text (the store's format). */
        fun plusSeconds(utc: String, seconds: Long): String = UtcTime.format(parseUtc(utc).plusSeconds(seconds))

        /** Store UTC text in any of its forms (seconds, milli- or microseconds) -> UTC date-time. */
        fun parseUtc(text: String): LocalDateTime = LocalDateTime.ofInstant(parseInstant(text), ZoneOffset.UTC)

        fun parseInstant(text: String): Instant = try {
            Instant.parse(text)
        } catch (_: Exception) {
            UtcTime.parse(text).toInstant(ZoneOffset.UTC)
        }

        /**
         * [centresUtc] +/- [windowMin], merged where they overlap or touch: (lo, hi) inclusive UTC text pairs, oldest first.
         * Shared with the memory double so both select the same rows.
         */
        fun mergeWindows(centresUtc: List<String>, windowMin: Int): List<Pair<String, String>> {
            if (centresUtc.isEmpty()) return emptyList()
            val w = windowMin.coerceAtLeast(0).toLong() * 60
            val sorted = centresUtc.map { parseUtc(it) }.sorted()
            val merged = ArrayList<Pair<LocalDateTime, LocalDateTime>>()
            for (c in sorted) {
                val lo = c.minusSeconds(w)
                val hi = c.plusSeconds(w)
                val prev = merged.lastOrNull()
                if (prev != null && !lo.isAfter(prev.second)) {
                    if (hi.isAfter(prev.second)) merged[merged.size - 1] = prev.first to hi
                } else {
                    merged += lo to hi
                }
            }
            return merged.map { UtcTime.format(it.first) to UtcTime.format(it.second) }
        }
    }
}

/**
 * A [ScienceStore] that resolves the real store only inside each method call ([SqliteStore.science]).
 * Taking the reference does no database work; the first call opens (and migrates) the database.
 */
class DelegatingScienceStore(private val resolve: () -> ScienceStore) : ScienceStore {
    override fun fillMissingProvenance(deviceId: Long) = resolve().fillMissingProvenance(deviceId)
    override fun setTags(deviceId: Long, metric: String, tags: List<Pair<String, ValueTag>>, algo: String) =
        resolve().setTags(deviceId, metric, tags, algo)
    override fun setValueTags(deviceId: Long, metric: String, updates: List<TagUpdate>, algo: String) =
        resolve().setValueTags(deviceId, metric, updates, algo)
    override fun sampleDayRange(deviceId: Long) = resolve().sampleDayRange(deviceId)
    override fun firmwareHistory(deviceId: Long) = resolve().firmwareHistory(deviceId)
    override fun samples(deviceId: Long, loUtc: String, hiUtc: String, metrics: Set<String>) =
        resolve().samples(deviceId, loUtc, hiUtc, metrics)
    override fun liveHrAround(deviceId: Long, centresUtc: List<String>, windowMin: Int) =
        resolve().liveHrAround(deviceId, centresUtc, windowMin)
    override fun lastSyncUtc(deviceId: Long) = resolve().lastSyncUtc(deviceId)
    override fun chargingTimes(deviceId: Long, loUtc: String, hiUtc: String) = resolve().chargingTimes(deviceId, loUtc, hiUtc)
    override fun vendorSleep(deviceId: Long, loUtc: String, hiUtc: String) = resolve().vendorSleep(deviceId, loUtc, hiUtc)
    override fun workoutSpans(deviceId: Long, loUtc: String, hiUtc: String) = resolve().workoutSpans(deviceId, loUtc, hiUtc)
    override fun rawSessions(deviceId: Long) = resolve().rawSessions(deviceId)
    override fun rawSamples(deviceId: Long, loUtc: String, hiUtc: String) = resolve().rawSamples(deviceId, loUtc, hiUtc)
    override fun rawStamp(deviceId: Long) = resolve().rawStamp(deviceId)
    override fun putNightly(rows: List<NightlyRow>) = resolve().putNightly(rows)
    override fun nightly(deviceId: Long, metric: String, loDay: String, hiDay: String) = resolve().nightly(deviceId, metric, loDay, hiDay)
    override fun nightlyOn(deviceId: Long, day: String) = resolve().nightlyOn(deviceId, day)
    override fun putBaseline(row: BaselineRow) = resolve().putBaseline(row)
    override fun putBaselines(rows: List<BaselineRow>) = resolve().putBaselines(rows)
    override fun baseline(deviceId: Long, metric: String, asOfDay: String) = resolve().baseline(deviceId, metric, asOfDay)
    override fun replaceGaps(deviceId: Long, loUtc: String, hiUtc: String, gaps: List<GapRow>) =
        resolve().replaceGaps(deviceId, loUtc, hiUtc, gaps)
    override fun gaps(deviceId: Long, loUtc: String, hiUtc: String) = resolve().gaps(deviceId, loUtc, hiUtc)
    override fun putGate(row: GateRow) = resolve().putGate(row)
    override fun putGates(rows: List<GateRow>) = resolve().putGates(rows)
    override fun gates(deviceId: Long) = resolve().gates(deviceId)
    override fun addEpoch(deviceId: Long, startDay: String, reason: String) = resolve().addEpoch(deviceId, startDay, reason)
    override fun epochs(deviceId: Long) = resolve().epochs(deviceId)
    override fun putTag(day: String, tag: String, value: Double?, note: String?) = resolve().putTag(day, tag, value, note)
    override fun removeTag(day: String, tag: String) = resolve().removeTag(day, tag)
    override fun tags(loDay: String, hiDay: String) = resolve().tags(loDay, hiDay)
    override fun addCalibration(row: CalibrationRow) = resolve().addCalibration(row)
    override fun setCalibrationActive(id: Long, active: Boolean) = resolve().setCalibrationActive(id, active)
    override fun calibrations(deviceId: Long, kind: String) = resolve().calibrations(deviceId, kind)
    override fun putImport(row: ImportRow) = resolve().putImport(row)
    override fun removeImport(id: Long) = resolve().removeImport(id)
    override fun imports(metric: String?, sourceDevice: String?) = resolve().imports(metric, sourceDevice)
    override fun meta(key: String) = resolve().meta(key)
    override fun setMeta(key: String, value: String) = resolve().setMeta(key, value)
}
