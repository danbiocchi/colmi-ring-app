@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.service.LastSyncs
import dev.ringlab.app.service.SyncAlarms
import dev.ringlab.app.service.SyncScheduler
import dev.ringlab.app.sync.SyncMode
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The sync timers, wired to nextSyncDecision, on virtual
 * time: the alarm is set for the planned moment, the timer fires and re-evaluates against
 * the clock then, a busy ring defers, the midnight guard moves a sync to 00:03, and the
 * not-connected mode only sets the 20:00 reminder.
 */
class SchedulerTest {
    private class FakeAlarms : SyncAlarms {
        val sync = mutableListOf<LocalDateTime?>()
        val reminder = mutableListOf<LocalDateTime?>()
        override fun setSyncAlarm(atLocal: LocalDateTime?) {
            sync.add(atLocal)
        }

        override fun setReminder(atLocal: LocalDateTime?) {
            reminder.add(atLocal)
        }
    }

    private class Rig(
        val scheduler: SyncScheduler,
        val alarms: FakeAlarms,
        val runs: MutableList<SyncMode>,
        var syncs: LastSyncs,
        var canSync: Boolean,
        var keepConnected: Boolean,
    )

    private fun t(text: String) = LocalDateTime.parse(text)

    private fun TestScope.rig(start: String, syncs: LastSyncs, keepConnected: Boolean = true, canSync: Boolean = true): Rig {
        val base = t(start).toJavaLocalDateTime()
        val alarms = FakeAlarms()
        val runs = mutableListOf<SyncMode>()
        lateinit var r: Rig
        val scheduler = SyncScheduler(
            backgroundScope,
            nowLocal = { base.plusNanos(testScheduler.currentTime * 1_000_000).withNano(0).toKotlinLocalDateTime() },
            lastSyncs = { r.syncs },
            keepConnected = { r.keepConnected },
            canSyncNow = { r.canSync },
            runSync = { mode, _ -> runs.add(mode) },
            alarms = alarms,
        )
        r = Rig(scheduler, alarms, runs, syncs, canSync, keepConnected)
        return r
    }

    @Test
    fun aRegularSyncIsPlanned3HoursAfterTheLastAndTheTimerRunsIt() = runTest {
        val r = rig("2026-12-04T11:00", LastSyncs(regular = t("2026-12-04T10:00"), full = t("2026-12-04T06:30")))
        val d = r.scheduler.evaluate()
        assertNotNull(d)
        assertEquals(SyncMode.REGULAR, d.mode)
        assertEquals(t("2026-12-04T13:00"), r.alarms.sync.last()) // the wake-up alarm for Doze
        assertEquals(null, r.alarms.reminder.last()) // no reminder in keep-connected mode
        assertTrue(r.runs.isEmpty())
        advanceTimeBy(2 * 3600_000L - 1_000)
        runCurrent()
        assertTrue(r.runs.isEmpty(), "not before 13:00")
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(listOf(SyncMode.REGULAR), r.runs) // the timer re-evaluated at 13:00 and ran it
    }

    @Test
    fun theDailyFullSyncRunsAtOnceAfter6WhenNoneRanToday() = runTest {
        val r = rig("2026-12-04T07:15", LastSyncs(regular = t("2026-12-04T05:00"), full = t("2026-12-03T06:10")))
        val d = r.scheduler.evaluate("connect")
        assertEquals(SyncMode.FULL, d?.mode)
        assertEquals(listOf(SyncMode.FULL), r.runs)
        assertEquals(null, r.alarms.sync.last())
    }

    @Test
    fun aDueSyncWaitsWhileTheRingIsBusyAndRunsOnTheRetry() = runTest {
        val r = rig(
            "2026-12-04T14:00",
            LastSyncs(regular = t("2026-12-04T10:00"), full = t("2026-12-04T06:30")),
            canSync = false,
        )
        r.scheduler.evaluate("push")
        assertTrue(r.runs.isEmpty())
        assertEquals(t("2026-12-04T14:15"), r.alarms.sync.last()) // looked at again in 15 min
        r.canSync = true
        advanceTimeBy(15 * 60_000L + 1_000)
        runCurrent()
        assertEquals(listOf(SyncMode.REGULAR), r.runs)
    }

    @Test
    fun noSyncStartsJustBeforeMidnightItIsMovedTo0003() = runTest {
        val r = rig("2026-12-04T23:59", LastSyncs(regular = t("2026-12-04T20:00"), full = t("2026-12-04T06:00")))
        val d = r.scheduler.evaluate()
        assertTrue(r.runs.isEmpty())
        assertEquals(t("2026-12-05T00:03"), d?.atLocal)
        assertEquals(t("2026-12-05T00:03"), r.alarms.sync.last())
        advanceTimeBy(4 * 60_000L + 1_000)
        runCurrent()
        assertEquals(listOf(SyncMode.REGULAR), r.runs) // re-evaluated against the real clock at 00:03
    }

    @Test
    fun notConnectedModeOnlySetsThe20ReminderWhileNothingSyncedToday() = runTest {
        val r = rig("2026-12-04T09:00", LastSyncs(regular = t("2026-12-03T21:00"), full = null), keepConnected = false)
        assertNull(r.scheduler.evaluate())
        assertEquals(null, r.alarms.sync.last())
        assertEquals(t("2026-12-04T20:00"), r.alarms.reminder.last())
        r.syncs = LastSyncs(regular = t("2026-12-04T08:30"), full = null)
        r.scheduler.evaluate()
        assertEquals(null, r.alarms.reminder.last()) // synced today: no reminder
        advanceTimeBy(24 * 3600_000L)
        runCurrent()
        assertTrue(r.runs.isEmpty()) // no BLE timers in this mode
    }

    @Test
    fun theForegroundRuleRunsNothingWithin30MinutesAndRegularOrFullOtherwise() = runTest {
        val r = rig("2026-12-04T12:00", LastSyncs(regular = t("2026-12-04T11:45"), full = null), keepConnected = false)
        assertNull(r.scheduler.foregroundDecision())
        r.syncs = LastSyncs(regular = t("2026-12-04T09:00"), full = t("2026-12-03T07:00"))
        assertEquals(SyncMode.REGULAR, r.scheduler.foregroundDecision()?.mode)
        r.syncs = LastSyncs(regular = t("2026-12-04T09:00"), full = null, quick = t("2026-12-04T11:50"))
        assertNull(r.scheduler.foregroundDecision()) // a QUICK fetch 10 min ago counts as "the last one"
        r.syncs = LastSyncs(null, null)
        assertEquals(SyncMode.FULL, r.scheduler.foregroundDecision()?.mode) // the first sync is FULL
    }
}
