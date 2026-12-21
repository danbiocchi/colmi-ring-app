package dev.ringlab.core

import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of tools/ringlab/tests/test_history.py: decoders against reply packets
 * built by hand from the protocol notes (plus a few real bytes from public captures).
 */
class HistoryTest {
    private val today = d(2026, 11, 30)

    private fun epochSeconds(year: Int, month: Int, day: Int, h: Int = 0, m: Int = 0, s: Int = 0): Int =
        (LocalDate(year, month, day).toEpochDays() * 86400 + h * 3600 + m * 60 + s).toInt()

    private fun le32(value: Int): IntArray = IntArray(4) { (value shr (8 * it)) and 0xFF }

    // --- heart rate ---

    /** Full reply to a 15 request: header, packet 1 (ts + 9 values), then 13 per packet. */
    private fun hrPackets(day: LocalDate, values: Map<Int, Int>, interval: Int = 5, count: Int = 24): MutableList<ByteArray> {
        val ts = (day.toEpochDays() * 86400).toInt()
        val slots = IntArray(9 + 13 * (count - 2)) { values[it] ?: 0 }
        val packets = mutableListOf(pkt(0x15, 0x00, count, interval))
        packets.add(pkt(0x15, 0x01, *le32(ts), *slots.copyOfRange(0, 9)))
        for (seq in 2 until count) {
            val start = 9 + 13 * (seq - 2)
            packets.add(pkt(0x15, seq, *slots.copyOfRange(start, start + 13)))
        }
        return packets
    }

    @Test
    fun hrFullDay() {
        val day = d(2026, 11, 29)
        val packets = hrPackets(day, mapOf(0 to 61, 8 to 58, 9 to 57, 21 to 55, 22 to 70, 150 to 88, 287 to 64))
        assertEquals(24, packets.size)
        val c = HrDayCollector(day)
        for (packet in packets.dropLast(1)) {
            c.feed(packet)
            assertFalse(c.done)
        }
        c.feed(packets.last())
        assertTrue(c.done && !c.empty)
        assertEquals(emptyList(), c.warnings)
        val samples = c.samples()
        assertTrue(samples.all { it.metric == "hr" && it.durationS == 300 })
        assertEquals(
            mapOf(
                dt(2026, 11, 29, 0, 0) to 61.0,
                dt(2026, 11, 29, 0, 40) to 58.0, // last value of packet 1
                dt(2026, 11, 29, 0, 45) to 57.0, // first value of packet 2
                dt(2026, 11, 29, 1, 45) to 55.0, // last value of packet 2
                dt(2026, 11, 29, 1, 50) to 70.0, // first value of packet 3
                dt(2026, 11, 29, 12, 30) to 88.0,
                dt(2026, 11, 29, 23, 55) to 64.0,
            ),
            byStart(samples),
        )
        assertEquals(samples.map { it.start }.sorted(), samples.map { it.start })
    }

    @Test
    fun hrStaleFutureSlotsDropped() {
        val now = dt(2026, 11, 30, 10, 2)
        val values = mapOf(0 to 60, 120 to 72, 121 to 99, 200 to 111, 287 to 123) // 120 = 10:00, 121 = 10:05
        var c = feedAll(HrDayCollector(today, now), hrPackets(today, values))
        assertTrue(c.done)
        assertEquals(mapOf(dt(2026, 11, 30, 0, 0) to 60.0, dt(2026, 11, 30, 10, 0) to 72.0), byStart(c.samples()))
        // without `now` nothing can be dropped
        c = feedAll(HrDayCollector(today), hrPackets(today, values))
        assertEquals(5, c.samples().size)
    }

    @Test
    fun hrEmptyReply() {
        // Gadgetbridge issue 7301: 15 FF 00 ... 14
        val c = HrDayCollector(today)
        assertTrue(!c.done && !c.empty)
        c.feed(hx("15 ff 00 00 00 00 00 00 00 00 00 00 00 00 00 14"))
        assertTrue(c.done && c.empty)
        assertEquals(emptyList(), c.samples())
        assertEquals(emptyList(), c.warnings)
    }

    @Test
    fun hrHeaderIntervalIsUsed() {
        // 30-minute setting: 48 slots = packet 1 (9) + 3 packets of 13 -> count 5
        val day = d(2026, 11, 28)
        val c = feedAll(HrDayCollector(day), hrPackets(day, mapOf(0 to 50, 1 to 51, 47 to 52), interval = 30, count = 5))
        assertTrue(c.done)
        assertEquals(30, c.intervalMinutes)
        assertEquals(5, c.packetCount)
        val samples = c.samples()
        assertEquals(
            mapOf(
                dt(2026, 11, 28, 0, 0) to 50.0,
                dt(2026, 11, 28, 0, 30) to 51.0,
                dt(2026, 11, 28, 23, 30) to 52.0,
            ),
            byStart(samples),
        )
        assertEquals(setOf(1800), samples.map { it.durationS }.toSet())
    }

    @Test
    fun hrValuesPastTheEndOfTheDayAreIgnored() {
        // 24 packets hold 295 values but a day has 288 five-minute slots
        val c = feedAll(HrDayCollector(today), hrPackets(today, mapOf(287 to 70, 288 to 80, 294 to 90)))
        assertEquals(mapOf(dt(2026, 11, 30, 23, 55) to 70.0), byStart(c.samples()))
    }

    @Test
    fun hrWithoutHeaderFinishesAtPacket23() {
        val packets = hrPackets(today, mapOf(5 to 66)).drop(1) // header lost
        val c = HrDayCollector(today)
        for (packet in packets.dropLast(1)) c.feed(packet)
        assertFalse(c.done)
        c.feed(packets.last())
        assertTrue(c.done)
        assertEquals(mapOf(dt(2026, 11, 30, 0, 25) to 66.0), byStart(c.samples()))
    }

    @Test
    fun hrBadHeaderFallsBack() {
        val packets = hrPackets(today, mapOf(5 to 66))
        packets[0] = pkt(0x15, 0x00, 0x01, 7) // count 1 and a 7-minute interval: nonsense
        val c = feedAll(HrDayCollector(today), packets)
        assertTrue(c.done)
        assertEquals(5, c.intervalMinutes)
        assertEquals(2, c.warnings.size)
        assertEquals(mapOf(dt(2026, 11, 30, 0, 25) to 66.0), byStart(c.samples()))
    }

    @Test
    fun hrTruncatedSequence() {
        val packets = hrPackets(today, mapOf(0 to 60, 10 to 61, 100 to 62))
        val c = feedAll(HrDayCollector(today), packets.take(3)) // header + 2 data packets, then silence
        assertTrue(!c.done && !c.empty)
        assertEquals(mapOf(dt(2026, 11, 30, 0, 0) to 60.0, dt(2026, 11, 30, 0, 50) to 61.0), byStart(c.samples()))
    }

    @Test
    fun hrLostPacketLeavesAGapNotAShift() {
        val packets = hrPackets(today, mapOf(0 to 60, 10 to 61, 22 to 62, 287 to 63))
        packets.removeAt(2) // packet 2 (slots 9..21) lost
        val c = feedAll(HrDayCollector(today), packets)
        assertTrue(c.done)
        assertEquals(
            mapOf(
                dt(2026, 11, 30, 0, 0) to 60.0,
                dt(2026, 11, 30, 1, 50) to 62.0,
                dt(2026, 11, 30, 23, 55) to 63.0,
            ),
            byStart(c.samples()),
        )
        assertTrue(c.warnings.any { "expected packet 2, got 3" in it })
    }

    @Test
    fun hrDefensiveInputs() {
        val c = HrDayCollector(today)
        for (junk in listOf(ByteArray(0), bytes(0x15, 0x01), pkt(0x15, 0x01) + bytes(0), pkt(0x37, 0x01), null)) {
            c.feed(junk)
        }
        assertEquals(5, c.warnings.size)
        assertEquals(emptyList(), c.samples())
        assertFalse(c.done)
        c.feed(pkt(0x15, 99, 1, 2, 3)) // sequence number far past the end
        assertEquals(emptyList(), c.samples())
        assertFalse(c.done)
        feedAll(c, hrPackets(today, mapOf(0 to 60)))
        assertTrue(c.done)
        val before = c.warnings.size
        c.feed(pkt(0x15, 0x05, 9, 9, 9)) // stray packet after the end changes nothing
        assertEquals(before + 1, c.warnings.size)
        assertEquals(1, c.samples().size)
    }

    @Test
    fun hrReplyStampedWithAnotherDayIsNotStored() {
        // a late packet 1 of the previous request must not be filed under the new day
        val c = feedAll(HrDayCollector(today), hrPackets(d(2026, 11, 20), mapOf(0 to 60, 30 to 70)))
        assertTrue(c.done && c.rejected)
        assertEquals(emptyList(), c.samples())
        assertTrue(c.warnings.any { "2026-11-20" in it && "NOT stored" in it })
    }

    @Test
    fun hrZeroTimestampIsTolerated() {
        val packets = hrPackets(today, mapOf(0 to 60))
        packets[1] = pkt(0x15, 0x01, 0, 0, 0, 0, 60)
        val c = feedAll(HrDayCollector(today), packets)
        assertFalse(c.rejected)
        assertEquals(mapOf(dt(2026, 11, 30, 0, 0) to 60.0), byStart(c.samples()))
        assertEquals(1, c.warnings.size)
        assertTrue("no timestamp" in c.warnings[0])
    }

    @Test
    fun staleTailOfAnEarlierReplyIsNotStored() {
        // packet 20 of the previous day's reply arrives late, then the ring
        // answers "no data" for the day actually asked for.
        val hr = HrDayCollector(d(2026, 11, 29), dt(2026, 11, 30, 12, 0))
        hr.feed(pkt(0x15, 20, *IntArray(13) { 70 }))
        hr.feed(pkt(0x15, 0xFF))
        assertTrue(hr.done && hr.empty)
        assertEquals(emptyList(), hr.samples())
        assertTrue(hr.warnings.any { "before the start of this reply" in it })

        // the same for HRV, and when the stale packet slips in after the header
        var c = HrvDayCollector(1, today)
        c.feed(pkt(0x39, 3, *IntArray(13) { 55 }))
        assertEquals(emptyList(), c.samples())
        assertFalse(c.done)
        c = HrvDayCollector(1, today)
        feedAll(c, listOf(pkt(0x39, 0x00, 5, 0x1E), pkt(0x39, 3, *IntArray(13) { 55 }), pkt(0x39, 0xFF)))
        assertTrue(c.done && c.empty)
        assertEquals(emptyList(), c.samples())
        assertTrue(c.warnings.any { "discarded" in it })
    }

    @Test
    fun hrTodayEchoWithTimeOfDayIsNotAWarning() {
        val ts = epochSeconds(2026, 11, 30, 16, 27, 56)
        val c = HrDayCollector(today)
        c.feed(pkt(0x15, 0x00, 24, 5))
        c.feed(pkt(0x15, 0x01, *le32(ts), 60))
        assertEquals(emptyList(), c.warnings)
    }

    @Test
    fun hrEchoWithTheTopBitSetIsReadUnsigned() {
        // 0xF0000000 s is the year 2097: far from the day asked for, so rejected (and not a crash)
        val c = HrDayCollector(today)
        c.feed(pkt(0x15, 0x01, 0, 0, 0, 0xF0, 60))
        assertTrue(c.rejected)
        assertTrue(c.warnings.single().contains("stamped 2097-"))
    }

    // --- stress and HRV ---

    private fun halfHourPackets(
        op: Int,
        values: Map<Int, Int>,
        dayIndex: Int = 0,
        header: Pair<Int, Int>? = 5 to 0x1E,
    ): List<ByteArray> {
        val slots = IntArray(51) { values[it] ?: 0 }
        val packets = mutableListOf<ByteArray>()
        if (header != null) packets.add(pkt(op, 0x00, header.first, header.second))
        packets.add(pkt(op, 0x01, dayIndex, *slots.copyOfRange(0, 12)))
        for (seq in 2..4) {
            val start = 12 + 13 * (seq - 2)
            packets.add(pkt(op, seq, *slots.copyOfRange(start, start + 13)))
        }
        return packets
    }

    @Test
    fun stressFullDay() {
        val packets = halfHourPackets(0x37, mapOf(0 to 30, 11 to 41, 12 to 42, 24 to 55, 25 to 56, 47 to 77))
        val c = StressCollector(today)
        for (packet in packets.dropLast(1)) {
            c.feed(packet)
            assertFalse(c.done)
        }
        c.feed(packets.last())
        assertTrue(c.done && !c.empty)
        assertEquals(emptyList(), c.warnings)
        val samples = c.samples()
        assertTrue(samples.all { it.metric == "stress" && it.durationS == 1800 })
        assertEquals(
            mapOf(
                dt(2026, 11, 30, 0, 0) to 30.0,
                dt(2026, 11, 30, 5, 30) to 41.0, // last value of packet 1
                dt(2026, 11, 30, 6, 0) to 42.0, // first value of packet 2
                dt(2026, 11, 30, 12, 0) to 55.0, // last value of packet 2
                dt(2026, 11, 30, 12, 30) to 56.0, // first value of packet 3
                dt(2026, 11, 30, 23, 30) to 77.0,
            ),
            byStart(samples),
        )
    }

    @Test
    fun stressOfAnEarlierDayIsDatedFromItsDayIndexWithoutWarnings() {
        // 37 03: three days ago; packet 1 byte 2 carries the day index 3.
        val c = feedAll(StressDayCollector(3, today), halfHourPackets(0x37, mapOf(0 to 33, 47 to 44), dayIndex = 3))
        assertTrue(c.done && !c.empty)
        assertEquals(emptyList(), c.warnings)
        assertEquals(mapOf(dt(2026, 11, 27, 0, 0) to 33.0, dt(2026, 11, 27, 23, 30) to 44.0), byStart(c.samples()))
        // a reply for another day than requested is still decoded as the requested day, with a note
        val other = feedAll(StressDayCollector(2, today), halfHourPackets(0x37, mapOf(0 to 33), dayIndex = 3))
        assertTrue(other.warnings.single().contains("expected day index 2"))
    }

    @Test
    fun stressDoneAtPacket4WithoutHeader() {
        val c = feedAll(StressCollector(today), halfHourPackets(0x37, mapOf(47 to 9), header = null))
        assertTrue(c.done)
        assertEquals(mapOf(dt(2026, 11, 30, 23, 30) to 9.0), byStart(c.samples()))
    }

    @Test
    fun stressAndHrvLayoutNeverDependsOnTheHeader() {
        // Whatever a stress / HRV header holds: 30-minute slots, done at data packet 4.
        val values = mapOf(0 to 5, 20 to 6, 38 to 7, 47 to 8)
        val expected = mapOf(
            dt(2026, 11, 30, 0, 0) to 5.0,
            dt(2026, 11, 30, 10, 0) to 6.0,
            dt(2026, 11, 30, 19, 0) to 7.0,
            dt(2026, 11, 30, 23, 30) to 8.0,
        )
        for (header in listOf(4 to 0x1E, 4 to 1, 5 to 5, 0x1E to 0, 3 to 0x1E, 0 to 0, 255 to 60)) {
            val makers: List<Pair<() -> SlotCollector, Int>> = listOf(
                { StressCollector(today) } to 0x37,
                { HrvDayCollector(0, today) } to 0x39,
            )
            for ((make, op) in makers) {
                val packets = halfHourPackets(op, values, header = header)
                val c = make()
                for (packet in packets.dropLast(1)) {
                    c.feed(packet)
                    assertFalse(c.done)
                }
                c.feed(packets.last())
                assertTrue(c.done)
                assertEquals(30, c.intervalMinutes)
                val samples = c.samples()
                assertEquals(expected, byStart(samples))
                assertEquals(setOf(1800), samples.map { it.durationS }.toSet())
                assertEquals(packets[0].hex(), c.headerHex)
                val oddInterval = header.second != 0 && header.second != 30
                assertEquals(if (oddInterval) 1 else 0, c.warnings.size)
            }
        }
    }

    @Test
    fun stressFutureSlotsDroppedAndEmpty() {
        val now = dt(2026, 11, 30, 9, 10)
        val c = feedAll(StressCollector(today, now), halfHourPackets(0x37, mapOf(18 to 40, 19 to 50)))
        assertEquals(mapOf(dt(2026, 11, 30, 9, 0) to 40.0), byStart(c.samples()))
        val empty = feedAll(StressCollector(today), listOf(pkt(0x37, 0xFF)))
        assertTrue(empty.done && empty.empty)
        assertEquals(emptyList(), empty.samples())
    }

    @Test
    fun hrvDaysAgoAndRealFirstPacket() {
        // RT09 3.10.22 capture (first data packet for day 0): hourly values in
        // half-hour slots. The last byte, 4d, is the packet checksum, not a reading.
        val first = hx("39 01 00 32 00 2a 00 32 00 2b 00 2e 00 2c 00 4d")
        assertTrue(Protocol.verifyPacket(first))
        var c = HrvDayCollector(0, today)
        feedAll(c, listOf(pkt(0x39, 0x00, 5, 0x1E), first, pkt(0x39, 2), pkt(0x39, 3), pkt(0x39, 4)))
        assertTrue(c.done)
        assertEquals(emptyList(), c.warnings)
        assertEquals(
            mapOf(
                dt(2026, 11, 30, 0, 0) to 50.0,
                dt(2026, 11, 30, 1, 0) to 42.0,
                dt(2026, 11, 30, 2, 0) to 50.0,
                dt(2026, 11, 30, 3, 0) to 43.0,
                dt(2026, 11, 30, 4, 0) to 46.0,
                dt(2026, 11, 30, 5, 0) to 44.0,
            ),
            byStart(c.samples()),
        )

        c = feedAll(HrvDayCollector(2, today), halfHourPackets(0x39, mapOf(3 to 35, 40 to 61), dayIndex = 2))
        assertTrue(c.done)
        assertEquals(emptyList(), c.warnings)
        assertEquals(d(2026, 11, 28), c.day)
        val samples = c.samples()
        assertTrue(samples.all { it.metric == "hrv" && it.durationS == 1800 })
        assertEquals(mapOf(dt(2026, 11, 28, 1, 30) to 35.0, dt(2026, 11, 28, 20, 0) to 61.0), byStart(samples))
    }

    @Test
    fun hrvDayIndexMismatchWarnsAndKeepsRequestedDay() {
        val c = feedAll(HrvDayCollector(1, today), halfHourPackets(0x39, mapOf(0 to 33), dayIndex = 4))
        assertEquals(mapOf(dt(2026, 11, 29, 0, 0) to 33.0), byStart(c.samples()))
        assertEquals(1, c.warnings.size)
        assertTrue("day index" in c.warnings[0])
    }

    @Test
    fun hrvTruncatedAndWrongOpcode() {
        val packets = halfHourPackets(0x39, mapOf(0 to 33, 20 to 44))
        val c = feedAll(HrvDayCollector(0, today), packets.take(2))
        assertFalse(c.done)
        assertEquals(mapOf(dt(2026, 11, 30, 0, 0) to 33.0), byStart(c.samples()))
        c.feed(pkt(0x37, 0x02, 9, 9)) // a stress packet does not belong here
        assertEquals(1, c.warnings.size)
        assertEquals(1, c.samples().size)
        c.feed(packets[1]) // packet 1 again: out of order, reported, harmless
        assertTrue(c.warnings.any { "expected packet 2, got 1" in it })
    }

    // --- activity ---

    private fun activityPacket(day: LocalDate, quarter: Int, index: Int, total: Int, cal: Int, steps: Int, dist: Int) =
        pkt(
            0x43,
            Protocol.toBcd(day.year % 100),
            Protocol.toBcd(day.toString().substring(5, 7).toInt()), // ISO yyyy-mm-dd
            Protocol.toBcd(day.toString().substring(8, 10).toInt()),
            quarter,
            index,
            total,
            cal and 0xFF, cal shr 8,
            steps and 0xFF, steps shr 8,
            dist and 0xFF, dist shr 8,
        )

    @Test
    fun activityRealFrameOnTheHourSlots() {
        // 43 26 11 10 1C 00 09 BE 00 20 00 1A 00 00 00 A7 (RT09 3.10.22 capture)
        val real = hx("43 26 11 10 1c 00 09 be 00 20 00 1a 00 00 00 a7")
        assertTrue(Protocol.verifyPacket(real))
        val day = d(2026, 11, 10)
        val packets = mutableListOf(pkt(0x43, 0xF0, 0x09, 0x01), real)
        for (i in 1 until 9) packets.add(activityPacket(day, 32 + 4 * i, i, 9, 100 * i, 10 * i, 7 * i))
        val c = ActivityDayCollector(0, day)
        for (packet in packets.dropLast(1)) {
            c.feed(packet)
            assertFalse(c.done)
        }
        c.feed(packets.last())
        assertTrue(c.done && !c.empty)
        assertEquals(emptyList(), c.warnings)
        assertEquals(true, c.caloriesX10)
        val samples = c.samples()
        // the store is hourly: every slot lasts 3600 s
        assertEquals(setOf(3600), samples.map { it.durationS }.toSet())
        assertEquals(32.0, byStart(samples, "steps")[dt(2026, 11, 10, 7, 0)])
        assertEquals(1.9, byStart(samples, "calories")[dt(2026, 11, 10, 7, 0)]) // raw 190, /100 kcal
        assertEquals(26.0, byStart(samples, "distance_m")[dt(2026, 11, 10, 7, 0)])
        assertEquals(80.0, byStart(samples, "steps")[dt(2026, 11, 10, 16, 0)])
        assertEquals(27, samples.size)
    }

    @Test
    fun activityOddQuarterIndexAndNoX10Flag() {
        val day = d(2026, 11, 27)
        val packets = listOf(
            pkt(0x43, 0xF0, 0x02, 0x00),
            activityPacket(day, 33, 0, 2, 1500, 200, 150), // Q 33: counted in hour 8, with a warning
            activityPacket(day, 92, 1, 2, 0, 12, 0), // 23:00, steps only
        )
        val c = feedAll(ActivityDayCollector(3, today), packets)
        assertTrue(c.done)
        assertEquals(false, c.caloriesX10)
        assertEquals(listOf("ActivityDayCollector: quarter index 33 is not a multiple of 4; counted in hour 8"), c.warnings)
        assertEquals(
            listOf(
                Sample("steps", dt(2026, 11, 27, 8, 0), 3600, 200.0),
                Sample("calories", dt(2026, 11, 27, 8, 0), 3600, 1.5),
                Sample("distance_m", dt(2026, 11, 27, 8, 0), 3600, 150.0),
                Sample("steps", dt(2026, 11, 27, 23, 0), 3600, 12.0),
            ),
            c.samples(),
        )
        // A header with the flag off means raw / 1000, and the values may have wrapped
        assertEquals(
            "ActivityDayCollector: header says calories are not stored /10; calories may have wrapped",
            c.warnings.last(),
        )
    }

    @Test
    fun activityCapturedVectorsAreHourly() {
        // packets in the R09 3.00.03 layout (synthetic values, as in the golden fixtures); no header given,
        // so calories are / 100
        val c15 = feedAll(ActivityDayCollector(0, d(2024, 12, 2)), listOf(hx("432412023c0001cb0c2b033f020000fe")))
        assertTrue(c15.done)
        assertEquals(
            listOf(
                Sample("steps", dt(2024, 12, 2, 15, 0), 3600, 811.0),
                Sample("calories", dt(2024, 12, 2, 15, 0), 3600, 32.75),
                Sample("distance_m", dt(2024, 12, 2, 15, 0), 3600, 575.0),
            ),
            c15.samples(),
        )
        val c16 = ActivityDayCollector(0, d(2024, 12, 2))
        c16.feed(pkt(0x43, 0xF0, 0x02, 0x01))
        c16.feed(hx("432412024001025807ca01450100002e"))
        assertEquals(
            listOf(
                Sample("steps", dt(2024, 12, 2, 16, 0), 3600, 458.0),
                Sample("calories", dt(2024, 12, 2, 16, 0), 3600, 18.8),
                Sample("distance_m", dt(2024, 12, 2, 16, 0), 3600, 325.0),
            ),
            c16.samples(),
        )
        assertEquals(ACTIVITY_SLOT_SECONDS, 3600)
    }

    @Test
    fun activityDurationDoesNotDependOnWhichSlotsAreFilled() {
        val early = feedAll(ActivityDayCollector(0, today), listOf(activityPacket(today, 0, 0, 1, 0, 5, 0)))
        val later = feedAll(
            ActivityDayCollector(0, today),
            listOf(activityPacket(today, 0, 0, 2, 0, 5, 0), activityPacket(today, 4, 1, 2, 0, 7, 0)),
        )
        assertEquals(listOf(Sample("steps", dt(2026, 11, 30, 0, 0), 3600, 5.0)), early.samples())
        assertEquals(early.samples()[0], later.samples()[0])
    }

    @Test
    fun activityEmptyDay() {
        // RT09CR2: empty day 0 is 43 ff 00 01
        val c = feedAll(ActivityDayCollector(0, today), listOf(pkt(0x43, 0xFF, 0x00, 0x01)))
        assertTrue(c.done && c.empty)
        assertEquals(emptyList(), c.samples())
        assertEquals(emptyList(), c.warnings)
        assertNull(c.caloriesX10)
    }

    @Test
    fun activityWithoutHeaderWarnsOnce() {
        // No header at all means raw / 100, because we always send byte 5 = 1
        val c = feedAll(ActivityDayCollector(0, today), listOf(activityPacket(today, 40, 0, 1, 500, 50, 30)))
        assertTrue(c.done)
        assertEquals(mapOf(dt(2026, 11, 30, 10, 0) to 5.0), byStart(c.samples(), "calories"))
        assertEquals(true, c.caloriesX10)
        c.samples()
        assertEquals(1, c.warnings.size)
        assertTrue("no header" in c.warnings[0])
    }

    @Test
    fun activityTruncatedAndOutOfOrder() {
        val packets = mutableListOf(pkt(0x43, 0xF0, 0x03, 0x01))
        for (i in 0 until 4) packets.add(activityPacket(today, 4 * i, i, 4, 10, 5, 3))
        var c = feedAll(ActivityDayCollector(0, today), packets.take(3))
        assertFalse(c.done)
        assertEquals(2, byStart(c.samples(), "steps").size)
        c = feedAll(ActivityDayCollector(0, today), listOf(packets[0], packets[1], packets[3], packets[4]))
        assertTrue(c.done)
        assertEquals(3, byStart(c.samples(), "steps").size)
        assertTrue(c.warnings.any { "expected packet index 1, got 2" in it })
    }

    @Test
    fun activityBadPacketsAreSkipped() {
        val c = ActivityDayCollector(0, today)
        c.feed(pkt(0x43, 0xF0, 0x04, 0x01))
        c.feed(pkt(0x43, 0x26, 0x13, 0x30, 4, 0, 4, 1, 0, 1, 0)) // month 13
        c.feed(pkt(0x43, 0x2A, 0x11, 0x30, 4, 1, 4, 1, 0, 1, 0)) // year byte is not BCD
        c.feed(activityPacket(today, 96, 2, 4, 1, 1, 1)) // quarter index past the day
        c.feed(pkt(0x43, 0x26, 0x02, 0x30, 4, 2, 4, 1, 0, 1, 0)) // 30 February
        c.feed(bytes(0x43, 0x26))
        c.feed(pkt(0x15, 0x01))
        assertEquals(emptyList(), c.samples())
        assertFalse(c.done)
        assertTrue(c.warnings.size >= 6)
        assertTrue(c.warnings.any { "bad date bytes 261330" in it })
        c.feed(activityPacket(today, 8, 3, 4, 0, 9, 0))
        assertTrue(c.done)
        assertEquals(mapOf(dt(2026, 11, 30, 2, 0) to 9.0), byStart(c.samples()))
    }

    @Test
    fun activityDateMismatchKeepsPacketDateAndFutureDropped() {
        val other = d(2026, 11, 25)
        var c = feedAll(ActivityDayCollector(0, today), listOf(activityPacket(other, 8, 0, 1, 0, 9, 0)))
        assertEquals(mapOf(dt(2026, 11, 25, 2, 0) to 9.0), byStart(c.samples()))
        assertTrue(c.warnings.any { "2026-11-25" in it })
        c = ActivityDayCollector(0, today, dt(2026, 11, 30, 9, 0))
        feedAll(c, listOf(activityPacket(today, 32, 0, 2, 0, 9, 0), activityPacket(today, 80, 1, 2, 0, 7, 0)))
        assertEquals(mapOf(dt(2026, 11, 30, 8, 0) to 9.0), byStart(c.samples()))
    }

    @Test
    fun activityZeroTotalDoesNotHang() {
        val c = feedAll(ActivityDayCollector(0, today), listOf(activityPacket(today, 8, 0, 0, 0, 9, 0)))
        assertTrue(c.done && c.warnings.isNotEmpty())
    }

    @Test
    fun caloriesMatchPythonRoundingForEveryRawValue() {
        // Python: round(raw * 0.001, 3) / round(raw * 0.01, 3). Checked there against raw / 1000 and raw / 100.
        for ((raw, x10, expected) in listOf(Triple(190, true, 1.9), Triple(3243, true, 32.43), Triple(1500, false, 1.5), Triple(65535, false, 65.535), Triple(7, true, 0.07))) {
            val c = ActivityDayCollector(0, today)
            c.feed(pkt(0x43, 0xF0, 0x01, if (x10) 1 else 0))
            c.feed(activityPacket(today, 8, 0, 1, raw, 0, 0))
            assertEquals(listOf(Sample("calories", dt(2026, 11, 30, 2, 0), 3600, expected)), c.samples())
        }
    }

    // --- sleep ---

    private fun sleepNight(daysAgo: Int, startMin: Int, endMin: Int, stages: List<Pair<Int, Int>>): ByteArray {
        var body = le16(startMin) + le16(endMin)
        for ((stage, minutes) in stages) body += bytes(stage, minutes)
        return bytes(daysAgo, body.size) + body
    }

    @Test
    fun sleepNightCrossingMidnight() {
        // asleep 23:10 yesterday, awake 06:40 today = 450 minutes
        val stages = listOf(2 to 60, 3 to 90, 4 to 45, 5 to 15, 2 to 240)
        val frame = big(0x27, bytes(0x01) + sleepNight(0, 23 * 60 + 10, 6 * 60 + 40, stages))
        val warnings = mutableListOf<String>()
        val sessions = decodeSleep(frame, today, warnings)
        assertEquals(emptyList(), warnings)
        assertEquals(
            listOf(
                SleepSession(
                    start = dt(2026, 11, 29, 23, 10),
                    end = dt(2026, 11, 30, 6, 40),
                    stages = listOf(
                        SleepStage("light", dt(2026, 11, 29, 23, 10), 60),
                        SleepStage("deep", dt(2026, 11, 30, 0, 10), 90),
                        SleepStage("rem", dt(2026, 11, 30, 1, 40), 45),
                        SleepStage("awake", dt(2026, 11, 30, 2, 25), 15),
                        SleepStage("light", dt(2026, 11, 30, 2, 40), 240),
                    ),
                ),
            ),
            sessions,
        )
    }

    @Test
    fun sleepSeveralNightsAndSameDayStart() {
        var payload = bytes(0x02)
        payload += sleepNight(2, 22 * 60, 5 * 60, listOf(2 to 200, 3 to 220))
        payload += sleepNight(0, 60, 6 * 60 + 50, listOf(3 to 100, 9 to 250)) // asleep 01:00, unknown stage 9
        val warnings = mutableListOf<String>()
        val sessions = decodeSleep(big(0x27, payload), today, warnings)
        assertEquals(emptyList(), warnings)
        assertEquals(
            listOf(
                dt(2026, 11, 27, 22, 0) to dt(2026, 11, 28, 5, 0),
                dt(2026, 11, 30, 1, 0) to dt(2026, 11, 30, 6, 50),
            ),
            sessions.map { it.start to it.end },
        )
        assertEquals(listOf("deep", "unknown_9"), sessions[1].stages.map { it.stage })
        assertEquals(dt(2026, 11, 30, 2, 40), sessions[1].stages[1].start)
    }

    @Test
    fun sleepEmptyAndWrongFrames() {
        assertEquals(emptyList(), decodeSleep(big(0x27, ByteArray(0)), today))
        assertEquals(emptyList(), decodeSleep(big(0x27, bytes(0)), today))
        assertEquals(emptyList(), decodeSleep(hx("bc270100bf4000"), today)) // what our ring sends with no sleep stored
        for (bad in listOf(ByteArray(0), bytes(0xbc, 0x27), big(0x2A, bytes(0)), ByteArray(16), null)) {
            val warnings = mutableListOf<String>()
            assertEquals(emptyList(), decodeSleep(bad, today, warnings))
            assertEquals(1, warnings.size)
        }
    }

    @Test
    fun sleepBadCrcAndTruncatedFrameDecodeNothing() {
        val frame = big(0x27, bytes(0x01) + sleepNight(0, 1380, 400, listOf(2 to 100)))
        var warnings = mutableListOf<String>()
        val corrupt = frame.copyOf()
        corrupt[corrupt.size - 1] = (corrupt.last().toInt() xor 1).toByte()
        assertEquals(emptyList(), decodeSleep(corrupt, today, warnings))
        assertTrue("CRC" in warnings[0])
        warnings = mutableListOf()
        assertEquals(emptyList(), decodeSleep(frame.copyOf(frame.size - 3), today, warnings))
        assertTrue("truncated" in warnings[0])
    }

    @Test
    fun sleepInnerLengthOverruns() {
        val good = sleepNight(1, 1380, 400, listOf(2 to 200, 3 to 200, 2 to 60))
        val bad = bytes(0, 40) + le16(1320) + le16(420) + bytes(2, 100)
        val warnings = mutableListOf<String>()
        val sessions = decodeSleep(big(0x27, bytes(0x02) + good + bad), today, warnings)
        assertEquals(listOf(dt(2026, 11, 28, 23, 0) to dt(2026, 11, 29, 6, 40)), sessions.map { it.start to it.end })
        assertTrue(warnings.any { "past the end" in it })
        assertTrue(warnings.any { "declares 2 nights, decoded 1" in it })
    }

    @Test
    fun sleepOddValuesWarnButDoNotThrow() {
        var payload = bytes(0x03)
        payload += bytes(0, 2, 1, 2) // block too short for start/end
        payload += sleepNight(1, 2000, 300, listOf(2 to 10)) // start minute past the day
        payload += sleepNight(2, 1380, 60, listOf(2 to 30)) // stages add up to 30 of 100 minutes
        payload += bytes(0x07) // stray byte
        val warnings = mutableListOf<String>()
        val sessions = decodeSleep(big(0x27, payload), today, warnings)
        assertEquals(listOf(dt(2026, 11, 27, 23, 0) to dt(2026, 11, 28, 1, 0)), sessions.map { it.start to it.end })
        assertEquals(5, warnings.size) // too short, impossible, mismatch, stray byte, night count
        assertEquals(
            "sleep: night ending 2026-11-28 01:00:00 has stages adding up to 30 min, " +
                "but start/end are 120 min apart",
            warnings[2],
        )
    }

    // --- SpO2 ---

    /** hours: hour to (min, max), encoded the way the ring sends it: max first, then min. */
    private fun spo2Block(daysAgo: Int, hours: Map<Int, Pair<Int, Int>>): ByteArray {
        var out = bytes(daysAgo)
        for (hour in 0 until 24) {
            val (low, high) = hours[hour] ?: (0 to 0)
            out += bytes(high, low)
        }
        check(out.size == 49)
        return out
    }

    @Test
    fun spo2PairOrderIsMaxThenMin() {
        // byte 1 of each hour is the highest reading, byte 2 the lowest
        val payload = bytes(0, 99, 91) + ByteArray(46)
        assertEquals(
            listOf(
                Sample("spo2_min", dt(2026, 11, 30, 0, 0), 3600, 91.0),
                Sample("spo2_max", dt(2026, 11, 30, 0, 0), 3600, 99.0),
            ),
            decodeSpo2(big(0x2A, payload), today),
        )
    }

    @Test
    fun spo2TwoDayFrame() {
        val payload = spo2Block(1, mapOf(0 to (94 to 98), 23 to (95 to 99))) +
            spo2Block(0, mapOf(3 to (93 to 97), 9 to (0 to 96)))
        val warnings = mutableListOf<String>()
        val samples = decodeSpo2(big(0x2A, payload), today, warnings)
        assertEquals(emptyList(), warnings)
        assertEquals(
            listOf(
                Sample("spo2_min", dt(2026, 11, 29, 0, 0), 3600, 94.0),
                Sample("spo2_max", dt(2026, 11, 29, 0, 0), 3600, 98.0),
                Sample("spo2_min", dt(2026, 11, 29, 23, 0), 3600, 95.0),
                Sample("spo2_max", dt(2026, 11, 29, 23, 0), 3600, 99.0),
                Sample("spo2_min", dt(2026, 11, 30, 3, 0), 3600, 93.0),
                Sample("spo2_max", dt(2026, 11, 30, 3, 0), 3600, 97.0),
                Sample("spo2_max", dt(2026, 11, 30, 9, 0), 3600, 96.0), // min was 0: not emitted
            ),
            samples,
        )
    }

    @Test
    fun spo2DataAfterTheTodayBlockIsDecodedButReported() {
        var payload = spo2Block(0, mapOf(1 to (90 to 91))) + spo2Block(2, mapOf(1 to (92 to 93)))
        var warnings = mutableListOf<String>()
        var samples = decodeSpo2(big(0x2A, payload), today, warnings)
        assertEquals(setOf(dt(2026, 11, 30, 1, 0), dt(2026, 11, 28, 1, 0)), samples.map { it.start }.toSet())
        assertEquals(1, warnings.size)
        assertTrue("after today's block" in warnings[0])
        // zero padding after today's block is neither data nor a warning
        warnings = mutableListOf()
        payload = spo2Block(0, mapOf(1 to (90 to 91))) + ByteArray(49)
        samples = decodeSpo2(big(0x2A, payload), today, warnings)
        assertEquals(2, samples.size)
        assertEquals(emptyList(), warnings)
    }

    @Test
    fun bigDataBlocksWithAnImplausibleAgeAreSkipped() {
        var warnings = mutableListOf<String>()
        var payload = spo2Block(200, mapOf(1 to (95 to 96))) + spo2Block(1, mapOf(2 to (93 to 97))) +
            spo2Block(1, mapOf(3 to (1 to 2)))
        val spo2 = decodeSpo2(big(0x2A, payload), today, warnings)
        assertEquals(setOf(dt(2026, 11, 29, 2, 0)), spo2.map { it.start }.toSet())
        assertEquals(2, warnings.size)
        assertTrue("200 days old" in warnings[0] && "second block" in warnings[1])

        warnings = mutableListOf()
        payload = tempBlock(250, mapOf(0 to 150)) + tempBlock(MAX_DAYS_AGO, mapOf(0 to 151))
        val temps = decodeTemperature(big(0x25, payload), today, warnings)
        assertEquals(listOf(35.1), temps.map { it.value })
        assertEquals(1, warnings.size)
        assertTrue("250 days old" in warnings[0])

        warnings = mutableListOf()
        payload = bytes(0x02) + sleepNight(250, 1380, 400, listOf(2 to 230, 3 to 230)) +
            sleepNight(1, 1380, 400, listOf(2 to 230, 3 to 230))
        val sessions = decodeSleep(big(0x27, payload), today, warnings)
        assertEquals(listOf(dt(2026, 11, 29, 6, 40)), sessions.map { it.end })
        assertTrue(warnings.any { "250 days old" in it })
    }

    @Test
    fun spo2FutureHoursDroppedWhenNowGiven() {
        val payload = spo2Block(0, mapOf(8 to (95 to 96), 20 to (97 to 98)))
        val samples = decodeSpo2(big(0x2A, payload), today, now = dt(2026, 11, 30, 8, 30))
        assertEquals(setOf(dt(2026, 11, 30, 8, 0)), samples.map { it.start }.toSet())
    }

    @Test
    fun spo2EmptyTruncatedAndBadFrames() {
        assertEquals(emptyList(), decodeSpo2(hx("bc 2a 00 00 ff ff"), today)) // new ring
        // a second block that stops after hour 1 (and half of hour 2)
        val payload = spo2Block(1, mapOf(0 to (94 to 98))) +
            spo2Block(0, mapOf(0 to (90 to 91), 1 to (92 to 93), 2 to (88 to 89))).copyOf(6)
        var warnings = mutableListOf<String>()
        val samples = decodeSpo2(big(0x2A, payload), today, warnings)
        assertEquals(1, warnings.size)
        assertTrue("6 of 49" in warnings[0])
        assertEquals(
            mapOf(
                dt(2026, 11, 29, 0, 0) to 94.0,
                dt(2026, 11, 30, 0, 0) to 90.0,
                dt(2026, 11, 30, 1, 0) to 92.0,
            ),
            byStart(samples, "spo2_min"),
        )
        val whole = big(0x2A, spo2Block(0, emptyMap()))
        for (bad in listOf(ByteArray(0), big(0x27, bytes(0)), whole.copyOf(whole.size - 5), null)) {
            warnings = mutableListOf()
            assertEquals(emptyList(), decodeSpo2(bad, today, warnings))
            assertEquals(1, warnings.size)
        }
    }

    // --- temperature ---

    private fun tempBlock(daysAgo: Int, slots: Map<Int, Int>, interval: Int = 0x1E): ByteArray {
        val count = 1440 / interval
        return bytes(daysAgo, interval) + ByteArray(count) { (slots[it] ?: 0).toByte() }
    }

    @Test
    fun temperatureBlock() {
        val block = tempBlock(1, mapOf(0 to 150, 1 to 152, 47 to 163))
        assertEquals(50, block.size)
        val warnings = mutableListOf<String>()
        val samples = decodeTemperature(big(0x25, block), today, warnings)
        assertEquals(emptyList(), warnings)
        assertEquals(
            listOf(
                Sample("skin_temp_c", dt(2026, 11, 29, 0, 0), 1800, 35.0),
                Sample("skin_temp_c", dt(2026, 11, 29, 0, 30), 1800, 35.2),
                Sample("skin_temp_c", dt(2026, 11, 29, 23, 30), 1800, 36.3),
            ),
            samples,
        )
    }

    @Test
    fun temperatureTodayBlockAndSeveralBlocksInOneFrame() {
        val payload = tempBlock(0, mapOf(2 to 140)) + tempBlock(2, mapOf(4 to 141)) + tempBlock(1, mapOf(6 to 142))
        val samples = decodeTemperature(big(0x25, payload), today)
        assertEquals(
            mapOf(
                dt(2026, 11, 30, 1, 0) to 34.0,
                dt(2026, 11, 28, 2, 0) to 34.1,
                dt(2026, 11, 29, 3, 0) to 34.2,
            ),
            byStart(samples),
        )
        val late = decodeTemperature(
            big(0x25, tempBlock(0, mapOf(2 to 140, 40 to 150))),
            today,
            now = dt(2026, 11, 30, 15, 30),
        )
        assertEquals(mapOf(dt(2026, 11, 30, 1, 0) to 34.0), byStart(late))
    }

    @Test
    fun temperatureOtherInterval() {
        val samples = decodeTemperature(big(0x25, tempBlock(0, mapOf(1 to 100, 23 to 110), interval = 60)), today)
        assertEquals(
            listOf(
                Sample("skin_temp_c", dt(2026, 11, 30, 1, 0), 3600, 30.0),
                Sample("skin_temp_c", dt(2026, 11, 30, 23, 0), 3600, 31.0),
            ),
            samples,
        )
    }

    @Test
    fun temperatureEmptyDayFromANewRing() {
        val warnings = mutableListOf<String>()
        assertEquals(emptyList(), decodeTemperature(hx("bc 25 02 00 81 b8 00 1e"), today, warnings))
        assertEquals(emptyList(), warnings)
    }

    @Test
    fun temperatureDefensive() {
        var warnings = mutableListOf<String>()
        val short = tempBlock(0, mapOf(0 to 150, 9 to 151)).copyOf(12) // 10 of 48 values
        val samples = decodeTemperature(big(0x25, short), today, warnings)
        assertEquals(mapOf(dt(2026, 11, 30, 0, 0) to 35.0, dt(2026, 11, 30, 4, 30) to 35.1), byStart(samples))
        assertEquals(1, warnings.size)
        assertTrue("10 of 48" in warnings[0])

        warnings = mutableListOf()
        assertEquals(emptyList(), decodeTemperature(big(0x25, bytes(0, 0) + ByteArray(48)), today, warnings))
        assertTrue("interval 0" in warnings[0])

        warnings = mutableListOf()
        val payload = tempBlock(1, mapOf(0 to 150)) + bytes(0) // stray byte after a full block
        assertEquals(1, decodeTemperature(big(0x25, payload), today, warnings).size)
        assertTrue("stray" in warnings[0])

        val frame = big(0x25, tempBlock(0, mapOf(0 to 150)))
        val cut = frame.copyOf(frame.size - 1)
        for (bad in listOf(ByteArray(0), cut, cut + bytes(0x99), big(0x2A, tempBlock(0, emptyMap())), null)) {
            warnings = mutableListOf()
            assertEquals(emptyList(), decodeTemperature(bad, today, warnings))
            assertEquals(1, warnings.size)
        }
    }

    @Test
    fun temperatureMatchesPythonRoundingForEveryRawValue() {
        // Python: round(raw / 10 + 20, 1). Spot values, incl. ones where raw / 10.0 + 20 is NOT the nearest double.
        val block = tempBlock(0, (0 until 48).associateWith { listOf(1, 3, 7, 151, 163, 168, 169, 255)[it % 8] })
        val values = decodeTemperature(big(0x25, block), today).map { it.value }.take(8)
        assertEquals(listOf(20.1, 20.3, 20.7, 35.1, 36.3, 36.8, 36.9, 45.5), values)
    }

    // --- sleep sanity (the SLEEP SANITY RULE in History.kt; not in the Python tool yet) ---

    @Test
    fun sleepSanityRejectsTheUnwornRingsNight() {
        // What an R12 that was never worn sent: 18:00 -> 15:59 with 17 minutes of stages.
        val frame = big(0x27, bytes(0x01) + sleepNight(0, 18 * 60, 15 * 60 + 59, listOf(2 to 17)))
        val warnings = mutableListOf<String>()
        val decoded = decodeSleep(frame, today, warnings)
        assertEquals(1, decoded.size) // the decoder itself is unchanged ...
        assertEquals(1, warnings.size) // ... and keeps its warning
        assertTrue("stages adding up to 17 min" in warnings[0])
        val kept = plausibleSleep(decoded, dt(2026, 11, 30, 10, 0), warnings)
        assertEquals(emptyList(), kept)
        assertEquals(2, warnings.size)
        assertTrue("is not sleep (it ends in the future); NOT stored" in warnings[1], warnings[1])
        // the same night seen late in the evening: not in the future any more, still garbage
        val evening = mutableListOf<String>()
        assertEquals(emptyList(), plausibleSleep(decoded, dt(2026, 11, 30, 23, 0), evening))
        assertTrue("its stages add up to 17 min of the 1319 min between start and end" in evening.single(), evening.single())
    }

    @Test
    fun sleepSanityKeepsARealNight() {
        val stages = listOf(2 to 125, 3 to 98, 4 to 71, 5 to 6, 2 to 105) // 405 minutes, 00:35 -> 07:20
        val frame = big(0x27, bytes(0x01) + sleepNight(0, 35, 7 * 60 + 20, stages))
        val warnings = mutableListOf<String>()
        val decoded = decodeSleep(frame, today, warnings)
        val now = dt(2026, 11, 30, 9, 41)
        assertEquals(decoded, plausibleSleep(decoded, now, warnings))
        assertEquals(emptyList(), warnings)
        assertEquals(decoded, plausibleSleep(decoded, null)) // no clock: the future check is skipped
        // ... but the same night is refused while it is still in the future
        assertEquals(emptyList(), plausibleSleep(decoded, dt(2026, 11, 30, 7, 19)))
        assertEquals(decoded, plausibleSleep(decoded, dt(2026, 11, 30, 7, 20)))
    }

    @Test
    fun sleepProblemThresholds() {
        assertNull(sleepProblem(410, 410, false))
        assertNull(sleepProblem(400, 200, false)) // exactly half still passes
        assertEquals("its stages add up to 199 min of the 400 min between start and end", sleepProblem(400, 199, false))
        assertEquals("its stages add up to 0 min of the 60 min between start and end", sleepProblem(60, 0, false))
        assertEquals("it does not end after it starts", sleepProblem(0, 0, false))
        assertEquals("it does not end after it starts", sleepProblem(-5, 30, false))
        assertEquals("it ends in the future", sleepProblem(410, 410, true))
        assertEquals(50, SLEEP_MIN_STAGE_PERCENT)
    }

    // --- naps (3e) + main sleep (27) in one exchange ---

    @Test
    fun napFrameWithGapsDecodesAsNap() {
        // two naps merged into one record: 13:00-13:40 and 15:00-15:30, with a stage-0 gap between them
        val nap = big(0x3E, bytes(1) + sleepNight(0, 780, 930, listOf(2 to 30, 3 to 10, 0 to 80, 2 to 30)))
        val main = big(0x27, bytes(1) + sleepNight(0, 1380, 405, listOf(2 to 240, 3 to 225)))
        val warnings = mutableListOf<String>()
        val sessions = decodeSleepFrames(listOf(nap, main), today, warnings)
        assertEquals(emptyList(), warnings)
        assertEquals(listOf("nap", "main"), sessions.map { it.kind })
        val n = sessions[0]
        assertEquals(dt(2026, 11, 30, 13, 0), n.start)
        assertEquals(dt(2026, 11, 30, 15, 30), n.end)
        assertEquals(listOf("light", "deep", "gap", "light"), n.stages.map { it.stage })
        assertEquals(dt(2026, 11, 30, 13, 40), n.stages[2].start)
        // gap minutes count as covered minutes of the span, so the nap is plausible sleep
        assertEquals(1, plausibleSleep(listOf(n), dt(2026, 11, 30, 18, 0)).size)
        assertEquals(dt(2026, 11, 29, 23, 0), sessions[1].start)
        // decodeSleep alone keeps kind "main" for every 27 session
        assertEquals(listOf("main"), decodeSleep(main, today).map { it.kind })
    }

    @Test
    fun napThatIsTheLiveMainRecordIsDropped() {
        // while a sleep is in progress, 3e can return the same live record as 27
        val night = sleepNight(0, 1380, 120, listOf(2 to 100, 3 to 80))
        val warnings = mutableListOf<String>()
        val sessions = decodeSleepFrames(listOf(big(0x3E, bytes(1) + night), big(0x27, bytes(1) + night)), today, warnings)
        assertEquals(listOf("main"), sessions.map { it.kind })
        assertTrue(warnings.single().startsWith("naps: 2026-11-29 23:00:00 -> 2026-11-30 02:00:00 is the same record"))
    }

    @Test
    fun sleepFramesOddInputs() {
        val warnings = mutableListOf<String>()
        assertEquals(emptyList(), decodeSleepFrames(listOf(big(0x3E, bytes(0)), big(0x27, bytes(0))), today, warnings))
        assertEquals(emptyList(), warnings) // "no data" from both
        assertEquals(emptyList(), decodeSleepFrames(emptyList(), today, warnings))
        val nap = big(0x3E, bytes(1) + sleepNight(0, 780, 840, listOf(2 to 60)))
        val sessions = decodeSleepFrames(
            listOf(bytes(1, 2), big(0x2A, bytes(0)), Frames.badCrc(nap), Frames.truncated(nap), nap),
            today,
            warnings,
        )
        assertEquals(listOf("nap"), sessions.map { it.kind })
        assertEquals(4, warnings.size)
        assertTrue(warnings.any { it.startsWith("naps: bad CRC") })
        assertTrue(warnings.any { it.contains("unexpected frame type 0x2a") })
        // a nap block that runs past its frame warns with the "naps:" prefix
        warnings.clear()
        decodeSleepFrames(listOf(big(0x3E, bytes(1, 0, 20, 1, 2))), today, warnings)
        assertTrue(warnings.first().startsWith("naps: "))
    }

    // --- temperature, several frames, reported + estimate ---

    @Test
    fun temperatureFramesReportedAndEstimate() {
        val frames = listOf(
            big(0x25, tempBlock(2, mapOf(0 to 0xA8))), // 36.8
            big(0x25, tempBlock(1, mapOf(1 to 0x91, 2 to 0xAE))), // 34.5 (no estimate), 37.4
            big(0x25, tempBlock(0, mapOf(3 to 0xA0))), // 36.0
        )
        val warnings = mutableListOf<String>()
        val samples = decodeTemperatureFrames(frames, today, warnings)
        assertEquals(emptyList(), warnings)
        assertEquals(
            listOf(
                Sample("skin_temp_c", dt(2026, 11, 28, 0, 0), 1800, 36.8),
                Sample("skin_temp_est_c", dt(2026, 11, 28, 0, 0), 1800, 34.75),
                Sample("skin_temp_c", dt(2026, 11, 29, 0, 30), 1800, 34.5),
                Sample("skin_temp_c", dt(2026, 11, 29, 1, 0), 1800, 37.4),
                Sample("skin_temp_est_c", dt(2026, 11, 29, 1, 0), 1800, 36.4),
                Sample("skin_temp_c", dt(2026, 11, 30, 1, 30), 1800, 36.0),
                Sample("skin_temp_est_c", dt(2026, 11, 30, 1, 30), 1800, 28.0),
            ),
            samples,
        )
    }

    @Test
    fun temperatureFramesSevenDaysEndMarkerAndDuplicates() {
        // bc 25 06: days 6..1, then today (the end marker)
        val seven = (6 downTo 0).map { big(0x25, tempBlock(it, mapOf(0 to 0xB0))) }
        val warnings = mutableListOf<String>()
        val samples = decodeTemperatureFrames(seven, today, warnings)
        assertEquals(emptyList(), warnings)
        assertEquals((6 downTo 0).map { dt(2026, 11, 30 - it, 0, 0) }, samples.filter { it.metric == "skin_temp_c" }.map { it.start })
        assertEquals(14, samples.size)
        // frames after today's are not part of this exchange
        val extra = seven + big(0x25, tempBlock(3, mapOf(0 to 0xB1)))
        assertEquals(14, decodeTemperatureFrames(extra, today, warnings.also { it.clear() }).size)
        assertTrue(warnings.single().contains("1 frame(s) after today's frame ignored"))
        // more than 7 frames before the end marker
        val eight = (7 downTo 1).map { big(0x25, tempBlock(it % 7 + 1, mapOf(0 to 0xB0))) } + seven.last()
        warnings.clear()
        decodeTemperatureFrames(eight, today, warnings)
        assertTrue(warnings.any { "more than 7" in it })
        // a second frame for the same day is skipped
        warnings.clear()
        val dup = listOf(big(0x25, tempBlock(1, mapOf(0 to 0xB0))), big(0x25, tempBlock(1, mapOf(0 to 0xB5))), seven.last())
        assertEquals(4, decodeTemperatureFrames(dup, today, warnings).size)
        assertTrue(warnings.single().contains("a second frame for 1 days ago"))
        // the no-data answer of a new ring ([00][1e]) and damaged frames
        warnings.clear()
        assertEquals(emptyList(), decodeTemperatureFrames(listOf(big(0x25, bytes(0, 0x1E))), today, warnings))
        assertEquals(emptyList(), warnings)
        val good = big(0x25, tempBlock(0, mapOf(0 to 0xB0)))
        assertEquals(emptyList(), decodeTemperatureFrames(listOf(Frames.badCrc(good), Frames.truncated(good)), today, warnings))
        assertEquals(2, warnings.size)
    }
}
