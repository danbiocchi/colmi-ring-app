@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.core.LiveHr
import dev.ringlab.core.MeasureKind
import dev.ringlab.core.Protocol
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Live replies of a custom firmware 1.0 build (app v0.11): status 03 ends a
 * session at once as "no value", no keep-alive goes to 1.0, 6a 01 follows an abandoned measurement, and nothing ever
 * builds `69 00`. Older firmware behaves exactly as before. Synthetic rings only.
 */
class Firmware10TransportTest {
    private val v1 = "RT09CR2_3.00.03_RL1.00"

    private fun start(kind: MeasureKind) = Protocol.measureStart(kind).hex()
    private fun keep(kind: MeasureKind) = Protocol.measureContinue(kind).hex()
    private fun stop(kind: MeasureKind) = Protocol.measureStop(kind).hex()
    private val user1Stop = Protocol.liveHrStop("69").hex()

    /** Never a `69 00` (decision: the app never builds it), and only permitted commands. */
    private fun assertNo6900(hex: List<String>) {
        assertTrue(hex.none { it.startsWith("6900") }, hex.toString())
        assertTrue(hex.all { Protocol.isPermittedV1(hx(it)) }, hex.toString())
    }

    /** A ring on 1.0: it ignores keep-alives, so its session runs to its own end (here: the end of the script). */
    private suspend fun TestScope.v1Rig(): SensorRig = sensorRig().also {
        it.link.firmware = v1
        it.ring.slotBudget = 100_000
    }

    // ------------------------------------------------ measurements

    @Test
    fun status03EndsA10MeasurementAtOnceAsNoValue() = runTest {
        val r = v1Rig()
        // 60 progress frames, then "69 03 03 00" (the ring gave up); the ring closes the session itself
        r.ring.measureScript[MeasureKind.SPO2] = List(61) { 0 }
        r.ring.statusAt = mapOf(60 to 3)
        val result = r.connection.measure(MeasureKind.SPO2)
        assertEquals("no value", result.ended)
        assertNull(result.value)
        assertFalse(result.final)
        assertEquals(61, result.samples.size)
        // ended at the status frame (61 s), not at the 90 s timeout
        assertEquals(61_000L, r.writes.last().first - r.writes.first().first)
        // no keep-alive to 1.0 (it ignores them), and no 6a 01: the session ended by itself
        assertEquals(listOf(start(MeasureKind.SPO2), stop(MeasureKind.SPO2)), r.hex)
        assertNo6900(r.hex)
    }

    @Test
    fun a10ValueNeedsNoKeepAlive() = runTest {
        val r = v1Rig()
        r.ring.measureScript[MeasureKind.SPO2] = List(50) { 0 } + List(10) { 97 }
        val result = r.connection.measure(MeasureKind.SPO2)
        assertEquals("value", result.ended)
        assertEquals(97.0, result.value)
        assertEquals(listOf(start(MeasureKind.SPO2), stop(MeasureKind.SPO2)), r.hex)
        assertFalse(keep(MeasureKind.SPO2) in r.hex)
    }

    @Test
    fun anAbandoned10MeasurementAlsoSends6a01() = runTest {
        val r = v1Rig()
        r.ring.measureScript[MeasureKind.HRV] = List(10_000) { 0 } // never a value, never status 03
        val result = r.connection.measure(MeasureKind.HRV)
        assertEquals("timeout", result.ended)
        assertEquals(listOf(start(MeasureKind.HRV), stop(MeasureKind.HRV), user1Stop), r.hex)
        assertEquals(listOf("hrv start", "hrv stop", "user1 stop"), r.ring.log)
        assertFalse(r.ring.slotBusy)
        assertNo6900(r.hex)
    }

    @Test
    fun onOlderFirmwareStatus3IsStillNotTerminalAndNo6a01IsSent() = runTest {
        val r = sensorRig() // stock firmware string
        r.ring.measureScript[MeasureKind.SPO2] = List(10_000) { 0 }
        r.ring.statusAt = mapOf(5 to 3)
        val result = r.connection.measure(MeasureKind.SPO2)
        assertEquals("timeout", result.ended) // as before v0.11
        assertTrue(keep(MeasureKind.SPO2) in r.hex, "the keep-alive still goes to older firmware")
        assertFalse(user1Stop in r.hex)
        assertEquals(stop(MeasureKind.SPO2), r.hex.last())
        assertNo6900(r.hex)
    }

    @Test
    fun theStatusWordsOfAMeasurement() = runTest {
        val r = v1Rig()
        r.ring.measureScript[MeasureKind.STRESS] = List(4) { 0 }
        r.ring.statusAt = mapOf(3 to 3)
        val seen = mutableListOf<Int?>()
        r.connection.measure(MeasureKind.STRESS) { seen += it.measure.error }
        assertEquals(3, seen.last())
    }

    // ------------------------------------------------ live heart rate over 69 01 (the fallback)

    private class LiveRig(val link: FakeLink, val ring: LiveRing, val connection: RingConnection) {
        val writes = mutableListOf<Pair<Long, String>>()
        val hex: List<String> get() = writes.map { it.second }
    }

    private suspend fun TestScope.liveRig(firmware: String): LiveRig {
        val link = FakeLink(backgroundScope)
        link.firmware = firmware
        val ring = LiveRing(link, backgroundScope) { testScheduler.currentTime }
        ring.mode1e = "error" // the 69 01 fallback
        val c = RingConnection(link, testTimeSource)
        c.start()
        link.written.clear()
        val rig = LiveRig(link, ring, c)
        link.beforeWrite = { _, data -> rig.writes.add(testScheduler.currentTime to data.hex()) }
        return rig
    }

    private val start69 = Protocol.liveHrStart("69").hex()
    private val keep69 = Protocol.liveHrContinue("69").hex()
    private val stop69 = Protocol.liveHrStop("69").hex()

    @Test
    fun a10SessionThatClosesItselfIsStartedAgainAtOnceWithoutKeepAlives() = runTest {
        val r = liveRig(v1)
        // 1.0: about 25 s of progress, a few values, then the ring closes the session (30.5 s); keep-alives are ignored
        r.ring.ignoresKeepAlive = true
        r.ring.selfStopMs = 30_500
        r.ring.bpm = { n -> if (n <= 25) 0 else 72 }
        val readings = mutableListOf<LiveHr>()
        val result = r.connection.liveHeartRate(maxMs = 75_000, onReading = { readings += it })
        assertEquals("completed", result.ended)
        assertFalse(keep69 in r.hex, "no keep-alive goes to 1.0")
        assertTrue(result.restarts >= 1, "restarted after the close")
        val starts = r.writes.filter { it.second == start69 }.map { it.first }
        val stops = r.writes.filter { it.second == stop69 }.map { it.first }
        assertTrue(starts.size >= 2)
        // the restart follows the close within about 3.5 s (3 s of silence + 0.2 s), not 15 s
        val gap = starts[1] - (starts[0] + 30_500)
        assertTrue(gap in 0..3_600, "gap $gap")
        // every session is stopped with 6a 01 before the next start
        assertTrue(stops.size >= starts.size - 1)
        assertTrue(readings.any { it.bpm == 72 })
        assertNo6900(r.hex)
    }

    @Test
    fun status03EndsA10LiveSessionAtOnceAndCountsANoValue() = runTest {
        val r = liveRig(v1)
        r.ring.ignoresKeepAlive = true
        r.ring.bpm = { 0 } // never a lock
        r.ring.error69 = { n -> if (n == 30) 3 else 0 }
        val result = r.connection.liveHeartRate(maxMs = 40_000)
        assertTrue(result.noValues >= 1)
        assertTrue(result.restarts >= 1)
        val first = r.writes.indexOfFirst { it.second == start69 }
        // start, then at the status frame the stop at once, then a new start 0.2 s later
        assertEquals(listOf(start69, stop69, start69), r.hex.subList(first, first + 3))
        val (tStop, tRestart) = r.writes[first + 1].first to r.writes[first + 2].first
        assertEquals(30_000L, tStop - r.writes[first].first)
        assertEquals(RingConnection.LIVE_V1_RESTART_PAUSE_MS, tRestart - tStop)
        assertNo6900(r.hex)
    }

    /** Live over 69 01 for 60 s on a ring off the finger: each start gets one "69 01 <status> 00" frame and the ring closes. */
    private suspend fun TestScope.notWornStarts(firmware: String, status: Int): Pair<List<Long>, String> {
        val r = liveRig(firmware)
        r.ring.ignoresKeepAlive = true
        r.ring.selfStopMs = 1_500 // one frame (at 1 s), then the ring has closed the round
        r.ring.bpm = { 0 }
        r.ring.error69 = { status }
        val result = r.connection.liveHeartRate(maxMs = 60_000)
        assertNo6900(r.hex)
        // every start of the round still gets its stop
        assertEquals(r.hex.count { it == start69 }, r.hex.count { it == stop69 })
        return r.writes.filter { it.second == start69 }.map { it.first } to result.ended
    }

    @Test
    fun a10RoundThatIsOnlyNotWornBacksOffAsOnOlderFirmware() = runTest {
        for (status in listOf(1, 2)) {
            val (old, oldEnded) = notWornStarts("RT09CR2_3.00.03_260929", status)
            val (new, newEnded) = notWornStarts(v1, status)
            assertEquals(old.size, new.size, "status $status: starts old $old, 1.0 $new")
            assertEquals(oldEnded, newEnded)
            // the restart waits the old 15 s of silence, not the 1.0 close rule (3 s + 0.2 s)
            assertTrue(new.zipWithNext().all { (a, b) -> b - a > RingConnection.LIVE_STALL_MS }, "status $status: $new")
            assertTrue(new.size <= 5, "status $status: ${new.size} starts in 60 s")
        }
    }

    @Test
    fun olderFirmwareStillGetsKeepAlivesAndStatus3IsNotTerminal() = runTest {
        val r = liveRig("RT09CR2_3.00.03_260929")
        r.ring.error69 = { n -> if (n == 5) 3 else 0 }
        val result = r.connection.liveHeartRate(maxMs = 45_000)
        assertEquals("completed", result.ended)
        assertEquals(0, result.noValues)
        assertEquals(0, result.restarts)
        // exactly the old sequence: the refused 1e, then 69 01 with its keep-alives at 20 s and 40 s
        assertEquals(listOf(Protocol.liveHrStart("1e").hex(), Protocol.liveHrStop("1e").hex(), start69, keep69, keep69, stop69), r.hex)
    }
}
