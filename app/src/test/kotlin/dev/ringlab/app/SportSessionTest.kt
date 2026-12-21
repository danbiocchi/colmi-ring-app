@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.sync.SPORT_STATE_AUTO_STOP
import dev.ringlab.app.sync.SportSession
import dev.ringlab.core.Protocol
import dev.ringlab.core.UnsafeOpcodeException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Workouts started from the app: `77` commands and `78` status into sport_ticks. */
class SportSessionTest {
    private val v1 = Protocol.CHAR_NOTIFY_V1
    private val startReply = pkt("77 01 07 6c 96 0e 6b")

    private class Rig(val link: FakeLink, val connection: RingConnection, val extra: RecordingExtraStore, val sport: SportSession)

    private suspend fun TestScope.rig(): Rig {
        val link = FakeLink(backgroundScope)
        val c = RingConnection(link, testTimeSource)
        c.start()
        link.written.clear()
        val extra = RecordingExtraStore()
        var tick = 0
        val sport = SportSession(extra, 1) { "2026-12-01T15:00:%02dZ".format(tick++) }
        return Rig(link, c, extra, sport)
    }

    /** `78 T St tH tL HR s2 s1 s0 m2 m1 m0 c2 c1 c0`. */
    private fun status(elapsed: Int, state: Int = 1, hr: Int = 100, steps: Int = 10, type: Int = 7) = Protocol.parseSportStatus(
        pkt(
            listOf(0x78, type, state, elapsed shr 8, elapsed and 0xFF, hr, 0, 0, steps, 0, 0, 8, 0, 3, 0xE8)
                .joinToString(" ") { Protocol.toHex(byteArrayOf(it.toByte())) }
        )
    )!!

    @Test
    fun startStoresASessionWithTheRingsStartTime() = runTest {
        val r = rig()
        r.link.onWrite = { _, _ -> listOf(v1 to startReply) }
        val result = r.sport.start(r.connection, 7)
        assertTrue(result.started)
        assertEquals(1L, result.sessionId)
        assertTrue(r.sport.active)
        val row = r.extra.sports.single()
        assertEquals(7, row.sportType)
        assertEquals(0x6b0e966cL, row.startRaw)
        assertNull(row.endReason)
        assertEquals("7701070000000000000000000000007f", r.link.written.single().second.hex())
    }

    @Test
    fun ticksAreDedupedOnElapsedSeconds() = runTest {
        val r = rig()
        r.link.onWrite = { _, _ -> listOf(v1 to startReply) }
        r.sport.start(r.connection, 7)
        r.sport.onStatus(status(1))
        r.sport.onStatus(status(2))
        r.sport.onStatus(status(2)) // the extra 78 every 10 s repeats a second
        r.sport.onStatus(status(3))
        assertEquals(listOf(1, 2, 3), r.extra.ticks.keys.map { it.second })
        assertEquals(3, r.sport.ticks)
        assertEquals(1, r.sport.duplicates)
    }

    @Test
    fun stateThreeIsTheRingsOwnStopAndEndsTheSession() = runTest {
        val r = rig()
        r.link.onWrite = { _, _ -> listOf(v1 to startReply) }
        r.sport.start(r.connection, 7)
        r.sport.onStatus(status(10))
        r.sport.onStatus(status(11, state = SPORT_STATE_AUTO_STOP))
        assertFalse(r.sport.active)
        assertEquals("auto_stop", r.extra.sports.single().endReason)
        r.sport.onStatus(status(12)) // after the end: not stored
        assertEquals(2, r.extra.ticks.size)
    }

    @Test
    fun stopSavesAndEndsWithUserStop() = runTest {
        val r = rig()
        r.link.onWrite = { _, _ -> listOf(v1 to startReply) }
        r.sport.start(r.connection, 7)
        r.link.onWrite = { _, _ -> listOf(v1 to pkt("77 04")) }
        val reply = r.sport.stop(r.connection)
        assertTrue(reply.answered)
        assertEquals("user_stop", r.extra.sports.single().endReason)
        assertEquals("7704000000000000000000000000007b", r.link.written.last().second.hex())
    }

    private val charging78 = pkt("78 07 00 00 00 00 00 00 00 00 00 00 00 00 00")

    @Test
    fun aStartWhileChargingIsRecordedAsRefusedOnlyAfterTheQuerySaysNothingRuns() = runTest {
        val r = rig()
        r.link.onWrite = { _, data ->
            if (data[1].toInt() == 0x06) listOf(v1 to pkt("77 00")) else listOf(v1 to charging78)
        }
        val result = r.sport.start(r.connection, 7)
        assertFalse(result.started)
        assertFalse(r.sport.active)
        assertEquals("refused_charging", r.extra.sports.single().endReason)
        val sent = r.link.written.map { it.second.hex() }
        assertEquals(2, sent.size)
        assertTrue(sent[0].startsWith("770107") && sent[1].startsWith("7706"), sent.toString())
    }

    @Test
    fun aLostStartReplyFollowedBy78PushesIsQueriedAndAttachedNotRefused() = runTest {
        val r = rig()
        r.link.onWrite = { _, data ->
            if (data[1].toInt() == 0x06) listOf(v1 to pkt("77 06 07 6c 96 0e 6b")) else listOf(v1 to charging78)
        }
        val result = r.sport.start(r.connection, 7)
        assertTrue(result.started)
        assertTrue(r.sport.active)
        val row = r.extra.sports.single()
        assertNull(row.endReason)
        assertEquals(0x6b0e966cL, row.startRaw)
    }

    @Test
    fun noReplyToStartAndQueryStoresNothingButFlagsMayRun() = runTest {
        val r = rig()
        r.link.onWrite = { _, _ -> listOf(v1 to charging78) }
        val result = r.sport.start(r.connection, 7)
        assertFalse(result.started)
        assertFalse(result.reply.refusedCharging)
        assertTrue(r.sport.mayRun)
        assertTrue(r.extra.sports.isEmpty())
    }

    @Test
    fun stopAfterALostLinkStillSends7704() = runTest {
        val r = rig()
        r.link.onWrite = { _, _ -> listOf(v1 to startReply) }
        r.sport.start(r.connection, 7)
        r.sport.onLinkLost()
        // After the reconnect the controller has no session object: a fresh one still stops.
        val fresh = SportSession(r.extra, 1) { "2026-12-01T15:05:00Z" }
        r.link.written.clear()
        r.link.onWrite = { _, _ -> listOf(v1 to pkt("77 04")) }
        val reply = fresh.stop(r.connection)
        assertTrue(reply.answered)
        assertEquals("7704000000000000000000000000007b", r.link.written.single().second.hex())
    }

    @Test
    fun reattachOpensANewRowWhenTheRingStillRunsAWorkout() = runTest {
        val r = rig()
        r.link.onWrite = { _, _ -> listOf(v1 to pkt("77 06 07 6c 96 0e 6b")) }
        val q = r.sport.reattach(r.connection, 7)
        assertTrue(q.sessionExists)
        assertTrue(r.sport.active)
        r.sport.onStatus(status(30))
        assertEquals(1, r.sport.ticks)
        val other = SportSession(r.extra, 1) { "2026-12-01T15:06:00Z" }
        r.link.onWrite = { _, _ -> listOf(v1 to pkt("77 00")) }
        other.reattach(r.connection, 7)
        assertFalse(other.active)
        assertFalse(other.mayRun)
    }

    @Test
    fun noReplyStoresNothing() = runTest {
        val r = rig()
        val result = r.sport.start(r.connection, 7)
        assertFalse(result.started)
        assertNull(result.sessionId)
        assertTrue(r.extra.sports.isEmpty())
    }

    @Test
    fun aLostLinkClosesTheRow() = runTest {
        val r = rig()
        r.link.onWrite = { _, _ -> listOf(v1 to startReply) }
        r.sport.start(r.connection, 7)
        r.sport.onLinkLost()
        assertEquals("link_lost", r.extra.sports.single().endReason)
        assertFalse(r.sport.active)
    }

    @Test
    fun statusOfAnotherSportTypeIsNotOurs() = runTest {
        val r = rig()
        r.link.onWrite = { _, _ -> listOf(v1 to startReply) }
        r.sport.start(r.connection, 7)
        r.sport.onStatus(status(5, type = 4))
        assertTrue(r.extra.ticks.isEmpty())
        assertEquals(0, r.sport.ticks + r.sport.duplicates)
    }

    @Test
    fun onlyTheThreeStepCountingTypesCanBeStarted() = runTest {
        val r = rig()
        assertFailsWith<UnsafeOpcodeException> { r.sport.start(r.connection, 5) }
        assertTrue(r.link.written.isEmpty())
    }
}
