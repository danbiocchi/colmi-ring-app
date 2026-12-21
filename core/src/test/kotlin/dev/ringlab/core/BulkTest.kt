package dev.ringlab.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The big-data decoders (Bulk.kt), on synthetic frames (Frames.kt). */
class BulkTest {
    private val today = d(2026, 12, 1)
    private val now = dt(2026, 12, 1, 9, 30)

    /** Every decoder must give warnings, never an exception, for damaged frames. */
    private fun assertDamageGivesWarnings(good: ByteArray, decode: (ByteArray, MutableList<String>) -> Any?) {
        for (bad in listOf(Frames.truncated(good), Frames.badCrc(good), ByteArray(0), bytes(0xBC), hx("bc 99 01 00 00 00 00"))) {
            val w = mutableListOf<String>()
            decode(bad, w)
            assertTrue(w.isNotEmpty(), "no warning for ${bad.hex()}")
        }
        val w = mutableListOf<String>()
        decode(Frames.overLong(good), w)
        assertTrue(w.any { "after the declared length" in it }, w.toString())
    }

    // --- bc 11: sleep record ---

    private fun night(): ByteArray = Frames.sleepRecordBody(
        dayNumber = Frames.dayNumber(today),
        state = 2,
        segments = 1,
        totalMin = 465,
        deepMin = 90,
        lightMin = 300,
        awakeMin = 15,
        startMin = 1380, // 23:00 the evening before
        endMin = 405, // 06:45
        hrBaseline = 58,
        stages = listOf(2 to 120, 3 to 90, 4 to 60, 5 to 15, 2 to 180),
    )

    @Test
    fun sleepRecordHappyPath() {
        val w = mutableListOf<String>()
        val record = assertNotNull(decodeSleepRecord(Frames.sleepRecord(0, night()), today, w))
        assertEquals(emptyList(), w)
        assertEquals(0, record.daysAgo)
        assertEquals(Frames.dayNumber(today), record.dayNumber)
        assertEquals(listOf(2, 1, 465, 90, 300, 15, 1380, 405, 58), listOf(
            record.state, record.segments, record.totalMin, record.deepMin, record.lightMin, record.awakeMin,
            record.startMinute, record.endMinute, record.hrBaseline,
        ))
        assertEquals(night().hex(), record.rawHex)
        val s = assertNotNull(record.session)
        assertEquals("main", s.kind)
        assertEquals(dt(2026, 11, 30, 23, 0), s.start)
        assertEquals(dt(2026, 12, 1, 6, 45), s.end)
        assertEquals(listOf("light", "deep", "rem", "awake", "light"), s.stages.map { it.stage })
        assertEquals(dt(2026, 12, 1, 3, 45), s.stages[4].start)
        assertEquals(465, s.stages.sumOf { it.minutes })
    }

    @Test
    fun sleepRecordWakeDateComesFromTheKey() {
        // asked for 2 days ago, but the record says it is yesterday's: the record's date wins, with a warning
        val w = mutableListOf<String>()
        val body = Frames.sleepRecordBody(Frames.dayNumber(d(2026, 11, 30)), startMin = 60, endMin = 120, stages = listOf(2 to 60))
        val record = assertNotNull(decodeSleepRecord(Frames.sleepRecord(2, body), today, w))
        assertEquals(dt(2026, 11, 30, 1, 0), record.session!!.start)
        assertTrue(w.single().contains("record is for 2026-11-30"))
    }

    @Test
    fun sleepRecordEmptyClampedAndMismatched() {
        // all zero: no record, no warning
        val w = mutableListOf<String>()
        assertNull(decodeSleepRecord(Frames.sleepRecord(3, ByteArray(100)), today, w))
        assertEquals(emptyList(), w)
        // n = 41 (not enforced by the firmware): clamped to 40, and the minutes do not add up
        val many = List(41) { 2 to 10 }
        val body = Frames.sleepRecordBody(Frames.dayNumber(today), startMin = 0, endMin = 400, stages = many, n = 41)
        val record = assertNotNull(decodeSleepRecord(Frames.sleepRecord(0, body), today, w))
        assertEquals(40, record.session!!.stages.size)
        assertTrue(w.single().contains("41 stage entries, more than 40; clamped"))
        // 40 x 10 = 400 = end - start, so that one adds up; this one does not
        w.clear()
        val off = Frames.sleepRecordBody(Frames.dayNumber(today), startMin = 0, endMin = 401, stages = listOf(2 to 200, 3 to 200))
        decodeSleepRecord(Frames.sleepRecord(0, off), today, w)
        assertTrue(w.single().contains("stages add up to 400 min, but start/end are 401 min apart"))
    }

    @Test
    fun sleepRecordWithoutUsableSessionKeepsTheTotals() {
        val w = mutableListOf<String>()
        val noStages = Frames.sleepRecordBody(Frames.dayNumber(today), state = 1, totalMin = 30, startMin = 100, endMin = 130)
        val r1 = assertNotNull(decodeSleepRecord(Frames.sleepRecord(0, noStages), today, w))
        assertNull(r1.session)
        assertEquals(1, r1.state)
        assertEquals(30, r1.totalMin)
        val badTimes = Frames.sleepRecordBody(Frames.dayNumber(today), startMin = 1500, endMin = 130, stages = listOf(2 to 1))
        assertNull(decodeSleepRecord(Frames.sleepRecord(0, badTimes), today, w)!!.session)
        val napKey = Frames.sleepRecordBody(Frames.dayNumber(today) or 0xBB0000L, startMin = 600, endMin = 660, stages = listOf(2 to 60))
        assertNull(decodeSleepRecord(Frames.sleepRecord(0, napKey), today, w)!!.session)
        assertEquals(3, w.size)
    }

    @Test
    fun sleepRecordDamage() {
        assertDamageGivesWarnings(Frames.sleepRecord(0, night())) { f, w -> decodeSleepRecord(f, today, w) }
        val w = mutableListOf<String>()
        assertNull(decodeSleepRecord(big(0x11, bytes(0) + ByteArray(50) { 1 }), today, w)) // short record
        assertTrue(w.single().contains("50 of 100"))
        w.clear()
        assertNull(decodeSleepRecord(big(0x11, ByteArray(0)), today, w))
        assertEquals(1, w.size)
        w.clear()
        assertNotNull(decodeSleepRecord(big(0x11, bytes(0) + night() + bytes(1, 2)), today, w)) // payload longer than a record
        assertTrue(w.single().contains("2 bytes after the record"))
        w.clear()
        assertNull(decodeSleepRecord(big(0x27, bytes(0)), today, w)) // another frame type
        assertTrue(w.single().contains("frame type"))
    }

    // --- bc 12: hourly activity ---

    @Test
    fun hourlyHappyPath() {
        val frame = Frames.hourly(
            1,
            mapOf(
                0 to Frames.hourEntry(0, 3, 0, 0, 0), // movement only: still data
                7 to Frames.hourEntry(458, 220, 325, 1880, 17),
                23 to Frames.hourEntry(12, 9, 8, 56, 2),
            ),
        )
        val w = mutableListOf<String>()
        val samples = decodeHourly(frame, today, now, w)
        assertEquals(emptyList(), w)
        val at7 = samples.filter { it.start == dt(2026, 11, 30, 7, 0) }.associate { it.metric to it.value }
        assertEquals(mapOf("steps" to 458.0, "movement" to 220.0, "distance_m" to 325.0, "calories" to 18.8, "active_min" to 17.0), at7)
        assertEquals(setOf(3600), samples.map { it.durationS }.toSet())
        assertEquals(setOf(dt(2026, 11, 30, 0, 0), dt(2026, 11, 30, 7, 0), dt(2026, 11, 30, 23, 0)), samples.map { it.start }.toSet())
        assertEquals(15, samples.size)
        assertEquals(0.56, samples.single { it.metric == "calories" && it.start.hour == 23 }.value)
    }

    @Test
    fun hourlyTodaySkipsUnfinishedHoursAndErasedEntries() {
        val entries = (0 until 24).associateWith { Frames.hourEntry(100 + it, 1, 1, 1, 1) }.toMutableMap()
        entries[3] = Frames.ERASED_ENTRY
        val samples = decodeHourly(Frames.hourly(0, entries, fill = Frames.ERASED_ENTRY), today, now, mutableListOf())
        // now = 09:30: hours 0..8 are complete; the 09:00 hour is still growing; hour 3 is erased flash
        assertEquals(((0..8) - 3).map { dt(2026, 12, 1, it, 0) }.toSet(), samples.map { it.start }.toSet())
        // erased flash in every entry of a past day: nothing
        assertEquals(emptyList(), decodeHourly(Frames.hourly(2, emptyMap(), fill = Frames.ERASED_ENTRY), today, now, mutableListOf()))
    }

    @Test
    fun hourlyNoRecordAndDamage() {
        val w = mutableListOf<String>()
        assertEquals(emptyList(), decodeHourly(big(0x12, bytes(3)), today, now, w)) // "no record" for 3 days ago
        assertEquals(emptyList(), w)
        assertEquals(emptyList(), decodeHourly(Frames.hourly(0, emptyMap()), today, now, w)) // all zero: no data
        assertEquals(emptyList(), w)
        val good = Frames.hourly(1, mapOf(5 to Frames.hourEntry(10, 1, 7, 50, 1)))
        assertDamageGivesWarnings(good) { f, ws -> decodeHourly(f, today, now, ws) }
        // a payload that stops inside hour 6: the complete hours are decoded
        val short = big(0x12, good.copyOfRange(6, 6 + 1 + 12 * 6 + 5))
        val samples = decodeHourly(short, today, now, w)
        assertEquals(setOf(dt(2026, 11, 30, 5, 0)), samples.map { it.start }.toSet())
        assertTrue(w.single().contains("complete hours only"))
        w.clear()
        assertEquals(5, decodeHourly(big(0x12, good.copyOfRange(6, good.size) + bytes(1, 2)), today, now, w).size)
        assertTrue(w.single().contains("2 bytes after the 24 hours"))
        w.clear()
        assertEquals(emptyList(), decodeHourly(big(0x12, bytes(40) + ByteArray(288)), today, now, w))
        assertTrue(w.single().contains("40 days old"))
    }

    // --- bc 42: workouts ---

    private val start1 = 0x6b0e966cL
    private val start2 = 0x6b0f0000L

    @Test
    fun workoutsHappyPath() {
        val other = Frames.workoutRecord(
            0x0B,
            Frames.tlv(0x01, start2, 4), Frames.tlv(0x02, 600, 2), Frames.tlv(0x04, 50_000, 4),
            Frames.tlv(0x07, 101, 1), Frames.tlv(0x08, 80, 1), Frames.tlv(0x09, 140, 1),
        )
        val w = mutableListOf<String>()
        val list = decodeWorkouts(Frames.workouts(2, other, Frames.fullWorkout(start1)), w)
        assertEquals(emptyList(), w)
        assertEquals(2, list.size)
        val a = list[0]
        assertEquals(start2, a.startRaw)
        assertEquals(0x0B, a.sportType)
        assertEquals(Protocol.workoutLocalStart(start2), a.startLocal)
        assertEquals(listOf(600, null, 50_000, null, null, 101, 80, 140, null, null), listOf(
            a.durationS, a.distanceM, a.caloriesCal, a.avgSpeed, a.maxSpeedCms, a.hrAvg, a.hrMin, a.hrMax, a.cadence, a.steps,
        ))
        val b = list[1]
        assertEquals(listOf(1800, 4200, 312_500, 2, 410, 128, 92, 171, 166, 5000), listOf(
            b.durationS, b.distanceM, b.caloriesCal, b.avgSpeed, b.maxSpeedCms, b.hrAvg, b.hrMin, b.hrMax, b.cadence, b.steps,
        ))
        assertEquals(Frames.fullWorkout(start1).copyOfRange(2, Frames.fullWorkout(start1).size).hex(), b.tlvHex)
        // the UTC+8 epoch rule: raw + 28800 - 3 s as local wall-clock time
        assertEquals(LocalTimes.fromSeconds(start1 + 28800 - 3), b.startLocal)
    }

    @Test
    fun workoutsUnknownTlvKeptAndOddSizes() {
        val record = Frames.workoutRecord(
            7,
            Frames.tlv(0x01, start1, 4),
            Frames.tlv(0x16, 0x1234, 2), // in the formatter, never sent: unknown here, kept in tlvHex
            Frames.tlv(0x07, 0x0102, 2), // HR avg with 2 bytes instead of 1
        )
        val w = mutableListOf<String>()
        val workout = decodeWorkouts(Frames.workouts(1, record), w).single()
        assertTrue(workout.tlvHex.contains("04163412"))
        assertEquals(0x0102, workout.hrAvg)
        assertTrue(w.single().contains("TLV 0x07 has 2 bytes, expected 1"))
    }

    @Test
    fun workoutsEmptyMissingStartAndDamage() {
        val w = mutableListOf<String>()
        assertEquals(emptyList(), decodeWorkouts(Frames.workouts(0), w)) // no workouts
        assertEquals(emptyList(), w)
        val noStart = Frames.workoutRecord(7, Frames.tlv(0x02, 60, 2))
        assertEquals(1, decodeWorkouts(Frames.workouts(2, noStart, Frames.fullWorkout(start1)), w).size)
        assertTrue(w.single().contains("no start time"))
        w.clear()
        // count disagrees
        assertEquals(1, decodeWorkouts(Frames.workouts(3, Frames.fullWorkout(start1)), w).size)
        assertTrue(w.single().contains("declares 3 workouts, found 1"))
        w.clear()
        // a record whose length runs past the frame; a TLV that runs past its record; recLen 0
        val full = Frames.fullWorkout(start1)
        val past = big(0x42, bytes(1) + full.copyOf(full.size - 4))
        assertEquals(emptyList(), decodeWorkouts(past, w))
        assertTrue(w.any { "runs past the end" in it })
        w.clear()
        val brokenTlv = bytes(8, 7) + Frames.tlv(0x01, start1, 4).copyOf(6).also { it[0] = 9 }
        assertEquals(emptyList(), decodeWorkouts(big(0x42, bytes(1) + brokenTlv), w))
        assertTrue(w.any { "does not fit the record" in it })
        w.clear()
        assertEquals(emptyList(), decodeWorkouts(big(0x42, bytes(1, 0, 0)), w))
        assertTrue(w.any { "record length 0" in it })
        assertDamageGivesWarnings(Frames.workouts(1, full)) { f, ws -> decodeWorkouts(f, ws) }
        w.clear()
        assertEquals(emptyList(), decodeWorkouts(big(0x42, ByteArray(0)), w))
        assertEquals(1, w.size)
    }

    // --- bc 43 -> 44 / 45: workout heart rate ---

    @Test
    fun workoutHrFound() {
        val a = WorkoutHrAssembler(7, start1)
        assertFalse(a.feed(Frames.hrHead(2, 5)))
        assertFalse(a.feed(Frames.hrChunk(1, List(50) { 100 + it })))
        assertTrue(a.feed(Frames.hrChunk(2, List(20) { 150 })))
        assertEquals(0, a.status)
        val r = assertNotNull(a.result)
        assertEquals(WorkoutHr(start1, 7, 5, List(50) { 100 + it } + List(20) { 150 }), r)
        assertEquals(emptyList(), a.warnings)
        assertTrue(a.feed(Frames.hrChunk(2, listOf(1)))) // after the end: ignored
        assertEquals(1, a.warnings.size)
    }

    @Test
    fun workoutHrSamplesPast80AreDropped() {
        val a = WorkoutHrAssembler(7, start1)
        a.feed(Frames.hrHead(1, 1))
        assertTrue(a.feed(Frames.hrChunk(1, List(120) { 90 })))
        assertEquals(WORKOUT_HR_MAX_SAMPLES, a.result!!.bpm.size)
        assertTrue(a.warnings.single().contains("only the first 80"))
    }

    @Test
    fun workoutHrZeroChunksNotFoundInvalidAndStatusFrame() {
        val zero = WorkoutHrAssembler(7, start1)
        assertTrue(zero.feed(Frames.hrHead(0, 1)))
        assertEquals(WorkoutHr(start1, 7, 1, emptyList()), zero.result)
        val missing = WorkoutHrAssembler(7, start1)
        assertTrue(missing.feed(Frames.hrNotFound(7, start1)))
        assertEquals(1, missing.status)
        assertNull(missing.result)
        val invalid = WorkoutHrAssembler(7, start1)
        assertTrue(invalid.feed(Frames.hrInvalidType(7)))
        assertEquals(2, invalid.status)
        assertNull(invalid.result)
        val refused = WorkoutHrAssembler(7, start1)
        assertTrue(refused.feed(big(0x43, bytes(0x01)))) // status frame for the request itself
        assertEquals(1, refused.status)
        assertNull(refused.result)
    }

    @Test
    fun workoutHrOddOrderAndDamage() {
        val a = WorkoutHrAssembler(7, start1)
        assertFalse(a.feed(Frames.hrChunk(1, listOf(80)))) // before the head
        assertFalse(a.feed(Frames.badCrc(Frames.hrHead(3, 2))))
        assertFalse(a.feed(Frames.truncated(Frames.hrHead(3, 2))))
        assertFalse(a.feed(Frames.hrHead(3, 2)))
        assertFalse(a.feed(Frames.hrHead(3, 2))) // a second head
        assertFalse(a.feed(Frames.hrChunk(7, listOf(1)))) // chunk past the count
        assertFalse(a.feed(Frames.hrChunk(2, listOf(70, 71))))
        assertTrue(a.feed(Frames.hrChunk(3, listOf(72)))) // chunk 1 never came
        assertEquals(listOf(70, 71, 72), a.result!!.bpm)
        assertTrue(a.warnings.any { "1 of 3 chunks missing" in it })
        assertTrue(a.warnings.size >= 6)
        val b = WorkoutHrAssembler(7, start1)
        assertFalse(b.feed(ByteArray(0)))
        assertFalse(b.feed(big(0x27, bytes(0))))
        assertTrue(b.feed(big(0x44, ByteArray(0)))) // an empty head ends the exchange
        assertNull(b.result)
    }

    // --- bc 5a: identity ---

    @Test
    fun identityDefaults() {
        val frame = Frames.identity(
            3,
            1 to Frames.ascii("COLMI Ring 2") + ByteArray(12),
            3 to Frames.ascii("RT09CR2_V3.0") + ByteArray(8),
            4 to Frames.ascii("RT09CR2_") + ByteArray(8),
            5 to Frames.ascii("3.00.03_") + ByteArray(8),
            6 to Frames.ascii("260929") + ByteArray(2),
            7 to bytes(0x01),
        )
        val w = mutableListOf<String>()
        assertEquals(
            mapOf(1 to "COLMI Ring 2", 3 to "RT09CR2_V3.0", 4 to "RT09CR2_", 5 to "3.00.03_", 6 to "260929", 7 to "01"),
            decodeIdentity(frame, w),
        )
        assertEquals(emptyList(), w)
    }

    @Test
    fun identityMacAndTheStrlenBug() {
        val w = mutableListOf<String>()
        val mac = hx("aabbccddee09") // synthetic (v0.14); no 00 byte, the decoder uses strlen()
        assertEquals(mapOf(2 to "aabbccddee09"), decodeIdentity(Frames.identity(1, 2 to mac), w))
        assertEquals(emptyList(), w)
        // the MAC TLV length comes from strlen(): it can claim more bytes than are left
        val payload = bytes(1, 1, 6, 2, 9) + mac
        assertEquals(mapOf(2 to mac.hex()), decodeIdentity(big(0x5A, payload), w))
        assertTrue(w.single().contains("declares 9 bytes, only 6 left; cut"))
        // the count byte is ignored: it is always 06
        w.clear()
        assertEquals(mapOf(1 to "R"), decodeIdentity(Frames.identity(1, 1 to Frames.ascii("R"), count = 6), w))
        assertEquals(emptyList(), w)
    }

    @Test
    fun identityOddInputs() {
        val w = mutableListOf<String>()
        assertEquals(emptyMap(), decodeIdentity(Frames.identity(1), w)) // nothing set
        assertEquals(emptyList(), w)
        assertEquals(mapOf(1 to "A?"), decodeIdentity(Frames.identity(4, 1 to bytes(0x41, 0x07)), w))
        assertTrue(w.single().contains("sub-command 4"))
        w.clear()
        assertEquals(mapOf(1 to "B"), decodeIdentity(Frames.identity(1, 1 to Frames.ascii("A"), 1 to Frames.ascii("B")), w))
        assertTrue(w.single().contains("appears twice"))
        w.clear()
        assertEquals(mapOf(1 to "A"), decodeIdentity(big(0x5A, bytes(1, 1, 6, 1, 1, 0x41, 9)), w))
        assertTrue(w.single().contains("stray byte"))
        w.clear()
        assertEquals(emptyMap(), decodeIdentity(big(0x5A, bytes(1, 1)), w))
        assertEquals(1, w.size)
        w.clear()
        decodeIdentity(big(0x5A, bytes(1, 2, 6)), w)
        assertTrue(w.single().contains("expected 1"))
        assertDamageGivesWarnings(Frames.identity(3, 1 to Frames.ascii("COLMI"))) { f, ws -> decodeIdentity(f, ws) }
    }

    @Test
    fun workoutHrSeriesIsAnchoredToTheEndAndIntervalZeroMeans256() {
        // 3 samples every 60 s in a 30 min workout: HR locked late, the series ends at the end.
        val (o, iv) = workoutHrOffsets(3, 60, 1800)
        assertEquals(60, iv)
        assertEquals(listOf(1620L, 1680L, 1740L), o)
        // Interval byte 0 (u16 256 wrapped) on a 3 h workout with 40 samples: 256 s apart, distinct times.
        val (o2, iv2) = workoutHrOffsets(40, 0, 3 * 3600)
        assertEquals(256, iv2)
        assertEquals(40, o2.toSet().size)
        assertEquals(3L * 3600 - 40 * 256, o2.first())
        // Unknown duration: from the start; never negative.
        assertEquals(listOf(0L, 256L), workoutHrOffsets(2, 0, null).first)
        assertEquals(listOf(0L, 60L), workoutHrOffsets(2, 60, 30).first)
    }
}
