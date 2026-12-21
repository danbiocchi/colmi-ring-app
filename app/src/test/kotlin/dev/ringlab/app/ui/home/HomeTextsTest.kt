package dev.ringlab.app.ui.home

import dev.ringlab.app.data.HomeData
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.ScienceText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The connection words of Home and the collapsed "Today's readings" block. */
class HomeTextsTest {
    @Test
    fun theStatusPill() {
        assertEquals("R09 connected · 62%", said(HomeTexts.statusPill("R09", true, false, 62, false)))
        assertEquals("R09 connected · 62% · charging", said(HomeTexts.statusPill("R09", true, false, 62, true)))
        // no battery reading: no percentage is made up
        assertEquals("R09 connected", said(HomeTexts.statusPill("R09", true, false, null, false)))
        assertEquals("R09 connecting…", said(HomeTexts.statusPill("R09", false, true, 62, false)))
        assertEquals("R09 not connected", said(HomeTexts.statusPill("R09", false, false, 62, false)))
        assertEquals("No ring yet", said(HomeTexts.statusPill(null, false, false, null, false)))
        assertEquals("Ring connected", said(HomeTexts.statusPill(" ", true, false, null, false)))
    }

    @Test
    fun theStageLineAndTheConnectButton() {
        assertNull(HomeTexts.stageLine(connected = true, homeStage = "Looking for the ring ...", hasRing = true))
        assertEquals("Looking for the ring ...", HomeTexts.stageLine(false, "Looking for the ring ...", true))
        assertEquals("Not connected.", said(HomeTexts.stageLine(false, "", true)!!))
        assertEquals(HomeTexts.NO_RING_LINE, said(HomeTexts.stageLine(false, "", false)!!))
        assertEquals("Connect", HomeTexts.connectLabel(""))
        assertEquals("Try again", HomeTexts.connectLabel("Ring not found."))
    }

    @Test
    fun theSyncRunningLineKeepsTheSentencesOfTheOldHome() {
        assertEquals("Keep the app open.", said(HomeTexts.syncRunningLine(background = false)))
        assertEquals("Sync running in the background connection.", said(HomeTexts.syncRunningLine(background = true)))
    }

    @Test
    fun thePermissionSentencesFollowTheAndroidVersion() {
        assertEquals(listOf(HomeTexts.PERMISSION_NEARBY, HomeTexts.PERMISSION_HELP), saidAll(HomeTexts.permissionLines(true)))
        assertEquals(listOf(HomeTexts.PERMISSION_LOCATION, HomeTexts.PERMISSION_HELP), saidAll(HomeTexts.permissionLines(false)))
        saidAll(listOf(HomeTexts.BLUETOOTH_OFF, HomeTexts.READING, HomeTexts.RECENT_NONE, HomeTexts.RECENT_TITLE, HomeTexts.TODAY_TITLE))
    }

    @Test
    fun todaysReadingsKeepEveryLineOfTheOldHome() {
        // v0.8: the lines that repeat a Home card (last stored, last night, resting heart rate, ring steps) are left out.
        val empty = HomeData()
        assertEquals(
            listOf("Today: no readings yet"),
            saidAll(HomeTexts.todayLines(empty, emptyList())),
        )
        val full = HomeData(
            lastStored = "Last stored: 62 bpm, 14 min ago",
            today = ScienceText.dayHr("Today", 91, 13, 52.0, 115.0, 70.0),
            liveToday = "Live today (ring estimate): 58-74 bpm, avg 63 (412 readings)",
            sleep = "Last night: in bed about 00:55–07:45 (±30 min; ring's record, not checked; ring estimate)",
            naps = "Naps today: 1 (ring record, not checked)",
            restingHr = "Resting heart rate last night: 54 bpm (ring estimate, 61 of 82 expected readings)",
        )
        val extra = listOf("Ring battery: 62%, 3900 mV (read 09:12)", "Steps so far on the ring: 4,200 (ring estimate)")
        assertEquals(
            // The battery line without the millivolts.
            // v0.9: the estimate notation: "~" before a ring value, the ring's record named shortly.
            // The day's heart rate and the live average are ring numbers too
            listOf(
                "Today: ~52–115 bpm, median ~70 (104 readings, 13 greyed)", "Live today: ~58-74 bpm, avg ~63 (412 readings)",
                "Naps today: 1 (ring's record)", "Ring battery: 62% (read 09:12)",
            ),
            saidAll(HomeTexts.todayLines(full, extra)),
        )
    }
}
