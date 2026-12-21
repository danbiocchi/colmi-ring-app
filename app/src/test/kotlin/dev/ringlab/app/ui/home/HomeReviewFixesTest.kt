package dev.ringlab.app.ui.home

import dev.ringlab.app.science.ValidationView
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.home.HomeFixtures.TODAY
import dev.ringlab.app.ui.home.HomeFixtures.USUAL
import dev.ringlab.app.ui.home.HomeFixtures.change
import dev.ringlab.app.ui.home.HomeFixtures.gates
import dev.ringlab.app.ui.home.HomeFixtures.night
import dev.ringlab.app.ui.home.HomeFixtures.rhr
import dev.ringlab.app.ui.home.HomeFixtures.saidAll
import dev.ringlab.app.ui.home.HomeFixtures.steps
import dev.ringlab.app.ui.home.HomeFixtures.window
import dev.ringlab.app.ui.home.HomeFixtures.world
import dev.ringlab.core.science.ChangeTier
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Home fixes of v0.7: validation words on every number, the short window line, honest steps. */
class HomeReviewFixesTest {
    @Test
    fun theWindowLineUnderTheTimesDoesNotRepeatThemOrTheBadge() {
        val line = "in bed about 00:55–07:45 (±30 min; ring's record, not checked; ring estimate)"
        // v0.8: the parts joined by " · "; the grade words left out when the chip beside the line says them
        assertEquals("±30 min · ring's record, not checked", said(HomeCards.windowNote(line, "ring estimate")))
        // without a badge beside it the grade words stay in the line
        assertEquals("±30 min · ring's record, not checked · ring estimate", HomeCards.windowNote(line, null))
        // a different badge does not remove words it does not say
        assertEquals("±30 min · ring's record, not checked · ring estimate", HomeCards.windowNote(line, "rough estimate"))
        assertEquals("ring estimate", HomeCards.windowNote("in bed about 00:55–07:45 (ring estimate)", "ring estimate"))
        assertEquals("", HomeCards.windowNote("in bed about 00:55–07:45", "ring estimate"))

        val n = assertIs<LastNight.Window>(HomeCards.build(world().sources()).lastNight)
        assertFalse("00:55" in n.windowNote || "07:45" in n.windowNote, n.windowNote)
        assertTrue(n.windowNote.isNotEmpty())
        // the full sentence is still in the model (and linted)
        assertTrue("00:55–07:45" in n.windowLine)
    }

    @Test
    fun everyNumberOfLastNightAndTheStepsCarryTheValidationWords() {
        val m = HomeCards.build(world().sources())
        saidAll(m)
        val n = assertIs<LastNight.Window>(m.lastNight)
        assertEquals(ScienceText.NOT_VALIDATED, n.validation)
        assertFalse(n.validated)
        assertEquals(ScienceText.NOT_VALIDATED, n.asleepValidation)
        assertFalse(n.asleepValidated)
        assertTrue(n.allText().containsAll(listOf(n.windowLine, n.windowNote, n.validation!!, n.asleepValidation!!)))
        assertEquals(ScienceText.NOT_VALIDATED, m.steps.badge)
        assertFalse(m.steps.validated)

        // a comparison that exists is said in the app's own sentence
        val v = ValidationView(Metrics.SLEEP_TIB, "Garmin", "garmin", false, 12, 4.0, -20.0, 28.0, null, null, null, false)
        val compared = HomeCards.build(world(nightOf = { night(it, window = window(it).copy(validation = v)) }).sources())
        val w = assertIs<LastNight.Window>(compared.lastNight)
        assertTrue(w.validated)
        assertEquals(said(ScienceText.badge(v)), w.validation)

        // a night that has not ended has no validation words yet; no step total, no badge
        val none = HomeCards.steps(steps(TODAY, value = null), null, null)
        assertNull(none.badge)
    }

    @Test
    fun aFinishedDayWithHoursWithoutDataShowsAtLeastOnTheBigNumber() {
        val incomplete = steps(TODAY, soFar = false).let { d -> d.copy(steps = d.steps!!.copy(status = MetricStatus.INSUFFICIENT)) }
        val card = HomeCards.steps(incomplete, null, null)
        assertEquals("≥ 6,200", said(card.value))
        assertTrue(card.lines.any { it.startsWith("at least 6,200 steps") }, card.lines.toString())
        // a full day and a day in progress carry no sign ("Steps so far" says the second)
        assertEquals("~6,200", HomeCards.steps(steps(TODAY, soFar = false), null, null).value)
        assertEquals("~6,200", HomeCards.steps(steps(TODAY, soFar = true), null, null).value)
        // the full greyed rule: a value the ring's software may have filled in is dashed whatever its grade
        val substituted = steps(TODAY).let { d -> d.copy(steps = d.steps!!.copy(provenance = Provenance.LIKELY_SUBSTITUTED, grade = Grade.B)) }
        assertEquals(TrustMarkKind.DASHED, HomeCards.steps(substituted, null, null).mark)
        assertEquals(TrustMarkKind.DASHED, HomeCards.steps(steps(TODAY, grade = Grade.X), null, null).mark)
    }

    @Test
    fun theUnusualNotesNightlyWordsFollowTheWeakestStoredGrade() {
        val likely = change(ChangeTier.LIKELY, mean = 58.0, delta = 4.0, beyond = 2, mayMessage = true)
        val values = mapOf(TODAY to 59.0, TODAY.minusDays(1) to 58.0)
        fun note(gradeOf: (LocalDate) -> Grade): UnusualNote {
            val nightOf = { d: LocalDate -> night(d, NightFlag.GREEN, rhr = rhr(d, values[d] ?: 54.0, grade = gradeOf(d), baseline = USUAL)) }
            val nights = (0L..6L).map { nightOf(TODAY.minusDays(it)) }
            return assertNotNull(HomeCards.unusual(likely, nightOf(TODAY), nights, emptyList()))
        }
        assertEquals("Fri ~58, Sat ~59 bpm", said(note { Grade.B }.nightly!!))
        // one grade C night among the shown ones makes the line a rough estimate
        assertEquals("Fri ~58, Sat ~59 bpm ○", said(note { if (it == TODAY) Grade.C else Grade.B }.nightly!!))
        assertTrue(note { Grade.C }.why().any { "Nightly values: rough estimate." in it })
        assertEquals("Fri ~58, Sat ~59 bpm ○", note { Grade.C }.nightly)
        assertTrue(gates(30).isNotEmpty())
    }
}
