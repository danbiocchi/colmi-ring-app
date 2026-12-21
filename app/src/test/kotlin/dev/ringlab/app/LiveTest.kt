@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.LiveResult
import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.ble.RingError
import dev.ringlab.app.live.LivePhase
import dev.ringlab.app.live.LiveSession
import dev.ringlab.app.live.LiveState
import dev.ringlab.app.sync.syncRing
import dev.ringlab.core.LiveHr
import dev.ringlab.core.Protocol
import dev.ringlab.core.Sample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A ring that does live heart rate the documented way:
 * one packet every [periodMs] after a start, and it stops by
 * itself [selfStopMs] after the last start / continue.
 */
class LiveRing(private val link: FakeLink, private val scope: CoroutineScope, private val now: () -> Long) {
    /** "stream", "error" (answers the start with an error reply) or "silent". */
    var mode1e = "stream"
    var mode69 = "stream"
    var periodMs = 1000L
    var selfStopMs = 60_000L
    var bpm: (Int) -> Int = { 72 } // packet number (from 1) -> value; 0 = not locked yet
    var error69: (Int) -> Int = { 0 }

    /** A ring that does not understand the keep-alive: it stops by itself [selfStopMs] after each START. */
    var ignoresKeepAlive = false

    /** Everything that is not a live packet (introduction, battery, a sync) is answered by this. */
    var other: (String, ByteArray) -> List<Pair<String, ByteArray>> = { _, _ -> emptyList() }

    /** Live packets sent per method. */
    val sent = mutableMapOf("1e" to 0, "69" to 0)
    private var stream: Job? = null
    private var streaming: String? = null
    private var deadline = 0L

    /** True while the ring is measuring: a start was not followed by its stop (nor by the ring's own timeout). */
    val measuring: Boolean get() = stream?.isActive == true

    init {
        link.onWrite = { char, data -> handle(char, data) }
    }

    private fun start(method: String) {
        stream?.cancel()
        streaming = method
        deadline = now() + selfStopMs
        stream = scope.launch {
            var n = 0
            while (true) {
                delay(periodMs)
                if (now() > deadline) break
                n++
                sent[method] = sent.getValue(method) + 1
                val packet = if (method == "1e") pkt("1e %02x".format(bpm(n))) else pkt("69 01 %02x %02x".format(error69(n), bpm(n)))
                link.push(Protocol.CHAR_NOTIFY_V1, packet)
            }
        }
    }

    private fun handle(char: String, data: ByteArray): List<Pair<String, ByteArray>> {
        val v1 = Protocol.CHAR_NOTIFY_V1
        when (data.hex().take(6)) {
            "1e0100" -> when (mode1e) {
                "stream" -> start("1e")
                "error" -> return listOf(v1 to pkt("9e ee"))
            }
            "1e0300" -> if (streaming == "1e" && !ignoresKeepAlive) deadline = now() + selfStopMs
            "1e0200" -> if (streaming == "1e") stream?.cancel()
            "690101" -> when (mode69) {
                "stream" -> start("69")
                "error" -> return listOf(v1 to pkt("e9 ee"))
            }
            "690103" -> if (streaming == "69" && !ignoresKeepAlive) deadline = now() + selfStopMs
            "6a0100" -> if (streaming == "69") stream?.cancel()
            else -> return other(char, data)
        }
        return emptyList()
    }
}

class LiveTest {
    private val start1e = "1e01000000000000000000000000001f"
    private val keep1e = "1e030000000000000000000000000021"
    private val stop1e = "1e020000000000000000000000000020"
    private val start69 = "6901010000000000000000000000006b"
    private val keep69 = "6901030000000000000000000000006d"
    private val stop69 = "6a01000000000000000000000000006b"
    private val sixPackets = setOf(start1e, keep1e, stop1e, start69, keep69, stop69)

    private class Rig(val link: FakeLink, val ring: LiveRing, val connection: RingConnection) {
        /** (virtual time in ms, hex) of every write since the connection was started. */
        val writes = mutableListOf<Pair<Long, String>>()
        val hex: List<String> get() = writes.map { it.second }
    }

    private suspend fun TestScope.rig(): Rig {
        val link = FakeLink(backgroundScope)
        val ring = LiveRing(link, backgroundScope) { testScheduler.currentTime }
        val c = RingConnection(link, testTimeSource)
        c.start()
        link.written.clear()
        val rig = Rig(link, ring, c)
        link.beforeWrite = { _, data -> rig.writes.add(testScheduler.currentTime to data.hex()) }
        return rig
    }

    // ------------------------------------------------ the transport rules

    @Test
    fun theStreamDeliversOneReadingASecondAndIsStoppedAtTheEnd() = runTest {
        val r = rig()
        r.ring.bpm = { n -> if (n <= 3) 0 else 60 + n } // not locked for the first three seconds
        val readings = mutableListOf<LiveHr>()
        val methods = mutableListOf<String>()
        val result = r.connection.liveHeartRate(maxMs = 10_500, onMethod = { methods.add(it) }, onReading = { readings.add(it) })
        assertEquals("completed", result.ended)
        assertEquals("1e", result.method)
        assertEquals(listOf("1e"), result.tried)
        assertEquals(listOf("1e"), methods)
        assertEquals(10, result.packets)
        assertEquals(7, result.valid)
        assertEquals(listOf(0, 0, 0, 64, 65, 66, 67, 68, 69, 70), readings.map { it.bpm })
        assertTrue(readings.all { it.method == "1e" && it.error == null })
        assertEquals(listOf(start1e, stop1e), r.hex) // too short for a keep-alive
        assertFalse(r.ring.measuring) // the ring was told to stop
        assertTrue(result.errorReplies.isEmpty())
    }

    @Test
    fun theKeepAliveGoesOutAfterEvery30PacketsAndKeepsTheRingStreaming() = runTest {
        // Two packets a second: 30 packets arrive before the 20 s timer, so the COUNT sends the keep-alive.
        val r = rig()
        r.ring.periodMs = 500
        val result = r.connection.liveHeartRate(maxMs = 100_400)
        // Without the keep-alive this ring would have stopped by itself after 60 s (120 packets).
        assertEquals("completed", result.ended)
        assertEquals(200, result.packets)
        assertEquals(listOf(start1e) + List(6) { keep1e } + stop1e, r.hex)
        val began = r.writes.first().first
        // packets 30, 60, 90 ... arrive 15 s, 30 s, 45 s ... after the start
        assertEquals(listOf(15_000L, 30_000L, 45_000L, 60_000L, 75_000L, 90_000L), r.writes.filter { it.second == keep1e }.map { it.first - began })
        assertTrue(r.hex.none { it.startsWith("1e33") }) // never the other client's "1e 33"
    }

    @Test
    fun atOnePacketASecondTheTimerSendsTheKeepAliveEvery20Seconds() = runTest {
        // What a real ring does (about one packet a second): 20 s pass before 30 packets
        // have arrived, so the "at least every 20 s" half of the rule is the one that fires.
        val r = rig()
        val result = r.connection.liveHeartRate(maxMs = 200_500)
        assertEquals("completed", result.ended)
        assertEquals(200, result.packets) // the ring alone would have stopped after 60
        val began = r.writes.first().first
        val keeps = r.writes.filter { it.second == keep1e }.map { it.first - began }
        // every 20 s (a packet arriving in the same instant is handled first: a millisecond late at most)
        assertEquals((1..10).map { it * 20L }, keeps.map { it / 1000 })
        assertTrue(keeps.all { it % 20_000 <= 5 }, keeps.toString())
        assertEquals(listOf(start1e) + List(10) { keep1e } + stop1e, r.hex)
    }

    @Test
    fun aSlowStreamGetsItsKeepAliveFromTheTimerAtLeastEvery20Seconds() = runTest {
        val r = rig()
        r.ring.periodMs = 7_000 // far fewer than 30 packets in 20 s
        val result = r.connection.liveHeartRate(maxMs = 100_000)
        assertEquals("completed", result.ended)
        assertEquals(14, result.packets) // still streaming at 98 s: the ring was kept alive
        val began = r.writes.first().first
        val keeps = r.writes.filter { it.second == keep1e }.map { it.first - began }
        assertEquals(listOf(20_000L, 40_000L, 60_000L, 80_000L), keeps)
        assertEquals(stop1e, r.hex.last())
    }

    @Test
    fun anErrorReplyToTheStreamFallsBackToTheMeasurementSession() = runTest {
        val r = rig()
        r.ring.mode1e = "error"
        val methods = mutableListOf<String>()
        val readings = mutableListOf<LiveHr>()
        val result = r.connection.liveHeartRate(maxMs = 45_000, onMethod = { methods.add(it) }, onReading = { readings.add(it) })
        assertEquals("completed", result.ended)
        assertEquals("69", result.method)
        assertEquals(listOf("1e", "69"), result.tried)
        assertEquals(listOf("1e", "69"), methods)
        assertEquals(listOf(pkt("9e ee").hex()), result.errorReplies)
        // the refused stream is stopped BEFORE the session is started, and the session is stopped at the end
        assertEquals(listOf(start1e, stop1e, start69, keep69, keep69, stop69), r.hex) // 69 01 03 at 20 s and 40 s
        assertTrue(readings.isNotEmpty() && readings.all { it == LiveHr("69", 72, 0) })
        assertEquals(0, r.ring.sent.getValue("1e"))
        assertFalse(r.ring.measuring)
    }

    @Test
    fun tenSecondsOfSilenceFallBackToTheMeasurementSession() = runTest {
        val r = rig()
        r.ring.mode1e = "silent"
        val result = r.connection.liveHeartRate(maxMs = 30_000)
        assertEquals("completed", result.ended)
        assertEquals("69", result.method)
        assertEquals(listOf(start1e, stop1e, start69, stop69), r.hex)
        val began = r.writes[0].first
        assertEquals(10_000L, r.writes[1].first - began) // gave the stream exactly 10 s
        assertEquals(10_300L, r.writes[2].first - began) // a short pause, then the session
        assertTrue(result.errorReplies.isEmpty())
    }

    @Test
    fun aStreamOfZerosIsNotSilenceAndDoesNotFallBack() = runTest {
        // An unworn ring answers 1e 01 with "1e 00" every second: the method works, there is just no finger.
        val r = rig()
        r.ring.bpm = { 0 }
        val result = r.connection.liveHeartRate(maxMs = 25_500)
        assertEquals("1e", result.method)
        assertEquals(listOf("1e"), result.tried)
        assertEquals(25, result.packets)
        assertEquals(0, result.valid)
        assertEquals(listOf(start1e, keep1e, stop1e), r.hex) // kept alive at 20 s like any stream
    }

    @Test
    fun unsolicitedPacketsDuringASilentStreamAreNotLiveData() = runTest {
        // The ring pushes 73 (steps) and 2f packets by itself. They must not count as "the
        // stream answered" (the fallback still happens after 10 s) and never reach onReading.
        val r = rig()
        r.ring.mode1e = "silent"
        val steps = pkt("73 12 00 00 05")
        val size = pkt("2f f4")
        val pushes = backgroundScope.launch {
            while (true) {
                delay(1_000)
                r.link.push(Protocol.CHAR_NOTIFY_V1, steps)
                r.link.push(Protocol.CHAR_NOTIFY_V1, size)
            }
        }
        val readings = mutableListOf<LiveHr>()
        val result = r.connection.liveHeartRate(maxMs = 30_000, onReading = { readings.add(it) })
        pushes.cancel()
        assertEquals(listOf("1e", "69"), result.tried)
        assertEquals("69", result.method)
        assertEquals(listOf(start1e, stop1e, start69, stop69), r.hex)
        assertEquals(10_000L, r.writes[1].first - r.writes[0].first) // still exactly the 10 s rule
        assertTrue(readings.isNotEmpty() && readings.all { it.method == "69" })
        assertEquals(result.packets, readings.size)
        assertTrue(r.connection.unsolicited.any { it.contentEquals(steps) })
        assertTrue(r.connection.unsolicited.any { it.contentEquals(size) })
    }

    // ------------------------------------------------ a stream that dies mid-session

    @Test
    fun aStreamThatGoesSilentIsStoppedAndStartedAgain() = runTest {
        // A ring that ignores "1e 03": it streams for 30 s after each start, then nothing.
        val r = rig()
        r.ring.ignoresKeepAlive = true
        r.ring.selfStopMs = 30_000
        val methods = mutableListOf<String>()
        val result = r.connection.liveHeartRate(maxMs = 120_000, onMethod = { methods.add(it) })
        assertEquals("completed", result.ended)
        assertEquals(listOf("1e"), result.tried) // the same method again, not the fallback
        assertEquals("1e", result.method)
        assertEquals(2, result.restarts)
        assertEquals(listOf("1e", "1e", "1e"), methods)
        // 30 s of packets, 15 s of silence, stop, start again: far more than the 30 packets of one start
        assertTrue(result.packets in 75..90, "${result.packets}")
        val began = r.writes.first().first
        val starts = r.writes.filter { it.second == start1e }.map { it.first - began }
        val stops = r.writes.filter { it.second == stop1e }.map { it.first - began }
        assertEquals(listOf(0L, 45_300L, 90_600L), starts)
        assertEquals(listOf(45_000L, 90_300L, 120_000L), stops.map { it / 100 * 100 }) // every start has its stop, first
        assertTrue(r.hex.all { it in sixPackets })
        assertEquals(0, r.ring.sent.getValue("69"))
        assertFalse(r.ring.measuring)
    }

    @Test
    fun aStreamThatStaysDeadAfterTheRestartFallsBackToTheMeasurementSession() = runTest {
        val r = rig()
        r.ring.ignoresKeepAlive = true
        r.ring.selfStopMs = 30_000
        var seen = 0
        val result = r.connection.liveHeartRate(maxMs = 100_000, onReading = {
            seen++
            if (seen == 30) r.ring.mode1e = "silent" // from now on the ring ignores 1e 01 altogether
        })
        assertEquals(listOf("1e", "69"), result.tried)
        assertEquals("69", result.method)
        assertEquals(listOf(start1e, keep1e, keep1e, stop1e, start1e, stop1e, start69), r.hex.take(7))
        val began = r.writes.first().first
        // silence noticed 15 s after the last packet; the restart gets its 10 s; then the session
        assertEquals(
            listOf(0L, 20_000L, 40_000L, 45_000L, 45_300L, 55_300L, 55_600L),
            r.writes.take(7).map { (it.first - began) / 100 * 100 },
        )
        assertTrue(r.ring.sent.getValue("69") > 0)
        assertEquals(stop69, r.hex.last())
        assertTrue(r.hex.all { it in sixPackets })
    }

    @Test
    fun aForcedMethodThatStaysDeadEndsWithNoData() = runTest {
        val r = rig()
        r.ring.ignoresKeepAlive = true
        r.ring.selfStopMs = 5_000
        var seen = 0
        val result = r.connection.liveHeartRate(maxMs = 600_000, method = "1e", onReading = {
            seen++
            if (seen == 5) r.ring.mode1e = "silent"
        })
        assertEquals("no data", result.ended)
        assertEquals(listOf("1e"), result.tried)
        assertEquals(1, result.restarts)
        assertEquals(listOf(start1e, stop1e, start1e, stop1e), r.hex) // silent from 5 s, noticed at 20 s
        val began = r.writes.first().first
        assertEquals(listOf(0L, 20_000L, 20_300L, 30_300L), r.writes.map { (it.first - began) / 100 * 100 })
    }

    @Test
    fun aStopThatCouldNotBeWrittenIsTriedOnceMore() = runTest {
        // Android refuses a write that is started while the previous one is still in flight.
        val r = rig()
        var refuse = 1
        r.link.beforeWrite = { _, data ->
            r.writes.add(testScheduler.currentTime to data.hex())
            if (data.hex() == stop1e && refuse > 0) {
                refuse--
                throw RingError("Bluetooth operation failed: Android refused to start the operation")
            }
        }
        val job = launch { r.connection.liveHeartRate(maxMs = 600_000) }
        delay(5_000)
        job.cancelAndJoin()
        assertEquals(listOf(start1e, stop1e, stop1e), r.hex) // refused, then sent
        assertEquals(RingConnection.LIVE_STOP_RETRY_PAUSE_MS, r.writes[2].first - r.writes[1].first)
        assertFalse(r.ring.measuring) // the ring did get its stop

        // ... but only once more: it never loops, and never throws
        val again = rig()
        again.link.beforeWrite = { _, data ->
            again.writes.add(testScheduler.currentTime to data.hex())
            if (data.hex() == stop1e) throw RingError("write refused")
        }
        val result = again.connection.liveHeartRate(maxMs = 3_500)
        assertEquals("completed", result.ended)
        assertEquals(listOf(start1e, stop1e, stop1e), again.hex)
    }

    @Test
    fun whenBothMethodsFailBothAreStoppedAndTheResultSaysWhy() = runTest {
        val silent = rig()
        silent.ring.mode1e = "silent"
        silent.ring.mode69 = "silent"
        val nothing = silent.connection.liveHeartRate(maxMs = 600_000)
        assertEquals("no data", nothing.ended)
        assertNull(nothing.method)
        assertEquals(listOf(start1e, stop1e, start69, stop69), silent.hex)

        val refusing = rig()
        refusing.ring.mode1e = "error"
        refusing.ring.mode69 = "error"
        val refused = refusing.connection.liveHeartRate(maxMs = 600_000)
        assertEquals("refused", refused.ended)
        assertEquals(listOf(pkt("9e ee").hex(), pkt("e9 ee").hex()), refused.errorReplies)
        assertEquals(listOf(start1e, stop1e, start69, stop69), refusing.hex)
    }

    @Test
    fun aForcedMethodIsUsedAloneWithoutFallback() = runTest {
        val r = rig()
        r.ring.error69 = { n -> if (n == 2) 1 else 0 }
        val readings = mutableListOf<LiveHr>()
        val session = r.connection.liveHeartRate(maxMs = 3_500, method = "69", onReading = { readings.add(it) })
        assertEquals("69", session.method)
        assertEquals(listOf(start69, stop69), r.hex)
        assertEquals(listOf(LiveHr("69", 72, 0), LiveHr("69", 72, 1), LiveHr("69", 72, 0)), readings)
        assertEquals(2, session.valid) // the value flagged "worn incorrectly" is not counted

        val forced = rig()
        forced.ring.mode1e = "silent"
        val stream = forced.connection.liveHeartRate(maxMs = 60_000, method = "1e")
        assertEquals("no data", stream.ended)
        assertEquals(listOf("1e"), stream.tried)
        assertEquals(listOf(start1e, stop1e), forced.hex)

        assertFailsWith<IllegalArgumentException> { forced.connection.liveHeartRate(maxMs = 1000, method = "a1") }
        assertFailsWith<IllegalArgumentException> { forced.connection.liveHeartRate(maxMs = 0) }
        assertEquals(2, forced.hex.size) // nothing was sent for either
    }

    @Test
    fun theStopIsSentWhenTheSessionIsCancelled() = runTest {
        val r = rig()
        val job = launch { r.connection.liveHeartRate(maxMs = 600_000) }
        delay(5_000)
        assertTrue(r.ring.measuring)
        job.cancelAndJoin()
        assertEquals(listOf(start1e, stop1e), r.hex)
        assertFalse(r.ring.measuring)
        // and the connection is free again for an ordinary request
        r.ring.other = { _, _ -> listOf(Protocol.CHAR_NOTIFY_V1 to pkt("03 57 00")) }
        assertEquals(87, r.connection.battery()?.percent)
    }

    @Test
    fun theStopIsSentWhenTheReadingCallbackThrows() = runTest {
        val r = rig()
        assertFailsWith<IllegalStateException> {
            r.connection.liveHeartRate(maxMs = 600_000, onReading = { error("the screen broke") })
        }
        assertEquals(listOf(start1e, stop1e), r.hex)
        assertFalse(r.ring.measuring)
    }

    @Test
    fun theStopIsStillTriedWhenAKeepAliveWriteFails() = runTest {
        val r = rig()
        var failNext = true
        r.link.beforeWrite = { _, data ->
            r.writes.add(testScheduler.currentTime to data.hex())
            if (data.hex() == keep1e && failNext) {
                failNext = false
                throw java.io.IOException("write failed")
            }
        }
        val error = assertFailsWith<RingError> { r.connection.liveHeartRate(maxMs = 600_000) }
        assertTrue("write failed" in error.message!!)
        assertEquals(listOf(start1e, keep1e, stop1e), r.hex)
    }

    @Test
    fun aDisconnectEndsTheSessionAndNothingMoreIsWritten() = runTest {
        val r = rig()
        val result = async { r.connection.liveHeartRate(maxMs = 600_000) }
        delay(4_200)
        r.link.drop()
        val outcome: LiveResult = result.await()
        assertEquals("disconnected", outcome.ended)
        assertEquals(3, outcome.packets)
        assertEquals(listOf(start1e), r.hex) // no stop: there is no ring to send it to
    }

    @Test
    fun nothingButTheSixLivePacketsIsEverWritten() = runTest {
        for (modes in listOf("stream" to "stream", "error" to "stream", "silent" to "error", "silent" to "silent")) {
            val r = rig()
            r.ring.mode1e = modes.first
            r.ring.mode69 = modes.second
            r.connection.liveHeartRate(maxMs = 150_000)
            assertTrue(r.hex.isNotEmpty() && r.hex.all { it in sixPackets }, "$modes: ${r.hex}")
            assertTrue(r.writes.isNotEmpty() && r.link.written.all { Protocol.isPermittedV1(it.second) })
        }
    }

    @Test
    fun otherRequestsWaitUntilTheLiveSessionHasSentItsStop() = runTest {
        val r = rig()
        r.ring.other = { _, _ -> listOf(Protocol.CHAR_NOTIFY_V1 to pkt("03 57 00")) }
        val live = launch { r.connection.liveHeartRate(maxMs = 20_000) }
        delay(5_000)
        val battery = async { r.connection.battery() } // asked in the middle of the session
        delay(5_000)
        assertFalse(battery.isCompleted) // one thing at a time: it waits
        live.join()
        assertEquals(87, battery.await()?.percent)
        assertEquals(listOf(start1e, stop1e, "03000000000000000000000000000003"), r.hex)
    }

    // ------------------------------------------------ the session the screen shows

    private class Shown(val session: LiveSession, val batches: MutableList<List<Sample>>, val states: MutableList<LiveState>)

    private fun TestScope.session(maxMs: Long = LiveSession.AUTO_PAUSE_MS): Shown {
        val batches = mutableListOf<List<Sample>>()
        val base = java.time.LocalDateTime.of(2026, 12, 1, 12, 0, 0)
        val session = LiveSession(
            scope = backgroundScope,
            localNow = { base.plusSeconds(testScheduler.currentTime / 1000).toKotlinLocalDateTime() },
            save = { batches.add(it) },
            timeSource = testTimeSource,
            maxMs = maxMs,
        )
        val states = mutableListOf<LiveState>()
        backgroundScope.launch { session.state.collect { states.add(it) } }
        return Shown(session, batches, states)
    }

    @Test
    fun theSessionShowsStartingThenTheValueThenNoSignal() = runTest {
        val r = rig()
        // not locked for 12 s, a value until second 40, then the finger is gone
        r.ring.bpm = { n -> if (n <= 12 || n > 40) 0 else 70 }
        val s = session()
        assertEquals(LiveState(), s.session.state.value)
        assertEquals("Live heart rate is off.", s.session.state.value.statusLine())
        assertTrue(s.session.start(r.connection))
        assertFalse(s.session.start(r.connection)) // already running
        delay(5_000)
        var now = s.session.state.value
        assertEquals(LivePhase.STARTING, now.phase)
        assertNull(now.bpm)
        assertEquals("1e", now.method)
        assertEquals("Waiting for a reading… keep the ring on your finger", now.statusLine())
        delay(10_000) // 15 s in
        now = s.session.state.value
        assertEquals(LivePhase.MEASURING, now.phase)
        assertEquals(70, now.bpm)
        assertEquals("1e", now.method)
        assertTrue(now.secondsSinceReading in 0..1)
        assertEquals("Live · real-time stream · last reading ${now.secondsSinceReading} s ago", now.statusLine())
        delay(35_000) // 50 s in: the last value came at ~40 s
        now = s.session.state.value
        assertEquals(LivePhase.MEASURING, now.phase) // 10 s without a value is not yet "no signal"
        assertTrue(now.secondsSinceReading in 8..10, "${now.secondsSinceReading}") // counted up once a second
        delay(10_000) // 60 s in
        now = s.session.state.value
        assertEquals(LivePhase.NO_SIGNAL, now.phase)
        assertNull(now.bpm)
        assertTrue(now.statusLine().startsWith("no signal — is the ring on your finger?"), now.statusLine())
        assertTrue(s.session.running) // still listening: the value comes back by itself
        assertEquals(28, now.readings)
        s.session.stop()
    }

    @Test
    fun aRingThatNeverLocksIsShownAsNoSignalAfter25Seconds() = runTest {
        val r = rig()
        r.ring.bpm = { 0 }
        val s = session()
        s.session.start(r.connection)
        delay(24_000)
        assertEquals(LivePhase.STARTING, s.session.state.value.phase)
        delay(3_000)
        assertEquals(LivePhase.NO_SIGNAL, s.session.state.value.phase)
        assertEquals("no signal — is the ring on your finger? · real-time stream", s.session.state.value.statusLine())
        s.session.stop()
        assertTrue(s.batches.isEmpty()) // zeros are never stored
    }

    @Test
    fun wornIncorrectlyFromTheMeasurementSessionIsNoSignalAtOnce() = runTest {
        val r = rig()
        r.ring.mode1e = "error"
        r.ring.error69 = { 1 }
        r.ring.bpm = { 0 }
        val s = session()
        s.session.start(r.connection)
        delay(3_000)
        val now = s.session.state.value
        assertEquals(LivePhase.NO_SIGNAL, now.phase)
        assertEquals("69", now.method)
        assertEquals("no signal — is the ring on your finger? · measurement session", now.statusLine())
        s.session.stop()
    }

    @Test
    fun everyRealValueIsStoredAsHrLiveInBatchesNotOneByOne() = runTest {
        val r = rig()
        r.ring.bpm = { n -> if (n <= 5) 0 else 60 + n % 10 }
        val s = session()
        val store = MemoryStore()
        s.session.start(r.connection)
        delay(60_500)
        s.session.stop()
        val all = s.batches.flatten()
        assertEquals(55, all.size) // 60 packets, the first five were zeros
        assertEquals(55, s.session.state.value.readings)
        // about one batch every 10 s (plus what was left at the stop), never one per reading
        assertTrue(s.batches.size in 2..7, "batches: ${s.batches.map { it.size }}")
        assertTrue(s.batches.count { it.size >= 9 } >= 4, "batches: ${s.batches.map { it.size }}")
        assertTrue(all.all { it.metric == "hr_live" && it.durationS == 1 && it.value in 60.0..69.0 })
        assertEquals(all.size, all.map { it.start }.toSet().size) // one per second, stamped with the phone's local time
        // the fake phone clock reads 12:00:03 when the session starts (connecting took 3 s); packet 6 is the first value
        assertEquals(LocalDateTime(2026, 12, 1, 12, 0, 9), all.first().start)
        // they go into the store like any other sample, with no sync run
        for (batch in s.batches) store.addSamples(1, null, batch, ZoneOffset.UTC)
        assertEquals(55, store.latestSamples(1, "hr_live", 1000).size)
        assertTrue(store.latestSamples(1, "hr", 10).isEmpty()) // and never mixed into the 5-minute history
    }

    @Test
    fun aValueThatCannotBeAHeartRateIsNeitherShownNorStored() = runTest {
        // Not seen on hardware; guards against a ring echoing the keep-alive "1e 03" as if it were 3 bpm.
        val r = rig()
        r.ring.bpm = { n -> if (n % 3 == 0) 3 else if (n % 3 == 1) 255 else 66 }
        val s = session()
        s.session.start(r.connection)
        delay(10_500)
        assertEquals(66, s.session.state.value.bpm)
        s.session.stop()
        assertEquals(listOf(66.0), s.batches.flatten().map { it.value }.distinct())
    }

    @Test
    fun stopSendsTheStopPacketBeforeItReturnsAndSavesWhatIsLeft() = runTest {
        val r = rig()
        val s = session()
        s.session.start(r.connection)
        delay(6_500)
        assertTrue(s.batches.isEmpty()) // nothing flushed yet
        s.session.stop("Stopped. Tap Resume to measure again.")
        assertEquals(listOf(start1e, stop1e), r.hex)
        assertFalse(r.ring.measuring)
        assertFalse(s.session.running)
        assertEquals(listOf(6), s.batches.map { it.size }) // the rest was saved on the way out
        val now = s.session.state.value
        assertEquals(LivePhase.STOPPED, now.phase)
        assertNull(now.bpm)
        assertEquals("Stopped. Tap Resume to measure again.", now.statusLine())
        s.session.stop() // twice does nothing
        assertEquals(2, r.hex.size)
        // and it starts again
        assertTrue(s.session.start(r.connection))
        delay(3_500)
        assertEquals(LivePhase.MEASURING, s.session.state.value.phase)
        assertEquals(3, s.session.state.value.readings) // counted per session
        s.session.stop()
        assertEquals(listOf(start1e, stop1e, start1e, stop1e), r.hex)
    }

    @Test
    fun aStartWhileThePreviousStopIsStillGoingOutShowsTheNewSession() = runTest {
        // Leaving the app and coming straight back, or Stop then Resume at once: the old
        // session is still sending its stop packet when the new one is started.
        val r = rig()
        r.ring.bpm = { 0 } // no value arrives, so nothing but the session itself sets the state
        val s = session()
        s.session.start(r.connection)
        delay(5_000)
        val stopping = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { s.session.stop("Stopped while the app was not on screen.") }
        assertTrue(s.session.start(r.connection)) // at once, before the old one has finished
        stopping.join()
        // the old session has just ended: it must not have written its "Stopped" over the new one
        assertEquals(LivePhase.STARTING, s.session.state.value.phase)
        assertEquals("", s.session.state.value.reason)
        delay(8_000)
        val now = s.session.state.value
        assertTrue(s.session.running)
        assertTrue(r.ring.measuring)
        assertEquals(LivePhase.STARTING, now.phase) // not "STOPPED" left behind by the old session
        assertTrue(now.running)
        assertEquals(listOf(start1e, stop1e, start1e), r.hex) // the old stop went out before the new start
        delay(20_000)
        assertEquals(LivePhase.NO_SIGNAL, s.session.state.value.phase) // and its clock is ticking
        s.session.stop()
        assertEquals(LivePhase.STOPPED, s.session.state.value.phase)
        assertEquals(stop1e, r.hex.last())
    }

    @Test
    fun aDeadStreamIsShownAsRestartingAndTheValueComesBack() = runTest {
        val r = rig()
        r.ring.ignoresKeepAlive = true
        r.ring.selfStopMs = 30_000
        val s = session()
        s.session.start(r.connection)
        delay(25_000)
        assertEquals(LivePhase.MEASURING, s.session.state.value.phase)
        delay(21_000) // 46 s: the stream died at 30 s, the restart went out at ~45.6 s
        var now = s.session.state.value
        assertEquals(LivePhase.STARTING, now.phase)
        assertNull(now.bpm)
        assertEquals("The ring stopped sending — starting the measurement again…", now.statusLine())
        delay(3_000)
        now = s.session.state.value
        assertEquals(LivePhase.MEASURING, now.phase)
        assertEquals(72, now.bpm)
        assertEquals("", now.reason)
        s.session.stop()
        assertEquals(listOf(start1e, keep1e, keep1e, stop1e, start1e, stop1e), r.hex)
    }

    @Test
    fun aStopRightAfterTheStartLeavesNothingRunning() = runTest {
        val r = rig()
        val s = session()
        s.session.start(r.connection)
        s.session.stop() // before the session got to send anything
        assertEquals(LivePhase.STOPPED, s.session.state.value.phase)
        delay(5_000)
        assertFalse(r.ring.measuring)
        assertTrue(r.hex.isEmpty() || r.hex == listOf(start1e, stop1e), r.hex.toString())
    }

    @Test
    fun afterTenMinutesTheSessionPausesItselfAndCanBeResumed() = runTest {
        val r = rig()
        val s = session()
        s.session.start(r.connection)
        delay(9 * 60_000L)
        assertEquals(LivePhase.MEASURING, s.session.state.value.phase)
        delay(62_000)
        val now = s.session.state.value
        assertEquals(LivePhase.PAUSED, now.phase)
        assertEquals("Paused to save the ring's battery — tap to resume", now.statusLine())
        assertNull(now.bpm)
        assertFalse(s.session.running)
        assertEquals(stop1e, r.hex.last()) // the ring was told to stop measuring
        assertFalse(r.ring.measuring)
        assertTrue(s.batches.flatten().size in 599..600, "${s.batches.flatten().size}") // everything up to the pause is stored
        val writesAtPause = r.hex.size
        delay(120_000)
        assertEquals(writesAtPause, r.hex.size) // paused means nothing is sent
        assertTrue(s.session.start(r.connection)) // "tap to resume"
        delay(3_000)
        assertEquals(LivePhase.MEASURING, s.session.state.value.phase)
        s.session.stop()
    }

    @Test
    fun whenNeitherMethodDeliversTheSessionEndsInErrorWithAReason() = runTest {
        val r = rig()
        r.ring.mode1e = "silent"
        r.ring.mode69 = "silent"
        val s = session()
        s.session.start(r.connection)
        delay(30_000)
        val now = s.session.state.value
        assertEquals(LivePhase.ERROR, now.phase)
        assertTrue("did not send any heart-rate data" in now.reason)
        assertFalse(s.session.running)
        assertEquals(listOf(start1e, stop1e, start69, stop69), r.hex)

        val refused = rig()
        refused.ring.mode1e = "error"
        refused.ring.mode69 = "error"
        val s2 = session()
        s2.session.start(refused.connection)
        delay(5_000)
        assertEquals(LivePhase.ERROR, s2.session.state.value.phase)
        assertEquals("The ring refused live heart rate (error reply).", s2.session.state.value.reason)
    }

    @Test
    fun aDisconnectStopsTheSessionAndItDoesNotStartOnADeadConnection() = runTest {
        val r = rig()
        val s = session()
        s.session.start(r.connection)
        delay(4_500)
        r.link.drop()
        delay(100)
        val now = s.session.state.value
        assertEquals(LivePhase.STOPPED, now.phase)
        assertEquals("The ring disconnected.", now.reason)
        assertEquals(listOf(4), s.batches.map { it.size }) // what was measured is kept
        assertFalse(s.session.start(r.connection))
        assertEquals(listOf(start1e), r.hex)
    }

    @Test
    fun liveDoesNotStartWhileItIsNotAllowed() = runTest {
        // the app is in the background, or the user pressed Stop
        val r = rig()
        val s = session()
        var allowed = false
        s.session.allowStart = { allowed }
        assertFalse(s.session.start(r.connection))
        delay(3_000)
        assertTrue(r.hex.isEmpty())
        assertEquals(LivePhase.IDLE, s.session.state.value.phase)
        allowed = true
        assertTrue(s.session.start(r.connection))
        delay(3_000)
        s.session.stop()
        assertEquals(listOf(start1e, stop1e), r.hex)
    }

    // ------------------------------------------------ one thing at a time

    @Test
    fun liveIsStoppedBeforeASyncStartsAndComesBackAfterIt() = runTest {
        val r = rig()
        val golden = Golden("empty-sync")
        // everything that is not live heart rate is answered like the real (empty) ring answered it
        val replay = FakeLink(backgroundScope)
        golden.answerByShape(replay)
        r.ring.other = replay.onWrite
        val s = session()
        val store = MemoryStore()
        s.session.start(r.connection)
        delay(8_000)
        assertTrue(r.ring.measuring)

        var measuringDuringSync = false
        val report = s.session.exclusive(r.connection, "Paused for: Sync") {
            assertFalse(s.session.running)
            assertEquals(LivePhase.STOPPED, s.session.state.value.phase)
            assertEquals("Paused for: Sync", s.session.state.value.reason)
            measuringDuringSync = r.ring.measuring
            syncRing(r.connection, store, golden.now, golden.zone, days = 1, timeSource = testTimeSource)
        }
        assertFalse(measuringDuringSync)
        assertNull(report.aborted)
        delay(5_000) // live comes back by itself

        val stopAt = r.hex.indexOf(stop1e)
        val firstSyncWrite = r.hex.indexOfFirst { it.startsWith("01") } // the sync starts by setting the clock
        assertEquals(1, stopAt) // start, stop ...
        assertEquals(2, firstSyncWrite) // ... and only then the sync's first packet
        val restartAt = r.hex.lastIndexOf(start1e)
        assertEquals(r.hex.size - 1, restartAt) // live is started again, after the sync's last packet
        // between the stop and the restart there is no live packet at all: one thing at a time
        assertTrue(r.hex.subList(stopAt + 1, restartAt).none { it in sixPackets })
        assertTrue(r.hex.subList(stopAt + 1, restartAt).size > 5)

        assertEquals(LivePhase.MEASURING, s.session.state.value.phase)
        s.session.stop()
        assertEquals(stop1e, r.hex.last())
        // the readings from before the sync were saved before it started
        assertEquals(7, s.batches.first().size)
    }

    @Test
    fun anActionWhileLiveIsOffLeavesItOff() = runTest {
        val r = rig()
        r.ring.other = { _, _ -> listOf(Protocol.CHAR_NOTIFY_V1 to pkt("03 57 00")) }
        val s = session()
        val percent = s.session.exclusive(r.connection, "Paused") { r.connection.battery()?.percent }
        assertEquals(87, percent)
        delay(3_000)
        assertFalse(s.session.running)
        assertEquals(listOf("03000000000000000000000000000003"), r.hex)
    }

    @Test
    fun liveDoesNotComeBackAfterAnActionThatLostTheRing() = runTest {
        val r = rig()
        val s = session()
        s.session.start(r.connection)
        delay(3_000)
        assertFailsWith<RingError> {
            s.session.exclusive(r.connection, "Paused") {
                r.link.drop()
                r.connection.battery()
            }
        }
        delay(3_000)
        assertFalse(s.session.running)
        assertEquals(listOf(start1e, stop1e), r.hex)
    }
}
