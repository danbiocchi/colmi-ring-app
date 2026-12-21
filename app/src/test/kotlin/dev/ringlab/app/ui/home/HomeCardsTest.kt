package dev.ringlab.app.ui.home

import dev.ringlab.app.design.RlGeometry
import dev.ringlab.app.design.TimeStretch
import dev.ringlab.app.science.ValidationView
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.home.HomeFixtures.NOW
import dev.ringlab.app.ui.home.HomeFixtures.TODAY
import dev.ringlab.app.ui.home.HomeFixtures.USUAL
import dev.ringlab.app.ui.home.HomeFixtures.change
import dev.ringlab.app.ui.home.HomeFixtures.gapNight
import dev.ringlab.app.ui.home.HomeFixtures.gates
import dev.ringlab.app.ui.home.HomeFixtures.night
import dev.ringlab.app.ui.home.HomeFixtures.notWorkedOut
import dev.ringlab.app.ui.home.HomeFixtures.rhr
import dev.ringlab.app.ui.home.HomeFixtures.saidAll
import dev.ringlab.app.ui.home.HomeFixtures.steps
import dev.ringlab.app.ui.home.HomeFixtures.window
import dev.ringlab.app.ui.home.HomeFixtures.world
import dev.ringlab.core.TodayTotals
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.ChangeTier
import dev.ringlab.core.science.Direction
import dev.ringlab.core.science.Gates
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.TagNames
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Every state of the Home cards, every text through the claims lint. */
class HomeCardsTest {
    // ---------------------------------------------------------------- header

    @Test
    fun theDateHeader() {
        assertEquals("Sat 5 Dec", said(HomeCards.dateText(TODAY)))
        assertEquals("Sat 5 Dec", HomeCards.build(world().sources()).date)
    }

    // ---------------------------------------------------------------- last night

    @Test
    fun aWorkedOutNightShowsTheWindowWithItsUncertaintyAndTheAsleepRangeAsARoughEstimate() {
        val m = HomeCards.build(world().sources())
        saidAll(m)
        val n = assertIs<LastNight.Window>(m.lastNight)
        assertEquals("00:55", n.onset)
        assertEquals("07:45", n.wake)
        assertEquals("~6 h 50 in bed", n.inBed)
        assertEquals(TimeStretch("00:55", "07:45"), n.stretch)
        assertEquals("in bed ~00:55–07:45 ±30 min", n.windowLine)
        // v0.9: the spread once on the face; the ring's record and the grade words behind "Why?"
        assertEquals("±30 min", n.windowNote)
        assertTrue(ScienceText.RING_RECORD_WHY in n.why && "Bedtime and wake: ring estimate." in n.why, "${n.why}")
        // a last night: half, never solid
        assertEquals(TrustMarkKind.HALF, n.mark)
        assertEquals("ring estimate", n.badge)
        // the two-sided range, no usual and no verdict for it; v0.8: "rough estimate" stands in the chip beside it
        // v0.14.1: the stored high end (7 h 00) is capped at the 6 h 50 in bed the card shows (NightShown), and says so
        assertEquals("asleep ~5 h 35–6 h 50 (within this window)", n.asleepLine)
        assertEquals(TrustMarkKind.HOLLOW, n.asleepMark)
        assertEquals("rough estimate", n.asleepBadge)
        assertFalse(n.soFar)
        assertTrue(n.gaps.isEmpty() && n.gapLines.isEmpty())
        // the bar: the stretch lies on the 21:00 to 09:00 axis
        val span = assertNotNull(RlGeometry.timeSpan(n.stretch.start, n.stretch.end))
        assertTrue(span.start > 0.3f && span.end < 0.95f, "$span")
    }

    @Test
    fun aGapInsideTheNightIsHatchedAndNamedWithoutACause() {
        val gaps = listOf("02:10" to "03:40")
        // v0.14.1: an asleep range as the engine gives it for 5 h 20 with data (its high end may pass that by one bin)
        val w = world(nightOf = {
            night(it, gaps = gaps, window = window(it, HomeFixtures.WINDOW_DETAIL + ("gapMin" to "90")))
                .let { n -> n.copy(asleep = n.asleep!!.copy(value = 350.0, value2 = 250.0)) }
        })
        val m = HomeCards.build(w.sources())
        saidAll(m)
        val n = assertIs<LastNight.Window>(m.lastNight)
        assertEquals(listOf(TimeStretch("02:10", "03:40")), n.gaps)
        // the app does not know why there were no readings
        assertEquals(listOf(ScienceText.gap("02:10", "03:40")), n.gapLines)
        // v0.8: the causes stand once behind "Why no readings?"
        assertFalse("charger" in n.gapLines.single())
        assertTrue("ring off the finger, on the charger" in ScienceText.GAP_WHY)
        // v0.14.1: capped at the time with data; the gap is named once, in its own line, not again here
        assertEquals("asleep ~4 h 10–5 h 20 (of the 5 h 20 with data in this window)", n.asleepLine)
    }

    @Test
    fun theStillBlockAndTheRingsRecordDisagreeing() {
        val detail = HomeFixtures.WINDOW_DETAIL + mapOf("edgeDisagrees" to "true", "stillStart" to "21:00", "vendorStart" to "00:55")
        val m = HomeCards.build(world(nightOf = { night(it, window = window(it, detail)) }).sources())
        saidAll(m)
        val n = assertIs<LastNight.Window>(m.lastNight)
        assertEquals(listOf("Bedtime: still from 21:00; ring's record starts 00:55"), n.edgeLines)
        // v0.9: the disagreement is detail behind "Why?", never on the face
        assertTrue(n.edgeLines.single() in n.why, "${n.why}")
        assertFalse(n.face().any { "ring's record" in it || "uncertain" in it }, "${n.face()}")
    }

    @Test
    fun timeAsleepIsNeverDrawnBetterThanHollow() {
        val better = { d: LocalDate ->
            val n = night(d)
            n.copy(asleep = n.asleep!!.copy(grade = Grade.A, provenance = Provenance.APP_COMPUTED))
        }
        val n = assertIs<LastNight.Window>(HomeCards.build(world(nightOf = better).sources()).lastNight)
        assertEquals(TrustMarkKind.HOLLOW, n.asleepMark)
        assertEquals("rough estimate", n.asleepBadge)
        val greyed = { d: LocalDate ->
            val x = night(d)
            x.copy(asleep = x.asleep!!.copy(grade = Grade.X, provenance = Provenance.LIKELY_SUBSTITUTED))
        }
        val g = assertIs<LastNight.Window>(HomeCards.build(world(nightOf = greyed).sources()).lastNight)
        assertEquals(TrustMarkKind.DASHED, g.asleepMark)
        assertEquals("may be filled in by the ring's software", said(g.asleepBadge!!))
    }

    @Test
    fun aNightWithoutANightlyRowIsNotWorkedOutYet() {
        val m = HomeCards.build(world(nightOf = { if (it == TODAY) notWorkedOut(it) else night(it) }).sources())
        saidAll(m)
        val n = assertIs<LastNight.Empty>(m.lastNight)
        assertEquals(LastNight.Empty.Kind.NOT_WORKED_OUT, n.kind)
        assertEquals("Not worked out yet: sync to update", n.title)
        assertFalse(n.showBar)
        assertEquals(HomeCards.NO_VALUE, m.restingHr.value)
        assertEquals(listOf(ScienceText.NOT_WORKED_OUT_SHORT), m.restingHr.lines)
        assertNull(m.restingHr.badge)
        assertEquals(TrustMarkKind.NONE, m.restingHr.mark)
    }

    @Test
    fun anEngineFailureIsNotWorkedOutNeverAGuess() {
        val w = world()
        w.science.failNight = true
        val m = HomeCards.build(w.sources())
        saidAll(m)
        assertEquals(LastNight.Empty.Kind.NOT_WORKED_OUT, assertIs<LastNight.Empty>(m.lastNight).kind)
        assertEquals(HomeCards.NO_VALUE, m.restingHr.value)
    }

    @Test
    fun aGapNightIsHatchedFromEndToEndAndNothingIsFilledIn() {
        val m = HomeCards.build(world(nightOf = { if (it == TODAY) gapNight(it) else night(it) }).sources())
        saidAll(m)
        val n = assertIs<LastNight.Empty>(m.lastNight)
        assertEquals(LastNight.Empty.Kind.GAP_NIGHT, n.kind)
        assertEquals(ScienceText.GAP_NIGHT, n.title)
        assertEquals(HomeCards.GAP_NIGHT_BODY, n.body)
        assertEquals(listOf(TimeStretch("21:00", "09:00")), n.gaps)
        val span = assertNotNull(RlGeometry.timeSpan("21:00", "09:00"))
        assertEquals(0f, span.start)
        assertEquals(1f, span.end)
        assertEquals(listOf("no data"), m.restingHr.lines)
        assertFalse(m.learningStandalone)
    }

    @Test
    fun aNightSyncedBeforeItEndedIsShownSoFarWithoutAsleepBadgeOrComparison() {
        val detail = HomeFixtures.WINDOW_DETAIL + ("provisional" to "true")
        val soFarRhr = rhr(TODAY, baseline = USUAL).copy(detail = mapOf("provisional" to "true"))
        val w = world(nightOf = { night(it, window = window(it, detail), rhr = soFarRhr) }, gates = gates(30), change = change())
        val m = HomeCards.build(w.sources())
        saidAll(m)
        val n = assertIs<LastNight.Window>(m.lastNight)
        assertTrue(n.soFar)
        assertEquals("so far", n.inBed)
        assertEquals("so far ~00:55–07:45 (${ScienceText.NIGHT_SO_FAR})", n.windowLine)
        assertNull(n.asleepLine)
        assertNull(n.asleepBadge)
        assertNull(n.badge)
        assertEquals("~54", m.restingHr.value)
        assertEquals("bpm so far", m.restingHr.unit)
        assertEquals(listOf("61 readings; ${ScienceText.NIGHT_SO_FAR}"), m.restingHr.lines)
        assertNull(m.restingHr.badge)
        assertNull(m.restingHr.usualMedian)
    }

    @Test
    fun dayOneNoNightRecordedYet() {
        // never synced, nothing stored: no row for any night
        val w = world(nightOf = { notWorkedOut(it) }, gates = gates(0), dayOf = { steps(it, value = null) })
        val m = HomeCards.build(w.sources(lastSync = null))
        saidAll(m)
        val n = assertIs<LastNight.Empty>(m.lastNight)
        assertEquals(LastNight.Empty.Kind.NO_NIGHT, n.kind)
        assertEquals("No night yet", n.title)
        assertTrue(n.showBar && n.gaps.isEmpty())
        assertTrue(m.learningStandalone)
        val learning = assertNotNull(m.learning)
        assertEquals(0, learning.have)
        assertEquals(14, learning.need)
        assertEquals("Learning your usual", learning.title)
        assertEquals(
            "Comparisons start after 14 usable nights.",
            learning.body,
        )
        assertEquals(listOf(HomeCards.NEEDS_ONE_NIGHT), m.restingHr.lines)
        assertEquals(HomeCards.NOT_SYNCED, m.sync.title)
        assertTrue(m.sync.neverSynced)
        // after the first sync the night is a stored no-data row: still "no night recorded yet" while no night ever had data
        val synced = HomeCards.build(world(nightOf = { gapNight(it) }, gates = gates(0)).sources())
        saidAll(synced)
        assertEquals(LastNight.Empty.Kind.NO_NIGHT, assertIs<LastNight.Empty>(synced.lastNight).kind)
        assertEquals("Synced 09:12", synced.sync.title)
    }

    @Test
    fun withoutAStoredRingTheDayOneCards() {
        val m = HomeCards.noRing(NOW)
        saidAll(m)
        assertEquals("Sat 5 Dec", m.date)
        assertEquals(LastNight.Empty.Kind.NO_NIGHT, assertIs<LastNight.Empty>(m.lastNight).kind)
        assertEquals(0, m.learning!!.have)
        assertEquals(14, m.learning!!.need)
        assertTrue(m.learningStandalone)
        assertEquals(HomeCards.NO_VALUE, m.restingHr.value)
        assertEquals(HomeCards.NO_VALUE, m.steps.value)
        assertEquals(listOf(HomeCards.NO_STEPS), m.steps.lines)
        assertNull(m.greyed)
        assertNull(m.unusual)
        assertNull(m.quietLine)
        assertTrue(m.sync.neverSynced)
    }

    // ---------------------------------------------------------------- learning

    @Test
    fun learningProgressComesFromTheTrendsGate() {
        assertEquals(9, HomeCards.learning(gates(9))!!.have)
        assertEquals(14, HomeCards.learning(gates(9))!!.need)
        assertNull(HomeCards.learning(gates(14)), "passed: no learning card")
        assertNull(HomeCards.learning(emptyList()), "gates unknown: nothing is claimed")
        val odd = gates(3).map { if (it.gate == Gates.TRENDS) it.copy(have = "some nights") else it }
        assertNull(HomeCards.learning(odd))
        val m = HomeCards.build(world(gates = gates(9)).sources())
        assertEquals(9, m.learning!!.have)
        assertFalse(m.learningStandalone, "a night exists: the progress sits inside the resting heart rate card")
    }

    // ---------------------------------------------------------------- resting heart rate

    @Test
    fun restingHeartRateWhileLearningIsNotCompared() {
        val m = HomeCards.build(world(gates = gates(6)).sources())
        saidAll(m)
        val r = m.restingHr
        assertEquals("~54", r.value)
        assertEquals("bpm", r.unit)
        assertEquals(TrustMarkKind.HALF, r.mark)
        assertEquals(listOf("last night · 61 of 82 expected readings", HomeCards.NOT_COMPARED), r.lines)
        assertNull(r.usualMedian)
        assertNull(r.usualSpread)
        assertEquals(ScienceText.NOT_VALIDATED, r.badge)
        assertFalse(r.validated)
    }

    @Test
    fun restingHeartRateWithoutAUsualAndWithoutTheGateSaysHowFarTheUsualIs() {
        val m = HomeCards.build(world(gates = emptyList()).sources())
        saidAll(m)
        assertEquals(listOf("last night · 61 of 82 expected readings", "learning your usual: 6 of 14 nights"), m.restingHr.lines)
    }

    @Test
    fun restingHeartRateWithAUsualShowsTheUsualAndTheChangeWords() {
        val w = world(nightOf = { night(it, rhr = rhr(it, 53.0, baseline = USUAL)) }, gates = gates(30), change = change())
        val m = HomeCards.build(w.sources())
        saidAll(m)
        val r = m.restingHr
        assertEquals("~53", r.value)
        assertEquals(
            listOf("last night · 61 of 82 expected readings", "your usual 54 ±2 · 7-night average ~55 · " + ScienceText.NO_CHANGE),
            r.lines,
        )
        assertEquals(54.0, r.usualMedian)
        assertEquals(2.0, r.usualSpread)
        assertEquals(53.0, r.barValue)
        assertNull(m.learning)
    }

    @Test
    fun aProvisionalUsualSaysTooEarlyToSay() {
        val prov = USUAL.copy(state = BaselineState.PROVISIONAL, nights = 19)
        val w = world(nightOf = { night(it, rhr = rhr(it, baseline = prov)) }, gates = gates(19), change = change(provisional = true))
        val m = HomeCards.build(w.sources())
        saidAll(m)
        assertEquals(
            // A line over 12 words puts the change words on their own line; every word stays.
            listOf("your usual 54 ±2 (provisional, 19 nights) · 7-night average ~55", "too early to say"),
            m.restingHr.lines.drop(1),
        )
    }

    @Test
    fun aUsualWithoutAWeekOfNightsShowsOnlyTheUsualWords() {
        val w = world(
            nightOf = { night(it, rhr = rhr(it, baseline = USUAL)) }, gates = gates(30), change = change(mean = null, delta = null),
        )
        val m = HomeCards.build(w.sources())
        saidAll(m)
        assertEquals(listOf("last night · 61 of 82 expected readings", "your usual 54 bpm"), m.restingHr.lines)
        assertEquals(54.0, m.restingHr.usualMedian)
    }

    @Test
    fun aRoughRestingHeartRateIsHollowAndAGreyedOneDashed() {
        val c = HomeCards.build(world(nightOf = { night(it, rhr = rhr(it, grade = Grade.C)) }).sources())
        saidAll(c)
        assertEquals(TrustMarkKind.HOLLOW, c.restingHr.mark)
        // v0.8: the grade words stand in the card's badge; the line says where the value comes from.
        assertEquals("rough estimate", c.restingHr.grade)
        assertTrue(c.restingHr.lines.first().startsWith("last night · "), "${c.restingHr.lines}")
        val greyed = { d: LocalDate -> night(d, rhr = rhr(d).copy(provenance = Provenance.LIKELY_SUBSTITUTED, grade = Grade.X)) }
        assertEquals(TrustMarkKind.DASHED, HomeCards.build(world(nightOf = greyed).sources()).restingHr.mark)
        // a value stored without a tag is never drawn better than hollow
        val untagged = { d: LocalDate -> night(d, rhr = rhr(d).copy(provenance = Provenance.NO_DATA, grade = null)) }
        assertEquals(TrustMarkKind.HOLLOW, HomeCards.build(world(nightOf = untagged).sources()).restingHr.mark)
    }

    @Test
    fun tooFewReadingsGiveTheInsufficientTextAndNoNumber() {
        val few = rhr(TODAY).copy(status = MetricStatus.INSUFFICIENT, value = null, n = 4)
        val m = HomeCards.build(world(nightOf = { night(it, rhr = few) }).sources())
        saidAll(m)
        assertEquals(HomeCards.NO_VALUE, m.restingHr.value)
        assertEquals(listOf(ScienceText.insufficient(4, 6)), m.restingHr.lines)
        assertNull(m.restingHr.badge)
    }

    @Test
    fun aComparisonWithAReferenceShowsItsSentence() {
        val v = ValidationView(Metrics.RHR, "Garmin Venu Sq 2", "wrist", false, 21, -1.2, -4.1, 1.7, null, null, null, false)
        val m = HomeCards.build(world(nightOf = { night(it, rhr = rhr(it).copy(validation = v)) }).sources())
        saidAll(m)
        assertTrue(m.restingHr.validated)
        assertEquals(ScienceText.badge(v), m.restingHr.badge)
    }

    // ---------------------------------------------------------------- steps, greyed readings

    @Test
    fun stepsSoFarNotCalibratedAreHollowWithTheLinkToTheCountedWalks() {
        val w = world(dayOf = { steps(it) })
        w.store.addTodayTotals(
            w.deviceId, "2026-12-05T08:12:00Z", kotlinx.datetime.LocalDate(2026, 12, 5), "48", TodayTotals(6200, 0, 0, null, ""),
        )
        val m = HomeCards.build(w.sources())
        saidAll(m)
        val s = m.steps
        assertEquals("Steps", s.overline)
        assertEquals("~6,200", s.value)
        assertEquals(TrustMarkKind.HOLLOW, s.mark)
        // v0.8: the grade stands in the badge; the lines say where the count comes from and that it is not calibrated.
        // A part-day count says "so far" with its time first; no separate footer.
        assertEquals(listOf("so far · 09:12", "ring count · not calibrated"), s.lines)
        assertEquals(HomeCards.WALK_LINK, s.walkLink)
        assertEquals(null, s.asOf)
    }

    @Test
    fun calibratedStepsWithAgreeingPacesAreARingEstimate() {
        val w = world(dayOf = { steps(it, calibrated = 6500.0, grade = Grade.B) }, calibration = HomeFixtures.CALIBRATED)
        val m = HomeCards.build(w.sources())
        saidAll(m)
        assertEquals(TrustMarkKind.HALF, m.steps.mark)
        assertNull(m.steps.walkLink)
        assertNull(m.steps.asOf, "no total of today stored: no time is shown")
        // the app's sentence, no multiplier
        assertEquals(
            listOf("ring count", "so far ~6,500 corrected with your walking ratio; hand movements can still add steps"),
            m.steps.lines,
        )
        // calibrated but the paces disagree: stays hollow
        val disagree = HomeCards.steps(steps(TODAY, calibrated = 6500.0), HomeFixtures.CALIBRATED.copy(pacesAgree = false), null)
        assertEquals(TrustMarkKind.HOLLOW, disagree.mark)
        disagree.lines.forEach { said(it) }
        assertTrue(disagree.lines.any { "calibrated, paces disagree" in it }, "${disagree.lines}")
        assertEquals(TrustMarkKind.DASHED, HomeCards.steps(steps(TODAY, grade = Grade.X), HomeFixtures.CALIBRATED, null).mark)
    }

    @Test
    fun noStepTotalForTodayIsSaidAndATotalOfYesterdayGivesNoTime() {
        val w = world(dayOf = { steps(it, value = null) })
        w.store.addTodayTotals(
            w.deviceId, "2026-12-04T20:40:00Z", kotlinx.datetime.LocalDate(2026, 12, 4), "48", TodayTotals(9000, 0, 0, null, ""),
        )
        val m = HomeCards.build(w.sources())
        saidAll(m)
        assertEquals(HomeCards.NO_VALUE, m.steps.value)
        assertEquals(listOf(HomeCards.NO_STEPS), m.steps.lines)
        assertEquals(TrustMarkKind.NONE, m.steps.mark)
        assertNull(m.steps.asOf)
        assertNull(HomeCards.asOfText("not a time", HomeFixtures.ZONE))
        // a finished day is not called "so far"
        assertEquals("Steps", HomeCards.steps(steps(TODAY, soFar = false), null, null).overline)
    }

    @Test
    fun greyedReadingsAreACountAndNeverAValue() {
        assertNull(HomeCards.build(world(dayOf = { steps(it) }).sources()).greyed)
        // FakeScience's day: 90 usable, 5 greyed
        val m = HomeCards.build(world().sources())
        saidAll(m)
        val g = assertNotNull(m.greyed)
        assertEquals("5 of 95 greyed", g.title)
        assertEquals("not in trends", g.text)
        // v0.9: what greyed means is behind "Why?"
        assertEquals("May be filled in by the ring's software.", g.why)
        // the slot of the design's oxygen card never shows an oxygen value
        assertFalse(listOf(g.overline, g.title, g.text).any { "SpO2" in it || "oxygen" in it.lowercase() || "%" in it })
    }

    // ---------------------------------------------------------------- sync

    @Test
    fun theSyncCard() {
        val today = HomeCards.sync(NOW.minusMinutes(18), NOW, emptyList())
        assertEquals("Synced 09:12", said(today.title))
        assertTrue(today.syncedToday)
        assertNull(today.riskLine)
        val yesterday = HomeCards.sync(TODAY.minusDays(1).atTime(21, 40), NOW, listOf("SpO2"))
        assertEquals("Last sync yesterday 21:40", said(yesterday.title))
        assertFalse(yesterday.syncedToday)
        // the at-risk sentence of the app, nothing about "everything stored"
        assertEquals("Data at risk at the next midnight: SpO2.", said(yesterday.riskLine!!))
        val older = HomeCards.sync(TODAY.minusDays(6).atTime(7, 5), NOW, listOf("SpO2", "naps", "sleep", "temperature"))
        assertEquals("Last sync Sun 29 Nov 07:05", said(older.title))
        assertEquals("Data at risk at the next midnight: SpO2, naps, sleep, temperature.", said(older.riskLine!!))
        val never = HomeCards.sync(null, NOW, listOf("SpO2"))
        assertEquals("Not synced yet", said(never.title))
        assertTrue(never.neverSynced && !never.syncedToday)
        // a last sync after "now" (the clock changed) counts as today
        assertTrue(HomeCards.sync(NOW.plusHours(3), NOW, emptyList()).syncedToday)
    }

    @Test
    fun theSyncCardBecomesTheHeroOnlyWhenNotSyncedTodayAndNotConnected() {
        val stale = HomeCards.sync(TODAY.minusDays(1).atTime(21, 40), NOW, emptyList())
        val fresh = HomeCards.sync(NOW, NOW, emptyList())
        assertTrue(HomeTexts.syncIsHero(stale, connected = false, syncing = false))
        assertFalse(HomeTexts.syncIsHero(stale, connected = true, syncing = false))
        assertFalse(HomeTexts.syncIsHero(stale, connected = false, syncing = true))
        assertFalse(HomeTexts.syncIsHero(fresh, connected = false, syncing = false))
        assertEquals("Sync running…", said(HomeTexts.syncTitle(stale, syncing = true)))
        assertEquals("Last sync yesterday 21:40", HomeTexts.syncTitle(stale, syncing = false))
    }

    // ---------------------------------------------------------------- unusual for you, the quiet line

    private val likely = change(ChangeTier.LIKELY, mean = 58.0, delta = 4.0, beyond = 2, mayMessage = true)

    @Test
    fun theUnusualNoteAppearsOnlyWhenTheAppMayMessage() {
        val values = mapOf(TODAY to 59.0, TODAY.minusDays(1) to 58.0)
        val nightOf = { d: LocalDate -> night(d, NightFlag.GREEN, rhr = rhr(d, values[d] ?: 54.0, baseline = USUAL)) }
        val tags = mapOf(TODAY.minusDays(1) to listOf<Pair<String, Double?>>(TagNames.ALCOHOL to 2.0))
        val m = HomeCards.build(world(nightOf = nightOf, gates = gates(30), change = likely, tags = tags).sources())
        saidAll(m)
        val u = assertNotNull(m.unusual)
        assertEquals("Unusual for you", u.overline)
        assertEquals("Resting heart rate: likely above your usual for 2 nights", u.headline)
        assertEquals("7-night average 58 bpm, your usual 54 bpm ±2", u.numbers)
        assertEquals("Fri ~58, Sat ~59 bpm", u.nightly)
        assertTrue(u.why().any { it.startsWith("Nightly values: ring estimate.") }, "${u.why()}")
        // The tag chips name the tags, so the reasons (behind "Why?") do not start "You tagged".
        // v0.9: the grade words of the nightly values lead the reasons behind "Why?"
        assertEquals("Nightly values: ring estimate. " + ScienceText.possibleReasons(listOf(TagNames.ALCOHOL), lead = false), u.reasons)
        assertTrue(u.reasons!!.contains("This is consistent with alcohol,"), u.reasons)
        assertEquals(listOf("alcohol · Fri"), u.tags)

        // not allowed to message: no note
        val quiet = listOf(
            likely.copy(mayMessage = false), likely.copy(provisional = true), likely.copy(tier = ChangeTier.POSSIBLE),
            likely.copy(tier = ChangeTier.NONE), likely.copy(blockedBy = "grade C"), likely.copy(mean7 = null, delta = null),
        )
        for (c in quiet) {
            assertNull(HomeCards.build(world(nightOf = nightOf, gates = gates(30), change = c).sources()).unusual, "$c")
        }
        assertNull(HomeCards.build(world(nightOf = nightOf, gates = gates(30), change = null).sources()).unusual)
    }

    @Test
    fun aChangeBelowYourUsualGivesNoReasons() {
        val below = likely.copy(direction = Direction.BELOW, delta = -4.0, mean7 = 50.0)
        val u = assertNotNull(HomeCards.unusual(below, night(TODAY, rhr = rhr(TODAY, baseline = USUAL)), emptyList(), emptyList()))
        assertEquals("Resting heart rate: likely below your usual for 2 nights", said(u.headline))
        said(u.numbers)
        assertNull(u.reasons)
        assertNull(u.nightly)
        assertTrue(u.tags.isEmpty())
    }

    @Test
    fun theQuietLineNeedsTheCalendarGateAndNoYellowOrRedNight() {
        fun nights(flags: List<NightFlag>) = flags.mapIndexed { i, f -> night(TODAY.minusDays(i.toLong()), f) }
        val green = List(7) { NightFlag.GREEN }
        assertEquals("Last 7 nights: nothing unusual for you.", said(HomeCards.quietLine(gates(30, true), nights(green))!!))
        assertNull(HomeCards.quietLine(gates(20, false), nights(green)), "the calendar gate has not passed")
        assertNull(HomeCards.quietLine(emptyList(), nights(green)))
        for (flag in listOf(NightFlag.YELLOW, NightFlag.RED)) {
            assertNull(HomeCards.quietLine(gates(30, true), nights(listOf(NightFlag.GREEN, flag) + green.take(5))), "$flag")
        }
        // nights that could not be judged are not called quiet
        val partly = listOf(
            NightFlag.GREEN, NightFlag.NO_DATA, NightFlag.GREEN, NightFlag.ANNOTATED, NightFlag.GREEN, NightFlag.GREEN, NightFlag.LEARNING,
        )
        assertEquals(
            "Last 7 nights: nothing unusual for you (4 judged).",
            said(HomeCards.quietLine(gates(30, true), nights(partly))!!),
        )
        assertNull(HomeCards.quietLine(gates(30, true), nights(List(7) { NightFlag.NO_DATA })))
        // through build
        val m = HomeCards.build(world(nightOf = { night(it, NightFlag.GREEN) }, gates = gates(30, true)).sources())
        assertEquals(HomeCards.QUIET_ALL, m.quietLine)
        val red = { d: LocalDate -> night(d, if (d == TODAY.minusDays(3)) NightFlag.RED else NightFlag.GREEN) }
        assertNull(HomeCards.build(world(nightOf = red, gates = gates(30, true)).sources()).quietLine)
    }

    @Test
    fun theModelReadsOnlyThroughTheFacadeAndNeverWrites() {
        val w = world()
        HomeCards.build(w.sources())
        assertTrue(w.science.base.actions.isEmpty(), "${w.science.base.actions}")
    }
}
