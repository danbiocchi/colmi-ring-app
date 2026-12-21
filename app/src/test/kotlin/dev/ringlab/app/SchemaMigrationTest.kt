package dev.ringlab.app

import dev.ringlab.app.data.BaseSqlExec
import dev.ringlab.app.data.RawPacketRow
import dev.ringlab.app.data.RawPacketWriter
import dev.ringlab.app.data.RawSamplesTable
import dev.ringlab.app.data.Schema
import dev.ringlab.app.data.SqlExec
import dev.ringlab.app.data.SqlRingStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [SqlExec] over sqlite-jdbc, for the JVM storage tests. Integers come back as Long, like on Android. */
class JdbcSqlExec(val conn: Connection) : BaseSqlExec() {
    /** Called before every statement; a test can throw from it to simulate a crash. */
    var beforeExec: (String) -> Unit = {}

    override fun exec(sql: String, args: List<Any?>) {
        beforeExec(sql)
        conn.prepareStatement(sql).use { st ->
            for ((i, a) in args.withIndex()) st.setObject(i + 1, if (a is Int) a.toLong() else a)
            st.execute()
        }
    }

    override fun query(sql: String, args: List<Any?>): List<List<Any?>> = conn.prepareStatement(sql).use { st ->
        for ((i, a) in args.withIndex()) st.setObject(i + 1, if (a is Int) a.toLong() else a)
        st.executeQuery().use { rs ->
            val n = rs.metaData.columnCount
            val out = mutableListOf<List<Any?>>()
            while (rs.next()) {
                out.add(
                    List(n) { i ->
                        when (val v = rs.getObject(i + 1)) {
                            is Int -> v.toLong()
                            is Short -> v.toLong()
                            is Float -> v.toDouble()
                            else -> v
                        }
                    },
                )
            }
            out
        }
    }

    companion object {
        /** A connection like the app's: foreign keys on. */
        fun open(url: String = "jdbc:sqlite::memory:"): JdbcSqlExec {
            val conn = DriverManager.getConnection(url)
            conn.createStatement().use { it.execute("PRAGMA foreign_keys = ON") }
            return JdbcSqlExec(conn)
        }

        /** A new database exactly as the app creates it (onCreate + onOpen). */
        fun appDatabase(url: String = "jdbc:sqlite::memory:"): JdbcSqlExec {
            val exec = open(url)
            Schema.create(exec)
            Schema.migrate(exec) // creates raw_samples too
            return exec
        }
    }
}

private fun SqlExec.count(table: String): Long = (query("SELECT COUNT(*) FROM $table").first()[0] as Number).toLong()
private fun SqlExec.scalar(sql: String, vararg args: Any?): Any? = query(sql, args.toList()).firstOrNull()?.get(0)
private fun SqlExec.tables(): Set<String> = query("SELECT name FROM sqlite_master WHERE type = 'table'").map { it[0] as String }.toSet()

class SchemaMigrationTest {
    private val opened = mutableListOf<JdbcSqlExec>()

    private fun track(e: JdbcSqlExec) = e.also { opened.add(it) }

    @AfterEach
    fun closeAll() {
        opened.forEach { it.conn.close() }
    }

    private val newTables = listOf(
        "app_meta", "device_status", "device_info", "today_totals", "workouts", "workout_hr", "sport_sessions", "sport_ticks",
        "gesture_events", "sync_state",
    ) + Schema.SCIENCE_TABLES
    private val sharedTables = listOf(
        "schema_version", "devices", "sync_runs", "raw_packets", "samples", "sleep_sessions", "sleep_stages", "settings_log",
    )

    private fun assertMigrated(exec: SqlExec) {
        assertTrue(exec.tables().containsAll(newTables + sharedTables), "tables: ${exec.tables()}")
        for ((table, column, _) in Schema.COLUMNS) assertTrue(column in exec.columns(table), "$table.$column missing")
        assertEquals(listOf(listOf<Any?>(1L)), exec.query("SELECT version FROM schema_version"))
        assertEquals("3", exec.meta(Schema.META_EXT_SCHEMA))
        for (fix in Schema.FIXES) assertNotNull(exec.meta(fix), "fix $fix not recorded")
        val indexes = exec.query("SELECT name FROM sqlite_master WHERE type = 'index'").map { it[0] }
        assertTrue("sleep_wake" in indexes && "gesture_events_time" in indexes, "indexes: $indexes")
    }

    @Test
    fun `migrate twice on an empty database`() {
        val exec = track(JdbcSqlExec.open())
        Schema.create(exec)
        Schema.migrate(exec)
        assertMigrated(exec)
        val notes = Schema.FIXES.map { exec.meta(it) }
        Schema.migrate(exec)
        assertMigrated(exec)
        assertEquals(notes, Schema.FIXES.map { exec.meta(it) }, "the fixes must not run again")
        assertEquals(1L, exec.count("schema_version"))
    }

    /** A real database (made by the Python tool). Copied; the original is never opened for writing. */
    @Test
    fun `migrate a copy of the real database`(@TempDir dir: File) {
        val original = listOf("../../data/ringlab.sqlite", "../data/ringlab.sqlite").map { File(it) }.firstOrNull { it.isFile }
        assumeTrue(original != null, "data/ringlab.sqlite not present: skipped")
        val copy = File(dir, "ringlab.sqlite")
        original!!.copyTo(copy)
        val wal = File(original.path + "-wal")
        if (wal.isFile && wal.length() > 0) wal.copyTo(File(copy.path + "-wal"))
        val exec = track(JdbcSqlExec.open("jdbc:sqlite:${copy.absolutePath.replace('\\', '/')}"))

        val before = sharedTables.associateWith { exec.count(it) }
        val activity900 = exec.count("samples WHERE metric IN ('steps','calories','distance_m') AND duration_s = 900")
        val activity3600 = exec.count("samples WHERE metric IN ('steps','calories','distance_m') AND duration_s = 3600")
        val spo2Before = exec.query("SELECT metric, start_utc, value FROM samples WHERE metric LIKE 'spo2_%' ORDER BY 1, 2")
        val swapExpected = exec.count(
            "samples a JOIN samples b ON a.device_id = b.device_id AND a.start_utc = b.start_utc" +
                " WHERE a.metric = 'spo2_min' AND b.metric = 'spo2_max' AND a.value > b.value",
        )

        Schema.migrate(exec)
        assertMigrated(exec)

        assertEquals(before, sharedTables.associateWith { exec.count(it) }, "no row of a shared table may be added or deleted")
        assertEquals(0L, exec.count("samples WHERE metric IN ('steps','calories','distance_m') AND duration_s = 900"))
        assertEquals(activity900 + activity3600, exec.count("samples WHERE metric IN ('steps','calories','distance_m') AND duration_s = 3600"))
        assertEquals("rows=$activity900", exec.meta(Schema.FIX_ACTIVITY_3600))
        if (swapExpected == 0L) {
            assertEquals(spo2Before, exec.query("SELECT metric, start_utc, value FROM samples WHERE metric LIKE 'spo2_%' ORDER BY 1, 2"))
        }
        assertEquals(0L, exec.count("samples WHERE quality IS NULL"))
        assertEquals(0L, exec.count("samples WHERE provenance IS NULL OR grade IS NULL"), "every row re-tagged")
        assertEquals(0L, exec.count("sleep_sessions WHERE wake_date IS NULL OR kind IS NULL"))
        // Every sleep row's wake date is the local date of its end.
        for (row in exec.query("SELECT end_utc, COALESCE(end_offset_min, local_offset_min), wake_date FROM sleep_sessions")) {
            assertEquals(Schema.wakeDateOf(row[0] as String, (row[1] as Long).toInt()).toString(), row[2])
        }
        Schema.migrate(exec) // and again: nothing changes
        assertEquals(before, sharedTables.associateWith { exec.count(it) })
    }

    /** A database made by the app itself (SqliteStore's onCreate), with rows the old app could have written. */
    private fun seededAppDatabase(): JdbcSqlExec {
        val exec = track(JdbcSqlExec.open())
        Schema.create(exec)
        exec.exec(RawSamplesTable.CREATE)
        exec.exec(RawSamplesTable.CREATE_INDEX)
        exec.exec("INSERT INTO devices (id, address, first_seen_utc, last_seen_utc) VALUES (1, 'AA', 't', 't')")
        exec.exec("INSERT INTO sync_runs (id, device_id, started_utc) VALUES (1, 1, 't'), (2, 1, 't'), (3, 1, 't')")
        exec.exec("INSERT INTO raw_packets (device_id, sync_run_id, t_utc, dir, hex) VALUES (1, 1, 't', 'rx', '00')")
        exec.exec("INSERT INTO settings_log (device_id, t_utc, kind, enabled) VALUES (1, 't', 'hr', 1)")
        fun sample(metric: String, start: String, dur: Int, value: Double) = exec.exec(
            "INSERT INTO samples (device_id, metric, start_utc, duration_s, value, local_offset_min, sync_run_id)" +
                " VALUES (1, ?, ?, ?, ?, -300, 1)",
            listOf(metric, start, dur, value),
        )
        sample("steps", "2026-12-01T15:00:00Z", 900, 1200.0)
        sample("calories", "2026-12-01T15:00:00Z", 900, 50.0)
        sample("distance_m", "2026-12-01T15:00:00Z", 900, 800.0)
        sample("hr", "2026-12-01T15:00:00Z", 300, 45.0)
        sample("hr", "2026-12-01T15:05:00Z", 300, 62.0)
        sample("hrv", "2026-12-01T15:00:00Z", 1800, 40.0)
        // spo2: one hour stored the wrong way round, one right, one equal
        sample("spo2_min", "2026-12-01T10:00:00Z", 3600, 99.0)
        sample("spo2_max", "2026-12-01T10:00:00Z", 3600, 96.0)
        sample("spo2_min", "2026-12-01T11:00:00Z", 3600, 95.0)
        sample("spo2_max", "2026-12-01T11:00:00Z", 3600, 98.0)
        sample("spo2_min", "2026-12-01T12:00:00Z", 3600, 97.0)
        sample("spo2_max", "2026-12-01T12:00:00Z", 3600, 97.0)
        // Three partial copies of the night ending 2026-12-02 local (UTC-5) and one other night.
        fun sleep(id: Int, start: String, end: String, run: Int?, endOffset: Int?) {
            exec.exec(
                "INSERT INTO sleep_sessions (id, device_id, start_utc, end_utc, local_offset_min, end_offset_min, sync_run_id)" +
                    " VALUES (?, 1, ?, ?, -300, ?, ?)",
                listOf(id, start, end, endOffset, run),
            )
            exec.exec(
                "INSERT INTO sleep_stages (session_id, seq, stage, start_utc, minutes) VALUES (?, 0, 'light', ?, 30), (?, 1, 'deep', ?, 30)",
                listOf(id, start, id, start),
            )
        }
        sleep(1, "2026-12-02T04:00:00Z", "2026-12-02T09:00:00Z", 2, -300)
        sleep(2, "2026-12-02T04:30:00Z", "2026-12-02T10:00:00Z", null, -300)
        sleep(3, "2026-12-02T05:00:00Z", "2026-12-02T11:00:00Z", 2, null) // end_offset_min NULL (Python row)
        sleep(4, "2026-12-01T04:00:00Z", "2026-12-01T11:00:00Z", 1, -300)
        return exec
    }

    @Test
    fun `migrate the app's own database with seeded rows`() {
        val exec = seededAppDatabase()
        val before = sharedTables.associateWith { exec.count(it) }
        Schema.migrate(exec)
        assertMigrated(exec)
        assertEquals(before, sharedTables.associateWith { exec.count(it) }, "nothing deleted, nothing added")

        // activity 900 -> 3600, nothing else touched
        assertEquals(
            listOf(3600L, 3600L, 3600L),
            exec.query("SELECT duration_s FROM samples WHERE metric IN ('steps','calories','distance_m')").map { it[0] },
        )
        assertEquals(300L, exec.scalar("SELECT duration_s FROM samples WHERE metric = 'hr' LIMIT 1"))

        // spo2: swapped only where min > max
        fun spo2(start: String) = listOf("spo2_min", "spo2_max").map {
            exec.scalar("SELECT value FROM samples WHERE metric = ? AND start_utc = ?", it, start)
        }
        assertEquals(listOf<Any?>(96.0, 99.0), spo2("2026-12-01T10:00:00Z"))
        assertEquals(listOf<Any?>(95.0, 98.0), spo2("2026-12-01T11:00:00Z"))
        assertEquals(listOf<Any?>(97.0, 97.0), spo2("2026-12-01T12:00:00Z"))
        assertEquals("rows=1", exec.meta(Schema.FIX_SPO2_ORDER))

        // quality backfill
        fun quality(metric: String, start: String) = exec.query(
            "SELECT quality, quality_reason, source FROM samples WHERE metric = ? AND start_utc = ?", listOf(metric, start),
        ).single()
        assertEquals(listOf<Any?>("may_be_estimated", "fw rand 40-49 on failed awake reading", "15"), quality("hr", "2026-12-01T15:00:00Z"))
        assertEquals(listOf<Any?>("measured", null, "15"), quality("hr", "2026-12-01T15:05:00Z"))
        assertEquals("measured", quality("steps", "2026-12-01T15:00:00Z")[0])
        assertEquals("12|43", quality("steps", "2026-12-01T15:00:00Z")[2])
        assertEquals("estimate", quality("calories", "2026-12-01T15:00:00Z")[0])
        assertEquals("estimate", quality("spo2_min", "2026-12-01T10:00:00Z")[0])
        assertEquals("may_be_estimated", quality("hrv", "2026-12-01T15:00:00Z")[0])

        // sleep: wake dates filled, duplicates re-labelled, nothing deleted
        val sleep = exec.query("SELECT id, kind, wake_date, source FROM sleep_sessions ORDER BY id")
        assertEquals(
            listOf<List<Any?>>(
                listOf(1L, "superseded", "2026-12-02", "27"),
                listOf(2L, "superseded", "2026-12-02", "27"),
                listOf(3L, "main", "2026-12-02", "27"), // highest run id, tie -> highest id
                listOf(4L, "main", "2026-12-01", "27"),
            ),
            sleep,
        )
        assertEquals("rows=4 superseded=2", exec.meta(Schema.FIX_SLEEP_WAKE_DATE))
        assertEquals(8L, exec.count("sleep_stages"))
        assertEquals("synthetic_split", exec.scalar("SELECT stages_quality FROM sleep_sessions WHERE id = 3"))
    }

    @Test
    fun `an interrupted migration re-runs cleanly`() {
        val exec = seededAppDatabase()
        val before = sharedTables.associateWith { exec.count(it) }
        var updates = 0
        exec.beforeExec = { sql ->
            // Crash in the middle of fix_spo2_order: after its first UPDATE was made.
            if (sql.startsWith("UPDATE samples SET value") && ++updates == 2) throw IllegalStateException("simulated crash")
        }
        assertFailsWith<IllegalStateException> { Schema.migrate(exec) }
        assertNotNull(exec.meta(Schema.FIX_ACTIVITY_3600), "the first fix had committed")
        assertNull(exec.meta(Schema.FIX_SPO2_ORDER), "the interrupted fix is not recorded")
        assertEquals(99.0, exec.scalar("SELECT value FROM samples WHERE metric = 'spo2_min' AND start_utc = '2026-12-01T10:00:00Z'"),
            "the half-done fix was rolled back")

        exec.beforeExec = {}
        Schema.migrate(exec)
        assertMigrated(exec)
        assertEquals(96.0, exec.scalar("SELECT value FROM samples WHERE metric = 'spo2_min' AND start_utc = '2026-12-01T10:00:00Z'"))
        assertEquals(99.0, exec.scalar("SELECT value FROM samples WHERE metric = 'spo2_max' AND start_utc = '2026-12-01T10:00:00Z'"))
        assertEquals(3L, exec.count("samples WHERE duration_s = 3600 AND metric IN ('steps','calories','distance_m')"))
        assertEquals(before, sharedTables.associateWith { exec.count(it) })
    }

    @Test
    fun `the new columns are nullable or defaulted, so old inserts still work`() {
        val exec = track(JdbcSqlExec.appDatabase())
        exec.exec("INSERT INTO devices (id, address, first_seen_utc, last_seen_utc) VALUES (1, 'AA', 't', 't')")
        // What the Python tool inserts (explicit column lists, no new columns).
        exec.exec(
            "INSERT INTO samples (device_id, metric, start_utc, duration_s, value, local_offset_min) VALUES (1, 'hr', 'x', 300, 60, 0)",
        )
        exec.exec(
            "INSERT INTO sleep_sessions (device_id, start_utc, end_utc, local_offset_min, end_offset_min) VALUES (1, 'a', 'b', 0, 0)",
        )
        exec.exec("INSERT INTO settings_log (device_id, t_utc, kind) VALUES (1, 't', 'hr')")
        assertEquals(listOf<Any?>("main", "synthetic_split"), exec.query("SELECT kind, stages_quality FROM sleep_sessions").single())
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RawPacketWriterTest {
    private fun row(i: Int) = RawPacketRow(1, null, "t$i", "rx", null, "%02x".format(i))

    @Test
    fun `order is kept and nothing is written before 500 ms`() = runTest {
        val written = mutableListOf<List<RawPacketRow>>()
        val writer = RawPacketWriter(this, { written.add(it) })
        for (i in 0 until 5) writer.add(row(i))
        advanceTimeBy(499)
        runCurrent()
        assertTrue(written.isEmpty())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf((0 until 5).map(::row)), written)
        assertEquals(0, writer.pending)
    }

    @Test
    fun `a flush at 100 rows`() = runTest {
        val written = mutableListOf<List<RawPacketRow>>()
        val writer = RawPacketWriter(this, { written.add(it) })
        for (i in 0 until 99) writer.add(row(i))
        runCurrent()
        assertTrue(written.isEmpty())
        writer.add(row(99))
        runCurrent()
        assertEquals(1, written.size)
        assertEquals((0 until 100).map(::row), written[0])
        // the 500 ms timer of that batch was cancelled: nothing more is written
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(1, written.size)
    }

    @Test
    fun `flush writes at once and keeps the order across batches`() = runTest {
        val written = mutableListOf<RawPacketRow>()
        val writer = RawPacketWriter(this, { written.addAll(it) })
        for (i in 0 until 3) writer.add(row(i))
        assertEquals(3, writer.flush())
        for (i in 3 until 6) writer.add(row(i))
        advanceTimeBy(600)
        runCurrent()
        assertEquals((0 until 6).map(::row), written)
        assertEquals(0, writer.flush())
    }

    @Test
    fun `a failed background write is counted, a failed flush throws`() = runTest {
        var fail = true
        val writer = RawPacketWriter(this, { if (fail) error("disk full") })
        writer.add(row(0))
        advanceTimeBy(600)
        runCurrent()
        assertEquals(1, writer.failedRows)
        writer.add(row(1))
        assertFailsWith<IllegalStateException> { writer.flush() }
        fail = false
        writer.add(row(2))
        assertEquals(1, writer.flush())
    }

    @Test
    fun `the store buffers addRaw and flushes on finishSync, keeping arrival times`() {
        val scope = TestScope(StandardTestDispatcher())
        val exec = JdbcSqlExec.appDatabase()
        var tick = 0
        val store = SqlRingStore(exec, scope, clock = { "2026-12-04T10:00:%02d.000000Z".format(tick++) })
        val device = store.upsertDevice("AA", null, null, null, null)
        val run = store.startSync(device, -300)
        for (i in 0 until 10) store.addRaw(device, run, if (i % 2 == 0) "tx" else "rx", null, byteArrayOf(i.toByte()))
        assertEquals(0L, exec.count("raw_packets"))
        assertEquals(10, store.rawPending)
        store.finishSync(run, null)
        assertEquals(10L, exec.count("raw_packets"))
        val rows = exec.query("SELECT dir, hex, t_utc FROM raw_packets ORDER BY id")
        assertEquals((0 until 10).map { "%02x".format(it) }, rows.map { it[1] })
        assertEquals((0 until 10).map { if (it % 2 == 0) "tx" else "rx" }, rows.map { it[0] })
        // stamped when added (ticks 2..11, after upsertDevice and startSync), not when written
        assertEquals("2026-12-04T10:00:02.000000Z", rows.first()[2])
        assertEquals("2026-12-04T10:00:11.000000Z", rows.last()[2])
        assertNotNull(exec.scalar("SELECT finished_utc FROM sync_runs WHERE id = ?", run))
        exec.conn.close()
    }

    @Test
    fun `the store writes raw packets in the background after 500 ms`() {
        val scope = TestScope(StandardTestDispatcher())
        val exec = JdbcSqlExec.appDatabase()
        val store = SqlRingStore(exec, scope)
        val device = store.upsertDevice("AA", null, null, null, null)
        store.addRaw(device, null, "rx", "6e40", byteArrayOf(1, 2))
        scope.testScheduler.advanceTimeBy(499)
        scope.testScheduler.runCurrent()
        assertEquals(0L, exec.count("raw_packets"))
        scope.testScheduler.advanceTimeBy(2)
        scope.testScheduler.runCurrent()
        assertEquals(1L, exec.count("raw_packets"))
        assertFailsWith<IllegalArgumentException> { store.addRaw(device, null, "up", null, byteArrayOf()) }
        exec.conn.close()
    }
}
