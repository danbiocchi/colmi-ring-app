package dev.ringlab.app

import dev.ringlab.app.ble.HeldLinkCallbacks
import dev.ringlab.app.ble.RingConnection
import dev.ringlab.core.Protocol
import dev.ringlab.core.RingPush
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * v0.9: while connecting waits for its store call, the link's callbacks
 * are held and then handed to the connection in arrival order, instead of being dropped.
 */
class HeldLinkCallbacksTest {
    private val v1 = Protocol.CHAR_NOTIFY_V1

    @Test
    fun heldNotificationsReachTheConnectionInOrderBeforeLaterOnes() = runTest {
        val link = FakeLink(backgroundScope)
        val c = RingConnection(link, testTimeSource)
        val held = HeldLinkCallbacks()
        link.listener = held
        // Arrive during the store call: a battery push and live totals.
        link.push(v1, pkt("73 0c 50 00"))
        link.push(v1, pkt("73 12 00 00 0a 00 00 64 00 00 05"))
        assertEquals(2, held.size)
        val raw = mutableListOf<String>()
        val pushes = mutableListOf<RingPush>()
        c.onRaw = { direction, _, data -> raw.add(direction + " " + data.hex().substring(0, 4)) }
        c.onPush = { pushes.add(it) }
        held.handOver(link, c)
        assertSame(c, link.listener)
        assertEquals(0, held.size)
        // A later one goes straight to the connection, after the held ones.
        link.push(v1, pkt("2f f4"))
        assertEquals(listOf("rx 730c", "rx 7312", "rx 2ff4"), raw)
        assertEquals(3, pushes.size)
        assertTrue(pushes[0] is RingPush.Battery && pushes[1] is RingPush.LiveActivity && pushes[2] is RingPush.PacketSize)
        assertEquals(0xF4, c.payloadSize)
        // The connection still starts normally afterwards.
        c.start()
        assertSame(c, link.listener)
    }

    @Test
    fun aDisconnectDuringTheWaitIsPassedOnAndEndsTheConnection() = runTest {
        val link = FakeLink(backgroundScope)
        val c = RingConnection(link, testTimeSource)
        val held = HeldLinkCallbacks()
        link.listener = held
        link.listener?.onDisconnected()
        var gone = 0
        val events = mutableListOf<String>()
        c.onGone = { gone++ }
        c.onEvent = { events.add(it) }
        held.handOver(link, c)
        assertTrue(c.isDisconnected)
        assertEquals(1, gone)
        assertTrue("connection lost" in events, events.toString())
    }
}
