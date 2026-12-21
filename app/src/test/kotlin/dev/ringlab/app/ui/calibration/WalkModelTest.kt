package dev.ringlab.app.ui.calibration

import dev.ringlab.app.MemoryExtraStore
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.ui.FakeScience
import dev.ringlab.app.ui.LiveSteps
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.StepTap
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.WalkCheck
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The counted walk: flow step, table rows, the hidden-count rule. Texts pass the claims lint. */
class WalkModelTest {
    private val today = LocalDate.of(2026, 12, 5)
    private val none = StepCalibrationView(false, null, null, null, emptyMap())
    private val onePace = StepCalibrationView(false, null, null, null, mapOf("slow" to 2))
    private val agreed = StepCalibrationView(true, 1.04, 1.03, 1.05, mapOf("slow" to 1, "normal" to 1, "brisk" to 2), pacesAgree = true)
    private val disagree = StepCalibrationView(true, 1.04, 0.95, 1.15, mapOf("slow" to 1, "normal" to 1, "brisk" to 1), pacesAgree = false)

    private fun sources(science: FakeScience): ScreenSources {
        val store = MemoryExtraStore()
        return ScreenSources(science, store, store, 1L, LocalDateTime.of(2026, 12, 5, 10, 0), ZoneId.of("UTC"), null, emptyList(), emptyList())
    }

    @Test
    fun theFixedTextsPassTheLint() {
        saidAll(
            listOf(
                WalkModel.TITLE, WalkModel.HIDDEN_NOTE, WalkModel.CARD_TITLE, WalkModel.THIS_RING_ONLY, WalkModel.NOT_READ,
                WalkModel.STATUS_CALIBRATED, WalkModel.STATUS_NOT_CALIBRATED, WalkModel.COUNT_SAVED_HIDDEN,
                ScienceText.WALK_INSTRUCTIONS,
            ),
        )
        assertEquals("Walk 200 steps", WalkModel.TITLE)
        assertEquals(200, WalkModel.DEFAULT_TRUE_STEPS)
        assertEquals(listOf("slow", "normal", "brisk"), WalkModel.PACES)
    }

    @Test
    fun buildReadsTheStoredCalibration() {
        val cal = WalkModel.build(sources(FakeScience(nightOf = { error("not read") }, calibration = onePace)))
        assertEquals(mapOf("slow" to 2, "normal" to 0, "brisk" to 0), cal.walksByPace)
        assertFalse(cal.calibrated)
    }

    @Test
    fun notCalibratedIsARoughEstimateWithoutARatio() {
        val cal = WalkModel.of(none)
        saidAll(cal.allText())
        assertNull(cal.allPaces)
        assertEquals("not calibrated", cal.status)
        assertEquals(TrustMarkKind.HOLLOW, cal.mark)
        assertEquals("rough estimate", cal.badge)
        assertEquals(WalkModel.PER_PACE_NEED, cal.sentence)
        assertEquals(listOf(WalkModel.THIS_RING_ONLY), cal.notes)
    }

    @Test
    fun calibratedAndAgreeingIsARingEstimateNeverSolid() {
        val cal = WalkModel.of(agreed)
        saidAll(cal.allText())
        assertEquals("×1.04 (1.03-1.05)", cal.allPaces)
        assertEquals("calibrated", cal.status)
        assertEquals(TrustMarkKind.HALF, cal.mark)
        assertEquals("ring estimate", cal.badge)
        assertEquals(ScienceText.stepCalibration(agreed), cal.sentence)
        assertTrue(cal.notes.first().contains(ScienceText.STEPS_HAND_NOTE))
    }

    @Test
    fun pacesThatDisagreeSaySoAndStayRough() {
        val cal = WalkModel.of(disagree)
        saidAll(cal.allText())
        assertEquals("calibrated, paces disagree", cal.status)
        assertTrue("calibrated, paces disagree" in cal.sentence)
        assertEquals(TrustMarkKind.HOLLOW, cal.mark)
        assertEquals("rough estimate", cal.badge)
        assertEquals("×1.04 (0.95-1.15)", cal.allPaces)
    }

    @Test
    fun theStepOfTheFlow() {
        assertEquals(WalkStep.READY, WalkModel.step(startTaken = false, stopTaken = false))
        assertEquals(WalkStep.READY, WalkModel.step(startTaken = false, stopTaken = true))
        assertEquals(WalkStep.WALKING, WalkModel.step(startTaken = true, stopTaken = false))
        assertEquals(WalkStep.STOPPED, WalkModel.step(startTaken = true, stopTaken = true))
    }

    @Test
    fun theOverlineCountsPacesNotWalks() {
        // 4 words at most; the pace is the picked chip.
        assertEquals(said("Walk 1 of 3"), WalkModel.overline(null, "slow"))
        assertEquals(said("Walk 1 of 3"), WalkModel.overline(emptyMap(), "normal"))
        assertEquals(said("Walk 2 of 3"), WalkModel.overline(mapOf("slow" to 2), "normal"))
        assertEquals(said("Extra walk · slow"), WalkModel.overline(mapOf("slow" to 2), "slow"))
        assertEquals(said("Extra walk · brisk"), WalkModel.overline(agreed.walksByPace, "brisk"))
    }

    @Test
    fun thePaceTheScreenOpensWith() {
        assertEquals("normal", WalkModel.nextPace(null))
        assertEquals("slow", WalkModel.nextPace(emptyMap()))
        assertEquals("normal", WalkModel.nextPace(mapOf("slow" to 1)))
        assertEquals("brisk", WalkModel.nextPace(mapOf("slow" to 1, "normal" to 3)))
        assertEquals("normal", WalkModel.nextPace(agreed.walksByPace))
    }

    @Test
    fun theRingCountIsHiddenFromStartUntilTheWalkIsSaved() {
        assertFalse(WalkModel.countHidden(WalkStep.READY))
        assertTrue(WalkModel.countHidden(WalkStep.WALKING))
        assertTrue(WalkModel.countHidden(WalkStep.STOPPED))
        // No line of a running or stopped walk holds the ring's total or the difference of the totals.
        val start = StepTap(4321, 2, today, "Ring step total: 4,321 (received 2 s ago)")
        val stop = StepTap(4529, 1, today, "Ring step total: 4,529 (received 1 s ago)")
        val shown = listOf(said(WalkModel.startLine(start)), said(WalkModel.stopLine(stop))) +
            saidAll(WalkModel.totalLines(WalkStep.WALKING)) + saidAll(WalkModel.totalLines(WalkStep.STOPPED)) +
            WalkStep.entries.filter { it != WalkStep.READY }.flatMap { step ->
                WalkModel.rows(WalkModel.of(onePace), "normal", step, emptyMap()).map { said(it.text) + " " + it.ratio }
            }
        for (line in shown) for (number in listOf("4321", "4,321", "4529", "4,529", "208")) {
            assertFalse(number in line, "$number shown in: $line")
        }
        saidAll(WalkModel.totalLines(WalkStep.READY))
    }

    @Test
    fun aRefusedPressKeepsTheControllersWords() {
        assertEquals(LiveSteps.NOT_CONNECTED, WalkModel.startLine(StepTap(null, null, today, LiveSteps.NOT_CONNECTED)))
        assertEquals(LiveSteps.stale(9), WalkModel.stopLine(StepTap(null, 9, today, LiveSteps.stale(9))))
        assertEquals(LiveSteps.NONE_YET, WalkModel.startLine(StepTap(null, null, today, LiveSteps.NONE_YET)))
    }

    @Test
    fun theTableRows() {
        val cal = WalkModel.of(onePace)
        val walking = WalkModel.rows(cal, "normal", WalkStep.WALKING, emptyMap())
        assertEquals(listOf("Slow", "Normal", "Brisk"), walking.map { it.label })
        assertEquals(listOf("2 accepted walks", "walking now", "not started"), saidAll(walking.map { it.text }))
        assertEquals(listOf(WalkRowState.ACCEPTED, WalkRowState.WALKING, WalkRowState.NOT_STARTED), walking.map { it.state })
        assertEquals(listOf("–", "–", "–"), walking.map { it.ratio })

        val stopped = WalkModel.rows(cal, "normal", WalkStep.STOPPED, emptyMap())
        assertEquals(said("stopped, not saved yet"), stopped[1].text)

        // Saved during this visit: you · ring and the ratio by the engine's own rule.
        val saved = WalkModel.rows(cal, "brisk", WalkStep.READY, mapOf("normal" to SessionWalk(200, 208)))
        assertEquals("200 · 208", saved[1].text)
        assertEquals("×1.04", saved[1].ratio)
        assertEquals(WalkRowState.SAVED_NOW, saved[1].state)
        assertEquals("not started", saved[2].text)

        // A walk the engine does not accept never shows a ratio.
        val off = WalkModel.rows(cal, "slow", WalkStep.READY, mapOf("brisk" to SessionWalk(200, 20)))
        assertEquals(said("not counted"), off[2].ratio)
        assertEquals(said(WalkModel.sessionReason("brisk", SessionWalk(200, 20))!!), "the ring's count is too far from yours (ratio outside 0.5-2.0): count again")
        assertNull(WalkModel.sessionReason("normal", SessionWalk(200, 208)))

        // Nothing read yet: no row claims a stored walk.
        assertEquals(listOf("not started", "not started", "not started"), WalkModel.rows(null, "normal", WalkStep.READY, emptyMap()).map { it.text })
        assertEquals("1 accepted walk", WalkModel.rows(WalkModel.of(agreed), "brisk", WalkStep.READY, emptyMap())[0].text)
    }

    @Test
    fun theTypedCount() {
        assertEquals(200, WalkModel.trueSteps(" 200 "))
        assertNull(WalkModel.trueSteps("200.5"))
        assertNull(WalkModel.trueSteps(""))
        assertNull(WalkModel.trueStepsError("200"))
        said(WalkModel.trueStepsError("two hundred")!!)
    }

    @Test
    fun savingNeedsBothLiveTotalsAndNoRefusal() {
        assertTrue(WalkModel.canSave(WalkStep.STOPPED, 200, 1000, 1208, null))
        assertFalse(WalkModel.canSave(WalkStep.WALKING, 200, 1000, null, null))
        assertFalse(WalkModel.canSave(WalkStep.STOPPED, null, 1000, 1208, null))
        assertFalse(WalkModel.canSave(WalkStep.STOPPED, 200, 1000, 1208, WalkCheck.CROSSES_MIDNIGHT))
        // The refusal of a walk without live totals (typed totals stay refused) comes from WalkCheck.
        val refusal = WalkCheck.refuse(today, today, today, null, null)
        assertEquals(WalkCheck.NEEDS_LIVE_TOTALS, refusal)
        assertFalse(WalkModel.canSave(WalkStep.STOPPED, 200, 1000, 1208, refusal))
    }

    @Test
    fun whenARefusalIsShown() {
        assertNull(WalkModel.refusalShown(WalkStep.READY, false, null))
        assertNull(WalkModel.refusalShown(WalkStep.READY, false, WalkCheck.NEEDS_LIVE_TOTALS))
        assertNull(WalkModel.refusalShown(WalkStep.WALKING, false, WalkCheck.NEEDS_LIVE_TOTALS))
        assertEquals(WalkCheck.NEEDS_LIVE_TOTALS, WalkModel.refusalShown(WalkStep.WALKING, true, WalkCheck.NEEDS_LIVE_TOTALS))
        assertEquals(WalkCheck.CROSSES_MIDNIGHT, WalkModel.refusalShown(WalkStep.WALKING, false, WalkCheck.CROSSES_MIDNIGHT))
        assertEquals("x", WalkModel.refusalShown(WalkStep.STOPPED, true, "x"))
    }
}
