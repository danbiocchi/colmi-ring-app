package dev.ringlab.app.data

import dev.ringlab.app.JdbcSqlExec
import dev.ringlab.app.MemoryExtraStore
import dev.ringlab.app.sensors.RawRow
import dev.ringlab.core.DeviceStatus
import dev.ringlab.core.Quality
import dev.ringlab.core.QualityFlag
import dev.ringlab.core.Sample
import dev.ringlab.core.SleepSession
import dev.ringlab.core.SleepStage
import dev.ringlab.core.SportStatus
import dev.ringlab.core.Workout
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.ScienceTags
import dev.ringlab.core.science.ValueTag
import kotlinx.datetime.LocalDateTime
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A science store under test plus the ordinary store interfaces that fill its source tables. */
class ScienceSubject(
    val science: ScienceStore,
    val ring: RingStore,
    val extra: RingExtraStore,
    val addRaw: (deviceId: Long, rows: List<RawRow>) -> Unit,
    val provAlgo: (deviceId: Long, metric: String, startUtc: String) -> String?,
    /** Make every sample look as the Python tool writes it (no provenance stored). */
    val forgetProvenance: () -> Unit,
    val close: () -> Unit = {},
)

/** The same cases against [SqlScienceStore] (sqlite-jdbc) and [MemoryScienceStore]. */
abstract class ScienceStoreContract {
    abstract fun subject(clock: () -> String): ScienceSubject

    private val made = mutableListOf<ScienceSubject>()
    private var tick = 0

    private fun make(): ScienceSubject = subject { "2026-12-04T12:00:%02d.000000Z".format(tick++ % 60) }.also { made.add(it) }

    @AfterEach
    fun closeAll() = made.forEach { it.close() }

    private val utc = ZoneOffset.UTC
    private fun t(text: String) = LocalDateTime.parse(text)

    private fun ScienceSubject.device(address: String = "AA") = ring.upsertDevice(address, null, null, null, null)

    private fun ScienceSubject.put(d: Long, metric: String, start: String, value: Double, duration: Int = 300) =
        ring.addSamples(d, null, listOf(Sample(metric, t(start), duration, value)), utc)

    // ------------------------------------------------------------- samples and provenance

    @Test
    fun `fillMissingProvenance tags every untagged row by the context-free rules and only once`() {
        val s = make()
        val d = s.device()
        val other = s.device("BB")
        s.put(d, "hr", "2026-12-01T10:00", 62.0)
        s.put(d, "hr", "2026-12-01T10:05", 45.0)
        s.put(d, "hrv", "2026-12-01T10:00", 40.0, 1800)
        s.put(d, "steps", "2026-12-01T10:00", 300.0, 3600)
        s.put(d, "skin_temp_c", "2026-12-01T10:00", 36.1, 1800)
        s.put(d, "hr_live", "2026-12-01T10:00:01", 70.0, 1)
        s.put(d, "hr_live", "2026-12-01T10:00:02", 70.0, 1)
        s.put(other, "hr", "2026-12-01T10:00", 60.0)
        s.extra.markQuality(d, "hr_live", listOf(t("2026-12-01T10:00:02")), utc, QualityFlag(Quality.MAY_BE_ESTIMATED, "frozen"))
        s.forgetProvenance()

        assertEquals(7, s.science.fillMissingProvenance(d))
        assertEquals(0, s.science.fillMissingProvenance(d), "a second pass finds nothing to do")
        val rows = s.science.samples(d, "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z", setOf("hr", "hrv", "steps", "skin_temp_c", "hr_live"))
            .associate { (it.metric to it.startUtc) to it }
        assertEquals(Provenance.RING_REPORTED.key, rows.getValue("hr" to "2026-12-01T10:00:00Z").provenance)
        assertEquals("B", rows.getValue("hr" to "2026-12-01T10:00:00Z").grade)
        assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_HR_BAND), rows.getValue("hr" to "2026-12-01T10:05:00Z").tag)
        assertEquals(Provenance.VENDOR_SYNTHETIC, rows.getValue("hrv" to "2026-12-01T10:00:00Z").tag.provenance)
        assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.C, null), rows.getValue("steps" to "2026-12-01T10:00:00Z").tag)
        assertEquals(ScienceTags.R_TEMP_FALLBACK, rows.getValue("skin_temp_c" to "2026-12-01T10:00:00Z").provReason)
        assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.B, null), rows.getValue("hr_live" to "2026-12-01T10:00:01Z").tag)
        assertEquals(ScienceTags.FROZEN, rows.getValue("hr_live" to "2026-12-01T10:00:02Z").tag)
        // the other device is untouched until its own pass
        assertNull(s.science.samples(other, "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z", setOf("hr")).single().provenance)
        assertEquals(1, s.science.fillMissingProvenance(other))
    }

    @Test
    fun `setTags changes the tag and prov_algo of existing rows only, never the value`() {
        val s = make()
        val d = s.device()
        s.put(d, "hr", "2026-12-01T10:00", 45.0)
        s.put(d, "hr", "2026-12-01T10:05", 97.0)
        val ok = ValueTag(Provenance.RING_REPORTED, Grade.B, "corroborated by live readings")
        val n = s.science.setTags(
            d, "hr",
            listOf("2026-12-01T10:00:00Z" to ok, "2026-12-01T23:00:00Z" to ok),
            "vs1",
        )
        assertEquals(1, n, "a start with no row is skipped")
        val rows = s.science.samples(d, "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z", setOf("hr"))
        assertEquals(listOf(45.0, 97.0), rows.map { it.value })
        assertEquals(ok, rows[0].tag)
        assertEquals("vs1", s.provAlgo(d, "hr", "2026-12-01T10:00:00Z"))
        assertEquals(ScienceTags.R_HR_BAND, rows[1].tag.reason)
        assertNull(s.provAlgo(d, "hr", "2026-12-01T10:05:00Z"))
        // A new value from the ring: re-tagged from its value, the screen looks again.
        s.put(d, "hr", "2026-12-01T10:00", 70.0)
        val again = s.science.samples(d, "2026-12-01T10:00:00Z", "2026-12-01T10:00:01Z", setOf("hr")).single()
        assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.B, null), again.tag)
        assertNull(s.provAlgo(d, "hr", "2026-12-01T10:00:00Z"))
    }

    @Test
    fun `setValueTags writes only while the row still holds the value the tag was computed for`() {
        val s = make()
        val d = s.device()
        s.put(d, "hr", "2026-12-01T10:00", 45.0)
        s.put(d, "hr", "2026-12-01T10:05", 97.0)
        // The engine reads both rows and screens them ...
        val read = s.science.samples(d, "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z", setOf("hr"))
        val ok = ValueTag(Provenance.RING_REPORTED, Grade.B, "corroborated by live readings")
        val updates = read.map { TagUpdate(it.startUtc, it.value, ok) } + TagUpdate("2026-12-01T23:00:00Z", 60.0, ok)
        // ... then a sync stores a new value at 10:00 before the engine writes.
        s.put(d, "hr", "2026-12-01T10:00", 70.0)
        assertEquals(1, s.science.setValueTags(d, "hr", updates, "vs1"), "the changed row and the missing row are skipped")
        val rows = s.science.samples(d, "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z", setOf("hr"))
        assertEquals(listOf(70.0, 97.0), rows.map { it.value })
        assertEquals(ScienceTags.initial("hr", 70.0), rows[0].tag, "the new value keeps the tag addSamples gave it")
        assertNull(s.provAlgo(d, "hr", "2026-12-01T10:00:00Z"))
        assertEquals(ok, rows[1].tag)
        assertEquals("vs1", s.provAlgo(d, "hr", "2026-12-01T10:05:00Z"))
        // The same tags again: nothing differs, nothing is written.
        assertEquals(0, s.science.setValueTags(d, "hr", updates, "vs1"))
        // A new algorithm version rewrites the matching row even with the same tag.
        assertEquals(1, s.science.setValueTags(d, "hr", updates, "vs2"))
        assertEquals("vs2", s.provAlgo(d, "hr", "2026-12-01T10:05:00Z"))
    }

    @Test
    fun `setValueTags and setTags cover more rows than one batch and skip unchanged tags`() {
        val s = make()
        val d = s.device()
        val n = ScienceStore.TAG_BATCH * 2 + 50
        val samples = List(n) { i ->
            val at = java.time.LocalDateTime.of(2026, 11, 20, 0, 0).plusMinutes(5L * i)
            Sample("hr", LocalDateTime.parse(at.toString()), 300, 60.0 + i % 20)
        }
        s.ring.addSamples(d, null, samples, utc)
        val read = s.science.samples(d, "2026-11-01T00:00:00Z", "2026-12-31T00:00:00Z", setOf("hr"))
        assertEquals(n, read.size)
        val ok = ValueTag(Provenance.RING_REPORTED, Grade.B, "corroborated by live readings")
        assertEquals(n, s.science.setValueTags(d, "hr", read.map { TagUpdate(it.startUtc, it.value, ok) }, "vs1"))
        assertEquals(0, s.science.setValueTags(d, "hr", read.map { TagUpdate(it.startUtc, it.value, ok) }, "vs1"))
        val x = ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, "test")
        assertEquals(n, s.science.setTags(d, "hr", read.map { it.startUtc to x }, "vs1"))
        assertEquals(0, s.science.setTags(d, "hr", read.map { it.startUtc to x }, "vs1"))
        assertTrue(s.science.samples(d, "2026-11-01T00:00:00Z", "2026-12-31T00:00:00Z", setOf("hr")).all { it.tag == x })
    }

    @Test
    fun `samples returns only the named metrics in the half-open span, by start`() {
        val s = make()
        val d = s.device()
        s.put(d, "hr", "2026-12-01T10:05", 60.0)
        s.put(d, "hr", "2026-12-01T10:00", 61.0)
        s.put(d, "steps", "2026-12-01T10:00", 100.0, 3600)
        s.put(d, "hr_live", "2026-12-01T10:01", 70.0, 1)
        s.put(d, "hr", "2026-12-01T11:00", 62.0)
        val got = s.science.samples(d, "2026-12-01T10:00:00Z", "2026-12-01T11:00:00Z", setOf("hr", "steps"))
        assertEquals(
            listOf("hr" to "2026-12-01T10:00:00Z", "steps" to "2026-12-01T10:00:00Z", "hr" to "2026-12-01T10:05:00Z"),
            got.map { it.metric to it.startUtc },
        )
        assertTrue(s.science.samples(d, "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z", emptySet()).isEmpty())
    }

    @Test
    fun `liveHrAround returns only hr_live rows inside the merged windows`() {
        val s = make()
        val d = s.device()
        for (m in listOf("09:40", "09:54", "09:55", "10:00", "10:07", "10:09", "10:30", "10:44", "10:45", "11:00")) {
            s.put(d, "hr_live", "2026-12-01T$m", 70.0, 1)
        }
        s.put(d, "hr", "2026-12-01T10:00", 45.0)
        // windows 09:55–10:05 and 10:00–10:10 merge; 10:40–10:50 stands alone
        val got = s.science.liveHrAround(d, listOf("2026-12-01T10:05:00Z", "2026-12-01T10:45:00Z", "2026-12-01T10:00:00Z"), 5)
        assertEquals(
            listOf("09:55", "10:00", "10:07", "10:09", "10:44", "10:45").map { "2026-12-01T$it:00Z" },
            got.map { it.startUtc },
        )
        assertTrue(got.all { it.metric == "hr_live" })
        assertTrue(s.science.liveHrAround(d, emptyList(), 5).isEmpty())
    }

    @Test
    fun `sampleDayRange gives local days from each row's own offset`() {
        val s = make()
        val d = s.device()
        assertNull(s.science.sampleDayRange(d))
        val zone = ZoneOffset.ofHours(-5)
        s.ring.addSamples(d, null, listOf(Sample("hr", t("2026-11-30T21:00"), 300, 60.0)), zone) // 02:00Z on 12-01
        s.ring.addSamples(d, null, listOf(Sample("steps", t("2026-12-03T08:00"), 3600, 60.0)), zone)
        assertEquals("2026-11-30" to "2026-12-03", s.science.sampleDayRange(d))
    }

    @Test
    fun `firmwareHistory reads dis_fw as SyncEngine writes it, fw_93 only without any dis_fw row`() {
        val s = make()
        val d = s.device()
        val e = s.device("BB")
        s.extra.recordDeviceInfo(d, "2026-12-01T10:00:00Z", "fw_93", "RY02_1.00.10", null)
        s.extra.recordDeviceInfo(d, "2026-12-01T10:00:01Z", "dis_hw", "R09_V1.0", null)
        s.extra.recordDeviceInfo(d, "2026-12-01T10:00:02Z", "model_9e", "R09", null)
        s.extra.recordDeviceInfo(d, "2026-12-01T10:00:03Z", ScienceStore.KIND_FW, "RY02_3.00.06_250117", null)
        s.extra.recordDeviceInfo(d, "2026-12-03T10:00:00Z", ScienceStore.KIND_FW, "RY02_3.00.10_250601", null)
        s.extra.recordDeviceInfo(d, "2026-12-03T10:00:01Z", "firmware", "something else", null)
        assertEquals(
            listOf("2026-12-01T10:00:03Z" to "RY02_3.00.06_250117", "2026-12-03T10:00:00Z" to "RY02_3.00.10_250601"),
            s.science.firmwareHistory(d),
        )
        s.extra.recordDeviceInfo(e, "2026-12-01T10:00:00Z", "fw_93", "A", null)
        s.extra.recordDeviceInfo(e, "2026-12-02T10:00:00Z", "dis_hw", "H", null)
        s.extra.recordDeviceInfo(e, "2026-12-02T10:00:00Z", "fw_93", "B", null)
        assertEquals(listOf("2026-12-01T10:00:00Z" to "A", "2026-12-02T10:00:00Z" to "B"), s.science.firmwareHistory(e))
        assertTrue(s.science.firmwareHistory(99).isEmpty())
    }

    @Test
    fun `charging times, vendor sleep and workout spans`() {
        val s = make()
        val d = s.device()
        fun status(t: String, charging: Boolean?) =
            s.extra.addDeviceStatus(d, null, t, "03", DeviceStatus(50, charging, null, null, null, null, null, null, "03"))
        status("2026-12-01T09:00:00Z", true)
        status("2026-12-01T09:30:00Z", false)
        status("2026-12-01T10:00:00Z", null)
        status("2026-12-01T11:00:00Z", true)
        status("2026-12-02T11:00:00Z", true)
        assertEquals(listOf("2026-12-01T09:00:00Z", "2026-12-01T11:00:00Z"), s.science.chargingTimes(d, "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z"))

        val stage = { start: String, min: Int -> SleepStage("light", t(start), min) }
        s.ring.addSleep(
            d, null,
            listOf(
                SleepSession(t("2026-11-30T23:00"), t("2026-12-01T07:00"), listOf(stage("2026-11-30T23:00", 480))),
                SleepSession(t("2026-12-01T14:00"), t("2026-12-01T14:40"), listOf(stage("2026-12-01T14:00", 40)), "nap"),
                SleepSession(t("2026-12-01T23:30"), t("2026-12-02T06:30"), emptyList()),
            ),
            utc,
        )
        val sleep = s.science.vendorSleep(d, "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z")
        assertEquals(listOf("main" to "2026-12-01T07:00:00Z", "nap" to "2026-12-01T14:40:00Z"), sleep.map { it.kind to it.endUtc })
        assertEquals(1, sleep[0].stages.size)
        assertEquals(480, sleep[0].stages[0].minutes)

        s.extra.addWorkouts(
            d, null,
            listOf(
                Workout(1L, 7, t("2026-12-01T08:00"), 1800, null, null, null, null, null, null, null, null, null, "aa"),
                Workout(2L, 7, t("2026-12-01T12:00"), null, null, null, null, null, null, null, null, null, null, "bb"),
                Workout(3L, 7, t("2026-12-02T08:00"), 600, null, null, null, null, null, null, null, null, null, "cc"),
            ),
            utc,
        )
        val sport = s.extra.startSportSession(d, 4, "2026-12-01T17:00:00Z", null)
        s.extra.addSportTick(sport, SportStatus(4, 1, 900, 120, 10, 10, 10, "x"))
        val open = s.extra.startSportSession(d, 4, "2026-12-01T19:00:00Z", null)
        s.extra.addSportTick(open, SportStatus(4, 1, 60, 120, 10, 10, 10, "x"))
        s.extra.finishSportSession(open, "2026-12-01T19:20:00Z", "stopped")
        s.extra.startSportSession(d, 4, "2026-12-01T20:00:00Z", null) // no end, no tick: left out
        assertEquals(
            listOf(
                "2026-12-01T08:00:00Z" to "2026-12-01T08:30:00Z",
                "2026-12-01T17:00:00Z" to "2026-12-01T17:15:00Z",
                "2026-12-01T19:00:00Z" to "2026-12-01T19:20:00Z",
            ),
            s.science.workoutSpans(d, "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z"),
        )
        // overlap, not containment
        assertEquals(listOf("2026-12-01T08:00:00Z" to "2026-12-01T08:30:00Z"), s.science.workoutSpans(d, "2026-12-01T08:29:00Z", "2026-12-01T09:00:00Z"))
    }

    @Test
    fun `raw sessions split on a gap over 60 s and raw samples keep their fields`() {
        val s = make()
        val d = s.device()
        fun row(t: String, kind: String, ms: Long, fields: Map<String, Number>) = RawRow(t, ms, kind, "00", fields)
        s.addRaw(
            d,
            listOf(
                row("2026-12-01T10:00:00.000Z", "ppg", 0, mapOf("raw" to 1000)),
                row("2026-12-01T10:00:01.000Z", "accel", 1000, mapOf("g" to 1.25)),
                row("2026-12-01T10:01:01.000Z", "ppg", 61000, mapOf("raw" to 1001)), // 60 s later: same session
                row("2026-12-01T10:02:02.000Z", "ppg", 0, mapOf("raw" to 1002)), // 61 s later: new session
                row("2026-12-01T10:02:03.000Z", "mark", 1000, emptyMap()),
            ),
        )
        assertEquals(
            listOf(
                RawSessionInfo("2026-12-01T10:00:00.000Z", "2026-12-01T10:01:01.000Z", 3, mapOf("ppg" to 2, "accel" to 1)),
                RawSessionInfo("2026-12-01T10:02:02.000Z", "2026-12-01T10:02:03.000Z", 2, mapOf("ppg" to 1, "mark" to 1)),
            ),
            s.science.rawSessions(d),
        )
        assertEquals(
            listOf(
                RawSampleRow("2026-12-01T10:00:01.000Z", 1000, "accel", mapOf("g" to 1.25)),
                RawSampleRow("2026-12-01T10:01:01.000Z", 61000, "ppg", mapOf("raw" to 1001.0)),
            ),
            s.science.rawSamples(d, "2026-12-01T10:00:00.500Z", "2026-12-01T10:02:00Z"),
        )
        assertTrue(s.science.rawSessions(99).isEmpty())
    }

    // ------------------------------------------------------------- derived caches

    private fun nightly(d: Long, day: String, metric: String, value: Double?, status: String = "ok") = NightlyRow(
        d, day, metric, value, null, 30, 0.9, Provenance.RING_REPORTED.key, "B", status, null, "nhr1", "{\"a\":1}", "2026-12-04T00:00:00Z",
    )

    @Test
    fun `nightly rows upsert on device, day and metric`() {
        val s = make()
        val d = s.device()
        s.science.putNightly(listOf(nightly(d, "2026-12-02", "rhr_night", 55.0), nightly(d, "2026-12-01", "rhr_night", 54.0)))
        s.science.putNightly(listOf(nightly(d, "2026-12-02", "rhr_night", 56.0), nightly(d, "2026-12-02", "sleep_tib_min", null, "no_data")))
        s.science.putNightly(emptyList())
        assertEquals(listOf(54.0, 56.0), s.science.nightly(d, "rhr_night", "2026-12-01", "2026-12-02").map { it.value })
        assertEquals(listOf(56.0), s.science.nightly(d, "rhr_night", "2026-12-02", "2026-12-09").map { it.value })
        val on = s.science.nightlyOn(d, "2026-12-02")
        assertEquals(listOf("rhr_night", "sleep_tib_min"), on.map { it.metric })
        assertEquals(nightly(d, "2026-12-02", "sleep_tib_min", null, "no_data"), on[1])
        assertTrue(s.science.nightlyOn(d + 1, "2026-12-02").isEmpty())
    }

    @Test
    fun `baselines upsert on device, metric and day`() {
        val s = make()
        val d = s.device()
        val row = BaselineRow(d, "rhr_night", "2026-12-02", 55.0, 2.1, 1.5, 20, "provisional", true, "2026-11-01", "bl1", "t")
        s.science.putBaseline(row)
        assertEquals(row, s.science.baseline(d, "rhr_night", "2026-12-02"))
        s.science.putBaseline(row.copy(median = 56.0, madFloor = false, state = "established", epochStart = null))
        assertEquals(row.copy(median = 56.0, madFloor = false, state = "established", epochStart = null), s.science.baseline(d, "rhr_night", "2026-12-02"))
        assertNull(s.science.baseline(d, "rhr_night", "2026-12-03"))
    }

    @Test
    fun `replaceGaps deletes cached gaps starting in the span first, gaps reads overlaps`() {
        val s = make()
        val d = s.device()
        val a = GapRow(d, "2026-12-01T01:00:00Z", "2026-12-01T03:00:00Z", "no_readings", "gp1")
        val b = GapRow(d, "2026-12-01T10:00:00Z", "2026-12-01T11:00:00Z", "charging", "gp1")
        val c = GapRow(d, "2026-12-02T10:00:00Z", "2026-12-02T11:00:00Z", "charging", "gp1")
        s.science.replaceGaps(d, "2026-12-01T00:00:00Z", "2026-12-03T00:00:00Z", listOf(a, b, c))
        assertEquals(listOf(a, b, c), s.science.gaps(d, "2026-12-01T00:00:00Z", "2026-12-03T00:00:00Z"))
        val b2 = b.copy(endUtc = "2026-12-01T12:00:00Z")
        s.science.replaceGaps(d, "2026-12-01T05:00:00Z", "2026-12-02T00:00:00Z", listOf(b2))
        assertEquals(listOf(a, b2, c), s.science.gaps(d, "2026-12-01T00:00:00Z", "2026-12-03T00:00:00Z"))
        s.science.replaceGaps(d, "2026-12-02T00:00:00Z", "2026-12-03T00:00:00Z", emptyList())
        assertEquals(listOf(a, b2), s.science.gaps(d, "2026-12-01T00:00:00Z", "2026-12-03T00:00:00Z"))
        // overlap: a gap that started before the span but runs into it is read
        assertEquals(listOf(a), s.science.gaps(d, "2026-12-01T02:00:00Z", "2026-12-01T04:00:00Z"))
        assertTrue(s.science.gaps(d, "2026-12-01T03:00:00Z", "2026-12-01T04:00:00Z").isEmpty())
    }

    @Test
    fun `gates upsert on device and gate`() {
        val s = make()
        val d = s.device()
        val g = GateRow(d, "raw_25hz", "locked", "{}", "t1", "auto", "cc1")
        s.science.putGate(g)
        s.science.putGate(GateRow(d, "baseline_rhr", "locked", "{}", "t1", "auto", null))
        s.science.putGate(g.copy(status = "passed", decidedBy = "owner"))
        assertEquals(listOf("baseline_rhr" to "locked", "raw_25hz" to "passed"), s.science.gates(d).map { it.gate to it.status })
        assertEquals("owner", s.science.gates(d)[1].decidedBy)
    }

    @Test
    fun `putBaselines and putGates write every row, an empty list writes nothing`() {
        val s = make()
        val d = s.device()
        val b1 = BaselineRow(d, "rhr_night", "2026-12-02", 55.0, 2.1, 1.5, 20, "provisional", true, null, "bl1", "t")
        val b2 = b1.copy(metric = "hrv_night", median = 40.0)
        s.science.putBaselines(emptyList())
        s.science.putBaselines(listOf(b1, b2))
        s.science.putBaselines(listOf(b1.copy(median = 56.0)))
        assertEquals(56.0, s.science.baseline(d, "rhr_night", "2026-12-02")?.median)
        assertEquals(b2, s.science.baseline(d, "hrv_night", "2026-12-02"))
        val g1 = GateRow(d, "raw_25hz", "locked", "{}", "t1", "auto", "cc1")
        val g2 = GateRow(d, "baseline_rhr", "passed", "{}", "t1", "auto", null)
        s.science.putGates(emptyList())
        s.science.putGates(listOf(g1, g2))
        s.science.putGates(listOf(g1.copy(status = "passed")))
        assertEquals(listOf("baseline_rhr" to "passed", "raw_25hz" to "passed"), s.science.gates(d).map { it.gate to it.status })
    }

    @Test
    fun `rawStamp follows the device's raw rows and rawSessions sees rows added later`() {
        val s = make()
        val d = s.device()
        fun row(t: String, ms: Long) = RawRow(t, ms, "ppg", "00", mapOf("raw" to 1000))
        assertEquals(RawStamp(0, null), s.science.rawStamp(d))
        s.addRaw(d, listOf(row("2026-12-01T10:00:00.000Z", 0), row("2026-12-01T10:00:01.000Z", 1000)))
        assertEquals(RawStamp(2, "2026-12-01T10:00:01.000Z"), s.science.rawStamp(d))
        assertEquals(listOf(2), s.science.rawSessions(d).map { it.rows })
        assertEquals(listOf(2), s.science.rawSessions(d).map { it.rows }, "a second read (cached in the SQL store) is the same")
        s.addRaw(d, listOf(row("2026-12-01T11:00:00.000Z", 0)))
        assertEquals(RawStamp(3, "2026-12-01T11:00:00.000Z"), s.science.rawStamp(d))
        assertEquals(listOf(2, 1), s.science.rawSessions(d).map { it.rows }, "a new row is seen at once")
        assertEquals(RawStamp(0, null), s.science.rawStamp(d + 1))
    }

    // ------------------------------------------------------------- user data

    @Test
    fun `epochs are unique on device, day and reason`() {
        val s = make()
        val d = s.device()
        assertTrue(s.science.addEpoch(d, "2026-12-03", "firmware changed"))
        assertFalse(s.science.addEpoch(d, "2026-12-03", "firmware changed"))
        assertTrue(s.science.addEpoch(d, "2026-12-03", "finger changed"))
        assertTrue(s.science.addEpoch(d, "2026-11-20", "firmware changed"))
        val e = s.science.epochs(d)
        assertEquals(listOf("2026-11-20", "2026-12-03", "2026-12-03"), e.map { it.startDay })
        assertEquals(listOf("firmware changed", "finger changed"), e.drop(1).map { it.reason })
        assertTrue(e.all { it.deviceId == d && it.createdUtc.isNotEmpty() })
        assertTrue(s.science.epochs(d + 1).isEmpty())
    }

    @Test
    fun `tags upsert on day and tag, keep their id, and are removed only by name`() {
        val s = make()
        s.science.putTag("2026-12-02", "alcohol", 2.0, null)
        s.science.putTag("2026-12-01", "illness", null, "cold")
        val id = s.science.tags("2026-12-02", "2026-12-02").single().id
        s.science.putTag("2026-12-02", "alcohol", 3.0, "wine")
        val again = s.science.tags("2026-12-02", "2026-12-02").single()
        assertEquals(id, again.id)
        assertEquals(3.0 to "wine", again.value to again.note)
        s.science.putTag("2026-12-02", "caffeine_late", null, null)
        assertEquals(
            listOf("2026-12-01" to "illness", "2026-12-02" to "alcohol", "2026-12-02" to "caffeine_late"),
            s.science.tags("2026-12-01", "2026-12-31").map { it.day to it.tag },
        )
        s.science.removeTag("2026-12-02", "alcohol")
        s.science.removeTag("2026-12-09", "alcohol")
        assertEquals(listOf("illness", "caffeine_late"), s.science.tags("2026-12-01", "2026-12-31").map { it.tag })
    }

    @Test
    fun `calibrations come back newest first and can be switched off`() {
        val s = make()
        val d = s.device()
        val a = s.science.addCalibration(CalibrationRow(deviceId = d, kind = "counted_walk", metric = "steps", day = "2026-12-01", tUtc = "2026-12-01T10:00:00Z", payloadJson = "{\"n\":1}"))
        val b = s.science.addCalibration(CalibrationRow(deviceId = d, kind = "counted_walk", metric = "steps", day = "2026-12-02", tUtc = "2026-12-02T10:00:00Z", payloadJson = "{\"n\":2}"))
        s.science.addCalibration(CalibrationRow(deviceId = d, kind = "step_ratio", metric = "steps", day = null, tUtc = "2026-12-02T10:00:00Z", payloadJson = "{}"))
        assertTrue(a != b)
        s.science.setCalibrationActive(a, false)
        val walks = s.science.calibrations(d, "counted_walk")
        assertEquals(listOf(b, a), walks.map { it.id })
        assertEquals(listOf(true, false), walks.map { it.active })
        assertEquals("{\"n\":2}", walks[0].payloadJson)
        assertEquals(1, s.science.calibrations(d, "step_ratio").size)
        assertTrue(s.science.calibrations(d + 1, "counted_walk").isEmpty())
    }

    @Test
    fun `imports upsert on source, metric, day and context`() {
        val s = make()
        fun imp(day: String, value: Double, context: String = "night", source: String = "Polar H10", metric: String = "rhr_night") =
            ImportRow(sourceDevice = source, sourceKind = "chest_strap", metric = metric, day = day, context = context, value = value,
                unit = "bpm", provenance = Provenance.EXTERNAL_IMPORT.key, batch = "b1", note = null, createdUtc = "t$value")
        assertTrue(s.science.putImport(imp("2026-12-01", 52.0)))
        assertTrue(s.science.putImport(imp("2026-12-01", 60.0, "morning")))
        assertTrue(s.science.putImport(imp("2026-12-01", 51.0, source = "Garmin")))
        assertTrue(s.science.putImport(imp("2026-11-30", 36.4, metric = "temp_nft", source = "logger")))
        val id = s.science.imports("rhr_night", "Polar H10").first { it.context == "night" }.id
        assertFalse(s.science.putImport(imp("2026-12-01", 53.0)))
        val updated = s.science.imports("rhr_night", "Polar H10").first { it.context == "night" }
        assertEquals(id, updated.id)
        assertEquals(53.0, updated.value)
        assertEquals("t52.0", updated.createdUtc, "an update keeps the created time")
        assertEquals(4, s.science.imports(null, null).size)
        assertEquals(listOf("2026-11-30"), s.science.imports("temp_nft", null).map { it.day })
        assertEquals(listOf(51.0), s.science.imports(null, "Garmin").map { it.value })
        s.science.removeImport(id)
        assertEquals(3, s.science.imports(null, null).size)
    }

    @Test
    fun `meta is shared with the ring store's app_meta`() {
        val s = make()
        assertNull(s.science.meta("science_fingerprint"))
        s.science.setMeta("science_fingerprint", "vs1+gp1")
        s.science.setMeta("science_fingerprint", "vs1+gp2")
        assertEquals("vs1+gp2", s.science.meta("science_fingerprint"))
        assertEquals("vs1+gp2", s.extra.meta("science_fingerprint"))
    }
}

class SqlScienceStoreContractTest : ScienceStoreContract() {
    override fun subject(clock: () -> String): ScienceSubject {
        val exec = JdbcSqlExec.appDatabase()
        val ring = SqlRingStore(exec)
        return ScienceSubject(
            science = SqlScienceStore(ring, clock = clock),
            ring = ring,
            extra = ring,
            addRaw = { d, rows -> ring.addRawSamples(d, rows) },
            provAlgo = { d, metric, start ->
                exec.query("SELECT prov_algo FROM samples WHERE device_id = ? AND metric = ? AND start_utc = ?", listOf(d, metric, start))
                    .firstOrNull()?.get(0) as String?
            },
            forgetProvenance = { exec.exec("UPDATE samples SET provenance = NULL, prov_reason = NULL, grade = NULL, prov_algo = NULL") },
            close = { exec.conn.close() },
        )
    }
}

class MemoryScienceStoreContractTest : ScienceStoreContract() {
    override fun subject(clock: () -> String): ScienceSubject {
        val m = MemoryExtraStore()
        val science = MemoryScienceStore(m, clock)
        return ScienceSubject(
            science = science,
            ring = m,
            extra = m,
            addRaw = { d, rows -> science.addRawSamples(d, rows) },
            provAlgo = science::provAlgo,
            forgetProvenance = { science.tagEntries.clear() },
        )
    }
}
