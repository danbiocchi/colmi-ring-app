package dev.ringlab.app.science

import dev.ringlab.core.science.Gates
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Hours without data are reported, never zero steps, never rest or wake. */
class GapNightTest {

    @Test
    fun `a day without any data is reported as hours without data, never as zero steps`() {
        val f = ScienceFixture()
        f.history(10)
        f.engine.setProfile(UserProfile(true, 1980, 178, 80.0))
        val x = f.today.minusDays(4)
        f.removeSamples("hr", f.utc(x, 0), f.utc(x, 24 * 60))
        f.removeSamples("steps", f.utc(x, 0), f.utc(x, 24 * 60))
        f.removeVendor(x)
        f.removeVendor(x.plusDays(1))
        f.recompute()

        val steps = f.nightly(Metrics.STEPS, x)!!
        assertEquals(MetricStatus.NO_DATA.key, steps.status)
        assertNull(steps.value, "no step record is not zero steps")
        val day = f.engine.day(f.device, x)
        assertEquals(0, day.hrCount)
        assertNull(day.hrMedian)
        assertEquals(MetricStatus.NO_DATA, day.steps!!.status)
        assertNull(day.steps!!.value)
        assertNull(day.energy!!.value, "no energy total without steps")
        assertEquals(15.0, day.gapHoursDaytime, 1e-9)
        assertEquals(listOf("00:00" to "00:00"), day.gaps, "one gap over the whole day")
        // Both nights touching the day are visible gaps.
        // The next night starts only where data starts again: its window never reaches into the gap.
        val next = f.engine.night(f.device, x.plusDays(1))
        assertEquals("00:00", next.window!!.detail["onset"])
        assertTrue(next.gapsText.isNotEmpty())
        val g = f.science.gapRows.values.filter { it.startUtc < f.utc(x, 24 * 60) && it.endUtc > f.utc(x, 0) }
        assertTrue(g.isNotEmpty())
        assertTrue(g.all { it.kind == "no_readings" })
    }

    @Test
    fun `a charging stretch is a gap of kind charging and the hours are not still`() {
        val f = ScienceFixture()
        f.history(6)
        val x = f.today.minusDays(2)
        f.removeSamples("hr", f.utc(x, 13 * 60), f.utc(x, 16 * 60))
        f.extra.addDeviceStatus(f.device, null, f.utc(x, 14 * 60), "03",
            dev.ringlab.core.DeviceStatus(80, true, null, null, null, null, null, null, ""))
        f.recompute()
        val gap = f.science.gapRows.values.single { it.startUtc >= f.utc(x, 12 * 60) && it.startUtc < f.utc(x, 17 * 60) }
        assertEquals("charging", gap.kind)
        assertEquals(f.utc(x, 13 * 60), gap.startUtc)
        assertEquals(f.utc(x, 16 * 60), gap.endUtc)
        assertEquals(listOf("13:00" to "16:00"), f.engine.day(f.device, x).gaps)
        assertEquals(MetricStatus.INSUFFICIENT.key, f.nightly(Metrics.STEPS, x)!!.status, "3 h without data in the daytime")
    }

    /** A sync at [minuteOfDay] of today: nothing stored after it, the clock and the last finished sync at that minute. */
    private fun syncAt(f: ScienceFixture, minuteOfDay: Int) {
        f.clock = f.utc(f.today, minuteOfDay)
        f.extra.setSyncState(f.device, "regular", f.utc(f.today, minuteOfDay), null)
    }

    @Test
    fun `a sync during sleep gives a provisional night that is in no baseline, flag, change or timing, and a morning sync makes it OK`() {
        val f = ScienceFixture()
        f.history(20)
        // Background sync at 03:00: the night ending today is half known, the ring's own session is not finished yet.
        for (m in listOf("hr", "steps")) f.removeSamples(m, f.utc(f.today, 3 * 60), f.utc(f.today, 24 * 60))
        f.removeVendor(f.today)
        syncAt(f, 3 * 60)
        f.recompute()

        val today = f.today
        for (m in listOf(Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.SLEEP_TIB, Metrics.SLEEP_MID, Metrics.SLEEP_ASLEEP, Metrics.RHR)) {
            val r = assertNotNull(f.nightly(m, today), m)
            assertEquals(MetricStatus.INSUFFICIENT.key, r.status, "$m of an unfinished night is not OK")
            assertEquals(ScienceEngine.REASON_NIGHT_NOT_FINISHED, r.reason, m)
            assertTrue(FlatJson.decode(r.detailJson).bool("provisional"), m)
        }
        assertNotNull(f.nightly(Metrics.SLEEP_TIB, today)!!.value, "the values so far stay visible")
        assertFalse(f.detail(Metrics.RHR, today).bool("flagEligible"))
        // Yesterday's night is a normal, finished night.
        assertEquals(MetricStatus.OK.key, f.nightly(Metrics.SLEEP_TIB, today.minusDays(1))!!.status)
        assertEquals(MetricStatus.OK.key, f.nightly(Metrics.RHR, today.minusDays(1))!!.status)

        val night = f.engine.night(f.device, today)
        assertTrue(night.hasData)
        assertEquals("true", night.window!!.detail["provisional"], "the UI can show it as 'so far'")
        assertNull(night.window!!.baseline, "no comparison with the usual for a provisional night")
        assertTrue(night.flag != NightFlag.YELLOW && night.flag != NightFlag.RED && night.flag != NightFlag.GREEN, "no flag: ${night.flag}")
        // Not in change: the 7-night average holds the six finished nights only.
        assertEquals(6, f.engine.change(f.device, Metrics.RHR, today)!!.nightsInMean)
        assertEquals(6, f.engine.change(f.device, Metrics.SLEEP_TIB, today)!!.nightsInMean)
        // Not in timing: the run of nights in a row ends before today.
        assertEquals(0, f.engine.timing(f.device, today).sriDays)
        // Not in a baseline or gate count: the evidence counts only OK nights before today.
        val okBefore = f.science.nightlyRows.values.count { it.deviceId == f.device && it.metric == Metrics.RHR && it.status == MetricStatus.OK.key }
        val ev = FlatJson.decode(f.science.gateRows.values.first { it.deviceId == f.device && it.gate == Gates.TRENDS }.evidenceJson)
        assertEquals(minOf(okBefore, 28), ev.int("rhrBaselineNights"))
        assertTrue(f.science.nightlyRows.values.none { it.day == today.toString() && it.metric in ScienceEngine.NIGHT_METRICS && it.status == MetricStatus.OK.key })

        // Morning: the rest of the night and the morning are stored, the ring's session has ended.
        f.plantDay(today)
        syncAt(f, 12 * 60)
        f.recompute(16)
        for (m in listOf(Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.SLEEP_TIB, Metrics.SLEEP_MID, Metrics.RHR)) {
            val r = f.nightly(m, today)!!
            assertEquals(MetricStatus.OK.key, r.status, "$m after the morning sync")
            assertFalse(FlatJson.decode(r.detailJson).bool("provisional"), m)
        }
        assertTrue(f.detail(Metrics.RHR, today).bool("flagEligible"))
        assertEquals(7, f.engine.change(f.device, Metrics.RHR, today)!!.nightsInMean)
        assertTrue(f.engine.timing(f.device, today).sriDays > 0)
        assertNull(f.engine.night(f.device, today).window!!.detail["provisional"]?.takeIf { it == "true" })
    }

    @Test
    fun `today's steps are unfinished, insufficient, not in the 7-day mean, energy without a total`() {
        val f = ScienceFixture()
        f.history(20)
        f.engine.setProfile(UserProfile(true, 1980, 178, 80.0))
        f.recompute()
        val steps = f.nightly(Metrics.STEPS, f.today)!!
        assertEquals(MetricStatus.INSUFFICIENT.key, steps.status, "the current day is not finished")
        assertTrue(f.detail(Metrics.STEPS, f.today).bool("today"))
        assertEquals(MetricStatus.OK.key, f.nightly(Metrics.STEPS, f.today.minusDays(1))!!.status)
        val energy = f.nightly(Metrics.ENERGY, f.today)!!
        assertEquals(MetricStatus.INSUFFICIENT.key, energy.status)
        assertNull(energy.value, "no total for an unfinished day")
        assertEquals(6, f.engine.change(f.device, Metrics.STEPS, f.today)!!.nightsInMean, "today is left out of the 7-day mean")
        assertTrue(f.engine.day(f.device, f.today).soFar)
    }
}
