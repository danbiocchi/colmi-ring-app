package dev.ringlab.app.ui

import dev.ringlab.app.ui.Said.said
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** v0.9: the connection indicator: a ring badge, a dot or a slash, and words, never colour alone. */
class ConnectionStatusTest {
    private val now = LocalDateTime.of(2026, 12, 15, 17, 40)

    private fun view(
        connected: Boolean = false, connecting: Boolean = false, btOff: Boolean = false, permission: Boolean = false,
        hasRing: Boolean = true, battery: Int? = 72, charging: Boolean = false, last: LocalDateTime? = now.minusMinutes(7),
    ) = ConnectionStatus.view(connected, connecting, btOff, permission, hasRing, battery, charging, last, now)

    @Test
    fun theOrderOfStates() {
        assertEquals(ConnKind.CONNECTED, ConnectionStatus.kind(true, true, true, true, true))
        assertEquals(ConnKind.CONNECTING, ConnectionStatus.kind(false, true, true, true, true))
        assertEquals(ConnKind.BLUETOOTH_OFF, ConnectionStatus.kind(false, false, true, true, true))
        assertEquals(ConnKind.NO_PERMISSION, ConnectionStatus.kind(false, false, false, true, true))
        assertEquals(ConnKind.NO_RING, ConnectionStatus.kind(false, false, false, false, false))
        assertEquals(ConnKind.NOT_CONNECTED, ConnectionStatus.kind(false, false, false, false, true))
    }

    @Test
    fun everyStateHasWordsAndAGlyph() {
        val expected = mapOf(
            ConnKind.CONNECTED to ("Connected" to ConnGlyph.DOT),
            ConnKind.CONNECTING to ("Connecting…" to ConnGlyph.DOTS),
            ConnKind.NOT_CONNECTED to ("Not connected" to ConnGlyph.SLASH),
            ConnKind.BLUETOOTH_OFF to ("Bluetooth off" to ConnGlyph.SLASH),
            ConnKind.NO_PERMISSION to ("Needs permission" to ConnGlyph.SLASH),
            ConnKind.NO_RING to ("No ring yet" to ConnGlyph.PLUS),
            ConnKind.RELEASED to ("Released" to ConnGlyph.PAUSE),
        )
        assertEquals(ConnKind.entries.toSet(), expected.keys)
        for ((k, wg) in expected) {
            assertEquals(wg.first, said(ConnectionStatus.words(k)))
            assertEquals(wg.second, ConnectionStatus.glyph(k))
        }
    }

    @Test
    fun releasedIsItsOwnStateWithAPauseMarkNotTheCrossedRing() {
        // v0.12: after connected / connecting, before the gates; only with a ring.
        assertEquals(ConnKind.RELEASED, ConnectionStatus.kind(false, false, false, false, true, released = true))
        assertEquals(ConnKind.RELEASED, ConnectionStatus.kind(false, false, true, true, true, released = true))
        assertEquals(ConnKind.CONNECTED, ConnectionStatus.kind(true, false, false, false, true, released = true))
        assertEquals(ConnKind.CONNECTING, ConnectionStatus.kind(false, true, false, false, true, released = true))
        assertEquals(ConnKind.NO_RING, ConnectionStatus.kind(false, false, false, false, false, released = true))
        assertEquals(ConnGlyph.PAUSE, ConnectionStatus.glyph(ConnKind.RELEASED))
        assertTrue(ConnectionStatus.glyph(ConnKind.RELEASED) != ConnectionStatus.glyph(ConnKind.NOT_CONNECTED))
        val v = ConnectionStatus.view(false, false, false, false, true, 72, false, now.minusMinutes(7), now, released = true)
        assertEquals("Released", v.words)
        assertNull(v.battery)
        assertEquals("Released, data as of 17:33", v.description("R09_TEST"))
        assertEquals("Released", dev.ringlab.app.ui.home.HomeTexts.pillLabel(v, "R09_TEST", large = false))
    }

    @Test
    fun connectedShowsTheBatteryAndNoAsOf() {
        val v = view(connected = true, charging = true)
        assertTrue(v.connected)
        assertEquals(72, v.battery)
        assertTrue(v.charging)
        assertNull(v.asOf)
        assertEquals("R09_TEST connected, battery 72%, charging", v.description("R09_TEST"))
        // connected without a battery reading: no number is made up
        assertNull(view(connected = true, battery = null).battery)
    }

    @Test
    fun notConnectedShowsNoBatteryButHowOldTheDataIs() {
        val v = view()
        assertFalse(v.connected)
        assertNull(v.battery, "no stale battery value while not connected")
        assertFalse(v.charging)
        assertEquals("as of 17:33", v.asOf)
        assertEquals("Not connected, data as of 17:33", said(v.description("R09_TEST")))
        assertEquals("Bluetooth off, data as of 17:33", view(btOff = true).description(null))
        assertEquals("Connecting…", view(connecting = true, last = null).description(null))
        // no ring: nothing to be old
        assertNull(view(hasRing = false).asOf)
    }

    @Test
    fun asOfSaysTodayYesterdayOrTheDay() {
        assertEquals("as of 09:05", ConnectionStatus.asOf(LocalDateTime.of(2026, 12, 15, 9, 5), now))
        assertEquals("as of yesterday 21:40", ConnectionStatus.asOf(LocalDateTime.of(2026, 12, 14, 21, 40), now))
        assertEquals("as of 3 Dec", ConnectionStatus.asOf(LocalDateTime.of(2026, 12, 3, 8, 0), now))
        assertNull(ConnectionStatus.asOf(null, now))
    }
}
