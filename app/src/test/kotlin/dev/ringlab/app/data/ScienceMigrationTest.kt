package dev.ringlab.app.data

import dev.ringlab.app.JdbcSqlExec
import dev.ringlab.core.Quality
import dev.ringlab.core.QualityFlag
import dev.ringlab.core.Sample
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.ScienceTags
import dev.ringlab.core.science.ValueTag
import kotlinx.datetime.LocalDateTime
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.File
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Counts what each query returns from `samples`, to prove the re-tagging never loads the table. */
class CountingSqlExec(private val inner: JdbcSqlExec) : BaseSqlExec() {
    var maxSampleRows = 0
    var sampleQueries = 0

    override fun exec(sql: String, args: List<Any?>) = inner.exec(sql, args)

    override fun query(sql: String, args: List<Any?>): List<List<Any?>> {
        val rows = inner.query(sql, args)
        if (Regex("FROM\\s+samples\\b").containsMatchIn(sql)) {
            sampleQueries++
            maxSampleRows = maxOf(maxSampleRows, rows.size)
        }
        return rows
    }
}

/** Counts transactions and sample UPDATEs, to prove tag writes are batched and unchanged tags are not written. */
class TxCountingSqlExec(private val inner: JdbcSqlExec) : BaseSqlExec() {
    var begins = 0
    var sampleUpdates = 0

    override fun exec(sql: String, args: List<Any?>) {
        if (sql.trim() == "BEGIN") begins++
        if (sql.startsWith("UPDATE samples")) sampleUpdates++
        inner.exec(sql, args)
    }

    override fun query(sql: String, args: List<Any?>): List<List<Any?>> = inner.query(sql, args)
}

private fun SqlExec.count(table: String): Long = (query("SELECT COUNT(*) FROM $table").first()[0] as Number).toLong()
private fun SqlExec.scalar(sql: String, vararg args: Any?): Any? = query(sql, args.toList()).firstOrNull()?.get(0)
private fun SqlExec.tables(): Set<String> = query("SELECT name FROM sqlite_master WHERE type = 'table'").map { it[0] as String }.toSet()

/** Schema v3 and the one-time re-tagging fix. */
class ScienceMigrationTest {
    private val opened = mutableListOf<JdbcSqlExec>()
    private fun track(e: JdbcSqlExec) = e.also { opened.add(it) }

    @AfterEach
    fun closeAll() = opened.forEach { it.conn.close() }

    private val shared = listOf(
        "schema_version", "devices", "sync_runs", "raw_packets", "samples", "sleep_sessions", "sleep_stages", "settings_log",
    )
    private val v05Tables = shared + listOf(
        "app_meta", "device_status", "device_info", "today_totals", "workouts", "workout_hr", "sport_sessions", "sport_ticks",
        "gesture_events", "sync_state", "raw_samples",
    )
    private val newColumns = setOf("samples.provenance", "samples.prov_reason", "samples.grade", "samples.prov_algo", "sleep_sessions.provenance")
    private val v05Fixes = listOf(Schema.FIX_ACTIVITY_3600, Schema.FIX_SPO2_ORDER, Schema.FIX_QUALITY_BACKFILL, Schema.FIX_SLEEP_WAKE_DATE)

    /** Every metric any version of the app or the Python tool has written, with a typical and an edge value. */
    private val metricValues: List<Pair<String, Double>> = listOf(
        "hr" to 62.0, "hr" to 45.0, "hr" to 97.0, "hr" to 25.0, "heart_rate" to 70.0, "hr_live" to 68.0, "hr_live" to 250.0,
        "hrv" to 40.0, "hrv_spot" to 35.0, "stress" to 30.0, "stress_spot" to 20.0, "spo2" to 97.0, "spo2_min" to 95.0,
        "spo2_max" to 98.0, "spo2_spot" to 96.0, "skin_temp_c" to 36.1, "skin_temp_c" to 34.5, "skin_temp_c" to 35.4,
        "temperature" to 36.6, "skin_temp_est_c" to 28.0, "skin_temp_est_c" to 33.2, "skin_temp_spot_c" to 33.0,
        "steps" to 1200.0, "calories" to 50.0, "distance_m" to 800.0, "distance" to 0.8, "movement" to 3.0,
        "active_min" to 10.0, "mystery_metric" to 1.0,
    )

    /** The v0.5 DDL: today's statements without anything the science schema added. */
    private fun v05Schema(exec: SqlExec) {
        Schema.create(exec)
        exec.exec(RawSamplesTable.CREATE)
        exec.exec(RawSamplesTable.CREATE_INDEX)
        val science = Schema.SCIENCE_TABLES.map { "CREATE TABLE IF NOT EXISTS $it " }
        for (sql in Schema.TABLES) if (science.none { sql.startsWith(it) }) exec.exec(sql)
        for ((table, column, def) in Schema.COLUMNS) {
            if ("$table.$column" in newColumns) continue
            if (column !in exec.columns(table)) exec.exec("ALTER TABLE $table ADD COLUMN $column $def")
        }
        for (sql in Schema.INDEXES) if (Schema.SCIENCE_TABLES.none { " ON $it(" in sql } && "provenance" !in sql) exec.exec(sql)
        for (fix in v05Fixes) exec.setMeta(fix, "rows=0")
        exec.setMeta(Schema.META_EXT_SCHEMA, "2")
    }

    /** A database exactly as app v0.5 left it, with rows of every metric (quality filled, as v0.5 wrote it). */
    private fun v05Database(): JdbcSqlExec {
        val exec = track(JdbcSqlExec.open())
        v05Schema(exec)
        assertTrue("provenance" !in exec.columns("samples"))
        exec.exec("INSERT INTO devices (id, address, first_seen_utc, last_seen_utc) VALUES (1, 'AA', 't', 't')")
        exec.exec("INSERT INTO sync_runs (id, device_id, started_utc) VALUES (1, 1, 't')")
        exec.exec("INSERT INTO raw_packets (device_id, sync_run_id, t_utc, dir, hex) VALUES (1, 1, 't', 'rx', '00')")
        exec.exec("INSERT INTO settings_log (device_id, t_utc, kind, enabled) VALUES (1, 't', 'hr', 1)")
        exec.exec("INSERT INTO device_info (device_id, t_utc, kind, value) VALUES (1, 't', 'dis_fw', 'RY02_3.00.06')")
        for ((i, mv) in metricValues.withIndex()) {
            exec.exec(
                "INSERT INTO samples (device_id, metric, start_utc, duration_s, value, local_offset_min, sync_run_id, quality, quality_reason, source)" +
                    " VALUES (1, ?, ?, 300, ?, -300, 1, 'measured', NULL, 'x')",
                listOf(mv.first, "2026-12-01T%02d:%02d:00Z".format(i / 60, i % 60), mv.second),
            )
        }
        // A frozen live run, marked by v0.5's LiveSession after saving.
        exec.exec(
            "INSERT INTO samples (device_id, metric, start_utc, duration_s, value, local_offset_min, quality, quality_reason)" +
                " VALUES (1, 'hr_live', '2026-12-01T20:00:00Z', 1, 72, -300, 'may_be_estimated', 'frozen during spo2')",
        )
        exec.exec(
            "INSERT INTO sleep_sessions (id, device_id, start_utc, end_utc, local_offset_min, end_offset_min, kind, wake_date, source)" +
                " VALUES (1, 1, '2026-12-01T04:00:00Z', '2026-12-01T11:00:00Z', -300, -300, 'main', '2026-12-01', '27')," +
                " (2, 1, '2026-12-01T19:00:00Z', '2026-12-01T19:40:00Z', -300, -300, 'nap', '2026-12-01', '3e')",
        )
        exec.exec("INSERT INTO sleep_stages (session_id, seq, stage, start_utc, minutes) VALUES (1, 0, 'light', '2026-12-01T04:00:00Z', 420)")
        return exec
    }

    /** Row counts of every v0.5 table except app_meta, which gains the fix's own key. */
    private fun counts(exec: SqlExec) = (v05Tables - "app_meta").associateWith { exec.count(it) }

    private fun untouched(exec: SqlExec) = exec.query(
        "SELECT device_id, metric, start_utc, duration_s, value, local_offset_min, sync_run_id, quality, quality_reason, source" +
            " FROM samples ORDER BY device_id, metric, start_utc",
    )

    private fun expectedTag(metric: String, value: Double, quality: String?): ValueTag =
        if (metric == "hr_live" && quality == "may_be_estimated") ScienceTags.FROZEN else ScienceTags.initial(metric, value)

    private fun assertTagged(exec: SqlExec) {
        val rows = exec.query("SELECT metric, value, quality, provenance, grade, prov_reason, prov_algo FROM samples")
        assertTrue(rows.isNotEmpty())
        for (r in rows) {
            val tag = expectedTag(r[0] as String, (r[1] as Number).toDouble(), r[2] as String?)
            assertEquals(listOf<Any?>(tag.provenance.key, tag.grade.key, tag.reason), r.subList(3, 6), "row $r")
            assertNull(r[6], "the migration never claims the contextual screen looked")
        }
    }

    private fun assertScienceSchema(exec: SqlExec) {
        assertTrue(exec.tables().containsAll(Schema.SCIENCE_TABLES), "tables: ${exec.tables()}")
        for (t in Schema.SCIENCE_TABLES) assertEquals(0L, exec.count(t), "$t must start empty")
        for (c in newColumns) assertTrue(c.substringAfter('.') in exec.columns(c.substringBefore('.')), "$c missing")
        assertEquals("3", exec.meta(Schema.META_EXT_SCHEMA))
        assertEquals(listOf(listOf<Any?>(1L)), exec.query("SELECT version FROM schema_version"))
        val indexes = exec.query("SELECT name FROM sqlite_master WHERE type = 'index'").map { it[0] }
        assertTrue(indexes.containsAll(listOf("nightly_metric_day", "imports_metric_day", "tags_day")), "indexes: $indexes")
    }

    @Test
    fun `a v05 database migrates to ext 3, re-tags every row and deletes nothing, twice`() {
        val exec = v05Database()
        val before = counts(exec)
        val data = untouched(exec)
        val stages = exec.query("SELECT * FROM sleep_stages")

        Schema.migrate(exec)
        assertScienceSchema(exec)
        assertEquals(before, counts(exec), "no row added or deleted")
        assertEquals(data, untouched(exec), "value, quality, source unchanged")
        assertEquals(stages, exec.query("SELECT * FROM sleep_stages"))
        assertTagged(exec)
        assertEquals("rows=${metricValues.size + 1}", exec.meta(Schema.FIX_PROVENANCE_V1))
        assertEquals(ScienceTags.FROZEN.provenance.key, exec.scalar("SELECT provenance FROM samples WHERE start_utc = '2026-12-01T20:00:00Z'"))
        assertEquals("X", exec.scalar("SELECT grade FROM samples WHERE start_utc = '2026-12-01T20:00:00Z'"))
        assertEquals(0L, exec.count("samples WHERE provenance IS NULL OR grade IS NULL"))
        assertEquals(listOf("ring_reported_unverified", "ring_reported_unverified"), exec.query("SELECT provenance FROM sleep_sessions").map { it[0] })
        // the old fixes did not run again
        for (fix in v05Fixes) assertEquals("rows=0", exec.meta(fix))

        val all = exec.query("SELECT * FROM samples ORDER BY rowid")
        val notes = Schema.FIXES.map { exec.meta(it) }
        Schema.migrate(exec)
        assertEquals(before, counts(exec))
        assertEquals(all, exec.query("SELECT * FROM samples ORDER BY rowid"), "a second migrate changes nothing")
        assertEquals(notes, Schema.FIXES.map { exec.meta(it) })
    }

    @Test
    fun `a Python-made database without quality columns migrates`() {
        val exec = track(JdbcSqlExec.open())
        Schema.create(exec) // what store.py makes: the shared tables and the schema_version row only
        assertTrue("quality" !in exec.columns("samples"))
        exec.exec("INSERT INTO devices (id, address, first_seen_utc, last_seen_utc) VALUES (1, 'AA', 't', 't')")
        for ((i, mv) in metricValues.withIndex()) {
            exec.exec(
                "INSERT INTO samples (device_id, metric, start_utc, duration_s, value, local_offset_min) VALUES (1, ?, ?, 300, ?, 0)",
                listOf(mv.first, "2026-12-01T%02d:%02d:00Z".format(i / 60, i % 60), mv.second),
            )
        }
        exec.exec("INSERT INTO sleep_sessions (device_id, start_utc, end_utc, local_offset_min) VALUES (1, '2026-12-01T00:00:00Z', '2026-12-01T07:00:00Z', 0)")
        val before = shared.associateWith { exec.count(it) }
        val values = exec.query("SELECT metric, start_utc, value FROM samples ORDER BY metric, start_utc")

        Schema.migrate(exec)
        assertScienceSchema(exec)
        assertEquals(before, shared.associateWith { exec.count(it) })
        assertEquals(values, exec.query("SELECT metric, start_utc, value FROM samples ORDER BY metric, start_utc"))
        assertTagged(exec)
        assertEquals("ring_reported_unverified", exec.scalar("SELECT provenance FROM sleep_sessions"))
        Schema.migrate(exec)
        assertEquals(before, shared.associateWith { exec.count(it) })
    }

    /** 12,000 hr_live rows and 6,000 hr rows (plus set-based metrics): the value-dependent rows go through pages of 5,000. */
    private fun bigV05Database(): JdbcSqlExec {
        val exec = track(JdbcSqlExec.open())
        v05Schema(exec)
        exec.exec("INSERT INTO devices (id, address, first_seen_utc, last_seen_utc) VALUES (1, 'AA', 't', 't')")
        exec.exec("BEGIN")
        val base = java.time.LocalDateTime.of(2026, 11, 1, 0, 0)
        val insert = "INSERT INTO samples (device_id, metric, start_utc, duration_s, value, local_offset_min, quality) VALUES (1, ?, ?, ?, ?, 0, ?)"
        for (i in 0 until 12_000) {
            val frozen = i in 100 until 110
            exec.exec(insert, listOf("hr_live", UtcTime.format(base.plusSeconds(i.toLong())), 1, if (i % 500 == 0) 250.0 else 60.0 + i % 30, if (frozen) "may_be_estimated" else "measured"))
        }
        for (i in 0 until 6_000) {
            exec.exec(insert, listOf("hr", UtcTime.format(base.plusMinutes(5L * i)), 300, 40.0 + i % 70, "measured"))
        }
        for (i in 0 until 7_000) {
            exec.exec(insert, listOf("hrv", UtcTime.format(base.plusMinutes(30L * i)), 1800, 40.0, "may_be_estimated"))
        }
        exec.exec("COMMIT")
        return exec
    }

    @Test
    fun `big tables migrate through the paged path, never more than PAGE rows per query`() {
        val raw = bigV05Database()
        val counting = CountingSqlExec(raw)
        val before = counts(raw)
        Schema.migrate(counting)
        assertTrue(counting.maxSampleRows <= Schema.PAGE, "a query returned ${counting.maxSampleRows} sample rows")
        assertTrue(counting.sampleQueries >= 4, "18,000 value-dependent rows need at least four pages")
        assertEquals(before, counts(raw))
        assertEquals("rows=25000", raw.meta(Schema.FIX_PROVENANCE_V1))
        assertEquals(0L, raw.count("samples WHERE provenance IS NULL"))
        fun reasonCount(reason: String) = raw.scalar(
            "SELECT COUNT(*) FROM samples WHERE metric = 'hr_live' AND provenance = 'likely_substituted' AND prov_reason = ?", reason,
        )
        assertEquals(10L, reasonCount(ScienceTags.R_FROZEN))
        assertEquals(24L, reasonCount(ScienceTags.R_IMPLAUSIBLE))
        assertEquals(7000L, raw.count("samples WHERE metric = 'hrv' AND provenance = 'vendor_synthetic' AND grade = 'X'"))
        assertTagged(raw)
        // hr in the fallback bands 40-49 and 95-104 is X, the rest B
        val bands = raw.count("samples WHERE metric = 'hr' AND ((value >= 40 AND value <= 49) OR (value >= 95 AND value <= 104))")
        assertEquals(bands, raw.count("samples WHERE metric = 'hr' AND grade = 'X'"))
        assertEquals(6000L - bands, raw.count("samples WHERE metric = 'hr' AND grade = 'B'"))
    }

    @Test
    fun `a failure in the middle of the fix rolls back and the next open completes it`() {
        val exec = bigV05Database()
        val before = counts(exec)
        val data = untouched(exec)
        var updates = 0
        exec.beforeExec = { sql ->
            // In the second page of the paged path: after many rows were already tagged in this transaction.
            if (sql.startsWith("UPDATE samples SET provenance") && sql.contains("rowid = ?") && ++updates == 7000) {
                throw IllegalStateException("simulated crash")
            }
        }
        assertFailsWith<IllegalStateException> { Schema.migrate(exec) }
        assertNull(exec.meta(Schema.FIX_PROVENANCE_V1), "the interrupted fix is not recorded")
        assertEquals(0L, exec.count("samples WHERE provenance IS NOT NULL"), "the half-done fix was rolled back")
        assertEquals("2", exec.meta(Schema.META_EXT_SCHEMA), "ext 3 is set only once every fix has run")

        exec.beforeExec = {}
        Schema.migrate(exec)
        assertScienceSchema(exec)
        assertEquals(before, counts(exec))
        assertEquals(data, untouched(exec))
        assertEquals("rows=25000", exec.meta(Schema.FIX_PROVENANCE_V1))
        assertEquals(0L, exec.count("samples WHERE provenance IS NULL"))
    }

    @Test
    fun `a custom tag provider is used for every row, set-based metrics with value 0`() {
        val exec = v05Database()
        val seen = mutableListOf<Pair<String, Double>>()
        Schema.migrate(exec, tagOf = { m, v -> seen += m to v; ValueTag(Provenance.RING_REPORTED, Grade.A, "custom") })
        assertEquals(0L, exec.count("samples WHERE grade <> 'A' AND NOT (metric = 'hr_live' AND quality = 'may_be_estimated')"))
        assertTrue(("steps" to 0.0) in seen && ("hr" to 62.0) in seen)
        assertTrue(seen.none { it.first == "steps" && it.second != 0.0 })
    }

    // ------------------------------------------------------------- store writes

    private val utc = ZoneOffset.UTC
    private fun t(text: String) = LocalDateTime.parse(text)

    @Test
    fun `addSamples writes provenance on insert and resets prov_algo on update`() {
        val exec = track(JdbcSqlExec.appDatabase())
        val ring = SqlRingStore(exec)
        val d = ring.upsertDevice("AA", null, null, null, null)
        ring.addSamples(d, null, listOf(Sample("hr", t("2026-12-01T10:00"), 300, 45.0), Sample("hrv", t("2026-12-01T10:00"), 1800, 40.0)), utc)
        fun row(metric: String) = exec.query(
            "SELECT provenance, grade, prov_reason, prov_algo, quality FROM samples WHERE metric = ?", listOf(metric),
        ).single()
        assertEquals(listOf<Any?>("likely_substituted", "X", ScienceTags.R_HR_BAND, null), row("hr").subList(0, 4))
        assertEquals(listOf<Any?>("vendor_synthetic", "X", ScienceTags.R_SYNTHETIC, null), row("hrv").subList(0, 4))
        assertEquals("may_be_estimated", row("hr")[4], "quality is still written as before")

        val science = SqlScienceStore(ring)
        science.setTags(d, "hr", listOf("2026-12-01T10:00:00Z" to ValueTag(Provenance.RING_REPORTED, Grade.B, "corroborated")), "vs1")
        assertEquals(listOf<Any?>("ring_reported_unverified", "B", "corroborated", "vs1"), row("hr").subList(0, 4))
        // the same value again: unchanged, the screen's verdict stays
        ring.addSamples(d, null, listOf(Sample("hr", t("2026-12-01T10:00"), 300, 45.0)), utc)
        assertEquals("vs1", row("hr")[3])
        // a new value: re-tagged from the value, the screen looks again
        ring.addSamples(d, null, listOf(Sample("hr", t("2026-12-01T10:00"), 300, 66.0)), utc)
        assertEquals(listOf<Any?>("ring_reported_unverified", "B", null, null), row("hr").subList(0, 4))
    }

    @Test
    fun `addSleep tags new vendor sleep rows at write time`() {
        val exec = track(JdbcSqlExec.appDatabase())
        val ring = SqlRingStore(exec)
        val d = ring.upsertDevice("AA", null, null, null, null)
        val stages = listOf(dev.ringlab.core.SleepStage("light", t("2026-12-01T23:00"), 240), dev.ringlab.core.SleepStage("deep", t("2026-12-02T03:00"), 240))
        ring.addSleep(d, null, listOf(dev.ringlab.core.SleepSession(t("2026-12-01T23:00"), t("2026-12-02T07:00"), stages, "main")), utc)
        assertEquals(listOf<Any?>("ring_reported_unverified"), exec.query("SELECT provenance FROM sleep_sessions", emptyList()).map { it[0] })
    }

    @Test
    fun `markQuality writes FROZEN for hr_live only`() {
        val exec = track(JdbcSqlExec.appDatabase())
        val ring = SqlRingStore(exec)
        val d = ring.upsertDevice("AA", null, null, null, null)
        ring.addSamples(d, null, listOf(Sample("hr_live", t("2026-12-01T10:00:01"), 1, 70.0), Sample("hr_live", t("2026-12-01T10:00:02"), 1, 70.0)), utc)
        ring.addSamples(d, null, listOf(Sample("hr", t("2026-12-01T10:00"), 300, 70.0)), utc)
        val flag = QualityFlag(Quality.MAY_BE_ESTIMATED, "frozen")
        assertEquals(1, ring.markQuality(d, "hr_live", listOf(t("2026-12-01T10:00:02"), t("2026-12-01T11:00")), utc, flag))
        ring.markQuality(d, "hr", listOf(t("2026-12-01T10:00")), utc, flag)
        ring.markQuality(d, "hr_live", listOf(t("2026-12-01T10:00:01")), utc, QualityFlag(Quality.MEASURED, null))
        val rows = exec.query("SELECT metric, start_utc, quality, provenance, grade, prov_reason FROM samples ORDER BY metric, start_utc")
        assertEquals(
            listOf<List<Any?>>(
                listOf("hr", "2026-12-01T10:00:00Z", "may_be_estimated", "ring_reported_unverified", "B", null),
                listOf("hr_live", "2026-12-01T10:00:01Z", "measured", "ring_reported_unverified", "B", null),
                listOf("hr_live", "2026-12-01T10:00:02Z", "may_be_estimated", "likely_substituted", "X", ScienceTags.R_FROZEN),
            ),
            rows,
        )
    }

    @Test
    fun `an hr_live flag for any reason other than frozen is not tagged as frozen`() {
        // The frozen exception is tied to the frozen reason, in markQuality and in the provenance fix.
        val exec = track(JdbcSqlExec.appDatabase())
        val ring = SqlRingStore(exec)
        val d = ring.upsertDevice("AA", null, null, null, null)
        ring.addSamples(d, null, listOf(Sample("hr_live", t("2026-12-01T10:00:01"), 1, 70.0)), utc)
        ring.markQuality(d, "hr_live", listOf(t("2026-12-01T10:00:01")), utc, QualityFlag(Quality.MAY_BE_ESTIMATED, "out of range"))
        assertEquals(listOf<Any?>("ring_reported_unverified", null),
            exec.query("SELECT provenance, prov_reason FROM samples WHERE metric = 'hr_live'").single())
        exec.exec(
            "INSERT INTO samples (device_id, metric, start_utc, duration_s, value, local_offset_min, quality, quality_reason)" +
                " VALUES (?, 'hr_live', '2026-12-01T10:00:05Z', 1, 70, 0, 'may_be_estimated', 'out of range')," +
                " (?, 'hr_live', '2026-12-01T10:00:06Z', 1, 70, 0, 'may_be_estimated', 'frozen during SpO2 mode')",
            listOf(d, d),
        )
        Schema.fillProvenance(exec, { m, v -> ScienceTags.initial(m, v) }, d)
        val tagged = exec.query("SELECT start_utc, prov_reason FROM samples WHERE metric = 'hr_live' ORDER BY start_utc").associate { it[0] to it[1] }
        assertEquals(null, tagged["2026-12-01T10:00:05Z"])
        assertEquals(ScienceTags.R_FROZEN, tagged["2026-12-01T10:00:06Z"])
    }

    @Test
    fun `StoredSample tag falls back to the context-free rules when nothing is stored`() {
        assertEquals(ScienceTags.initial("hr", 97.0), StoredSample("hr", "t", 300, 97.0, 0).tag)
        assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.B, null), StoredSample("hr", "t", 300, 62.0, 0).tag)
        assertEquals(
            ValueTag(Provenance.RING_REPORTED, Grade.A, "screened"),
            StoredSample("hr", "t", 300, 97.0, 0, provenance = "ring_reported_unverified", grade = "A", provReason = "screened").tag,
        )
        assertEquals(Grade.C, StoredSample("hr", "t", 300, 62.0, 0, provenance = "ring_reported_unverified").tag.grade)
        assertEquals(ScienceTags.initial("hr", 45.0), StoredSample("hr", "t", 300, 45.0, 0, provenance = "nonsense").tag)
        // reading back through the store carries the stored columns
        val exec = track(JdbcSqlExec.appDatabase())
        val ring = SqlRingStore(exec)
        val d = ring.upsertDevice("AA", null, null, null, null)
        ring.addSamples(d, null, listOf(Sample("hr", t("2026-12-01T10:00"), 300, 97.0)), utc)
        val s = ring.samplesBetween(d, "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z").single()
        assertEquals(listOf("likely_substituted", "X", ScienceTags.R_HR_BAND), listOf(s.provenance, s.grade, s.provReason))
        exec.exec("UPDATE samples SET provenance = NULL, grade = NULL, prov_reason = NULL")
        val python = ring.latestSamples(d, "hr", 1).single()
        assertNull(python.provenance)
        assertEquals(ScienceTags.initial("hr", 97.0), python.tag)
    }

    @Test
    fun `fillMissingProvenance shares the fix's code and fills rows the Python tool wrote later`() {
        val exec = track(JdbcSqlExec.appDatabase())
        val ring = SqlRingStore(exec)
        val science = SqlScienceStore(ring)
        val d = ring.upsertDevice("AA", null, null, null, null)
        exec.exec(
            "INSERT INTO samples (device_id, metric, start_utc, duration_s, value, local_offset_min) VALUES" +
                " (?, 'hr', '2026-12-02T10:00:00Z', 300, 99, 0), (?, 'steps', '2026-12-02T10:00:00Z', 3600, 10, 0)",
            listOf(d, d),
        )
        exec.exec("INSERT INTO sleep_sessions (device_id, start_utc, end_utc, local_offset_min) VALUES (?, 'a', 'b', 0)", listOf(d))
        assertEquals(2, science.fillMissingProvenance(d))
        assertEquals(0, science.fillMissingProvenance(d))
        assertEquals(0L, exec.count("samples WHERE provenance IS NULL"))
        assertEquals("ring_reported_unverified", exec.scalar("SELECT provenance FROM sleep_sessions"))
        assertTagged(exec)
    }

    @Test
    fun `create plus migrate alone makes raw_samples, so the raw reads work`() {
        val exec = track(JdbcSqlExec.open())
        Schema.create(exec)
        Schema.migrate(exec)
        assertTrue("raw_samples" in exec.tables())
        val ring = SqlRingStore(exec)
        val science = SqlScienceStore(ring)
        val d = ring.upsertDevice("AA", null, null, null, null)
        assertTrue(science.rawSessions(d).isEmpty())
        assertTrue(science.rawSamples(d, "2026-01-01T00:00:00Z", "2027-01-01T00:00:00Z").isEmpty())
        assertEquals(RawStamp(0, null), science.rawStamp(d))
        Schema.migrate(exec) // and again, on the next open
        assertEquals(0L, exec.count("raw_samples"))
    }

    @Test
    fun `fillMissingProvenance with nothing to tag opens no transaction, the probe uses the partial index`() {
        val inner = track(JdbcSqlExec.appDatabase())
        val exec = TxCountingSqlExec(inner)
        val ring = SqlRingStore(exec)
        val science = SqlScienceStore(ring)
        val d = ring.upsertDevice("AA", null, null, null, null)
        ring.addSamples(d, null, listOf(Sample("hr", LocalDateTime.parse("2026-12-02T10:00"), 300, 60.0)), ZoneOffset.UTC)
        val before = exec.begins
        assertEquals(0, science.fillMissingProvenance(d))
        assertEquals(before, exec.begins, "no transaction when every row is tagged")
        val plan = inner.query("EXPLAIN QUERY PLAN SELECT 1 FROM samples WHERE device_id = ? AND provenance IS NULL LIMIT 1", listOf(d))
            .joinToString { it.toString() }
        assertTrue(Schema.INDEX_UNPROVENANCED in plan, "plan: $plan")
        // A vendor sleep row without provenance (written by the Python tool) is still found and tagged.
        inner.exec("INSERT INTO sleep_sessions (device_id, start_utc, end_utc, local_offset_min) VALUES (?, 'a', 'b', 0)", listOf(d))
        assertEquals(0, science.fillMissingProvenance(d))
        assertEquals("ring_reported_unverified", inner.scalar("SELECT provenance FROM sleep_sessions"))
        // A Python-written sample row is found through the index.
        inner.exec("UPDATE samples SET provenance = NULL")
        assertEquals(1, science.fillMissingProvenance(d))
    }

    @Test
    fun `a migrated v05 database gets the partial index`() {
        val exec = v05Database()
        Schema.migrate(exec)
        val indexes = exec.query("SELECT name FROM sqlite_master WHERE type = 'index'").map { it[0] }
        assertTrue(Schema.INDEX_UNPROVENANCED in indexes, "indexes: $indexes")
    }

    @Test
    fun `tag writes commit in batches and skip rows whose tag is unchanged`() {
        val inner = track(JdbcSqlExec.appDatabase())
        val exec = TxCountingSqlExec(inner)
        val ring = SqlRingStore(exec)
        val science = SqlScienceStore(ring)
        val d = ring.upsertDevice("AA", null, null, null, null)
        val n = ScienceStore.TAG_BATCH * 2 + 1
        ring.addSamples(
            d, null,
            List(n) { i -> Sample("hr", LocalDateTime.parse(java.time.LocalDateTime.of(2026, 11, 20, 0, 0).plusMinutes(5L * i).toString()), 300, 62.0) },
            ZoneOffset.UTC,
        )
        val read = science.samples(d, "2026-11-01T00:00:00Z", "2027-01-01T00:00:00Z", setOf("hr"))
        val ok = ValueTag(Provenance.RING_REPORTED, Grade.B, "corroborated")
        val updates = read.map { TagUpdate(it.startUtc, it.value, ok) }
        var begins = exec.begins
        var writes = exec.sampleUpdates
        assertEquals(n, science.setValueTags(d, "hr", updates, "vs1"))
        assertEquals(3, exec.begins - begins, "one transaction per ${ScienceStore.TAG_BATCH} rows")
        assertEquals(n, exec.sampleUpdates - writes)
        begins = exec.begins
        writes = exec.sampleUpdates
        assertEquals(0, science.setValueTags(d, "hr", updates, "vs1"))
        assertEquals(0, exec.sampleUpdates - writes, "unchanged tags are not written")
        assertEquals(3, exec.begins - begins)
        // One changed tag: one UPDATE.
        writes = exec.sampleUpdates
        val x = ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, "test")
        assertEquals(1, science.setValueTags(d, "hr", updates.take(1).map { it.copy(tag = x) } + updates.drop(1), "vs1"))
        assertEquals(1, exec.sampleUpdates - writes)
    }

    @Test
    fun `putBaselines and putGates are one transaction each`() {
        val inner = track(JdbcSqlExec.appDatabase())
        val exec = TxCountingSqlExec(inner)
        val ring = SqlRingStore(exec)
        val science = SqlScienceStore(ring)
        val d = ring.upsertDevice("AA", null, null, null, null)
        val before = exec.begins
        science.putBaselines(List(40) { i -> BaselineRow(d, "rhr_night", "2026-11-%02d".format(i % 28 + 1), 55.0, 1.0, 1.0, i, "none", false, null, "bl1", "t") })
        science.putGates(List(5) { i -> GateRow(d, "gate$i", "locked", "{}", "t", "auto", null) })
        assertEquals(2, exec.begins - before)
        assertEquals(28L, inner.count("baselines"))
        assertEquals(5L, inner.count("feature_gates"))
        science.putBaselines(emptyList())
        science.putGates(emptyList())
        assertEquals(2, exec.begins - before, "an empty list opens no transaction")
    }

    // ------------------------------------------------------------- lazy store

    @Test
    fun `taking the science delegate opens nothing, the first call resolves the store`() {
        var resolved = 0
        val store: ScienceStore = DelegatingScienceStore {
            resolved++
            throw IllegalStateException("database opened")
        }
        assertEquals(0, resolved)
        assertFailsWith<IllegalStateException> { store.meta("x") }
        assertEquals(1, resolved)
        assertFailsWith<IllegalStateException> { store.firmwareHistory(1) }
        assertEquals(2, resolved, "resolved inside every call")
    }

    @Test
    fun `SqliteStore science is the delegate over the lazily opened store`() {
        val src = listOf("src/main/kotlin/dev/ringlab/app/data/SqliteStore.kt", "app/src/main/kotlin/dev/ringlab/app/data/SqliteStore.kt")
            .map(::File).first { it.isFile }.readText()
        assertTrue("val science: ScienceStore = DelegatingScienceStore { scienceSql }" in src)
        assertTrue("private val scienceSql: SqlScienceStore by lazy { SqlScienceStore(sql) }" in src)
        assertTrue("const val APP_VERSION = \"android-0.6\"" in src)
    }

    @Test
    fun `the delegate forwards every call`() {
        val exec = track(JdbcSqlExec.appDatabase())
        val ring = SqlRingStore(exec)
        val real = SqlScienceStore(ring)
        val store = DelegatingScienceStore { real }
        val d = ring.upsertDevice("AA", null, null, null, null)
        ring.recordDeviceInfo(d, "2026-12-01T00:00:00Z", ScienceStore.KIND_FW, "v1", null)
        store.setMeta("k", "v")
        store.putTag("2026-12-01", "alcohol", null, null)
        assertEquals("v", store.meta("k"))
        assertEquals(listOf("2026-12-01T00:00:00Z" to "v1"), store.firmwareHistory(d))
        assertEquals(1, store.tags("2026-12-01", "2026-12-01").size)
        assertNotNull(exec.meta("k"))
        ring.addSamples(d, null, listOf(Sample("hr", LocalDateTime.parse("2026-12-02T10:00"), 300, 60.0)), ZoneOffset.UTC)
        val ok = ValueTag(Provenance.RING_REPORTED, Grade.B, "corroborated")
        assertEquals(1, store.setValueTags(d, "hr", listOf(TagUpdate("2026-12-02T10:00:00Z", 60.0, ok)), "vs1"))
        assertEquals(RawStamp(0, null), store.rawStamp(d))
        store.putBaselines(listOf(BaselineRow(d, "rhr_night", "2026-12-02", 55.0, 1.0, 1.0, 1, "none", false, null, "bl1", "t")))
        store.putGates(listOf(GateRow(d, "g", "locked", "{}", "t", "auto", null)))
        assertNotNull(real.baseline(d, "rhr_night", "2026-12-02"))
        assertEquals(1, real.gates(d).size)
    }
}
