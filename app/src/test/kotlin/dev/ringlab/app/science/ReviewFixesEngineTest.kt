package dev.ringlab.app.science

import dev.ringlab.app.ui.HealthModel
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Engine-level tests for the fixes of the v0.6 adversarial review. */
class ReviewFixesEngineTest {

    /** Clean night 23:00–07:00, synced at 07:10 before any step row of the new day exists. */
    private fun morningFixture(synced: Boolean): ScienceFixture {
        val f = ScienceFixture()
        f.history(3)
        f.removeVendor(f.today)                                      // no vendor session for last night
        f.removeSamples("steps", f.utc(f.today, 0), f.utc(f.today, 1440))
        f.removeSamples("hr", f.utc(f.today, 7 * 60 + 10), f.utc(f.today, 1440))
        f.clock = f.utc(f.today, 7 * 60 + 10)
        if (synced) f.extra.setSyncState(f.device, "regular", f.utc(f.today, 7 * 60 + 10), null)
        return f
    }

    @Test
    fun `a morning sync before the first step row still gives last night`() {
        val f = morningFixture(synced = true)
        f.recompute()
        val tib = assertNotNull(f.nightly(Metrics.SLEEP_TIB, f.today))
        assertEquals(MetricStatus.OK.key, tib.status, tib.reason)
        val rhr = assertNotNull(f.nightly(Metrics.RHR, f.today))
        assertEquals(MetricStatus.OK.key, rhr.status)
        assertEquals(54.0, rhr.value)
        assertTrue((rhr.n ?: 0) >= 80, "the whole night is used: n = ${rhr.n}")
    }

    @Test
    fun `without a finished sync the hours of a day without step rows stay unknown`() {
        val f = morningFixture(synced = false)
        f.recompute()
        // No window, but the night holds readings the activity record has not reached yet: not worked out, not "no
        // data" (re-verifier C5).
        val tib = f.nightly(Metrics.SLEEP_TIB, f.today)!!
        assertEquals(MetricStatus.INSUFFICIENT.key, tib.status)
        assertEquals(ScienceEngine.REASON_NOT_WORKED_OUT, tib.reason)
        assertNull(f.engine.night(f.device, f.today).window)
    }

    @Test
    fun `a profile saved the next day never turns an unfinished day into a complete one`() {
        val f = ScienceFixture()
        f.history(3)
        f.recompute()
        val d = f.today
        assertEquals(MetricStatus.INSUFFICIENT.key, f.nightly(Metrics.STEPS, d)!!.status)
        f.clock = f.utcText(d.plusDays(1).atTime(9, 0))
        f.engine.setProfile(UserProfile(true, 1980, 180, 75.0))
        val steps = f.nightly(Metrics.STEPS, d)!!
        assertEquals(MetricStatus.INSUFFICIENT.key, steps.status, "the day was still running when it was stored")
        val energy = f.nightly(Metrics.ENERGY, d)!!
        assertEquals(MetricStatus.INSUFFICIENT.key, energy.status)
        assertNull(energy.value, "no total for a day that is not complete")
        // a counted walk the same morning does not upgrade it either
        f.engine.addCountedWalk(f.device, "normal", 200, 1000, 1200, 1, 1)
        assertEquals(MetricStatus.INSUFFICIENT.key, f.nightly(Metrics.STEPS, d)!!.status)
    }

    @Test
    fun `real engine output gives today's energy line, not 'no step record'`() {
        val f = ScienceFixture()
        f.history(3)
        f.engine.setProfile(UserProfile(true, 1980, 180, 75.0))
        f.recompute()
        val today = f.engine.day(f.device, f.today)
        assertNull(today.energy!!.value)                     // what the engine stores for an unfinished day
        val h = HealthModel.build(f.engine, f.device, f.today)
        val line = h.steps.single { it.startsWith("Today: resting ~") }
        assertTrue("no step record" !in line, line)
        assertTrue(line.contains("for the whole day; activity so far ~"), line)
    }

    @Test
    fun `only a full-history pass marks a device as current, per device`() {
        val f = ScienceFixture()
        f.history(20)
        f.recompute(days = 16)
        assertNull(f.science.meta(f.engine.algoKey(f.device)))
        assertNotNull(f.engine.recomputeIfStale(f.device, f.today, f.zone))
        assertNull(f.engine.recomputeIfStale(f.device, f.today, f.zone))
        val second = f.extra.upsertDevice("CC:DD", "R12", "R12", "RT11CR_V1", "fw1")
        assertNotNull(f.engine.recomputeIfStale(second, f.today, f.zone), "a second ring has its own key")
    }

    @Test
    fun `a gap across a slice border is stored whole`() {
        val f = ScienceFixture()
        f.history(40)
        // slices of a full pass: [today-39, today-10] and [today-9, today]; the gap runs from today-11 12:00 to today-8 12:00
        val from = f.today.minusDays(11)
        val to = f.today.minusDays(8)
        f.removeSamples("hr", f.utc(from, 12 * 60), f.utc(to, 12 * 60))
        f.recompute()
        val gaps = f.science.gaps(f.device, f.utc(to, 0), f.utc(to, 1440))
        val g = gaps.singleOrNull { it.startUtc <= f.utc(from, 12 * 60 + 5) }
        assertNotNull(g, "$gaps")
        assertTrue(g.endUtc >= f.utc(to, 11 * 60 + 55), "$g")
        assertEquals(1, f.science.gaps(f.device, f.utc(from, 0), f.utc(to, 1440)).count { it.startUtc <= f.utc(from, 12 * 60 + 5) }, "stored once")
        // a 16-day pass afterwards keeps the whole gap
        f.recompute(days = 16)
        val again = f.science.gaps(f.device, f.utc(to, 0), f.utc(to, 1440))
        assertTrue(again.any { it.startUtc <= f.utc(from, 12 * 60 + 5) && it.endUtc >= f.utc(to, 11 * 60 + 55) }, "$again")
    }
}
