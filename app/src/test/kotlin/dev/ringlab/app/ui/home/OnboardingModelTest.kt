package dev.ringlab.app.ui.home

import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.home.HomeFixtures.TODAY
import dev.ringlab.app.ui.home.HomeFixtures.ZONE
import dev.ringlab.app.ui.home.HomeFixtures.world
import dev.ringlab.core.Sample
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The steps of the first run and the per-day list after the first sync. */
class OnboardingModelTest {
    private fun hr(day: Int, hour: Int, minute: Int = 0) = Sample("hr", LocalDateTime(2026, 12, day, hour, minute), 300, 60.0)

    @Test
    fun beforeAnythingIsStoredEveryDayIsAGap() {
        val d = OnboardingModel.build(world().sources())
        assertEquals(7, d.days.size)
        assertEquals(0, d.stored)
        assertEquals("of 7 days hold data", said(d.caption))
        assertTrue(d.days.all { !it.stored && it.text == "no data" })
        assertEquals(TODAY, d.days.first().day, "newest first")
        assertEquals(TODAY.minusDays(6), d.days.last().day)
        assertEquals("Sat 5 Dec", said(d.days.first().label))
        assertEquals("Sun 29 Nov", said(d.days.last().label))
    }

    @Test
    fun aDayHoldsDataOrItIsAGapNeverAShare() {
        val w = world()
        // today, yesterday (a step row just before midnight), two days ago (just after midnight), four days ago
        w.store.addSamples(
            w.deviceId, null, listOf(hr(5, 8), hr(5, 8, 5), hr(3, 0, 5), hr(4, 23, 55).copy(metric = "steps"), hr(1, 12)), ZONE,
        )
        // outside the 7 days: not listed
        w.store.addSamples(w.deviceId, null, listOf(Sample("hr", LocalDateTime(2026, 11, 27, 12, 0), 300, 60.0)), ZONE)
        val d = OnboardingModel.build(w.sources())
        val stored = d.days.filter { it.stored }.map { it.day }
        assertEquals(listOf(TODAY, TODAY.minusDays(1), TODAY.minusDays(2), TODAY.minusDays(4)), stored)
        assertEquals(4, d.stored)
        for (day in d.days) {
            assertEquals(if (day.stored) "stored" else "no data", said(day.text))
            assertFalse("%" in day.text)
        }
    }

    @Test
    fun theStepsOfTheFirstRun() {
        assertEquals(1, OnboardingModel.step(reached = 1, connected = false))
        assertEquals(2, OnboardingModel.step(reached = 1, connected = true), "a connected ring ends step 1")
        assertEquals(2, OnboardingModel.step(reached = 2, connected = false), "a dropped link does not go back")
        assertEquals(3, OnboardingModel.step(reached = 3, connected = false), "continue without a ring")
        assertEquals(3, OnboardingModel.step(reached = 9, connected = true))
        assertEquals("Step 1 of 3", said(OnboardingModel.stepLabel(1)))
        assertEquals("Step 2 of 3", said(OnboardingModel.stepLabel(2)))
        assertEquals("Step 3 of 3", said(OnboardingModel.stepLabel(7)))
    }

    @Test
    fun continueInTheBackgroundOnlyWhenSomethingHoldsTheRing() {
        assertEquals("Continue in the background", said(OnboardingModel.continueLabel(syncing = true, background = true)))
        assertEquals("Continue", said(OnboardingModel.continueLabel(syncing = true, background = false)))
        assertEquals("Continue", OnboardingModel.continueLabel(syncing = false, background = true))
    }

    @Test
    fun theFixedTextsPassTheLintAndNameTheRealCounts() {
        saidAll(
            listOf(
                OnboardingModel.TITLE_RING, OnboardingModel.TITLE_SYNC, OnboardingModel.TITLE_LEGEND, OnboardingModel.SCAN_HINT,
                OnboardingModel.SCAN_LOCATION, OnboardingModel.SCAN_EMPTY, OnboardingModel.SCAN_BLUETOOTH_OFF,
                OnboardingModel.SYNC_INTRO, OnboardingModel.SYNC_NOT_CONNECTED, OnboardingModel.GAPS_INFO, OnboardingModel.NOT_READ,
                OnboardingModel.LEARNS_TITLE, OnboardingModel.LEARNS_BODY, OnboardingModel.LEARNS_DETAIL,
            ),
        )
        // 14 for trends, 28 until the usual is no longer provisional, 30 for the calendar colours
        assertEquals(
            "Trends start at 14 usable nights, calendar colours at 30. Your usual is provisional until 28.",
            OnboardingModel.LEARNS_DETAIL,
        )
        // nothing about days that "left the ring"
        assertEquals("Keep the ring near the phone.", OnboardingModel.GAPS_INFO)
        assertEquals("R09 · signal -60", said(OnboardingModel.ringLine(-60, "R09")))
        assertEquals("- · signal -80", OnboardingModel.ringLine(-80, null))
    }
}
