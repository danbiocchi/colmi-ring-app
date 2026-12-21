package dev.ringlab.app.ui.trends

import dev.ringlab.app.science.TimingView
import dev.ringlab.app.science.UserProfile
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.trends.TrendsFake.Companion.TODAY
import dev.ringlab.app.ui.trends.TrendsFake.Companion.baseline
import dev.ringlab.app.ui.trends.TrendsFake.Companion.change
import dev.ringlab.app.ui.trends.TrendsFake.Companion.day
import dev.ringlab.app.ui.trends.TrendsFake.Companion.gapNight
import dev.ringlab.app.ui.trends.TrendsFake.Companion.gates
import dev.ringlab.app.ui.trends.TrendsFake.Companion.learningChange
import dev.ringlab.app.ui.trends.TrendsFake.Companion.night
import dev.ringlab.app.ui.trends.TrendsFake.Companion.unknownNight
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.ChangeTier
import dev.ringlab.core.science.Direction
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Metrics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Health → Trends (T1): every state of every row. All text goes through the claims lint (Said.said). */
class TrendsModelTest {
    private val established = baseline(BaselineState.ESTABLISHED, 40)

    private fun build(f: TrendsFake): TrendsView = TrendsModel.build(f, 1L, TODAY).also { saidAll(it.allText()) }

    private fun TrendsView.row(metric: String): TrendRowModel = (rows + extra).first { it.metric == metric }

    @Test
    fun whileLearningEveryComparedRowShowsTheNewestValueAndTheProgressAndNoVerdict() {
        val v = build(TrendsFake(gateList = gates(have = 9), changeOf = { learningChange(it) }))
        assertEquals(TrendLearning("Learning your usual", 9, 14, said("Comparisons start after 14 usable nights.")), v.learning)
        assertEquals(listOf(Metrics.RHR, Metrics.SLEEP_TIB, Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.STEPS), v.rows.map { it.metric })
        val rhr = v.row(Metrics.RHR)
        assertEquals("55 bpm", rhr.value)
        assertEquals(said("last night · learning 9 of 14"), rhr.note)
        assertTrue(rhr.learning)
        assertNull(rhr.median); assertNull(rhr.spread); assertNull(rhr.low)
        assertEquals(TrustMarkKind.HALF, rhr.mark)
        assertEquals("ring estimate", rhr.tag)
        assertEquals("23:30", v.row(Metrics.SLEEP_ONSET).value)
        assertEquals("07:00", v.row(Metrics.SLEEP_WAKE).value)
        assertEquals("7 h 30", v.row(Metrics.SLEEP_TIB).value)
        assertEquals(said("yesterday · learning"), v.row(Metrics.STEPS).note)
        for (r in v.rows) {
            assertTrue(r.learning, r.metric)
            assertFalse(ScienceText.NO_CHANGE in r.note, r.note)
        }
    }

    @Test
    fun theLearningCountComesFromTheGateOrTheBaselineNeverAFixedNumber() {
        val f = TrendsFake(gateList = gates(have = 3), nightOf = { night(it, base = baseline(BaselineState.NONE, 3)) }, changeOf = { learningChange(it) })
        val v = build(f)
        assertEquals(3, v.learning?.have)
        assertTrue("learning 3 of 14" in v.row(Metrics.RHR).note, v.row(Metrics.RHR).note)
        // No gate rows at all (a store that has not been worked out): the engine's own minimum, no invented count.
        val bare = build(TrendsFake(gateList = emptyList(), nightOf = { unknownNight(it) }, dayOf = { day(it, steps = null, energy = null) }, changeOf = { learningChange(it) }))
        assertNull(bare.learning)
        assertEquals("–", bare.row(Metrics.RHR).value)
        assertEquals(said("no reading yet · learning"), bare.row(Metrics.RHR).note)
        assertEquals(TrustMarkKind.NONE, bare.row(Metrics.RHR).mark)
        assertNull(bare.row(Metrics.RHR).tag)
    }

    @Test
    fun aSettledUsualShowsTheMeanTheBandAndNoMeaningfulChange() {
        val f = TrendsFake(nightOf = { night(it, base = established) }, changeOf = { change(it) })
        val v = build(f)
        assertNull(v.learning)
        val rhr = v.row(Metrics.RHR)
        assertEquals("55 bpm", rhr.value)
        assertEquals(said("your usual 54 ±2 · no meaningful change"), rhr.note)
        assertEquals(54.0, rhr.median); assertEquals(2.0, rhr.spread); assertEquals(55.0, rhr.low); assertEquals(55.0, rhr.high)
        assertFalse(rhr.learning)
        assertEquals(TrustMarkKind.HALF, rhr.mark)
    }

    @Test
    fun aProvisionalUsualNeverSaysNoMeaningfulChange() {
        val prov = baseline(BaselineState.PROVISIONAL, 19)
        val f = TrendsFake(nightOf = { night(it, base = prov) }, changeOf = { change(it, provisional = true, tier = ChangeTier.NONE) })
        val v = build(f)
        assertEquals(said("your usual 54 ±2 (provisional, 19 nights) · too early to say"), v.row(Metrics.RHR).note)
        for (r in v.rows) assertFalse(ScienceText.NO_CHANGE in r.note, r.note)
        // Even a strong tier stays "too early to say" while provisional.
        f.changeOf = { change(it, provisional = true, tier = ChangeTier.VERY_LIKELY, direction = Direction.ABOVE, blockedBy = "provisional") }
        assertTrue(build(f).row(Metrics.RHR).note.endsWith("too early to say"), build(f).row(Metrics.RHR).note)
    }

    @Test
    fun gradeCIsTrendOnlyWithTheHollowMark() {
        val f = TrendsFake(nightOf = { night(it, grade = Grade.C, base = established) }, changeOf = { change(it, blockedBy = "grade C") })
        val rhr = build(f).row(Metrics.RHR)
        assertEquals(said("your usual 54 ±2 · trend only"), rhr.note)
        assertEquals(TrustMarkKind.HOLLOW, rhr.mark)
        assertEquals("rough estimate", rhr.tag)
        // The newest night was stored grade B, but the engine blocks the week as grade C: never drawn above C.
        f.nightOf = { night(it, grade = Grade.B, base = established) }
        assertEquals(TrustMarkKind.HOLLOW, build(f).row(Metrics.RHR).mark)
    }

    @Test
    fun aMessageIsSaidOnlyInTheEnginesWords() {
        val f = TrendsFake(nightOf = { night(it, base = established) },
            changeOf = { change(it, mean = 58.0, delta = 4.0, tier = ChangeTier.LIKELY, direction = Direction.ABOVE, beyond = 2, mayMessage = true) })
        assertEquals(said("your usual 54 ±2 · likely above your usual for 2 nights"), build(f).row(Metrics.RHR).note)
        f.changeOf = { change(it, mean = 56.0, delta = 2.0, tier = ChangeTier.POSSIBLE, direction = Direction.ABOVE) }
        assertTrue(build(f).row(Metrics.RHR).note.endsWith("possibly a little above your usual (within normal night-to-night variation)"), build(f).row(Metrics.RHR).note)
    }

    @Test
    fun tooFewNightsThisWeekIsNotLearning() {
        val f = TrendsFake(nightOf = { night(it, base = established) }, changeOf = { change(it, mean = null, delta = null, blockedBy = "too few nights") })
        val rhr = build(f).row(Metrics.RHR)
        assertEquals(said("last night · not enough nights this week (need 3)"), rhr.note)
        assertFalse(rhr.learning)
        assertNull(rhr.median)
    }

    @Test
    fun fingerTemperatureIsListedOnlyWithTheSensorAndSaysItsBand() {
        val without = build(TrendsFake(changeOf = { change(it) }))
        assertTrue(without.rows.none { it.metric == Metrics.TEMP })
        val f = TrendsFake(temperature = true, gateList = gates(have = 40, temp = true),
            nightOf = { night(it, base = established, temp = true) },
            changeOf = { if (it == Metrics.TEMP) change(it, mean = 33.4, delta = 0.4, spread = 0.2) else change(it) })
        val t = build(f).row(Metrics.TEMP)
        // The list never shows the absolute skin estimate: inside the band it says so and gives no number.
        assertEquals(said("within your usual"), t.value)
        val above = build(TrendsFake(temperature = true, gateList = gates(have = 40, temp = true),
            nightOf = { night(it, base = established, temp = true) },
            changeOf = { if (it == Metrics.TEMP) change(it, mean = 33.9, delta = 0.9, spread = 0.2) else change(it) })).row(Metrics.TEMP)
        assertEquals(said("+0.9 °C (±0.4)"), above.value)
        assertFalse("33" in above.value)
        // Grade C temperature: trend only, hollow, and last night as a deviation with its band, never a bare "+0.3 °C".
        assertEquals(said("your usual 33.0 ±0.2 · trend only\nlast night: within your usual (±0.4 °C)"), t.note)
        assertEquals(TrustMarkKind.HOLLOW, t.mark)
    }

    @Test
    fun stepsAreARoughTrendUntilTheCountedWalksAgree() {
        val f = TrendsFake(nightOf = { night(it, base = established) }, changeOf = { change(it, mean = 6200.0, delta = 200.0, spread = 1200.0) })
        val s = build(f).row(Metrics.STEPS)
        assertEquals("6,200 steps", s.value)
        assertEquals(said("your usual 6,000 ±1,200 · trend only"), s.note)
        assertEquals(TrustMarkKind.HOLLOW, s.mark)
        f.calibration = StepCalibrationView(true, 1.06, 1.04, 1.08, mapOf("slow" to 1, "normal" to 1, "brisk" to 1), pacesAgree = true)
        f.dayOf = { day(it, calibrated = 5850.0) }
        val b = build(f).row(Metrics.STEPS)
        assertEquals(TrustMarkKind.HALF, b.mark)
        assertTrue(b.note.endsWith(ScienceText.NO_CHANGE), b.note)
    }

    @Test
    fun timeAsleepIsARangeWithoutAUsual() {
        val a = build(TrendsFake()).row(Metrics.SLEEP_ASLEEP)
        assertEquals("5 h 35–7 h 00", a.value)
        assertEquals(TrustMarkKind.HOLLOW, a.mark)
        assertEquals("rough estimate", a.tag)
        assertEquals(said(TrendsModel.ASLEEP_NOTE), a.note)
        assertFalse(a.showBar)
        assertNull(a.median)
        // provisional, gap, not worked out
        assertEquals(said(ScienceText.NIGHT_SO_FAR), build(TrendsFake(nightOf = { if (it == TODAY) night(it, provisional = true) else night(it) })).row(Metrics.SLEEP_ASLEEP).note)
        val gap = build(TrendsFake(nightOf = { if (it == TODAY) gapNight(it) else night(it) })).row(Metrics.SLEEP_ASLEEP)
        assertEquals("–", gap.value); assertEquals("no data last night", gap.note); assertEquals(TrustMarkKind.NONE, gap.mark)
        assertEquals(ScienceText.NOT_WORKED_OUT_SHORT, build(TrendsFake(nightOf = { if (it == TODAY) unknownNight(it) else night(it) })).row(Metrics.SLEEP_ASLEEP).note)
    }

    @Test
    fun sleepTimingShowsItsValuesOrWhatEachStillNeeds() {
        // v0.8 (S100 to S102): one row each for the middle of sleep, regularity and the free-day shift.
        val needs = build(TrendsFake()).extra.filter { it.metric == Metrics.SLEEP_MID }
        assertEquals(listOf(TrendsModel.MID_NAME, TrendsModel.SRI_NAME, TrendsModel.SHIFT_NAME), needs.map { it.name })
        assertTrue(needs.all { it.value == "–" })
        assertEquals(listOf("5 of 14 nights", "needs 7 days in a row", "needs 14 nights in 28"), saidAll(needs.map { it.note }))
        val f = TrendsFake(gateList = gates(have = 40, sriPassed = true), timingValue = TimingView(82.0, 9, 195.0, 40.0, 20, 0.93))
        val t = build(f).extra.filter { it.metric == Metrics.SLEEP_MID }
        assertEquals(listOf("03:15", "82", "40 min"), t.map { it.value })
        saidAll(t.map { it.note })
        assertTrue(t[1].note.startsWith("max 100"), t[1].note)
        // The index is not shown while its gate is locked, whatever the engine computed.
        f.gateList = gates(have = 40, sriPassed = false)
        assertEquals("–", build(f).extra.filter { it.metric == Metrics.SLEEP_MID }[1].value)
    }

    @Test
    fun energyIsYesterdaysRoughEstimateOrTheProfilePrompt() {
        val prompt = build(TrendsFake()).row(Metrics.ENERGY)
        assertEquals("Energy", prompt.name)
        assertEquals("–", prompt.value)
        assertEquals(ScienceText.PROFILE_PROMPT, prompt.note)
        assertEquals(TrendOpens.PROFILE, prompt.opens)
        val e = build(TrendsFake(profileValue = UserProfile(true, 1990, 180, 80.0))).row(Metrics.ENERGY)
        assertEquals("~2,100 kcal", e.value)
        assertEquals(TrustMarkKind.HOLLOW, e.mark)
        assertEquals("rough estimate", e.tag)
        assertTrue(e.note.startsWith("yesterday · resting ~"), e.note)
        assertEquals(TrendOpens.METRIC, e.opens)
        val none = build(TrendsFake(profileValue = UserProfile(true, 1990, 180, 80.0), dayOf = { day(it, energy = null) })).row(Metrics.ENERGY)
        assertEquals("–", none.value)
        assertEquals(TrustMarkKind.NONE, none.mark)
    }

    @Test
    fun theLockedRowSpeaksTheRawGatesWords() {
        val v = build(TrendsFake())
        assertEquals("HRV and breathing rate", v.locked.title)
        assertTrue(v.locked.locked)
        assertEquals(said("Locked: needs 3 clean fast captures. So far: about 1 samples per second."), v.locked.text)
        assertFalse("2 of 3" in v.locked.text)
        val open = build(TrendsFake(gateList = gates(have = 20, rawPassed = true)))
        // The app works out no HRV yet: the row stays locked when the capture gate has passed, as Limits says (review m7).
        assertTrue(open.locked.locked)
        assertEquals(said("Fast raw capture: unlocked (raw capture checked) · this app version does not work these out yet"), open.locked.text)
        // No gate row: the engine's reason for the locked metric and the capture check's verdict.
        val bare = build(TrendsFake(gateList = emptyList()))
        assertTrue(bare.locked.locked)
        assertTrue(bare.locked.text.startsWith("Locked: needs a 25 Hz raw capture"))
    }

    @Test
    fun aGreyedOrUnfinishedNightNeverGivesTheRowsValue() {
        val f = TrendsFake(gateList = gates(have = 9), changeOf = { learningChange(it) },
            nightOf = { if (it == TODAY) night(it, rhr = 99.0, grade = Grade.X) else night(it, rhr = 53.0) })
        val rhr = build(f).row(Metrics.RHR)
        assertEquals("53 bpm", rhr.value)
        assertTrue(rhr.note.startsWith("night to 10 Dec"))
        f.nightOf = { if (it == TODAY) night(it, rhr = 61.0, provisional = true) else night(it, rhr = 53.0) }
        assertEquals("53 bpm", build(f).row(Metrics.RHR).value)
    }

    @Test
    fun aFailingReadStillGivesEveryRowAndNoInventedValue() {
        val v = build(TrendsFake(failing = true))
        assertEquals(4 + 1, v.rows.size)
        for (r in v.rows) assertEquals("–", r.value)
        assertTrue(v.locked.locked)
        assertNotNull(v.extra.firstOrNull { it.metric == Metrics.ENERGY })
    }

    @Test
    fun theFixedTextsPassTheLint() {
        saidAll(listOf(TrendsModel.INTRO, TrendsModel.HEADER_LEFT, TrendsModel.HEADER_RIGHT, TrendsModel.LOCKED_TITLE, TrendsModel.LIMITS_TITLE,
            TrendsModel.LIMITS_SUB, TrendsModel.ASLEEP_NOTE, TrendsModel.TIMING_NAME, TrendsModel.EMPTY_TITLE, TrendsModel.EMPTY_BODY))
    }

    @Test
    fun theTailAndTheUsualAreCutFromTheChangeSentenceAlsoForClockTimes() {
        val full = ScienceText.change(change(Metrics.SLEEP_ONSET, mean = -30.0, delta = 10.0, spread = 25.0))
        assertEquals("7-night average 23:30, your usual 23:20 ±25 min: no meaningful change", said(full))
        assertEquals("no meaningful change", TrendsSupport.changeTail(full))
        assertEquals("your usual 23:20 ±25 min", TrendsSupport.changeUsual(full))
        assertNull(TrendsSupport.changeUsual("learning your usual"))
        assertEquals(listOf(9, 14), TrendsSupport.intsOf("9 of 14 nights"))
    }
}
