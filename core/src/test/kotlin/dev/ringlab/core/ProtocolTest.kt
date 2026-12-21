package dev.ringlab.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of tools/ringlab/tests/test_protocol.py. */
class ProtocolTest {
    private val p = Protocol

    private val step2Opcodes = setOf(0x01, 0x03, 0x04, 0x50, 0x15, 0x16, 0x21, 0x2C, 0x36, 0x37, 0x38, 0x39, 0x3A, 0x43)

    // live heart rate and the four on-demand measurements: see livePermitted / measurePermitted
    private val liveOpcodes = setOf(0x1E, 0x69, 0x6A)
    private val rawOpcodes = setOf(0xA1) // raw sensor stream: four exact packets, see RawProtocolTest

    // shake, profile, gesture, features, today, sport, firmware, model, hw status, link speed
    private val spec05Opcodes = setOf(0x02, 0x0A, 0x3B, 0x3C, 0x48, 0x77, 0x93, 0x9E, 0xA0, 0xC3)
    private val allOpcodes = step2Opcodes + liveOpcodes + rawOpcodes + spec05Opcodes

    private fun assertBytes(expected: ByteArray, actual: ByteArray?) {
        assertEquals(expected.hex(), actual?.hex())
    }

    // --- constants ---

    @Test
    fun uuids() {
        assertEquals("6e40fff0-b5a3-f393-e0a9-e50e24dcca9e", p.SERVICE_V1)
        assertEquals("6e400002-b5a3-f393-e0a9-e50e24dcca9e", p.CHAR_WRITE_V1)
        assertEquals("6e400003-b5a3-f393-e0a9-e50e24dcca9e", p.CHAR_NOTIFY_V1)
        assertEquals("de5bf728-d711-4e47-af26-65e3012a5dc7", p.SERVICE_V2)
        assertEquals("de5bf72a-d711-4e47-af26-65e3012a5dc7", p.CHAR_WRITE_V2)
        assertEquals("de5bf729-d711-4e47-af26-65e3012a5dc7", p.CHAR_NOTIFY_V2)
        assertEquals("00002a27-0000-1000-8000-00805f9b34fb", p.CHAR_HW_REV)
        assertEquals("00002a26-0000-1000-8000-00805f9b34fb", p.CHAR_FW_REV)
    }

    @Test
    fun allowlistIsExactly() {
        assertEquals(allOpcodes, p.ALLOWED_OPCODES)
        assertEquals(28, p.ALLOWED_OPCODES.size)
        assertEquals(0xA1, p.OP_RAW)
        assertEquals(0x1E, p.OP_LIVE_HR)
        assertEquals(0x69, p.OP_MEASURE)
        assertEquals(0x6A, p.OP_MEASURE_STOP)
    }

    // --- framing ---

    @Test
    fun checksum() {
        assertEquals(0, p.checksum(ByteArray(0)))
        assertEquals(0x03, p.checksum(bytes(0x03)))
        assertEquals(0x4F, p.checksum(hx("5055aa")))
        assertEquals(0xFE, p.checksum(bytes(0xff, 0xff)))
    }

    @Test
    fun makePacketShape() {
        val packet = p.makePacket(0x03)
        assertEquals(16, packet.size)
        assertBytes(hx("03000000000000000000000000000003"), packet)
        assertEquals(16, p.makePacket(0x15, bytes(0x00, 0x0d, 0xf1, 0x6a)).size)
        // 15 with t = 0x04030201 (1972) is refused: t must be after 2000-01-01
        assertFailsWith<UnsafeOpcodeException> { p.makePacket(0x15, bytes(1, 2, 3, 4)) }
    }

    @Test
    fun makePacketRefusesWrongShapeOfAllowedOpcode() {
        assertFailsWith<UnsafeOpcodeException> { p.makePacket(0x04, ByteArray(14)) }
        assertFailsWith<UnsafeOpcodeException> { p.makePacket(0x03, bytes(0x01)) }
        assertFailsWith<UnsafeOpcodeException> { p.makePacket(0x16, bytes(0x03)) }
    }

    @Test
    fun makePacketPayloadTooLong() {
        val e = assertFailsWith<IllegalArgumentException> { p.makePacket(0x04, ByteArray(15)) }
        assertFalse(e is UnsafeOpcodeException)
    }

    @Test
    fun unsafeOpcodesRefused() {
        for (opcode in listOf(0x7F, 0x80, 0xFF, 0x08, 0xA1)) {
            assertFailsWith<UnsafeOpcodeException> { p.makePacket(opcode) }
            assertFailsWith<UnsafeOpcodeException> { p.makePacket(opcode, bytes(0x66, 0x66)) }
        }
    }

    @Test
    fun onlyAllowlistedOpcodesCanBeBuilt() {
        // With no payload only battery (03), stress history (37), HRV history for today (39)
        // and the zero-argument reads 3c / 48 / 93 / 9e / a0 are valid commands. 15 with
        // timestamp 0 is refused (the ring answers 15 ff).
        for (opcode in (-1 until 300) + listOf(Int.MIN_VALUE, Int.MAX_VALUE, 0x103, -0xFD)) {
            if (opcode in zeroPayloadOk) {
                assertEquals(opcode, p.makePacket(opcode)[0].toInt() and 0xFF)
            } else {
                assertFailsWith<UnsafeOpcodeException>("opcode $opcode") { p.makePacket(opcode) }
            }
        }
    }

    @Test
    fun unsafeOpcodeExceptionIsIllegalArgument() {
        val e: IllegalArgumentException = UnsafeOpcodeException("x")
        assertEquals("x", e.message)
    }

    @Test
    fun verifyPacket() {
        val good = hx("5055aa0000000000000000000000004f")
        assertTrue(p.verifyPacket(good))
        assertFalse(p.verifyPacket(good.copyOf(15)))
        assertFalse(p.verifyPacket(good + bytes(0)))
        assertFalse(p.verifyPacket(good.copyOf(15) + bytes(0x50)))
        assertFalse(p.verifyPacket(ByteArray(0)))
    }

    @Test
    fun crc16Modbus() {
        assertEquals(0x00FF, p.crc16Modbus(bytes(0xff)))
        assertEquals(0x813E, p.crc16Modbus(bytes(0x02)))
        assertEquals(0xFFFF, p.crc16Modbus(ByteArray(0)))
        assertEquals(0x4B37, p.crc16Modbus("123456789".encodeToByteArray())) // standard check value
    }

    // --- BCD ---

    @Test
    fun bcdRoundTrip() {
        assertEquals(0x00, p.toBcd(0))
        assertEquals(0x26, p.toBcd(26))
        assertEquals(0x59, p.toBcd(59))
        assertEquals(0x99, p.toBcd(99))
        assertEquals(53, p.fromBcd(0x53))
        for (n in 0 until 100) assertEquals(n, p.fromBcd(p.toBcd(n)))
        for (n in listOf(-1, 100, 2026)) assertFailsWith<IllegalArgumentException> { p.toBcd(n) }
        for (b in listOf(0x0A, 0xA0, 0xFF, -1, 0x100)) assertFailsWith<IllegalArgumentException> { p.fromBcd(b) }
    }

    // --- requests (byte-for-byte) ---

    @Test
    fun batteryRequest() {
        assertBytes(hx("03 00 00 00 00 00 00 00 00 00 00 00 00 00 00 03"), p.batteryRequest())
    }

    @Test
    fun findDeviceRequest() {
        assertBytes(hx("50 55 aa 00 00 00 00 00 00 00 00 00 00 00 00 4f"), p.findDeviceRequest())
    }

    @Test
    fun setTimeRequest() {
        assertBytes(
            hx("01 26 11 29 16 20 53 00 00 00 00 00 00 00 00 ea"),
            p.setTimeRequest(dt(2026, 11, 29, 16, 20, 53)),
        )
        assertBytes(hx("01000101000000"), p.setTimeRequest(dt(2000, 1, 1, 0, 0, 0)).copyOf(7))
        assertBytes(hx("01991231235959"), p.setTimeRequest(dt(2099, 12, 31, 23, 59, 59)).copyOf(7))
        // what the overnight golden fixture sends
        assertBytes(hx("01241203094204000000000000000089"), p.setTimeRequest(dt(2024, 12, 3, 9, 42, 4)))
    }

    @Test
    fun phoneNameRequest() {
        val packet = p.phoneNameRequest()
        assertBytes(hx("04 02 0a 47 42 00 00 00 00 00 00 00 00 00 00 99"), packet)
        assertEquals("GB", packet.copyOfRange(3, 5).decodeToString())
    }

    @Test
    fun allRequestsAreValidAllowlistedPackets() {
        for (packet in listOf(
            p.batteryRequest(),
            p.findDeviceRequest(),
            p.phoneNameRequest(),
            p.setTimeRequest(dt(2026, 11, 30, 9, 5, 1)),
        )) {
            assertTrue(p.verifyPacket(packet))
            assertTrue((packet[0].toInt() and 0xFF) in p.ALLOWED_OPCODES)
        }
    }

    // --- parsers ---

    @Test
    fun parseBattery() {
        assertEquals(BatteryInfo(87, false), p.parseBattery(pkt("03 57 00")))
        assertEquals(BatteryInfo(100, true), p.parseBattery(pkt("03 64 01")))
        assertFailsWith<IllegalArgumentException> { p.parseBattery(pkt("01 57 00")) }
        assertFailsWith<IllegalArgumentException> { p.parseBattery(pkt("03 57 00").copyOf(10)) }
        assertFailsWith<IllegalArgumentException> { p.parseBattery(ByteArray(0)) }
    }

    @Test
    fun parseSetTimeReplyAllFlags() {
        val packet = pkt("01 01 00 00 00 00 00 00 00 00 00 00 20 00 30")
        assertEquals(Capabilities(true, true, true, true, packet.hex()), p.parseSetTimeReply(packet))
    }

    @Test
    fun parseSetTimeReplyEachFlag() {
        val none = p.parseSetTimeReply(pkt("01"))
        assertEquals(
            listOf(false, false, false, false),
            listOf(none.supportsTemperature, none.realtekMcu, none.supportsHrv, none.supportsStress),
        )
        assertTrue(p.parseSetTimeReply(pkt("01 01")).supportsTemperature)
        assertFalse(p.parseSetTimeReply(pkt("01 02")).supportsTemperature) // must be == 1
        assertTrue(p.parseSetTimeReply(pkt("01 00 00 00 00 00 00 00 00 00 00 00 20")).realtekMcu)
        assertFalse(p.parseSetTimeReply(pkt("01 00 00 00 00 00 00 00 00 00 00 00 df")).realtekMcu)
        val hrvOnly = p.parseSetTimeReply(pkt("01 00 00 00 00 00 00 00 00 00 00 00 00 00 20"))
        assertTrue(hrvOnly.supportsHrv && !hrvOnly.supportsStress)
        val stressOnly = p.parseSetTimeReply(pkt("01 00 00 00 00 00 00 00 00 00 00 00 00 00 10"))
        assertTrue(stressOnly.supportsStress && !stressOnly.supportsHrv)
    }

    @Test
    fun parseSetTimeReplyRawHexAndBadInput() {
        val packet = pkt("01 01 02 03")
        val caps = p.parseSetTimeReply(packet)
        assertEquals(packet.hex(), caps.rawHex)
        assertEquals(32, caps.rawHex.length)
        assertFailsWith<IllegalArgumentException> { p.parseSetTimeReply(pkt("03 01")) }
        assertFailsWith<IllegalArgumentException> { p.parseSetTimeReply(pkt("01 01") + bytes(0)) }
    }

    @Test
    fun parseSetTimeReplyFromOurRing() {
        // RT09CR2_V3.0 fw 3.00.03, every capture
        val caps = p.parseSetTimeReply(hx("01010000020000000001002000003055"))
        assertEquals(
            listOf(true, false, true, true),
            listOf(caps.supportsTemperature, caps.realtekMcu, caps.supportsHrv, caps.supportsStress),
        )
    }

    @Test
    fun parseNotification() {
        for ((subtype, kind) in listOf(
            "01" to "new_hr_data",
            "03" to "new_spo2_data",
            "04" to "new_steps_data",
            "07" to "workout_saved",
            "28" to "unknown_28",
            "29" to "gesture_tap",
            "30" to "gesture_tap10",
        )) {
            assertEquals(Notification(kind, emptyMap()), p.parseNotification(pkt("73 $subtype")))
        }
        // 05 is not a temperature push on this firmware
        assertEquals(Notification("unknown", mapOf("subtype" to 5)), p.parseNotification(pkt("73 05")))
        for ((subtype, kindField) in listOf(
            "27" to ("temperature_stored" to "value"),
            "2a" to ("hid_state" to "active"),
            "2b" to ("hrv_stored" to "value"),
            "2c" to ("stress_stored" to "value"),
            "2d" to ("gesture_other" to "arg"),
        )) {
            assertEquals(
                Notification(kindField.first, mapOf(kindField.second to 0x5A)),
                p.parseNotification(pkt("73 $subtype 5a")),
            )
        }
        assertEquals(
            Notification("battery", mapOf("percent" to 75, "charging" to true)),
            p.parseNotification(pkt("73 0c 4b 01")),
        )
        assertEquals(false, p.parseNotification(pkt("73 0c 4b 00")).fields["charging"])
        // steps 0x000102 = 258, calories 0x0003e8 = 1000 cal -> 1.0 kcal, distance 0x010000 = 65536 m
        val live = p.parseNotification(pkt("73 12 00 01 02 00 03 e8 01 00 00"))
        assertEquals("live_activity", live.kind)
        assertEquals(mapOf<String, Any>("steps" to 258, "kcal" to 1.0, "distance_m" to 65536), live.fields)
        val real = hx("73120004d20100860004e800000000ce")
        assertEquals(mapOf<String, Any>("steps" to 1234, "kcal" to 65.67, "distance_m" to 1256), p.parseNotification(real).fields)
        assertEquals("notification: live_activity (steps=1234, kcal=65.67, distance_m=1256)", p.describe(real))
        val unknown = p.parseNotification(pkt("73 7e"))
        assertEquals(Notification("unknown", mapOf("subtype" to 0x7E)), unknown)
        assertFailsWith<IllegalArgumentException> { p.parseNotification(pkt("03 0c")) }
        assertFailsWith<IllegalArgumentException> { p.parseNotification(hx("730c")) }
    }

    // --- error replies ---

    @Test
    fun isErrorReply() {
        // an opcode >= 0x80 (93, 9e, a0, a1, c3) has no distinct error form: only the low ones are checked
        for (opcode in p.ALLOWED_OPCODES.filter { it < 0x80 }) assertTrue(p.isErrorReply(pkt(opcode or 0x80, 0xee)))
        assertFalse(p.isErrorReply(pkt("03 ee"))) // bit 7 not set
        assertFalse(p.isErrorReply(pkt("83 00"))) // byte 1 not ee
        assertTrue(p.isErrorReply(pkt("9e ee"))) // live heart-rate stream refused
        assertTrue(p.isErrorReply(pkt("e9 ee"))) // measurement session refused
        assertTrue(p.isErrorReply(pkt("ea ee")))
        assertFalse(p.isErrorReply(pkt("ff ee"))) // 0x7f is not an opcode we send
        assertFalse(p.isErrorReply(pkt("88 ee")))
        assertFalse(p.isErrorReply(ByteArray(0)))
        assertFalse(p.isErrorReply(bytes(0x83)))
        assertFalse(p.isErrorReply(null))
        assertTrue(p.isErrorReply(pkt("95 ee")))
        assertTrue(p.isErrorReply(pkt("c3 ee")))
    }

    @Test
    fun isErrorReplyIsOnlyMeaningfulOnTheV1Characteristic() {
        // bc = 3c | 80, so a 16-byte DE5B fragment starting "bc ee" would
        // look like an error reply to 3c (features). The transport routes DE5B notifications
        // before it asks isErrorReply; this pins why it has to.
        val de5bFragment = pkt("bc ee 01 00")
        assertTrue(p.isErrorReply(de5bFragment))
        assertTrue(0x3C in p.ALLOWED_OPCODES)
        assertNull(p.bigDataHeader(de5bFragment)?.takeIf { it.type in p.BIGDATA_KNOWN_TYPES })
    }

    // --- describe ---

    @Test
    fun describe() {
        assertEquals("battery 87% (charging)", p.describe(pkt("03 57 01")))
        assertEquals("battery 87%", p.describe(pkt("03 57 00")))
        assertTrue("temperature" in p.describe(pkt("01 01")))
        assertTrue("hrv" in p.describe(pkt("01 00 00 00 00 00 00 00 00 00 00 00 00 00 30")))
        assertTrue("none" in p.describe(pkt("01")))
        assertEquals("notification: battery (percent=75, charging=True)", p.describe(pkt("73 0c 4b 01")))
        assertEquals(
            "notification: live_activity (steps=258, kcal=0.0, distance_m=0)",
            p.describe(pkt("73 12 00 01 02")),
        )
        assertTrue("unknown subtype 0x7e" in p.describe(pkt("73 7e")))
        assertTrue("packet-size" in p.describe(pkt("2f f1 00 14")))
        assertEquals("error reply to opcode 0x03", p.describe(pkt("83 ee")))
        assertEquals("raw ppg: raw=4660 max=0 min=0 diff=0", p.describe(pkt("a1 02 12 34")))
        assertEquals("error reply to opcode 0x1e", p.describe(pkt("9e ee")))
        assertEquals("unknown opcode 0x88", p.describe(pkt("88 ee")))
        assertEquals("error reply to opcode 0x39", p.describe(pkt("b9 ee")))
    }

    @Test
    fun describeNeverThrowsOnBadInput() {
        assertTrue("malformed" in p.describe(ByteArray(0)))
        assertTrue("malformed" in p.describe(bytes(0x03, 0x57)))
        assertTrue("malformed" in p.describe(ByteArray(20)))
        val bad = pkt("03 57 00").copyOf(15) + bytes(0)
        assertEquals("battery 87% [bad checksum]", p.describe(bad))
        for (op in 0 until 256) {
            for (b1 in listOf(0xee, 0x00, 0x01, 0x02, 0x03, 0xf0, 0xff)) {
                val text = p.describe(pkt(op, b1, 0x01, 0x02, 0x03))
                assertTrue(text.isNotEmpty() && "\n" !in text)
            }
        }
    }

    @Test
    fun describeStep2Replies() {
        assertEquals("hr setting: on, every 5 min", p.describe(pkt("16 01 01 05 05")))
        assertEquals("spo2 setting: off", p.describe(pkt("2c 01 00")))
        assertEquals("temperature setting write acknowledged", p.describe(pkt("3a 03 02 01")))
        assertTrue("unrecognised" in p.describe(pkt("3a 01")))
        assertEquals("heart-rate history: no data", p.describe(pkt("15 ff")))
        assertEquals("activity history: header", p.describe(pkt("43 f0 09 01")))
        assertEquals("HRV history: header", p.describe(pkt("39 00 05 1e")))
        assertEquals("stress history: packet 2", p.describe(pkt("37 02 10 20")))
        assertTrue("8000 steps" in p.describe(pkt("21 01 40 1f 00")))
    }

    // --- names ---

    @Test
    fun ringModelFromName() {
        val cases = listOf(
            "R09_0605" to "R09",
            "COLMI R12_1A2B" to "R12",
            "R12_1A2B" to "R12",
            "R11_1A2B" to "R12",
            "R11C_1A2B" to "R12",
            "R02_1234" to null,
            "r09_0605" to null,
            "COLMI R09_0605" to null,
            "R09" to null,
            "Venu Sq 2" to null,
            "" to null,
            null to null,
            "COLMI Ring 2" to "COLMI",
        )
        for ((name, model) in cases) assertEquals(model, p.ringModelFromName(name), "name $name")
    }

    @Test
    fun ringModelFromHardware() {
        assertEquals("R09", p.ringModelFromHardware("RT09CR2_V3.0"))
        assertEquals("R12", p.ringModelFromHardware("RT11CR_V1.0"))
        assertNull(p.ringModelFromHardware(null))
        assertNull(p.ringModelFromHardware(""))
        assertNull(p.ringModelFromHardware("XYZ"))
    }

    // --- the shape-aware allowlist ---

    private val permittedV1 = listOf(
        "01 26 11 30 09 05 01",
        "03",
        "04 02 0a 47 42",
        "50 55 aa",
        "15 00 0d f1 6a",
        "15 c0 b6 0e 6b", // noon 2026-12-01
        "15 81 43 6d 38", // 946684801: the first second after the floor
        "15 fe ff ff ff",
        "16 01",
        "16 02 01 05",
        "16 02 02 1e",
        "16 02 01 3c",
        "21 01",
        "2c 01",
        "2c 02 00",
        "2c 02 01",
        "36 01",
        "36 02 00",
        "36 02 01",
        "38 01",
        "38 02 00",
        "38 02 01",
        "3a 03 01",
        "3a 03 02 00",
        "3a 03 02 01",
        "37",
        "39 00",
        "39 06",
        "39 0f",
        "37 0f",
        "37 01",
        "43 00 0f 00 5f 01",
        "43 07 0f 00 5f 01",
        "43 0f 0f 00 5f 01",
        "02 04",
        "02 06",
        "0a 01",
        "0a 02 00 00 00 1e aa 41",
        "0a 02 01 01 01 01 50 14",
        "0a 02 00 00 00 78 fa dc",
        "21 02 88 13 00 e0 93 04 b8 0b 00 78 00 e0 01",
        "21 02 64 00 00 10 27 00 64 00 00 05 00 05 00", // every minimum
        "21 02 a0 86 01 40 4b 4c a0 86 01 a0 05 a0 05", // every maximum
        "3b 01 01",
        "3b 02 01",
        "3b 02 01 01",
        "3b 02 01 05",
        "3b 02 01 06",
        "3b 02 01 07",
        "3b 02 01 0a",
        "3c",
        "48",
        "93",
        "9e",
        "a0",
        "77 01 04",
        "77 01 07",
        "77 01 08",
        "77 02",
        "77 03",
        "77 04",
        "77 06",
        "c3 01",
        "c3 02",
    )

    private val forbiddenV1 = listOf(
        // listed opcodes with wrong sub-bytes
        "16 00",
        "16 03",
        "16 02", // write with no state
        "16 02 00 05", // HR uses 01/02, not 00
        "16 02 03 05",
        "16 02 01 00",
        "16 02 01 01",
        "16 02 01 07",
        "16 02 01 41",
        "16 02 01 05 05", // longer record: not permitted
        "16 02 01 05 00 00 00 01",
        "16 01 01",
        "21",
        "21 00",
        "21 02",
        "21 01 01",
        "2c",
        "2c 00",
        "2c 03",
        "2c 05",
        "2c 02 02",
        "2c 02 01 01",
        "2c 01 01",
        "36 00",
        "36 03",
        "36 02 02",
        "36 02 ff",
        "38 03",
        "38 02 02",
        "38 02 01 0a 60", // vendor form; not permitted here
        "3a",
        "3a 01",
        "3a 01 01",
        "3a 02 01",
        "3a 03",
        "3a 03 00",
        "3a 03 03",
        "3a 03 02 02",
        "3a 03 02 01 01",
        "3a 03 01 01",
        "37 00 00 00 00 00 00 00 00 00 00 00 00 00 01",
        "39 ff",
        "39 00 01",
        "39 01 00 00 01",
        "39 01 00 00 00 01",
        "43",
        "43 ff 0f 00 5f 01",
        "43 00 0f 00 5f 00",
        "43 00 0f 00 5f 02",
        "43 00 0f 00 60 01",
        "43 00 0e 00 5f 01",
        "43 00 0f 01 5f 01",
        "43 00 0f 00 5f 01 01",
        "43 00",
        "15 00 00 00 00 01",
        "15 c0 b6 0e 6b 01", // byte [4] must be 0
        "15 00 00 00 00 00 00 00 00 00 00 00 00 00 01",
        "03 01",
        "03 00 00 00 00 00 00 00 00 00 00 00 00 00 01",
        "04",
        "04 02 0a 47 43",
        "04 02 0a 47 42 01",
        "50",
        "50 55 ab",
        "50 55 aa 01",
        "01", // not a date
        "01 26 13 30 09 05 01", // month 13
        "01 26 11 32 09 05 01", // day 32
        "01 26 11 30 24 05 01",
        "01 26 11 30 09 60 01",
        "01 26 11 30 09 05 60",
        "01 2a 11 30 09 05 01", // not BCD
        "01 26 11 30 09 05 01 06",
        // never implemented in this step
        "05 04 01 01 03 05 02",
        "08 01",
        "0a 02",
        "69 01",
        "69 02 01",
        "69 0c 01",
        "a1",
        "a1 01",
        "a1 03",
        "a1 05 01", // a1 05 is permitted only with nothing after it
        "a1 05 00 01",
        "a1 06",
        "a1 04 01",
        "a1 04 04 04",
        "a1 02 02",
        "72",
        "ff 66 66",
        "7f",
        "80",
        "bc 27 01 00 ff 00 ff", // big-data bytes do not belong on V1
    ) + mustRefuseV1

    /** Must-refuse vectors and one packet per forbidden command. */
    private val mustRefuseV1: List<String> get() = listOf(
        "3b 01 00", // sub 0 read
        "3b 01",
        "3b 01 01 01",
        "3b 02 01 02", // mode 2 (HID swipe)
        "3b 02 01 03",
        "3b 02 01 04",
        "3b 02 01 08",
        "3b 02 01 09",
        "3b 02 01 0b",
        "3b 02 01 0a 01", // non-zero [4]
        "3b 02 01 0a 00 01",
        "3b 02 00 01 05", // gesture-function write, sub 0
        "3b 02 02 01",
        "3b 03 01",
        "02 05", // duplicate "on"
        "02 02", // the push itself
        "02 00",
        "02 04 01",
        "c3 01 01", // [2] = 1 disconnects
        "c3 02 01",
        "c3 00",
        "c3 03",
        "77 05",
        "77 00",
        "77 07",
        "77 01",
        "77 01 01",
        "77 01 05",
        "77 01 07 01",
        "77 02 01",
        "0a 02 00 00 00 1e 00 41", // height 0
        "0a 02 00 00 00 1e 4f 41", // height 79
        "0a 02 00 00 00 1e fb 41", // height 251
        "0a 02 00 00 00 1e aa 00", // weight 0
        "0a 02 00 00 00 1e aa 13", // weight 19
        "0a 02 00 00 00 1e aa dd", // weight 221
        "0a 02 00 00 00 00 aa 41", // age 0
        "0a 02 00 00 00 79 aa 41", // age 121
        "0a 02 02 00 00 1e aa 41",
        "0a 02 00 02 00 1e aa 41",
        "0a 02 00 00 02 1e aa 41",
        "0a 02 00 00 00 1e aa 41 01",
        "0a 00",
        "0a 03",
        "0a 01 01",
        "21 02 63 00 00 e0 93 04 b8 0b 00 78 00 e0 01", // steps 99
        "21 02 88 13 00 0f 27 00 b8 0b 00 78 00 e0 01", // calories 9999
        "21 02 88 13 00 e0 93 04 63 00 00 78 00 e0 01", // metres 99
        "21 02 88 13 00 e0 93 04 b8 0b 00 04 00 e0 01", // sport 4 min
        "21 02 88 13 00 e0 93 04 b8 0b 00 78 00 a1 05", // sleep 1441 min
        "21 02 a1 86 01 e0 93 04 b8 0b 00 78 00 e0 01", // steps 100001
        "15", // t = 0 (answers 15 ff)
        "15 80 43 6d 38", // 946684800 itself
        "15 ff ff ff ff", // makes the ring read stack garbage
        "37 10",
        "39 10",
        "43 10 0f 00 5f 01",
        "3c 01",
        "48 01",
        "93 01",
        "9e 01",
        "a0 01",
        "a0 00 00 00 00 00 00 00 00 00 00 00 00 00 01",
        "7c",
        "7c 01",
        "5b",
        "5b 01",
        "10",
        "10 01",
        "9c 9c",
        "9c 00",
        "9c",
        "a1 01",
        "fe",
        "fe 1e",
        "18 01",
        "18 02",
        "0c 01",
        "0d",
        "bf",
        "c0",
        "cd",
        "ce",
        "c7",
        "81",
        "ff 66 66",
        "c6 6c",
        "08 00",
        "08 01",
    )

    private val zeroPayloadOk = setOf(0x03, 0x37, 0x39, 0x3C, 0x48, 0x93, 0x9E, 0xA0)

    @Test
    fun isPermittedV1Accepts() {
        for (body in permittedV1) {
            val packet = pkt(body)
            assertTrue(p.isPermittedV1(packet), body)
            assertBytes(packet, p.makePacket(packet[0].toInt() and 0xFF, packet.copyOfRange(1, 15)))
        }
    }

    @Test
    fun isPermittedV1Rejects() {
        for (body in forbiddenV1) {
            val packet = pkt(body)
            assertFalse(p.isPermittedV1(packet), body)
            assertFailsWith<UnsafeOpcodeException>(body) {
                p.makePacket(packet[0].toInt() and 0xFF, packet.copyOfRange(1, 15))
            }
        }
    }

    @Test
    fun isPermittedV1EveryOpcodeWithZeroPayload() {
        // 37 / 39 with daysAgo 0 and the zero-argument reads are all-zero payloads, and legal.
        // 15 with ts 0 is refused.
        for (opcode in 0 until 256) {
            assertEquals(opcode in zeroPayloadOk, p.isPermittedV1(pkt(opcode)), "opcode $opcode")
        }
        // The live heart-rate opcodes are on the list, but NOT with a zero payload:
        // 1e 00, 69 00 and 6a 00 are not commands this code may send.
        for (opcode in liveOpcodes) {
            assertTrue(opcode in p.ALLOWED_OPCODES)
            assertFalse(p.isPermittedV1(pkt(opcode)))
        }
    }

    @Test
    fun isPermittedV1EveryOpcodeAndFirstByte() {
        // Exhaustive over opcode x first argument byte: only the documented pairs pass.
        // 15 never passes with one byte: its timestamp would be below 2000-01-01.
        val expected = mutableSetOf(0x03 to 0, 0x21 to 1)
        for (op in listOf(0x16, 0x2C, 0x36, 0x38)) expected.add(op to 1)
        for (op in listOf(0x2C, 0x36, 0x38)) expected.add(op to 2) // write "off": <op> 02 00
        for (day in 0..15) {
            expected.add(0x39 to day)
            expected.add(0x37 to day)
        }
        // shake on/off, profile read, the zero-argument reads, sport pause/resume/stop/query, link speed
        expected.addAll(listOf(0x02 to 4, 0x02 to 6, 0x0A to 1, 0x3C to 0, 0x48 to 0, 0x93 to 0, 0x9E to 0, 0xA0 to 0))
        expected.addAll(listOf(0x77 to 2, 0x77 to 3, 0x77 to 4, 0x77 to 6, 0xC3 to 1, 0xC3 to 2))
        // live heart rate: 1e 01 / 1e 02 / 1e 03 and 6a 01 (00 00). Nothing for 69:
        // its two permitted packets need a second byte (69 01 01, 69 01 03).
        expected.addAll(listOf(0x1E to 1, 0x1E to 2, 0x1E to 3, 0x6A to 1))
        // measurement stop for SpO2, stress, HRV, temperature; raw stream on (short form) and off
        expected.addAll(listOf(0x6A to 0x03, 0x6A to 0x08, 0x6A to 0x0A, 0x6A to 0x0B, 0xA1 to 0x04, 0xA1 to 0x02, 0xA1 to 0x05))
        val passed = mutableSetOf<Pair<Int, Int>>()
        for (op in 0 until 256) for (b in 0 until 256) if (p.isPermittedV1(pkt(op, b))) passed.add(op to b)
        assertEquals(expected, passed)
    }

    @Test
    fun isPermittedV1EveryOpcodeAndFirstTwoBytes() {
        // Not in the Python suite: exhaustive over opcode x two argument bytes (16.7 M packets),
        // against an independent statement of the rule.
        var passed = 0
        val packet = ByteArray(16)
        for (op in 0 until 256) for (b1 in 0 until 256) for (b2 in 0 until 256) {
            packet[0] = op.toByte()
            packet[1] = b1.toByte()
            packet[2] = b2.toByte()
            packet[15] = (op + b1 + b2).toByte()
            val expected = when (op) {
                0x15 -> false // ts = b1 + 256 b2 is far below 2000-01-01
                0x50 -> b1 == 0x55 && b2 == 0xaa
                0x03, 0x3C, 0x48, 0x93, 0x9E, 0xA0 -> b1 == 0 && b2 == 0
                0x37, 0x39 -> b1 <= 15 && b2 == 0
                0x02 -> (b1 == 4 || b1 == 6) && b2 == 0
                0x0A -> b1 == 1 && b2 == 0 // a write needs age, height and weight
                0x3B -> (b1 == 1 || b1 == 2) && b2 == 1 // 3b 01 01 read; 3b 02 01 (00) = write "off"
                0x77 -> (b1 in listOf(2, 3, 4, 6) && b2 == 0) || (b1 == 1 && b2 in listOf(4, 7, 8))
                0xC3 -> (b1 == 1 || b1 == 2) && b2 == 0
                0x16, 0x21 -> b1 == 1 && b2 == 0
                0x2C, 0x36, 0x38 -> (b1 == 1 && b2 == 0) || (b1 == 2 && b2 <= 1)
                0x3A -> b1 == 3 && (b2 == 1 || b2 == 2) // 3a 03 02 00 = write "off"
                0x1E -> b1 in 1..3 && b2 == 0
                0x69 -> b1 in listOf(0x01, 0x03, 0x08, 0x0A, 0x0B) && (b2 == 1 || b2 == 3)
                0x6A -> b1 in listOf(0x01, 0x03, 0x08, 0x0A, 0x0B) && b2 == 0
                0xA1 -> (b1 == 0x04 && (b2 == 0x04 || b2 == 0x00)) || ((b1 == 0x02 || b1 == 0x05) && b2 == 0x00)
                else -> false
            }
            if (p.isPermittedV1(packet) != expected) {
                throw AssertionError("op=$op b1=$b1 b2=$b2: expected $expected")
            }
            if (expected) passed++
        }
        // 03 3c 48 93 9e a0: 6, 37 + 39: 32, 50: 1, 16 + 21: 2, 2c/36/38: 9, 3a: 2, 1e: 3,
        // 69: 5 types x 2, 6a: 5 types, a1: 4, 02: 2, 0a: 1, 3b: 2, 77: 7, c3: 2
        assertEquals(6 + 32 + 1 + 2 + 9 + 2 + 3 + 10 + 5 + 4 + 2 + 1 + 2 + 7 + 2, passed)
    }

    @Test
    fun isPermittedV1NeverPassesAnOpcodeOffTheList() {
        for (opcode in (0 until 256).toSet() - allOpcodes) {
            for (body in permittedV1 + livePermitted + measurePermitted + listOf("a1 04 04", "a1 04", "a1 05", "a1 02")) {
                val bytes = hx(body)
                bytes[0] = opcode.toByte()
                assertFalse(p.isPermittedV1(pkt(bytes)))
            }
        }
    }

    // --- live heart rate: exactly six packets ---

    private val livePermitted = listOf("1e 01", "1e 02", "1e 03", "69 01 01", "69 01 03", "6a 01 00 00")

    // on-demand measurements: SpO2 03, stress 08, HRV 0a, temperature 0b (start / continue / stop)
    private val measurePermitted = listOf("03", "08", "0a", "0b").flatMap { listOf("69 $it 01", "69 $it 03", "6a $it 00 00") }

    // every measurement type that is not permitted: 02 blood pressure, 04 fatigue, 05 health
    // check, 06, 07 ECG, 09 blood sugar, 0c and up
    private val notMeasured = listOf(0x02, 0x04, 0x05, 0x06, 0x07, 0x09, 0x0C, 0x0D).map { it.toString(16).padStart(2, '0') }

    private val liveForbidden: List<String> = listOf(
        "1e",
        "1e 00",
        "1e 04",
        "1e 05",
        "1e 33", // another client's keep-alive bug (ASCII "3"); some rings answer 9e ee
        "1e 31",
        "1e 32",
        "1e ff",
        "1e 01 01",
        "1e 02 01",
        "1e 03 01",
        "1e 01 00 01",
        "1e 03 00 00 00 00 00 00 00 00 00 00 00 00 01",
        "69",
        "69 00",
        "69 00 01",
        "69 01", // = 69 01 00, the vendor app's start form: not permitted
        "69 01 00",
        "69 01 02",
        "69 01 04",
        "69 01 25",
        "69 01 ff",
        "69 01 01 01",
        "69 01 03 01",
        "69 01 01 00 01",
        "69 01 01 00 00 00 00 00 00 00 00 00 00 00 01",
        "69 0c 01",
        "69 ff 01",
        "6a",
        "6a 00",
        "6a 00 00 00",
        "6a 02 00 00",
        "6a 04 00 00",
        "6a 09 00 00",
        "6a 0c 00 00",
        "6a 03 01",
        "6a 0a 00 01",
        "6a 01 01",
        "6a 01 03",
        "6a 01 00 01",
        "6a 01 00 00 01",
        "6a 01 00 00 00 00 00 00 00 00 00 00 00 00 01",
        "6b 01",
        "68 01 01",
        "1d 01",
        "1f 01",
    ) +
        notMeasured.flatMap { kind -> listOf("00", "01", "03", "25").map { "69 $kind $it" } } +
        notMeasured.map { kind -> "6a $kind 00 00" } +
        // the permitted types with the vendor app's start forms (00, 25) and other action bytes
        listOf("03", "08", "0a", "0b").flatMap { kind -> listOf("00", "02", "04", "25").map { "69 $kind $it" } }

    @Test
    fun liveHrShapesArePermitted() {
        for (body in livePermitted) {
            val packet = pkt(body)
            assertTrue(p.isPermittedV1(packet), body)
            assertBytes(packet, p.makePacket(packet[0].toInt() and 0xFF, packet.copyOfRange(1, 15)))
            assertTrue(packet.copyOfRange(4, 15).all { it.toInt() == 0 }, body)
        }
    }

    @Test
    fun liveHrNeighboursAreRefused() {
        assertEquals(46 + 32 + 8 + 16, liveForbidden.size)
        for (body in liveForbidden) {
            val packet = pkt(body)
            assertFalse(p.isPermittedV1(packet), body)
            assertFailsWith<UnsafeOpcodeException>(body) {
                p.makePacket(packet[0].toInt() and 0xFF, packet.copyOfRange(1, 15))
            }
        }
    }

    @Test
    fun liveHrOpcodesPassExactlySixPackets() {
        // Exhaustive: every 1e / 69 / 6a packet over two leading argument bytes (and a few
        // third bytes), then every single-byte change of a permitted packet.
        // Six packets are live heart rate; twelve more are the four on-demand measurements.
        assertEquals(6, livePermitted.map { pkt(it).hex() }.toSet().size)
        val permitted = (livePermitted + measurePermitted).map { pkt(it).hex() }.toSet()
        assertEquals(18, permitted.size)
        val passed = mutableSetOf<String>()
        for (op in liveOpcodes) for (a in 0 until 256) for (b in 0 until 256) {
            for (c in listOf(0, 1, 2, 3, 0x25, 0x33, 0xFF)) {
                val packet = pkt(op, a, b, c)
                if (p.isPermittedV1(packet)) passed.add(packet.hex())
            }
        }
        assertEquals(permitted, passed)
        for (goodHex in permitted) {
            val good = hx(goodHex)
            for (index in 1 until 15) for (value in 0 until 256) {
                if ((good[index].toInt() and 0xFF) == value) continue
                val changed = good.copyOf(15)
                changed[index] = value.toByte()
                val packet = pkt(changed)
                assertEquals(packet.hex() in permitted, p.isPermittedV1(packet), packet.hex())
            }
            // and with a correct shape but a wrong checksum
            val bad = good.copyOf()
            bad[15] = (bad[15] + 1).toByte()
            assertFalse(p.isPermittedV1(bad))
        }
    }

    @Test
    fun liveHrBuilders() {
        assertEquals(listOf("1e", "69"), p.LIVE_HR_METHODS)
        assertBytes(hx("1e 01 00 00 00 00 00 00 00 00 00 00 00 00 00 1f"), p.liveHrStart("1e"))
        assertBytes(hx("1e 03 00 00 00 00 00 00 00 00 00 00 00 00 00 21"), p.liveHrContinue("1e"))
        assertBytes(hx("1e 02 00 00 00 00 00 00 00 00 00 00 00 00 00 20"), p.liveHrStop("1e"))
        assertBytes(hx("6901010000000000000000000000006b"), p.liveHrStart("69"))
        assertBytes(hx("6901030000000000000000000000006d"), p.liveHrContinue("69"))
        assertBytes(hx("6a01000000000000000000000000006b"), p.liveHrStop("69"))
        val builders: List<(String?) -> ByteArray> = listOf(p::liveHrStart, p::liveHrContinue, p::liveHrStop)
        val built = p.LIVE_HR_METHODS.flatMap { m -> builders.map { it(m).hex() } }.toSet()
        assertEquals(livePermitted.map { pkt(it).hex() }.toSet(), built)
        assertFalse(pkt("1e 33").hex() in built)
        for (build in builders) {
            for (bad in listOf("auto", "1E", "6a", "a1", "", null)) {
                val e = assertFailsWith<IllegalArgumentException>("method $bad") { build(bad) }
                assertFalse(e is UnsafeOpcodeException)
            }
        }
    }

    @Test
    fun parseLiveHr() {
        assertEquals(LiveHr("1e", 72, null), p.parseLiveHr(pkt("1e 48")))
        assertEquals(LiveHr("1e", 0, null), p.parseLiveHr(pkt("1e 00")))
        assertEquals(LiveHr("69", 72, 0), p.parseLiveHr(pkt("69 01 00 48")))
        assertEquals(LiveHr("69", 0, 0), p.parseLiveHr(pkt("69 01 00 00")))
        assertEquals(LiveHr("69", 0, 1), p.parseLiveHr(pkt("69 01 01 00")))
        assertEquals(LiveHr("69", 80, 2), p.parseLiveHr(pkt("69 01 02 50")))
        assertTrue(LiveHr("1e", 72, null).valid && LiveHr("69", 72, 0).valid)
        assertFalse(LiveHr("1e", 0, null).valid)
        assertFalse(LiveHr("69", 0, 0).valid)
        assertFalse(LiveHr("69", 80, 2).valid) // a value with an error flag is not trusted
        // Only a plausible value is a heart rate: the same bounds as protocol.py (20..250).
        assertEquals(20 to 250, LiveHr.MIN_BPM to LiveHr.MAX_BPM)
        for ((bpm, valid) in listOf(1 to false, 3 to false, 19 to false, 20 to true, 250 to true, 251 to false, 255 to false)) {
            assertEquals(valid, LiveHr("1e", bpm, null).valid, "1e $bpm")
            assertEquals(valid, LiveHr("69", bpm, 0).valid, "69 $bpm")
            assertFalse(LiveHr("69", bpm, 1).valid)
        }
        // an echoed keep-alive (1e 03) parses, but is not a heart rate
        val echoed = Protocol.parseLiveHr(Protocol.liveHrContinue("1e"))
        assertEquals(LiveHr("1e", 3, null), echoed)
        assertFalse(echoed!!.valid)
        for (other in listOf("69 03 00 62", "69 0a 00 2e", "6a 01", "9e ee", "e9 ee", "03 57", "15 00 18 05")) {
            assertNull(p.parseLiveHr(pkt(other)), other)
        }
        for (junk in listOf(ByteArray(0), bytes(0x1e, 0x48), ByteArray(20), null)) assertNull(p.parseLiveHr(junk))
        assertEquals("", p.liveHrErrorText(null))
        assertEquals("", p.liveHrErrorText(0))
        assertEquals("worn incorrectly", p.liveHrErrorText(1))
        assertEquals("temporary error", p.liveHrErrorText(2))
        assertEquals("error 7", p.liveHrErrorText(7))
    }

    @Test
    fun describeLiveHr() {
        assertEquals("live heart rate: 72 bpm", p.describe(pkt("1e 48")))
        assertEquals("live heart rate: not locked yet", p.describe(pkt("1e 00")))
        assertEquals("heart-rate measurement: 72 bpm", p.describe(pkt("69 01 00 48")))
        assertEquals("heart-rate measurement: still measuring", p.describe(pkt("69 01 00 00")))
        assertEquals("heart-rate measurement: worn incorrectly", p.describe(pkt("69 01 01 00")))
        assertEquals("heart-rate measurement: temporary error", p.describe(pkt("69 01 02 00")))
        assertEquals("measurement reply (type 0x02)", p.describe(pkt("69 02 00 62")))
        assertEquals("measurement stop reply", p.describe(pkt("6a 01")))
        assertEquals("error reply to opcode 0x1e", p.describe(pkt("9e ee")))
        assertEquals("error reply to opcode 0x69", p.describe(pkt("e9 ee")))
    }

    @Test
    fun isPermittedV1RejectsBadFraming() {
        val good = p.batteryRequest()
        assertFalse(p.isPermittedV1(good.copyOf(15)))
        assertFalse(p.isPermittedV1(good + bytes(0)))
        assertFalse(p.isPermittedV1(good.copyOf(15) + bytes(0x04))) // bad checksum
        assertFalse(p.isPermittedV1(ByteArray(0)))
        assertFalse(p.isPermittedV1(null))
        // a permitted packet with any one checksum bit flipped is refused
        for (body in permittedV1 + livePermitted) {
            val packet = pkt(body)
            for (bit in 0 until 8) {
                val changed = packet.copyOf()
                changed[15] = (changed[15].toInt() xor (1 shl bit)).toByte()
                assertFalse(p.isPermittedV1(changed))
            }
        }
    }

    @Test
    fun isPermittedV2Table() {
        // the three legacy constants are unchanged
        assertBytes(hx("bc 27 01 00 ff 00 ff"), p.BIGDATA_SLEEP)
        assertBytes(hx("bc 2a 01 00 ff 00 ff"), p.BIGDATA_SPO2)
        assertBytes(hx("bc 25 01 00 3e 81 02"), p.BIGDATA_TEMPERATURE)
        // every frame of the enumerable table, plus 41 / 43 samples, with its CRC
        val samples = listOf(
            "bc410400002400000000", // 41 since 0
            "bc410400b8d76c960e6b", // 41 since 0x6b0e966c
            "bc4305002933076c960e6b", // 43 type 7 start 0x6b0e966c
        ).map { hx(it) }
        assertEquals(samples.map { it.hex() }, listOf(big(0x41, ByteArray(4)), big(0x41, hx("6c960e6b")), big(0x43, hx("076c960e6b"))).map { it.hex() })
        for (data in v2Enumerable.map { hx(it) } + samples) {
            assertTrue(p.isPermittedV2(data), data.hex())
            assertTrue(p.bigDataCrcOk(data))
            assertFalse(p.isPermittedV1(data))
            assertFalse(p.isPermittedV2(data + bytes(0)))
            assertFalse(p.isPermittedV2(data.copyOf(data.size - 1)))
            for (i in data.indices) {
                for (bit in 0 until 8) {
                    val changed = data.copyOf()
                    changed[i] = (changed[i].toInt() xor (1 shl bit)).toByte()
                    // a flip may land on another permitted shape (25 <-> 27 differ in one bit)
                    assertEquals(changed.hex() in v2Enumerable, p.isPermittedV2(changed), changed.hex())
                }
            }
        }
        // 41 and 43 accept any u32 (with the right CRC); 43 only types 1..238
        for (since in listOf(0L, 1L, 0x6b0e966cL, 0xFFFFFFFFL)) {
            val le = ByteArray(4) { ((since shr (8 * it)) and 0xFF).toByte() }
            assertTrue(p.isPermittedV2(big(0x41, le)))
            for (type in 0..255) assertEquals(type in 1..238, p.isPermittedV2(big(0x43, bytes(type) + le)), "43 type $type")
        }
        // every other command with every 1-byte payload is refused
        for (cmd in 0 until 256) for (b in 0 until 256) {
            val frame = big(cmd, bytes(b))
            assertEquals(frame.hex() in v2Enumerable, p.isPermittedV2(frame), frame.hex())
        }
    }

    /** Every permitted DE5B request whose payload can be enumerated (11, 12, 25, 27, 2a, 5a). */
    private val v2Enumerable: Set<String> = buildSet {
        for (d in 0..15) {
            add(big(0x11, bytes(d)).hex())
            add(big(0x12, bytes(d)).hex())
        }
        for (d in 0..6) add(big(0x25, bytes(d)).hex())
        for (d in (0..6) + 0xFF) {
            add(big(0x27, bytes(d)).hex())
            add(big(0x27, bytes(d, 0x01)).hex())
        }
        for (d in listOf(0, 1, 2, 0xFF)) add(big(0x2A, bytes(d)).hex())
        add(big(0x5A, bytes(0x01)).hex())
        add(big(0x5A, bytes(0x03)).hex())
    }

    @Test
    fun bigDataConstantsCannotBeAlteredByACaller() {
        val copy = p.BIGDATA_SLEEP
        copy[1] = 0x26
        assertBytes(hx("bc 27 01 00 ff 00 ff"), p.BIGDATA_SLEEP)
        assertFalse(p.isPermittedV2(copy))
        assertTrue(p.isPermittedV2(p.BIGDATA_SLEEP))
    }

    @Test
    fun isPermittedV2Rejects() {
        for (data in listOf(
            "bc 2c 01 00 ff 00 ff", // alarms
            "bc 26 01 00 bf 40 00", // may delete temperature data
            "bc 30 00 00 ff ff",
            // must-refuse vectors
            "bc 25 01 00 fe 82 07", // 25 07: 8 frames can be lost
            "bc 25 01 00 ff 00 ff", // 25 ff
            big(0x5A, bytes(0x02)).hex(), // identity write + reset
            big(0x5A, bytes(0x04)).hex(), // identity erase
            big(0x5A, bytes(0x00)).hex(),
            big(0x2A, bytes(0x03)).hex(),
            big(0x11, bytes(0x10)).hex(),
            big(0x12, bytes(0x10)).hex(),
            big(0x41, bytes(0, 0, 0)).hex(), // 41 with len 3
            big(0x41, bytes(0, 0, 0, 0, 0)).hex(),
            big(0x43, bytes(0x00, 0x6c, 0x96, 0x0e, 0x6b)).hex(), // type 0
            big(0x43, bytes(0xEF, 0x6c, 0x96, 0x0e, 0x6b)).hex(), // type 239
            big(0x43, bytes(0x07, 0x6c, 0x96, 0x0e)).hex(),
            big(0x27, bytes(0x07)).hex(),
            big(0x27, bytes(0x00, 0x02)).hex(),
            big(0x27, bytes(0x00, 0x01, 0x00)).hex(),
            "bc 11 01 00 bf 41 00", // bad CRC
            "bc 27 02 00 81 81 ff 01", // bad CRC
            big(0x62, bytes(0, 0, 0, 0)).hex(), // raw flash
            big(0x60, bytes(0)).hex(),
            big(0x61, bytes(0)).hex(),
            big(0x63, bytes(0)).hex(),
            big(0x01, ByteArray(0)).hex(), // OTA
            big(0x02, ByteArray(9)).hex(),
            big(0x05, ByteArray(0)).hex(),
            big(0x07, ByteArray(0)).hex(),
            big(0x30, bytes(0)).hex(), // touch panel
            big(0x34, bytes(0)).hex(),
            big(0x5B, bytes(0)).hex(),
            big(0x2C, bytes(0)).hex(),
            big(0x3E, bytes(0)).hex(), // a reply type, never a request
            big(0x42, bytes(0)).hex(),
            big(0x12, ByteArray(12)).hex(), // longer than 12 bytes
            "bc 77 02 00 00 00 00 00",
            "bc 01 00 00 ff ff", // OTA
            "bc",
            "",
            "03 00 00 00 00 00 00 00 00 00 00 00 00 00 00 03",
        )) {
            assertFalse(p.isPermittedV2(hx(data)), data)
        }
        assertFalse(p.isPermittedV2(null))
    }

    // --- request builders ---

    @Test
    fun hrHistoryRequestMidnightAsUtc() {
        // Gadgetbridge issue 7301 capture: 2026-11-09 -> 15 00 0D F1 6A ... 7D
        assertBytes(hx("15 00 0d f1 6a 00 00 00 00 00 00 00 00 00 00 7d"), p.hrHistoryRequest(d(2026, 11, 9)))
        assertBytes(hx("15 80 bb ef 6a"), p.hrHistoryRequest(d(2026, 11, 8)).copyOf(5))
    }

    @Test
    fun hrHistoryRequestTodayUsesNow() {
        val day = d(2026, 11, 10)
        val now = kotlinx.datetime.LocalDateTime(2026, 11, 10, 16, 27, 56, 123_456_000)
        val midnight = p.hrHistoryRequest(day)
        assertBytes(midnight, p.hrHistoryRequest(day, now)) // flag off: always midnight
        assertBytes(midnight, p.hrHistoryRequest(day, todayUsesNow = true)) // no now given
        // same capture: today at 16:27:56 local -> 15 0C 46 F3 6A ... C4
        assertBytes(
            hx("15 0c 46 f3 6a 00 00 00 00 00 00 00 00 00 00 c4"),
            p.hrHistoryRequest(day, now, todayUsesNow = true),
        )
        // a past day never uses now
        val past = d(2026, 11, 9)
        assertBytes(p.hrHistoryRequest(past), p.hrHistoryRequest(past, now, todayUsesNow = true))
    }

    @Test
    fun hrHistoryRequestRejectsOutOfRange() {
        assertFailsWith<IllegalArgumentException> { p.hrHistoryRequest(d(1969, 12, 31)) }
        assertFailsWith<IllegalArgumentException> { p.hrHistoryRequest(d(2200, 1, 1)) }
    }

    @Test
    fun historyRequestsMatchTheDocs() {
        assertBytes(hx("43 00 0f 00 5f 01 00 00 00 00 00 00 00 00 00 b2"), p.activityHistoryRequest(0))
        assertBytes(hx("43 07 0f 00 5f 01"), p.activityHistoryRequest(7).copyOf(6))
        assertBytes(hx("37 00 00 00 00 00 00 00 00 00 00 00 00 00 00 37"), p.stressHistoryRequest())
        assertBytes(hx("39 01 00 00 00 00 00 00 00 00 00 00 00 00 00 3a"), p.hrvHistoryRequest(1))
        assertBytes(hx("39 06 00 00 00"), p.hrvHistoryRequest(6).copyOf(5))
        assertBytes(pkt("21 01"), p.goalsReadRequest())
        for (bad in listOf(-1, 16, 255)) assertFailsWith<IllegalArgumentException> { p.activityHistoryRequest(bad) }
        for (bad in listOf(-1, 16, 255)) assertFailsWith<IllegalArgumentException> { p.hrvHistoryRequest(bad) }
        for (bad in listOf(-1, 16, 255)) assertFailsWith<IllegalArgumentException> { p.stressHistoryRequest(bad) }
    }

    @Test
    fun settingReadRequests() {
        assertBytes(pkt("16 01"), p.settingReadRequest(SettingKind.HR))
        assertBytes(pkt("2c 01"), p.settingReadRequest(SettingKind.SPO2))
        assertBytes(pkt("36 01"), p.settingReadRequest(SettingKind.STRESS))
        assertBytes(pkt("38 01"), p.settingReadRequest(SettingKind.HRV))
        assertBytes(pkt("3a 03 01"), p.settingReadRequest(SettingKind.TEMPERATURE))
        assertEquals(listOf("hr", "spo2", "stress", "hrv", "temperature"), SettingKind.entries.map { it.key })
    }

    @Test
    fun settingWriteRequests() {
        assertBytes(pkt("16 02 01 05"), p.settingWriteRequest(SettingKind.HR, true))
        assertBytes(
            hx("16 02 01 05 00 00 00 00 00 00 00 00 00 00 00 1e"),
            p.settingWriteRequest(SettingKind.HR, true, 5),
        )
        assertBytes(pkt("16 02 01 3c"), p.settingWriteRequest(SettingKind.HR, true, 60))
        assertBytes(pkt("16 02 02 1e"), p.settingWriteRequest(SettingKind.HR, false))
        assertBytes(pkt("16 02 02 0a"), p.settingWriteRequest(SettingKind.HR, false, 10))
        assertBytes(pkt("2c 02 01"), p.settingWriteRequest(SettingKind.SPO2, true))
        assertBytes(pkt("2c 02 00"), p.settingWriteRequest(SettingKind.SPO2, false))
        assertBytes(pkt("36 02 01"), p.settingWriteRequest(SettingKind.STRESS, true))
        assertBytes(pkt("36 02 00"), p.settingWriteRequest(SettingKind.STRESS, false))
        assertBytes(pkt("38 02 01"), p.settingWriteRequest(SettingKind.HRV, true))
        assertBytes(pkt("38 02 00"), p.settingWriteRequest(SettingKind.HRV, false))
        assertBytes(pkt("3a 03 02 01"), p.settingWriteRequest(SettingKind.TEMPERATURE, true))
        assertBytes(pkt("3a 03 02 00"), p.settingWriteRequest(SettingKind.TEMPERATURE, false))
    }

    @Test
    fun settingWriteBadArguments() {
        for (minutes in listOf(0, 1, 4, 7, 61, 65, 120, -5)) {
            assertFailsWith<IllegalArgumentException> { p.settingWriteRequest(SettingKind.HR, true, minutes) }
        }
        // no interval for this kind
        assertFailsWith<IllegalArgumentException> { p.settingWriteRequest(SettingKind.SPO2, true, 5) }
    }

    @Test
    fun everyBuilderOutputIsPermitted() {
        val packets = mutableListOf<ByteArray>()
        for (kind in SettingKind.entries) {
            packets += p.settingReadRequest(kind)
            packets += p.settingWriteRequest(kind, true)
            packets += p.settingWriteRequest(kind, false)
        }
        for (m in 5..60 step 5) packets += p.settingWriteRequest(SettingKind.HR, true, m)
        for (day in 0 until 8) packets += p.activityHistoryRequest(day)
        for (day in 0 until 7) packets += p.hrvHistoryRequest(day)
        packets += p.stressHistoryRequest()
        packets += p.goalsReadRequest()
        packets += p.batteryRequest()
        packets += p.phoneNameRequest()
        packets += p.findDeviceRequest()
        for (day in 23..30) packets += p.hrHistoryRequest(d(2026, 11, day))
        for (m in p.LIVE_HR_METHODS) packets += listOf(p.liveHrStart(m), p.liveHrContinue(m), p.liveHrStop(m))
        for (k in MeasureKind.entries) packets += listOf(p.measureStart(k), p.measureContinue(k), p.measureStop(k))
        packets += listOf(p.rawOn(), p.rawOn(short = true), p.rawStop(), p.rawOff())
        for (packet in packets) {
            assertTrue(packet.size == 16 && p.verifyPacket(packet))
            assertTrue(p.isPermittedV1(packet))
            assertTrue((packet[0].toInt() and 0xFF) in p.ALLOWED_OPCODES)
        }
    }

    // --- setting and goal replies ---

    @Test
    fun parseSettingReplyHr() {
        val packet = pkt("16 01 02 1e 05") // new RT09CR2 ring: off, 30 min
        assertEquals(SettingState(SettingKind.HR, false, 30, packet.hex(), "read"), p.parseSettingReply(packet))
        val on = p.parseSettingReply(pkt("16 01 01 05 05"))
        assertEquals(SettingState(SettingKind.HR, true, 5, pkt("16 01 01 05 05").hex(), "read"), on)
        val ack = p.parseSettingReply(pkt("16 02 01 00"))
        assertEquals("write", ack.action)
        assertNull(ack.intervalMinutes)
    }

    @Test
    fun parseSettingReplyOnOff() {
        for ((op, kind) in listOf("2c" to SettingKind.SPO2, "36" to SettingKind.STRESS, "38" to SettingKind.HRV)) {
            val on = p.parseSettingReply(pkt("$op 01 01"))
            assertEquals(SettingState(kind, true, null, pkt("$op 01 01").hex(), "read"), on)
            val off = p.parseSettingReply(pkt("$op 01 00"))
            assertFalse(off.enabled)
            assertEquals(pkt("$op 01 00").hex(), off.rawHex)
            assertEquals("write", p.parseSettingReply(pkt("$op 02 01")).action)
            assertEquals("unknown", p.parseSettingReply(pkt("$op 07 01")).action)
        }
    }

    @Test
    fun parseSettingReplyTemperature() {
        val on = p.parseSettingReply(pkt("3a 03 01 01"))
        assertEquals(SettingState(SettingKind.TEMPERATURE, true, null, pkt("3a 03 01 01").hex(), "read"), on)
        assertFalse(p.parseSettingReply(pkt("3a 03 01 00")).enabled)
        assertEquals("write", p.parseSettingReply(pkt("3a 03 02 01")).action)
        assertFailsWith<IllegalArgumentException> { p.parseSettingReply(pkt("3a 01 01 01")) }
    }

    @Test
    fun parseSettingReplyBadInput() {
        for (bad in listOf(pkt("03 01 01"), pkt("96 ee"), pkt("16 01 01").copyOf(10), ByteArray(0), null)) {
            assertFailsWith<IllegalArgumentException> { p.parseSettingReply(bad) }
        }
    }

    @Test
    fun parseGoals() {
        // steps 8000 = 0x001f40, calories 300, distance 5000 m, sport 30 min, sleep 480 min
        val packet = pkt("21 01 40 1f 00 2c 01 00 88 13 00 1e 00 e0 01")
        assertEquals(Goals(8000, 300, 5000, 30, 480, packet.hex()), p.parseGoals(packet))
        assertFailsWith<IllegalArgumentException> { p.parseGoals(pkt("03 01")) }
        assertFailsWith<IllegalArgumentException> { p.parseGoals(packet.copyOf(8)) }
    }

    // --- big data ---

    @Test
    fun bigDataHeader() {
        assertEquals(BigDataHeader(0x25, 1, 0x813E), p.bigDataHeader(p.BIGDATA_TEMPERATURE))
        assertEquals(BigDataHeader(0x2A, 0, 0xFFFF), p.bigDataHeader(hx("bc 2a 00 00 ff ff")))
        assertNull(p.bigDataHeader(hx("bc 2a 00 00 ff"))) // too short
        assertNull(p.bigDataHeader(hx("bd 2a 00 00 ff ff")))
        assertNull(p.bigDataHeader(ByteArray(0)))
        assertNull(p.bigDataHeader(null))
    }

    @Test
    fun bigDataCrcOk() {
        val frame = big(0x2A, ByteArray(49) { it.toByte() })
        assertTrue(p.bigDataCrcOk(frame))
        assertTrue(p.bigDataCrcOk(hx("bc 2a 00 00 ff ff"))) // empty reply from a new ring
        assertTrue(p.bigDataCrcOk(hx("bc 25 02 00 81 b8 00 1e"))) // empty temperature day (RT09CR2)
        assertFalse(p.bigDataCrcOk(frame.copyOf(frame.size - 1))) // truncated
        assertFalse(p.bigDataCrcOk(frame.copyOf(frame.size - 1) + bytes(0xff))) // corrupted
        assertFalse(p.bigDataCrcOk(bytes(0) + frame.copyOfRange(1, frame.size)))
        assertFalse(p.bigDataCrcOk(ByteArray(0)))
        assertFalse(p.bigDataCrcOk(null))
    }

    @Test
    fun assemblerSingleAndSplitFrames() {
        val frame = big(0x27, ByteArray(100) { it.toByte() })
        val asm = BigDataAssembler()
        assertBytes(frame, asm.feed(frame))
        assertFalse(asm.pending)
        // the same frame in 20-byte notifications
        val parts = frame.toList().chunked(20).map { it.toByteArray() }
        val results = parts.map { asm.feed(it) }
        assertTrue(results.dropLast(1).all { it == null })
        assertBytes(frame, results.last())
        assertFalse(asm.pending)
        assertEquals(emptyList(), asm.warnings)
        // and it is ready for the next one
        assertBytes(hx("bc 2a 00 00 ff ff"), asm.feed(hx("bc 2a 00 00 ff ff")))
    }

    @Test
    fun assemblerHeaderSplitAcrossNotifications() {
        val frame = big(0x25, bytes(0x00, 0x1e) + ByteArray(48))
        val asm = BigDataAssembler()
        assertNull(asm.feed(frame.copyOf(3)))
        assertTrue(asm.pending)
        assertBytes(frame, asm.feed(frame.copyOfRange(3, frame.size)))
    }

    @Test
    fun assemblerRestartsOnNewHeaderMidFrame() {
        val first = big(0x2A, ByteArray(98))
        val second = big(0x25, bytes(0x00, 0x1e) + ByteArray(48) { (it + 1).toByte() })
        val asm = BigDataAssembler()
        assertNull(asm.feed(first.copyOf(20)))
        assertNull(asm.feed(second.copyOf(20))) // new header: the unfinished frame is dropped
        assertBytes(second, asm.feed(second.copyOfRange(20, second.size)))
        assertEquals(1, asm.warnings.size)
        assertTrue("restarting" in asm.warnings[0])
    }

    @Test
    fun assemblerDoesNotRestartOnDataThatMerelyStartsWithBc() {
        // a continuation fragment whose first data byte is 0xbc (e.g. 38.8 C)
        val payload = ByteArray(14) + bytes(0xbc, 0x30, 0x31, 0x32, 0x33, 0x34, 0x35) + ByteArray(20)
        val frame = big(0x25, payload)
        val asm = BigDataAssembler()
        assertNull(asm.feed(frame.copyOf(20)))
        assertBytes(frame, asm.feed(frame.copyOfRange(20, frame.size)))
        assertEquals(emptyList(), asm.warnings)
    }

    @Test
    fun assemblerIgnoresGarbageAndKeepsFollowingFrame() {
        val asm = BigDataAssembler()
        assertNull(asm.feed(ByteArray(0)))
        assertNull(asm.feed(null))
        assertNull(asm.feed(hx("01 02 03"))) // no header: dropped
        assertFalse(asm.pending)
        assertEquals(1, asm.warnings.size)
        val a = big(0x2A, ByteArray(10))
        val b = big(0x25, bytes(0x00, 0x1e))
        assertBytes(a, asm.feed(a + b.copyOf(4))) // two frames run together
        assertTrue(asm.pending)
        assertBytes(b, asm.feed(b.copyOfRange(4, b.size)))
        assertBytes(a, asm.feed(a + bytes(1, 2))) // trailing junk is dropped with a warning
        assertFalse(asm.pending)
        assertEquals(2, asm.warnings.size)
    }

    @Test
    fun assemblerDropsAbsurdLengthAndReset() {
        val asm = BigDataAssembler()
        assertNull(asm.feed(hx("bc 27 ff ff 00 00 01 02")))
        assertFalse(asm.pending)
        assertTrue(asm.warnings.isNotEmpty())
        asm.feed(hx("bc 27 10 00 00 00"))
        assertTrue(asm.pending)
        asm.reset()
        assertFalse(asm.pending)
    }

    @Test
    fun toHexMatchesPython() {
        assertEquals("00ff10ab", p.toHex(bytes(0x00, 0xff, 0x10, 0xab)))
        assertContentEquals(bytes(0x00, 0xff, 0x10, 0xab), hx("00ff10ab"))
    }

    // --- builders: exact bytes ---

    @Test
    fun spec05V1BuilderVectors() {
        val cases = listOf(
            p.tapModeReadRequest() to "3b01010000000000000000000000003d",
            p.tapModeWriteRequest(0) to "3b02010000000000000000000000003e",
            p.tapModeWriteRequest(1) to "3b02010100000000000000000000003f",
            p.tapModeWriteRequest(5) to "3b020105000000000000000000000043",
            p.tapModeWriteRequest(6) to "3b020106000000000000000000000044",
            p.tapModeWriteRequest(7) to "3b020107000000000000000000000045",
            p.tapModeWriteRequest(0x0A) to "3b02010a000000000000000000000048",
            p.shakeRequest(true) to "02040000000000000000000000000006",
            p.shakeRequest(false) to "02060000000000000000000000000008",
            p.todayTotalsRequest() to "48000000000000000000000000000048",
            p.hwStatusRequest() to "a00000000000000000000000000000a0",
            p.firmwareVersionRequest() to "93000000000000000000000000000093",
            p.modelRequest() to "9e00000000000000000000000000009e",
            p.featuresRequest() to "3c00000000000000000000000000003c",
            p.profileReadRequest() to "0a01000000000000000000000000000b",
            p.profileWriteRequest(Profile(0, 0, 0, 30, 170, 65)) to "0a020000001eaa410000000000000015",
            p.goalsWriteRequest(Goals(5000, 300000, 3000, 120, 480, "")) to "2102881300e09304b80b007800e00151",
            p.linkSpeedRequest(true) to "c30100000000000000000000000000c4",
            p.linkSpeedRequest(false) to "c30200000000000000000000000000c5",
            p.sportRequest(SportCommand.START, 7) to "7701070000000000000000000000007f",
            p.sportRequest(SportCommand.PAUSE) to "77020000000000000000000000000079",
            p.sportRequest(SportCommand.RESUME) to "7703000000000000000000000000007a",
            p.sportRequest(SportCommand.STOP) to "7704000000000000000000000000007b",
            p.sportRequest(SportCommand.QUERY) to "7706000000000000000000000000007d",
            p.hrHistoryNoonRequest(d(2026, 12, 1)) to "15c0b60e6b0000000000000000000004",
            p.stressHistoryRequest(15) to "370f0000000000000000000000000046",
            p.hrvHistoryRequest(15) to "390f0000000000000000000000000048",
            p.activityHistoryRequest(15) to "430f0f005f01000000000000000000c1",
            p.stressHistoryRequest(0) to "37000000000000000000000000000037",
        )
        for ((packet, expected) in cases) {
            assertEquals(expected, packet.hex())
            assertTrue(p.isPermittedV1(packet), expected)
        }
        assertEquals(p.stressHistoryRequest().hex(), p.stressHistoryRequest(0).hex())
    }

    @Test
    fun spec05V1BuildersRefuseWhatTheAllowListRefuses() {
        for (mode in (0..255) - setOf(0, 1, 5, 6, 7, 0x0A)) {
            assertFailsWith<UnsafeOpcodeException>("mode $mode") { p.tapModeWriteRequest(mode) }
        }
        for (type in (0..255) - setOf(4, 7, 8)) {
            assertFailsWith<UnsafeOpcodeException>("type $type") { p.sportRequest(SportCommand.START, type) }
        }
        assertFailsWith<IllegalArgumentException> { p.sportRequest(SportCommand.STOP, 7) }
        assertFailsWith<UnsafeOpcodeException> { p.profileWriteRequest(Profile(0, 0, 0, 30, 0, 65)) } // height 0
        assertFailsWith<UnsafeOpcodeException> { p.profileWriteRequest(Profile(0, 0, 0, 0, 170, 65)) } // age 0
        assertFailsWith<UnsafeOpcodeException> { p.profileWriteRequest(Profile(0, 0, 0, 30, 170, 0)) } // weight 0
        assertFailsWith<UnsafeOpcodeException> { p.profileWriteRequest(Profile(2, 0, 0, 30, 170, 65)) }
        assertFailsWith<UnsafeOpcodeException> { p.profileWriteRequest(Profile(0, 0, 0, 30, 300, 65)) }
        assertFailsWith<UnsafeOpcodeException> { p.goalsWriteRequest(Goals(99, 300000, 3000, 120, 480, "")) }
        assertFailsWith<UnsafeOpcodeException> { p.goalsWriteRequest(Goals(5000, 300000, 3000, 4, 480, "")) }
        assertFailsWith<UnsafeOpcodeException> { p.goalsWriteRequest(Goals(-1, 300000, 3000, 120, 480, "")) }
        // a minute goal of 0 (unknown: 21 01 cannot read them) is sent as the firmware default
        assertEquals(
            p.goalsWriteRequest(Goals(5000, 300000, 3000, 120, 480, "")).hex(),
            p.goalsWriteRequest(Goals(5000, 300000, 3000, 0, 0, "")).hex(),
        )
        assertFailsWith<IllegalArgumentException> { p.hrHistoryNoonRequest(d(1999, 12, 31)) }
        assertFailsWith<IllegalArgumentException> { p.hrHistoryNoonRequest(d(2200, 1, 1)) }
        assertEquals("15", p.hrHistoryNoonRequest(d(2000, 1, 1)).hex().take(2)) // noon is after the floor
    }

    @Test
    fun spec05V2BuilderVectors() {
        val sleep = listOf("bc270200c0700001", "bc270200c1e00101", "bc270200c1100201", "bc270200c0800301",
            "bc270200c2b00401", "bc270200c3200501", "bc270200c3d00601")
        for (d in 0..6) assertEquals(sleep[d], p.sleepRequest(d, naps = true).hex())
        assertEquals("bc2702008180ff01", p.sleepRequest(0xFF, naps = true).hex())
        assertEquals("bc270100ff00ff", p.sleepRequest(0xFF, naps = false).hex())
        assertEquals(p.BIGDATA_SLEEP.hex(), p.sleepRequest(0xFF, naps = false).hex())
        val temperature = listOf("bc250100bf4000", "bc2501007e8001", "bc2501003e8102", "bc250100ff4103",
            "bc250100be8304", "bc2501007f4305", "bc2501003f4206")
        for (d in 0..6) assertEquals(temperature[d], p.temperatureRequest(d).hex())
        assertEquals(p.BIGDATA_TEMPERATURE.hex(), p.temperatureRequest(2).hex())
        val spo2 = mapOf(0 to "bc2a0100bf4000", 1 to "bc2a01007e8001", 2 to "bc2a01003e8102", 0xFF to "bc2a0100ff00ff")
        for ((d, hex) in spo2) assertEquals(hex, p.spo2Request(d).hex())
        val crcs = listOf("bf4000", "7e8001", "3e8102", "ff4103", "be8304", "7f4305", "3f4206", "fe8207",
            "be8608", "7f4609", "3f470a", "fe870b", "bf450c", "7e850d", "3e840e", "ff440f")
        for (d in 0..15) {
            assertEquals("bc110100" + crcs[d], p.sleepRecordRequest(d).hex())
            assertEquals("bc120100" + crcs[d], p.hourlyActivityRequest(d).hex())
        }
        assertEquals("bc410400002400000000", p.workoutListRequest(0).hex())
        assertEquals("bc410400b8d76c960e6b", p.workoutListRequest(0x6b0e966cL).hex())
        assertEquals("bc4305002933076c960e6b", p.workoutHrRequest(7, 0x6b0e966cL).hex())
        assertEquals("bc5a01007e8001", p.identityRequest(1).hex())
        assertEquals("bc5a0100ff4103", p.identityRequest(3).hex())
    }

    @Test
    fun spec05V2BuildersRefuse() {
        assertFailsWith<IllegalArgumentException> { p.temperatureRequest(7) }
        assertFailsWith<IllegalArgumentException> { p.temperatureRequest(0xFF) }
        assertFailsWith<IllegalArgumentException> { p.sleepRequest(7, naps = false) }
        assertFailsWith<IllegalArgumentException> { p.spo2Request(3) }
        assertFailsWith<IllegalArgumentException> { p.sleepRecordRequest(16) }
        assertFailsWith<IllegalArgumentException> { p.hourlyActivityRequest(-1) }
        assertFailsWith<IllegalArgumentException> { p.workoutListRequest(-1) }
        assertFailsWith<IllegalArgumentException> { p.workoutListRequest(0x1_0000_0000L) }
        assertFailsWith<UnsafeOpcodeException> { p.workoutHrRequest(0, 1) }
        assertFailsWith<UnsafeOpcodeException> { p.workoutHrRequest(239, 1) }
        for (sub in (0..255) - setOf(1, 3)) assertFailsWith<UnsafeOpcodeException> { p.identityRequest(sub) }
        // makeBigData itself refuses every forbidden command
        for (cmd in listOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x07, 0x30, 0x31, 0x32, 0x33, 0x34, 0x5B, 0x60, 0x61, 0x62, 0x63)) {
            assertFailsWith<UnsafeOpcodeException> { p.makeBigData(cmd, ByteArray(0)) }
            assertFailsWith<UnsafeOpcodeException> { p.makeBigData(cmd, bytes(0)) }
        }
        assertFailsWith<UnsafeOpcodeException> { p.makeBigData(0x5A, bytes(0x02)) }
        assertFailsWith<UnsafeOpcodeException> { p.makeBigData(0x5A, bytes(0x04)) }
        assertFailsWith<UnsafeOpcodeException> { p.makeBigData(0x25, bytes(0x07)) }
        assertFailsWith<UnsafeOpcodeException> { p.makeBigData(0x12, ByteArray(6)) }
        assertFailsWith<UnsafeOpcodeException> { p.makeBigData(-1, bytes(0)) }
        assertFailsWith<UnsafeOpcodeException> { p.makeBigData(0x111, bytes(0)) }
    }

    @Test
    fun workoutLocalStartIsUtcPlus8EpochMinus3() {
        // raw = local secs since 2000 + 946656000 (+3 s at save): 2026-12-01 10:00:00 local
        val localSince1970 = LocalTimes.toSeconds(dt(2026, 12, 1, 10, 0, 0))
        val raw = localSince1970 - 28800 + 3
        assertEquals(dt(2026, 12, 1, 10, 0, 0), p.workoutLocalStart(raw))
    }

    @Test
    fun spec05BuildersAreAllPermittedAndOnTheirOwnCharacteristic() {
        val v1 = mutableListOf(
            p.shakeRequest(true), p.shakeRequest(false), p.profileReadRequest(), p.tapModeReadRequest(),
            p.featuresRequest(), p.todayTotalsRequest(), p.firmwareVersionRequest(), p.modelRequest(),
            p.hwStatusRequest(), p.linkSpeedRequest(true), p.linkSpeedRequest(false),
        )
        for (m in p.TAP_MODES) v1 += p.tapModeWriteRequest(m)
        for (t in p.SPORT_TYPES) v1 += p.sportRequest(SportCommand.START, t)
        for (c in SportCommand.entries - SportCommand.START) v1 += p.sportRequest(c)
        for (day in 0..15) {
            v1 += p.activityHistoryRequest(day)
            v1 += p.hrvHistoryRequest(day)
            v1 += p.stressHistoryRequest(day)
        }
        for (day in 1..30) v1 += p.hrHistoryNoonRequest(d(2026, 11, day))
        for (packet in v1) {
            assertTrue(p.isPermittedV1(packet), packet.hex())
            assertFalse(p.isPermittedV2(packet), packet.hex())
        }
        val v2 = mutableListOf<ByteArray>()
        for (d in 0..15) {
            v2 += p.sleepRecordRequest(d)
            v2 += p.hourlyActivityRequest(d)
        }
        for (d in 0..6) v2 += p.temperatureRequest(d)
        for (d in (0..6) + 0xFF) {
            v2 += p.sleepRequest(d, true)
            v2 += p.sleepRequest(d, false)
        }
        for (d in listOf(0, 1, 2, 0xFF)) v2 += p.spo2Request(d)
        v2 += listOf(p.workoutListRequest(0), p.workoutHrRequest(1, 0), p.workoutHrRequest(238, 0xFFFFFFFFL))
        v2 += listOf(p.identityRequest(1), p.identityRequest(3))
        for (frame in v2) {
            assertTrue(p.isPermittedV2(frame), frame.hex())
            assertFalse(p.isPermittedV1(frame), frame.hex())
        }
    }

    @Test
    fun spec05OpcodeConstants() {
        assertEquals(listOf(0x02, 0x0A, 0x3B, 0x3C, 0x48, 0x77, 0x78, 0x93, 0x9E, 0xA0, 0xC3), listOf(
            p.OP_SHAKE, p.OP_PROFILE, p.OP_GESTURE, p.OP_FEATURES, p.OP_TODAY, p.OP_SPORT, p.OP_SPORT_STATUS,
            p.OP_FW_VERSION, p.OP_MODEL, p.OP_HW_STATUS, p.OP_LINK_SPEED,
        ))
        assertEquals(listOf(0x11, 0x12, 0x3E, 0x41, 0x42, 0x43, 0x44, 0x45, 0x5A), listOf(
            p.BIGDATA_TYPE_SLEEP_RECORD, p.BIGDATA_TYPE_HOURLY, p.BIGDATA_TYPE_NAPS, p.BIGDATA_TYPE_WORKOUTS_REQ,
            p.BIGDATA_TYPE_WORKOUTS, p.BIGDATA_TYPE_WORKOUT_HR_REQ, p.BIGDATA_TYPE_WORKOUT_HR_HEAD,
            p.BIGDATA_TYPE_WORKOUT_HR_CHUNK, p.BIGDATA_TYPE_IDENTITY,
        ))
        assertEquals(0xB6, p.PAYLOAD_SIZE_BULK_MIN)
        assertEquals(setOf(0x25, 0x27, 0x2A, 0x3E, 0x11, 0x12, 0x42, 0x44, 0x45, 0x5A, 0x41, 0x43), p.BIGDATA_KNOWN_TYPES)
        assertFalse(p.OP_SPORT_STATUS in p.ALLOWED_OPCODES) // receive only
    }

    // --- assembler: expected types ---

    @Test
    fun assemblerRestartsOnlyForAnExpectedType() {
        val long = big(0x12, ByteArray(289) { 1 })
        val lookalike = big(0x11, ByteArray(10)) // bc 11 0a 00 ... inside a 12 payload
        val a = BigDataAssembler()
        a.expected = setOf(0x12)
        assertNull(a.feed(long.copyOfRange(0, 100)))
        assertNull(a.feed(lookalike.copyOfRange(0, 16))) // not an expected type: continuation bytes
        assertTrue(a.warnings.isEmpty())
        // same thing between exchanges: 11 is a known type, so it restarts
        val b = BigDataAssembler()
        assertNull(b.feed(long.copyOfRange(0, 100)))
        assertNull(b.feed(lookalike.copyOfRange(0, 8)))
        assertTrue(b.warnings.single().contains("restarting"))
        // a status frame of the request command restarts when the request is expected
        val c = BigDataAssembler()
        c.expected = setOf(0x41, 0x42)
        assertNull(c.feed(big(0x42, ByteArray(50)).copyOfRange(0, 20)))
        val status = big(0x41, bytes(0x01))
        assertEquals(status.hex(), c.feed(status)?.hex())
    }
}
