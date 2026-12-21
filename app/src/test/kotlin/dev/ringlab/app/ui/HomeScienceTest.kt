package dev.ringlab.app.ui

import dev.ringlab.app.MemoryStore
import dev.ringlab.app.data.HomeSummary
import dev.ringlab.app.science.BaselineView
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.ui.Said.said
import dev.ringlab.core.Sample
import dev.ringlab.core.SleepStage
import dev.ringlab.core.SleepSession
import dev.ringlab.app.data.StoredSample
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import kotlinx.datetime.LocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Home lines with the engine, the gap row and the greyed legend. */
class HomeScienceTest {
    private val zone = ZoneOffset.ofHours(1)
    private val now = java.time.LocalDateTime.of(2026, 12, 5, 14, 30)

    private fun hr(hour: Int, minute: Int, bpm: Int) = Sample("hr", LocalDateTime(2026, 12, 5, hour, minute), 300, bpm.toDouble())

    @Test
    fun aGapInsideTheThreeHoursIsOneRowAndGreyedRowsGetTheLegend() {
        val store = MemoryStore()
        val id = store.upsertDevice("AA:BB:CC:DD:E0:07", "R09_TEST", "R09", null, null)
        // every 5 minutes from 11:30 to 12:40, nothing until 13:50, then 13:50 .. 14:25 (one fallback-band value)
        val samples = (0..14).map { hr(11, 30, 60).copy(start = LocalDateTime(2026, 12, 5, 11 + (30 + it * 5) / 60, (30 + it * 5) % 60)) } +
            listOf(hr(13, 50, 62), hr(13, 55, 63), hr(14, 0, 97), hr(14, 5, 64), hr(14, 10, 63), hr(14, 15, 62), hr(14, 20, 61), hr(14, 25, 60))
        store.addSamples(id, null, samples, zone)
        val home = HomeSummary.build(store, id, now, zone)
        val gapRows = home.recent.filter { it.startsWith("—") }
        assertEquals(listOf("— no readings 12:45-13:50 —"), gapRows, "${home.recent}")
        assertTrue(home.recent.any { it.startsWith("14:00   97") && it.endsWith(" ~") })
        assertEquals(said(ScienceText.GREYED_LEGEND), home.recentLegend)
        said(home.today)
        assertTrue(home.today.startsWith("Today: 60–64 bpm, median"), home.today)
        assertTrue("1 greyed" in home.today, home.today)
    }

    @Test
    fun withTheEngineLastNightAndRestingHeartRateComeFromIt() {
        val store = MemoryStore()
        val id = store.upsertDevice("AA:BB:CC:DD:E0:07", "R09_TEST", "R09", null, null)
        val day = now.toLocalDate()
        val locked = MetricView(Metrics.LN_RMSSD, day, MetricStatus.LOCKED, reason = "locked")
        val report = NightReport(
            day, true,
            window = MetricView(
                Metrics.SLEEP_TIB, day, MetricStatus.OK, value = 410.0, grade = Grade.B, provenance = Provenance.RING_REPORTED,
                detail = mapOf("onset" to "00:55", "wake" to "07:45", "onsetUnc" to "30", "wakeUnc" to "30", "source" to "app+vendor_hint", "gapMin" to "0"),
            ),
            asleep = MetricView(Metrics.SLEEP_ASLEEP, day, MetricStatus.OK, value = 440.0, value2 = 335.0, grade = Grade.C),
            rhr = MetricView(
                Metrics.RHR, day, MetricStatus.OK, value = 54.0, n = 61, coverage = 61.0 / 82, provenance = Provenance.RING_REPORTED, grade = Grade.B,
                baseline = BaselineView(BaselineState.NONE, 6, null, null, null, null, null),
            ),
            temp = null, hrv = locked, breathing = locked, flag = NightFlag.LEARNING, flagDetail = emptyMap(), tags = emptyList(), gapsText = emptyList(),
        )
        val f = FakeScience(nightOf = { report })
        val home = HomeSummary.build(store, id, now, zone, f)
        assertEquals(
            // v0.14.1: the stored high end (7 h 20) is capped at the 6 h 50 in bed (NightShown), and says so
            "Last night: in bed ~00:55–07:45 ±30 min, asleep ~5 h 35–6 h 50 (within this window) ○",
            said(home.sleep),
        )
        assertEquals(
            "Resting heart rate last night: ~54 bpm (61 of 82 expected readings) · learning your usual: 6 of 14 nights · Not validated on this ring",
            said(home.restingHr),
        )
        // a computed night without data (a stored NO_DATA sleep row)
        val noDataRow = MetricView(Metrics.SLEEP_TIB, day, MetricStatus.NO_DATA, reason = "no sleep window")
        val gap = HomeSummary.build(store, id, now, zone, FakeScience(nightOf = { report.copy(hasData = false, window = noDataRow) }))
        assertEquals("Last night: no data", gap.sleep)
        // no nightly row stored yet: not worked out, which is not a no-data night
        val notYet0 = HomeSummary.build(store, id, now, zone, FakeScience(nightOf = { report.copy(hasData = false, window = null) }))
        assertEquals(ScienceText.NOT_WORKED_OUT, said(notYet0.sleep))
        assertEquals("", notYet0.restingHr, "no resting-HR line next to 'not worked out yet'")
        // an insufficient night with a 30-night usual: the count comes from the RHR baseline, never "0 of 14", even
        // when the classifier (flag-eligible nights only) holds none
        val insufficient = report.copy(
            rhr = MetricView(Metrics.RHR, day, MetricStatus.INSUFFICIENT, n = 8, reason = "too few readings"),
            flagDetail = mapOf("baselineNights" to "0", "usualNights" to "30", "needNights" to "30"),
        )
        val ins = HomeSummary.build(store, id, now, zone, FakeScience(nightOf = { insufficient }))
        said(ins.restingHr)
        assertTrue("0 of 14" !in ins.restingHr, ins.restingHr)
        assertTrue("your usual holds 30 nights" in ins.restingHr, ins.restingHr)
        // an engine that is not built yet falls back to the stored ring record
        val notYet = HomeSummary.build(store, id, now, zone, FakeScience(nightOf = { throw NotImplementedError() }))
        assertEquals("Last night: no sleep stored", notYet.sleep)
    }

    // ---------------------------------------------------------------- edge cases

    private fun put(store: MemoryStore, id: Long, metric: String, hour: Int, minute: Int, second: Int, bpm: Double, provenance: String? = null) {
        val t = java.time.LocalDateTime.of(2026, 12, 5, hour, minute, second).minusHours(1)   // zone +1
        val utc = "%sT%02d:%02d:%02dZ".format(t.toLocalDate(), t.hour, t.minute, t.second)
        store.samples[Triple(id, metric, utc)] = StoredSample(metric, utc, if (metric == "hr") 300 else 1, bpm, 60, provenance = provenance)
    }

    @Test
    fun aFrozenLiveRunAndAnImplausibleValueNeverEnterTheLiveLine() {
        val store = MemoryStore()
        val id = store.upsertDevice("AA:BB:CC:DD:E0:07", "R09_TEST", "R09", null, null)
        for (i in 0 until 5) put(store, id, "hr_live", 10, 0, i, 60.0 + i)
        for (i in 0 until 30) put(store, id, "hr_live", 11, 0, i, 88.0, Provenance.LIKELY_SUBSTITUTED.key)   // frozen run
        put(store, id, "hr_live", 12, 0, 0, 0.0)                                                            // implausible
        val home = HomeSummary.build(store, id, now, zone)
        assertEquals("Live today (ring estimate): 60-64 bpm, avg 62 (36 readings; 31 greyed: may be filled in by the ring's software)", said(home.liveToday))
        // the newest reading (0 bpm at 12:00) is greyed: the headline is the newest usable one
        assertTrue(home.lastStored.startsWith("Last stored: 64 bpm, 4 h 29 min ago (live) (a newer reading"), home.lastStored)
    }

    @Test
    fun aScreenKeptInBandValueIsNotGreyedButAnUncheckedOneIs() {
        val store = MemoryStore()
        val id = store.upsertDevice("AA:BB:CC:DD:E0:07", "R09_TEST", "R09", null, null)
        put(store, id, "hr", 14, 0, 0, 46.0, Provenance.RING_REPORTED.key)       // kept by the screen (sleep state)
        put(store, id, "hr", 14, 5, 0, 97.0, Provenance.LIKELY_SUBSTITUTED.key)  // flagged by the screen
        val rows = store.latestSamples(id, "hr", 5)
        assertEquals(listOf(true, false), rows.sortedByDescending { it.startUtc }.map { HomeSummary.greyed(it) })
        val home = HomeSummary.build(store, id, now, zone)
        assertTrue(home.lastStored.startsWith("Last stored: 46 bpm, 30 min ago (a newer reading 25 min ago is greyed"), home.lastStored)
        assertTrue(home.today.startsWith("Today: 46–46 bpm"), home.today)
    }

    @Test
    fun anEngineFailureNeverBringsBackTheMinuteExactVendorLine() {
        val store = dev.ringlab.app.MemoryExtraStore()   // keeps the session kind (main / nap)
        val id = store.upsertDevice("AA:BB:CC:DD:E0:07", "R09_TEST", "R09", null, null)
        store.addSleep(
            id, null,
            listOf(
                SleepSession(LocalDateTime(2026, 12, 5, 0, 55), LocalDateTime(2026, 12, 5, 7, 45),
                    listOf(SleepStage("light", LocalDateTime(2026, 12, 5, 0, 55), 300), SleepStage("deep", LocalDateTime(2026, 12, 5, 5, 55), 110))),
                SleepSession(LocalDateTime(2026, 12, 5, 13, 0), LocalDateTime(2026, 12, 5, 13, 40),
                    listOf(SleepStage("light", LocalDateTime(2026, 12, 5, 13, 0), 40)), "nap"),
            ),
            zone,
        )
        val failed = HomeSummary.build(store, id, now, zone, FakeScience(nightOf = { throw IllegalStateException("bad detail_json") }))
        assertEquals("Last night: in bed about 00:55-07:45 (±45 min; ring's record, not checked)", said(failed.sleep))
        assertTrue("asleep" !in failed.sleep)
        assertEquals("Naps today: 1 (ring record, not checked)", said(failed.naps))
        // without an engine (legacy path) the stored record is shown as before
        assertTrue(HomeSummary.build(store, id, now, zone).sleep.startsWith("Last night: 00:55 -> 07:45"))
    }

    @Test
    fun homeShowsNoVendorCaloriesDistanceOrActiveMinutes() {
        val line = said(HomeSummary.ringStepsLine(4200)!!)
        assertEquals("Steps so far on the ring: 4,200 (ring estimate)", line)
        assertTrue(HomeSummary.ringStepsLine(null) == null)
        val w = dev.ringlab.app.data.StoredWorkout(1L, 4, "2026-12-05T08:00:00Z", 60, 1800, 3000, 250000, 132, 100, 150, 3000, true, 30)
        val wl = said(HomeSummary.workoutsLine(listOf(w))!!)
        assertTrue(wl.endsWith("avg 132 bpm ○ rough estimate"), wl)
        for (t in listOf(line, wl)) {
            assertTrue("kcal" !in t && "active min" !in t && " m," !in t, t)
        }
    }
}
