package dev.ringlab.app

import dev.ringlab.app.gesture.ActionResult
import dev.ringlab.app.gesture.Engine
import dev.ringlab.app.gesture.GestureBinding
import dev.ringlab.app.gesture.GestureKind
import dev.ringlab.app.gesture.GestureSettings
import dev.ringlab.app.gesture.PhoneState
import dev.ringlab.app.gesture.QuietHours
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.gesture.ShakeResult
import dev.ringlab.app.gesture.engine.ActionIds
import dev.ringlab.app.gesture.engine.ForegroundAppTracker
import dev.ringlab.app.gesture.engine.GestureEngine
import dev.ringlab.app.gesture.engine.GestureFaults
import dev.ringlab.app.gesture.engine.GesturePhase
import dev.ringlab.app.gesture.engine.GestureSettingsCodec
import dev.ringlab.core.Protocol
import dev.ringlab.core.RingPush
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class GestureEngineTest {
    private val min = 60_000L

    private class H(
        val t: TestScope,
        settings: GestureSettings,
        val phone: FakePhoneState = FakePhoneState(),
        phoneOverride: PhoneState? = null,
        val idle: FakeIdleGate = FakeIdleGate(),
        val ring: FakeGestureRing = FakeGestureRing(),
    ) {
        var jump = 0L
        var minute = 12 * 60
        val store = FakeSettingsStore(settings)
        val sink = FakeSink()
        val reg = fakeRegistry()
        val actions = reg.second
        var modeLost = 0
        val engine = GestureEngine(
            scope = t.backgroundScope,
            ring = ring,
            registry = reg.first,
            settingsStore = store,
            phone = phoneOverride ?: phone,
            sink = sink,
            idle = idle,
            clock = { t.testScheduler.currentTime + jump },
            wallUtc = { "2026-12-04T10:00:00Z" },
            minuteOfDay = { minute },
        ).also { e -> e.onModeLost = { modeLost++ } }

        fun start() {
            engine.start()
            t.runCurrent()
        }

        fun connect() {
            ring.linkReady.value = true
            t.runCurrent()
        }

        fun push(bytes: ByteArray) = push(GesturePushes.push(bytes))
        fun push(p: RingPush) {
            ring.pushes.tryEmit(p)
            t.runCurrent()
        }

        fun clearTx() = ring.tx.clear()
    }

    private val on = GestureSettings(enabled = true, userDisarmed = false, ignoreWhileWalking = false)

    private fun bind(s: GestureSettings, vararg b: GestureBinding) = s.copy(bindings = b.toList())

    // ---------------------------------------------------------------- VERIFY and re-arm

    @Test
    fun verifyOnConnectReadsThenWritesZeroThenWantedMode() = runTest {
        val h = H(this, on)
        h.start()
        assertEquals(GesturePhase.WAIT_LINK, h.engine.state.value.phase)
        h.ring.mode = 10 // the ring kept the mode across the disconnect; still forced
        h.connect()
        assertEquals(listOf("r", "w0", "w10"), h.ring.tx)
        assertEquals(GesturePhase.ARMED, h.engine.state.value.phase)
        assertEquals(10, h.engine.state.value.armedMode)
        assertEquals(10, h.store.stored.lastArmedMode)
        // Every (re)connect is forced again.
        h.ring.linkReady.value = false
        runCurrent()
        assertEquals(GesturePhase.WAIT_LINK, h.engine.state.value.phase)
        h.clearTx()
        h.connect()
        assertEquals(listOf("r", "w0", "w10"), h.ring.tx)
    }

    @Test
    fun missingEchoRetriesTwiceThenFaultRingThenRetriesLater() = runTest {
        val h = H(this, on)
        h.ring.echo = false
        h.start()
        h.connect()
        assertEquals(listOf("r", "w0", "w0", "w0"), h.ring.tx)
        assertTrue(GestureFaults.FAULT_RING in h.engine.state.value.faults)
        assertEquals(null, h.engine.state.value.armedMode)
        assertTrue(h.sink.results().any { it.startsWith("failed:no_echo") })
        h.ring.echo = true
        h.clearTx()
        advanceTimeBy(GestureEngine.FAULT_RETRY_MS + 1)
        runCurrent()
        assertEquals(listOf("w0", "w10"), h.ring.tx)
        assertFalse(GestureFaults.FAULT_RING in h.engine.state.value.faults)
        assertEquals(GesturePhase.ARMED, h.engine.state.value.phase)
    }

    @Test
    fun readOfZeroAfterArmingRecordsModeLost() = runTest {
        val h = H(this, on.copy(lastArmedMode = 10))
        h.ring.mode = 0 // rebooted
        h.start()
        h.connect()
        val lost = h.sink.rows.filter { it.result == "note:mode_lost" }
        assertEquals(1, lost.size)
        assertEquals("system", lost[0].kind)
        assertEquals(1, h.modeLost)
        assertEquals(listOf("r", "w0", "w10"), h.ring.tx)
    }

    @Test
    fun noModeLostWhenTheModeIsStillThereOrTheUserDisarmed() = runTest {
        val kept = H(this, on.copy(lastArmedMode = 10))
        kept.ring.mode = 10
        kept.start()
        kept.connect()
        assertTrue(kept.sink.rows.none { it.result == "note:mode_lost" })

        val never = H(this, on.copy(lastArmedMode = 0))
        never.start()
        never.connect()
        assertTrue(never.sink.rows.none { it.result == "note:mode_lost" })
    }

    @Test
    fun cameraPhoneSwitchesToMode5InACameraAppAndBackTo10WithoutForcedZero() = runTest {
        val h = H(this, bind(on, GestureBinding(GestureKind.TAP, ActionIds.CAMERA_PHONE)), FakePhoneState(fg = "com.launcher"))
        h.start()
        h.connect()
        assertEquals(listOf("r", "w0", "w10"), h.ring.tx)
        h.clearTx()
        h.phone.foregroundPkg.value = CAMERA_PKG
        runCurrent()
        assertEquals(listOf("w5"), h.ring.tx)
        assertEquals(5, h.engine.state.value.armedMode)
        h.phone.foregroundPkg.value = "com.reader"
        runCurrent()
        assertEquals(listOf("w5", "w10"), h.ring.tx)
    }

    @Test
    fun screenOnRearmIsRateLimitedToTenMinutes() = runTest {
        val h = H(this, on)
        h.start()
        h.connect()
        h.clearTx()
        advanceTimeBy(5 * min)
        h.phone.screenOnEvents.tryEmit(Unit)
        runCurrent()
        assertEquals(emptyList(), h.ring.tx)
        advanceTimeBy(6 * min)
        h.phone.screenOnEvents.tryEmit(Unit)
        runCurrent()
        assertEquals(listOf("w0", "w10"), h.ring.tx)
        // Right after a forced re-arm another screen-on does nothing.
        h.clearTx()
        h.phone.screenOnEvents.tryEmit(Unit)
        runCurrent()
        assertEquals(emptyList(), h.ring.tx)
    }

    @Test
    fun hourlyRearmRunsFromTheTimer() = runTest {
        val h = H(this, on)
        h.start()
        h.connect()
        h.clearTx()
        advanceTimeBy(59 * min)
        runCurrent()
        assertEquals(emptyList(), h.ring.tx)
        advanceTimeBy(2 * min)
        runCurrent()
        assertEquals(listOf("w0", "w10"), h.ring.tx)
    }

    @Test
    fun hourlyRearmFiresFromAPushWhenTheClockJumpedButNoTimerRan() = runTest {
        val h = H(this, on)
        h.start()
        h.connect()
        h.clearTx()
        h.jump = 61 * min // deep sleep: elapsedRealtime moved, coroutine timers did not
        h.push(GesturePushes.STORED_HR)
        assertEquals(listOf("w0", "w10"), h.ring.tx)
    }

    @Test
    fun quietHoursDisarmAndRearmAtTheEnd() = runTest {
        val h = H(this, on.copy(quietHours = QuietHours(22 * 60, 7 * 60)))
        h.minute = 21 * 60 + 59
        h.start()
        h.connect()
        assertEquals(listOf("r", "w0", "w10"), h.ring.tx)
        h.clearTx()
        h.minute = 22 * 60
        advanceTimeBy(min + 1)
        runCurrent()
        assertEquals(listOf("w0"), h.ring.tx)
        assertEquals(GesturePhase.PAUSED, h.engine.state.value.phase)
        // Taps during quiet hours do nothing.
        h.push(GesturePushes.TAP10)
        assertEquals("skipped:quiet", h.sink.rows.last().result)
        assertEquals(0, h.actions.getValue(ActionIds.MEDIA_NEXT).runs)
        h.clearTx()
        h.minute = 7 * 60
        advanceTimeBy(min + 1)
        runCurrent()
        assertEquals(listOf("w0", "w10"), h.ring.tx)
        assertEquals(GesturePhase.ARMED, h.engine.state.value.phase)
    }

    @Test
    fun shakeNoReplyMeansChargingAndIsRetriedOnBatteryNotCharging() = runTest {
        val h = H(this, on.copy(shakeEnabled = true))
        h.ring.shakeResults += ShakeResult.NO_REPLY
        h.start()
        h.connect()
        assertEquals(listOf("r", "w0", "w10", "shake+"), h.ring.tx)
        assertTrue(GestureFaults.CHARGING in h.engine.state.value.faults)
        h.clearTx()
        h.push(GesturePushes.battery(80, charging = true))
        assertEquals(emptyList(), h.ring.tx)
        h.push(GesturePushes.battery(80, charging = false))
        assertEquals(listOf("shake+"), h.ring.tx)
        assertFalse(GestureFaults.CHARGING in h.engine.state.value.faults)
    }

    @Test
    fun backgroundRearmsWaitForTheIdleGate() = runTest {
        val h = H(this, bind(on, GestureBinding(GestureKind.TAP, ActionIds.CAMERA_PHONE)), FakePhoneState(fg = "com.launcher"))
        h.start()
        h.connect() // connect-time VERIFY ignores the gate
        assertEquals(listOf("r", "w0", "w10"), h.ring.tx)
        h.clearTx()
        h.idle.idleOrLive.value = false // a sync / raw / measure runs

        // screen-on after 11 min
        advanceTimeBy(11 * min)
        h.phone.screenOnEvents.tryEmit(Unit)
        runCurrent()
        // transport switch
        h.phone.foregroundPkg.value = CAMERA_PKG
        runCurrent()
        assertEquals(emptyList(), h.ring.tx)

        h.idle.idleOrLive.value = true
        runCurrent()
        // One forced re-arm straight to the current target (camera app: 5).
        assertEquals(listOf("w0", "w5"), h.ring.tx)
    }

    @Test
    fun hourlyRearmWaitsForTheIdleGateToo() = runTest {
        val h = H(this, on)
        h.start()
        h.connect()
        h.clearTx()
        h.idle.idleOrLive.value = false
        advanceTimeBy(65 * min)
        runCurrent()
        assertEquals(emptyList(), h.ring.tx)
        h.idle.idleOrLive.value = true
        runCurrent()
        assertEquals(listOf("w0", "w10"), h.ring.tx)
    }

    @Test
    fun queuedTransportSwitchIsDroppedWhenTheAppChangedBack() = runTest {
        val h = H(this, bind(on, GestureBinding(GestureKind.TAP, ActionIds.CAMERA_PHONE)), FakePhoneState(fg = "com.launcher"))
        h.start()
        h.connect()
        h.clearTx()
        h.idle.idleOrLive.value = false
        h.phone.foregroundPkg.value = CAMERA_PKG
        runCurrent()
        h.phone.foregroundPkg.value = "com.launcher"
        runCurrent()
        h.idle.idleOrLive.value = true
        runCurrent()
        assertEquals(emptyList(), h.ring.tx)
    }

    @Test
    fun userChangesDoNotWaitForTheIdleGate() = runTest {
        val h = H(this, on)
        h.start()
        h.connect()
        h.clearTx()
        h.idle.idleOrLive.value = false
        h.engine.rearmNow()
        runCurrent()
        assertEquals(listOf("w0", "w10"), h.ring.tx)
        h.clearTx()
        h.engine.update(h.engine.settings.value.copy(appEventMode = 7))
        runCurrent()
        assertEquals(listOf("w0", "w7"), h.ring.tx)
    }

    // ---------------------------------------------------------------- foreground filtering

    private class TrackerPhone(val base: FakePhoneState, override val foregroundPkg: StateFlow<String?>) : PhoneState by base

    @Test
    fun foregroundFlappingSendsNoWrite() = runTest {
        val tracker = ForegroundAppTracker(backgroundScope, { setOf("com.keyboard") })
        val base = FakePhoneState()
        val h = H(this, bind(on, GestureBinding(GestureKind.TAP, ActionIds.CAMERA_PHONE)), base, TrackerPhone(base, tracker.current))
        tracker.onWindowEvent(CAMERA_PKG)
        advanceTimeBy(600)
        runCurrent()
        h.start()
        h.connect()
        assertEquals(listOf("r", "w0", "w5"), h.ring.tx)
        h.clearTx()

        // camera -> systemui (shade) -> camera
        tracker.onWindowEvent(ForegroundAppTracker.SYSTEM_UI)
        advanceTimeBy(200)
        tracker.onWindowEvent(CAMERA_PKG)
        advanceTimeBy(1_000)
        runCurrent()
        // camera -> another app -> camera, within 500 ms
        tracker.onWindowEvent("com.other")
        advanceTimeBy(300)
        tracker.onWindowEvent(CAMERA_PKG)
        // the keyboard is ignored
        tracker.onWindowEvent("com.keyboard")
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(emptyList(), h.ring.tx)

        // A real switch (stable for 500 ms) does write.
        tracker.onWindowEvent("com.other")
        advanceTimeBy(600)
        runCurrent()
        assertEquals(listOf("w10"), h.ring.tx)
    }

    @Test
    fun cameraPhoneWithoutHidInputStaysInMode10AndRecordsHidAbsent() = runTest {
        val phone = FakePhoneState(fg = CAMERA_PKG).also { it.hidInputPresent = false }
        val h = H(this, bind(on, GestureBinding(GestureKind.TAP, ActionIds.CAMERA_PHONE)), phone)
        h.start()
        h.connect()
        assertEquals(listOf("r", "w0", "w10"), h.ring.tx)
        assertTrue(GestureFaults.HID_ABSENT in h.engine.state.value.faults)
        h.push(GesturePushes.TAP10)
        assertEquals("skipped:hid_absent", h.sink.rows.last().result)
        assertEquals(0, h.actions.getValue(ActionIds.CAMERA_PHONE).runs)
    }

    // ---------------------------------------------------------------- gestures

    @Test
    fun badChecksumTapNeverReachesTheEngine() = runTest {
        val h = H(this, on)
        h.start()
        h.connect()
        val bad = GesturePushes.TAP10.also { it[15] = (it[15] + 1).toByte() }
        val p = Protocol.parsePush(bad)
        assertTrue(p is RingPush.Unknown, "a corrupt 73 30 must be Unknown, was $p")
        h.push(p!!)
        assertEquals(0, h.engine.state.value.eventCount)
        assertEquals(0, h.actions.getValue(ActionIds.MEDIA_NEXT).runs)
        // The same frame with a good checksum works, and so does mode 7.
        h.push(GesturePushes.TAP10)
        advanceTimeBy(1_000)
        h.push(GesturePushes.TAP7)
        assertEquals(2, h.actions.getValue(ActionIds.MEDIA_NEXT).runs)
    }

    @Test
    fun everyEventIsRecordedWithResultAndLatency() = runTest {
        val h = H(this, on, FakePhoneState(fg = "com.music"))
        val next = h.actions.getValue(ActionIds.MEDIA_NEXT)
        next.delayMs = 120
        h.start()
        h.connect()
        h.push(GesturePushes.TAP10)
        advanceTimeBy(200)
        runCurrent()
        val row = h.sink.rows.last()
        assertEquals("tap", row.kind)
        assertEquals("single", row.gesture)
        assertEquals(ActionIds.MEDIA_NEXT, row.actionId)
        assertEquals("ok", row.result)
        assertEquals(120L, row.latencyMs)
        assertEquals("app10", row.transport)
        assertEquals("com.music", row.foregroundPkg)
        assertEquals(GesturePushes.TAP10.let { Protocol.toHex(it) }, row.rawHex)
        assertEquals(1, h.engine.state.value.eventCount)
        assertEquals(120L, h.engine.state.value.lastLatencyMs)

        next.result = ActionResult.Failed("boom")
        advanceTimeBy(2_000)
        h.push(GesturePushes.TAP10)
        advanceTimeBy(200)
        runCurrent()
        assertEquals("failed:boom", h.sink.rows.last().result)
        assertEquals(h.sink.rows.size, h.engine.recentEvents.value.size)
    }

    @Test
    fun doubleTapBindingDelaysSinglesAndRecognisesDoubles() = runTest {
        val h = H(
            this,
            bind(on, GestureBinding(GestureKind.TAP, ActionIds.MEDIA_NEXT), GestureBinding(GestureKind.DOUBLE_TAP, ActionIds.MEDIA_PLAY_PAUSE)),
        )
        h.start()
        h.connect()
        val next = h.actions.getValue(ActionIds.MEDIA_NEXT)
        val pp = h.actions.getValue(ActionIds.MEDIA_PLAY_PAUSE)
        h.push(GesturePushes.TAP10)
        advanceTimeBy(1_200)
        h.push(GesturePushes.TAP10)
        assertEquals(1, pp.runs)
        assertEquals(0, next.runs)
        // A lone tap fires after the double window.
        advanceTimeBy(5_000)
        h.push(GesturePushes.TAP10)
        assertEquals(0, next.runs)
        advanceTimeBy(2_400)
        runCurrent()
        assertEquals(0, next.runs)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(1, next.runs)
        assertEquals("single", h.sink.rows.last().gesture)
    }

    @Test
    fun walkingFilterDropsTapsShortlyAfterSteps() = runTest {
        val h = H(this, on.copy(ignoreWhileWalking = true))
        h.start()
        h.connect()
        h.push(GesturePushes.live(100))
        advanceTimeBy(1_000)
        h.push(GesturePushes.live(120))
        advanceTimeBy(2_000)
        h.push(GesturePushes.TAP10)
        assertEquals("skipped:walking", h.sink.rows.last().result)
        advanceTimeBy(6_000)
        h.push(GesturePushes.TAP10)
        assertEquals("ok", h.sink.rows.last().result)
    }

    @Test
    fun screenOnGateAndLockedSkip() = runTest {
        val h = H(this, on.copy(onlyWhenScreenOn = true))
        h.phone.screenOnUnlocked = false
        h.start()
        h.connect()
        h.push(GesturePushes.TAP10)
        assertEquals("skipped:screen_off", h.sink.rows.last().result)

        // A swipe action is skipped as locked even without the screen-on filter.
        h.engine.update(bind(h.engine.settings.value.copy(onlyWhenScreenOn = false), GestureBinding(GestureKind.TAP, ActionIds.FEED_NEXT)))
        runCurrent()
        advanceTimeBy(2_000)
        h.push(GesturePushes.TAP10)
        assertEquals("skipped:locked", h.sink.rows.last().result)
        assertEquals(0, h.actions.getValue(ActionIds.FEED_NEXT).runs)
    }

    @Test
    fun rateLimitAllowsOneActionPer800ms() = runTest {
        val h = H(this, on)
        h.start()
        h.connect()
        h.push(GesturePushes.TAP10)
        advanceTimeBy(300)
        h.push(GesturePushes.TAP10)
        assertEquals("skipped:rate_limit", h.sink.rows.last().result)
        advanceTimeBy(600)
        h.push(GesturePushes.TAP10)
        assertEquals("ok", h.sink.rows.last().result)
        assertEquals(2, h.actions.getValue(ActionIds.MEDIA_NEXT).runs)
    }

    @Test
    fun shakeRunsItsOwnBindingOnlyWhenEnabled() = runTest {
        val h = H(this, bind(on, GestureBinding(GestureKind.TAP, ActionIds.MEDIA_NEXT), GestureBinding(GestureKind.SHAKE, ActionIds.CAMERA_RINGLAB)))
        h.start()
        h.connect()
        h.push(GesturePushes.SHAKE)
        assertEquals("skipped:shake_off", h.sink.rows.last().result)
        h.engine.update(h.engine.settings.value.copy(shakeEnabled = true))
        runCurrent()
        advanceTimeBy(2_000)
        h.push(GesturePushes.SHAKE)
        assertEquals("shake", h.sink.rows.last().kind)
        assertEquals("ok", h.sink.rows.last().result)
        assertEquals(1, h.actions.getValue(ActionIds.CAMERA_RINGLAB).runs)
    }

    // ---------------------------------------------------------------- settings, disable, setup

    @Test
    fun disableSendsZeroAndShakeOffAndPersists() = runTest {
        val h = H(this, on.copy(shakeEnabled = true))
        h.start()
        h.connect()
        assertEquals(listOf("r", "w0", "w10", "shake+"), h.ring.tx)
        h.clearTx()
        h.engine.update(h.engine.settings.value.copy(enabled = false))
        runCurrent()
        assertEquals(listOf("w0", "shake-"), h.ring.tx)
        assertEquals(GesturePhase.OFF, h.engine.state.value.phase)
        assertTrue(h.store.stored.userDisarmed)
        assertEquals(0, h.store.stored.lastArmedMode)
        assertFalse(h.store.stored.enabled)
        // Every user change goes to settings_log.
        val last = GestureSettingsCodec.decode(h.sink.settingsJson.last())
        assertFalse(last.enabled)
        // Re-enabling arms again.
        h.clearTx()
        h.engine.update(h.engine.settings.value.copy(enabled = true))
        runCurrent()
        assertEquals(listOf("r", "w0", "w10", "shake+"), h.ring.tx)
        assertFalse(h.store.stored.userDisarmed)
    }

    @Test
    fun disabledWhileTheRingWasAwayIsDisarmedAtTheNextConnect() = runTest {
        val h = H(this, GestureSettings(enabled = false, lastArmedMode = 10, userDisarmed = true))
        h.start()
        h.connect()
        assertEquals(listOf("w0"), h.ring.tx)
        assertEquals(0, h.store.stored.lastArmedMode)
        h.clearTx()
        h.ring.linkReady.value = false
        runCurrent()
        h.connect()
        assertEquals(emptyList(), h.ring.tx)
    }

    @Test
    fun missingHardRequirementWaitsInNeedsSetup() = runTest {
        val phone = FakePhoneState(unmet = setOf(Requirement.SERVICE, Requirement.NOTIFICATIONS))
        val h = H(this, on, phone)
        h.start()
        h.connect()
        assertEquals(GesturePhase.NEEDS_SETUP, h.engine.state.value.phase)
        assertEquals(setOf(Requirement.SERVICE, Requirement.NOTIFICATIONS), h.engine.state.value.unmet)
        assertEquals(emptyList(), h.ring.tx)
        phone.unmetRequirements.value = setOf(Requirement.NOTIFICATIONS) // soft: does not block
        runCurrent()
        assertEquals(listOf("r", "w0", "w10"), h.ring.tx)
        assertEquals(GesturePhase.ARMED, h.engine.state.value.phase)
        assertTrue(GestureFaults.NO_NOTIFICATION_PERMISSION in h.engine.state.value.faults)
    }

    @Test
    fun staleUiCopyDoesNotOverwriteEngineOwnedFields() = runTest {
        val h = H(this, on)
        h.start()
        val stale = h.engine.settings.value // lastArmedMode 0
        h.connect()
        assertEquals(10, h.store.stored.lastArmedMode)
        h.engine.update(stale.copy(ignoreWhileWalking = true))
        runCurrent()
        assertEquals(10, h.store.stored.lastArmedMode)
        assertTrue(h.store.stored.ignoreWhileWalking)
    }

    @Test
    fun ringOnlyMapsTheThreeNativeActionsAndRefusesTheOthers() = runTest {
        val cases = listOf(
            ActionIds.MEDIA_NEXT to listOf("r", "w0", "w1"),
            ActionIds.MEDIA_PLAY_PAUSE to listOf("r", "w0", "w6"),
            ActionIds.CAMERA_PHONE to listOf("r", "w0", "w5"),
            ActionIds.FEED_NEXT to listOf("r", "w0"),
            ActionIds.CAMERA_RINGLAB to listOf("r", "w0"),
        )
        for ((id, expected) in cases) {
            val h = H(this, bind(on.copy(engine = Engine.RING_ONLY), GestureBinding(GestureKind.TAP, id)))
            h.start()
            h.connect()
            assertEquals(expected, h.ring.tx, id)
            val unsupported = GestureFaults.RING_ONLY_UNSUPPORTED in h.engine.state.value.faults
            assertEquals(expected.size == 2, unsupported, id)
            // A push in ring-only mode never runs our action (the ring did it).
            h.push(GesturePushes.TAP10)
            assertTrue(h.actions.values.all { it.runs == 0 }, id)
            h.engine.stop()
        }
    }

    @Test
    fun otherRingModelsAreNeverContacted() = runTest {
        for (hw in listOf("RT11CR", null, "")) {
            val phone = FakePhoneState(fg = "com.launcher")
            val h = H(this, on.copy(shakeEnabled = true), phone, ring = FakeGestureRing(hardware = hw))
            h.start()
            h.connect()
            assertEquals(emptyList(), h.ring.tx, "connect, hw=$hw")
            assertTrue(GestureFaults.UNSUPPORTED_RING in h.engine.state.value.faults, "hw=$hw")
            assertEquals(GesturePhase.PAUSED, h.engine.state.value.phase)
            // Two hours of timer, pushes, screen-on/off, foreground changes and user changes.
            repeat(120) { advanceTimeBy(min); runCurrent() }
            h.jump = 3 * 60 * min
            h.push(GesturePushes.battery(80, false))
            h.push(GesturePushes.STORED_HR)
            h.push(GesturePushes.TAP10)
            phone.screenOnEvents.tryEmit(Unit)
            phone.screenOffEvents.tryEmit(Unit)
            phone.foregroundPkg.value = CAMERA_PKG
            runCurrent()
            h.engine.update(h.engine.settings.value.copy(bindings = listOf(GestureBinding(GestureKind.TAP, ActionIds.CAMERA_PHONE))))
            runCurrent()
            h.engine.update(h.engine.settings.value.copy(appEventMode = 7, shakeEnabled = false))
            runCurrent()
            h.engine.rearmNow()
            runCurrent()
            advanceTimeBy(61 * min)
            runCurrent()
            h.engine.update(h.engine.settings.value.copy(enabled = false))
            runCurrent()
            assertEquals(emptyList(), h.ring.tx, "hw=$hw")
            h.engine.stop()
        }
    }

    @Test
    fun cameraPhoneLeavesHidModeWhenTheScreenGoesOff() = runTest {
        val phone = FakePhoneState(fg = CAMERA_PKG)
        val h = H(this, bind(on, GestureBinding(GestureKind.TAP, ActionIds.CAMERA_PHONE)), phone)
        h.start()
        h.connect()
        assertEquals(listOf("r", "w0", "w5"), h.ring.tx)
        h.clearTx()
        // Locked with the camera still "in front" (the keyguard is ignored by the tracker).
        phone.screenOnUnlocked = false
        phone.screenOffEvents.tryEmit(Unit)
        runCurrent()
        assertEquals(listOf("w10"), h.ring.tx)
        // The hourly re-arm while locked writes 10, never 5.
        h.clearTx()
        h.jump = 61 * min
        h.push(GesturePushes.STORED_HR)
        assertEquals(listOf("w0", "w10"), h.ring.tx)
        // Unlocked again in the camera: back to 5.
        h.clearTx()
        phone.screenOnUnlocked = true
        phone.screenOnEvents.tryEmit(Unit)
        runCurrent()
        assertEquals(listOf("w5"), h.ring.tx)
    }

    @Test
    fun shakeLeftOnWhileAwayIsSwitchedOffAtTheNextConnect() = runTest {
        val h = H(this, on.copy(shakeEnabled = true))
        h.start()
        h.connect()
        assertTrue(h.store.stored.shakeOnRing)
        h.ring.linkReady.value = false
        runCurrent()
        h.clearTx()
        h.engine.update(h.engine.settings.value.copy(enabled = false)) // ring away: nothing sent
        runCurrent()
        assertEquals(emptyList(), h.ring.tx)
        assertTrue(h.store.stored.shakeOnRing)
        h.connect()
        assertEquals(listOf("w0", "shake-"), h.ring.tx)
        assertFalse(h.store.stored.shakeOnRing)
        assertEquals(0, h.store.stored.lastArmedMode)
    }

    @Test
    fun testActionRunsWithoutTheRingAndIsRecorded() = runTest {
        val h = H(this, on)
        h.start()
        val r = h.engine.testAction(ActionIds.MEDIA_NEXT)
        assertEquals(ActionResult.Ok, r)
        assertEquals(emptyList(), h.ring.tx)
        assertEquals("system", h.sink.rows.last().kind)
        assertEquals("ok", h.sink.rows.last().result)
        assertTrue(h.engine.testAction("nope") is ActionResult.Failed)
    }
}
