package dev.ringlab.app.ui

import dev.ringlab.app.science.ScienceFixture
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.TagNames
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Checks against the real engine (ScienceFixture): what the controller and the Health tab pass
 * to the engine gives the intended result.
 */
class UiEngineFixesTest {

    @Test
    fun aResetPressedTodayStartsAtTonightAndLastNightKeepsTheOldUsual() {
        val f = ScienceFixture()
        f.history(30)
        f.recompute()
        val before = f.baseline(Metrics.RHR, f.today)!!
        assertEquals(BaselineState.ESTABLISHED.name, before.state)

        f.engine.resetBaseline(f.device, HealthModel.resetStartDay(f.today.atTime(12, 0), lastNightHasWindow = true), "finger or ring size changed")
        assertEquals(listOf(f.today.plusDays(1).toString()), f.science.epochs(f.device).map { it.startDay })
        val after = f.baseline(Metrics.RHR, f.today)!!
        assertEquals(before.state, after.state, "last night (wake date today, old finger) stays in the old usual")
        assertEquals(before.n, after.n)
        // On the reset day the trends gate counts in the same epoch as today's lines: never "0 of 14" above them.
        val trends = f.engine.gates(f.device).single { it.gate == dev.ringlab.core.science.Gates.TRENDS }
        assertTrue(trends.passed, "trends gate: ${trends.have} / ${trends.need}")

        // the old call (from today) put last night into the new epoch: n started again at today
        val g = ScienceFixture()
        g.history(30)
        g.recompute()
        g.engine.resetBaseline(g.device, g.today, "finger or ring size changed")
        assertEquals(BaselineState.NONE.name, g.baseline(Metrics.RHR, g.today)!!.state)
    }

    @Test
    fun savingFreeDaysUpdatesTheSocialJetlagGateWithoutARecompute() {
        val f = ScienceFixture()
        f.history(30)
        f.recompute()
        val before = f.science.gateRows[f.device to "social_jetlag"]!!.evidenceJson
        // ScienceEngine.setFreeWeekdays re-evaluates the gates itself, with no recompute
        f.engine.setFreeWeekdays(setOf(1, 2, 3))
        val after = f.science.gateRows[f.device to "social_jetlag"]!!.evidenceJson
        assertNotEquals(before, after, "the gate's free/work night counts follow the saved days")
    }

    @Test
    fun aPastNightsTagFromTheEngineIsInTheHealthView() {
        val f = ScienceFixture()
        f.history(10)
        f.recompute()
        val past = f.today.minusDays(6)
        f.engine.setTag(past, TagNames.ILLNESS, null, null)
        val h = HealthModel.build(f.engine, f.device, f.today)
        assertEquals(listOf(TagNames.ILLNESS), h.tagsByDay[past]?.map { it.first })
        f.engine.removeTag(past, TagNames.ILLNESS)
        assertEquals(null, HealthModel.build(f.engine, f.device, f.today).tagsByDay[past])
    }

    @Test
    fun aTypedBedtimeOf2330IsStoredAsThirtyMinutesBeforeMidnight() {
        val f = ScienceFixture()
        val (v, why) = ReferenceInput.check(Metrics.SLEEP_ONSET, "23:30")
        assertEquals(null, why)
        f.engine.addReference("Garmin", "garmin", Metrics.SLEEP_ONSET, f.today, ReferenceInput.context(Metrics.SLEEP_ONSET, "day"), v!!)
        val e = f.engine.referenceEntries().single()
        assertEquals(-30.0, e.value)
        assertEquals("night", e.context)
        // rmssd_ms as typed is stored by the engine as ln_rmssd
        val (ms, _) = ReferenceInput.check(ReferenceInput.RMSSD_MS, "42")
        f.engine.addReference("Polar H10", "chest_strap", ReferenceInput.RMSSD_MS, f.today, ReferenceInput.context(ReferenceInput.RMSSD_MS, "night"), ms!!)
        assertTrue(f.engine.referenceEntries().any { it.metric == Metrics.LN_RMSSD && it.context == "morning" })
    }
}
