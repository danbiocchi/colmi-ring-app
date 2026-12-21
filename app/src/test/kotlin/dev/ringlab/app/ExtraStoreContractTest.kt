package dev.ringlab.app

import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.app.data.RingExtraReader
import dev.ringlab.app.data.RingExtraStore
import dev.ringlab.app.data.RingStore
import dev.ringlab.app.data.RingStoreReader
import dev.ringlab.app.data.SqlRingStore
import dev.ringlab.app.data.Summaries
import dev.ringlab.app.data.UpsertStats
import dev.ringlab.app.data.UtcTime
import dev.ringlab.core.DataQuality
import dev.ringlab.core.DeviceStatus
import dev.ringlab.core.Protocol
import dev.ringlab.core.Quality
import dev.ringlab.core.QualityFlag
import dev.ringlab.core.Sample
import dev.ringlab.core.SleepRecord
import dev.ringlab.core.SleepSession
import dev.ringlab.core.SleepStage
import dev.ringlab.core.SportStatus
import dev.ringlab.core.TodayTotals
import dev.ringlab.core.Workout
import dev.ringlab.core.WorkoutHr
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One sleep_sessions row, as both stores can show it. */
data class SleepRowView(
    val startUtc: String,
    val kind: String,
    val wakeDate: String,
    val source: String?,
    val stages: Int,
    val fw: List<Int?>,
)

/** A store under test, seen through every store interface plus a few views of its rows. */
class StoreSubject(
    val store: RingStore,
    val reader: RingStoreReader,
    val extra: RingExtraStore,
    val extraReader: RingExtraReader,
    val sleepRows: () -> List<SleepRowView>,
    val totalsCount: () -> Int,
    val qualityOf: (metric: String, startUtc: String) -> String?,
    val close: () -> Unit = {},
)

/**
 * The same scenarios against [MemoryExtraStore] and against [SqlRingStore] over sqlite-jdbc
 * (the code SqliteStore runs on the phone), so the test double and the real store agree.
 */
abstract class ExtraStoreContract {
    abstract fun subject(): StoreSubject

    private val zone: ZoneId = ZoneOffset.ofHours(-5)
    private val made = mutableListOf<StoreSubject>()

    private fun make(): StoreSubject = subject().also { made.add(it) }

    @AfterEach
    fun closeAll() = made.forEach { it.close() }

    private fun t(text: String) = LocalDateTime.parse(text)

    private fun night(start: String, end: String, kind: String = "main", stages: List<Pair<String, Int>>? = null): SleepSession {
        val s = t(start)
        val e = t(end)
        val total = ((UtcTime.localToUtc(e, zone).first.let(UtcTime::parse).toEpochSecond(ZoneOffset.UTC) -
            UtcTime.localToUtc(s, zone).first.let(UtcTime::parse).toEpochSecond(ZoneOffset.UTC)) / 60).toInt()
        val parts = stages ?: listOf("light" to total / 2, "deep" to total - total / 2)
        var at = java.time.LocalDateTime.parse(start)
        val list = parts.map { (stage, minutes) ->
            SleepStage(stage, LocalDateTime.parse(at.toString()), minutes).also { at = at.plusMinutes(minutes.toLong()) }
        }
        return SleepSession(s, e, list, kind)
    }

    private fun StoreSubject.device(): Long = store.upsertDevice("AA:BB:CC:DD:E0:07", "R09", null, null, null)

    private fun StoreSubject.visibleSleep(device: Long) = reader.sleepEndingBetween(device, "2000-01-01T00:00:00Z", "2100-01-01T00:00:00Z")

    // ------------------------------------------------------------- sleep identity (2a)

    @Test
    fun `evening partial then morning final updates the same row`() {
        val s = make()
        val d = s.device()
        assertEquals(UpsertStats(new = 1), s.store.addSleep(d, null, listOf(night("2026-12-01T22:50", "2026-12-01T23:30")), zone))
        assertEquals(UpsertStats(changed = 1), s.store.addSleep(d, null, listOf(night("2026-12-01T22:50", "2026-12-02T07:00")), zone))
        val rows = s.sleepRows()
        assertEquals(1, rows.size)
        assertEquals("main", rows[0].kind)
        assertEquals("2026-12-02", rows[0].wakeDate)
        val visible = s.visibleSleep(d).single()
        assertEquals(UtcTime.localToUtc(t("2026-12-02T07:00"), zone).first, visible.endUtc)
        // the same night again: unchanged
        assertEquals(UpsertStats(unchanged = 1), s.store.addSleep(d, null, listOf(night("2026-12-01T22:50", "2026-12-02T07:00")), zone))
    }

    @Test
    fun `a nap later reported as the main sleep changes kind in place`() {
        val s = make()
        val d = s.device()
        s.store.addSleep(d, null, listOf(night("2026-12-02T05:00", "2026-12-02T06:00", kind = "nap")), zone)
        assertEquals("nap", s.sleepRows().single().kind)
        assertEquals(UpsertStats(changed = 1), s.store.addSleep(d, null, listOf(night("2026-12-02T05:00", "2026-12-02T07:30")), zone))
        val row = s.sleepRows().single()
        assertEquals("main", row.kind)
        assertEquals("27", row.source)
        assertEquals("main", s.visibleSleep(d).single().kind)
    }

    @Test
    fun `a nap and a main sleep of the same day are both kept`() {
        val s = make()
        val d = s.device()
        s.store.addSleep(
            d, null,
            listOf(night("2026-12-01T23:00", "2026-12-02T07:00"), night("2026-12-02T14:00", "2026-12-02T14:40", kind = "nap")),
            zone,
        )
        assertEquals(listOf("main", "nap"), s.visibleSleep(d).map { it.kind })
        assertEquals(listOf("27", "3e"), s.sleepRows().sortedBy { it.startUtc }.map { it.source })
    }

    @Test
    fun `the same key with a new start updates the row in place`() {
        val s = make()
        val d = s.device()
        val run1 = s.store.startSync(d, -300)
        val run2 = s.store.startSync(d, -300)
        s.store.addSleep(d, run1, listOf(night("2026-12-01T22:00", "2026-12-02T06:00")), zone)
        assertEquals(UpsertStats(changed = 1), s.store.addSleep(d, run2, listOf(night("2026-12-01T23:00", "2026-12-02T07:00")), zone))
        val row = s.sleepRows().single()
        assertEquals(UtcTime.localToUtc(t("2026-12-01T23:00"), zone).first, row.startUtc)
    }

    @Test
    fun `an evening partial with the same wake date never overwrites the night that ended this morning`() {
        val s = make()
        val d = s.device()
        s.store.addSleep(d, null, listOf(night("2026-12-01T23:00", "2026-12-02T07:00")), zone)
        val morning = s.sleepRows().single()
        // Tonight's sleep in progress before midnight: wake date 12-02 too, but another span.
        assertEquals(UpsertStats(new = 1), s.store.addSleep(d, null, listOf(night("2026-12-02T22:30", "2026-12-02T23:40")), zone))
        val rows = s.sleepRows().sortedBy { it.startUtc }
        assertEquals(2, rows.size)
        assertEquals(morning.startUtc, rows[0].startUtc)
        assertEquals(morning, rows[0])
        assertEquals(listOf("main", "main"), rows.map { it.kind })
        // The same holds for a 11 record of tonight.
        val r = SleepRecord(
            daysAgo = 0, dayNumber = dayNumber("2026-12-02"), state = 1, segments = 1, totalMin = 60, deepMin = 10,
            lightMin = 50, awakeMin = 0, startMinute = 22 * 60 + 30, endMinute = 23 * 60 + 40, hrBaseline = 60,
            session = night("2026-12-02T22:30", "2026-12-02T23:40"), rawHex = "bc11",
        )
        s.extra.addSleepRecords(d, null, listOf(r), zone)
        val after = s.sleepRows().sortedBy { it.startUtc }
        assertEquals(morning.copy(fw = after[0].fw), after[0])
        assertEquals(morning.fw, after[0].fw)
    }

    @Test
    fun `two rows competing for one key, the stale one is superseded, never deleted`() {
        val s = make()
        val d = s.device()
        s.store.addSleep(d, null, listOf(night("2026-12-01T21:00", "2026-12-01T23:30")), zone) // partial, wake 12-01
        s.store.addSleep(d, null, listOf(night("2026-12-02T01:00", "2026-12-02T07:00")), zone) // wake 12-02, other start
        assertEquals(2, s.sleepRows().size)
        // the first night again, now final: same start as row 1, same key as row 2
        assertEquals(UpsertStats(changed = 1), s.store.addSleep(d, null, listOf(night("2026-12-01T21:00", "2026-12-02T07:00")), zone))
        val rows = s.sleepRows().sortedBy { it.startUtc }
        assertEquals(listOf("main", "superseded"), rows.map { it.kind })
        assertEquals(listOf("2026-12-02", "2026-12-02"), rows.map { it.wakeDate })
        assertTrue(rows.all { it.stages == 2 }, "stages of the superseded row are kept")
        assertEquals(listOf(UtcTime.localToUtc(t("2026-12-01T21:00"), zone).first), s.visibleSleep(d).map { it.startUtc })
        assertEquals(1, s.reader.coverage(d).single { it.name == "sleep" }.count)
    }

    // ------------------------------------------------------------- 11 records

    private fun dayNumber(date: String): Long = java.time.LocalDate.parse(date).toEpochDay() - java.time.LocalDate.of(2000, 1, 1).toEpochDay()

    private fun record(fwTotal: Int, session: SleepSession? = null) = SleepRecord(
        daysAgo = 0, dayNumber = dayNumber("2026-12-02"), state = 2, segments = 3, totalMin = fwTotal, deepMin = 100,
        lightMin = fwTotal - 130, awakeMin = 30, startMinute = 22 * 60 + 50, endMinute = 7 * 60, hrBaseline = 58,
        session = session, rawHex = "bc11",
    )

    @Test
    fun `sleep records insert, then lose their stages to 27 but keep the firmware totals`() {
        val s = make()
        val d = s.device()
        assertEquals(UpsertStats(new = 1), s.extra.addSleepRecords(d, null, listOf(record(490)), zone))
        var row = s.sleepRows().single()
        assertEquals(listOf<Int?>(2, 3, 58, 490, 100, 360, 30), row.fw)
        assertEquals("11", row.source)
        assertEquals("2026-12-02", row.wakeDate)
        assertEquals(UtcTime.localToUtc(t("2026-12-01T22:50"), zone).first, row.startUtc)
        assertEquals(UpsertStats(unchanged = 1), s.extra.addSleepRecords(d, null, listOf(record(490)), zone))

        // 27 reports the same night: its stages win, the fw totals stay
        s.store.addSleep(d, null, listOf(night("2026-12-01T22:50", "2026-12-02T07:00", stages = listOf("light" to 250, "deep" to 120, "awake" to 120))), zone)
        row = s.sleepRows().single()
        assertEquals("27", row.source)
        assertEquals(3, row.stages)
        assertEquals(490, row.fw[3])

        // a later 11 with new totals: totals updated, the 27 stages untouched
        assertEquals(UpsertStats(changed = 1), s.extra.addSleepRecords(d, null, listOf(record(495, night("2026-12-01T22:50", "2026-12-02T07:00"))), zone))
        row = s.sleepRows().single()
        assertEquals(495, row.fw[3])
        assertEquals(3, row.stages)
        assertEquals("27", row.source)
    }

    // ------------------------------------------------------------- workouts

    private fun workout(startRaw: Long, tlv: String = "0102") =
        Workout(startRaw, 7, Protocol.workoutLocalStart(startRaw), 1800, 2500, 150000, 50, 300, 120, 90, 150, 80, 3000, tlv)

    @Test
    fun `workouts upsert on start_raw and take their HR series`() {
        val s = make()
        val d = s.device()
        val a = 849_000_000L
        val b = 849_100_000L
        assertNull(s.extra.newestWorkoutStartRaw(d))
        assertEquals(UpsertStats(new = 2, collided = 1), s.extra.addWorkouts(d, null, listOf(workout(a), workout(b), workout(b)), zone))
        assertEquals(UpsertStats(unchanged = 2), s.extra.addWorkouts(d, null, listOf(workout(a), workout(b)), zone))
        assertEquals(UpsertStats(changed = 1, unchanged = 1), s.extra.addWorkouts(d, null, listOf(workout(a, "0103"), workout(b)), zone))
        assertEquals(b, s.extra.newestWorkoutStartRaw(d))
        assertEquals(listOf(7 to a, 7 to b), s.extra.workoutsWithoutHr(d))

        assertEquals(3, s.extra.addWorkoutHr(d, WorkoutHr(a, 7, 60, listOf(100, 110, 120)), zone))
        assertEquals(0, s.extra.addWorkoutHr(d, WorkoutHr(123L, 7, 60, listOf(100)), zone))
        assertEquals(listOf(7 to b), s.extra.workoutsWithoutHr(d))
        val recent = s.extraReader.recentWorkouts(d, 10)
        assertEquals(listOf(b, a), recent.map { it.startRaw })
        assertTrue(recent[1].hrFetched)
        assertEquals(3, recent[1].hrSamples)
        assertEquals(UtcTime.localToUtc(Protocol.workoutLocalStart(a), zone).first, recent[1].startUtc)
        // re-fetching the series replaces it
        assertEquals(2, s.extra.addWorkoutHr(d, WorkoutHr(a, 7, 60, listOf(100, 110)), zone))
        assertEquals(2, s.extraReader.recentWorkouts(d, 10)[1].hrSamples)
    }

    // ------------------------------------------------------------- sport sessions

    private fun status(elapsed: Int, steps: Int) = SportStatus(7, 1, elapsed, 110, steps, steps / 2, steps * 40, "78")

    @Test
    fun `sport ticks are deduplicated on elapsed_s`() {
        val s = make()
        val d = s.device()
        val id = s.extra.startSportSession(d, 7, "2026-12-04T10:00:00Z", null)
        assertTrue(s.extra.addSportTick(id, status(10, 20)))
        assertFalse(s.extra.addSportTick(id, status(10, 20)))
        assertTrue(s.extra.addSportTick(id, status(20, 40)))
        s.extra.finishSportSession(id, "2026-12-04T10:01:00Z", "user_stop")
        val second = s.extra.startSportSession(d, 7, "2026-12-04T11:00:00Z", 5L)
        assertTrue(second != id)
        assertTrue(s.extra.addSportTick(second, status(10, 20)), "the key is per session")
    }

    // ------------------------------------------------------------- identity, totals, status, cursors

    @Test
    fun `device info is written only when the value changes`() {
        val s = make()
        val d = s.device()
        assertNull(s.extra.latestDeviceInfo(d, "fw_93"))
        assertTrue(s.extra.recordDeviceInfo(d, "2026-12-04T10:00:00Z", "fw_93", "3.00.03", "93"))
        assertFalse(s.extra.recordDeviceInfo(d, "2026-12-04T10:01:00Z", "fw_93", "3.00.03", "93"))
        assertTrue(s.extra.recordDeviceInfo(d, "2026-12-04T10:02:00Z", "fw_93", "3.00.04", "93"))
        assertTrue(s.extra.recordDeviceInfo(d, "2026-12-04T10:03:00Z", "fw_93", "3.00.03", "93"))
        assertTrue(s.extra.recordDeviceInfo(d, "2026-12-04T10:03:00Z", "model_9e", "R09", null), "kinds are separate")
        assertEquals("3.00.03", s.extra.latestDeviceInfo(d, "fw_93"))
    }

    @Test
    fun `today totals append and device status keeps the newest per source`() {
        val s = make()
        val d = s.device()
        val day = LocalDate.parse("2026-12-04")
        s.extra.addTodayTotals(d, "2026-12-04T10:00:00Z", day, "48", TodayTotals(1000, 50000, 700, 12, "48"))
        s.extra.addTodayTotals(d, "2026-12-04T10:01:00Z", day, "7312", TodayTotals(1000, 50000, 700, null, "7312"))
        assertEquals(2, s.totalsCount())
        val latest = assertNotNull(s.extraReader.latestTodayTotals(d))
        assertEquals("7312", latest.source)
        assertNull(latest.activeMin)
        assertEquals("2026-12-04", latest.localDate)

        s.extra.addDeviceStatus(d, null, "2026-12-04T10:00:00Z", "03", DeviceStatus(80, false, null, null, null, null, null, null, "03"))
        s.extra.addDeviceStatus(d, null, "2026-12-04T10:05:00Z", "a0", DeviceStatus(79, true, 4012, 1, 2, 3, 4, 5, "a0"))
        assertEquals(79, s.extraReader.latestDeviceStatus(d)?.percent)
        assertEquals(true, s.extraReader.latestDeviceStatus(d)?.charging)
        assertEquals(4012, s.extraReader.latestDeviceStatus(d, "a0")?.millivolts)
        assertEquals(false, s.extraReader.latestDeviceStatus(d, "03")?.charging)
        assertNull(s.extraReader.latestDeviceStatus(d, "730c"))
    }

    @Test
    fun `sync state is replaced, meta is a map, settings are logged`() {
        val s = make()
        val d = s.device()
        assertNull(s.extra.syncState(d, "regular"))
        s.extra.setSyncState(d, "regular", "2026-12-04T10:00:00Z", null)
        s.extra.setSyncState(d, "regular", "2026-12-04T11:00:00Z", "v")
        s.extra.setSyncState(d, "full", "2026-12-01T11:00:00Z", null)
        assertEquals(dev.ringlab.app.data.SyncStateRow("regular", "2026-12-04T11:00:00Z", "v"), s.extra.syncState(d, "regular"))
        assertEquals("2026-12-01T11:00:00Z", s.extra.syncState(d, "full")?.lastOkUtc)

        assertNull(s.extra.meta("last_reset_suspected"))
        s.extra.setMeta("last_reset_suspected", "a")
        s.extra.setMeta("last_reset_suspected", "b")
        assertEquals("b", s.extra.meta("last_reset_suspected"))

        s.extra.logSettingSnapshot(d, "2026-12-04T10:00:00Z", "app_gestures", "write", "{\"enabled\":true}", null)
    }

    @Test
    fun `gesture events come back newest first with their ids`() {
        val s = make()
        val d = s.device()
        val ids = (1..3).map {
            s.extra.addGestureEvent(GestureEventRow(d, "2026-12-04T10:00:0${it}Z", "tap", "73", "single", "pkg", "media.next", "app10", "ok", 40L + it))
        }
        assertEquals(3, ids.toSet().size)
        val recent = s.extra.recentGestureEvents(2)
        assertEquals(listOf(ids[2], ids[1]), recent.map { it.id })
        assertEquals("2026-12-04T10:00:03Z", recent[0].tUtc)
        assertEquals(43L, recent[0].latencyMs)
        s.extra.addGestureEvent(GestureEventRow(null, "2026-12-04T10:00:09Z", "system", null, null, null, null, null, "note:reset", null))
        assertNull(s.extra.recentGestureEvents(1).single().deviceId)
    }

    // ------------------------------------------------------------- quality

    @Test
    fun `samples get their quality, markQuality flags them after saving`() {
        val s = make()
        val d = s.device()
        val starts = (0 until 4).map { t("2026-12-04T10:00:0$it") }
        val samples = starts.mapIndexed { i, st -> Sample("hr_live", st, 1, if (i < 3) 70.0 else 71.0) } +
            Sample("hr", t("2026-12-04T09:00"), 300, 45.0)
        s.store.addSamples(d, null, samples, zone)
        fun utc(x: LocalDateTime) = UtcTime.localToUtc(x, zone).first
        assertEquals("measured", s.qualityOf("hr_live", utc(starts[0])))
        assertEquals("may_be_estimated", s.qualityOf("hr", utc(t("2026-12-04T09:00"))))

        val flag = QualityFlag(Quality.MAY_BE_ESTIMATED, DataQuality.REASON_FROZEN)
        assertEquals(3, s.extra.markQuality(d, "hr_live", starts.take(3) + t("2026-12-04T23:00"), zone, flag))
        assertEquals(listOf("may_be_estimated", "may_be_estimated", "may_be_estimated", "measured"), starts.map { s.qualityOf("hr_live", utc(it)) })
        // re-saving the same values keeps the flag; a changed value is classified again
        s.store.addSamples(d, null, samples, zone)
        assertEquals("may_be_estimated", s.qualityOf("hr_live", utc(starts[0])))
        s.store.addSamples(d, null, listOf(Sample("hr_live", starts[0], 1, 72.0)), zone)
        assertEquals("measured", s.qualityOf("hr_live", utc(starts[0])))
        assertEquals("may_be_estimated", s.reader.latestSamples(d, "hr", 1).single().quality)
    }

    // ------------------------------------------------------------- summaries

    @Test
    fun `a merged nap record with a gap counts two naps and only their minutes`() {
        val s = make()
        val d = s.device()
        // 10:00–10:30 nap, 4 h 30 min gap, 15:00–15:40 nap: one record from the ring.
        s.store.addSleep(
            d, null,
            listOf(night("2026-12-04T10:00", "2026-12-04T15:40", kind = "nap", stages = listOf("light" to 30, "gap" to 270, "light" to 25, "awake" to 5, "deep" to 10))),
            zone,
        )
        val day = Summaries.daily(s.reader, d, java.time.LocalDate.parse("2026-12-04"), java.time.LocalDateTime.parse("2026-12-04T20:00"))
        assertEquals(2, day.napCount)
        assertEquals(65, day.napMinutes)
    }

    @Test
    fun `the daily summary keeps naps apart and counts flagged readings`() {
        val s = make()
        val d = s.device()
        s.store.addSleep(
            d, null,
            listOf(night("2026-12-03T23:00", "2026-12-04T07:00"), night("2026-12-04T14:00", "2026-12-04T14:40", kind = "nap")),
            zone,
        )
        s.store.addSamples(
            d, null,
            listOf(
                Sample("hr", t("2026-12-04T09:00"), 300, 45.0),
                Sample("hr", t("2026-12-04T09:05"), 300, 60.0),
                Sample("hr", t("2026-12-04T09:10"), 300, 62.0),
            ),
            zone,
        )
        val day = Summaries.daily(s.reader, d, java.time.LocalDate.parse("2026-12-04"), java.time.LocalDateTime.parse("2026-12-04T20:00"))
        val sleep = assertNotNull(day.sleep)
        assertEquals(1, sleep.sessions)
        assertEquals(480, sleep.minutesTotal)
        assertEquals(1, day.napCount)
        assertEquals(40, day.napMinutes)
        assertEquals(3, day.hrCount)
        assertEquals(1, day.hrMayBeEstimated)
        val text = Summaries.format(day)
        assertTrue("(3 readings, 1 may be estimated)" in text, text)
        assertTrue("Naps:       1, 0 h 40 min" in text, text)
        assertTrue("Sleep:      23:00 -> 07:00" in text, text)
    }
}

class MemoryExtraStoreContractTest : ExtraStoreContract() {
    override fun subject(): StoreSubject {
        val m = MemoryExtraStore()
        return StoreSubject(
            store = m, reader = m, extra = m, extraReader = m,
            sleepRows = {
                m.sleepRows.map { SleepRowView(it.startUtc, it.kind, it.wakeDate, it.source, it.stages.size, it.fw()) }
            },
            totalsCount = { m.totalsRows.size },
            qualityOf = { metric, start -> m.base.samples.values.firstOrNull { it.metric == metric && it.startUtc == start }?.quality },
        )
    }
}

class SqlExtraStoreContractTest : ExtraStoreContract() {
    override fun subject(): StoreSubject {
        val exec = JdbcSqlExec.appDatabase()
        val sql = SqlRingStore(exec)
        return StoreSubject(
            store = sql, reader = sql, extra = sql, extraReader = sql,
            sleepRows = {
                exec.query(
                    "SELECT start_utc, kind, wake_date, source, (SELECT COUNT(*) FROM sleep_stages WHERE session_id = s.id)," +
                        " state, segments, hr_baseline, fw_total_min, fw_deep_min, fw_light_min, fw_awake_min" +
                        " FROM sleep_sessions s ORDER BY id",
                ).map { r ->
                    SleepRowView(
                        r[0] as String, r[1] as String, r[2] as String, r[3] as String?, (r[4] as Long).toInt(),
                        r.subList(5, 12).map { (it as Long?)?.toInt() },
                    )
                }
            },
            totalsCount = { (exec.query("SELECT COUNT(*) FROM today_totals").single()[0] as Long).toInt() },
            qualityOf = { metric, start ->
                exec.query("SELECT quality FROM samples WHERE metric = ? AND start_utc = ?", listOf(metric, start)).firstOrNull()?.get(0) as String?
            },
            close = { exec.conn.close() },
        )
    }

    @Test
    fun `settings snapshots and legacy setting rows land in settings_log`() {
        val exec = JdbcSqlExec.appDatabase()
        val sql = SqlRingStore(exec)
        val d = sql.upsertDevice("AA", null, null, null, null)
        sql.logSettingSnapshot(d, "2026-12-04T10:00:00Z", "tap_mode", "readback", "{\"mode\":10}", "3b0101")
        sql.logSetting(d, "hr", true, 5, "16")
        assertEquals(
            listOf<List<Any?>>(
                listOf("tap_mode", "readback", "{\"mode\":10}", "3b0101", null),
                listOf("hr", "read", null, "16", 1L),
            ),
            exec.query("SELECT kind, action, value_json, raw_hex, enabled FROM settings_log ORDER BY rowid"),
        )
        exec.conn.close()
    }

    @Test
    fun `sample rows carry quality, reason and source`() {
        val exec = JdbcSqlExec.appDatabase()
        val sql = SqlRingStore(exec)
        val d = sql.upsertDevice("AA", null, null, null, null)
        sql.addSamples(
            d, null,
            listOf(Sample("skin_temp_c", LocalDateTime.parse("2026-12-04T10:00"), 1800, 36.1), Sample("steps", LocalDateTime.parse("2026-12-04T10:00"), 3600, 10.0)),
            ZoneOffset.UTC,
        )
        assertEquals(
            listOf<List<Any?>>(
                listOf("skin_temp_c", "may_be_estimated", "no reading by 50 s", "25|73"),
                listOf("steps", "measured", null, "12|43"),
            ),
            exec.query("SELECT metric, quality, quality_reason, source FROM samples ORDER BY metric"),
        )
        exec.conn.close()
    }
}
