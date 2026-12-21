package dev.ringlab.app.data

import java.time.LocalDateTime

/*
 * v0.14: the one-time prune of the empty failed sync runs.
 *
 * Sync-run storms (Android's Bluetooth stack had died: DeadObjectException; the cause and its fix are in
 * service/SyncBackoff.kt) can leave over a million sync_runs rows, each with only its one `01`
 * clock packet. They hold no reading. This deletes them once and then shrinks the file (VACUUM).
 *
 * A sync_runs row is deleted only if ALL of these hold:
 *  1. its note starts with "aborted:", and has no "dis_fw=" in it (a run that noted the firmware it read is a firmware
 *     observation: never deleted);
 *  2. no samples, sleep_sessions, device_status or workouts row points at it;
 *  3. every raw_packets row it has is dir 'tx' (those go with it; a run with any received packet stays);
 *  4. it is not a firmware anchor: the latest run at or before a firmware observation of its device (device_info
 *     kinds [FirmwareEras.FW_KINDS], and the runs that noted a DIS string), the run start FirmwareTimeline.build uses
 *     (runOf(t) = the last run start <= t, in whole seconds); nor the newest run of its device;
 *  5. it started more than [MIN_AGE_HOURS] hours ago.
 * And the firmware timeline of every device in a batch is computed (FirmwareEras.timeline, the real code) before and
 * after the deletes INSIDE the same transaction: if any signature differs, the batch is rolled back and the prune
 * stops (it is tried again at the next start). Health data is never touched; device_info is never touched.
 *
 * Speed (measured on a real database with over a million runs): reading and parsing all the run
 * starts for every check took ~20 s per check on a PC (and the phone reads big results window by window), so the
 * check gets the runs from [windowedHistory]: every firmware observation in full, and only the runs near each one.
 * FirmwareTimeline.build uses the run starts only through runOf(t) = the latest run start <= t for the observation
 * times t, and the window always holds that run, so the signature is exactly the one from all runs (RunPruneTest
 * checks the two agree; the real-copy harness compares the full-history signatures before and after). The prune also
 * makes a helper index [HELPER_INDEX] on sync_runs(device_id, started_utc) for those look-ups, and drops it when done.
 *
 * Batches of [BATCH_RUNS] runs, one transaction each: a failure leaves nothing half done, and other store calls wait
 * at most one batch. The done mark is the app_meta key [META_KEY]; the VACUUM has its own key [META_VACUUM_KEY], so
 * a VACUUM skipped for lack of disk space is tried again at the next start without pruning again.
 * Pure: SQL through [SqlRingStore] only, so the JVM tests (and the real-copy harness) run exactly this code.
 */
object RunPrune {
    const val META_KEY = "prune_empty_aborted_runs_v1"
    const val META_VACUUM_KEY = "prune_empty_aborted_runs_v1_vacuum"

    const val BATCH_RUNS = 20_000
    const val MIN_AGE_HOURS = 24L
    const val ABORTED_PREFIX = "aborted:"

    /** VACUUM only when at least this much of the file is free pages (else it is not worth a rewrite). */
    const val VACUUM_MIN_FREE_PAGES_BYTES = 16L * 1024 * 1024

    /** Free disk space VACUUM needs beyond the database's own size (its journal and the rewrite). */
    const val VACUUM_DISK_MARGIN_BYTES = 64L * 1024 * 1024

    /** The tables whose rows keep a run (it holds readings or status). raw_packets is handled by rule 3. */
    val KEEPING_TABLES: List<String> = listOf("samples", "sleep_sessions", "device_status", "workouts")

    private const val CHUNK = 500 // ids bound per statement (old SQLite allows 999 variables)

    /** Made at the start of the prune, dropped when it is done: the look-ups by (device, start) need it. */
    const val HELPER_INDEX = "prune_v1_runs_start"
    val CREATE_HELPER_INDEX = "CREATE INDEX IF NOT EXISTS $HELPER_INDEX ON sync_runs(device_id, started_utc)"
    val DROP_HELPER_INDEX = "DROP INDEX IF EXISTS $HELPER_INDEX"

    /**
     * Also made for the prune and dropped after it: sync_run_id of the tables that point at sync_runs without an index.
     * The app's database has foreign keys on, so deleting a run checks every such table for rows that point at it; with
     * no index that is a full scan of the table per deleted run (measured: hours for over a million runs).
     */
    val CHILD_INDEXES: List<Pair<String, String>> = KEEPING_TABLES.map { t ->
        "prune_v1_${t}_run" to "CREATE INDEX IF NOT EXISTS prune_v1_${t}_run ON $t(sync_run_id)"
    }

    /** Every helper index: (name, CREATE statement). */
    val HELPER_INDEXES: List<Pair<String, String>> = listOf(HELPER_INDEX to CREATE_HELPER_INDEX) + CHILD_INDEXES

    /** Seconds of runs taken before the latest run of an observation and after the observation (see [windowedHistory]). */
    private const val WINDOW_S = 3L

    /** A batch changed a device's firmware timeline: rolled back. */
    class TimelineChanged(message: String) : IllegalStateException(message)

    data class Batch(val runs: Int, val rawPackets: Int, val devices: Map<Long, String> = emptyMap())

    /** The oldest start a run may have to be deleted: [MIN_AGE_HOURS] (and one second) before [nowUtc]. */
    fun cutoffUtc(nowUtc: String): String =
        UtcTime.format(UtcTime.parse(nowUtc).withNano(0).minusHours(MIN_AGE_HOURS).minusSeconds(1))

    /** "yyyy-MM-ddTHH:mm:ss" of [utcText]'s whole second plus [plusSeconds] (a text bound on started_utc). */
    private fun secondPrefix(utcText: String, plusSeconds: Long): String {
        val t: LocalDateTime = UtcTime.parse(utcText).withNano(0).plusSeconds(plusSeconds)
        return UtcTime.format(t).removeSuffix("Z")
    }

    private fun nextSecondPrefix(utcText: String): String = secondPrefix(utcText, 1)

    /** The firmware observation times of device [d]: its device_info firmware rows and the runs that noted a DIS string. */
    private fun observationTimes(store: SqlRingStore, d: Long): List<String> =
        (store.firmwareObservations(d).map { it.first } + store.syncRunFirmware(d).map { it.first }).distinct()

    /** started_utc of the latest run of [d] whose whole second is <= [t]'s, or null (an index look-up). */
    private fun latestAtOrBefore(db: SqlExec, d: Long, t: String): String? {
        val bound = runCatching { nextSecondPrefix(t) }.getOrNull() ?: return null
        // started_utc < "<next second>" is "its whole second <= t's whole second" for the stored text form.
        return db.query("SELECT max(started_utc) FROM sync_runs WHERE device_id = ? AND started_utc < ?", listOf(d, bound))
            .firstOrNull()?.get(0) as String?
    }

    /**
     * The firmware history of the store with the run starts cut down to the ones FirmwareTimeline.build can use: for
     * each observation time t, every run from [WINDOW_S] s before the latest run at or before t to [WINDOW_S] s after t.
     * build() reads run starts only through runOf(t) (the latest start <= t, in whole seconds) at observation times, and
     * that run is always in the window, so the timeline equals the one from all runs. Observations are read in full.
     */
    fun windowedHistory(store: SqlRingStore, db: SqlExec): FirmwareHistoryReader = object : FirmwareHistoryReader {
        // One read per device and reader (each check makes its own reader, so nothing is cached across writes).
        private val obs = HashMap<Long, List<Pair<String, String>>>()
        private val runFw = HashMap<Long, List<Pair<String, String>>>()
        override fun firmwareObservations(deviceId: Long) = obs.getOrPut(deviceId) { store.firmwareObservations(deviceId) }
        override fun syncRunFirmware(deviceId: Long) = runFw.getOrPut(deviceId) { store.syncRunFirmware(deviceId) }
        override fun syncRunStarts(deviceId: Long): List<String> {
            val out = sortedSetOf<String>()
            val times = (firmwareObservations(deviceId).map { it.first } + syncRunFirmware(deviceId).map { it.first }).distinct()
            for (t in times) {
                val latest = latestAtOrBefore(db, deviceId, t) ?: continue
                val lo = runCatching { secondPrefix(latest, -WINDOW_S) }.getOrNull() ?: continue
                val hi = runCatching { secondPrefix(t, WINDOW_S + 1) }.getOrNull() ?: continue
                db.query(
                    "SELECT started_utc FROM sync_runs WHERE device_id = ? AND started_utc >= ? AND started_utc < ?",
                    listOf(deviceId, lo, hi),
                ).forEach { out.add(it[0] as String) }
            }
            return out.toList()
        }
    }

    /**
     * The runs that must stay whatever their note (rule 4): per device, the latest run at or before each firmware
     * observation (every run in that same second: build() compares whole seconds), and the newest run. Read-only.
     */
    fun anchors(store: SqlRingStore): Set<Long> = store.withExec { db -> anchorsOn(store, db) }

    private fun anchorsOn(store: SqlRingStore, db: SqlExec): Set<Long> {
        val out = HashSet<Long>()
        val devices = db.query("SELECT DISTINCT device_id FROM sync_runs").map { (it[0] as Number).toLong() }
        for (d in devices) {
            db.query("SELECT id FROM sync_runs WHERE device_id = ? ORDER BY started_utc DESC, id DESC LIMIT 1", listOf(d))
                .forEach { out.add((it[0] as Number).toLong()) }
            db.query("SELECT max(id) FROM sync_runs WHERE device_id = ?", listOf(d))
                .forEach { r -> (r[0] as Number?)?.let { out.add(it.toLong()) } }
            for (t in observationTimes(store, d)) {
                val bound = runCatching { nextSecondPrefix(t) }.getOrNull() ?: continue
                val latest = latestAtOrBefore(db, d, t) ?: continue
                db.query(
                    "SELECT id FROM sync_runs WHERE device_id = ? AND started_utc >= ? AND started_utc < ?",
                    listOf(d, latest.take(19), bound),
                ).forEach { out.add((it[0] as Number).toLong()) }
            }
        }
        return out
    }

    /** (run id, device id) of up to [limit] runs that meet rules 1, 2, 3 and 5, oldest id first. */
    fun candidates(db: SqlExec, cutoffUtc: String, limit: Int): List<Pair<Long, Long>> = db.query(
        "SELECT r.id, r.device_id FROM sync_runs r" +
            " WHERE substr(r.note, 1, ?) = ? AND instr(r.note, ?) = 0 AND r.started_utc < ?" +
            KEEPING_TABLES.joinToString("") { " AND r.id NOT IN (SELECT sync_run_id FROM $it WHERE sync_run_id IS NOT NULL)" } +
            " AND NOT EXISTS (SELECT 1 FROM raw_packets p WHERE p.sync_run_id = r.id AND p.dir <> 'tx')" +
            " ORDER BY r.id LIMIT ?",
        listOf(ABORTED_PREFIX.length, ABORTED_PREFIX, FirmwareEras.RUN_FW_PREFIX, cutoffUtc, limit),
    ).map { (it[0] as Number).toLong() to (it[1] as Number).toLong() }

    /** The timeline signature of each of [devices] (the real FirmwareEras.timeline over [windowedHistory]). */
    fun signatures(store: SqlRingStore, db: SqlExec, devices: Collection<Long>): Map<Long, String> {
        val reader = windowedHistory(store, db)
        return devices.sorted().associateWith { FirmwareEras.timeline(reader, it).signature }
    }

    /**
     * One batch, in one transaction: up to [size] runs (not in [anchors]) and their tx packets. Throws (and rolls back)
     * on any error, and with [TimelineChanged] when a device's timeline would change.
     */
    fun batch(store: SqlRingStore, nowUtc: String, anchors: Set<Long>, size: Int = BATCH_RUNS): Batch = store.inTransaction { db ->
        val picked = candidates(db, cutoffUtc(nowUtc), size + anchors.size).filter { it.first !in anchors }.take(size)
        if (picked.isEmpty()) {
            Batch(0, 0)
        } else {
            val devices = picked.map { it.second }.toSet()
            val before = signatures(store, db, devices)
            var raw = 0
            for (chunk in picked.map { it.first }.chunked(CHUNK)) {
                val marks = chunk.joinToString(", ") { "?" }
                raw += (db.query("SELECT count(*) FROM raw_packets WHERE sync_run_id IN ($marks)", chunk).first()[0] as Number).toInt()
                db.exec("DELETE FROM raw_packets WHERE dir = 'tx' AND sync_run_id IN ($marks)", chunk)
                db.exec("DELETE FROM sync_runs WHERE id IN ($marks)", chunk)
            }
            val after = signatures(store, db, devices)
            if (before != after) {
                throw TimelineChanged("the firmware timeline would change (before $before, after $after): rolled back")
            }
            Batch(picked.size, raw, after)
        }
    }

    /** What one start did. [state]: done, already_done, paused, failed, vacuum_waits (for space). */
    data class Outcome(
        val state: String,
        val runs: Int = 0,
        val rawPackets: Int = 0,
        val batches: Int = 0,
        val pruneMs: Long = 0,
        val vacuum: String? = null,
        val vacuumMs: Long = 0,
        val message: String? = null,
    )

    /**
     * The whole one-time job, as the app runs it at start: every store call through [queue] (the serial store queue,
     * off the main thread), one call per batch. [mayRun] is asked before the setup (helper indexes and anchors), before
     * every batch and before VACUUM (the app: no sync, no ring action, no connect under way); when it says no,
     * [waitForIdle] waits (false: give up until the next start). [diskFreeBytes] / [fileBytes]: the free space next to
     * the database file and its size; they are read inside a [queue] call (file system work, never on the main thread).
     *
     * v0.14: the setup waits for an idle moment too; the helper indexes are dropped BEFORE the
     * done key is written, on a failure, and at every start once the key is set, so none can be left for
     * good; VACUUM is skipped when the file has auto_vacuum = FULL (it shrinks at every commit, so VACUUM frees nothing)
     * and when the live data is bigger than [VACUUM_MAX_LIVE_BYTES] (Android keeps VACUUM's temporary copy in memory).
     */
    suspend fun runOnce(
        store: SqlRingStore,
        queue: StoreQueue,
        nowUtc: () -> String,
        mayRun: () -> Boolean,
        waitForIdle: suspend () -> Boolean,
        diskFreeBytes: () -> Long,
        fileBytes: () -> Long,
        log: (String) -> Unit,
        batchSize: Int = BATCH_RUNS,
        monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
        vacuumMinFreePagesBytes: Long = VACUUM_MIN_FREE_PAGES_BYTES,
        vacuumMaxLiveBytes: Long = VACUUM_MAX_LIVE_BYTES,
    ): Outcome {
        val pruned = queue.call { store.meta(META_KEY) }
        val vacuumed = queue.call { store.meta(META_VACUUM_KEY) }
        if (pruned != null) {
            // A helper index left by a run killed between its last batch and the drop. One read when none is left.
            runCatching { queue.call { dropHelperIndexes(store) } }
                .onSuccess { n -> if (n > 0) log("prune: dropped $n helper indexes left from an earlier start") }
                .onFailure { e -> log("prune: could not drop the helper indexes (tried again at the next start): ${e.message ?: e.javaClass.simpleName}") }
        }
        if (pruned != null && vacuumed != null) return Outcome("already_done")

        /** True once no sync, ring action or connect is under way; false: give up until the next start. */
        suspend fun idle(): Boolean {
            while (!mayRun()) {
                if (!waitForIdle()) return false
            }
            return true
        }

        var runs = 0
        var raw = 0
        var batches = 0
        var pruneMs = 0L
        if (pruned == null) {
            val t0 = monotonicMs()
            // The setup (five CREATE INDEX, one over every run, and the anchor look-ups) holds the store too.
            if (!idle()) return Outcome("paused")
            try {
                val anchors = queue.call {
                    store.withExec { db -> HELPER_INDEXES.forEach { db.exec(it.second) } }
                    anchors(store)
                }
                log("prune: helper indexes and ${anchors.size} kept anchor runs in ${monotonicMs() - t0} ms")
                while (true) {
                    // A pause keeps the helper indexes: the next start reuses them (CREATE INDEX IF NOT EXISTS).
                    if (!idle()) return Outcome("paused", runs, raw, batches, monotonicMs() - t0)
                    val tb = monotonicMs()
                    val b = queue.call { batch(store, nowUtc(), anchors, batchSize) }
                    if (b.runs == 0) break
                    runs += b.runs
                    raw += b.rawPackets
                    batches++
                    log("prune: batch $batches deleted ${b.runs} empty failed runs and ${b.rawPackets} sent packets in ${monotonicMs() - tb} ms")
                }
                pruneMs = monotonicMs() - t0
                val note = "done ${nowUtc()}: runs=$runs raw_packets=$raw batches=$batches ms=$pruneMs"
                // Drop the helper indexes first, then mark the prune done.
                queue.call { dropHelperIndexes(store) }
                queue.call { store.setMeta(META_KEY, note) }
                log("prune: $note")
            } catch (e: Exception) {
                val text = "prune stopped (nothing of the failed batch was kept; it runs again at the next start): " +
                    (e.message ?: e.javaClass.simpleName)
                log(text)
                runCatching { queue.call { dropHelperIndexes(store) } }
                return Outcome("failed", runs, raw, batches, monotonicMs() - t0, message = text)
            }
        }
        if (vacuumed != null) return Outcome("done", runs, raw, batches, pruneMs)
        // VACUUM, once, outside any transaction.
        val (autoVacuum, freePagesBytes, fileSize) = queue.call {
            store.withExec { db ->
                val pageSize = (db.query("PRAGMA page_size").first()[0] as Number).toLong()
                val free = (db.query("PRAGMA freelist_count").first()[0] as Number).toLong()
                val mode = (db.query("PRAGMA auto_vacuum").first()[0] as Number).toLong()
                Triple(mode, pageSize * free, fileBytes())
            }
        }
        val skip = when {
            // FULL auto-vacuum already gave the freed pages back at every batch commit.
            autoVacuum == AUTO_VACUUM_FULL -> "auto_vacuum is FULL, so the file already shrank at every commit ($freePagesBytes bytes of free pages)"
            freePagesBytes < vacuumMinFreePagesBytes -> "only $freePagesBytes bytes of free pages"
            // Android keeps VACUUM's temporary copy of the live data in memory.
            fileSize - freePagesBytes > vacuumMaxLiveBytes ->
                "${fileSize - freePagesBytes} bytes of live data; VACUUM would hold a copy of it in memory"
            else -> null
        }
        if (skip != null) {
            val note = "skipped ${nowUtc()}: $skip"
            queue.call { store.setMeta(META_VACUUM_KEY, note) }
            log("vacuum: $note")
            return Outcome("done", runs, raw, batches, pruneMs, vacuum = "skipped")
        }
        val need = fileSize + VACUUM_DISK_MARGIN_BYTES
        val free = queue.call { diskFreeBytes() }
        if (free < need) {
            val text = "vacuum waits: $free bytes free, $need needed; tried again at the next start"
            log(text)
            return Outcome("vacuum_waits", runs, raw, batches, pruneMs, vacuum = "waits", message = text)
        }
        if (!idle()) return Outcome("paused", runs, raw, batches, pruneMs, vacuum = "paused")
        val t1 = monotonicMs()
        val after: Long
        try {
            after = queue.call {
                store.withExec { db ->
                    db.exec("VACUUM")
                    db.query("PRAGMA wal_checkpoint(TRUNCATE)")
                }
                fileBytes()
            }
        } catch (e: Exception) {
            val text = "vacuum failed (tried again at the next start): ${e.message ?: e.javaClass.simpleName}"
            log(text)
            return Outcome("failed", runs, raw, batches, pruneMs, vacuum = "failed", message = text)
        }
        val vacuumMs = monotonicMs() - t1
        val note = "done ${nowUtc()}: file $fileSize -> $after bytes, ms=$vacuumMs"
        queue.call { store.setMeta(META_VACUUM_KEY, note) }
        log("vacuum: $note")
        return Outcome("done", runs, raw, batches, pruneMs, vacuum = "done", vacuumMs = vacuumMs)
    }

    /** PRAGMA auto_vacuum: 1 = FULL (the Android default). */
    const val AUTO_VACUUM_FULL = 1L

    /** VACUUM is skipped when the live data (file minus free pages) is bigger than this: Android holds its copy in memory. */
    const val VACUUM_MAX_LIVE_BYTES = 64L * 1024 * 1024

    /** Drops every helper index that exists (a read of sqlite_master when none is left); the number dropped. */
    fun dropHelperIndexes(store: SqlRingStore): Int = store.withExec { db ->
        val names = HELPER_INDEXES.map { it.first }.toSet()
        val present = db.query("SELECT name FROM sqlite_master WHERE type = 'index' AND name LIKE 'prune_v1_%'")
            .map { it[0] as String }.filter { it in names }
        present.forEach { db.exec("DROP INDEX IF EXISTS $it") }
        present.size
    }
}
