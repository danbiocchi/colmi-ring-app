package dev.ringlab.app.data

import dev.ringlab.core.DataQuality
import dev.ringlab.core.QualityFlag
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.ScienceTags
import dev.ringlab.core.science.ValueTag
import java.time.LocalDate

/*
 * The database schema and its growth. No Android classes, so the
 * JVM tests run the very same migration over sqlite-jdbc.
 *
 * schema_version stays 1 (the Python tool refuses any other value). The app's own
 * additions are tracked in app_meta:
 *   ext_schema               the app-extension level (3 adds the science tables)
 *   fix_*                    one-time data fixes, each run once inside one transaction
 *
 * Every step is idempotent: CREATE ... IF NOT EXISTS, ADD COLUMN only when the column is
 * missing, and the fixes guarded by their app_meta key. No step deletes a row.
 */

/** metric + value -> quality flag. Defaults to [DataQuality.classify]. */
typealias QualityProvider = (metric: String, value: Double) -> QualityFlag

/** metric -> the command family it came from. Defaults to [DataQuality.sourceOf]. */
typealias SourceProvider = (metric: String) -> String?

/** metric + value -> context-free provenance tag. Defaults to [ScienceTags.initial]. */
typealias TagProvider = (metric: String, value: Double) -> ValueTag

/**
 * The few things the migration and [SqlRingStore] need from a database connection.
 * Android: [AndroidSqlExec] in SqliteStore.kt. JVM tests: a sqlite-jdbc executor.
 *
 * Values bound in [exec] / [query] args are Long/Int, Double, String, ByteArray or null.
 * [query] returns each row as a list of Long, Double, String, ByteArray or null.
 * `exec("BEGIN")` / `exec("COMMIT")` / `exec("ROLLBACK")` must start and end a transaction.
 */
interface SqlExec {
    fun exec(sql: String)
    fun exec(sql: String, args: List<Any?>)
    fun query(sql: String, args: List<Any?> = emptyList()): List<List<Any?>>
    fun columns(table: String): Set<String>
    fun meta(key: String): String?
    fun setMeta(key: String, value: String)
}

/** [SqlExec.columns], [SqlExec.meta] and [SqlExec.setMeta] written on top of exec / query. */
abstract class BaseSqlExec : SqlExec {
    override fun exec(sql: String) = exec(sql, emptyList())

    override fun columns(table: String): Set<String> {
        require(table.all { it.isLetterOrDigit() || it == '_' }) { "bad table name: $table" }
        // PRAGMA table_info rows: cid, name, type, notnull, dflt_value, pk
        return query("PRAGMA table_info($table)").map { it[1] as String }.toSet()
    }

    override fun meta(key: String): String? =
        query("SELECT value FROM app_meta WHERE key = ?", listOf(key)).firstOrNull()?.get(0) as String?

    override fun setMeta(key: String, value: String) =
        exec("INSERT OR REPLACE INTO app_meta (key, value) VALUES (?, ?)", listOf(key, value))
}

object Schema {
    const val SCHEMA_VERSION = 1
    const val EXT_SCHEMA = 3
    const val META_EXT_SCHEMA = "ext_schema"

    const val FIX_ACTIVITY_3600 = "fix_activity_3600"
    const val FIX_SPO2_ORDER = "fix_spo2_order"
    const val FIX_QUALITY_BACKFILL = "fix_quality_backfill"
    const val FIX_SLEEP_WAKE_DATE = "fix_sleep_wake_date"
    const val FIX_PROVENANCE_V1 = "fix_provenance_v1"

    /** The fixes in the order they run. */
    val FIXES: List<String> = listOf(FIX_ACTIVITY_3600, FIX_SPO2_ORDER, FIX_QUALITY_BACKFILL, FIX_SLEEP_WAKE_DATE, FIX_PROVENANCE_V1)

    /** Sleep kinds. A superseded row is a stale partial of a night, kept but never shown. */
    const val KIND_MAIN = "main"
    const val KIND_NAP = "nap"
    const val KIND_SUPERSEDED = "superseded"

    /**
     * The 8 shared tables, as the app has always created them (same as the Python tool's
     * store.py, schema version 1). Their names and existing columns never change.
     */
    val BASE: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS schema_version (version INTEGER NOT NULL)",
        """CREATE TABLE IF NOT EXISTS devices (
            id INTEGER PRIMARY KEY,
            address TEXT NOT NULL UNIQUE,
            name TEXT, model TEXT, hardware TEXT, firmware TEXT, label TEXT,
            first_seen_utc TEXT NOT NULL,
            last_seen_utc TEXT NOT NULL)""",
        """CREATE TABLE IF NOT EXISTS sync_runs (
            id INTEGER PRIMARY KEY,
            device_id INTEGER NOT NULL REFERENCES devices(id),
            started_utc TEXT NOT NULL,
            finished_utc TEXT,
            tz_offset_min INTEGER,
            ringlab_version TEXT,
            note TEXT)""",
        """CREATE TABLE IF NOT EXISTS raw_packets (
            id INTEGER PRIMARY KEY,
            device_id INTEGER NOT NULL REFERENCES devices(id),
            sync_run_id INTEGER REFERENCES sync_runs(id),
            t_utc TEXT NOT NULL,
            dir TEXT NOT NULL,
            char TEXT,
            hex TEXT NOT NULL)""",
        "CREATE INDEX IF NOT EXISTS raw_packets_run ON raw_packets(sync_run_id)",
        """CREATE TABLE IF NOT EXISTS samples (
            device_id INTEGER NOT NULL REFERENCES devices(id),
            metric TEXT NOT NULL,
            start_utc TEXT NOT NULL,
            duration_s INTEGER NOT NULL,
            value REAL NOT NULL,
            local_offset_min INTEGER NOT NULL,
            sync_run_id INTEGER REFERENCES sync_runs(id),
            PRIMARY KEY (device_id, metric, start_utc))""",
        """CREATE TABLE IF NOT EXISTS sleep_sessions (
            id INTEGER PRIMARY KEY,
            device_id INTEGER NOT NULL REFERENCES devices(id),
            start_utc TEXT NOT NULL,
            end_utc TEXT NOT NULL,
            local_offset_min INTEGER NOT NULL,
            end_offset_min INTEGER,
            sync_run_id INTEGER REFERENCES sync_runs(id),
            UNIQUE (device_id, start_utc))""",
        """CREATE TABLE IF NOT EXISTS sleep_stages (
            session_id INTEGER NOT NULL REFERENCES sleep_sessions(id) ON DELETE CASCADE,
            seq INTEGER NOT NULL,
            stage TEXT NOT NULL,
            start_utc TEXT NOT NULL,
            minutes INTEGER NOT NULL,
            PRIMARY KEY (session_id, seq))""",
        """CREATE TABLE IF NOT EXISTS settings_log (
            device_id INTEGER NOT NULL REFERENCES devices(id),
            t_utc TEXT NOT NULL,
            kind TEXT NOT NULL,
            enabled INTEGER,
            interval_minutes INTEGER,
            raw_hex TEXT)""",
    )

    /** What a new database gets on top of [BASE] (the row the Python tool checks). */
    const val INSERT_SCHEMA_VERSION = "INSERT INTO schema_version (version) VALUES ($SCHEMA_VERSION)"

    /** New tables. app_meta comes first: the fixes need it. */
    val TABLES: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS app_meta (key TEXT PRIMARY KEY, value TEXT)",
        """CREATE TABLE IF NOT EXISTS device_status (
            id INTEGER PRIMARY KEY, device_id INTEGER NOT NULL REFERENCES devices(id),
            t_utc TEXT NOT NULL, source TEXT NOT NULL,
            percent INTEGER, charging INTEGER, millivolts INTEGER,
            charger_id INTEGER, sensor_a INTEGER, sensor_b INTEGER, ppg_cal_a INTEGER, ppg_cal_b INTEGER,
            raw_hex TEXT, sync_run_id INTEGER REFERENCES sync_runs(id))""",
        """CREATE TABLE IF NOT EXISTS device_info (
            id INTEGER PRIMARY KEY, device_id INTEGER NOT NULL REFERENCES devices(id),
            t_utc TEXT NOT NULL, kind TEXT NOT NULL,
            value TEXT NOT NULL, raw_hex TEXT)""",
        """CREATE TABLE IF NOT EXISTS today_totals (
            id INTEGER PRIMARY KEY, device_id INTEGER NOT NULL REFERENCES devices(id),
            t_utc TEXT NOT NULL, local_date TEXT NOT NULL, source TEXT NOT NULL,
            steps INTEGER, calories_cal INTEGER, distance_m INTEGER, active_min INTEGER, raw_hex TEXT)""",
        """CREATE TABLE IF NOT EXISTS workouts (
            id INTEGER PRIMARY KEY, device_id INTEGER NOT NULL REFERENCES devices(id),
            start_raw INTEGER NOT NULL,
            sport_type INTEGER NOT NULL, start_utc TEXT NOT NULL, local_offset_min INTEGER NOT NULL,
            duration_s INTEGER, distance_m INTEGER, calories_cal INTEGER, avg_speed INTEGER, max_speed_cms INTEGER,
            hr_avg INTEGER, hr_min INTEGER, hr_max INTEGER, cadence INTEGER, steps INTEGER,
            tlv_hex TEXT NOT NULL, hr_fetched INTEGER NOT NULL DEFAULT 0, sync_run_id INTEGER REFERENCES sync_runs(id),
            UNIQUE (device_id, start_raw))""",
        """CREATE TABLE IF NOT EXISTS workout_hr (
            workout_id INTEGER NOT NULL REFERENCES workouts(id) ON DELETE CASCADE,
            idx INTEGER NOT NULL, t_utc TEXT NOT NULL, bpm INTEGER NOT NULL, interval_s INTEGER NOT NULL,
            PRIMARY KEY (workout_id, idx))""",
        """CREATE TABLE IF NOT EXISTS sport_sessions (
            id INTEGER PRIMARY KEY, device_id INTEGER NOT NULL REFERENCES devices(id),
            sport_type INTEGER NOT NULL, started_utc TEXT NOT NULL, ended_utc TEXT, start_raw INTEGER,
            end_reason TEXT,
            last_elapsed_s INTEGER, steps INTEGER, distance_m INTEGER, calories_cal INTEGER)""",
        """CREATE TABLE IF NOT EXISTS sport_ticks (
            session_id INTEGER NOT NULL REFERENCES sport_sessions(id) ON DELETE CASCADE,
            elapsed_s INTEGER NOT NULL, state INTEGER, hr INTEGER, steps INTEGER, distance_m INTEGER, calories_cal INTEGER,
            PRIMARY KEY (session_id, elapsed_s))""",
        """CREATE TABLE IF NOT EXISTS gesture_events (
            id INTEGER PRIMARY KEY, device_id INTEGER REFERENCES devices(id),
            t_utc TEXT NOT NULL, kind TEXT NOT NULL,
            raw_hex TEXT, gesture TEXT,
            foreground_pkg TEXT, action_id TEXT, transport TEXT,
            result TEXT NOT NULL,
            latency_ms INTEGER)""",
        """CREATE TABLE IF NOT EXISTS sync_state (
            device_id INTEGER NOT NULL REFERENCES devices(id), kind TEXT NOT NULL,
            last_ok_utc TEXT NOT NULL, value TEXT,
            PRIMARY KEY (device_id, kind))""",
        // ---- the science tables (ext 3)
        """CREATE TABLE IF NOT EXISTS nightly_metrics (
            device_id INTEGER NOT NULL REFERENCES devices(id),
            day TEXT NOT NULL, metric TEXT NOT NULL,
            value REAL, value2 REAL,
            n INTEGER, coverage REAL,
            provenance TEXT NOT NULL, grade TEXT, status TEXT NOT NULL, reason TEXT,
            algo TEXT NOT NULL, detail_json TEXT, computed_utc TEXT NOT NULL,
            PRIMARY KEY (device_id, day, metric))""",
        """CREATE TABLE IF NOT EXISTS baselines (
            device_id INTEGER NOT NULL REFERENCES devices(id),
            metric TEXT NOT NULL, as_of_day TEXT NOT NULL,
            median REAL, robust_sd REAL, te REAL, n INTEGER NOT NULL,
            state TEXT NOT NULL, mad_floor INTEGER NOT NULL DEFAULT 0,
            epoch_start TEXT, algo TEXT NOT NULL, computed_utc TEXT NOT NULL,
            PRIMARY KEY (device_id, metric, as_of_day))""",
        """CREATE TABLE IF NOT EXISTS baseline_epochs (
            id INTEGER PRIMARY KEY, device_id INTEGER NOT NULL REFERENCES devices(id),
            start_day TEXT NOT NULL, reason TEXT NOT NULL, created_utc TEXT NOT NULL,
            UNIQUE (device_id, start_day, reason))""",
        """CREATE TABLE IF NOT EXISTS calibrations (
            id INTEGER PRIMARY KEY, device_id INTEGER NOT NULL REFERENCES devices(id),
            kind TEXT NOT NULL,
            metric TEXT, day TEXT, t_utc TEXT NOT NULL,
            payload_json TEXT NOT NULL, active INTEGER NOT NULL DEFAULT 1)""",
        """CREATE TABLE IF NOT EXISTS tags (
            id INTEGER PRIMARY KEY, day TEXT NOT NULL, tag TEXT NOT NULL,
            value REAL, note TEXT, created_utc TEXT NOT NULL,
            UNIQUE (day, tag))""",
        """CREATE TABLE IF NOT EXISTS imports (
            id INTEGER PRIMARY KEY,
            source_device TEXT NOT NULL,
            source_kind TEXT NOT NULL,
            metric TEXT NOT NULL, day TEXT NOT NULL, context TEXT NOT NULL DEFAULT 'night',
            value REAL NOT NULL, unit TEXT,
            provenance TEXT NOT NULL,
            batch TEXT, note TEXT, created_utc TEXT NOT NULL,
            UNIQUE (source_device, metric, day, context))""",
        """CREATE TABLE IF NOT EXISTS feature_gates (
            device_id INTEGER NOT NULL REFERENCES devices(id), gate TEXT NOT NULL,
            status TEXT NOT NULL,
            evidence_json TEXT NOT NULL, decided_utc TEXT NOT NULL,
            decided_by TEXT NOT NULL,
            algo TEXT,
            PRIMARY KEY (device_id, gate))""",
        """CREATE TABLE IF NOT EXISTS data_gaps (
            device_id INTEGER NOT NULL REFERENCES devices(id),
            start_utc TEXT NOT NULL, end_utc TEXT NOT NULL,
            kind TEXT NOT NULL,
            algo TEXT NOT NULL,
            PRIMARY KEY (device_id, start_utc))""",
    )

    /** The science tables (created by [TABLES]). */
    val SCIENCE_TABLES: List<String> = listOf(
        "nightly_metrics", "baselines", "baseline_epochs", "calibrations", "tags", "imports", "feature_gates", "data_gaps",
    )

    /** New columns on the shared tables: (table, column, column definition). Nullable or defaulted. */
    val COLUMNS: List<Triple<String, String, String>> = listOf(
        Triple("samples", "quality", "TEXT"),
        Triple("samples", "quality_reason", "TEXT"),
        Triple("samples", "source", "TEXT"),
        // Python adds this one itself when it opens an old file; harmless when it is there.
        Triple("sleep_sessions", "end_offset_min", "INTEGER"),
        Triple("sleep_sessions", "kind", "TEXT NOT NULL DEFAULT '$KIND_MAIN'"),
        Triple("sleep_sessions", "wake_date", "TEXT"),
        Triple("sleep_sessions", "state", "INTEGER"),
        Triple("sleep_sessions", "segments", "INTEGER"),
        Triple("sleep_sessions", "hr_baseline", "INTEGER"),
        Triple("sleep_sessions", "fw_total_min", "INTEGER"),
        Triple("sleep_sessions", "fw_deep_min", "INTEGER"),
        Triple("sleep_sessions", "fw_light_min", "INTEGER"),
        Triple("sleep_sessions", "fw_awake_min", "INTEGER"),
        Triple("sleep_sessions", "stages_quality", "TEXT DEFAULT 'synthetic_split'"),
        Triple("sleep_sessions", "source", "TEXT"),
        Triple("settings_log", "action", "TEXT"),
        Triple("settings_log", "value_json", "TEXT"),
        // provenance and grade of every stored value
        Triple("samples", "provenance", "TEXT"),
        Triple("samples", "prov_reason", "TEXT"),
        Triple("samples", "grade", "TEXT"),
        Triple("samples", "prov_algo", "TEXT"),
        Triple("sleep_sessions", "provenance", "TEXT"),
    )

    /** Indexes; after [COLUMNS], because sleep_wake uses a new column. sleep_wake is NOT unique (Python rows have no wake_date). */
    val INDEXES: List<String> = listOf(
        "CREATE INDEX IF NOT EXISTS device_status_time ON device_status(device_id, t_utc)",
        "CREATE INDEX IF NOT EXISTS device_info_kind ON device_info(device_id, kind, t_utc)",
        "CREATE INDEX IF NOT EXISTS today_totals_time ON today_totals(device_id, t_utc)",
        "CREATE INDEX IF NOT EXISTS gesture_events_time ON gesture_events(t_utc)",
        "CREATE INDEX IF NOT EXISTS sleep_wake ON sleep_sessions(device_id, kind, wake_date)",
        "CREATE INDEX IF NOT EXISTS nightly_metric_day ON nightly_metrics(device_id, metric, day)",
        "CREATE INDEX IF NOT EXISTS imports_metric_day ON imports(metric, day)",
        "CREATE INDEX IF NOT EXISTS tags_day ON tags(day)",
        // Rows still without provenance (Python-written): makes the "anything to tag?" probe of every recompute cheap.
        "CREATE INDEX IF NOT EXISTS $INDEX_UNPROVENANCED ON samples(device_id) WHERE provenance IS NULL",
    )

    /** The partial index over sample rows with no provenance (app v0.6). */
    const val INDEX_UNPROVENANCED = "samples_unprov"

    /** A new, empty database: [BASE] plus the schema_version row. [migrate] runs after it, on open. */
    fun create(exec: SqlExec) {
        for (sql in BASE) exec.exec(sql)
        exec.exec(INSERT_SCHEMA_VERSION)
    }

    /**
     * Bring any version-1 database (made by the Python tool or by any app version) up to
     * [EXT_SCHEMA]. Safe to run on every open. Each one-time fix runs between BEGIN and
     * COMMIT together with its app_meta key, so a crash mid-fix re-runs the whole fix.
     */
    fun migrate(
        exec: SqlExec,
        classify: QualityProvider = DataQuality::classify,
        sourceOf: SourceProvider = DataQuality::sourceOf,
        tagOf: TagProvider = ScienceTags::initial,
    ) {
        // raw_samples: added in app 0.3 without a schema version change. SqliteStore.onOpen creates it too; here it is
        // also made for a database prepared by create + migrate alone (rawSessions / rawSamples / rawStamp read it).
        exec.exec(RawSamplesTable.CREATE)
        exec.exec(RawSamplesTable.CREATE_INDEX)
        for (sql in TABLES) exec.exec(sql)
        val have = HashMap<String, MutableSet<String>>()
        for ((table, column, definition) in COLUMNS) {
            val columns = have.getOrPut(table) { exec.columns(table).toMutableSet() }
            if (column !in columns) {
                exec.exec("ALTER TABLE $table ADD COLUMN $column $definition")
                columns.add(column)
            }
        }
        for (sql in INDEXES) exec.exec(sql)

        oneTime(exec, FIX_ACTIVITY_3600) { fixActivity3600(it) }
        oneTime(exec, FIX_SPO2_ORDER) { fixSpo2Order(it) }
        oneTime(exec, FIX_QUALITY_BACKFILL) { fixQualityBackfill(it, classify, sourceOf) }
        oneTime(exec, FIX_SLEEP_WAKE_DATE) { fixSleepWakeDate(it) }
        oneTime(exec, FIX_PROVENANCE_V1) { "rows=${fillProvenance(it, tagOf, null)}" }

        if (exec.meta(META_EXT_SCHEMA) != EXT_SCHEMA.toString()) exec.setMeta(META_EXT_SCHEMA, EXT_SCHEMA.toString())
    }

    /** Run [fix] once: BEGIN, fix, set its key to the fix's note, COMMIT. ROLLBACK on any error. */
    private fun oneTime(exec: SqlExec, key: String, fix: (SqlExec) -> String) {
        if (exec.meta(key) != null) return
        exec.exec("BEGIN")
        try {
            val note = fix(exec)
            exec.setMeta(key, note)
            exec.exec("COMMIT")
        } catch (e: Throwable) {
            try {
                exec.exec("ROLLBACK")
            } catch (rollback: Throwable) {
                e.addSuppressed(rollback)
            }
            throw e
        }
    }

    private const val ACTIVITY_900 = "metric IN ('steps', 'calories', 'distance_m') AND duration_s = 900"

    /**
     * `43` is hourly: the 15-minute duration of the old decoder becomes 3600 s. The keys (hour starts) are already right.
     * The rows are counted first: changes() is per connection, and Android may read on another one.
     */
    private fun fixActivity3600(exec: SqlExec): String {
        val count = (exec.query("SELECT COUNT(*) FROM samples WHERE $ACTIVITY_900").first()[0] as Number).toLong()
        exec.exec("UPDATE samples SET duration_s = 3600 WHERE $ACTIVITY_900")
        return "rows=$count"
    }

    /** `2a` pairs were stored (min, max) the wrong way round: swap where the stored min is above the max. */
    private fun fixSpo2Order(exec: SqlExec): String {
        val pairs = exec.query(
            "SELECT a.device_id, a.start_utc, a.value, b.value FROM samples a JOIN samples b" +
                " ON b.device_id = a.device_id AND b.start_utc = a.start_utc AND b.metric = 'spo2_max'" +
                " WHERE a.metric = 'spo2_min' AND a.value > b.value",
        )
        for (row in pairs) {
            val (device, start, min, max) = row
            exec.exec(
                "UPDATE samples SET value = ? WHERE device_id = ? AND metric = 'spo2_min' AND start_utc = ?",
                listOf(max, device, start),
            )
            exec.exec(
                "UPDATE samples SET value = ? WHERE device_id = ? AND metric = 'spo2_max' AND start_utc = ?",
                listOf(min, device, start),
            )
        }
        return "rows=${pairs.size}"
    }

    /** Fill quality / quality_reason / source of every sample that has none, from the metric and value. */
    private fun fixQualityBackfill(exec: SqlExec, classify: QualityProvider, sourceOf: SourceProvider): String {
        val rows = exec.query("SELECT device_id, metric, start_utc, value FROM samples WHERE quality IS NULL")
        for ((device, metric, start, value) in rows) {
            val flag = classify(metric as String, (value as Number).toDouble())
            exec.exec(
                "UPDATE samples SET quality = ?, quality_reason = ?, source = COALESCE(source, ?)" +
                    " WHERE device_id = ? AND metric = ? AND start_utc = ?",
                listOf(flag.quality.key, flag.reason, sourceOf(metric), device, metric, start),
            )
        }
        return "rows=${rows.size}"
    }

    /**
     * Fill kind / wake_date / source of the existing sleep rows, then resolve duplicates of
     * (device, kind, wake_date): the highest sync_run_id wins (NULL lowest, ties to the highest
     * id); the others become 'superseded'. Nothing is deleted.
     */
    private fun fixSleepWakeDate(exec: SqlExec): String {
        exec.exec("UPDATE sleep_sessions SET kind = '$KIND_MAIN' WHERE kind IS NULL")
        val rows = exec.query(
            "SELECT id, end_utc, end_offset_min, local_offset_min FROM sleep_sessions WHERE wake_date IS NULL",
        )
        for ((id, end, endOffset, offset) in rows) {
            val wake = wakeDateOf(end as String, ((endOffset ?: offset) as Number).toInt())
            exec.exec("UPDATE sleep_sessions SET wake_date = ? WHERE id = ?", listOf(wake.toString(), id))
        }
        // Only `27` wrote sleep rows before naps (`3e`) were stored (Python and app alike).
        exec.exec("UPDATE sleep_sessions SET source = '27' WHERE source IS NULL AND kind = '$KIND_MAIN'")
        val superseded = supersedeDuplicates(exec)
        return "rows=${rows.size} superseded=$superseded"
    }

    /** Re-label all but the winner of every duplicated (device, kind, wake_date). Returns how many rows were re-labelled. */
    internal fun supersedeDuplicates(exec: SqlExec): Int {
        val groups = exec.query(
            "SELECT device_id, kind, wake_date FROM sleep_sessions WHERE kind <> '$KIND_SUPERSEDED' AND wake_date IS NOT NULL" +
                " GROUP BY device_id, kind, wake_date HAVING COUNT(*) > 1",
        )
        var count = 0
        for ((device, kind, wake) in groups) {
            val ids = exec.query(
                "SELECT id FROM sleep_sessions WHERE device_id = ? AND kind = ? AND wake_date = ?" +
                    " ORDER BY $SLEEP_WINNER_ORDER",
                listOf(device, kind, wake),
            ).map { it[0] }
            for (id in ids.drop(1)) {
                exec.exec("UPDATE sleep_sessions SET kind = '$KIND_SUPERSEDED' WHERE id = ?", listOf(id))
                count++
            }
        }
        return count
    }

    /** Best row first: the highest sync_run_id (NULL lowest), then the highest id. */
    const val SLEEP_WINNER_ORDER = "(sync_run_id IS NULL), sync_run_id DESC, id DESC"

    // ------------------------------------------------------------- provenance

    /** Rows per page of the value-dependent re-tagging. No query of [fillProvenance] returns more rows than this. */
    const val PAGE = 5000

    /** Metrics whose context-free tag does not depend on the value: tagged set-based with `tagOf(metric, 0.0)`. */
    val VALUE_INDEPENDENT: List<String> = ScienceTags.SYNTHETIC_METRICS.sorted() + listOf(
        "spo2_spot", "skin_temp_spot_c", "distance_m", "distance", "calories", "steps", "movement", "active_min",
    )

    /**
     * Write provenance / prov_reason / grade of every sample row that has none (all devices when [deviceId] is
     * null), and the provenance of vendor sleep rows that have none. Never loads the table: the frozen `hr_live`
     * rule and the value-independent metrics are set-based statements; every other row is paged by rowid in
     * chunks of [PAGE]. value, quality*, source and prov_algo are not touched; no row is added or deleted.
     * The caller holds the transaction. Returns the sample rows tagged.
     */
    fun fillProvenance(exec: SqlExec, tagOf: TagProvider, deviceId: Long?): Int {
        val dev = if (deviceId == null) "" else " AND device_id = ?"
        val devArgs: List<Any?> = if (deviceId == null) emptyList() else listOf(deviceId)
        var total = 0L

        fun setWhere(tag: ValueTag, where: String, args: List<Any?>) {
            // Counted first: changes() is per connection, and Android may read on another one.
            val n = (exec.query("SELECT COUNT(*) FROM samples WHERE $where", args).first()[0] as Number).toLong()
            if (n == 0L) return
            exec.exec(
                "UPDATE samples SET provenance = ?, prov_reason = ?, grade = ? WHERE $where",
                listOf<Any?>(tag.provenance.key, tag.reason, tag.grade.key) + args,
            )
            total += n
        }

        // 1. Frozen hr_live rows (marked by the live view after saving, reason DataQuality.REASON_FROZEN), first. The
        // reason is checked too: a row flagged for any other reason is tagged by its value below. A row
        // with no reason (older Python writes) still counts as frozen.
        setWhere(ScienceTags.FROZEN, "provenance IS NULL AND metric = 'hr_live' AND quality = 'may_be_estimated'" +
            " AND (quality_reason IS NULL OR quality_reason LIKE 'frozen%')$dev", devArgs)

        // 2. Value-independent metrics: one statement per distinct tag.
        for ((tag, metrics) in VALUE_INDEPENDENT.groupBy { tagOf(it, 0.0) }) {
            val marks = metrics.joinToString(", ") { "?" }
            setWhere(tag, "provenance IS NULL AND metric IN ($marks)$dev", metrics + devArgs)
        }

        // 3. Everything else (value-dependent and unknown metrics), paged by rowid.
        var after = 0L
        while (true) {
            val page = exec.query(
                "SELECT rowid, metric, value FROM samples WHERE provenance IS NULL AND rowid > ?$dev ORDER BY rowid LIMIT $PAGE",
                listOf<Any?>(after) + devArgs,
            )
            if (page.isEmpty()) break
            for ((rowid, metric, value) in page) {
                val tag = tagOf(metric as String, (value as Number?)?.toDouble() ?: Double.NaN)
                exec.exec(
                    "UPDATE samples SET provenance = ?, prov_reason = ?, grade = ? WHERE rowid = ?",
                    listOf(tag.provenance.key, tag.reason, tag.grade.key, rowid),
                )
            }
            total += page.size
            after = (page.last()[0] as Number).toLong()
            if (page.size < PAGE) break
        }

        // 4. Vendor sleep rows: onset and wake are computed by the ring, unvalidated.
        exec.exec(
            "UPDATE sleep_sessions SET provenance = ? WHERE provenance IS NULL$dev",
            listOf<Any?>(Provenance.RING_REPORTED.key) + devArgs,
        )
        return total.toInt()
    }

    /** The local date of a stored UTC time with its offset. */
    fun wakeDateOf(endUtc: String, offsetMin: Int): LocalDate = UtcTime.toLocal(endUtc, offsetMin).toLocalDate()
}
