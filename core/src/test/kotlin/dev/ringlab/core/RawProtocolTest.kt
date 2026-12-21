package dev.ringlab.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Raw sensor stream (a1) and on-demand measurements (69 / 6a for SpO2, stress, HRV,
 * temperature): a port of the protocol part of tools/ringlab/tests/test_raw.py, plus
 * the golden parity test on a synthetic raw session (made-up values, decoded by the Python tool).
 */
class RawProtocolTest {
    private val p = Protocol

    private val on = p.rawOn()
    private val onShort = p.rawOn(short = true)
    private val off = p.rawOff()
    private val stop = p.rawStop()
    private val types = mapOf(MeasureKind.SPO2 to 0x03, MeasureKind.STRESS to 0x08, MeasureKind.HRV to 0x0A, MeasureKind.TEMPERATURE to 0x0B)

    private fun h2(value: Int): String = value.toString(16).padStart(2, '0')

    /** Every 16-byte body the validator gained in this step, and nothing else. */
    private val newShapes: Set<String> = setOf("a1 04 04", "a1 04", "a1 05", "a1 02") +
        types.values.flatMap { t -> listOf("69 ${h2(t)} 01", "69 ${h2(t)} 03", "6a ${h2(t)} 00 00") }

    // fakering.py's example frames
    private val rawAccel = hx("a10312030b0d170400000000000000ec")
    private val rawPpg = hx("a10229812acd29c1010c01000000003c")
    private val rawSpo2 = pkt(0xA1, 0x01, 0x30, 0x39, 0xAA, 5, 0xBB, 7, 0xCC, 9)
    // an a1 05 frame as the ring sends it (with data after the 05): received, never a legal command
    private val rawExtra = pkt(0xA1, 0x05, 0x01, 0x02, 0x03)

    // --- builders ---

    @Test
    fun rawBuildersAreTheDocumentedPackets() {
        assertEquals("a10404000000000000000000000000a9", on.hex())
        assertEquals("a10400000000000000000000000000a5", onShort.hex())
        assertEquals("a10200000000000000000000000000a3", off.hex())
        assertEquals("a10500000000000000000000000000a6", stop.hex()) // the real raw-mode stop
        assertEquals(on.hex(), p.rawOn(false).hex())
    }

    @Test
    fun measureBuildersAreTheDocumentedPackets() {
        assertEquals(listOf("spo2", "stress", "hrv", "temperature"), MeasureKind.entries.map { it.key })
        assertEquals(types, MeasureKind.entries.associateWith { it.type })
        assertEquals("6903010000000000000000000000006d", p.measureStart(MeasureKind.SPO2).hex())
        assertEquals("690a0100000000000000000000000074", p.measureStart(MeasureKind.HRV).hex())
        assertEquals("690a0300000000000000000000000076", p.measureContinue(MeasureKind.HRV).hex())
        assertEquals("690b0100000000000000000000000075", p.measureStart(MeasureKind.TEMPERATURE).hex())
        for ((kind, code) in types) {
            assertEquals(pkt(0x69, code, 0x01).hex(), p.measureStart(kind).hex())
            assertEquals(pkt(0x69, code, 0x03).hex(), p.measureContinue(kind).hex())
            assertEquals(pkt(0x6A, code).hex(), p.measureStop(kind).hex())
        }
        // Python refuses unknown names with ValueError; here the type is an enum and a name maps to it or to nothing
        for (bad in listOf("hr", "heart_rate", "bp", "ecg", "blood_sugar", "SPO2", "all", "", null)) {
            assertNull(MeasureKind.fromKey(bad), "$bad")
        }
        for (kind in MeasureKind.entries) assertEquals(kind, MeasureKind.fromKey(kind.key))
    }

    @Test
    fun everyBuilderOutputIsANewShapeAndAllNewShapesHaveABuilder() {
        val built = mutableSetOf(on.hex(), onShort.hex(), off.hex(), stop.hex())
        for (kind in MeasureKind.entries) {
            built += listOf(p.measureStart(kind).hex(), p.measureContinue(kind).hex(), p.measureStop(kind).hex())
        }
        assertEquals(newShapes.map { pkt(it).hex() }.toSet(), built)
        assertEquals(16, built.size)
        for (text in built) {
            val packet = hx(text)
            assertTrue(p.isPermittedV1(packet))
            assertTrue(packet.copyOfRange(4, 15).all { it.toInt() == 0 })
        }
    }

    // --- the accept / reject matrix ---

    @Test
    fun a1EverySubByte() {
        // a1 <sub> <second>: only 04 04, 04 00, 05 00 and 02 00 pass, over all 256 x 256 pairs.
        val passed = mutableSetOf<Pair<Int, Int>>()
        for (sub in 0 until 256) for (second in 0 until 256) {
            if (p.isPermittedV1(pkt(0xA1, sub, second))) passed.add(sub to second)
        }
        assertEquals(setOf(0x04 to 0x04, 0x04 to 0x00, 0x05 to 0x00, 0x02 to 0x00), passed)
        // 01 / 03 are notification subtypes, never commands; nor are the other subs
        for (sub in listOf(0x00, 0x01, 0x03, 0x06, 0xEE, 0xFF)) {
            assertFalse(p.isPermittedV1(pkt(0xA1, sub)))
            assertFailsWith<UnsafeOpcodeException> { p.makePacket(0xA1, bytes(sub)) }
        }
        // a1 05 is the stop, but ONLY with nothing after it: the ring's own a1 05 frames carry data
        assertTrue(p.isPermittedV1(pkt(0xA1, 0x05)))
        assertEquals(pkt(0xA1, 0x05).hex(), p.rawStop().hex())
        for (tail in listOf(bytes(0x05, 0x01), bytes(0x05, 0x00, 0x01), bytes(0x05, 0x01, 0x02, 0x03), bytes(0x05, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x01))) {
            assertFalse(p.isPermittedV1(pkt(bytes(0xA1) + tail)), tail.hex())
            assertFailsWith<UnsafeOpcodeException> { p.makePacket(0xA1, tail) }
        }
        assertFalse(p.isPermittedV1(rawExtra))
    }

    @Test
    fun op69And6aEveryTypeWithTheListedActionBytes() {
        val allowedTypes = setOf(0x01, 0x03, 0x08, 0x0A, 0x0B) // 01 = heart rate, from the live step
        for (kind in 0 until 256) {
            for (action in listOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x25)) {
                val want = kind in allowedTypes && (action == 0x01 || action == 0x03)
                assertEquals(want, p.isPermittedV1(pkt(0x69, kind, action)), "69 $kind $action")
                // the stop is 6a <type> 00 00: any action byte after the type makes it something else
                assertEquals(kind in allowedTypes && action == 0, p.isPermittedV1(pkt(0x6A, kind, action)), "6a $kind $action")
            }
        }
        // named, so a slip in the set above cannot hide them
        for (kind in listOf(0x02, 0x04, 0x05, 0x06, 0x07, 0x09, 0x0C, 0x0D, 0x10, 0x25, 0x7F, 0xFF, 0x00)) {
            for (packet in listOf(pkt(0x69, kind, 0x01), pkt(0x69, kind, 0x03), pkt(0x6A, kind))) {
                assertFalse(p.isPermittedV1(packet), packet.hex())
                assertFailsWith<UnsafeOpcodeException>(packet.hex()) {
                    p.makePacket(packet[0].toInt() and 0xFF, packet.copyOfRange(1, 15))
                }
            }
        }
    }

    @Test
    fun newShapesPassAndAnyChangedByteIsRefused() {
        val everything = (newShapes + setOf("69 01 01", "69 01 03", "6a 01 00 00")).map { pkt(it).hex() }.toSet()
        for (body in newShapes.sorted()) {
            val good = pkt(body)
            assertTrue(p.isPermittedV1(good), body)
            assertEquals(good.hex(), p.makePacket(good[0].toInt() and 0xFF, good.copyOfRange(1, 15)).hex())
            for (index in 1 until 15) { // every argument byte, the trailing ones included
                for (value in 0 until 256) {
                    if ((good[index].toInt() and 0xFF) == value) continue
                    val changed = good.copyOf(15)
                    changed[index] = value.toByte()
                    val packet = pkt(changed)
                    assertEquals(packet.hex() in everything, p.isPermittedV1(packet), packet.hex())
                }
            }
            val badSum = good.copyOf()
            badSum[15] = (badSum[15] + 1).toByte()
            assertFalse(p.isPermittedV1(badSum)) // wrong checksum
            assertFalse(p.isPermittedV1(good.copyOf(15)))
            assertFalse(p.isPermittedV1(good + bytes(0)))
        }
    }

    @Test
    fun trailingNonZeroBytesAreRefused() {
        for (body in newShapes.sorted()) {
            val base = hx(body)
            for (position in base.size until 14) {
                val full = base.copyOf(14)
                full[position] = 0x01
                val packet = pkt(full)
                // (a1 04 + 04 at the next byte would be the long "on" form, but 01 is written here: never legal)
                assertEquals(packet.hex() == on.hex(), p.isPermittedV1(packet), packet.hex())
            }
        }
    }

    @Test
    fun everythingPreviouslyForbiddenIsStillForbidden() {
        for (body in listOf(
            // 3c and 48 left this list on purpose: they are permitted as zero-argument reads
            "05", "05 04 01", "08", "08 01", "0a", "0a 02", "72", "7f", "7f 01 02", "80", "ff", "ff 66 66",
            "a0 04 04", "a2 02", "21 a1", "1e 33", "69 01 00", "69 01 25",
        )) {
            assertFalse(p.isPermittedV1(pkt(body)), body)
        }
        for (op in listOf(0x05, 0x08, 0x72, 0x7F, 0x80, 0xFF)) { // 0a (profile) is permitted now
            assertFalse(op in p.ALLOWED_OPCODES)
            for (a in 0 until 256) {
                assertFalse(p.isPermittedV1(pkt(op, a)))
                assertFalse(p.isPermittedV1(pkt(op, a, 0x04)))
            }
        }
        assertFalse(p.isPermittedV2(on))
        assertFalse(p.isPermittedV2(p.measureStart(MeasureKind.SPO2)))
    }

    @Test
    fun theWholeA1And69And6aSpaceOverThreeArgumentBytesPassesExactlyTheListedPackets() {
        // Not in the Python suite: every a1 / 69 / 6a packet over three leading argument bytes
        // (3 x 16.7 M), against an independent statement of the rule.
        val measured = setOf(0x01, 0x03, 0x08, 0x0A, 0x0B)
        val packet = ByteArray(16)
        var passed = 0
        for (op in listOf(0xA1, 0x69, 0x6A)) {
            packet[0] = op.toByte()
            for (b1 in 0 until 256) for (b2 in 0 until 256) for (b3 in 0 until 256) {
                packet[1] = b1.toByte()
                packet[2] = b2.toByte()
                packet[3] = b3.toByte()
                packet[15] = (op + b1 + b2 + b3).toByte()
                val expected = b3 == 0 && when (op) {
                    0xA1 -> (b1 == 0x04 && (b2 == 0x04 || b2 == 0x00)) || ((b1 == 0x02 || b1 == 0x05) && b2 == 0x00)
                    0x69 -> b1 in measured && (b2 == 0x01 || b2 == 0x03)
                    else -> b1 in measured && b2 == 0x00
                }
                if (p.isPermittedV1(packet) != expected) throw AssertionError("op=$op $b1 $b2 $b3: expected $expected")
                if (expected) passed++
            }
        }
        assertEquals(4 + 10 + 5, passed)
    }

    // --- parsers ---

    @Test
    fun parseRawAccelBothDecodesOnTheExampleFrame() {
        val sample = assertNotNull(p.parseRaw(rawAccel))
        assertEquals("accel", sample.kind)
        assertEquals("a10312030b0d170400000000000000ec", sample.hex)
        val f = sample.fields
        assertEquals(listOf(372, 291, 189), listOf(f["x12"], f["y12"], f["z12"]))
        assertEquals(listOf(372 / 512.0, 291 / 512.0, 189 / 512.0), listOf(f["gx12"], f["gy12"], f["gz12"]))
        assertTrue(abs(f.getValue("mag12").toDouble() - 0.994) < 0.0005)
        // the same six bytes as three signed 16-bit big-endian values, in byte order
        assertEquals(listOf(0x1203, 0x0B0D, 0x1704), listOf(f["x16"], f["y16"], f["z16"]))
        val expected = sqrt((0x1203 * 0x1203 + 0x0B0D * 0x0B0D + 0x1704 * 0x1704).toDouble())
        assertTrue(abs(f.getValue("mag16").toDouble() - expected) < 1e-9)
        assertEquals(listOf("x12", "y12", "z12", "gx12", "gy12", "gz12", "mag12", "x16", "y16", "z16", "mag16"), f.keys.toList())
    }

    @Test
    fun parseRawAccelSigns() {
        // 12-bit: Y = [2],[3]; Z = [4],[5]; X = [6],[7]; raw = (hi << 4) | (lo & 0x0f), sign bit = bit 11
        var f = p.parseRaw(pkt(0xA1, 0x03, 0xFF, 0x0F, 0x80, 0x00, 0x7F, 0x0F))!!.fields
        assertEquals(listOf(-1, -2048, 2047), listOf(f["y12"], f["z12"], f["x12"]))
        assertEquals(listOf(-1 / 512.0, -4.0, 2047 / 512.0), listOf(f["gy12"], f["gz12"], f["gx12"]))
        assertEquals(listOf(-241, -32768, 0x7F0F), listOf(f["x16"], f["y16"], f["z16"]))
        // the upper nibble of a low byte is ignored by the 12-bit decode, used by the 16-bit one
        f = p.parseRaw(pkt(0xA1, 0x03, 0x00, 0xF1, 0x00, 0x00, 0x00, 0x00))!!.fields
        assertEquals(1, f["y12"])
        assertEquals(0x00F1, f["x16"])
        // a ring lying flat: one axis at -1 g
        f = p.parseRaw(pkt(0xA1, 0x03, 0x00, 0x00, 0xE0, 0x00, 0x00, 0x00))!!.fields
        assertEquals(listOf(0, 0, -512), listOf(f["x12"], f["y12"], f["z12"]))
        assertEquals(1.0, f["mag12"])
        assertEquals(listOf(0, -8192, 0), listOf(f["x16"], f["y16"], f["z16"]))
        assertEquals(8192.0, f["mag16"])
        // the extreme vector does not overflow
        f = p.parseRaw(pkt(0xA1, 0x03, 0x80, 0x00, 0x80, 0x00, 0x80, 0x00))!!.fields
        assertTrue(abs(f.getValue("mag16").toDouble() - 32768 * sqrt(3.0)) < 1e-6)
        assertEquals(8192, p.ACCEL_16BIT_COUNTS_PER_G)
    }

    @Test
    fun parseRawPpgSpo2Unknown() {
        var sample = p.parseRaw(rawPpg)!!
        assertEquals("ppg", sample.kind)
        assertEquals(mapOf<String, Number>("raw" to 0x2981, "max" to 0x2ACD, "min" to 0x29C1, "diff" to 0x010C), sample.fields)
        sample = p.parseRaw(rawSpo2)!!
        assertEquals("spo2", sample.kind)
        assertEquals(mapOf<String, Number>("raw" to 12345, "b5" to 5, "b7" to 7, "b9" to 9), sample.fields)
        for (sub in listOf(0x00, 0x04, 0x05, 0x06, 0xEE, 0xFF)) {
            sample = p.parseRaw(pkt(0xA1, sub, 1, 2, 3))!!
            assertEquals("unknown", sample.kind)
            assertEquals(mapOf<String, Number>("sub" to sub), sample.fields)
            assertEquals(pkt(0xA1, sub, 1, 2, 3).hex(), sample.hex)
        }
        assertEquals(listOf("spo2", "ppg", "accel", "unknown"), p.RAW_KINDS)
        for (other in listOf(pkt(0x1E, 70), pkt(0x69, 0x03, 0, 97), pkt(0x21, 0x01), pkt(0xA0, 0x03), pkt(0x03, 87))) {
            assertNull(p.parseRaw(other))
        }
        for (junk in listOf(ByteArray(0), bytes(0xA1, 0x03), ByteArray(20), null)) assertNull(p.parseRaw(junk))
    }

    @Test
    fun parseMeasure() {
        val m = p.parseMeasure(pkt(0x69, 0x03, 0, 97, 0x11, 0x22, 0x34, 0x12, 0x55))!!
        assertEquals(Measure(MeasureKind.SPO2, 0, 97, "1122341255000000000000", 0x1234), m)
        assertEquals(22, m.tailHex.length) // bytes 4..14
        assertTrue(m.plausible)
        assertEquals(97.0, m.display)
        assertEquals(Measure(MeasureKind.HRV, 0, 46, "00".repeat(11), 0), p.parseMeasure(pkt(0x69, 0x0A, 0, 46)))
        assertEquals(2, p.parseMeasure(pkt(0x69, 0x08, 2, 30))!!.error)
        val temp = p.parseMeasure(pkt(0x69, 0x0B, 0, 154))!!
        assertEquals(MeasureKind.TEMPERATURE, temp.kind)
        assertTrue(abs(temp.display!! - 35.4) < 1e-9 && temp.plausible)
        val zero = p.parseMeasure(pkt(0x69, 0x0A, 0, 0, 0, 0, 0x20, 0x03))!!
        assertEquals(0, zero.value)
        assertNull(zero.display)
        assertFalse(zero.plausible)
        assertEquals(800, zero.ibiMs)
        // plausibility: an error flag, a zero and out-of-range values are not results
        assertFalse(p.parseMeasure(pkt(0x69, 0x03, 1, 97))!!.plausible)
        assertFalse(p.parseMeasure(pkt(0x69, 0x03, 0, 50))!!.plausible)
        assertFalse(p.parseMeasure(pkt(0x69, 0x03, 0, 101))!!.plausible)
        assertFalse(p.parseMeasure(pkt(0x69, 0x08, 0, 101))!!.plausible)
        assertFalse(p.parseMeasure(pkt(0x69, 0x0A, 0, 255))!!.plausible)
        assertFalse(p.parseMeasure(pkt(0x69, 0x0B, 0, 3))!!.plausible) // 20.3 C is not a finger
        assertTrue(p.parseMeasure(pkt(0x69, 0x0B, 0, 50))!!.plausible) // 25.0 C
        // not measurements of these four kinds
        for (other in listOf(
            pkt(0x69, 0x01, 0, 72), pkt(0x69, 0x02, 0, 120), pkt(0x69, 0x07, 0, 1), pkt(0x69, 0x09, 0, 1),
            pkt(0x69, 0x0C, 0, 1), pkt(0xE9, 0xEE), pkt(0x6A, 0x03), pkt(0x1E, 70), pkt(0xA1, 0x03),
        )) {
            assertNull(p.parseMeasure(other), other.hex())
        }
        for (junk in listOf(ByteArray(0), bytes(0x69, 0x03), ByteArray(20), null)) assertNull(p.parseMeasure(junk))
        assertTrue(abs(p.measureValue(MeasureKind.TEMPERATURE, 154) - 35.4) < 1e-9)
        assertEquals(46.0, p.measureValue(MeasureKind.HRV, 46))
        assertEquals(
            listOf("97 %", "42", "46 ms", "35.4 C"),
            listOf(MeasureKind.SPO2 to 97, MeasureKind.STRESS to 42, MeasureKind.HRV to 46, MeasureKind.TEMPERATURE to 154)
                .map { (k, v) -> p.formatMeasureValue(k, v) },
        )
        // every temperature byte prints like Python's f"{raw / 10 + 20:.1f}"
        for (raw in 0 until 256) {
            assertEquals("${20 + raw / 10}.${raw % 10} C", p.formatMeasureValue(MeasureKind.TEMPERATURE, raw), "raw $raw")
        }
    }

    @Test
    fun parseLiveHrStillOnlyTakesType01() {
        assertEquals(LiveHr("69", 72, 0), p.parseLiveHr(pkt(0x69, 0x01, 0, 72)))
        for (code in listOf(0x03, 0x08, 0x0A, 0x0B, 0x02, 0x07)) assertNull(p.parseLiveHr(pkt(0x69, code, 0, 72)))
        assertNull(p.parseLiveHr(rawAccel))
    }

    @Test
    fun describeRawAndMeasurements() {
        assertEquals("raw accel: 12-bit x=+0.727 y=+0.568 z=+0.369 |g|=0.994; 16-bit 4611 2829 5892", p.describe(rawAccel))
        assertEquals("raw ppg: raw=10625 max=10957 min=10689 diff=268", p.describe(rawPpg))
        assertEquals("raw spo2: raw=12345 b5=5 b7=7 b9=9", p.describe(rawSpo2))
        assertEquals("raw stream: unknown subtype 0x05", p.describe(rawExtra))
        assertEquals("spo2 measurement: 97 %", p.describe(pkt(0x69, 0x03, 0, 97)))
        assertEquals("stress measurement: 42", p.describe(pkt(0x69, 0x08, 0, 42)))
        assertEquals("hrv measurement: 46 ms", p.describe(pkt(0x69, 0x0A, 0, 46)))
        assertEquals("temperature measurement: 35.4 C", p.describe(pkt(0x69, 0x0B, 0, 154)))
        assertEquals("hrv measurement: still measuring", p.describe(pkt(0x69, 0x0A, 0, 0)))
        assertEquals("spo2 measurement: worn incorrectly", p.describe(pkt(0x69, 0x03, 1, 0)))
        assertEquals("measurement reply (type 0x07)", p.describe(pkt(0x69, 0x07, 0, 1)))
        assertEquals("heart-rate measurement: 72 bpm", p.describe(pkt(0x69, 0x01, 0, 72)))
    }

    @Test
    fun a1EeIsDescribedAsAmbiguousAndNeverAsPlainGoals() {
        val reply = pkt(0xA1, 0xEE)
        assertEquals("error reply to the raw stream (a1) or to opcode 0x21 (same bytes)", p.describe(reply))
        assertEquals("error reply to opcode 0x69", p.describe(pkt(0xE9, 0xEE)))
        assertEquals("error reply to opcode 0x1e", p.describe(pkt(0x9E, 0xEE)))
        assertTrue(p.isErrorReply(reply))
    }

    @Test
    fun fixedFormatsLikePython() {
        assertEquals("+0.727", p.fixed(372 / 512.0, 3, plus = true))
        assertEquals("-0.078", p.fixed(-40 / 512.0, 3, plus = true)) // -0.078125
        assertEquals("+0.062", p.fixed(32 / 512.0, 3, plus = true)) // 0.0625 exactly: half goes to even
        assertEquals("+0.188", p.fixed(96 / 512.0, 3, plus = true)) // 0.1875 exactly: half goes to even
        assertEquals("+0.000", p.fixed(0.0, 3, plus = true))
        assertEquals("-4.000", p.fixed(-4.0, 3, plus = true))
        assertEquals("1.000", p.fixed(0.9996, 3))
        assertEquals("97", p.fixed(97.0, 0))
    }

    // --- golden: a synthetic raw session, decoded by the Python tool ---

    @Test
    fun goldenRaw1EveryPacketDecodesExactlyAsThePythonToolDecodedIt() {
        val stream = assertNotNull(javaClass.getResourceAsStream("/golden/raw1.json"), "golden/raw1.json is missing")
        val doc: JsonObject = Json.parseToJsonElement(stream.use { it.readBytes().decodeToString() }).jsonObject
        assertEquals("RT09CR2_V3.0", doc.getValue("hardware").jsonPrimitive.content)
        assertEquals("R09", p.ringModelFromHardware(doc.getValue("hardware").jsonPrimitive.content))
        // what the Python tool sent in that session is what the Kotlin builders build
        assertEquals(
            listOf(on.hex(), off.hex(), off.hex()),
            doc.getValue("raw_tx").jsonArray.map { it.jsonPrimitive.content },
        )
        val packets = doc.getValue("packets").jsonArray
        val counts = sortedMapOf<String, Int>()
        var fieldsCompared = 0
        for (element in packets) {
            val golden = element.jsonObject
            val hex = golden.getValue("hex").jsonPrimitive.content
            val sample = assertNotNull(p.parseRaw(hx(hex)), hex)
            assertEquals(hex, sample.hex)
            assertEquals(golden.getValue("kind").jsonPrimitive.content, sample.kind, hex)
            val fields = golden.getValue("fields").jsonObject
            assertEquals(fields.keys.toList(), sample.fields.keys.toList(), hex) // same names, same order
            for ((name, value) in fields) {
                val got = sample.fields.getValue(name)
                val text = value.jsonPrimitive.content
                if ('.' in text || 'e' in text) {
                    assertTrue(got is Double, "$hex $name should be a float")
                    assertEquals(value.jsonPrimitive.double, got.toDouble(), "$hex $name") // bit for bit
                } else {
                    assertTrue(got is Int, "$hex $name should be an int")
                    assertEquals(value.jsonPrimitive.int, got.toInt(), "$hex $name")
                }
                fieldsCompared++
            }
            assertEquals(golden.getValue("describe").jsonPrimitive.content, p.describe(hx(hex)), hex)
            counts[sample.kind] = (counts[sample.kind] ?: 0) + 1
        }
        assertEquals(125, packets.size)
        assertEquals(mapOf("accel" to 31, "ppg" to 31, "spo2" to 33, "unknown" to 30), counts.toMap())
        assertEquals(doc.getValue("counts").jsonObject.mapValues { it.value.jsonPrimitive.int }.toSortedMap().toMap(), counts.toMap())
        assertEquals(33 * 4 + 31 * 4 + 31 * 11 + 30, fieldsCompared)
        // The synthetic session starts at rest: the 16-bit vector is ~1 g at 8192 counts/g
        val accel = packets.map { it.jsonObject }.filter { it.getValue("kind").jsonPrimitive.content == "accel" }
            .map { p.parseRaw(hx(it.getValue("hex").jsonPrimitive.content))!! }
        val first = accel.first()
        assertEquals(listOf(1713, -4486, 6607), listOf(first.int("x16"), first.int("y16"), first.int("z16")))
        assertTrue(abs(first.double("mag16")!! / p.ACCEL_16BIT_COUNTS_PER_G - 0.997) < 0.001)
    }
}
