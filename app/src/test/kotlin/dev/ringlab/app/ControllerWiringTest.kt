@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.app.live.LiveSession
import dev.ringlab.app.sensors.MeasureSession
import dev.ringlab.app.sensors.RawSession
import dev.ringlab.app.sensors.RingActivities
import dev.ringlab.app.sensors.RingActivity
import dev.ringlab.app.service.GestureEventSinkImpl
import dev.ringlab.app.service.GestureRingAdapter
import dev.ringlab.app.service.IdleGateAdapter
import dev.ringlab.app.service.ReconnectLoop
import dev.ringlab.app.service.ServicePolicy
import dev.ringlab.app.settings.DesiredSettingsCodec
import dev.ringlab.app.sync.DesiredRingSettings
import dev.ringlab.core.Goals
import dev.ringlab.core.Profile
import dev.ringlab.core.Protocol
import dev.ringlab.core.RingPush
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.datetime.toKotlinLocalDateTime
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The service's adapters and pure decisions, with the fake ring:
 * the gesture adapter goes through RingActivities.exclusive (live heart rate is stopped
 * first and resumed after), the idle gate, the event sink, the persistent reconnect loop,
 * the foreground-service permission rule and the desired-settings codec.
 */
class ControllerWiringTest {
    private class Stack(val rig: SensorRig, val live: LiveSession, val acts: RingActivities, val adapter: GestureRingAdapter)

    private suspend fun TestScope.stack(): Stack {
        val r = sensorRig()
        // The ring's 3b answers: the write echo `3b 02 01 <mode>`, the read `3b 01 01 <mode> <sens>`.
        var mode = 0
        r.ring.other = { _, data ->
            val op = data[0].toInt() and 0xFF
            when {
                op == Protocol.OP_GESTURE && data[1].toInt() == 0x02 -> {
                    mode = data[3].toInt() and 0xFF
                    listOf(Protocol.CHAR_NOTIFY_V1 to pkt("3b 02 01 %02x".format(mode)))
                }
                op == Protocol.OP_GESTURE && data[1].toInt() == 0x01 ->
                    listOf(Protocol.CHAR_NOTIFY_V1 to pkt("3b 01 01 %02x 02".format(mode)))
                else -> emptyList()
            }
        }
        val base = java.time.LocalDateTime.of(2026, 12, 4, 12, 0, 0)
        val localNow = { base.plusSeconds(testScheduler.currentTime / 1000).toKotlinLocalDateTime() }
        val live = LiveSession(backgroundScope, localNow, save = {}, timeSource = testTimeSource, method = "1e")
        val raw = RawSession(
            backgroundScope, { dev.ringlab.app.data.UtcTime.now(Instant.ofEpochMilli(1_796_000_000_000L)) }, save = {},
            timeSource = testTimeSource,
        )
        val measure = MeasureSession(backgroundScope, localNow, save = {}, timeSource = testTimeSource)
        val acts = RingActivities(backgroundScope, live, raw, measure)
        val adapter = GestureRingAdapter({ r.connection }, acts)
        return Stack(r, live, acts, adapter)
    }

    @Test
    fun theAdapterWritesTheTapModeThroughExclusiveLiveIsStoppedFirstAndResumedAfter() = runTest {
        val s = stack()
        assertTrue(s.acts.startLive(s.rig.connection))
        delay(5_000)
        assertEquals(RingActivity.LIVE_HR, s.acts.activity.value)
        s.adapter.setLinkReady(true)
        assertTrue(s.adapter.writeTapMode(10))
        val tapWrite = Protocol.tapModeWriteRequest(10).hex()
        val names = s.rig.names
        val write = names.indexOf(tapWrite)
        assertTrue(write > 0, "the 3b write went out: $names")
        assertTrue(names.subList(0, write).contains("1e stop"), "live was stopped before the 3b write: $names")
        delay(3_000)
        assertTrue(s.rig.names.subList(write + 1, s.rig.names.size).contains("1e start"), "live came back: ${s.rig.names}")
        assertTrue(s.live.running)
        val read = s.adapter.readTapMode()
        assertNotNull(read)
        assertEquals(10, read.mode)
        assertEquals(2, read.sensitivity)
        s.live.stop()
    }

    @Test
    fun theAdapterSendsNothingWhileTheLinkIsNotReady() = runTest {
        val s = stack()
        assertFalse(s.adapter.writeTapMode(10))
        assertNull(s.adapter.readTapMode())
        assertTrue(s.rig.names.none { it.startsWith("3b") }, "nothing was written: ${s.rig.names}")
    }

    @Test
    fun theAdapterForwardsEveryPushToTheEngine() = runTest {
        val s = stack()
        val seen = mutableListOf<RingPush>()
        backgroundScope.launch { s.adapter.pushes.collect { seen.add(it) } }
        runCurrent()
        s.adapter.onPush(RingPush.GestureTap(10, "7330"))
        s.adapter.onPush(RingPush.Battery(80, false, "730c"))
        runCurrent()
        assertEquals(2, seen.size)
        assertEquals(RingPush.GestureTap(10, "7330"), seen[0])
    }

    @Test
    fun theIdleGateAllowsBackgroundWritesOnlyWhenIdleOrLive() = runTest {
        val activity = MutableStateFlow(RingActivity.IDLE)
        val gate = IdleGateAdapter(backgroundScope, activity)
        runCurrent()
        assertTrue(gate.idleOrLive.value)
        for ((a, want) in listOf(
            RingActivity.LIVE_HR to true, RingActivity.ACTION to false, RingActivity.RAW to false,
            RingActivity.RAW_WITH_HR to false, RingActivity.MEASURE to false, RingActivity.IDLE to true,
        )) {
            activity.value = a
            runCurrent()
            assertEquals(want, gate.idleOrLive.value, "$a")
        }
    }

    @Test
    fun theSinkFillsTheDeviceAndKeepsSettingsUntilARingIsKnown() {
        val extra = MemoryExtraStore()
        var device: Long? = null
        val sink = GestureEventSinkImpl(extra, { device }, { "2026-12-04T12:00:00Z" })
        sink.record(GestureEventRow(null, "2026-12-04T11:00:00Z", "tap", "7330", "TAP", null, null, null, "ok", 120))
        assertNull(extra.gestureRows.single().deviceId) // no ring known: the column stays null
        sink.settingsChanged("{\"enabled\":true}")
        assertTrue(extra.settingRows.isEmpty()) // settings_log.device_id is NOT NULL: kept for later
        assertEquals("{\"enabled\":true}", sink.pendingSettings)
        device = 7L
        sink.deviceKnown(7L)
        val row = extra.settingRows.single()
        assertEquals(7L, row.deviceId)
        assertEquals("app_gestures", row.kind)
        assertEquals("write", row.action)
        assertNull(sink.pendingSettings)
        sink.record(GestureEventRow(null, "2026-12-04T12:01:00Z", "tap", "7330", "TAP", null, null, null, "ok", 90))
        assertEquals(7L, extra.gestureRows.last().deviceId)
        sink.settingsChanged("{\"enabled\":false}")
        assertEquals(2, extra.settingRows.size) // known device: written at once
    }

    @Test
    fun withNoRingThePersistentReconnectLoopStaysIdle() = runTest {
        // autoConnect = true: one attempt that waits inside Android's background connect. No polling, no scan.
        val loop = ReconnectLoop(backgroundScope, attempt = { awaitCancellation() }, awaitGone = {})
        loop.start()
        advanceTimeBy(6 * 3600_000L)
        runCurrent()
        assertEquals(1, loop.attempts)
        assertTrue(loop.running)
        loop.stop()
        runCurrent()
        assertFalse(loop.running)
    }

    @Test
    fun aQuicklyFailingAttemptIsRetriedWithAGrowingPause() = runTest {
        val loop = ReconnectLoop(backgroundScope, attempt = { false }, awaitGone = {})
        loop.start()
        runCurrent()
        assertEquals(1, loop.attempts)
        advanceTimeBy(600_000L) // pauses 5 s, 30 s, 120 s, then 600 s
        runCurrent()
        assertEquals(4, loop.attempts)
        loop.stop()
    }

    @Test
    fun aLoopInARetryPauseTriesAgainAtOnceOnRetryNowAndRestartResetsTheBackoff() = runTest {
        val loop = ReconnectLoop(backgroundScope, attempt = { false }, awaitGone = {})
        loop.start()
        runCurrent()
        advanceTimeBy(5_001L)
        runCurrent()
        assertEquals(2, loop.attempts) // now in the 30 s pause
        assertTrue(loop.inBackoff)
        loop.retryNowIfWaiting() // screen on
        runCurrent()
        assertEquals(3, loop.attempts)
        advanceTimeBy(5_001L) // backoff reset: 5 s again
        runCurrent()
        assertEquals(4, loop.attempts)
        loop.stop()
        assertFalse(loop.inBackoff)
        loop.retryNowIfWaiting() // a stopped loop stays stopped
        runCurrent()
        assertFalse(loop.running)
        loop.restart() // Bluetooth on
        runCurrent()
        assertEquals(5, loop.attempts)
        loop.stop()
    }

    @Test
    fun afterTheLinkIsLostTheLoopConnectsAgain() = runTest {
        val link = MutableStateFlow(false)
        val loop = ReconnectLoop(
            backgroundScope,
            attempt = {
                link.value = true
                true
            },
            awaitGone = { link.first { !it } },
        )
        loop.start()
        runCurrent()
        assertEquals(1, loop.attempts)
        link.value = false
        runCurrent()
        assertEquals(2, loop.attempts)
        assertTrue(link.value)
        loop.stop()
    }

    @Test
    fun theServiceIsNotStartedWithoutBluetoothConnect() {
        assertEquals(ServicePolicy.Start.MISSING_BLUETOOTH_PERMISSION, ServicePolicy.decide(true, false, 34, false))
        assertEquals(ServicePolicy.Start.MISSING_BLUETOOTH_PERMISSION, ServicePolicy.decide(false, true, 31, false))
        assertEquals(ServicePolicy.Start.START, ServicePolicy.decide(true, false, 36, true))
        assertEquals(ServicePolicy.Start.START, ServicePolicy.decide(false, true, 30, false)) // before API 31 no runtime grant
        assertEquals(ServicePolicy.Start.NOT_WANTED, ServicePolicy.decide(false, false, 36, true))
        assertFalse(ServicePolicy.mayStartForeground(34, false))
        assertTrue(ServicePolicy.keepConnected(gesturesEnabled = true, stayConnected = false))
        assertFalse(ServicePolicy.keepConnected(gesturesEnabled = false, stayConnected = false))
    }

    @Test
    fun theNotificationTextFollowsTheLinkAndTheAction() {
        assertEquals("Ring gestures on · Next song", ServicePolicy.notificationText(true, true, "Next song"))
        assertEquals("Ring not connected – gestures paused", ServicePolicy.notificationText(true, false, "Next song"))
        assertEquals("Ring connected in the background", ServicePolicy.notificationText(false, true, null))
    }

    @Test
    fun desiredSettingsRoundTripAndBrokenTextWritesNothing() {
        val d = DesiredRingSettings(
            hrEnabled = true, hrInterval = 5, spo2 = false, stress = true, hrv = true, temperature = false,
            goals = Goals(8000, 400000, 6000, 60, 480, ""), profile = Profile(0, 0, 1, 40, 180, 80),
        )
        assertEquals(d, DesiredSettingsCodec.decode(DesiredSettingsCodec.encode(d)))
        val plain = d.copy(goals = null, profile = null)
        assertEquals(plain, DesiredSettingsCodec.decode(DesiredSettingsCodec.encode(plain)))
        assertNull(DesiredSettingsCodec.decode(null))
        assertNull(DesiredSettingsCodec.decode(""))
        assertNull(DesiredSettingsCodec.decode("hr=yes;hri=5"))
        assertNull(DesiredSettingsCodec.decode("hr=true;hri=5;spo2=true;stress=true;hrv=true;temp=true;goals=1,2"))
    }
}
