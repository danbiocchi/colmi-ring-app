package dev.ringlab.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/*
 * Decoders for the history a ring stores. A port of the Python
 * reference decoder history.py (proven on real rings).
 *
 * Pure logic: no Bluetooth, no file IO. Each 16-byte history command gets a
 * small collector: the transport feeds it every reply packet for ONE request,
 * asks `done`, then takes `samples()`. Big-data frames (sleep, SpO2,
 * temperature) are decoded whole by the decode* functions.
 *
 * Nothing here throws on bad ring data. Short packets, wrong sequence numbers,
 * counts that disagree and lengths that overrun are skipped and described in a
 * `warnings` list. Raw packets are kept elsewhere, so decoding can be re-run.
 *
 * All times are LOCAL wall-clock, as the ring stores them.
 */

val METRICS: List<String> = listOf(
    "hr",
    "steps",
    "calories",
    "distance_m",
    "stress",
    "hrv",
    "spo2_min",
    "spo2_max",
    "skin_temp_c",
)

/**
 * Stage 0 is a gap with no data (only inside merged naps). Firmware 1.0 has no stage
 * split: there stage 2 is every asleep minute ([FirmwareRules.SLEEP_STAGES_V1], "asleep").
 */
val SLEEP_STAGES: Map<Int, String> =
    mapOf(0x00 to "gap", 0x02 to "light", 0x03 to "deep", 0x04 to "rem", 0x05 to "awake")

const val MINUTES_PER_DAY = 1440
const val SEQ_EMPTY = 0xFF

/**
 * Big-data day blocks carry a daysAgo byte. The rings keep about a week, so a
 * block that claims to be older than this is garbage or padding, not data.
 */
const val MAX_DAYS_AGO = 14
/** The activity store has 1-hour resolution: 43 labels hour h with "quarter" index 4h. */
const val ACTIVITY_SLOT_SECONDS = 3600
const val SEQ_ACTIVITY_HEADER = 0xF0

data class Sample(
    val metric: String,
    /** local wall-clock */
    val start: LocalDateTime,
    val durationS: Int,
    val value: Double,
)

data class SleepStage(
    /** "light", "deep", "rem", "awake", "gap" or "unknown_<id>" */
    val stage: String,
    val start: LocalDateTime,
    val minutes: Int,
)

data class SleepSession(
    val start: LocalDateTime,
    val end: LocalDateTime,
    val stages: List<SleepStage>,
    /** "main" (`27` night sleep) or "nap" (`3e`). */
    val kind: String = "main",
)

/** What the transport needs from the collector of one 16-byte history request. */
interface HistoryCollector {
    /** The reply is complete; feed nothing more. */
    val done: Boolean

    /** The ring answered "no data". */
    val empty: Boolean
    val warnings: List<String>

    /** One reply packet. Never throws; anything odd goes to [warnings]. */
    fun feed(packet: ByteArray?)
    fun samples(): List<Sample>
}

private fun validInterval(minutes: Int): Boolean = minutes in 1..60 && MINUTES_PER_DAY % minutes == 0

private fun isPacket(packet: ByteArray?, opcode: Int): Boolean =
    packet != null && packet.size == Protocol.PACKET_LEN && Protocol.u(packet, 0) == opcode

// --- Slot collectors: heart rate, stress, HRV ---------------------------------

/**
 * Shared logic for replies that are a header plus packets of 1-byte slots.
 *
 * Sequence byte [1]: 0xff = no data, 0x00 = header, 1..n = data. Packet 1
 * carries `firstCount` values starting at `firstOffset`; every later
 * packet carries 13 values from byte 2. A value of 0 means "no reading".
 * Values are placed by sequence number, so a lost packet leaves a gap
 * instead of shifting everything after it.
 *
 * Guards against the tail of a PREVIOUS reply arriving late (docs section
 * 6c): data packets are ignored until the header or packet 1 of this reply
 * has been seen, and a "no data" packet discards anything collected so far.
 * A subclass can also reject the whole reply ([rejected]); then samples()
 * returns nothing.
 */
abstract class SlotCollector internal constructor(
    val day: LocalDate,
    val now: LocalDateTime?,
    private val name: String,
    private val opcode: Int,
    private val metric: String,
    internal val defaultInterval: Int,
    private val firstOffset: Int,
    private val firstCount: Int,
    internal val fallbackLastSeq: Int, // last data packet when no header arrived
) : HistoryCollector {
    final override var done: Boolean = false
        private set
    final override var empty: Boolean = false
        private set
    private val warningList = mutableListOf<String>()
    final override val warnings: List<String> get() = warningList
    var intervalMinutes: Int = defaultInterval
        internal set

    /** From the header, includes the header. Null until a usable header arrived. */
    var packetCount: Int? = null
        internal set

    /** The header packet as received, if any. */
    var headerHex: String? = null
        private set

    /** True: the reply belongs to something else; nothing is emitted. */
    var rejected: Boolean = false
        internal set
    internal val values = mutableMapOf<Int, Int>() // slot index -> raw byte
    private var lastSeq = 0
    private var started = false // header or packet 1 of THIS reply seen

    internal fun warn(text: String) {
        warningList.add("$name: $text")
    }

    final override fun feed(packet: ByteArray?) {
        if (packet == null || !isPacket(packet, opcode)) {
            warn("ignored something that is not a 16-byte reply to this request")
            return
        }
        if (done) {
            warn("packet after the end of the reply ignored")
            return
        }
        val seq = Protocol.u(packet, 1)
        if (seq == SEQ_EMPTY) {
            if (values.isNotEmpty()) {
                // The ring says this request has no data, so what arrived
                // before was the late tail of an earlier reply.
                warn("'no data' after ${values.size} values; they were discarded")
                values.clear()
            }
            empty = true
            done = true
            return
        }
        if (seq == 0) {
            started = true
            headerHex = Protocol.toHex(packet)
            header(packet)
            return
        }
        if (seq == 1) {
            started = true
        } else if (!started) {
            warn(
                "packet $seq arrived before the start of this reply " +
                    "(late packet of an earlier request?); ignored"
            )
            return
        }
        if (seq != lastSeq + 1) warn("expected packet ${lastSeq + 1}, got $seq")
        val last = lastDataSeq()
        if (seq > last) {
            warn("packet $seq is past the last expected packet $last; ignored")
            return
        }
        lastSeq = seq
        val index: Int
        val from: Int
        val count: Int
        if (seq == 1) {
            firstPacket(packet)
            index = 0
            from = firstOffset
            count = firstCount
        } else {
            index = firstCount + 13 * (seq - 2)
            from = 2
            count = 13
        }
        if (!rejected) {
            for (offset in 0 until count) values[index + offset] = Protocol.u(packet, from + offset)
        }
        if (seq == last) done = true
    }

    /**
     * Heart-rate layout (the only one documented): [2] = total
     * packets including the header, [3] = minutes per slot.
     */
    internal open fun header(packet: ByteArray) {
        val count = Protocol.u(packet, 2)
        val interval = Protocol.u(packet, 3)
        if (count >= 2) {
            packetCount = count
        } else {
            warn("header packet count $count makes no sense; using the default")
        }
        if (validInterval(interval)) {
            intervalMinutes = interval
        } else if (interval != 0) {
            warn("header interval $interval min is not usable; assuming $defaultInterval")
        }
    }

    internal open fun lastDataSeq(): Int = packetCount?.let { it - 1 } ?: fallbackLastSeq

    internal open fun firstPacket(packet: ByteArray) {}

    final override fun samples(): List<Sample> {
        if (rejected) return emptyList()
        val slots = MINUTES_PER_DAY / intervalMinutes
        val startOfDay = LocalTimes.midnightSeconds(day)
        val out = mutableListOf<Sample>()
        for (index in values.keys.sorted()) {
            val value = values.getValue(index)
            if (value == 0 || index >= slots) continue
            val start = LocalTimes.fromSeconds(startOfDay + index.toLong() * intervalMinutes * 60)
            if (now != null && start > now) continue // stale bytes in slots that are still in the future
            out.add(Sample(metric, start, intervalMinutes * 60, value.toDouble()))
        }
        return out
    }
}

/**
 * Reply to 15 <ts>: one day of heart rate.
 *
 * Header [2] = packet count, [3] = minutes per slot (5 if missing). Packet 1
 * = echoed timestamp [2..5] + 9 values; later packets 13 values. Pass [now]
 * (local) so slots later than now are dropped: today's reply can hold
 * stale values from an earlier day there.
 *
 * If packet 1 is stamped with another day than the one asked for, the reply
 * is not this request's (a late packet 1 of the previous day's reply) and
 * nothing from it is emitted. A stamp of 0 is taken as "no stamp".
 */
class HrDayCollector(day: LocalDate, now: LocalDateTime? = null) : SlotCollector(
    day = day,
    now = now,
    name = "HrDayCollector",
    opcode = Protocol.OP_HR_HISTORY,
    metric = "hr",
    defaultInterval = 5,
    firstOffset = 6,
    firstCount = 9,
    fallbackLastSeq = 23, // 9 + 22 * 13 = 295 values >= 288 five-minute slots
) {
    override fun firstPacket(packet: ByteArray) {
        // The timestamp echoes the request (local time written as UTC).
        val ts = Protocol.le(packet, 2, 4).toLong() and 0xFFFFFFFFL
        val echoed = LocalTimes.dateFromSeconds(ts)
        if (ts == 0L) {
            warn("packet 1 carries no timestamp; keeping the requested day")
        } else if (echoed != day) {
            rejected = true
            values.clear()
            warn("reply is stamped $echoed, expected $day; reply NOT stored (the raw packets are kept)")
        }
    }
}

/**
 * Stress / HRV: packet 1 has the day index at [2] and 12 values from [3];
 * later packets 13 values; always 30-minute slots; done at data packet 4.
 *
 * The meaning of the header packet's bytes is NOT documented for these two
 * commands, so the header never changes the layout. It is kept in
 * `headerHex`, and a byte 3 that is neither 0 nor 30 is reported.
 */
abstract class HalfHourCollector internal constructor(
    val daysAgo: Int,
    today: LocalDate,
    now: LocalDateTime?,
    name: String,
    opcode: Int,
    metric: String,
) : SlotCollector(
    day = LocalTimes.minusDays(today, daysAgo),
    now = now,
    name = name,
    opcode = opcode,
    metric = metric,
    defaultInterval = 30,
    firstOffset = 3,
    firstCount = 12,
    fallbackLastSeq = 4,
) {
    override fun header(packet: ByteArray) {
        val b3 = Protocol.u(packet, 3)
        if (b3 != 0 && b3 != defaultInterval) {
            warn(
                "header byte 3 is $b3 (0 or $defaultInterval expected); " +
                    "still decoded as $defaultInterval-minute slots"
            )
        }
    }

    override fun lastDataSeq(): Int = fallbackLastSeq

    override fun firstPacket(packet: ByteArray) {
        // Byte 2 of packet 1 is the day index on real captures. One client
        // reads it as a data value instead, so the requested day is trusted
        // and a mismatch is only reported.
        val b2 = Protocol.u(packet, 2)
        if (b2 != daysAgo) warn("packet 1 byte 2 is $b2, expected day index $daysAgo")
    }
}

/** Reply to 37: today's stress, one value per 30 minutes. */
class StressCollector(today: LocalDate, now: LocalDateTime? = null) :
    HalfHourCollector(0, today, now, "StressCollector", Protocol.OP_STRESS_HISTORY, "stress")

/** Reply to 37 <daysAgo>: one day of stress, one value per 30 minutes (same layout as [StressCollector]). */
class StressDayCollector(daysAgo: Int, today: LocalDate, now: LocalDateTime? = null) :
    HalfHourCollector(daysAgo, today, now, "StressDayCollector", Protocol.OP_STRESS_HISTORY, "stress")

/** Reply to 39 <daysAgo>: one day of HRV (ms), one value per 30 minutes. */
class HrvDayCollector(daysAgo: Int, today: LocalDate, now: LocalDateTime? = null) :
    HalfHourCollector(daysAgo, today, now, "HrvDayCollector", Protocol.OP_HRV_HISTORY, "hrv")

// --- Activity -----------------------------------------------------------------

/**
 * Reply to 43 <daysAgo> 0f 00 5f 01: steps, calories, distance for one day.
 *
 * [1] = 0xff: no data. [1] = 0xf0: header ([3] == 1 means calories are
 * stored /10). Otherwise one packet per non-empty slot: [1..3] date BCD,
 * [4] "quarter" index Q, [5] packet index, [6] packet total,
 * [7-8] calories, [9-10] steps, [11-12] distance in metres (LE16).
 * Done when [5] == [6] - 1.
 *
 * The store is HOURLY: the ring labels hour h
 * with Q = 4h. Each slot starts at midnight + (Q / 4) h and lasts 3600 s; a Q
 * that is not a multiple of 4 is counted in hour Q / 4, with a warning.
 *
 * Calories are emitted in kcal: raw / 100 when the header flag is
 * set, and also when there is no header at all (we always send byte 5 = 1);
 * raw / 1000 when a header says the flag is off (the ring then sent the stored
 * value x 10 truncated to 16 bits, so a "calories may have wrapped" warning is
 * added). Timestamps use the date in each packet (what the ring says).
 */
class ActivityDayCollector(
    val daysAgo: Int,
    today: LocalDate,
    val now: LocalDateTime? = null,
) : HistoryCollector {
    val day: LocalDate = LocalTimes.minusDays(today, daysAgo)
    override var done: Boolean = false
        private set
    override var empty: Boolean = false
        private set
    private val warningList = mutableListOf<String>()
    override val warnings: List<String> get() = warningList

    /** Null until a header is seen. */
    var caloriesX10: Boolean? = null
        private set

    // start (local seconds) -> calories, steps, distance
    private val slots = mutableMapOf<Long, IntArray>()
    private var nextIndex = 0

    private fun warn(text: String) {
        warningList.add("ActivityDayCollector: $text")
    }

    override fun feed(packet: ByteArray?) {
        if (packet == null || !isPacket(packet, Protocol.OP_ACTIVITY_HISTORY)) {
            warn("ignored something that is not a 16-byte reply to this request")
            return
        }
        if (done) {
            warn("packet after the end of the reply ignored")
            return
        }
        val b1 = Protocol.u(packet, 1)
        if (b1 == SEQ_EMPTY) {
            empty = slots.isEmpty()
            done = true
            return
        }
        if (b1 == SEQ_ACTIVITY_HEADER) {
            caloriesX10 = Protocol.u(packet, 3) == 1
            return
        }
        val index = Protocol.u(packet, 5)
        val total = Protocol.u(packet, 6)
        if (index != nextIndex) warn("expected packet index $nextIndex, got $index")
        nextIndex = index + 1
        slot(packet)
        if (total == 0 || index >= total) warn("packet index $index of $total makes no sense")
        if (index + 1 >= total) done = true
    }

    private fun slot(packet: ByteArray) {
        val date = try {
            LocalDate(
                2000 + Protocol.fromBcd(Protocol.u(packet, 1)),
                Protocol.fromBcd(Protocol.u(packet, 2)),
                Protocol.fromBcd(Protocol.u(packet, 3)),
            )
        } catch (e: IllegalArgumentException) {
            warn("bad date bytes ${Protocol.toHex(packet.copyOfRange(1, 4))}; packet skipped")
            return
        }
        val quarter = Protocol.u(packet, 4)
        if (quarter > 95) {
            warn("quarter-hour index $quarter is out of range; packet skipped")
            return
        }
        if (date != day) warn("packet is dated $date, expected $day; keeping the packet's date")
        if (quarter % 4 != 0) warn("quarter index $quarter is not a multiple of 4; counted in hour ${quarter / 4}")
        val start = LocalTimes.midnightSeconds(date) + (quarter / 4) * 3600L
        slots[start] = intArrayOf(Protocol.le(packet, 7, 2), Protocol.le(packet, 9, 2), Protocol.le(packet, 11, 2))
    }

    override fun samples(): List<Sample> {
        if (slots.isNotEmpty() && caloriesX10 == null) {
            caloriesX10 = true
            warn("no header packet; assuming calories are stored /10 (we always ask for it)")
        } else if (slots.isNotEmpty() && caloriesX10 == false) {
            warn("header says calories are not stored /10; calories may have wrapped")
        }
        // Python: round(raw * 0.01 or 0.001, 3). Dividing gives the same double for every raw 0..65535.
        val rawPerKcal = if (caloriesX10 == true) 100.0 else 1000.0
        val duration = ACTIVITY_SLOT_SECONDS
        val out = mutableListOf<Sample>()
        for (startSeconds in slots.keys.sorted()) {
            val start = LocalTimes.fromSeconds(startSeconds)
            if (now != null && start > now) continue
            val (calories, steps, distance) = slots.getValue(startSeconds)
            if (steps != 0) out.add(Sample("steps", start, duration, steps.toDouble()))
            if (calories != 0) out.add(Sample("calories", start, duration, calories / rawPerKcal))
            if (distance != 0) out.add(Sample("distance_m", start, duration, distance.toDouble()))
        }
        return out
    }
}

// --- Big data -----------------------------------------------------------------

/** Check a big-data frame and return its payload, or null (with a warning). */
private fun payload(frame: ByteArray?, expectedType: Int, what: String, warnings: MutableList<String>): ByteArray? {
    val header = Protocol.bigDataHeader(frame)
    if (frame == null || header == null) {
        warnings.add("$what: not a big-data frame")
        return null
    }
    if (header.type != expectedType) {
        warnings.add(
            "$what: frame type is 0x${Protocol.hex2(header.type)}, expected 0x${Protocol.hex2(expectedType)}"
        )
        return null
    }
    if (frame.size < Protocol.BIGDATA_HEADER_LEN + header.length) {
        warnings.add(
            "$what: frame is truncated (${frame.size - Protocol.BIGDATA_HEADER_LEN} of ${header.length} payload bytes)"
        )
        return null
    }
    if (!Protocol.bigDataCrcOk(frame)) {
        warnings.add("$what: bad CRC; frame not decoded")
        return null
    }
    return frame.copyOfRange(Protocol.BIGDATA_HEADER_LEN, Protocol.BIGDATA_HEADER_LEN + header.length)
}

private fun implausibleDaysAgo(daysAgo: Int, what: String, warnings: MutableList<String>): Boolean {
    if (daysAgo <= MAX_DAYS_AGO) return false
    warnings.add("$what: block claims to be $daysAgo days old (more than $MAX_DAYS_AGO); skipped")
    return true
}

private fun ByteArray.at(index: Int): Int = this[index].toInt() and 0xFF

/**
 * Decode a `bc 27` sleep frame.
 *
 * Payload: <number of days>, then per night:
 * <daysAgo> <n> <start LE16> <end LE16> then (n - 4) / 2 pairs of
 * <stage> <minutes>. start / end are minutes after midnight; the night ends
 * on (today - daysAgo) and started the evening before if start > end.
 * Problems are appended to [warnings] (if given); nothing is thrown.
 *
 * [v1At]: true for a session START written by firmware 1.0; its stage 2 is "asleep", not "light".
 * Null (the default): every session by the old names, as before.
 */
fun decodeSleep(
    frame: ByteArray?,
    today: LocalDate,
    warnings: MutableList<String>? = null,
    v1At: ((LocalDateTime) -> Boolean)? = null,
): List<SleepSession> =
    decodeSleepBlocks(frame, Protocol.BIGDATA_TYPE_SLEEP, "sleep", "main", today, warnings ?: mutableListOf(), v1At)

/** The day-block layout shared by `27` (main sleep) and `3e` (naps); [what] prefixes every warning. */
private fun decodeSleepBlocks(
    frame: ByteArray?,
    type: Int,
    what: String,
    kind: String,
    today: LocalDate,
    warn: MutableList<String>,
    v1At: ((LocalDateTime) -> Boolean)? = null,
): List<SleepSession> {
    val data = payload(frame, type, what, warn)
    if (data == null || data.isEmpty()) return emptyList()
    val declaredDays = data.at(0)
    val sessions = mutableListOf<SleepSession>()
    var index = 1
    while (index < data.size) {
        if (index + 2 > data.size) {
            warn.add("$what: stray byte at the end of the frame")
            break
        }
        val daysAgo = data.at(index)
        val blockLen = data.at(index + 1)
        val blockStart = index + 2
        val available = minOf(blockLen, data.size - blockStart)
        index += 2 + blockLen
        if (available < blockLen) {
            warn.add("$what: night $daysAgo days ago runs past the end of the frame; stopped")
            break
        }
        if (blockLen < 4) {
            warn.add("$what: night $daysAgo days ago is too short ($blockLen bytes); skipped")
            continue
        }
        if (implausibleDaysAgo(daysAgo, what, warn)) continue
        val startMin = Protocol.le(data, blockStart, 2)
        val endMin = Protocol.le(data, blockStart + 2, 2)
        if (startMin >= MINUTES_PER_DAY || endMin > MINUTES_PER_DAY) {
            warn.add("$what: night $daysAgo days ago has impossible times $startMin/$endMin; skipped")
            continue
        }
        val wakeDay = LocalTimes.midnightSeconds(LocalTimes.minusDays(today, daysAgo))
        val end = wakeDay + endMin * 60L
        var start = wakeDay + startMin * 60L
        if (startMin > endMin) start -= LocalTimes.SECONDS_PER_DAY
        if (blockLen % 2 != 0) warn.add("$what: night $daysAgo days ago has an odd stage byte; ignored")
        val stages = mutableListOf<SleepStage>()
        val v1 = v1At?.invoke(LocalTimes.fromSeconds(start)) == true
        var cursor = start
        var i = 4
        while (i < blockLen - 1) {
            val stageId = data.at(blockStart + i)
            val minutes = data.at(blockStart + i + 1)
            val name = FirmwareRules.stageName(stageId, v1)
            stages.add(SleepStage(name, LocalTimes.fromSeconds(cursor), minutes))
            cursor += minutes * 60L
            i += 2
        }
        if (stages.isNotEmpty() && cursor != end) {
            warn.add(
                "$what: night ending ${LocalTimes.pythonStr(LocalTimes.fromSeconds(end))} has stages adding up to " +
                    "${(cursor - start).floorDiv(60L)} min, " +
                    "but start/end are ${(end - start).floorDiv(60L)} min apart"
            )
        }
        sessions.add(SleepSession(LocalTimes.fromSeconds(start), LocalTimes.fromSeconds(end), stages, kind))
    }
    if (sessions.size != declaredDays) {
        warn.add("$what: frame declares $declaredDays nights, decoded ${sessions.size}")
    }
    return sessions
}

/**
 * Decode a `bc 2a` SpO2 frame: 49-byte day blocks, <daysAgo> + 24 x <max> <min>.
 *
 * The pair order is highest, then lowest.
 *
 * Emits "spo2_min" and "spo2_max" per hour, only when > 0. Hours later than
 * [now] are dropped. A block older than MAX_DAYS_AGO, or a second block for
 * a day already decoded, is skipped with a warning. Non-empty blocks after
 * the daysAgo == 0 block are still decoded but reported.
 */
fun decodeSpo2(
    frame: ByteArray?,
    today: LocalDate,
    warnings: MutableList<String>? = null,
    now: LocalDateTime? = null,
): List<Sample> {
    val warn = warnings ?: mutableListOf()
    val data = payload(frame, Protocol.BIGDATA_TYPE_SPO2, "spo2", warn)
    if (data == null || data.isEmpty()) return emptyList()
    val out = mutableListOf<Sample>()
    val seenDays = mutableSetOf<Int>()
    var index = 0
    while (index < data.size) {
        val blockStart = index
        val blockLen = minOf(49, data.size - blockStart)
        index += 49
        val daysAgo = data.at(blockStart)
        var anyValue = false
        for (i in 1 until blockLen) if (data[blockStart + i].toInt() != 0) anyValue = true
        if (!anyValue) {
            seenDays.add(daysAgo)
            continue // an empty day, or zero padding
        }
        if (implausibleDaysAgo(daysAgo, "spo2", warn)) continue
        if (daysAgo in seenDays) {
            warn.add("spo2: a second block for $daysAgo days ago; skipped")
            continue
        }
        if (0 in seenDays) {
            warn.add("spo2: block for $daysAgo days ago comes after today's block; decoded anyway")
        }
        seenDays.add(daysAgo)
        if (blockLen < 49) {
            warn.add("spo2: block for $daysAgo days ago has $blockLen of 49 bytes; decoded the complete hours only")
        }
        val startOfDay = LocalTimes.midnightSeconds(LocalTimes.minusDays(today, daysAgo))
        for (hour in 0 until (blockLen - 1) / 2) {
            val high = data.at(blockStart + 1 + 2 * hour)
            val low = data.at(blockStart + 2 + 2 * hour)
            val start = LocalTimes.fromSeconds(startOfDay + hour * 3600L)
            if (now != null && start > now) continue
            if (low != 0) out.add(Sample("spo2_min", start, 3600, low.toDouble()))
            if (high != 0) out.add(Sample("spo2_max", start, 3600, high.toDouble()))
        }
    }
    return out
}

/**
 * Decode a `bc 25` skin-temperature frame.
 *
 * Day blocks: <daysAgo> <interval minutes, normally 0x1e> then
 * 1440 / interval values; deg C = raw / 10 + 20; 0 = no reading. A block
 * with no values after the two header bytes is an empty day. The ring sends
 * each day as its own frame; a frame holding several blocks also decodes.
 * daysAgo == 0 is today's data, not an end marker.
 */
fun decodeTemperature(
    frame: ByteArray?,
    today: LocalDate,
    warnings: MutableList<String>? = null,
    now: LocalDateTime? = null,
): List<Sample> {
    val warn = warnings ?: mutableListOf()
    val data = payload(frame, Protocol.BIGDATA_TYPE_TEMPERATURE, "temperature", warn)
    if (data == null || data.isEmpty()) return emptyList()
    val out = mutableListOf<Sample>()
    var index = 0
    while (index < data.size) {
        if (index + 2 > data.size) {
            warn.add("temperature: stray byte at the end of the frame")
            break
        }
        val daysAgo = data.at(index)
        val interval = data.at(index + 1)
        if (!validInterval(interval)) {
            warn.add("temperature: interval $interval min is not usable; stopped")
            break
        }
        val count = MINUTES_PER_DAY / interval
        val valuesStart = index + 2
        val available = minOf(count, data.size - valuesStart)
        index += 2 + count
        if (implausibleDaysAgo(daysAgo, "temperature", warn)) continue
        if (available in 1 until count) {
            warn.add("temperature: block for $daysAgo days ago has $available of $count values")
        }
        val startOfDay = LocalTimes.midnightSeconds(LocalTimes.minusDays(today, daysAgo))
        for (slot in 0 until available) {
            val raw = data.at(valuesStart + slot)
            if (raw == 0) continue
            val start = LocalTimes.fromSeconds(startOfDay + slot.toLong() * interval * 60)
            if (now != null && start > now) continue
            // Python: round(raw / 10 + 20, 1). (raw + 200) / 10.0 is the same double for every raw 0..255.
            out.add(Sample("skin_temp_c", start, interval * 60, (raw + 200) / 10.0))
        }
    }
    return out
}

// --- Several frames of one exchange ----------------------------------------

/**
 * Decode the frames of one `bc 27` exchange: an optional `3e` (naps) frame, then the
 * `27` (main sleep) frame. Both use the [decodeSleep] layout; `3e` sessions get
 * kind "nap" (warnings prefixed "naps:"), `27` sessions kind "main". Stage 0 is "gap".
 *
 * While a sleep is in progress both commands can return the same live record.
 * A nap with exactly the start and end of a main
 * session is therefore dropped, with a warning. Frames of any other type are
 * skipped with a warning. Never throws.
 */
fun decodeSleepFrames(
    frames: List<ByteArray>,
    today: LocalDate,
    warnings: MutableList<String>,
    /** As for [decodeSleep]: true for a session start written by firmware 1.0. */
    v1At: ((LocalDateTime) -> Boolean)? = null,
): List<SleepSession> {
    val naps = mutableListOf<SleepSession>()
    val mains = mutableListOf<SleepSession>()
    for (frame in frames) {
        when (Protocol.bigDataHeader(frame)?.type) {
            Protocol.BIGDATA_TYPE_NAPS ->
                naps += decodeSleepBlocks(frame, Protocol.BIGDATA_TYPE_NAPS, "naps", "nap", today, warnings, v1At)
            Protocol.BIGDATA_TYPE_SLEEP ->
                mains += decodeSleepBlocks(frame, Protocol.BIGDATA_TYPE_SLEEP, "sleep", "main", today, warnings, v1At)
            null -> warnings.add("sleep frames: not a big-data frame; skipped")
            else -> warnings.add(
                "sleep frames: unexpected frame type 0x${Protocol.hex2(Protocol.bigDataHeader(frame)!!.type)}; skipped"
            )
        }
    }
    val keptNaps = naps.filter { nap ->
        val duplicate = mains.any { it.start == nap.start && it.end == nap.end }
        if (duplicate) {
            warnings.add(
                "naps: ${LocalTimes.pythonStr(nap.start)} -> ${LocalTimes.pythonStr(nap.end)} is the same record " +
                    "as the main sleep (live record); dropped"
            )
        }
        !duplicate
    }
    return keptNaps + mains
}

/** The most frames one `bc 25 <days 0..6>` exchange can give: days 6..1, then today. */
const val TEMPERATURE_MAX_FRAMES = 7

/**
 * Decode the frames of one `bc 25` exchange (one frame per day, today's last).
 *
 * Every reading gives `skin_temp_c` (the REPORTED, remapped value: raw / 10 + 20) and,
 * when the remap can be inverted, `skin_temp_est_c` = [Temperature.skinEstimate] with
 * the same start and duration. At most [TEMPERATURE_MAX_FRAMES] frames
 * are decoded; the day-0 frame is the end marker, so frames after it are ignored, and
 * a second frame for a day already decoded is skipped. Problems go to [warnings].
 *
 * [eraAt] (firmware 1.0): the firmware era of a slot start. OLD (and a null [eraAt], the
 * default): as above. V1: `skin_temp_est_c` is the reading itself, because 1.0 stores the raw skin temperature (no
 * remap to undo). UNKNOWN: no `skin_temp_est_c` (neither rule is known to apply). `skin_temp_c` is the same in all.
 */
fun decodeTemperatureFrames(
    frames: List<ByteArray>,
    today: LocalDate,
    warnings: MutableList<String>,
    /** The future-slot guard (as for SpO2 / HR / stress): today's slots after [now] are dropped. */
    now: LocalDateTime? = null,
    eraAt: ((LocalDateTime) -> FwEra)? = null,
): List<Sample> {
    val out = mutableListOf<Sample>()
    val seenDays = mutableSetOf<Int>()
    for ((index, frame) in frames.withIndex()) {
        if (index >= TEMPERATURE_MAX_FRAMES) {
            warnings.add("temperature: ${frames.size} frames, more than $TEMPERATURE_MAX_FRAMES; the rest ignored")
            break
        }
        val header = Protocol.bigDataHeader(frame)
        val firstDay = if (header != null && frame.size > Protocol.BIGDATA_HEADER_LEN && header.length > 0) {
            frame[Protocol.BIGDATA_HEADER_LEN].toInt() and 0xFF
        } else {
            null
        }
        if (firstDay != null && firstDay in seenDays) {
            warnings.add("temperature: a second frame for $firstDay days ago; skipped")
            continue
        }
        val reported = decodeTemperature(frame, today, warnings, now)
        if (firstDay != null) seenDays.add(firstDay)
        for (s in reported) {
            out.add(s)
            val estimate = if (eraAt == null) Temperature.skinEstimate(s.value) else FirmwareRules.skinEstimate(s.value, eraAt(s.start))
            if (estimate != null) out.add(Sample("skin_temp_est_c", s.start, s.durationS, estimate))
        }
        if (firstDay == 0) {
            if (index < frames.size - 1) {
                warnings.add("temperature: ${frames.size - 1 - index} frame(s) after today's frame ignored")
            }
            break
        }
    }
    return out
}

/**
 * Reply to `93` (firmware version): first an ack `93 00 ...`, then `93` + up to 14
 * ASCII bytes (`3.00.03_260929`). Done on the first frame whose byte [1] is not 0.
 */
class FirmwareVersionCollector : HistoryCollector {
    var version: String? = null
        private set
    override var done: Boolean = false
        private set
    override val empty: Boolean get() = false
    private val warningList = mutableListOf<String>()
    override val warnings: List<String> get() = warningList

    override fun feed(packet: ByteArray?) {
        if (packet == null || !isPacket(packet, Protocol.OP_FW_VERSION)) {
            warningList.add("FirmwareVersionCollector: ignored something that is not a 16-byte 93 reply")
            return
        }
        if (done) {
            warningList.add("FirmwareVersionCollector: packet after the end of the reply ignored")
            return
        }
        if (!Protocol.verifyPacket(packet)) {
            warningList.add("FirmwareVersionCollector: bad checksum; packet ignored")
            return
        }
        if (Protocol.u(packet, 1) == 0) return // the ack
        version = Protocol.parseAscii(packet, 1)
        done = true
    }

    override fun samples(): List<Sample> = emptyList()
}

// --- Sleep sanity rule ---------------------------------------------------------

/*
 * ============================ SLEEP SANITY RULE ============================
 * NOT YET IN THE PYTHON TOOL. tools/ringlab/ringlab/history.py has no such
 * rule; when it is aligned, port exactly this (and its tests in
 * HistoryTest.kt, "sleep sanity").
 *
 * Why: an R12 that was never worn answered the sleep request with a "night"
 * of 18:00 -> 15:59 holding 17 stage minutes, ending later than the time of
 * the sync. decodeSleep() reports that with its "stages adding up to ..."
 * warning but still returns the session, and it was stored and shown as sleep.
 *
 * A decoded session is NOT sleep, and is neither stored nor displayed, if any
 * of these holds:
 *   1. it ends after `now` (the local time of the sync / of the display);
 *   2. it does not end after it starts;
 *   3. its stage minutes add up to less than SLEEP_MIN_STAGE_PERCENT (50 %)
 *      of the minutes between its start and its end. A real night's stages
 *      add up to the whole span (410 of 410 on a real night); the
 *      garbage session had 17 of 1319.
 *
 * decodeSleep() itself is unchanged (it stays the byte-for-byte port, and its
 * warning is kept). The rule is applied by the callers: plausibleSleep()
 * before storing (sync), sleepProblem() again when a stored session is read
 * for display, so a session stored before this rule existed is hidden too.
 * ==========================================================================
 */
const val SLEEP_MIN_STAGE_PERCENT = 50

/**
 * Why a session of [spanMinutes] from start to end, holding [stageMinutes] of
 * stages, is not sleep; null if it is plausible. See SLEEP SANITY RULE above.
 */
fun sleepProblem(spanMinutes: Long, stageMinutes: Long, endsInFuture: Boolean): String? = when {
    endsInFuture -> "it ends in the future"
    spanMinutes <= 0 -> "it does not end after it starts"
    stageMinutes * 100 < spanMinutes * SLEEP_MIN_STAGE_PERCENT ->
        "its stages add up to $stageMinutes min of the $spanMinutes min between start and end"
    else -> null
}

/**
 * The sessions of [sessions] that pass the SLEEP SANITY RULE. Each rejected
 * one is described in [warnings]. [now] is LOCAL wall-clock time; null skips
 * the "ends in the future" check.
 */
fun plausibleSleep(
    sessions: List<SleepSession>,
    now: LocalDateTime?,
    warnings: MutableList<String>? = null,
): List<SleepSession> = sessions.filter { session ->
    val span = (LocalTimes.toSeconds(session.end) - LocalTimes.toSeconds(session.start)).floorDiv(60L)
    val problem = sleepProblem(span, session.stages.sumOf { it.minutes.toLong() }, now != null && session.end > now)
    if (problem != null) {
        warnings?.add(
            "sleep: session ${LocalTimes.pythonStr(session.start)} -> ${LocalTimes.pythonStr(session.end)} " +
                "is not sleep ($problem); NOT stored (the raw packets are kept)"
        )
    }
    problem == null
}
