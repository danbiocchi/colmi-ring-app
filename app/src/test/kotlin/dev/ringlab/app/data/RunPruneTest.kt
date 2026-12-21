package dev.ringlab.app.data

import dev.ringlab.app.JdbcSqlExec
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * v0.14 one-time prune of the empty failed sync runs (RunPrune). Synthetic rows only: every kind of run that must stay
 * stays, the rest goes with its sent packets, the firmware timeline of every device is unchanged, a second pass deletes
 * nothing, the app_meta keys gate it, and a batch that fails leaves nothing half done.
 */
class RunPruneTest {
    private val opened = mutableListOf<JdbcSqlExec>()

    @AfterEach
    fun closeAll() = opened.forEach { it.conn.close() }

    private val now = "2026-12-19T22:00:00Z"
    private val stock = "RT09CR2_3.00.03_260929"
    private val v1 = "RT09CR2_3.00.03_RL1.00"
    private val storm = "aborted: RingError: Error talking to AA:BB:CC:00:00:01: android.os.DeadObjectException (during: setting the ring clock)"

    private class Db(val exec: JdbcSqlExec, val ring: SqlRingStore) {
        var clock = "2026-12-01T00:00:00Z"
        fun count(table: String): Long = (exec.query("SELECT count(*) FROM $table").first()[0] as Number).toLong()
        fun runIds(): Set<Long> = exec.query("SELECT id FROM sync_runs").map { (it[0] as Number).toLong() }.toSet()
        fun rawRunIds(): List<Long?> = exec.query("SELECT sync_run_id FROM raw_packets ORDER BY id").map { (it[0] as Number?)?.toLong() }
        fun meta(key: String): String? = exec.meta(key)
        fun signature(d: Long): String = FirmwareEras.timeline(ring, d).signature

        /** One sync run: started at [start], [tx] sent and [rx] received packets, then finished with [note]. */
        fun run(d: Long, start: String, note: String?, tx: Int = 1, rx: Int = 0): Long {
            clock = start
            val id = ring.startSync(d, 0)
            repeat(tx) { raw(d, id, "tx", start) }
            repeat(rx) { raw(d, id, "rx", start) }
            exec.exec("UPDATE sync_runs SET finished_utc = ?, note = ? WHERE id = ?", listOf(start, note, id))
            return id
        }

        fun raw(d: Long, runId: Long?, dir: String, t: String) = exec.exec(
            "INSERT INTO raw_packets (device_id, sync_run_id, t_utc, dir, char, hex) VALUES (?, ?, ?, ?, ?, ?)",
            listOf(d, runId, t, dir, "6e400002-b5a3-f393-e0a9-e50e24dcca9e", "01000000000000000000000000000001"),
        )
    }

    private fun db(): Db {
        val exec = JdbcSqlExec.appDatabase().also { opened += it }
        lateinit var db: Db
        val ring = SqlRingStore(exec, clock = { db.clock })
        db = Db(exec, ring)
        return db
    }

    /** Storm-like runs: aborted at once, only their `01` packet. */
    private fun Db.storm(d: Long, day: String, n: Int): List<Long> =
        (0 until n).map { i -> run(d, "${day}T17:%02d:%02d.%06dZ".format(i / 60 % 60, i % 60, 1000 + i), storm) }

    /** What must stay, one of each kind, on device [a] (stock, then 1.0) and [b] (stock only). */
    private class World(val a: Long, val b: Long, val kept: Set<Long>, val stormRuns: Set<Long>, val anchor: Long)

    private fun Db.world(): World {
        val a = ring.upsertDevice("AA:BB:CC:DD:E0:01", "R09", "R09", "RT09CR2_V3.0", stock)
        val b = ring.upsertDevice("AA:BB:CC:DD:E0:02", "R12", "R12", "RT11CR_V1.0", null)
        val kept = mutableSetOf<Long>()
        kept += run(a, "2026-12-06T16:48:06.380719Z", null, tx = 3, rx = 5) // a normal run that stored the stock string
        ring.recordDeviceInfo(a, "2026-12-06T16:48:08.086335Z", "dis_fw", stock, null)
        val stormRuns = mutableSetOf<Long>()
        stormRuns += storm(a, "2026-12-15", 40)
        // every kind of failed run that must stay
        kept += run(a, "2026-12-16T08:00:00Z", "${FirmwareEras.RUN_FW_PREFIX}$stock | aborted: RingError: The ring disconnected.")
        run(a, "2026-12-16T09:00:00Z", "aborted: RingError: The ring disconnected. (during: hr)").also { id ->
            exec.exec(
                "INSERT INTO samples (device_id, metric, start_utc, duration_s, value, local_offset_min, sync_run_id) VALUES (?, 'hr', '2026-12-16T07:00:00Z', 300, 61.0, 0, ?)",
                listOf(a, id),
            )
            kept += id
        }
        run(a, "2026-12-16T09:10:00Z", "aborted: RingError: The ring disconnected. (during: sleep)").also { id ->
            exec.exec(
                "INSERT INTO sleep_sessions (device_id, start_utc, end_utc, local_offset_min, sync_run_id) VALUES (?, '2026-12-15T23:00:00Z', '2026-12-16T06:00:00Z', 0, ?)",
                listOf(a, id),
            )
            kept += id
        }
        run(a, "2026-12-16T09:20:00Z", "aborted: RingError: The ring disconnected. (during: battery)").also { id ->
            exec.exec("INSERT INTO device_status (device_id, t_utc, source, percent, sync_run_id) VALUES (?, '2026-12-16T09:20:01Z', '03', 80, ?)", listOf(a, id))
            kept += id
        }
        run(a, "2026-12-16T09:30:00Z", "aborted: RingError: The ring disconnected. (during: workouts)").also { id ->
            exec.exec(
                "INSERT INTO workouts (device_id, start_raw, sport_type, start_utc, local_offset_min, tlv_hex, sync_run_id) VALUES (?, 1, 4, '2026-12-16T06:00:00Z', 0, '00', ?)",
                listOf(a, id),
            )
            kept += id
        }
        kept += run(a, "2026-12-16T09:40:00Z", "aborted: RingError: The ring disconnected. (during: hr)", tx = 2, rx = 1) // got an answer
        kept += run(a, "2026-12-16T09:50:00Z", "possibly incomplete: the app left the foreground during the sync") // not aborted
        kept += run(a, "2026-12-16T09:55:00Z", null, tx = 1) // a run with no note at all
        stormRuns += storm(a, "2026-12-17", 40)
        // The last run before the 1.0 string was stored is an empty failed one: FirmwareTimeline.build anchors S on it.
        val anchor = run(a, "2026-12-18T03:59:59.900000Z", storm)
        kept += anchor
        ring.recordDeviceInfo(a, "2026-12-19T05:05:53.378188Z", "dis_fw", v1, null)
        kept += run(a, "2026-12-19T19:01:30.878507Z", "${FirmwareEras.RUN_FW_PREFIX}$v1")
        kept += run(a, "2026-12-19T12:00:00Z", storm) // younger than 24 h
        // device b: no firmware string at all; its newest run (an empty failed one) stays
        stormRuns += storm(b, "2026-12-15", 10)
        kept += run(b, "2026-12-16T01:00:00Z", storm)
        return World(a, b, kept, stormRuns, anchor)
    }

    private fun Db.helperIndexes(): List<String> =
        exec.query("SELECT name FROM sqlite_master WHERE type = 'index' AND name LIKE 'prune_v1_%' ORDER BY name").map { it[0] as String }

    private suspend fun Db.prune(
        queue: StoreQueue = StoreQueue.Inline,
        mayRun: () -> Boolean = { true },
        waitForIdle: suspend () -> Boolean = { false },
        diskFreeBytes: () -> Long = { Long.MAX_VALUE },
        fileBytes: () -> Long = { 0L },
        log: (String) -> Unit = {},
        vacuumMinFreePagesBytes: Long = RunPrune.VACUUM_MIN_FREE_PAGES_BYTES,
        vacuumMaxLiveBytes: Long = RunPrune.VACUUM_MAX_LIVE_BYTES,
    ) = RunPrune.runOnce(
        ring, queue, nowUtc = { now }, mayRun = mayRun, waitForIdle = waitForIdle, diskFreeBytes = diskFreeBytes,
        fileBytes = fileBytes, log = log, vacuumMinFreePagesBytes = vacuumMinFreePagesBytes, vacuumMaxLiveBytes = vacuumMaxLiveBytes,
    )

    private fun Db.tableCounts(): Map<String, Long> =
        listOf("samples", "sleep_sessions", "device_status", "workouts", "device_info", "devices").associateWith { count(it) }

    @Test
    fun deletesOnlyTheEmptyFailedRunsAndKeepsTheTimeline() {
        val db = db()
        val w = db.world()
        val sigA = db.signature(w.a)
        val sigB = db.signature(w.b)
        assertTrue(sigA.contains("V1"), "device a has a 1.0 boundary: $sigA")
        val others = db.tableCounts()
        val anchors = RunPrune.anchors(db.ring)
        assertTrue(w.anchor in anchors)
        val b = RunPrune.batch(db.ring, now, anchors, size = 10_000)
        assertEquals(w.stormRuns.size, b.runs)
        assertEquals(w.stormRuns.size, b.rawPackets)
        assertEquals(w.kept, db.runIds())
        // every raw packet left belongs to a kept run (or none); the deleted runs' packets are gone
        assertTrue(db.rawRunIds().all { it == null || it in w.kept })
        assertEquals(others, db.tableCounts(), "health data, status, workouts and device_info untouched")
        assertEquals(sigA, db.signature(w.a))
        assertEquals(sigB, db.signature(w.b))
        // a second pass finds nothing
        assertEquals(0, RunPrune.batch(db.ring, now, RunPrune.anchors(db.ring), size = 10_000).runs)
        assertEquals(w.kept, db.runIds())
    }

    @Test
    fun theAnchorRuleIsNeededAndTheTimelineCheckRollsBack() {
        val db = db()
        val w = db.world()
        val sig = db.signature(w.a)
        val runs = db.runIds()
        // Without the anchor rule the empty failed run that anchors the 1.0 boundary would go and the boundary would
        // move: the in-transaction check sees it and rolls the whole batch back.
        val e = assertFailsWith<RunPrune.TimelineChanged> { RunPrune.batch(db.ring, now, anchors = emptySet(), size = 10_000) }
        assertTrue("rolled back" in e.message!!)
        assertEquals(runs, db.runIds(), "nothing deleted")
        assertEquals(sig, db.signature(w.a))
        // and the anchor really carries the boundary: deleting it by hand changes the signature
        db.exec.exec("DELETE FROM raw_packets WHERE sync_run_id = ?", listOf(w.anchor))
        db.exec.exec("DELETE FROM sync_runs WHERE id = ?", listOf(w.anchor))
        assertNotEquals(sig, db.signature(w.a))
    }

    @Test
    fun runOnceDeletesInBatchesSetsTheKeysAndThenNeverRunsAgain(): Unit = runBlocking {
        val db = db()
        val w = db.world()
        val sigA = db.signature(w.a)
        val logs = mutableListOf<String>()
        val o = RunPrune.runOnce(
            db.ring, StoreQueue.Inline, nowUtc = { now }, mayRun = { true }, waitForIdle = { false },
            diskFreeBytes = { Long.MAX_VALUE }, fileBytes = { 0L }, log = { logs += it }, batchSize = 7,
        )
        assertEquals("done", o.state)
        assertEquals(w.stormRuns.size, o.runs)
        assertEquals((w.stormRuns.size + 6) / 7, o.batches)
        assertEquals(w.kept, db.runIds())
        assertEquals(sigA, db.signature(w.a))
        assertNotNull(db.meta(RunPrune.META_KEY)).also { assertTrue("runs=${w.stormRuns.size}" in it) }
        assertNotNull(db.meta(RunPrune.META_VACUUM_KEY)).also { assertTrue(it.startsWith("skipped"), it) } // tiny file
        assertTrue(db.exec.query("SELECT name FROM sqlite_master WHERE name LIKE 'prune_v1_%'").isEmpty(), "helper indexes dropped")
        assertTrue(logs.any { it.startsWith("prune: batch 1 deleted 7 ") })
        // the gate: new empty failed runs after the one-time job stay
        val later = db.storm(w.a, "2026-12-10", 5)
        val again = RunPrune.runOnce(
            db.ring, StoreQueue.Inline, nowUtc = { now }, mayRun = { true }, waitForIdle = { false },
            diskFreeBytes = { Long.MAX_VALUE }, fileBytes = { 0L }, log = {},
        )
        assertEquals("already_done", again.state)
        assertTrue(db.runIds().containsAll(later))
    }

    @Test
    fun aFailedBatchLeavesNothingHalfDoneAndTheNextStartFinishes(): Unit = runBlocking {
        val db = db()
        val w = db.world()
        val runs = db.runIds()
        val rawCount = db.count("raw_packets")
        var deletes = 0
        // the first batch's DELETE FROM sync_runs fails, after its packets were deleted in the same transaction
        db.exec.beforeExec = { sql -> if (sql.startsWith("DELETE FROM sync_runs") && ++deletes == 1) error("disk I/O error (simulated)") }
        val o = RunPrune.runOnce(
            db.ring, StoreQueue.Inline, nowUtc = { now }, mayRun = { true }, waitForIdle = { false },
            diskFreeBytes = { Long.MAX_VALUE }, fileBytes = { 0L }, log = {}, batchSize = 10_000,
        )
        assertEquals("failed", o.state)
        assertEquals(runs, db.runIds(), "the batch was rolled back as a whole")
        assertEquals(emptyList(), db.helperIndexes(), "a failed prune drops its helper indexes")
        assertEquals(rawCount, db.count("raw_packets"))
        assertNull(db.meta(RunPrune.META_KEY))
        // the next start: no failure, everything done
        db.exec.beforeExec = {}
        val next = RunPrune.runOnce(
            db.ring, StoreQueue.Inline, nowUtc = { now }, mayRun = { true }, waitForIdle = { false },
            diskFreeBytes = { Long.MAX_VALUE }, fileBytes = { 0L }, log = {},
        )
        assertEquals("done", next.state)
        assertEquals(w.kept, db.runIds())
    }

    @Test
    fun aBatchCutBetweenChunksIsRolledBack() {
        // 1,200 runs = three 500-id chunks in one batch; the third chunk's packet delete fails
        val db = db()
        val d = db.ring.upsertDevice("AA:BB:CC:DD:E0:03", "R09", "R09", null, null)
        val ids = db.storm(d, "2026-12-15", 1_200)
        db.run(d, "2026-12-19T21:00:00Z", null)
        var n = 0
        db.exec.beforeExec = { sql -> if (sql.startsWith("DELETE FROM raw_packets") && ++n == 3) error("simulated") }
        assertFailsWith<IllegalStateException> { RunPrune.batch(db.ring, now, RunPrune.anchors(db.ring), size = 5_000) }
        assertTrue(db.runIds().containsAll(ids))
        assertEquals(1_201L, db.count("raw_packets"))
    }

    @Test
    fun itWaitsWhileTheRingIsBusyAndGivesUpForThisStart(): Unit = runBlocking {
        val db = db()
        val w = db.world()
        val runs = db.runIds()
        var waits = 0
        val o = RunPrune.runOnce(
            db.ring, StoreQueue.Inline, nowUtc = { now }, mayRun = { false }, waitForIdle = { ++waits < 3 },
            diskFreeBytes = { Long.MAX_VALUE }, fileBytes = { 0L }, log = {},
        )
        assertEquals("paused", o.state)
        assertEquals(3, waits)
        assertEquals(runs, db.runIds())
        assertNull(db.meta(RunPrune.META_KEY))
        // a sync that starts between two batches: the prune stops before the next one
        var allowed = 2 // the setup asks once, then the first batch
        val o2 = RunPrune.runOnce(
            db.ring, StoreQueue.Inline, nowUtc = { now }, mayRun = { allowed-- > 0 }, waitForIdle = { false },
            diskFreeBytes = { Long.MAX_VALUE }, fileBytes = { 0L }, log = {}, batchSize = 10,
        )
        assertEquals("paused", o2.state)
        assertEquals(10, o2.runs)
        assertEquals(runs.size - 10, db.runIds().size)
        assertTrue(db.runIds().containsAll(w.kept))
    }

    @Test
    fun vacuumWaitsForDiskSpaceThenRunsOnce(): Unit = runBlocking {
        val db = db()
        db.world()
        // enough free pages to be worth it: a pass with a zero threshold
        val o = RunPrune.runOnce(
            db.ring, StoreQueue.Inline, nowUtc = { now }, mayRun = { true }, waitForIdle = { false },
            diskFreeBytes = { 10L }, fileBytes = { 1_000L }, log = {}, vacuumMinFreePagesBytes = 0,
        )
        assertEquals("vacuum_waits", o.state)
        assertNotNull(db.meta(RunPrune.META_KEY))
        assertNull(db.meta(RunPrune.META_VACUUM_KEY))
        val runsAfterPrune = db.runIds()
        val o2 = RunPrune.runOnce(
            db.ring, StoreQueue.Inline, nowUtc = { now }, mayRun = { true }, waitForIdle = { false },
            diskFreeBytes = { Long.MAX_VALUE }, fileBytes = { 1_000L }, log = {}, vacuumMinFreePagesBytes = 0,
        )
        assertEquals("done", o2.state)
        assertEquals(0, o2.runs, "no second prune")
        assertEquals("done", o2.vacuum)
        assertEquals(runsAfterPrune, db.runIds())
        assertEquals(0L, (db.exec.query("PRAGMA freelist_count").first()[0] as Number).toLong())
        assertNotNull(db.meta(RunPrune.META_VACUUM_KEY)).also { assertTrue(it.startsWith("done"), it) }
    }

    @Test
    fun theWindowedCheckGivesExactlyTheFullTimeline() {
        val db = db()
        val w = db.world()
        fun full(d: Long) = FirmwareEras.timeline(db.ring, d).signature
        fun windowed(d: Long) = FirmwareEras.timeline(RunPrune.windowedHistory(db.ring, db.exec), d).signature
        for (d in listOf(w.a, w.b)) assertEquals(full(d), windowed(d))
        // with and without the helper index
        db.exec.exec(RunPrune.CREATE_HELPER_INDEX)
        assertEquals(full(w.a), windowed(w.a))
        // the anchor gone: both move, the same way
        val before = full(w.a)
        db.exec.exec("DELETE FROM raw_packets WHERE sync_run_id = ?", listOf(w.anchor))
        db.exec.exec("DELETE FROM sync_runs WHERE id = ?", listOf(w.anchor))
        assertNotEquals(before, full(w.a))
        assertEquals(full(w.a), windowed(w.a))
        // edge cases: an observation before any run; runs in the same whole second as an observation, before and after
        // it by a fraction; a 1.0 first string (UNKNOWN before it); a change back to stock
        val c = db.ring.upsertDevice("AA:BB:CC:DD:E0:04", "R09", "R09", null, null)
        db.ring.recordDeviceInfo(c, "2026-12-01T00:00:00.500000Z", "dis_fw", v1, null)
        db.run(c, "2026-12-02T10:00:00.900000Z", storm)
        db.ring.recordDeviceInfo(c, "2026-12-02T10:00:00.100000Z", "fw_93", "3.00.03_260929", null)
        db.run(c, "2026-12-02T10:00:00.050000Z", null)
        db.storm(c, "2026-12-03", 30)
        db.ring.recordDeviceInfo(c, "2026-12-03T17:00:10.000500Z", "fw_seen", v1, null)
        assertTrue(full(c).isNotEmpty())
        assertEquals(full(c), windowed(c))
        db.exec.exec(RunPrune.DROP_HELPER_INDEX)
        assertEquals(full(c), windowed(c))
    }

    @Test
    fun theCutoffIs24HoursAndOneSecond() {
        assertEquals("2026-12-18T21:59:59Z", RunPrune.cutoffUtc("2026-12-19T22:00:00.123456Z"))
    }

    // ---- v0.14 fixes

    @Test
    fun anAbortedNoteThatNotesTheFirmwareLaterInItsTextIsNeverACandidate() {
        // rule 1's "no dis_fw= anywhere in the note" (instr), not only at its start
        val db = db()
        val d = db.ring.upsertDevice("AA:BB:CC:DD:E0:05", "R09", "R09", null, null)
        val later = db.run(d, "2026-12-15T10:00:00Z", "aborted: RingError: The ring disconnected. (during: hr)${FirmwareEras.RUN_FW_SEPARATOR}${FirmwareEras.RUN_FW_PREFIX}$stock")
        val plain = db.run(d, "2026-12-15T10:05:00Z", "aborted: RingError: The ring disconnected. (during: hr)")
        db.run(d, "2026-12-19T21:00:00Z", null) // the newest run
        val picked = RunPrune.candidates(db.exec, RunPrune.cutoffUtc(now), 100).map { it.first }
        assertTrue(later !in picked, "a note with dis_fw= after the abort text: $picked")
        assertTrue(plain in picked)
    }

    @Test
    fun aFailedRunWithNoPacketAtAllIsDeleted() {
        // like a real ordinary failed sync that sent nothing
        val db = db()
        val d = db.ring.upsertDevice("AA:BB:CC:DD:E0:06", "R09", "R09", null, null)
        val empty = db.run(d, "2026-12-15T10:00:00Z", "aborted: RingError: The ring disconnected. (during: identity)", tx = 0)
        val newest = db.run(d, "2026-12-19T21:00:00Z", null)
        val b = RunPrune.batch(db.ring, now, RunPrune.anchors(db.ring))
        assertEquals(1, b.runs)
        assertEquals(0, b.rawPackets)
        assertEquals(setOf(newest), db.runIds())
        assertTrue(empty !in db.runIds())
    }

    @Test
    fun theSetupWaitsForAnIdleMomentToo(): Unit = runBlocking {
        // no helper index is made and no anchor is read while a sync, an action or a connect runs
        val db = db()
        db.world()
        var waits = 0
        val o = db.prune(mayRun = { false }, waitForIdle = { ++waits < 2 })
        assertEquals("paused", o.state)
        assertEquals(2, waits)
        assertEquals(emptyList(), db.helperIndexes(), "nothing was made")
    }

    @Test
    fun helperIndexesLeftByAKilledStartAreDroppedAtTheNextStart(): Unit = runBlocking {
        // the app was killed after the done key and before the drop (the v0.14 first cut's order)
        val db = db()
        val w = db.world()
        assertEquals("done", db.prune().state)
        RunPrune.HELPER_INDEXES.forEach { db.exec.exec(it.second) }
        assertEquals(5, db.helperIndexes().size)
        val logs = mutableListOf<String>()
        val o = db.prune(log = { logs += it })
        assertEquals("already_done", o.state)
        assertEquals(emptyList(), db.helperIndexes())
        assertTrue(logs.any { "dropped 5 helper indexes" in it }, logs.toString())
        assertEquals(w.kept, db.runIds())
        // and with none left, a start only reads: no DROP is run
        val statements = mutableListOf<String>()
        db.exec.beforeExec = { statements += it }
        assertEquals("already_done", db.prune().state)
        assertEquals(emptyList(), statements)
    }

    @Test
    fun theHelperIndexesAreDroppedBeforeTheDoneKeyIsWritten(): Unit = runBlocking {
        // when the drop fails, the key is not written, so the next start drops them and finishes
        val db = db()
        val w = db.world()
        db.exec.beforeExec = { sql -> if (sql.startsWith("DROP INDEX")) error("simulated kill at the drop") }
        val o = db.prune()
        assertEquals("failed", o.state)
        assertNull(db.meta(RunPrune.META_KEY))
        assertEquals(w.kept, db.runIds(), "the batches themselves were done")
        db.exec.beforeExec = {}
        val next = db.prune()
        assertEquals("done", next.state)
        assertEquals(0, next.runs)
        assertNotNull(db.meta(RunPrune.META_KEY))
        assertEquals(emptyList(), db.helperIndexes())
    }

    @Test
    fun vacuumIsSkippedWhenTheFileHasFullAutoVacuum(): Unit = runBlocking {
        // Android's default: the file shrinks at every commit, VACUUM frees nothing
        val exec = JdbcSqlExec.open().also { opened += it }
        exec.exec("PRAGMA auto_vacuum = FULL")
        Schema.create(exec)
        Schema.migrate(exec)
        assertEquals(1L, (exec.query("PRAGMA auto_vacuum").first()[0] as Number).toLong())
        lateinit var db: Db
        db = Db(exec, SqlRingStore(exec, clock = { db.clock }))
        db.world()
        var diskAsked = 0
        val o = db.prune(vacuumMinFreePagesBytes = 0, diskFreeBytes = { diskAsked++; 10L }, fileBytes = { 1_000L })
        assertEquals("done", o.state)
        assertEquals("skipped", o.vacuum)
        assertNotNull(db.meta(RunPrune.META_VACUUM_KEY)).also { assertTrue("auto_vacuum is FULL" in it, it) }
        assertEquals(0, diskAsked, "no disk check, no VACUUM")
    }

    @Test
    fun vacuumIsSkippedWhenItsCopyWouldNotFitInMemory(): Unit = runBlocking {
        // Android keeps VACUUM's temporary copy in memory; a big live database is not rewritten
        val db = db()
        db.world()
        val o = db.prune(vacuumMinFreePagesBytes = 0, fileBytes = { 500L * 1024 * 1024 }, vacuumMaxLiveBytes = 64L * 1024 * 1024)
        assertEquals("skipped", o.vacuum)
        assertNotNull(db.meta(RunPrune.META_VACUUM_KEY)).also { assertTrue("live data" in it, it) }
    }

    @Test
    fun everyStoreAndFileCallRunsOnTheStoreQueue(): Unit = runBlocking {
        // the sizes and the free space are read inside a store-queue call (never on the caller's
        // thread, the main thread in the app); and so is every SQL statement of the prune
        val db = db()
        db.world()
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "store-queue-test") }
        try {
            val queue = StoreQueue(pool.asCoroutineDispatcher(), this)
            val threads = mutableSetOf<String>()
            db.exec.beforeExec = { threads += Thread.currentThread().name.substringBefore(" @") }
            val o = db.prune(
                queue = queue,
                vacuumMinFreePagesBytes = 0,
                diskFreeBytes = { threads += Thread.currentThread().name.substringBefore(" @"); Long.MAX_VALUE },
                fileBytes = { threads += Thread.currentThread().name.substringBefore(" @"); 1_000L },
            )
            assertEquals("done", o.state)
            assertEquals("done", o.vacuum)
            assertEquals(setOf("store-queue-test"), threads)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun theControllerRunsThePruneThroughTheStoreQueueAndNeverDuringASync() {
        // the wiring in RingController.oneTimePrune
        val text = dev.ringlab.app.ui.SourceTree.file("app/src/main/kotlin/dev/ringlab/app/RingController.kt").readText().replace("\r", "")
        val i = text.indexOf("private suspend fun oneTimePrune()")
        assertTrue(i >= 0)
        val body = text.substring(i, text.indexOf("\n    }\n", i))
        assertTrue("queue = storeQueue," in body, body)
        assertTrue("mayRun = { !syncing && !busy && !connecting }," in body, body)
        assertTrue("store = sql," in body)
        assertTrue("val sql = storeQueue.call { store.ringSql() }" in body)
        // started once, after the store opened
        assertTrue("if (opened) scope.launch { oneTimePrune() }" in text)
        assertEquals(1, Regex("""oneTimePrune\(\)""").findAll(text).count() - 1, "one call besides the declaration")
    }
}
