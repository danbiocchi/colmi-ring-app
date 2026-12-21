package dev.ringlab.app.data

import dev.ringlab.app.JdbcSqlExec
import dev.ringlab.core.FirmwareRules
import dev.ringlab.core.Sample
import dev.ringlab.core.science.ScienceTags
import dev.ringlab.core.SleepSession
import dev.ringlab.core.SleepStage
import dev.ringlab.core.Temperature
import kotlinx.datetime.LocalDateTime
import org.junit.jupiter.api.AfterEach
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The firmware 1.0 boundary in the SQL store (app v0.11): found from existing rows (device_info firmware strings,
 * sync_runs starts), rules by SAMPLE time, rows an older app version stored brought up to the 1.0 rules, no new
 * table or column, and a ring that never ran 1.0 untouched. Synthetic rows only.
 */
class Firmware10StoreTest {
    private val opened = mutableListOf<JdbcSqlExec>()

    @AfterEach
    fun closeAll() = opened.forEach { it.conn.close() }

    private val utc = ZoneOffset.UTC
    private val stock = "RT09CR2_3.00.03_260929"
    private val v1 = "RT09CR2_3.00.03_RL1.00"
    private fun t(text: String) = LocalDateTime.parse(text)

    private var clockNow = "2026-12-18T20:00:00Z"

    private fun store(): Pair<JdbcSqlExec, SqlRingStore> {
        val exec = JdbcSqlExec.appDatabase().also { opened += it }
        return exec to SqlRingStore(exec, clock = { clockNow })
    }

    private fun JdbcSqlExec.row(metric: String, startUtc: String): List<Any?> = query(
        "SELECT value, quality, quality_reason, provenance, prov_reason, grade FROM samples WHERE metric = ? AND start_utc = ?",
        listOf(metric, startUtc),
    ).single()

    private fun JdbcSqlExec.tables(): Set<String> = query("SELECT name FROM sqlite_master WHERE type = 'table'", emptyList()).map { it[0] as String }.toSet()

    /**
     * A typical case: syncs on stock firmware, the install at 23:04, a sync on 1.0 at 23:20. [noted]: the stock
     * runs noted the DIS string they read (app v0.11); without it (older app versions) they prove nothing.
     */
    private fun installed(ring: SqlRingStore, noted: Boolean = true): Long {
        val d = ring.upsertDevice("AA:BB:CC:DD:E0:01", "R09", "R09", "RT09CR2_V3.0", stock)
        clockNow = "2026-12-10T08:00:00Z"
        val first = ring.startSync(d, 0)
        if (noted) ring.recordRunFirmware(d, first, stock)
        ring.recordDeviceInfo(d, clockNow, "dis_fw", stock, null)
        clockNow = "2026-12-18T20:00:00Z"
        val last = ring.startSync(d, 0) // the last sync on stock firmware
        if (noted) ring.recordRunFirmware(d, last, stock)
        clockNow = "2026-12-18T23:20:00Z"
        ring.startSync(d, 0) // the first sync on 1.0 ...
        return d
    }

    private fun saw10(ring: SqlRingStore, d: Long) {
        ring.recordDeviceInfo(d, "2026-12-18T23:20:05Z", "dis_fw", v1, null) // ... stores the 1.0 string
    }

    @Test
    fun rowsAreTaggedByTheRuleOfTheirOwnTime() {
        val (exec, ring) = store()
        val d = installed(ring)
        saw10(ring, d)
        val samples = listOf(
            Sample("hr", t("2026-12-18T19:00"), 300, 45.0),          // stock: in the low fill band
            Sample("hr", t("2026-12-18T21:00"), 300, 45.0),          // the changeover (20:00-23:20): old rules
            Sample("hr", t("2026-12-19T03:00"), 300, 45.0),          // 1.0: a real value
            Sample("skin_temp_c", t("2026-12-18T19:00"), 1800, 34.0), // stock: the clamp
            Sample("skin_temp_c", t("2026-12-19T03:00"), 1800, 34.0), // 1.0: real raw skin temperature
            Sample("skin_temp_c", t("2026-12-19T03:30"), 1800, 36.0), // 1.0: 36.0 is not a fill
            Sample("hrv", t("2026-12-19T03:00"), 1800, 41.0),
            Sample("spo2_max", t("2026-12-19T03:00"), 3600, 97.0),
        )
        ring.addSamples(d, null, samples, utc)
        assertEquals(listOf<Any?>(45.0, "may_be_estimated", "fw rand 40-49 on failed awake reading", "likely_substituted", ScienceTags.R_HR_BAND, "X"),
            exec.row("hr", "2026-12-18T19:00:00Z"))
        assertEquals("likely_substituted", exec.row("hr", "2026-12-18T21:00:00Z")[3])
        assertEquals(listOf<Any?>(45.0, "measured", null, "ring_reported_unverified", null, "B"), exec.row("hr", "2026-12-19T03:00:00Z"))
        assertEquals("likely_substituted", exec.row("skin_temp_c", "2026-12-18T19:00:00Z")[3])
        for (start in listOf("2026-12-19T03:00:00Z", "2026-12-19T03:30:00Z")) {
            val r = exec.row("skin_temp_c", start)
            assertEquals(listOf<Any?>("measured", FirmwareRules.R_RAW_TEMP, "ring_reported_unverified", FirmwareRules.R_RAW_TEMP, "C"), r.subList(1, 6))
        }
        assertEquals(listOf<Any?>("ring_not_validated", FirmwareRules.R_DERIVED, "X"), exec.row("hrv", "2026-12-19T03:00:00Z").subList(3, 6))
        assertEquals(listOf<Any?>("ring_not_validated", FirmwareRules.R_SPO2, "X"), exec.row("spo2_max", "2026-12-19T03:00:00Z").subList(3, 6))
        // a 1.0 night has no stage split
        ring.addSleep(d, null, listOf(SleepSession(t("2026-12-19T00:30"), t("2026-12-19T07:00"),
            listOf(SleepStage("asleep", t("2026-12-19T00:30"), 390)), "main")), utc)
        assertEquals(FirmwareRules.STAGES_NO_SPLIT, exec.query("SELECT stages_quality FROM sleep_sessions", emptyList()).single()[0])
    }

    @Test
    fun rowsAnOlderAppVersionStoredAreBroughtUpToThe10RulesOnce() {
        val (exec, ring) = store()
        val d = installed(ring)
        // v0.10 stored these after the install with the old rules (it did not know 1.0)
        val night = t("2026-12-19T03:00")
        ring.addSamples(d, null, listOf(
            Sample("hr", night, 300, 45.0),
            Sample("hr", t("2026-12-18T19:00"), 300, 45.0),
            Sample("skin_temp_c", night, 1800, 35.0),
            Sample("skin_temp_est_c", night, 1800, Temperature.skinEstimate(35.0)!!), // 19.65: the wrong inverse remap
            Sample("stress", night, 1800, 35.0),
        ), utc)
        ring.addSleep(d, null, listOf(SleepSession(t("2026-12-19T00:30"), t("2026-12-19T07:00"),
            listOf(SleepStage("light", t("2026-12-19T00:30"), 300), SleepStage("awake", t("2026-12-19T05:30"), 90)), "main")), utc)
        assertEquals(19.65, exec.row("skin_temp_est_c", "2026-12-19T03:00:00Z")[0] as Double, 1e-9)
        val tablesBefore = exec.tables()

        saw10(ring, d)
        clockNow = "2026-12-19T09:00:00Z"
        val changed = ring.applyFirmwareRules(d)
        assertTrue(changed > 0)
        // the estimate is the raw skin value now; tags and quality follow the 1.0 rules
        assertEquals(listOf<Any?>(35.0, "measured", FirmwareRules.R_RAW_TEMP, "ring_reported_unverified", FirmwareRules.R_RAW_TEMP, "C"),
            exec.row("skin_temp_est_c", "2026-12-19T03:00:00Z"))
        assertEquals("ring_reported_unverified", exec.row("hr", "2026-12-19T03:00:00Z")[3])
        assertEquals("ring_not_validated", exec.row("stress", "2026-12-19T03:00:00Z")[3])
        // the stock-time row keeps its old tag
        assertEquals("likely_substituted", exec.row("hr", "2026-12-18T19:00:00Z")[3])
        // the night: "light" -> "asleep", no split
        assertEquals(listOf("asleep", "awake"), exec.query("SELECT stage FROM sleep_stages ORDER BY seq", emptyList()).map { it[0] })
        assertEquals(FirmwareRules.STAGES_NO_SPLIT, exec.query("SELECT stages_quality FROM sleep_sessions", emptyList()).single()[0])
        // nothing new in the schema; the boundary it applied is one change-only device_info row
        assertEquals(tablesBefore, exec.tables())
        assertEquals(1, exec.query("SELECT COUNT(*) FROM device_info WHERE kind = ?", listOf(FirmwareEras.KIND_FW_RULES)).single()[0].let { (it as Number).toInt() })
        // a second pass changes nothing
        assertEquals(0, ring.applyFirmwareRules(d))
        assertEquals(1, exec.query("SELECT COUNT(*) FROM device_info WHERE kind = ?", listOf(FirmwareEras.KIND_FW_RULES)).single()[0].let { (it as Number).toInt() })
    }

    @Test
    fun aRingThatNeverRan10IsNotTouched() {
        val (exec, ring) = store()
        val d = installed(ring) // only the stock string is stored
        val rows = listOf(
            Sample("hr", t("2026-12-19T03:00"), 300, 45.0),
            Sample("skin_temp_c", t("2026-12-19T03:00"), 1800, 34.0),
            Sample("skin_temp_est_c", t("2026-12-19T03:00"), 1800, 30.0),
        )
        ring.addSamples(d, null, rows, utc)
        val before = exec.query("SELECT * FROM samples ORDER BY rowid", emptyList())
        assertEquals(0, ring.applyFirmwareRules(d))
        assertEquals(before, exec.query("SELECT * FROM samples ORDER BY rowid", emptyList()))
        assertEquals(listOf<Any?>("likely_substituted", ScienceTags.R_HR_BAND, "X"), exec.row("hr", "2026-12-19T03:00:00Z").subList(3, 6))
        assertEquals(0, exec.query("SELECT COUNT(*) FROM device_info WHERE kind IN ('fw_rules', 'fw_seen')", emptyList()).single()[0].let { (it as Number).toInt() })
    }

    @Test
    fun theTimelineIsReadFromExistingRowsOnly() {
        val (_, ring) = store()
        val d = installed(ring)
        saw10(ring, d)
        val tl = FirmwareEras.timeline(ring, d)
        assertEquals(dev.ringlab.core.FwEra.OLD, FirmwareEras.eraOfUtc(tl, "2026-12-18T19:59:59Z"))
        assertEquals(dev.ringlab.core.FwEra.UNKNOWN, FirmwareEras.eraOfUtc(tl, "2026-12-18T22:00:00Z"))
        assertEquals(dev.ringlab.core.FwEra.V1, FirmwareEras.eraOfUtc(tl, "2026-12-18T23:20:00Z"))
        assertNull(FirmwareEras.timeline(object : FirmwareHistoryReader {}, d).firstNotOld)
    }

    @Test
    fun runsThatNotedNoFirmwareDoNotMoveTheBoundaryPastTheInstall() {
        // v0.10 push fetches and QUICK syncs between the install (23:04) and the first sync
        // that stored the 1.0 string (next morning) stored no firmware string. They must not count as stock.
        val (exec, ring) = store()
        val d = installed(ring, noted = false)
        for (h in listOf("2026-12-19T00:00:00Z", "2026-12-19T03:00:00Z", "2026-12-19T07:55:00Z")) {
            clockNow = h
            ring.startSync(d, 0)
        }
        clockNow = "2026-12-19T08:00:00Z"
        ring.startSync(d, 0)
        ring.recordDeviceInfo(d, "2026-12-19T08:00:05Z", "dis_fw", v1, null)
        val tl = FirmwareEras.timeline(ring, d)
        // the last proof of stock is its own row (12-10): everything from it to the 1.0 sync is UNKNOWN, never OLD
        assertEquals(dev.ringlab.core.FwEra.OLD, FirmwareEras.eraOfUtc(tl, "2026-12-10T07:59:59Z"))
        for (u in listOf("2026-12-10T08:00:00Z", "2026-12-18T23:34:00Z", "2026-12-19T06:04:00Z", "2026-12-19T07:59:59Z")) {
            assertEquals(dev.ringlab.core.FwEra.UNKNOWN, FirmwareEras.eraOfUtc(tl, u), u)
        }
        assertEquals(dev.ringlab.core.FwEra.V1, FirmwareEras.eraOfUtc(tl, "2026-12-19T08:00:00Z"))
        // the install night's temperature, stored by v0.10 with the inverse remap, is not used (not "19.65 C usable")
        ring.addSamples(d, null, listOf(Sample("skin_temp_est_c", t("2026-12-19T03:00"), 1800, Temperature.skinEstimate(35.0)!!)), utc)
        clockNow = "2026-12-19T09:00:00Z"
        ring.applyFirmwareRules(d)
        assertEquals(listOf<Any?>("ring_not_validated", FirmwareRules.R_FW_UNKNOWN, "X"), exec.row("skin_temp_est_c", "2026-12-19T03:00:00Z").subList(3, 6))
    }

    @Test
    fun aRunNotesTheDisStringItReadAndKeepsItThroughItsFinish() {
        val (exec, ring) = store()
        val d = ring.upsertDevice("AA:BB:CC:DD:E0:01", "R09", "R09", "RT09CR2_V3.0", stock)
        clockNow = "2026-12-18T20:00:00Z"
        val ok = ring.startSync(d, 0)
        ring.recordRunFirmware(d, ok, stock)
        ring.finishSync(ok, null)
        clockNow = "2026-12-18T21:00:00Z"
        val aborted = ring.startSync(d, 0)
        ring.recordRunFirmware(d, aborted, stock)
        ring.finishSync(aborted, "aborted: RingError: gone (during: hr)")
        clockNow = "2026-12-18T22:00:00Z"
        val noDis = ring.startSync(d, 0) // the DIS read failed: nothing noted
        ring.finishSync(noDis, "aborted: x")
        val notes = exec.query("SELECT note FROM sync_runs ORDER BY id", emptyList()).map { it[0] }
        assertEquals(listOf<Any?>("dis_fw=$stock", "dis_fw=$stock | aborted: RingError: gone (during: hr)", "aborted: x"), notes)
        assertEquals(listOf("2026-12-18T20:00:00Z" to stock, "2026-12-18T21:00:00Z" to stock), ring.syncRunFirmware(d))
        // no new table, column or row kind for an old ring
        assertEquals(0, exec.query("SELECT COUNT(*) FROM device_info", emptyList()).single()[0].let { (it as Number).toInt() })
    }
}
