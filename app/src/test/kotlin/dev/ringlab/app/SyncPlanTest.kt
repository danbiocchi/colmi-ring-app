package dev.ringlab.app

import dev.ringlab.app.sync.SyncMode
import dev.ringlab.app.sync.dataAtRisk
import dev.ringlab.app.sync.dayDepth
import dev.ringlab.app.sync.daysSinceLastSync
import dev.ringlab.app.sync.inMidnightGuard
import dev.ringlab.app.sync.nextSyncDecision
import dev.ringlab.app.sync.reminderAt
import dev.ringlab.app.sync.resolveMode
import dev.ringlab.app.sync.sleepDays
import dev.ringlab.app.sync.sleepRecordDays
import dev.ringlab.app.sync.temperatureDays
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pure sync planning. */
class SyncPlanTest {
    private fun t(day: Int, hour: Int, minute: Int = 0) = LocalDateTime(2026, 12, day, hour, minute)

    // -------------------------------------------------------------- dsl / D

    @Test
    fun dslCountsWholeLocalDaysSinceTheNewerOfRegularAndFull() {
        assertNull(daysSinceLastSync(t(4, 10), null, null))
        assertEquals(0, daysSinceLastSync(t(4, 10), t(4, 1), null))
        assertEquals(1, daysSinceLastSync(t(4, 0, 5), t(3, 23, 50), null)) // calendar days
        assertEquals(2, daysSinceLastSync(t(4, 10), t(1, 10), t(2, 9)))
        assertEquals(0, daysSinceLastSync(t(4, 10), t(5, 10), null)) // a sync "in the future" (clock change)
    }

    @Test
    fun theDayDepthOfEachMode() {
        assertEquals(15, dayDepth(SyncMode.FULL, 0))
        assertEquals(1, dayDepth(SyncMode.QUICK, 9))
        assertEquals(1, dayDepth(SyncMode.REGULAR, 0)) // days 0 and 1 are always included
        assertEquals(2, dayDepth(SyncMode.REGULAR, 1))
        assertEquals(8, dayDepth(SyncMode.REGULAR, 7))
        assertEquals(15, dayDepth(SyncMode.REGULAR, 30))
        assertEquals(15, dayDepth(SyncMode.REGULAR, null))
    }

    @Test
    fun sleepTemperatureAndRawSleepDaysOfEachMode() {
        assertEquals(0xFF, sleepDays(SyncMode.FULL, 0))
        assertEquals(1, sleepDays(SyncMode.QUICK, 5))
        assertEquals(1, sleepDays(SyncMode.REGULAR, 0))
        assertEquals(6, sleepDays(SyncMode.REGULAR, 9))
        assertEquals(6, temperatureDays(SyncMode.FULL, 0)) // never 7 or ff
        assertEquals(3, temperatureDays(SyncMode.REGULAR, 2))
        assertEquals(6, temperatureDays(SyncMode.REGULAR, null))
        assertEquals((0..15).toList(), sleepRecordDays(SyncMode.FULL))
        assertEquals(listOf(0), sleepRecordDays(SyncMode.REGULAR))
        assertEquals(emptyList(), sleepRecordDays(SyncMode.QUICK))
    }

    @Test
    fun aRegularBecomesFullOnTheFirstSyncAndAfterMoreThanSevenDays() {
        assertEquals(SyncMode.FULL, resolveMode(SyncMode.REGULAR, null))
        assertEquals(SyncMode.FULL, resolveMode(SyncMode.REGULAR, 8))
        assertEquals(SyncMode.REGULAR, resolveMode(SyncMode.REGULAR, 7))
        assertEquals(SyncMode.QUICK, resolveMode(SyncMode.QUICK, null))
    }

    @Test
    fun theDsLThresholdsOfDataAtRisk() {
        assertEquals(emptyList(), dataAtRisk(0))
        assertEquals(emptyList(), dataAtRisk(1))
        assertEquals(listOf("SpO2"), dataAtRisk(2))
        assertEquals(listOf("SpO2"), dataAtRisk(5))
        assertEquals(listOf("SpO2", "naps", "sleep", "temperature"), dataAtRisk(6))
        assertEquals(listOf("SpO2", "naps", "sleep", "temperature"), dataAtRisk(7))
        assertEquals(8, dataAtRisk(8).size)
        assertEquals(8, dataAtRisk(null).size)
    }

    // ---------------------------------------------------- keep-connected

    @Test
    fun theFirstSyncIsFullAtOnce() {
        val d = nextSyncDecision(t(4, 10), null, null, keepConnected = true)
        assertEquals(SyncMode.FULL, d.mode)
        assertEquals(t(4, 10), d.atLocal)
        assertTrue(d.dueAt(t(4, 10)))
    }

    @Test
    fun aDailyFullFromSixOClock() {
        val lastFull = t(3, 6, 30)
        val lastRegular = t(4, 4, 0)
        // before 06:00 the next plan is the 06:00 full, or the 3 h regular when that is earlier
        val early = nextSyncDecision(t(4, 5), lastRegular, lastFull, keepConnected = true)
        assertEquals(SyncMode.FULL, early.mode)
        assertEquals(t(4, 6), early.atLocal)
        assertFalse(early.dueAt(t(4, 5)))
        // at 06:00 it is due
        val due = nextSyncDecision(t(4, 6, 1), lastRegular, lastFull, keepConnected = true)
        assertEquals(SyncMode.FULL, due.mode)
        assertTrue(due.dueAt(t(4, 6, 1)))
        // once it ran today, the regular every 3 h
        val after = nextSyncDecision(t(4, 7), lastRegular, t(4, 6, 2), keepConnected = true)
        assertEquals(SyncMode.REGULAR, after.mode)
        assertEquals(t(4, 9, 2), after.atLocal)
    }

    @Test
    fun aRegularEveryThreeHours() {
        val d = nextSyncDecision(t(4, 13), t(4, 10), t(4, 6, 5), keepConnected = true)
        assertEquals(SyncMode.REGULAR, d.mode)
        assertTrue(d.dueAt(t(4, 13)))
        val notYet = nextSyncDecision(t(4, 12), t(4, 10), t(4, 6, 5), keepConnected = true)
        assertEquals(t(4, 13), notYet.atLocal)
    }

    @Test
    fun withNothingSucceededTodayTheEveningIsNeverLeftWithoutASync() {
        // The 21:30 guard ("no successful sync today") is covered by the daily full: from 06:00 a
        // day without a success always has a full due, so at 21:30 a sync is due either way.
        val none = nextSyncDecision(t(4, 21, 30), t(3, 23, 0), t(3, 6, 0), keepConnected = true)
        assertEquals(SyncMode.FULL, none.mode)
        assertTrue(none.dueAt(t(4, 21, 30)))
        assertTrue(none.reason.contains("daily full"))
        // with a success today the 3 h rhythm decides
        val d = nextSyncDecision(t(4, 21, 30), t(3, 23, 0), t(4, 6, 0), keepConnected = true)
        assertEquals(SyncMode.REGULAR, d.mode)
        assertTrue(d.dueAt(t(4, 21, 30)))
    }

    @Test
    fun theNextRegularIsPlannedThreeHoursAfterTheLastSuccess() {
        val d = nextSyncDecision(t(4, 21, 0), t(4, 18, 30), t(4, 6, 0), keepConnected = true)
        assertEquals(SyncMode.REGULAR, d.mode)
        assertEquals(t(4, 21, 30), d.atLocal)
    }

    @Test
    fun noSyncStartsFrom2358To0002() {
        assertTrue(inMidnightGuard(t(4, 23, 58)))
        assertTrue(inMidnightGuard(t(5, 0, 1)))
        assertFalse(inMidnightGuard(t(5, 0, 2)))
        assertFalse(inMidnightGuard(t(4, 23, 57)))
        // a regular due at 23:59 moves to 00:03 the next day
        val d = nextSyncDecision(t(4, 23, 59), t(4, 20, 30), t(4, 6, 0), keepConnected = true)
        assertEquals(SyncMode.REGULAR, d.mode)
        assertEquals(t(5, 0, 3), d.atLocal)
        assertFalse(d.dueAt(t(4, 23, 59)))
        assertTrue(d.reason.contains("00:03"))
        // planned for 00:01: moved to 00:03 as well
        val planned = nextSyncDecision(t(4, 22, 0), t(4, 21, 1), t(4, 6, 0), keepConnected = true)
        assertEquals(t(5, 0, 3), planned.atLocal)
        // after midnight, inside the guard
        val inside = nextSyncDecision(t(5, 0, 0), t(4, 20, 0), t(4, 6, 0), keepConnected = true)
        assertEquals(t(5, 0, 3), inside.atLocal)
    }

    @Test
    fun aLongGapMakesTheNextSyncFull() {
        val d = nextSyncDecision(t(20, 10), t(10, 10), null, keepConnected = true)
        assertEquals(SyncMode.FULL, d.mode)
        assertTrue(d.dueAt(t(20, 10)))
    }

    // ------------------------------------------------------ not connected

    @Test
    fun theForegroundRuleOfTheNotConnectedMode() {
        assertEquals(SyncMode.FULL, nextSyncDecision(t(4, 10), null, null, keepConnected = false).mode)
        assertEquals(SyncMode.QUICK, nextSyncDecision(t(4, 10), t(4, 9, 45), null, keepConnected = false).mode)
        assertEquals(SyncMode.REGULAR, nextSyncDecision(t(4, 10), t(4, 9, 29), null, keepConnected = false).mode)
        assertEquals(SyncMode.FULL, nextSyncDecision(t(20, 10), t(4, 9, 29), null, keepConnected = false).mode)
        val guard = nextSyncDecision(t(4, 23, 59), t(4, 9, 0), null, keepConnected = false)
        assertEquals(t(5, 0, 3), guard.atLocal)
    }

    @Test
    fun theEightPmReminderOnlyWithoutASyncToday() {
        assertEquals(t(4, 20), reminderAt(t(4, 9), t(3, 22)))
        assertEquals(t(4, 20), reminderAt(t(4, 9), null))
        assertNull(reminderAt(t(4, 19), t(4, 8)))
    }
}
