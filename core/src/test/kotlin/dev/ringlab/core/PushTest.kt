package dev.ringlab.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Protocol.parsePush and the 16-byte replies. */
class PushTest {
    private val p = Protocol

    // --- parsePush: every row of the classification table ---

    @Test
    fun captureVectors() {
        val live = hx("73120004d20100860004e800000000ce")
        assertEquals(RingPush.LiveActivity(1234, 65670, 1256, live.hex()), p.parsePush(live))
        assertEquals(65.67, 65670 / 1000.0)
        val battery = hx("730c5c010000000000000000000000dc")
        assertEquals(RingPush.Battery(92, true, battery.hex()), p.parsePush(battery))
        val size = hx("2ff40000000000000000000000000023")
        val push = assertIs<RingPush.PacketSize>(p.parsePush(size))
        assertEquals(0xF4, push.n)
        assertTrue(push.n >= p.PAYLOAD_SIZE_BULK_MIN) // bulk OK
    }

    @Test
    fun everyRow() {
        fun push(body: String) = p.parsePush(pkt(body))
        assertEquals(RingPush.Battery(75, false, pkt("73 0c 4b 00").hex()), push("73 0c 4b 00"))
        assertEquals(RingPush.Stored(StoredKind.HR, pkt("73 01").hex()), push("73 01"))
        assertEquals(RingPush.Stored(StoredKind.SPO2, pkt("73 03").hex()), push("73 03"))
        assertEquals(RingPush.Stored(StoredKind.ACTIVITY, pkt("73 04").hex()), push("73 04"))
        assertEquals(RingPush.Stored(StoredKind.WORKOUT, pkt("73 07").hex()), push("73 07"))
        assertEquals(RingPush.StoredValue("skin_temp_c", 0xA8, pkt("73 27 a8").hex()), push("73 27 a8"))
        assertEquals(RingPush.StoredValue("hrv", 41, pkt("73 2b 29").hex()), push("73 2b 29"))
        assertEquals(RingPush.StoredValue("stress", 33, pkt("73 2c 21").hex()), push("73 2c 21"))
        assertEquals(RingPush.GestureTap(7, pkt("73 29").hex()), push("73 29"))
        assertEquals(RingPush.GestureTap(10, pkt("73 30 01").hex()), push("73 30 01"))
        assertEquals(RingPush.GestureOther(0x2A, 1, pkt("73 2a 01").hex()), push("73 2a 01"))
        assertEquals(RingPush.GestureOther(0x2D, 3, pkt("73 2d 03").hex()), push("73 2d 03"))
        for (body in listOf("73 25", "73 28 34 9d", "73 38", "73 05", "73 7e", "73 30 00", "73 30 02")) {
            assertIs<RingPush.Unknown>(push(body), body)
        }
        assertEquals(RingPush.Shake(pkt("02 02").hex()), push("02 02"))
        assertEquals(RingPush.PacketSize(0xB6, pkt("2f b6").hex()), push("2f b6"))
        val sport = Frames.sportStatus(7, 1, 0x0102, 120, 0x010203, 0x000456, 0x07A120)
        assertEquals(
            RingPush.Sport(SportStatus(7, 1, 258, 120, 66051, 1110, 500000, sport.hex()), sport.hex()),
            p.parsePush(sport),
        )
    }

    @Test
    fun notPushes() {
        for (body in listOf("02 00", "02 04", "03 57 01", "15 00", "1e 01 48", "a1 02 12 34", "bc 27", "48", "3b 01 01 0a")) {
            assertNull(p.parsePush(pkt(body)), body)
        }
    }

    @Test
    fun guards() {
        // not 16 bytes: null
        assertNull(p.parsePush(null))
        assertNull(p.parsePush(ByteArray(0)))
        assertNull(p.parsePush(hx("7329")))
        assertNull(p.parsePush(pkt("73 29") + bytes(0)))
        // a corrupt frame that would classify becomes Unknown: never a tap, shake, battery or live activity
        for (body in listOf("73 29", "73 30 01", "02 02", "73 0c 5c 01", "73 12 00 04 d2", "73 2c 21", "2f f4", "78 07 01")) {
            val bad = Frames.badSum(pkt(body))
            val push = p.parsePush(bad)
            assertIs<RingPush.Unknown>(push, body)
            assertEquals(bad.hex(), push.hex)
        }
        // a corrupt frame that is not a push stays null
        assertNull(p.parsePush(Frames.badSum(pkt("03 57 01"))))
    }

    // --- replies ---

    @Test
    fun hwStatus() {
        val packet = Frames.hwStatus(0x21, 0x01, 0x02, 87, 4012, 0x33, 0x0456)
        assertEquals(
            DeviceStatus(87, null, 4012, 0x21, 0x01, 0x02, 0x33, 0x0456, packet.hex()),
            p.parseHwStatus(packet),
        )
        assertNull(p.parseHwStatus(Frames.badSum(packet)))
        assertNull(p.parseHwStatus(packet.copyOf(15)))
        assertNull(p.parseHwStatus(pkt("a1 00")))
        assertNull(p.parseHwStatus(null))
    }

    @Test
    fun todayTotals() {
        val packet = Frames.todayTotals(1234, 65670, 1256, 37)
        val totals = p.parseTodayTotals(packet)
        assertEquals(TodayTotals(1234, 65670, 1256, 37, packet.hex()), totals)
        assertEquals(65.67, totals!!.kcal)
        assertNull(p.parseTodayTotals(Frames.badSum(packet)))
        assertNull(p.parseTodayTotals(packet.copyOf(10)))
        assertNull(p.parseTodayTotals(pkt("49")))
    }

    @Test
    fun profile() {
        val packet = pkt("0a 01 00 00 01 1e aa 41")
        assertEquals(Profile(0, 0, 1, 30, 170, 65, packet.hex()), p.parseProfile(packet))
        assertNull(p.parseProfile(pkt("0a 02 00 00"))) // the write reply
        assertNull(p.parseProfile(Frames.badSum(packet)))
        assertNull(p.parseProfile(bytes(0x0A, 0x01)))
    }

    @Test
    fun tapMode() {
        val packet = pkt("3b 01 01 0a 01")
        assertEquals(TapModeState(10, 1, packet.hex()), p.parseTapMode(packet))
        assertNull(p.parseTapMode(pkt("3b 02 01 0a"))) // the write echo
        assertNull(p.parseTapMode(pkt("3b 01 00 0a")))
        assertNull(p.parseTapMode(Frames.badSum(packet)))
    }

    @Test
    fun sportStatus() {
        // 78 T St tH tL HR s2 s1 s0 m2 m1 m0 c2 c1 c0: BE fields
        val packet = hx("78 04 01 00 3c 5a 00 01 2c 00 00 c8 00 4e 20 00".replace(" ", "")).let { pkt(it.copyOf(15)) }
        assertEquals(SportStatus(4, 1, 60, 90, 300, 200, 20000, packet.hex()), p.parseSportStatus(packet))
        assertNull(p.parseSportStatus(Frames.badSum(packet)))
        assertNull(p.parseSportStatus(pkt("77 06")))
    }

    @Test
    fun asciiReplies() {
        assertEquals("RT09CR2_V3.0", p.parseAscii(Frames.asciiReply(0x9E, "RT09CR2_V3.0"), 1))
        assertEquals("3.00.03_260929", p.parseAscii(Frames.asciiReply(0x93, "3.00.03_260929"), 1))
        assertEquals("A?B", p.parseAscii(pkt(bytes(0x9E, 0x41, 0x07, 0x42)), 1))
        assertEquals("", p.parseAscii(null, 1))
        assertEquals("", p.parseAscii(pkt("9e"), 1))
        assertEquals("", p.parseAscii(bytes(0x9E), 5))
        assertEquals("", p.parseAscii(pkt("9e 41"), -1))
    }

    @Test
    fun firmwareVersionCollector() {
        val c = FirmwareVersionCollector()
        c.feed(pkt("93"))
        assertTrue(!c.done && c.version == null)
        c.feed(pkt("15 00")) // another reply: ignored with a warning
        c.feed(Frames.badSum(Frames.asciiReply(0x93, "3.00.03_260929")))
        assertTrue(!c.done)
        c.feed(Frames.asciiReply(0x93, "3.00.03_260929"))
        assertTrue(c.done)
        assertEquals("3.00.03_260929", c.version)
        assertEquals(emptyList(), c.samples())
        assertTrue(!c.empty)
        c.feed(Frames.asciiReply(0x93, "x"))
        assertEquals("3.00.03_260929", c.version)
        assertEquals(3, c.warnings.size)
        c.feed(null)
        assertEquals(4, c.warnings.size)
    }
}
