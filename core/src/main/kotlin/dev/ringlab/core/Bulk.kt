package dev.ringlab.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/*
 * Decoders for these big-data (DE5B) replies:
 * bc 11 (raw sleep record), bc 12 (hourly activity), bc 42 (workout list),
 * bc 44 / 45 (workout heart rate) and bc 5a (identity strings).
 *
 * None of these has been captured from a ring yet, so they follow the layouts
 * from the firmware analysis.
 *
 * Pure logic. Nothing here throws on bad ring data: truncated, over-long and
 * bad-CRC frames give warnings (appended to the caller's list) and as much of
 * the result as can be trusted, never an exception.
 */

private fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xFF

private fun ByteArray.le16(i: Int): Int = u8(i) or (u8(i + 1) shl 8)

private fun ByteArray.leN(from: Int, count: Int): Long {
    var v = 0L
    for (k in count - 1 downTo 0) v = (v shl 8) or u8(from + k).toLong()
    return v
}

/**
 * The payload of a complete, CRC-correct big-data frame of one of [types], or null
 * with a warning. Bytes after the declared length are ignored with a warning.
 */
private fun bulkPayload(frame: ByteArray?, types: Set<Int>, what: String, warnings: MutableList<String>): ByteArray? {
    val header = Protocol.bigDataHeader(frame)
    if (frame == null || header == null) {
        warnings.add("$what: not a big-data frame")
        return null
    }
    if (header.type !in types) {
        warnings.add("$what: frame type is 0x${Protocol.hex2(header.type)}, not ${types.joinToString("/") { "0x" + Protocol.hex2(it) }}")
        return null
    }
    val have = frame.size - Protocol.BIGDATA_HEADER_LEN
    if (have < header.length) {
        warnings.add("$what: frame is truncated ($have of ${header.length} payload bytes)")
        return null
    }
    if (!Protocol.bigDataCrcOk(frame)) {
        warnings.add("$what: bad CRC; frame not decoded")
        return null
    }
    if (have > header.length) warnings.add("$what: ${have - header.length} bytes after the declared length ignored")
    return frame.copyOfRange(Protocol.BIGDATA_HEADER_LEN, Protocol.BIGDATA_HEADER_LEN + header.length)
}

/** 2000-01-01, day 0 of the ring's day numbers. */
private val RING_EPOCH_DAY: LocalDate = LocalDate(2000, 1, 1)

/** Day numbers past this (year ~2100) are garbage, for example a nap-store key (day | 0xbb0000). */
private const val MAX_DAY_NUMBER = 36_500L

// --- bc 11: raw main-sleep record ----------------------------------------------

/** Stage entries the 100-byte sleep record has room for; the firmware does not enforce it. */
const val SLEEP_RECORD_MAX_STAGES = 40

private const val SLEEP_RECORD_LEN = 100

/**
 * Decode a `bc 11` reply: `[daysAgo]` + the 100-byte sleep record.
 *
 *     +0  u32 key = day number of the wake day (days since 2000-01-01)
 *     +4  state (1 main in progress, 2 main ended)   +5 segments
 *     +6  total_min  +8 deep_min  +10 light_min  +12 awake_min   (u16 LE)
 *     +14 start, +16 end (minutes after midnight, u16 LE)
 *     +18 hr_baseline   +19 n (stage entries)
 *     +20 u8[40] stage ids   +60 u8[40] minutes
 *
 * An all-zero record (no record) gives null without a warning. The stage count is
 * clamped to 40 with a warning, and a warning is added when the stage minutes do not
 * add up to end - start (mod 1440). The wake date is 2000-01-01 + the key, not
 * today - daysAgo (a difference is reported). [SleepRecord.session] is null when
 * the record has no usable times or stages; the firmware totals are kept anyway.
 * [v1At]: true for a session start written by firmware 1.0 (stage 2 = "asleep"); null: the old names, as before.
 */
fun decodeSleepRecord(
    frame: ByteArray,
    today: LocalDate,
    warnings: MutableList<String>,
    v1At: ((LocalDateTime) -> Boolean)? = null,
): SleepRecord? {
    val what = "sleep record"
    val data = bulkPayload(frame, setOf(Protocol.BIGDATA_TYPE_SLEEP_RECORD), what, warnings) ?: return null
    if (data.isEmpty()) {
        warnings.add("$what: empty payload")
        return null
    }
    val daysAgo = data.u8(0)
    if (data.size < 1 + SLEEP_RECORD_LEN) {
        warnings.add("$what: ${data.size - 1} of $SLEEP_RECORD_LEN record bytes; not decoded")
        return null
    }
    if (data.size > 1 + SLEEP_RECORD_LEN) {
        warnings.add("$what: ${data.size - 1 - SLEEP_RECORD_LEN} bytes after the record ignored")
    }
    val r = data.copyOfRange(1, 1 + SLEEP_RECORD_LEN)
    if (r.all { it.toInt() == 0 }) return null
    val dayNumber = r.leN(0, 4)
    val state = r.u8(4)
    val segments = r.u8(5)
    val totalMin = r.le16(6)
    val deepMin = r.le16(8)
    val lightMin = r.le16(10)
    val awakeMin = r.le16(12)
    val startMin = r.le16(14)
    val endMin = r.le16(16)
    val hrBaseline = r.u8(18)
    var n = r.u8(19)
    if (n > SLEEP_RECORD_MAX_STAGES) {
        warnings.add("$what: $n stage entries, more than $SLEEP_RECORD_MAX_STAGES; clamped")
        n = SLEEP_RECORD_MAX_STAGES
    }
    val session = sleepRecordSession(r, dayNumber, startMin, endMin, n, daysAgo, today, warnings, v1At)
    return SleepRecord(
        daysAgo = daysAgo,
        dayNumber = dayNumber,
        state = state,
        segments = segments,
        totalMin = totalMin,
        deepMin = deepMin,
        lightMin = lightMin,
        awakeMin = awakeMin,
        startMinute = startMin,
        endMinute = endMin,
        hrBaseline = hrBaseline,
        session = session,
        rawHex = Protocol.toHex(r),
    )
}

private fun sleepRecordSession(
    r: ByteArray,
    dayNumber: Long,
    startMin: Int,
    endMin: Int,
    n: Int,
    daysAgo: Int,
    today: LocalDate,
    warnings: MutableList<String>,
    v1At: ((LocalDateTime) -> Boolean)?,
): SleepSession? {
    val what = "sleep record"
    if (dayNumber > MAX_DAY_NUMBER) {
        warnings.add("$what: day number $dayNumber is not a date; no session")
        return null
    }
    if (startMin >= MINUTES_PER_DAY || endMin > MINUTES_PER_DAY) {
        warnings.add("$what: impossible times $startMin/$endMin; no session")
        return null
    }
    if (n == 0) {
        warnings.add("$what: no stage entries; no session")
        return null
    }
    val wakeDate = LocalDate.fromEpochDays((RING_EPOCH_DAY.toEpochDays() + dayNumber).toInt())
    val expected = LocalTimes.minusDays(today, daysAgo)
    if (wakeDate != expected) {
        warnings.add("$what: record is for $wakeDate, asked for $expected ($daysAgo days ago); using the record's date")
    }
    val wakeMidnight = LocalTimes.midnightSeconds(wakeDate)
    val end = wakeMidnight + endMin * 60L
    var start = wakeMidnight + startMin * 60L
    if (startMin > endMin) start -= LocalTimes.SECONDS_PER_DAY
    val stages = mutableListOf<SleepStage>()
    val v1 = v1At?.invoke(LocalTimes.fromSeconds(start)) == true
    var cursor = start
    for (i in 0 until n) {
        val id = r.u8(20 + i)
        val minutes = r.u8(60 + i)
        stages.add(SleepStage(FirmwareRules.stageName(id, v1), LocalTimes.fromSeconds(cursor), minutes))
        cursor += minutes * 60L
    }
    val stageMinutes = stages.sumOf { it.minutes }
    val span = (endMin - startMin).mod(MINUTES_PER_DAY)
    if (stageMinutes.mod(MINUTES_PER_DAY) != span) {
        warnings.add("$what: stages add up to $stageMinutes min, but start/end are $span min apart")
    }
    return SleepSession(LocalTimes.fromSeconds(start), LocalTimes.fromSeconds(end), stages, "main")
}

// --- bc 12: hourly activity ----------------------------------------------------

private const val HOURLY_ENTRY_LEN = 12

/**
 * Decode a `bc 12` reply: `[daysAgo]` + 24 entries of 12 bytes (03 sections 4.2, 6.3).
 *
 * Entry h (LE): steps u16 [0..1], movement u16 [2..3], distance m u16 [4..5],
 * calories u16 [6..7] in 0.01 kcal, active minutes u8 [8]; bytes 9-11 are stale stack
 * bytes and are ignored. Gives `steps`, `movement`, `distance_m`, `calories` (kcal)
 * and `active_min` at the hour start, duration 3600 s.
 *
 * An entry is "no data" when steps = 0xFFFF (erased flash) or bytes 0-8 are all 0.
 * Hours that have not ended by [now] are skipped (the current hour is still growing).
 * A 1-byte payload (`[daysAgo]`) means "no record for that day": empty, no warning.
 */
fun decodeHourly(frame: ByteArray, today: LocalDate, now: LocalDateTime, warnings: MutableList<String>): List<Sample> {
    val what = "hourly activity"
    val data = bulkPayload(frame, setOf(Protocol.BIGDATA_TYPE_HOURLY), what, warnings) ?: return emptyList()
    if (data.isEmpty()) {
        warnings.add("$what: empty payload")
        return emptyList()
    }
    if (data.size == 1) return emptyList() // no record for that day
    val daysAgo = data.u8(0)
    if (daysAgo > Protocol.MAX_HISTORY_DAYS) {
        warnings.add("$what: reply claims to be $daysAgo days old (more than ${Protocol.MAX_HISTORY_DAYS}); skipped")
        return emptyList()
    }
    val full = 1 + 24 * HOURLY_ENTRY_LEN
    if (data.size < full) {
        warnings.add("$what: ${data.size} of $full payload bytes; decoded the complete hours only")
    } else if (data.size > full) {
        warnings.add("$what: ${data.size - full} bytes after the 24 hours ignored")
    }
    val hours = minOf(24, (data.size - 1) / HOURLY_ENTRY_LEN)
    val midnight = LocalTimes.midnightSeconds(LocalTimes.minusDays(today, daysAgo))
    val nowSeconds = LocalTimes.toSeconds(now)
    val out = mutableListOf<Sample>()
    for (h in 0 until hours) {
        val o = 1 + h * HOURLY_ENTRY_LEN
        val steps = data.le16(o)
        if (steps == 0xFFFF) continue
        var anyByte = false
        for (k in 0 until 9) if (data[o + k].toInt() != 0) anyByte = true
        if (!anyByte) continue
        val startSeconds = midnight + h * 3600L
        if (startSeconds + 3600L > nowSeconds) continue
        val start = LocalTimes.fromSeconds(startSeconds)
        out.add(Sample("steps", start, 3600, steps.toDouble()))
        out.add(Sample("movement", start, 3600, data.le16(o + 2).toDouble()))
        out.add(Sample("distance_m", start, 3600, data.le16(o + 4).toDouble()))
        out.add(Sample("calories", start, 3600, data.le16(o + 6) / 100.0))
        out.add(Sample("active_min", start, 3600, data.u8(o + 8).toDouble()))
    }
    return out
}

// --- bc 42: workout list ---------------------------------------------------------

/**
 * Decode a `bc 42` reply: `[count]`, then per workout (newest first)
 * `[recLen][sport type]` + TLVs `[tlvLen][id][value LE]` (tlvLen = 2 + value size).
 *
 * Known ids: 01 start (UTC+8 epoch, the key), 02 duration s, 03 distance m, 04 calories
 * (cal), 05 average speed, 06 max speed cm/s, 07/08/09 HR avg/min/max, 0d cadence,
 * 13 steps. Every TLV (unknown ids included) is kept in [Workout.tlvHex]. A record
 * without TLV 01 is skipped. Damaged lengths stop the walk with a warning.
 */
fun decodeWorkouts(frame: ByteArray, warnings: MutableList<String>): List<Workout> {
    val what = "workouts"
    val data = bulkPayload(frame, setOf(Protocol.BIGDATA_TYPE_WORKOUTS), what, warnings) ?: return emptyList()
    if (data.isEmpty()) {
        warnings.add("$what: empty payload")
        return emptyList()
    }
    val count = data.u8(0)
    val out = mutableListOf<Workout>()
    var i = 1
    var records = 0
    while (i < data.size) {
        val recLen = data.u8(i)
        if (recLen < 2) {
            warnings.add("$what: record length $recLen at byte $i makes no sense; stopped")
            break
        }
        if (i + recLen > data.size) {
            warnings.add("$what: record at byte $i runs past the end of the frame; stopped")
            break
        }
        records++
        decodeWorkoutRecord(data, i, recLen, warnings)?.let { out.add(it) }
        i += recLen
    }
    if (records != count) warnings.add("$what: frame declares $count workouts, found $records")
    return out
}

private val WORKOUT_TLV_SIZES: Map<Int, Int> = mapOf(
    0x01 to 4, 0x02 to 2, 0x03 to 2, 0x04 to 4, 0x05 to 2, 0x06 to 2,
    0x07 to 1, 0x08 to 1, 0x09 to 1, 0x0D to 1, 0x13 to 4,
)

private fun decodeWorkoutRecord(data: ByteArray, at: Int, recLen: Int, warnings: MutableList<String>): Workout? {
    val what = "workouts"
    val sportType = data.u8(at + 1)
    val end = at + recLen
    val values = mutableMapOf<Int, Long>()
    var j = at + 2
    while (j < end) {
        if (j + 2 > end) {
            warnings.add("$what: stray byte at the end of a record")
            break
        }
        val tlvLen = data.u8(j)
        val id = data.u8(j + 1)
        if (tlvLen < 2 || j + tlvLen > end) {
            warnings.add("$what: TLV 0x${Protocol.hex2(id)} with length $tlvLen does not fit the record; rest skipped")
            break
        }
        val size = tlvLen - 2
        val known = WORKOUT_TLV_SIZES[id]
        if (known != null) {
            if (size != known) warnings.add("$what: TLV 0x${Protocol.hex2(id)} has $size bytes, expected $known")
            if (size in 1..4) values[id] = data.leN(j + 2, size)
        }
        j += tlvLen
    }
    val startRaw = values[0x01]
    if (startRaw == null) {
        warnings.add("$what: a record of sport type $sportType has no start time (TLV 01); skipped")
        return null
    }
    fun int(id: Int): Int? = values[id]?.toInt()
    return Workout(
        startRaw = startRaw,
        sportType = sportType,
        startLocal = Protocol.workoutLocalStart(startRaw),
        durationS = int(0x02),
        distanceM = int(0x03),
        caloriesCal = int(0x04),
        avgSpeed = int(0x05),
        maxSpeedCms = int(0x06),
        hrAvg = int(0x07),
        hrMin = int(0x08),
        hrMax = int(0x09),
        cadence = int(0x0D),
        steps = int(0x13),
        tlvHex = Protocol.toHex(data.copyOfRange(at + 2, end)),
    )
}

// --- bc 43 -> 44 / 45: workout heart rate ------------------------------------------

/** HR samples a workout record holds; anything after them is not real data. */
const val WORKOUT_HR_MAX_SAMPLES = 80

/**
 * Collects the reply to `bc 43 <type> <start>`:
 *
 *     44 [00][chunks LE16][interval][01][11]      found; then chunks x 45
 *     45 [i LE16][samples...]                     chunk i = 1..chunks, one bpm per byte
 *     44 [01][type][start LE32]                   not found      (status 1)
 *     44 [02][type]                               type invalid   (status 2)
 *     43 [s]                                      status frame for the request itself
 *
 * [feed] returns true when the exchange is complete. [status] is the 44 status (or
 * the status-frame byte); [result] is set only when the workout was found (status 0),
 * with the first [WORKOUT_HR_MAX_SAMPLES] samples. A `44` with status 0 and 0 chunks
 * is complete at once with an empty list. Never throws.
 */
class WorkoutHrAssembler(val type: Int, val startRaw: Long) {
    var result: WorkoutHr? = null
        private set
    var status: Int? = null
        private set
    val warnings: MutableList<String> = mutableListOf()

    private var chunks: Int? = null
    private var interval = 0
    private val parts = sortedMapOf<Int, ByteArray>()
    private var done = false

    /** True when the exchange is complete. */
    fun feed(frame: ByteArray): Boolean {
        if (done) {
            warnings.add("workout hr: frame after the end of the reply ignored")
            return true
        }
        val what = "workout hr"
        val types = setOf(
            Protocol.BIGDATA_TYPE_WORKOUT_HR_HEAD,
            Protocol.BIGDATA_TYPE_WORKOUT_HR_CHUNK,
            Protocol.BIGDATA_TYPE_WORKOUT_HR_REQ,
        )
        val data = bulkPayload(frame, types, what, warnings) ?: return false
        when (frame.u8(1)) {
            Protocol.BIGDATA_TYPE_WORKOUT_HR_REQ -> {
                status = if (data.isNotEmpty()) data.u8(0) else null
                warnings.add("$what: the ring refused the request (status ${status ?: "none"})")
                done = true
            }
            Protocol.BIGDATA_TYPE_WORKOUT_HR_HEAD -> head(data)
            else -> chunk(data)
        }
        return done
    }

    private fun head(data: ByteArray) {
        val what = "workout hr"
        if (chunks != null) {
            warnings.add("$what: a second 44 frame ignored")
            return
        }
        if (data.isEmpty()) {
            warnings.add("$what: empty 44 frame")
            done = true
            return
        }
        val s = data.u8(0)
        status = s
        if (s != 0) {
            done = true
            return
        }
        if (data.size < 4) {
            warnings.add("$what: 44 frame has ${data.size} of 6 bytes")
            done = true
            return
        }
        val n = data.le16(1)
        chunks = n
        interval = data.u8(3)
        if (n == 0) finish()
    }

    private fun chunk(data: ByteArray) {
        val what = "workout hr"
        val n = chunks
        if (n == null) {
            warnings.add("$what: 45 frame before the 44 frame ignored")
            return
        }
        if (data.size < 2) {
            warnings.add("$what: 45 frame of ${data.size} bytes ignored")
            return
        }
        val i = data.le16(0)
        if (i < 1 || i > n) {
            warnings.add("$what: chunk $i of $n ignored")
            return
        }
        if (i in parts) warnings.add("$what: chunk $i received twice; the last one kept")
        parts[i] = data.copyOfRange(2, data.size)
        if (i == n) {
            if (parts.size < n) warnings.add("$what: ${n - parts.size} of $n chunks missing")
            finish()
        }
    }

    private fun finish() {
        val all = parts.values.flatMap { bytes -> bytes.map { it.toInt() and 0xFF } }
        if (all.size > WORKOUT_HR_MAX_SAMPLES) {
            warnings.add("workout hr: ${all.size} samples, only the first $WORKOUT_HR_MAX_SAMPLES are real")
        }
        result = WorkoutHr(startRaw, type, interval, all.take(WORKOUT_HR_MAX_SAMPLES))
        done = true
    }
}

// --- bc 5a: identity strings ----------------------------------------------------------

/** TLV ids whose value is binary (MAC, advertising option byte): given as hex, not text. */
private val IDENTITY_BINARY_IDS = setOf(0x02, 0x07)

/**
 * Decode a `bc 5a` reply to `5a 01` / `5a 03`: `[sub][01][count]` then
 * TLVs `[id][len][data]`, walked by remaining length (count is ignored: it is always 06).
 * A TLV whose len runs past the payload (the strlen() MAC bug) is cut to the remaining
 * bytes with a warning. Ids 2 (MAC) and 7 (option byte) are given as hex; the others as
 * text up to the first 0 byte (a non-printable byte becomes '?').
 */
fun decodeIdentity(frame: ByteArray, warnings: MutableList<String>): Map<Int, String> {
    val what = "identity"
    val data = bulkPayload(frame, setOf(Protocol.BIGDATA_TYPE_IDENTITY), what, warnings) ?: return emptyMap()
    if (data.size < 3) {
        warnings.add("$what: ${data.size} of at least 3 prefix bytes; nothing decoded")
        return emptyMap()
    }
    val sub = data.u8(0)
    if (sub != 0x01 && sub != 0x03) warnings.add("$what: reply to sub-command $sub, expected 1 or 3")
    if (data.u8(1) != 0x01) warnings.add("$what: second byte is ${data.u8(1)}, expected 1")
    val out = linkedMapOf<Int, String>()
    var i = 3
    while (i < data.size) {
        if (i + 2 > data.size) {
            warnings.add("$what: stray byte at the end of the frame")
            break
        }
        val id = data.u8(i)
        var len = data.u8(i + 1)
        val from = i + 2
        if (from + len > data.size) {
            warnings.add("$what: field $id declares $len bytes, only ${data.size - from} left; cut")
            len = data.size - from
        }
        val value = data.copyOfRange(from, from + len)
        if (id in out) warnings.add("$what: field $id appears twice; the last one kept")
        out[id] = if (id in IDENTITY_BINARY_IDS) Protocol.toHex(value) else identityText(value)
        i = from + len
    }
    return out
}

private fun identityText(value: ByteArray): String {
    val sb = StringBuilder()
    for (b in value) {
        val c = b.toInt() and 0xFF
        if (c == 0) break
        sb.append(if (c in 0x20..0x7E) c.toChar() else '?')
    }
    return sb.toString()
}

/**
 * Seconds from the workout start of each of the [n] HR samples of a `43` series.
 * The interval byte is the low byte of a u16 that doubles as the workout
 * grows, so 0 means 256 (long workouts); with a known [durationS] the interval is checked
 * against duration / n. The series starts when HR first locked, not at the workout start,
 * so it is anchored to the END: t0 = duration - n * interval (never before the start).
 * Returns the offsets and the interval used.
 */
fun workoutHrOffsets(n: Int, intervalS: Int, durationS: Int?): Pair<List<Long>, Int> {
    if (n <= 0) return emptyList<Long>() to intervalS.coerceAtLeast(0)
    var interval = if (intervalS <= 0) 256 else intervalS
    if (durationS != null && durationS > 0 && intervalS <= 0) {
        // Derive from the duration when the byte wrapped: the power of two closest to duration / n.
        val est = durationS.toDouble() / n
        var p = 1
        while (p * 2 <= est * 1.5 && p < 65_536) p *= 2
        interval = p
    }
    val t0 = if (durationS != null && durationS > 0) (durationS.toLong() - n.toLong() * interval).coerceAtLeast(0L) else 0L
    return List(n) { i -> t0 + i.toLong() * interval } to interval
}
