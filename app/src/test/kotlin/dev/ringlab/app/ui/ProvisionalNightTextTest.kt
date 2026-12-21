package dev.ringlab.app.ui

import dev.ringlab.app.data.HomeSummary
import dev.ringlab.app.science.ScienceFixture
import dev.ringlab.core.science.ClaimsLint
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Missed finding S6, UI half: a night synced before it ended is shown "so far", with no comparison to the usual. */
class ProvisionalNightTextTest {

    private fun synced0300(): ScienceFixture {
        val f = ScienceFixture()
        f.history(20)
        for (m in listOf("hr", "steps")) f.removeSamples(m, f.utc(f.today, 3 * 60), f.utc(f.today, 24 * 60))
        f.removeVendor(f.today)
        f.clock = f.utc(f.today, 3 * 60)
        f.extra.setSyncState(f.device, "regular", f.utc(f.today, 3 * 60), null)
        f.recompute()
        return f
    }

    @Test
    fun `the Health tab shows the night so far with no badge, time asleep or usual`() {
        val f = synced0300()
        val n = f.engine.night(f.device, f.today)
        assertTrue(ScienceText.provisional(n.window))
        val lines = HealthModel.lastNight(n, emptyList(), emptyList(), hasTemp = true)
        val sleep = lines.first { it.startsWith("Sleep:") }
        assertTrue(sleep.startsWith("Sleep: so far ~") && ScienceText.NIGHT_SO_FAR in sleep, sleep)
        assertFalse(lines.any { it.startsWith("Time asleep") }, lines.joinToString("\n"))
        val rhr = lines.first { it.startsWith("Resting heart rate:") }
        assertTrue("so far" in rhr && "usual" !in rhr, rhr)
        for (l in lines) assertTrue(ClaimsLint.check(l).isEmpty(), l)
    }

    @Test
    fun `Home shows the night so far with no comparison`() {
        val f = synced0300()
        val home = HomeSummary.build(f.extra, f.device, f.today.atTime(3, 0), f.zone, f.engine)
        assertTrue(home.sleep.startsWith("Last night: so far ~"), home.sleep)
        assertTrue("so far" in home.restingHr && "usual" !in home.restingHr, home.restingHr)
    }

    @Test
    fun `after the morning sync the night reads as before`() {
        val f = ScienceFixture()
        f.history(20)
        f.recompute()
        val lines = HealthModel.lastNight(f.engine.night(f.device, f.today), emptyList(), emptyList(), hasTemp = true)
        assertFalse(lines.any { "so far" in it }, lines.joinToString("\n"))
    }

    @Test
    fun `the Data tab shows a provisional night without a time-asleep sentence, and a missing row as not worked out`() {
        val f = synced0300()
        val text = ScienceSummary.format(f.engine.day(f.device, f.today), f.engine.night(f.device, f.today), hasTemperature = true)
        assertTrue("so far ~" in text, text)
        assertFalse("too much of the night has no data" in text, text)
        assertFalse("time asleep" in text || "asleep ~" in text, text)
        for (l in text.lines()) assertTrue(ClaimsLint.check(l).isEmpty(), l)

        // A day whose night has no nightly row yet: not worked out, never "no data".
        val g = ScienceFixture()
        val empty = ScienceSummary.format(g.engine.day(g.device, g.today), g.engine.night(g.device, g.today), hasTemperature = true)
        // v0.8 (table D): the Data day card says "not worked out yet" on the Sleep row
        assertTrue("Sleep:      not worked out yet" in empty, empty)
        assertFalse("no data for the night before" in empty, empty)
    }

    @Test
    fun `Home leaves the resting-HR line out while the night is not worked out`() {
        val g = ScienceFixture()
        val home = HomeSummary.build(g.extra, g.device, g.today.atTime(7, 0), g.zone, g.engine)
        kotlin.test.assertEquals(ScienceText.NOT_WORKED_OUT, home.sleep)
        kotlin.test.assertEquals("", home.restingHr)
    }
}
