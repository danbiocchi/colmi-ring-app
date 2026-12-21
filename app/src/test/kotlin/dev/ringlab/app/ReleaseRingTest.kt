@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.live.LiveSession
import dev.ringlab.app.sensors.MeasureSession
import dev.ringlab.app.sensors.RawSession
import dev.ringlab.app.sensors.RingActivities
import dev.ringlab.app.service.LastSyncs
import dev.ringlab.app.service.ReconnectLoop
import dev.ringlab.app.service.ReleaseFlagStore
import dev.ringlab.app.service.ReleaseTexts
import dev.ringlab.app.service.ReleasedRings
import dev.ringlab.app.service.RingRelease
import dev.ringlab.app.service.SyncAlarms
import dev.ringlab.app.service.SyncScheduler
import dev.ringlab.app.service.endRingConnection
import dev.ringlab.app.sync.PushHandler
import dev.ringlab.app.sync.SyncMode
import dev.ringlab.app.sync.syncAll
import dev.ringlab.core.Protocol
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * v0.12 "Release ring": the released flag (per ring, stored), every gate the automatic paths ask, the stored flag across
 * a "process restart", and a release during a sync (it ends the sync exactly as Disconnect does: nothing new is sent,
 * the run is finished with a note, the pending pushes are written). The controller's wiring is pinned by
 * ReleaseWiringTest (source checks: the controller needs an Android context).
 */
class ReleaseRingTest {
    private val r09 = "AA:BB:CC:DD:E0:07"
    private val r12 = "AA:BB:CC:DD:E0:09"

    /** The flags in a map, as SharedPreferences would keep them; a new [ReleasedRings] on it = a new process. */
    private class MemoryFlags(var remembered: String? = null) : ReleaseFlagStore {
        var saved: Set<String> = emptySet()
        var saves = 0
        override fun load(): Set<String> = saved
        override fun save(released: Set<String>) {
            saved = released.toSet()
            saves++
        }
        override fun rememberedAddress(): String? = remembered
    }

    // ---------------------------------------------------------------- the flag

    @Test
    fun theFlagIsPerRingAndIgnoresCase() {
        val set = RingRelease.release(emptySet(), r09.lowercase())
        assertTrue(RingRelease.isReleased(set, r09))
        assertTrue(RingRelease.isReleased(set, r09.lowercase()))
        assertFalse(RingRelease.isReleased(set, r12))
        assertFalse(RingRelease.isReleased(set, null))
        assertFalse(RingRelease.isReleased(emptySet(), r09))
    }

    @Test
    fun releaseCoversTheRingBeingConnectedAndTheRememberedRing() {
        // A newly picked ring is being connected (r12) while r09 is still the remembered ring: both are released, so no
        // automatic path (they only open the remembered ring) and no later remember of r12 can reach either.
        val set = RingRelease.release(emptySet(), r12, r09)
        assertEquals(setOf(r09, r12), set)
        // nulls (no ring known yet) and blanks add nothing
        assertEquals(setOf(r09), RingRelease.release(emptySet(), null, r09, " "))
    }

    @Test
    fun connectClearsTheFlagOfThatRingOnly() {
        val set = setOf(r09, r12)
        assertEquals(setOf(r12), RingRelease.clearedByUser(set, r09.lowercase()))
        assertEquals(set, RingRelease.clearedByUser(set, null))
    }

    @Test
    fun aNewlyRememberedRingDropsTheFlagsOfTheForgottenRings() {
        // Pick another ring: r09 was released, r12 is picked, connects and is remembered. The old flag goes, so it
        // never blocks the new ring and never comes back when the user picks r09 again later.
        assertEquals(emptySet(), RingRelease.remembered(setOf(r09), r12))
        assertFalse(RingRelease.isReleased(RingRelease.remembered(setOf(r09), r12), r12))
        // the remembered ring's own flag (cannot happen: a released ring is never opened) is kept, never added
        assertEquals(setOf(r12), RingRelease.remembered(setOf(r09, r12), r12))
    }

    @Test
    fun theFlagSurvivesAProcessRestart() {
        val disk = MemoryFlags(remembered = r09)
        val first = ReleasedRings(disk)
        assertFalse(first.rememberedReleased)
        assertTrue(first.update(RingRelease.release(first.flags, r09)))
        assertEquals(setOf(r09), disk.saved)
        // Android restarts the process: a new controller reads the stored flag.
        val second = ReleasedRings(disk)
        assertTrue(second.rememberedReleased)
        assertTrue(second.isReleased(r09))
        // Connect clears it, stored at once.
        assertTrue(second.update(RingRelease.clearedByUser(second.flags, r09)))
        assertEquals(emptySet(), disk.saved)
        assertFalse(ReleasedRings(disk).rememberedReleased)
    }

    @Test
    fun anUnchangedSetIsNotWrittenAgainAndChangesAreReported() {
        val disk = MemoryFlags(remembered = r09)
        val seen = mutableListOf<Set<String>>()
        val flags = ReleasedRings(disk) { seen += it }
        assertFalse(flags.update(emptySet()))
        assertEquals(0, disk.saves)
        flags.update(setOf(r09))
        flags.update(setOf(r09))
        assertEquals(1, disk.saves)
        assertEquals(listOf(setOf(r09)), seen)
    }

    // ---------------------------------------------------------------- the gates

    @Test
    fun noAutomaticPathReachesAReleasedRing() {
        assertTrue(RingRelease.mayReachByItself(released = false, userDisconnected = false))
        assertFalse(RingRelease.mayReachByItself(released = true, userDisconnected = false))
        assertFalse(RingRelease.mayReachByItself(released = false, userDisconnected = true))
        assertFalse(RingRelease.mayReachByItself(released = true, userDisconnected = true))
        assertTrue(RingRelease.mayOpen(false))
        assertFalse(RingRelease.mayOpen(true))
    }

    @Test
    fun theKeepConnectedServiceAndTheBootStartWaitForConnect() {
        for (gestures in listOf(false, true)) for (stay in listOf(false, true)) {
            val wanted = gestures || stay
            assertEquals(wanted, RingRelease.serviceWanted(gestures, stay, released = false))
            assertFalse(RingRelease.serviceWanted(gestures, stay, released = true))
            assertEquals(wanted, RingRelease.startAtBoot(gestures, stay, released = false))
            assertFalse(RingRelease.startAtBoot(gestures, stay, released = true), "boot with gestures=$gestures stay=$stay")
        }
    }

    @Test
    fun releaseIsOfferedWheneverARingIsKnownAndNotReleased() {
        assertTrue(RingRelease.offerRelease(released = false, ringKnown = true, connected = true, connecting = false))
        assertTrue(RingRelease.offerRelease(released = false, ringKnown = true, connected = false, connecting = true))
        // Also idle ("Could not find" while the PC tool holds the ring, a retry pause): no connect first.
        assertTrue(RingRelease.offerRelease(released = false, ringKnown = true, connected = false, connecting = false))
        // a picked ring that is being connected (no remembered ring yet)
        assertTrue(RingRelease.offerRelease(released = false, ringKnown = false, connected = false, connecting = true))
        assertFalse(RingRelease.offerRelease(released = false, ringKnown = false, connected = false, connecting = false))
        assertFalse(RingRelease.offerRelease(released = true, ringKnown = true, connected = false, connecting = false))
    }

    @Test
    fun aRingPairedAsAnInputDeviceIsSaidToStayReachableByThePhone() {
        // Android's HID host connects a bonded ring by itself; releasing cannot stop that.
        assertTrue(RingRelease.pairedAsInput(emptySet()))
        assertTrue(RingRelease.pairedAsInput(setOf(Requirement.SERVICE, Requirement.ACCESSIBILITY)))
        assertFalse(RingRelease.pairedAsInput(setOf(Requirement.BOND_HID)))
        assertEquals(ReleaseTexts.LIMITS, ReleaseTexts.limits(pairedAsInput = false))
        val paired = ReleaseTexts.limits(pairedAsInput = true)
        assertTrue(paired.startsWith(ReleaseTexts.LIMITS))
        assertTrue("the phone itself still connects to it" in paired, paired)
        assertTrue("Unpair it in Bluetooth settings to free it." in paired, paired)
    }

    @Test
    fun theBackgroundConnectionSaysWhyItIsOffWhileReleased() {
        // Gestures or "stay connected" on, ring released: the note says why nothing starts.
        assertEquals(ReleaseTexts.SERVICE_OFF, RingRelease.serviceNote(wanted = true, released = true))
        assertTrue("tap Connect" in ReleaseTexts.SERVICE_OFF)
        assertEquals("", RingRelease.serviceNote(wanted = false, released = true))
        assertEquals("", RingRelease.serviceNote(wanted = true, released = false))
    }

    @Test
    fun aTestWorkoutLeftRunningOnTheRingIsSaidOnRelease() {
        // The ring keeps a test workout running; after release the app may be away for long.
        assertEquals(ReleaseTexts.STATUS, ReleaseTexts.status(workoutRuns = false))
        val words = ReleaseTexts.status(workoutRuns = true)
        assertTrue(words.startsWith(ReleaseTexts.STATUS))
        assertTrue("A test workout still runs on the ring." in words, words)
        assertTrue("\"Stop and save\"" in words, words)
    }

    @Test
    fun manualActionsSayWhyTheyAreOff() {
        assertEquals("Ring released. Tap Connect to use it.", RingRelease.blockedReason(true))
        assertNull(RingRelease.blockedReason(false))
    }

    @Test
    fun theWordsAreHonestAboutWhatReleasingCannotDo() {
        assertEquals("Release ring", ReleaseTexts.RELEASE)
        assertEquals("Released", ReleaseTexts.RELEASED)
        assertEquals("The app will not connect until you tap Connect.", ReleaseTexts.RELEASED_LINE)
        assertEquals("Sync now: ring released", ReleaseTexts.SYNC_OFF)
        assertTrue("does not switch Bluetooth off" in ReleaseTexts.LIMITS, ReleaseTexts.LIMITS)
        assertTrue("cannot stop the ring advertising" in ReleaseTexts.LIMITS, ReleaseTexts.LIMITS)
        assertTrue("Another phone or app can still connect to it." in ReleaseTexts.LIMITS, ReleaseTexts.LIMITS)
    }

    // ---------------------------------------------------------------- the sync timers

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

    @Test
    fun whileReleasedTheSchedulerRunsNothingAndCancelsItsAlarmsAndTheReminder() = runTest {
        val base = LocalDateTime.parse("2026-12-19T10:00:00").toJavaLocalDateTime()
        val alarms = FakeAlarms()
        val runs = mutableListOf<SyncMode>()
        var released = true
        val old = LocalDateTime.parse("2026-12-17T08:00:00") // overdue: a sync would run now
        val scheduler = SyncScheduler(
            backgroundScope,
            nowLocal = { base.plusNanos(testScheduler.currentTime * 1_000_000).withNano(0).toKotlinLocalDateTime() },
            lastSyncs = { LastSyncs(old, old) },
            keepConnected = { true },
            canSyncNow = { true },
            runSync = { mode, _ -> runs.add(mode) },
            alarms = alarms,
            released = { released },
        )
        assertNull(scheduler.evaluate("alarm"))
        assertNull(scheduler.foregroundDecision())
        assertTrue(runs.isEmpty())
        assertEquals(listOf<LocalDateTime?>(null), alarms.sync)
        assertEquals(listOf<LocalDateTime?>(null), alarms.reminder)
        assertNull(scheduler.last)
        // hours pass: no timer fires, nothing runs
        delay(6 * 3_600_000L)
        assertTrue(runs.isEmpty())
        // Connect: the same overdue sync runs at once
        released = false
        assertNotNull(scheduler.evaluate("connect"))
        assertEquals(1, runs.size)
        assertNotNull(scheduler.foregroundDecision())
    }

    @Test
    fun aSchedulerPassThatWasRunningWhenReleaseCameArmsNothing() = runTest {
        // Release lands while the pass reads the last syncs from the store.
        val base = LocalDateTime.parse("2026-12-19T10:00:00")
        for (keep in listOf(true, false)) {
            val alarms = FakeAlarms()
            val runs = mutableListOf<SyncMode>()
            var released = false
            val old = LocalDateTime.parse("2026-12-17T08:00:00")
            val scheduler = SyncScheduler(
                backgroundScope,
                nowLocal = { base },
                lastSyncs = {
                    released = true // the user tapped Release ring meanwhile
                    LastSyncs(old, old)
                },
                keepConnected = { keep },
                canSyncNow = { false }, // a due sync that cannot run now would arm the 15-minute retry
                runSync = { mode, _ -> runs.add(mode) },
                alarms = alarms,
                released = { released },
            )
            assertNull(scheduler.evaluate("push"), "keep=$keep")
            assertTrue(runs.isEmpty())
            assertEquals(listOf<LocalDateTime?>(null), alarms.sync, "no alarm armed (keep=$keep)")
            assertEquals(listOf<LocalDateTime?>(null), alarms.reminder, "no reminder set (keep=$keep)")
            released = false
            val fg = SyncScheduler(
                backgroundScope, nowLocal = { base },
                lastSyncs = { released = true; LastSyncs(old, old) },
                keepConnected = { false }, canSyncNow = { true }, runSync = { _, _ -> }, alarms = FakeAlarms(),
                released = { released },
            )
            assertNull(fg.foregroundDecision(), "the foreground sync is not decided for a ring released meanwhile")
        }
    }

    // ---------------------------------------------------------------- release while connecting

    @Test
    fun releaseStopsTheKeepConnectedAttemptThatWaitsForTheRing() = runTest {
        // The keep-connected attempt (connectGatt autoConnect) runs in the loop's job, not in connectJob.
        // release() -> endConnection -> reconnectLoop.stop() must cancel it (openRing then closes the link).
        var waiting = false
        var cancelled = false
        val loop = ReconnectLoop(
            backgroundScope,
            attempt = {
                waiting = true
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            },
            awaitGone = {},
        )
        loop.start()
        testScheduler.runCurrent()
        assertTrue(waiting && loop.running)
        loop.stop()
        testScheduler.runCurrent()
        assertTrue(cancelled, "the waiting attempt is cancelled")
        assertFalse(loop.running)
        delay(3_600_000L)
        assertEquals(1, loop.attempts, "and no new attempt starts")
    }

    // ---------------------------------------------------------------- release during a sync

    @Test
    fun releaseDuringASyncEndsItAsDisconnectDoesNothingNewIsSentTheRunIsFinishedAndThePushesAreWritten() = runTest {
        val g = Golden("overnight")
        val link = FakeLink(backgroundScope)
        val ring = BulkFakeRing(link).useGolden(g)
        val c = RingConnection(link, testTimeSource)
        val store = MemoryStore()
        val extra = RecordingExtraStore()
        val deviceId = store.upsertDevice(c.address, c.name, c.model, c.hardware, c.firmware)
        c.start()
        link.written.clear()
        // The controller's onGone: the pending pushes are written when the link goes.
        val pushes = PushHandler(store, extra, { deviceId }, { g.zone }, { g.now }, backgroundScope, { }, testTimeSource)
        c.onGone = { pushes.flush() }
        c.onPush = pushes::onPush
        pushes.onPush(Protocol.parsePush(pkt("73 12 00 00 0a 00 00 64 00 00 05"))!!) // live totals, held for a minute
        assertTrue(extra.totals.isEmpty())

        val localNow = { java.time.LocalDateTime.of(2026, 12, 19, 10, 0).plusSeconds(testScheduler.currentTime / 1000).toKotlinLocalDateTime() }
        val live = LiveSession(backgroundScope, localNow, save = {}, timeSource = testTimeSource, method = "1e")
        val raw = RawSession(backgroundScope, { dev.ringlab.app.data.UtcTime.now(Instant.ofEpochMilli(1_796_000_000_000L)) }, save = {}, timeSource = testTimeSource)
        val measure = MeasureSession(backgroundScope, localNow, save = {}, timeSource = testTimeSource)
        val activities = RingActivities(backgroundScope, live, raw, measure)

        var writtenAtRelease = -1
        var releaseDone = false
        ring.v1[Protocol.OP_STRESS_HISTORY] = {
            backgroundScope.launch {
                delay(50)
                writtenAtRelease = link.written.size
                assertTrue(activities.cuttableRuns.value, "the sync holds the activities' lock, as in the app")
                endRingConnection(activities, c, ReleaseTexts.STATUS) // what release() runs, as disconnect() does
                releaseDone = true
            }
            emptyList()
        }
        // The app runs a sync inside activities.exclusive (action()), which holds the lock stopAll
        // needs. The release must not wait for the sync to end: it closes the link, and the sync ends as aborted.
        val report = activities.exclusive(c, "Paused for: Sync starting ...", cuttable = true) {
            syncAll(c, store, extra, g.now, g.zone, SyncMode.REGULAR, null, timeSource = testTimeSource)
        }
        testScheduler.runCurrent()

        assertTrue(writtenAtRelease > 0)
        assertEquals(writtenAtRelease, link.written.size, "nothing is sent after the release: the sync was cut, not waited for")
        assertTrue(releaseDone, "the release finished")
        assertTrue(c.isDisconnected)
        assertTrue(link.closed >= 1)
        assertFalse(activities.cuttableRuns.value)
        assertNotNull(report.aborted, "the sync ends")
        val run = store.runs.single()
        assertTrue(run.finished, "the sync run is finished")
        assertEquals("aborted: ${report.aborted}", run.note)
        assertTrue(store.samples.values.any { it.metric == "hr" }, "what was fetched before the release is kept")
        assertEquals(10, extra.totals.single { it.source == "7312" }.totals.steps, "the pending live totals were written when the link went")
        assertNull(extra.syncState(1, "regular"), "the sync time is not advanced: the next sync asks the same days")
    }

    @Test
    fun aShortWriteThatIsNotCuttableIsWaitedForAsBefore() = runTest {
        // Gesture tap mode, settings writes, the workout's stop: Release waits for them (they may be a stop themselves).
        val g = Golden("overnight")
        val link = FakeLink(backgroundScope)
        BulkFakeRing(link).useGolden(g)
        val c = RingConnection(link, testTimeSource)
        c.start()
        val localNow = { java.time.LocalDateTime.of(2026, 12, 19, 10, 0).plusSeconds(testScheduler.currentTime / 1000).toKotlinLocalDateTime() }
        val live = LiveSession(backgroundScope, localNow, save = {}, timeSource = testTimeSource, method = "1e")
        val raw = RawSession(backgroundScope, { dev.ringlab.app.data.UtcTime.now(Instant.ofEpochMilli(1_796_000_000_000L)) }, save = {}, timeSource = testTimeSource)
        val measure = MeasureSession(backgroundScope, localNow, save = {}, timeSource = testTimeSource)
        val activities = RingActivities(backgroundScope, live, raw, measure)
        link.written.clear()
        var writtenBeforeClose = -1
        c.onGone = { writtenBeforeClose = link.written.size }
        val write = backgroundScope.launch {
            activities.exclusive(c, "Paused for: tap mode write") {
                delay(2_000)
                c.find() // stands for the short write (one packet)
            }
        }
        testScheduler.runCurrent()
        assertFalse(activities.cuttableRuns.value)
        endRingConnection(activities, c, ReleaseTexts.STATUS)
        assertTrue(write.isCompleted)
        assertEquals(1, writtenBeforeClose, "the write went out before the link closed")
        assertTrue(c.isDisconnected)
    }

    @Test
    fun releaseWhileLiveRunsSendsItsStopPacketBeforeTheLinkCloses() = runTest {
        val r = sensorRig()
        val localNow = { java.time.LocalDateTime.of(2026, 12, 19, 10, 0).plusSeconds(testScheduler.currentTime / 1000).toKotlinLocalDateTime() }
        val live = LiveSession(backgroundScope, localNow, save = {}, timeSource = testTimeSource, method = "1e")
        val raw = RawSession(backgroundScope, { dev.ringlab.app.data.UtcTime.now(Instant.ofEpochMilli(1_796_000_000_000L)) }, save = {}, timeSource = testTimeSource)
        val measure = MeasureSession(backgroundScope, localNow, save = {}, timeSource = testTimeSource)
        val activities = RingActivities(backgroundScope, live, raw, measure)
        assertTrue(activities.startLive(r.connection))
        delay(3_000)
        val before = r.hex.size
        endRingConnection(activities, r.connection, ReleaseTexts.STATUS)
        // Exactly what Disconnect sends: the live stop, then the link closes. Nothing else.
        assertEquals(listOf(SensorRig.STOP_1E), r.hex.drop(before))
        assertEquals(1, r.link.closed)
        assertTrue(r.connection.isDisconnected)
    }
}
