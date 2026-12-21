package dev.ringlab.app.science

import dev.ringlab.app.data.HomeSummary
import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.ScienceSummary
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import org.junit.jupiter.api.Test
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The re-verifier's remaining problems (S6 night rule, C5 pending night / usual count / 16-day pass). */
class RecheckFindingsTest {

    private fun syncAt(f: ScienceFixture, minuteOfDay: Int) {
        f.clock = f.utc(f.today, minuteOfDay)
        f.extra.setSyncState(f.device, "regular", f.utc(f.today, minuteOfDay), null)
    }

    /** History with tonight's heart rate raised by 9 bpm, readings stored up to [syncMin] (exclusive), the ring's session not fetched. */
    private fun nightSyncedAt(syncMin: Int, extra: (ScienceFixture) -> Unit = {}): ScienceFixture {
        val f = ScienceFixture()
        f.history(20) { if (it == f.today) 9.0 else 0.0 }
        for (m in listOf("hr", "steps")) f.removeSamples(m, f.utc(f.today, syncMin), f.utc(f.today, 24 * 60))
        f.removeVendor(f.today)
        extra(f)
        syncAt(f, syncMin)
        f.recompute(16)
        return f
    }

    private fun assertProvisional(f: ScienceFixture, label: String) {
        val today = f.today
        for (m in listOf(Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.SLEEP_TIB, Metrics.SLEEP_MID, Metrics.RHR)) {
            val r = assertNotNull(f.nightly(m, today), "$label $m")
            assertEquals(MetricStatus.INSUFFICIENT.key, r.status, "$label: $m of an unfinished night is not OK")
            assertEquals(ScienceEngine.REASON_NIGHT_NOT_FINISHED, r.reason, "$label $m")
        }
        assertFalse(f.detail(Metrics.RHR, today).bool("flagEligible"), label)
        val night = f.engine.night(f.device, today)
        assertNull(night.window!!.baseline, "$label: no baseline attached")
        assertNull(night.rhr!!.baseline, "$label: no resting-HR baseline attached")
        assertTrue(night.flag != NightFlag.YELLOW && night.flag != NightFlag.RED && night.flag != NightFlag.GREEN, "$label: no flag, got ${night.flag}")
        assertEquals(6, f.engine.change(f.device, Metrics.RHR, today)!!.nightsInMean, "$label: not in the 7-night average")
        assertEquals(6, f.engine.change(f.device, Metrics.SLEEP_TIB, today)!!.nightsInMean, label)
        assertEquals(0, f.engine.timing(f.device, today).sriDays, "$label: not in timing")
    }

    @Test
    fun `a sync at 03_10 with readings up to 03_05 gives a provisional night`() {
        assertProvisional(nightSyncedAt(3 * 60 + 10), "03:10")
    }

    @Test
    fun `a sync at 04_40 gives a provisional night`() {
        assertProvisional(nightSyncedAt(4 * 60 + 40), "04:40")
    }

    @Test
    fun `a morning sync at 07_20 with steps in the 07_00 hour gives a finished night`() {
        val f = nightSyncedAt(7 * 60 + 20) { it.plant("steps", it.today, 7 * 60, 600.0, durationS = 1200) }
        for (m in listOf(Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.SLEEP_TIB, Metrics.SLEEP_MID, Metrics.RHR)) {
            assertEquals(MetricStatus.OK.key, f.nightly(m, f.today)!!.status, "$m after waking and walking")
        }
        assertFalse(f.detail(Metrics.SLEEP_TIB, f.today).bool("provisional"))
        assertEquals(7, f.engine.change(f.device, Metrics.RHR, f.today)!!.nightsInMean)
    }

    @Test
    fun `a night pushed before the morning sync is not worked out, never no data (C5)`() {
        val f = ScienceFixture()
        f.history(20)
        val y = f.today.minusDays(1)
        f.removeSamples("hr", f.utc(f.today, 7 * 60 + 10), f.utc(f.today, 24 * 60))
        f.removeSamples("steps", f.utc(y, 21 * 60), f.utc(f.today, 24 * 60))
        f.removeVendor(f.today)
        f.extra.setSyncState(f.device, "regular", f.utc(y, 21 * 60), null)
        f.clock = f.utc(f.today, 7 * 60 + 10)
        f.recompute(16)

        val tib = f.nightly(Metrics.SLEEP_TIB, f.today)!!
        assertEquals(MetricStatus.INSUFFICIENT.key, tib.status)
        assertEquals(ScienceEngine.REASON_NOT_WORKED_OUT, tib.reason)
        assertTrue(f.detail(Metrics.SLEEP_TIB, f.today).bool("pending"))
        val n = f.engine.night(f.device, f.today)
        assertNull(n.window)
        assertFalse(n.hasData)
        assertNull(n.rhr)

        val home = HomeSummary.build(f.extra, f.device, f.today.atTime(7, 10), f.zone, f.engine)
        assertEquals(ScienceText.NOT_WORKED_OUT, home.sleep)
        assertEquals("", home.restingHr)
        val lines = HealthModel.lastNight(n, emptyList(), emptyList(), hasTemp = true)
        assertEquals(ScienceText.NOT_WORKED_OUT, lines.first())
        assertTrue(lines.none { it == ScienceText.GAP_NIGHT })
        assertTrue(ScienceText.NOT_WORKED_OUT_SHORT in HealthModel.cell(n, colours = true).detail)
        val data = ScienceSummary.format(f.engine.day(f.device, f.today), n, hasTemperature = true)
        assertTrue("Sleep:      not worked out yet" in data, data)
        assertFalse("no data for the night before" in data, data)

        // A real night without any reading is still "no data".
        assertEquals(MetricStatus.OK.key, f.nightly(Metrics.SLEEP_TIB, y)!!.status)

        // The morning sync moves the known edge: the night is worked out.
        syncAt(f, 7 * 60 + 30)
        f.recompute(16)
        val after = f.nightly(Metrics.SLEEP_TIB, f.today)!!
        assertFalse(FlatJson.decode(after.detailJson).bool("pending"))
        assertNotNull(f.engine.night(f.device, f.today).window)
    }

    @Test
    fun `a night with no readings at all is still no data`() {
        val f = ScienceFixture()
        f.history(10)
        val x = f.today.minusDays(3)
        f.removeSamples("hr", f.utc(x, -6 * 60), f.utc(x, 14 * 60))
        f.removeVendor(x)
        f.recompute()
        assertEquals(MetricStatus.NO_DATA.key, f.nightly(Metrics.SLEEP_TIB, x)!!.status)
        assertEquals(ScienceEngine.REASON_NO_WINDOW, f.nightly(Metrics.SLEEP_TIB, x)!!.reason)
    }

    @Test
    fun `the usual's night count comes from the resting-HR baseline, not the flag classifier (C5)`() {
        val f = ScienceFixture()
        f.history(46)
        // The ring's record disagrees with the still block by over an hour on every night: windows are grade C,
        // so no night is flag-eligible, but each is an OK night of the usual.
        for (k in 0 until 46) {
            val d = f.today.minusDays(k.toLong())
            f.removeVendor(d)
            f.plantVendor(d, startMin = 2 * 60)
        }
        f.recompute()
        val n = f.engine.night(f.device, f.today)
        val usual = f.baseline(Metrics.RHR, f.today)!!.n
        assertTrue(usual >= 14, "usual holds $usual nights")
        assertEquals(usual.toString(), n.flagDetail["usualNights"])
        assertEquals(usual, HealthModel.baselineNights(n))
        val words = ScienceText.usualWords(Metrics.RHR, null, HealthModel.baselineNights(n))
        assertFalse("0 of 14" in words, words)
        assertTrue("your usual holds $usual nights" in words, words)
        assertTrue(usual <= 60, "capped as the baseline is")
    }

    @Test
    fun `a 16-day pass after a long break gives every day of the break a row and finishes the last day before it`() {
        val first = LocalDate.of(2026, 11, 10)
        val f1 = ScienceFixture(today = first)
        f1.history(10)
        f1.recompute()
        assertTrue(f1.detail(Metrics.STEPS, first).bool("today"))

        val f2 = ScienceFixture(science = f1.science)
        assertEquals(f1.device, f2.device)
        f2.plantDay(f2.today.minusDays(1))
        f2.plantDay(f2.today)
        f2.recompute(16)
        var d = first
        while (!d.isAfter(f2.today)) {
            assertNotNull(f2.nightly(Metrics.STEPS, d), "steps row of $d")
            assertNotNull(f2.nightly(Metrics.SLEEP_TIB, d), "night row of $d")
            d = d.plusDays(1)
        }
        assertFalse(f2.detail(Metrics.STEPS, first).bool("today"), "the last day before the break is finished")
        // A day of the break reads as a night without data, not "not worked out yet".
        val mid = f2.engine.night(f2.device, first.plusDays(10))
        assertNotNull(mid.window)
        assertFalse(mid.hasData)
    }
}
