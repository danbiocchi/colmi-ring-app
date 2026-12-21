package dev.ringlab.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/*
 * Colmi R09 / R12 packet codec. A port of tools/ringlab/ringlab/protocol.py,
 * which is the reference (it was corrected against real rings).
 *
 * Pure logic: no Bluetooth, no file IO, no Android, no java.* imports.
 *
 * SAFETY: unknown opcodes have bricked these rings (0x7f rewrites the MAC,
 * 0x80 bricked one, ff 66 66 is a factory reset). The allowlist is SHAPE-aware:
 * Protocol.isPermittedV1() (16-byte commands) and Protocol.isPermittedV2()
 * (big-data requests) are the single source of truth for which exact byte
 * strings may reach a ring. makePacket() refuses to return anything
 * isPermittedV1() rejects, and the transport guard must call the same two
 * functions.
 */

/** Thrown when asked to build a packet that is not on the allowlist. */
class UnsafeOpcodeException(message: String) : IllegalArgumentException(message)

data class BatteryInfo(val percent: Int, val charging: Boolean)

data class Capabilities(
    val supportsTemperature: Boolean,
    val realtekMcu: Boolean,
    val supportsHrv: Boolean,
    val supportsStress: Boolean,
    val rawHex: String,
)

/** Ring -> phone push (opcode 73). [fields] values are Int, Double or Boolean. */
data class Notification(val kind: String, val fields: Map<String, Any>)

/** The measurement settings that can be read and written. [key] is the Python tool's name. */
enum class SettingKind(val key: String, val opcode: Int) {
    HR("hr", 0x16),
    SPO2("spo2", 0x2C),
    STRESS("stress", 0x36),
    HRV("hrv", 0x38),
    TEMPERATURE("temperature", 0x3A),
}

data class SettingState(
    val kind: SettingKind,
    val enabled: Boolean,
    /** Only HR has one; null if absent or 0. */
    val intervalMinutes: Int?,
    val rawHex: String,
    /** "read" = answer to a read, "write" = acknowledgement of a write, else "unknown". */
    val action: String = "read",
)

/** One live heart-rate packet. [method] is "1e" (real-time stream) or "69" (measurement session). */
data class LiveHr(
    val method: String,
    /** 0 = not locked yet / still measuring */
    val bpm: Int,
    /** "69" only: 0 ok, 1 worn incorrectly, 2 temporary. Null for "1e". */
    val error: Int?,
) {
    /**
     * True for a real heart-rate value: plausible ([MIN_BPM]..[MAX_BPM]) and not
     * flagged as an error. 0 is "no value yet"; 1..19 and 251..255 are not heart
     * rates (a ring echoing the keep-alive `1e 03` would read as 3 bpm).
     * The same rule and numbers as LiveHr.valid in protocol.py.
     */
    val valid: Boolean get() = bpm in MIN_BPM..MAX_BPM && (error == null || error == 0)

    companion object {
        const val MIN_BPM = 20 // protocol.py LIVE_HR_MIN_BPM
        const val MAX_BPM = 250 // protocol.py LIVE_HR_MAX_BPM
    }
}

data class Goals(
    val steps: Int,
    val calories: Int,
    val distanceM: Int,
    val sportMinutes: Int,
    val sleepMinutes: Int,
    val rawHex: String,
)

/**
 * The four on-demand measurements (69 <type> ..). [key] is the Python tool's name.
 * Heart rate (type 01) is not here: that is live heart rate (liveHr*).
 * NOT here, and refused by the validator: 02 blood pressure, 04 fatigue, 05 health
 * check, 06, 07 ECG, 09 blood sugar, and everything above 0b.
 */
enum class MeasureKind(val key: String, val type: Int, val unit: String, val plausibleLow: Double, val plausibleHigh: Double) {
    SPO2("spo2", 0x03, "%", 70.0, 100.0),
    STRESS("stress", 0x08, "", 1.0, 100.0),
    HRV("hrv", 0x0A, "ms", 1.0, 250.0),
    TEMPERATURE("temperature", 0x0B, "C", 25.0, 45.0),
    ;

    companion object {
        fun fromKey(key: String?): MeasureKind? = entries.firstOrNull { it.key == key }
        internal fun fromType(type: Int): MeasureKind? = entries.firstOrNull { it.type == type }
    }
}

/**
 * One raw-stream notification (a1 <sub> ..), see [Protocol.parseRaw].
 * [kind] is "spo2", "ppg", "accel" or "unknown". [fields] holds the decoded
 * values under the Python tool's names, in its order; each is an Int or a Double.
 */
data class RawSample(val kind: String, val fields: Map<String, Number>, val hex: String) {
    fun int(name: String): Int? = fields[name]?.toInt()
    fun double(name: String): Double? = fields[name]?.toDouble()
}

/** One reply of an SpO2 / stress / HRV / temperature measurement, see [Protocol.parseMeasure]. */
data class Measure(
    val kind: MeasureKind,
    /** 0 ok, 1 worn incorrectly, 2 temporary */
    val error: Int,
    /** The raw value byte [3]; 0 = still measuring. */
    val value: Int,
    /** Bytes [4..14], kept so undocumented fields can be checked later. */
    val tailHex: String,
    /**
     * u16 little-endian at [6..7]: ONE unreplicated report says HRV frames carry an
     * inter-beat interval there. 0 on every frame means the report does not hold.
     */
    val ibiMs: Int,
) {
    /** The value in display units (see [Protocol.measureValue]); null while it is 0. */
    val display: Double? get() = if (value != 0) Protocol.measureValue(kind, value) else null

    /** True for a non-zero value with no error flag, inside the kind's plausible range. */
    val plausible: Boolean
        get() {
            if (error != 0 || value == 0) return false
            val shown = Protocol.measureValue(kind, value)
            return kind.plausibleLow <= shown && shown <= kind.plausibleHigh
        }
}

/** 77 <sub>: start (with a sport type), pause, resume, stop + save, query. 77 05 is never sent. */
enum class SportCommand(val sub: Int) { START(1), PAUSE(2), RESUME(3), STOP(4), QUERY(6) }

/** `bc <type> <len LE16> <crc LE16>` */
data class BigDataHeader(val type: Int, val length: Int, val crc: Int)

object Protocol {
    // --- GATT UUIDs ---

    const val SERVICE_V1 = "6e40fff0-b5a3-f393-e0a9-e50e24dcca9e"
    const val CHAR_WRITE_V1 = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
    const val CHAR_NOTIFY_V1 = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"

    const val SERVICE_V2 = "de5bf728-d711-4e47-af26-65e3012a5dc7"
    const val CHAR_WRITE_V2 = "de5bf72a-d711-4e47-af26-65e3012a5dc7"
    const val CHAR_NOTIFY_V2 = "de5bf729-d711-4e47-af26-65e3012a5dc7"

    const val CHAR_HW_REV = "00002a27-0000-1000-8000-00805f9b34fb"
    const val CHAR_FW_REV = "00002a26-0000-1000-8000-00805f9b34fb"

    // --- Opcodes ---

    const val OP_SET_TIME = 0x01
    const val OP_BATTERY = 0x03
    const val OP_PHONE_NAME = 0x04
    const val OP_FIND_DEVICE = 0x50
    const val OP_PACKET_SIZE = 0x2F // receive only
    const val OP_NOTIFICATION = 0x73 // receive only

    const val OP_HR_HISTORY = 0x15
    const val OP_HR_SETTING = 0x16
    const val OP_GOALS = 0x21
    const val OP_SPO2_SETTING = 0x2C
    const val OP_STRESS_SETTING = 0x36
    const val OP_STRESS_HISTORY = 0x37
    const val OP_HRV_SETTING = 0x38
    const val OP_HRV_HISTORY = 0x39
    const val OP_TEMPERATURE_SETTING = 0x3A
    const val OP_ACTIVITY_HISTORY = 0x43
    const val OP_LIVE_HR = 0x1E // real-time heart-rate stream: 1e 01 start, 1e 02 stop, 1e 03 continue
    const val OP_MEASURE = 0x69 // measurement session; ONLY types 01, 03, 08, 0a, 0b are permitted
    const val OP_MEASURE_STOP = 0x6A // stop a measurement session; ONLY 6a <01|03|08|0a|0b> 00 00
    const val OP_RAW = 0xA1 // raw sensor stream (factory/debug path); ONLY a1 04 04, a1 04, a1 05 and a1 02
    const val OP_BIGDATA = 0xBC // first byte of every big-data frame (other characteristic)

    const val OP_SHAKE = 0x02 // 02 04 on, 02 06 off; push 02 02
    const val OP_PROFILE = 0x0A // 0a 01 read, 0a 02 write
    const val OP_GESTURE = 0x3B // 3b 01 01 read tap mode, 3b 02 01 M 00 write
    const val OP_FEATURES = 0x3C
    const val OP_TODAY = 0x48
    const val OP_SPORT = 0x77 // 77 01 T / 02 / 03 / 04 / 06
    const val OP_SPORT_STATUS = 0x78 // receive only
    const val OP_FW_VERSION = 0x93
    const val OP_MODEL = 0x9E
    const val OP_HW_STATUS = 0xA0
    const val OP_LINK_SPEED = 0xC3 // c3 01 00 / c3 02 00 only; no reply

    const val BIGDATA_TYPE_SLEEP_RECORD = 0x11
    const val BIGDATA_TYPE_HOURLY = 0x12
    const val BIGDATA_TYPE_NAPS = 0x3E
    const val BIGDATA_TYPE_WORKOUTS_REQ = 0x41
    const val BIGDATA_TYPE_WORKOUTS = 0x42
    const val BIGDATA_TYPE_WORKOUT_HR_REQ = 0x43
    const val BIGDATA_TYPE_WORKOUT_HR_HEAD = 0x44
    const val BIGDATA_TYPE_WORKOUT_HR_CHUNK = 0x45
    const val BIGDATA_TYPE_IDENTITY = 0x5A

    /** `2f n` must be at least this before any DE5B request (182-byte chunks). */
    const val PAYLOAD_SIZE_BULK_MIN = 0xB6

    /** 77 01 T: the sport types that count steps, the only ones this code may start. */
    val SPORT_TYPES: Set<Int> = setOf(0x04, 0x07, 0x08)

    /** 3b 02 01 <mode>: off, HID next, HID volume down, HID play/pause, app events 7, app events 10. */
    val TAP_MODES: Set<Int> = setOf(0x00, 0x01, 0x05, 0x06, 0x07, 0x0A)

    /** 15 <ts>: the timestamp must be after 2000-01-01 (the ring answers 15 ff below it) and not ffffffff. */
    const val HR_HISTORY_MIN_TS = 946684800L

    /** Days a 37 / 39 / 43 / bc 11 / bc 12 request may reach back (the stores keep 8-15 days). */
    const val MAX_HISTORY_DAYS = 15

    /**
     * First bytes of the 16-byte commands this code can send. Being in this
     * set is NOT enough: the whole packet must also pass [isPermittedV1],
     * which checks the sub-bytes.
     */
    val ALLOWED_OPCODES: Set<Int> = setOf(
        OP_SET_TIME,
        OP_BATTERY,
        OP_PHONE_NAME,
        OP_FIND_DEVICE,
        OP_HR_HISTORY,
        OP_HR_SETTING,
        OP_GOALS,
        OP_SPO2_SETTING,
        OP_STRESS_SETTING,
        OP_STRESS_HISTORY,
        OP_HRV_SETTING,
        OP_HRV_HISTORY,
        OP_TEMPERATURE_SETTING,
        OP_ACTIVITY_HISTORY,
        OP_LIVE_HR,
        OP_MEASURE,
        OP_MEASURE_STOP,
        OP_RAW,
        OP_SHAKE,
        OP_PROFILE,
        OP_GESTURE,
        OP_FEATURES,
        OP_TODAY,
        OP_SPORT,
        OP_FW_VERSION,
        OP_MODEL,
        OP_HW_STATUS,
        OP_LINK_SPEED,
    )

    const val PACKET_LEN = 16
    const val MAX_PAYLOAD = 14

    // Big-data requests. Only the exact shapes isPermittedV2()
    // accepts may be written to the V2 (big data) write characteristic.
    const val BIGDATA_TYPE_TEMPERATURE = 0x25
    const val BIGDATA_TYPE_SLEEP = 0x27
    const val BIGDATA_TYPE_SPO2 = 0x2A

    // The three legacy requests, unchanged. Fresh copies on every read, so a caller cannot alter them.
    val BIGDATA_SLEEP: ByteArray get() = LEGACY_V2[0].copyOf()
    val BIGDATA_SPO2: ByteArray get() = LEGACY_V2[1].copyOf()
    val BIGDATA_TEMPERATURE: ByteArray get() = LEGACY_V2[2].copyOf()

    private val LEGACY_V2: List<ByteArray> = listOf(
        bytesOf(0xbc, 0x27, 0x01, 0x00, 0xff, 0x00, 0xff),
        bytesOf(0xbc, 0x2a, 0x01, 0x00, 0xff, 0x00, 0xff),
        bytesOf(0xbc, 0x25, 0x01, 0x00, 0x3e, 0x81, 0x02),
    )

    /** The longest big-data request payload this code may send (bc 43: type + start LE32). */
    const val BIGDATA_MAX_REQUEST_PAYLOAD = 5

    /** Minutes the auto-HR setting accepts: 5..60 in steps of 5. */
    val HR_INTERVALS: List<Int> = (5..60 step 5).toList()

    const val HR_DEFAULT_INTERVAL_ON = 5 // densest the ring offers
    const val HR_DEFAULT_INTERVAL_OFF = 30 // factory default; what other clients send with "off"

    const val BIGDATA_HEADER_LEN = 6
    const val BIGDATA_MAX_LEN = 8192 // sanity limit on a declared payload length

    /**
     * Reply types the ring is known to send; used only to recognise a new frame
     * starting in the middle of an unfinished one. 41 and 43 are request commands:
     * the ring answers a bad request with a status frame that carries them.
     */
    val BIGDATA_KNOWN_TYPES: Set<Int> = setOf(
        BIGDATA_TYPE_TEMPERATURE, BIGDATA_TYPE_SLEEP, BIGDATA_TYPE_SPO2, BIGDATA_TYPE_NAPS,
        BIGDATA_TYPE_SLEEP_RECORD, BIGDATA_TYPE_HOURLY, BIGDATA_TYPE_WORKOUTS, BIGDATA_TYPE_WORKOUT_HR_HEAD,
        BIGDATA_TYPE_WORKOUT_HR_CHUNK, BIGDATA_TYPE_IDENTITY, BIGDATA_TYPE_WORKOUTS_REQ, BIGDATA_TYPE_WORKOUT_HR_REQ,
    )

    // Measurement sessions (69 <type> ..) this code may start. Type 01 is heart rate
    // (liveHr*); the other four are the on-demand measurements (measure*).
    const val MEASURE_TYPE_HR = 0x01
    private val PERMITTED_MEASURE_TYPES: Set<Int> = setOf(MEASURE_TYPE_HR, 0x03, 0x08, 0x0A, 0x0B)

    // --- small helpers ---

    private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    internal fun u(data: ByteArray, index: Int): Int = data[index].toInt() and 0xFF

    internal fun hex2(value: Int): String = value.toString(16).padStart(2, '0')

    /** Lower-case hex, no separators (Python's bytes.hex()). */
    fun toHex(data: ByteArray): String {
        val sb = StringBuilder(data.size * 2)
        for (b in data) sb.append(hex2(b.toInt() and 0xFF))
        return sb.toString()
    }

    internal fun le(data: ByteArray, from: Int, count: Int): Int {
        var value = 0
        for (i in count - 1 downTo 0) value = (value shl 8) or u(data, from + i)
        return value
    }

    // --- Framing ---

    /** Sum of all bytes, low 8 bits. */
    fun checksum(data: ByteArray): Int = checksum(data, data.size)

    private fun checksum(data: ByteArray, count: Int): Int {
        var sum = 0
        for (i in 0 until count) sum += u(data, i)
        return sum and 0xFF
    }

    /**
     * Build a 16-byte packet: opcode, payload zero-padded to 14, checksum.
     *
     * Throws [UnsafeOpcodeException] unless the finished packet passes [isPermittedV1].
     */
    fun makePacket(opcode: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        if (opcode !in ALLOWED_OPCODES) {
            throw UnsafeOpcodeException("opcode $opcode is not on the allowlist; refusing to build")
        }
        require(payload.size <= MAX_PAYLOAD) { "payload is ${payload.size} bytes, max is $MAX_PAYLOAD" }
        val packet = ByteArray(PACKET_LEN)
        packet[0] = opcode.toByte()
        payload.copyInto(packet, 1)
        packet[15] = checksum(packet, 15).toByte()
        if (!isPermittedV1(packet)) {
            throw UnsafeOpcodeException(
                "packet ${toHex(packet)} is not a permitted command shape; refusing to build"
            )
        }
        return packet
    }

    /** True if the packet is 16 bytes and its checksum byte is correct. */
    fun verifyPacket(packet: ByteArray): Boolean =
        packet.size == PACKET_LEN && checksum(packet, 15) == u(packet, 15)

    // --- The allowlist (single source of truth) ---

    private fun isBcd(b: Int): Boolean = (b shr 4) <= 9 && (b and 0x0F) <= 9

    /** True if every argument byte from [from] on is zero (`not any(a[from:])`). */
    private fun zeroFrom(a: IntArray, from: Int): Boolean {
        for (i in from until a.size) if (a[i] != 0) return false
        return true
    }

    /** 01 YY MM DD hh mm ss, each BCD and in range, nothing after. */
    private fun validTimeArgs(a: IntArray): Boolean {
        if (!zeroFrom(a, 6)) return false
        for (i in 0 until 6) if (!isBcd(a[i])) return false
        fun dec(i: Int): Int = (a[i] shr 4) * 10 + (a[i] and 0x0F)
        val month = dec(1)
        val day = dec(2)
        val hour = dec(3)
        val minute = dec(4)
        val second = dec(5)
        return month in 1..12 && day in 1..31 && hour <= 23 && minute <= 59 && second <= 59
    }

    /** Little-endian unsigned value of [count] argument bytes from [from]. */
    private fun leArgs(a: IntArray, from: Int, count: Int): Long {
        var value = 0L
        for (i in count - 1 downTo 0) value = (value shl 8) or a[from + i].toLong()
        return value
    }

    /** <op> 01 (read) or <op> 02 <00|01> (write), nothing after. [at] = where the 01/02 byte is. */
    private fun onOffSetting(a: IntArray, at: Int): Boolean {
        if (a[at] == 0x01) return zeroFrom(a, at + 1)
        return a[at] == 0x02 && (a[at + 1] == 0x00 || a[at + 1] == 0x01) && zeroFrom(a, at + 2)
    }

    /**
     * True only for the exact 16-byte commands this code may send to a ring.
     *
     * Checks length, checksum, opcode AND every argument byte (unused bytes must
     * be zero). Anything not listed here is refused:
     *
     *     01 YY MM DD hh mm ss     set time (valid BCD date/time)
     *     03                       battery
     *     04 02 0a 47 42           phone name
     *     50 55 aa                 find device
     *     15 <ts LE32>             HR history; 946684800 < ts < ffffffff
     *     16 01                    read auto-HR
     *     16 02 <01|02> <minutes>  write auto-HR (on/off, 5..60 in steps of 5)
     *     21 01                    read goals
     *     21 02 <steps 100..100000 LE24> <cal 10000..5000000 LE24> <m 100..100000 LE24>
     *           <sport min 5..1440 LE16> <sleep min 5..1440 LE16>   write goals
     *     2c|36|38 01              read SpO2 / stress / HRV setting
     *     2c|36|38 02 <00|01>      write SpO2 / stress / HRV setting
     *     3a 03 01                 read temperature setting
     *     3a 03 02 <00|01>         write temperature setting
     *     37 <daysAgo 0..15>       stress history
     *     39 <daysAgo 0..15>       HRV history (LE32, so the next three bytes are 0)
     *     43 <daysAgo 0..15> 0f 00 5f 01   activity history
     *     02 04 | 02 06            shake-for-photo on / off
     *     0a 01                    read profile
     *     0a 02 <TF 0|1> <units 0|1> <sex 0|1> <age 1..120> <cm 80..250> <kg 20..220>   write profile
     *     3b 01 01                 read tap mode
     *     3b 02 01 <00|01|05|06|07|0a> 00   write tap mode
     *     3c | 48 | 93 | 9e | a0   features, today's totals, firmware version, model, hardware status
     *     77 01 <04|07|08>         start a step-counting workout
     *     77 02|03|04|06           pause, resume, stop + save, query
     *     c3 01 00 | c3 02 00      fast / normal link profile ([2] must be 0: c3 xx 01 disconnects)
     *     1e 01 | 1e 02 | 1e 03    live heart-rate stream: start / stop / continue
     *     69 <t> 01 | 69 <t> 03    measurement session: start / continue
     *     6a <t> 00 00             measurement session: stop
     *                              <t> = 01 heart rate, 03 SpO2, 08 stress, 0a HRV,
     *                              0b temperature, and no other type
     *     a1 04 04 | a1 04         raw sensor stream on (long / short form)
     *     a1 05                    raw sensor stream STOP (releases the sensor; nothing after 05)
     *     a1 02                    raw sensor stream off (older firmware)
     *
     * Never permitted, whatever the bytes after them: 9c (power off / wipe), a1 01 (wipe),
     * fe (fake sleep), 18 (rename), 0c, 0d, bf, c0, cd, ce, c7, 81 (MAC), ff 66 66 (factory
     * reset), c6 6c, 08 (reboot / power off), 7c, 5b, 10, 3b sub 0, 77 05.
     *
     * Every other 1e / 69 / 6a / a1 form is refused: 1e 33 (another client's
     * keep-alive bug), 69 <t> 00 and 69 <t> 25 (the vendor app's start forms),
     * 69 02 (blood pressure), 04, 05, 06, 07 (ECG), 09 (blood sugar), anything
     * above 0b, a1 05 with any non-zero byte after it, and a1 01, a1 03 and
     * every other a1 sub-byte.
     *
     * Why a1 05 (static analysis of RT09CR2_3.00.03 firmware): a1 04 registers
     * sensor user bit 0x800 and sets a factory flag; a1 02 only releases bit 0x40
     * and stops the notify timer, so after a1 02 alone the PPG sensor and its LEDs
     * keep running with no packets. Only a1 05 releases 0x800, clears the factory
     * flag and sets mode 0. It is harmless when raw mode is not active.
     */
    fun isPermittedV1(packet: ByteArray?): Boolean {
        if (packet == null || packet.size != PACKET_LEN) return false
        if (!verifyPacket(packet)) return false
        val op = u(packet, 0)
        val a = IntArray(14) { u(packet, it + 1) } // the 14 argument bytes
        if (op == OP_SET_TIME) return validTimeArgs(a)
        if (op == OP_BATTERY) return zeroFrom(a, 0)
        if (op == OP_FEATURES || op == OP_TODAY || op == OP_FW_VERSION || op == OP_MODEL || op == OP_HW_STATUS) {
            return zeroFrom(a, 0) // zero-argument reads
        }
        if (op == OP_PHONE_NAME) {
            return a[0] == 0x02 && a[1] == 0x0a && a[2] == 0x47 && a[3] == 0x42 && zeroFrom(a, 4)
        }
        if (op == OP_FIND_DEVICE) return a[0] == 0x55 && a[1] == 0xaa && zeroFrom(a, 2)
        if (op == OP_HR_HISTORY) {
            // t = 0 answers 15 ff; ffffffff makes the ring read stack garbage
            val ts = leArgs(a, 0, 4)
            return zeroFrom(a, 4) && ts > HR_HISTORY_MIN_TS && ts < 0xFFFFFFFFL
        }
        if (op == OP_HR_SETTING) {
            if (a[0] == 0x01) return zeroFrom(a, 1)
            return a[0] == 0x02 && (a[1] == 0x01 || a[1] == 0x02) && a[2] in HR_INTERVALS && zeroFrom(a, 3)
        }
        if (op == OP_GOALS) {
            if (a[0] == 0x01) return zeroFrom(a, 1)
            // 21 02 steps LE24, calories LE24, metres LE24, sport min LE16, sleep min LE16: all 14 bytes used
            return a[0] == 0x02 &&
                leArgs(a, 1, 3) in 100L..100_000L &&
                leArgs(a, 4, 3) in 10_000L..5_000_000L &&
                leArgs(a, 7, 3) in 100L..100_000L &&
                leArgs(a, 10, 2) in 5L..1440L &&
                leArgs(a, 12, 2) in 5L..1440L
        }
        if (op == OP_PROFILE) {
            if (a[0] == 0x01) return zeroFrom(a, 1)
            // 0a 02 TF U G age H W; height 0 would be a silent no-op
            return a[0] == 0x02 && a[1] <= 1 && a[2] <= 1 && a[3] <= 1 &&
                a[4] in 1..120 && a[5] in 80..250 && a[6] in 20..220 && zeroFrom(a, 7)
        }
        if (op == OP_SHAKE) return (a[0] == 0x04 || a[0] == 0x06) && zeroFrom(a, 1)
        if (op == OP_GESTURE) {
            // sub 1 (tap mode) only; sub 0 (gesture function) and modes 02/03/04/08/09 are refused
            if (a[0] == 0x01) return a[1] == 0x01 && zeroFrom(a, 2)
            return a[0] == 0x02 && a[1] == 0x01 && a[2] in TAP_MODES && zeroFrom(a, 3)
        }
        if (op == OP_SPORT) {
            if (a[0] == 0x01) return a[1] in SPORT_TYPES && zeroFrom(a, 2)
            return (a[0] == 0x02 || a[0] == 0x03 || a[0] == 0x04 || a[0] == 0x06) && zeroFrom(a, 1)
        }
        if (op == OP_LINK_SPEED) return (a[0] == 0x01 || a[0] == 0x02) && zeroFrom(a, 1) // c3 xx 01 disconnects
        if (op == OP_SPO2_SETTING || op == OP_STRESS_SETTING || op == OP_HRV_SETTING) return onOffSetting(a, 0)
        if (op == OP_TEMPERATURE_SETTING) return a[0] == 0x03 && onOffSetting(a, 1)
        if (op == OP_STRESS_HISTORY || op == OP_HRV_HISTORY) return a[0] <= MAX_HISTORY_DAYS && zeroFrom(a, 1)
        if (op == OP_ACTIVITY_HISTORY) {
            return a[0] <= MAX_HISTORY_DAYS && a[1] == 0x0f && a[2] == 0x00 && a[3] == 0x5f && a[4] == 0x01 &&
                zeroFrom(a, 5)
        }
        if (op == OP_LIVE_HR) return (a[0] == 0x01 || a[0] == 0x02 || a[0] == 0x03) && zeroFrom(a, 1)
        if (op == OP_MEASURE) {
            return a[0] in PERMITTED_MEASURE_TYPES && (a[1] == 0x01 || a[1] == 0x03) && zeroFrom(a, 2)
        }
        if (op == OP_MEASURE_STOP) return a[0] in PERMITTED_MEASURE_TYPES && zeroFrom(a, 1)
        if (op == OP_RAW) {
            // the four raw-stream commands, as the two argument bytes after a1
            val on = a[0] == 0x04 && (a[1] == 0x04 || a[1] == 0x00)
            val off = a[0] == 0x02 && a[1] == 0x00
            val stop = a[0] == 0x05 && a[1] == 0x00 // a1 05 and nothing after it
            return (on || off || stop) && zeroFrom(a, 2)
        }
        return false
    }

    /**
     * True only for the exact big-data requests this code may send.
     *
     * The frame must be `bc <cmd> <len LE16> <crc LE16> <payload>` with len equal to the
     * payload size and a correct CRC-16/MODBUS, and (cmd, payload) must be one of:
     *
     *     11 <d 0..15>                 raw sleep record
     *     12 <d 0..15>                 hourly activity
     *     25 <days 0..6>               temperature (never 7 or ff: 8 frames can be lost)
     *     27 <days 0..6|ff> [01]       sleep, optionally with naps (3e)
     *     2a <days 0..2|ff>            SpO2
     *     41 <since LE32>              workout list
     *     43 <type 1..238> <start LE32>   workout heart rate
     *     5a <01|03>                   identity read (custom / defaults)
     *
     * Everything else is refused: 5a 02 / 5a 04 (identity write / erase), 60-63 (raw flash),
     * 01-07 (OTA), 30-34 (touch panel), 5b, and any request longer than 12 bytes.
     */
    fun isPermittedV2(data: ByteArray?): Boolean {
        if (data == null || data.size < BIGDATA_HEADER_LEN) return false
        if (data.size > BIGDATA_HEADER_LEN + BIGDATA_MAX_REQUEST_PAYLOAD) return false
        if (u(data, 0) != OP_BIGDATA) return false
        val len = le(data, 2, 2)
        if (len != data.size - BIGDATA_HEADER_LEN) return false
        if (crc16Modbus(data, BIGDATA_HEADER_LEN, len) != le(data, 4, 2)) return false
        val p = IntArray(len) { u(data, BIGDATA_HEADER_LEN + it) }
        return when (u(data, 1)) {
            BIGDATA_TYPE_SLEEP_RECORD, BIGDATA_TYPE_HOURLY -> len == 1 && p[0] <= MAX_HISTORY_DAYS
            BIGDATA_TYPE_TEMPERATURE -> len == 1 && p[0] <= 6
            BIGDATA_TYPE_SLEEP -> (len == 1 || (len == 2 && p[1] == 0x01)) && (p[0] <= 6 || p[0] == 0xFF)
            BIGDATA_TYPE_SPO2 -> len == 1 && (p[0] <= 2 || p[0] == 0xFF)
            BIGDATA_TYPE_WORKOUTS_REQ -> len == 4
            BIGDATA_TYPE_WORKOUT_HR_REQ -> len == 5 && p[0] in 1..238
            BIGDATA_TYPE_IDENTITY -> len == 1 && (p[0] == 0x01 || p[0] == 0x03)
            else -> false
        }
    }

    /** CRC-16/MODBUS (init 0xFFFF, reflected poly 0xA001), used by big-data packets. */
    fun crc16Modbus(data: ByteArray): Int = crc16Modbus(data, 0, data.size)

    internal fun crc16Modbus(data: ByteArray, from: Int, count: Int): Int {
        var crc = 0xFFFF
        for (i in from until from + count) {
            crc = crc xor u(data, i)
            repeat(8) {
                crc = if (crc and 1 != 0) (crc shr 1) xor 0xA001 else crc shr 1
            }
        }
        return crc
    }

    // --- BCD ---

    /** 12 -> 0x12. Accepts 0..99. */
    fun toBcd(n: Int): Int {
        require(n in 0..99) { "cannot BCD-encode $n (need 0..99)" }
        return ((n / 10) shl 4) or (n % 10)
    }

    /** 0x12 -> 12. Rejects bytes whose nibbles are not decimal digits. */
    fun fromBcd(b: Int): Int {
        require(b in 0..0xFF && (b shr 4) <= 9 && (b and 0x0F) <= 9) { "not a BCD byte: $b" }
        return (b shr 4) * 10 + (b and 0x0F)
    }

    // --- Requests ---

    fun batteryRequest(): ByteArray = makePacket(OP_BATTERY)

    /**
     * 04 02 0a 47 42 ("GB"): exactly the documented bytes.
     * Do not change the name until a real ring has been seen to accept another form.
     */
    fun phoneNameRequest(): ByteArray = makePacket(OP_PHONE_NAME, bytesOf(0x02, 0x0a, 0x47, 0x42))

    fun findDeviceRequest(): ByteArray = makePacket(OP_FIND_DEVICE, bytesOf(0x55, 0xaa))

    /** 01 YY MM DD hh mm ss, each BCD, from a LOCAL wall-clock date-time. */
    fun setTimeRequest(local: LocalDateTime): ByteArray = makePacket(
        OP_SET_TIME,
        bytesOf(
            toBcd(local.year.mod(100)),
            toBcd(LocalTimes.month(local)),
            toBcd(LocalTimes.day(local)),
            toBcd(local.hour),
            toBcd(local.minute),
            toBcd(local.second),
        ),
    )

    /**
     * 15 <ts LE32>: heart-rate history for one calendar day.
     *
     * ts is that day's LOCAL midnight written as if it were UTC (epoch seconds),
     * because the ring runs on local wall-clock time and has no timezone.
     *
     * todayUsesNow: Gadgetbridge (and the vendor app) send the current local
     * time instead of midnight when the day asked for is today. Off by default;
     * with it on and [now] (local) falling on [day], ts is [now].
     */
    fun hrHistoryRequest(day: LocalDate, now: LocalDateTime? = null, todayUsesNow: Boolean = false): ByteArray {
        var ts = LocalTimes.midnightSeconds(day)
        if (todayUsesNow && now != null && now.date == day) {
            ts = LocalTimes.toSeconds(now) // whole seconds: the fraction is dropped
        }
        require(ts in 0..0xFFFFFFFFL) { "date $day does not fit a 32-bit timestamp" }
        return makePacket(
            OP_HR_HISTORY,
            bytesOf(
                (ts and 0xFF).toInt(),
                ((ts shr 8) and 0xFF).toInt(),
                ((ts shr 16) and 0xFF).toInt(),
                ((ts shr 24) and 0xFF).toInt(),
            ),
        )
    }

    /**
     * 15 <ts LE32> with ts = LOCAL noon of [day] written as if it were UTC.
     * Any second of the day selects it; noon stays inside the day whatever the phone zone.
     */
    fun hrHistoryNoonRequest(day: LocalDate): ByteArray {
        val ts = LocalTimes.midnightSeconds(day) + 12 * 3600L
        require(ts > HR_HISTORY_MIN_TS && ts < 0xFFFFFFFFL) { "date $day is outside what the ring accepts" }
        return makePacket(OP_HR_HISTORY, le32(ts))
    }

    /** 43 <daysAgo> 0f 00 5f 01: hourly steps / calories / distance, daysAgo 0..15. */
    fun activityHistoryRequest(daysAgo: Int): ByteArray {
        require(daysAgo in 0..MAX_HISTORY_DAYS) { "daysAgo must be 0..$MAX_HISTORY_DAYS, got $daysAgo" }
        return makePacket(OP_ACTIVITY_HISTORY, bytesOf(daysAgo, 0x0F, 0x00, 0x5F, 0x01))
    }

    /** 37: stress history (today). */
    fun stressHistoryRequest(): ByteArray = makePacket(OP_STRESS_HISTORY)

    /** 37 <daysAgo>: stress history, daysAgo 0..15 (0 is the same packet as the no-argument form). */
    fun stressHistoryRequest(daysAgo: Int): ByteArray {
        require(daysAgo in 0..MAX_HISTORY_DAYS) { "daysAgo must be 0..$MAX_HISTORY_DAYS, got $daysAgo" }
        return makePacket(OP_STRESS_HISTORY, bytesOf(daysAgo))
    }

    /** 39 <daysAgo LE32>: HRV history, daysAgo 0..15. */
    fun hrvHistoryRequest(daysAgo: Int): ByteArray {
        require(daysAgo in 0..MAX_HISTORY_DAYS) { "daysAgo must be 0..$MAX_HISTORY_DAYS, got $daysAgo" }
        return makePacket(OP_HRV_HISTORY, bytesOf(daysAgo, 0, 0, 0))
    }

    private fun le32(value: Long): ByteArray = bytesOf(
        (value and 0xFF).toInt(),
        ((value shr 8) and 0xFF).toInt(),
        ((value shr 16) and 0xFF).toInt(),
        ((value shr 24) and 0xFF).toInt(),
    )

    // --- Requests: settings, identity and state ---

    /** 02 04 (shake-for-photo on) or 02 06 (off). The ring answers 02 00; a shake pushes 02 02. */
    fun shakeRequest(on: Boolean): ByteArray = makePacket(OP_SHAKE, bytesOf(if (on) 0x04 else 0x06))

    /** 0a 01: read time format, units and the user profile. */
    fun profileReadRequest(): ByteArray = makePacket(OP_PROFILE, bytesOf(0x01))

    /**
     * 0a 02 TF U G age H W. Throws [UnsafeOpcodeException] for values outside the permitted
     * ranges (TF, units, sex 0/1; age 1..120; height 80..250 cm; weight 20..220 kg).
     */
    fun profileWriteRequest(p: Profile): ByteArray {
        val values = listOf(p.timeFormat, p.units, p.sex, p.age, p.heightCm, p.weightKg)
        if (values.any { it !in 0..0xFF }) throw UnsafeOpcodeException("profile value out of range: $p")
        return makePacket(OP_PROFILE, bytesOf(0x02, *values.toIntArray()))
    }

    /** Firmware defaults for the two minute goals, which 21 01 cannot read back. */
    const val GOAL_SPORT_MINUTES_DEFAULT = 120
    const val GOAL_SLEEP_MINUTES_DEFAULT = 480

    /**
     * 21 02 steps LE24, calories LE24 (cal), metres LE24, sport min LE16, sleep min LE16.
     * A minute goal of 0 (unknown) is sent as the firmware default (120 / 480).
     * Throws [UnsafeOpcodeException] for values outside the permitted ranges.
     */
    fun goalsWriteRequest(g: Goals): ByteArray {
        val sport = if (g.sportMinutes == 0) GOAL_SPORT_MINUTES_DEFAULT else g.sportMinutes
        val sleep = if (g.sleepMinutes == 0) GOAL_SLEEP_MINUTES_DEFAULT else g.sleepMinutes
        for (v in listOf(g.steps, g.calories, g.distanceM)) {
            if (v !in 0..0xFFFFFF) throw UnsafeOpcodeException("goal value out of range: $g")
        }
        for (v in listOf(sport, sleep)) if (v !in 0..0xFFFF) throw UnsafeOpcodeException("goal minutes out of range: $g")
        fun le(v: Int, n: Int) = IntArray(n) { (v shr (8 * it)) and 0xFF }
        val args = intArrayOf(0x02) + le(g.steps, 3) + le(g.calories, 3) + le(g.distanceM, 3) + le(sport, 2) + le(sleep, 2)
        return makePacket(OP_GOALS, bytesOf(*args))
    }

    /** 3b 01 01: read the tap (gesture) mode. */
    fun tapModeReadRequest(): ByteArray = makePacket(OP_GESTURE, bytesOf(0x01, 0x01))

    /** 3b 02 01 <mode> 00, mode in [TAP_MODES]; anything else throws [UnsafeOpcodeException]. */
    fun tapModeWriteRequest(mode: Int): ByteArray {
        if (mode !in TAP_MODES) throw UnsafeOpcodeException("tap mode $mode is not permitted")
        return makePacket(OP_GESTURE, bytesOf(0x02, 0x01, mode, 0x00))
    }

    fun featuresRequest(): ByteArray = makePacket(OP_FEATURES)

    fun todayTotalsRequest(): ByteArray = makePacket(OP_TODAY)

    fun firmwareVersionRequest(): ByteArray = makePacket(OP_FW_VERSION)

    fun modelRequest(): ByteArray = makePacket(OP_MODEL)

    fun hwStatusRequest(): ByteArray = makePacket(OP_HW_STATUS)

    /** c3 01 00 (fast link profile) or c3 02 00 (normal). No reply. */
    fun linkSpeedRequest(fast: Boolean): ByteArray = makePacket(OP_LINK_SPEED, bytesOf(if (fast) 0x01 else 0x02, 0x00))

    /** 77 01 <type> (START, type in [SPORT_TYPES]) or 77 <sub> for the others ([type] must then be 0). */
    fun sportRequest(cmd: SportCommand, type: Int = 0): ByteArray {
        if (cmd == SportCommand.START) {
            if (type !in SPORT_TYPES) throw UnsafeOpcodeException("sport type $type is not permitted")
            return makePacket(OP_SPORT, bytesOf(cmd.sub, type))
        }
        require(type == 0) { "only START takes a sport type" }
        return makePacket(OP_SPORT, bytesOf(cmd.sub))
    }

    // --- Requests: big data (V2 characteristic) ---

    /** `bc <cmd> <len LE16> <crc LE16> <payload>`. Throws [UnsafeOpcodeException] unless [isPermittedV2]. */
    fun makeBigData(cmd: Int, payload: ByteArray): ByteArray {
        if (cmd !in 0..0xFF || payload.size > BIGDATA_MAX_REQUEST_PAYLOAD) {
            throw UnsafeOpcodeException("big-data request $cmd with ${payload.size} bytes is not permitted")
        }
        val crc = crc16Modbus(payload)
        val frame = bytesOf(OP_BIGDATA, cmd, payload.size and 0xFF, payload.size shr 8, crc and 0xFF, crc shr 8) + payload
        if (!isPermittedV2(frame)) {
            throw UnsafeOpcodeException("big-data request ${toHex(frame)} is not a permitted shape; refusing to build")
        }
        return frame
    }

    /** bc 11 <daysAgo 0..15>: the raw 100-byte main-sleep record. */
    fun sleepRecordRequest(daysAgo: Int): ByteArray {
        require(daysAgo in 0..MAX_HISTORY_DAYS) { "daysAgo must be 0..$MAX_HISTORY_DAYS, got $daysAgo" }
        return makeBigData(BIGDATA_TYPE_SLEEP_RECORD, bytesOf(daysAgo))
    }

    /** bc 12 <daysAgo 0..15>: 24 hourly activity entries. */
    fun hourlyActivityRequest(daysAgo: Int): ByteArray {
        require(daysAgo in 0..MAX_HISTORY_DAYS) { "daysAgo must be 0..$MAX_HISTORY_DAYS, got $daysAgo" }
        return makeBigData(BIGDATA_TYPE_HOURLY, bytesOf(daysAgo))
    }

    /** bc 25 <days 0..6>: one frame per day with data, today's (day 0) last. */
    fun temperatureRequest(days: Int): ByteArray {
        require(days in 0..6) { "days must be 0..6, got $days" }
        return makeBigData(BIGDATA_TYPE_TEMPERATURE, bytesOf(days))
    }

    /** bc 27 <days 0..6 or 0xff> [01]: with [naps] the ring first sends a 3e (naps) frame. */
    fun sleepRequest(days: Int, naps: Boolean): ByteArray {
        require(days in 0..6 || days == 0xFF) { "days must be 0..6 or 0xff, got $days" }
        return makeBigData(BIGDATA_TYPE_SLEEP, if (naps) bytesOf(days, 0x01) else bytesOf(days))
    }

    /** bc 2a <days 0..2 or 0xff>. */
    fun spo2Request(days: Int): ByteArray {
        require(days in 0..2 || days == 0xFF) { "days must be 0..2 or 0xff, got $days" }
        return makeBigData(BIGDATA_TYPE_SPO2, bytesOf(days))
    }

    /** bc 41 <since LE32>: workouts that started after [sinceRaw] (TLV 01 value; 0 = all). */
    fun workoutListRequest(sinceRaw: Long): ByteArray {
        require(sinceRaw in 0..0xFFFFFFFFL) { "since must fit 32 bits, got $sinceRaw" }
        return makeBigData(BIGDATA_TYPE_WORKOUTS_REQ, le32(sinceRaw))
    }

    /** bc 43 <type 1..238> <start LE32>: the heart-rate samples of one workout. */
    fun workoutHrRequest(type: Int, startRaw: Long): ByteArray {
        require(startRaw in 0..0xFFFFFFFFL) { "start must fit 32 bits, got $startRaw" }
        if (type !in 1..238) throw UnsafeOpcodeException("workout type $type is not permitted")
        return makeBigData(BIGDATA_TYPE_WORKOUT_HR_REQ, bytesOf(type) + le32(startRaw))
    }

    /** bc 5a <01|03>: read the custom (01) or built-in (03) identity strings. Never 02 / 04. */
    fun identityRequest(sub: Int): ByteArray {
        if (sub != 0x01 && sub != 0x03) throw UnsafeOpcodeException("identity sub-command $sub is not permitted")
        return makeBigData(BIGDATA_TYPE_IDENTITY, bytesOf(sub))
    }

    /** Workout times are "UTC+8 epoch" seconds; this is the ring's LOCAL wall-clock start (raw + 28800 - 3 s). */
    fun workoutLocalStart(startRaw: Long): LocalDateTime = LocalTimes.fromSeconds(startRaw + 28800 - 3)

    fun goalsReadRequest(): ByteArray = makePacket(OP_GOALS, bytesOf(0x01))

    /** Read one measurement setting: 16 01, 2c 01, 36 01, 38 01 or 3a 03 01. */
    fun settingReadRequest(kind: SettingKind): ByteArray = makePacket(
        kind.opcode,
        if (kind == SettingKind.TEMPERATURE) bytesOf(0x03, 0x01) else bytesOf(0x01),
    )

    /**
     * Write one measurement setting.
     *
     *     HR:               16 02 <01 on | 02 off> <minutes>   (minutes: 5..60 in steps of 5;
     *                       default 5 when turning on, 30 when turning off)
     *     SPO2/STRESS/HRV:  <op> 02 <01|00>
     *     TEMPERATURE:      3a 03 02 <01|00>
     *
     * The HR form is the short record (the one reported working on RT09CR2
     * firmware). [intervalMinutes] is only meaningful for HR; passing it for
     * another kind is an error.
     */
    fun settingWriteRequest(kind: SettingKind, enabled: Boolean, intervalMinutes: Int? = null): ByteArray {
        if (kind == SettingKind.HR) {
            val minutes = intervalMinutes ?: if (enabled) HR_DEFAULT_INTERVAL_ON else HR_DEFAULT_INTERVAL_OFF
            require(minutes in HR_INTERVALS) {
                "HR interval must be a multiple of 5 from 5 to 60 minutes, got $minutes"
            }
            return makePacket(kind.opcode, bytesOf(0x02, if (enabled) 0x01 else 0x02, minutes))
        }
        require(intervalMinutes == null) { "the ${kind.key} setting has no interval" }
        val flag = if (enabled) 0x01 else 0x00
        if (kind == SettingKind.TEMPERATURE) return makePacket(kind.opcode, bytesOf(0x03, 0x02, flag))
        return makePacket(kind.opcode, bytesOf(0x02, flag))
    }

    // --- Requests: live heart rate ---

    /** Real-time stream, measurement session. */
    val LIVE_HR_METHODS: List<String> = listOf("1e", "69")

    private fun liveMethod(method: String?): String {
        require(method != null && method in LIVE_HR_METHODS) {
            "unknown live heart-rate method $method; expected one of $LIVE_HR_METHODS"
        }
        return method
    }

    /** 1e 01 (real-time stream) or 69 01 01 (measurement session). */
    fun liveHrStart(method: String?): ByteArray =
        if (liveMethod(method) == "1e") makePacket(OP_LIVE_HR, bytesOf(0x01))
        else makePacket(OP_MEASURE, bytesOf(MEASURE_TYPE_HR, 0x01))

    /** Keep-alive: 1e 03 or 69 01 03. (Never 1e 33: that is another client's bug.) */
    fun liveHrContinue(method: String?): ByteArray =
        if (liveMethod(method) == "1e") makePacket(OP_LIVE_HR, bytesOf(0x03))
        else makePacket(OP_MEASURE, bytesOf(MEASURE_TYPE_HR, 0x03))

    /** 1e 02 or 6a 01 00 00. */
    fun liveHrStop(method: String?): ByteArray =
        if (liveMethod(method) == "1e") makePacket(OP_LIVE_HR, bytesOf(0x02))
        else makePacket(OP_MEASURE_STOP, bytesOf(MEASURE_TYPE_HR))

    // --- Requests: raw sensor stream ---

    /** a1 04 04 (the documented form) or, with short = true, a1 04. */
    fun rawOn(short: Boolean = false): ByteArray =
        makePacket(OP_RAW, if (short) bytesOf(0x04) else bytesOf(0x04, 0x04))

    /**
     * a1 02: stops the notify timer only (older firmware). On RT09CR2_3.00.03 it does
     * NOT release the sensor: send [rawStop] first. The full off sequence is
     * a1 05, a1 05, a1 02, 200 ms apart.
     */
    fun rawOff(): ByteArray = makePacket(OP_RAW, bytesOf(0x02))

    /**
     * a1 05: the real raw-mode stop. Releases the sensor user that a1 04 registered,
     * clears the factory flag, sets mode 0 and stops the timer. Harmless when raw
     * mode is not active.
     */
    fun rawStop(): ByteArray = makePacket(OP_RAW, bytesOf(0x05))

    // --- Requests: on-demand measurements ---

    /** 69 <type> 01 for SpO2 (03), stress (08), HRV (0a) or temperature (0b). */
    fun measureStart(kind: MeasureKind): ByteArray = makePacket(OP_MEASURE, bytesOf(kind.type, 0x01))

    /** Keep-alive: 69 <type> 03. */
    fun measureContinue(kind: MeasureKind): ByteArray = makePacket(OP_MEASURE, bytesOf(kind.type, 0x03))

    /** 6a <type> 00 00. */
    fun measureStop(kind: MeasureKind): ByteArray = makePacket(OP_MEASURE_STOP, bytesOf(kind.type))

    // --- Big data (V2 characteristic) ---

    /** (type, payload length, crc) from `bc <type> <len LE16> <crc LE16>`, or null. */
    fun bigDataHeader(data: ByteArray?): BigDataHeader? {
        if (data == null || data.size < BIGDATA_HEADER_LEN) return null
        if (u(data, 0) != OP_BIGDATA) return null
        return BigDataHeader(u(data, 1), le(data, 2, 2), le(data, 4, 2))
    }

    /** True if the frame is complete and its CRC-16/MODBUS matches the payload. */
    fun bigDataCrcOk(frame: ByteArray?): Boolean {
        val header = bigDataHeader(frame) ?: return false
        if (frame!!.size - BIGDATA_HEADER_LEN < header.length) return false
        return crc16Modbus(frame, BIGDATA_HEADER_LEN, header.length) == header.crc
    }

    // --- Replies ---

    private fun expect(packet: ByteArray, opcode: Int, what: String) {
        require(packet.size == PACKET_LEN) { "$what: expected $PACKET_LEN bytes, got ${packet.size}" }
        require(u(packet, 0) == opcode) {
            "$what: expected opcode 0x${hex2(opcode)}, got 0x${hex2(u(packet, 0))}"
        }
    }

    private fun be24(packet: ByteArray, from: Int): Int =
        (u(packet, from) shl 16) or (u(packet, from + 1) shl 8) or u(packet, from + 2)

    /** Reply to 03: [1] = percent, [2] = 1 if charging. Throws IllegalArgumentException on anything else. */
    fun parseBattery(packet: ByteArray): BatteryInfo {
        expect(packet, OP_BATTERY, "battery reply")
        return BatteryInfo(percent = u(packet, 1), charging = u(packet, 2) == 1)
    }

    /** Reply to 01 is a capability bitmap. */
    fun parseSetTimeReply(packet: ByteArray): Capabilities {
        expect(packet, OP_SET_TIME, "set-time reply")
        return Capabilities(
            supportsTemperature = u(packet, 1) == 1,
            realtekMcu = u(packet, 12) and 0x20 != 0,
            supportsHrv = u(packet, 14) and 0x20 != 0,
            supportsStress = u(packet, 14) and 0x10 != 0,
            rawHex = toHex(packet),
        )
    }

    private fun settingKindByOpcode(opcode: Int): SettingKind? = SettingKind.entries.firstOrNull { it.opcode == opcode }

    /**
     * Reply to a setting read or write (opcodes 16, 2c, 36, 38, 3a).
     *
     *     16:        [1] action, [2] 01 = enabled (02 = disabled), [3] minutes
     *     2c/36/38:  [1] action, [2] 01 = enabled
     *     3a:        [1] 03, [2] action, [3] 01 = enabled
     *
     * action 01 is the answer to a read. A write acknowledgement (action 02)
     * does NOT reliably echo the state (seen: `16 02 01 00` after turning HR on
     * at 5 minutes), so read the setting back to confirm it.
     * Throws IllegalArgumentException for anything that is not a 16-byte setting reply.
     */
    fun parseSettingReply(packet: ByteArray?): SettingState {
        require(packet != null && packet.size == PACKET_LEN) { "setting reply: expected $PACKET_LEN bytes" }
        val kind = settingKindByOpcode(u(packet, 0))
            ?: throw IllegalArgumentException("setting reply: 0x${hex2(u(packet, 0))} is not a setting opcode")
        var interval: Int? = null
        val actionByte: Int
        val enabled: Boolean
        if (kind == SettingKind.TEMPERATURE) {
            require(u(packet, 1) == 0x03) {
                "temperature setting reply: expected 3a 03, got 3a ${hex2(u(packet, 1))}"
            }
            actionByte = u(packet, 2)
            enabled = u(packet, 3) == 0x01
        } else {
            actionByte = u(packet, 1)
            enabled = u(packet, 2) == 0x01
            if (kind == SettingKind.HR && u(packet, 3) != 0) interval = u(packet, 3)
        }
        val action = when (actionByte) {
            0x01 -> "read"
            0x02 -> "write"
            else -> "unknown"
        }
        return SettingState(kind, enabled, interval, toHex(packet), action)
    }

    /**
     * Reply to 21 01 (Gadgetbridge layout): steps [2..4], calories [5..7],
     * distance m [8..10] (each LE24), sport minutes [11..12], sleep minutes [13..14] (LE16).
     */
    fun parseGoals(packet: ByteArray): Goals {
        expect(packet, OP_GOALS, "goals reply")
        return Goals(
            steps = le(packet, 2, 3),
            calories = le(packet, 5, 3),
            distanceM = le(packet, 8, 3),
            sportMinutes = le(packet, 11, 2),
            sleepMinutes = le(packet, 13, 2),
            rawHex = toHex(packet),
        )
    }

    /**
     * A live heart-rate packet, or null if this is not one.
     *
     *     1e <bpm>              real-time stream, about one a second
     *     69 01 <err> <bpm>     heart-rate measurement session
     *
     * Never throws. 69 packets of another measurement type and error replies
     * (9e ee / e9 ee) give null.
     */
    fun parseLiveHr(packet: ByteArray?): LiveHr? {
        if (packet == null || packet.size != PACKET_LEN) return null
        if (u(packet, 0) == OP_LIVE_HR) return LiveHr("1e", u(packet, 1), null)
        if (u(packet, 0) == OP_MEASURE && u(packet, 1) == MEASURE_TYPE_HR) return LiveHr("69", u(packet, 3), u(packet, 2))
        return null
    }

    /** Plain words for LiveHr.error; "" when there is no error. */
    fun liveHrErrorText(error: Int?): String = when (error) {
        null, 0 -> ""
        1 -> "worn incorrectly"
        2 -> "temporary error"
        else -> "error $error"
    }

    private val SIMPLE_NOTIFICATIONS: Map<Int, String> = mapOf(
        0x01 to "new_hr_data",
        0x03 to "new_spo2_data",
        0x04 to "new_steps_data",
        0x07 to "workout_saved",
        0x28 to "unknown_28",
        0x29 to "gesture_tap",
        0x30 to "gesture_tap10",
    )

    // subtype -> (kind, name of the value byte [2])
    private val VALUE_NOTIFICATIONS: Map<Int, Pair<String, String>> = mapOf(
        0x27 to ("temperature_stored" to "value"),
        0x2A to ("hid_state" to "active"),
        0x2B to ("hrv_stored" to "value"),
        0x2C to ("stress_stored" to "value"),
        0x2D to ("gesture_other" to "arg"),
    )

    /**
     * Ring -> phone push, opcode 73. [1] is the subtype.
     * 73 12 calories are small calories (cal); the field is "kcal" = cal / 1000.
     * Same kinds and fields as protocol.py parse_notification.
     */
    fun parseNotification(packet: ByteArray): Notification {
        expect(packet, OP_NOTIFICATION, "notification")
        val subtype = u(packet, 1)
        SIMPLE_NOTIFICATIONS[subtype]?.let { return Notification(it, emptyMap()) }
        VALUE_NOTIFICATIONS[subtype]?.let { (kind, field) -> return Notification(kind, mapOf(field to u(packet, 2))) }
        return when (subtype) {
            0x0C -> Notification("battery", mapOf("percent" to u(packet, 2), "charging" to (u(packet, 3) == 1)))
            0x12 -> Notification(
                "live_activity",
                mapOf(
                    "steps" to be24(packet, 2),
                    "kcal" to be24(packet, 5) / 1000.0,
                    "distance_m" to be24(packet, 8),
                ),
            )
            else -> Notification("unknown", mapOf("subtype" to subtype))
        }
    }

    // --- Raw sensor stream notifications (a1 ..) ---

    val RAW_KINDS: List<String> = listOf("spo2", "ppg", "accel", "unknown")
    const val ACCEL_12BIT_COUNTS_PER_G = 512 // R09-style 12-bit packed decode: +-4 g

    /** Measured on an R09 (RT09CR2_V3.0): the 16-bit decode reads 8172 counts at rest. */
    const val ACCEL_16BIT_COUNTS_PER_G = 8192

    private fun signed12(value: Int): Int = if (value and 0x800 != 0) value - 0x1000 else value

    private fun be16(packet: ByteArray, from: Int): Int = (u(packet, from) shl 8) or u(packet, from + 1)

    private fun be16Signed(packet: ByteArray, from: Int): Int = be16(packet, from).toShort().toInt()

    /**
     * One raw-stream notification (a1 <sub> ..), or null if this is not one. Never throws.
     *
     *     spo2  (a1 01): raw = u16 big-endian [2..3]; b5, b7, b9 = bytes [5], [7], [9]
     *                    (meaning unverified)
     *     ppg   (a1 02): raw [2..3], max [4..5], min [6..7], diff [8..9], u16 big-endian
     *     accel (a1 03): decoded BOTH ways, as the Python tool does:
     *         12-bit packed (older R09 firmware): Y = [2],[3]; Z = [4],[5]; X = [6],[7];
     *             count = (hi << 4) | (lo & 0x0f), sign-extended from 12 bits.
     *             x12, y12, z12 = counts; gx12, gy12, gz12 = counts / 512; mag12 = |g|
     *         16-bit: three signed big-endian values in byte order,
     *             x16 = [2..3], y16 = [4..5], z16 = [6..7] (the names are positional);
     *             mag16 = vector length in counts.
     *             The tested R09 (RT09CR2_V3.0) sends THIS layout, at 8192 counts per g; the
     *             12-bit fields are kept for parity with the Python tool only.
     *     unknown (any other sub-byte, e.g. a1 05): sub = the sub-byte
     */
    fun parseRaw(packet: ByteArray?): RawSample? {
        if (packet == null || packet.size != PACKET_LEN) return null
        if (u(packet, 0) != OP_RAW) return null
        val fields = LinkedHashMap<String, Number>()
        val kind = when (u(packet, 1)) {
            0x01 -> "spo2"
            0x02 -> "ppg"
            0x03 -> "accel"
            else -> "unknown"
        }
        when (kind) {
            "spo2" -> {
                fields["raw"] = be16(packet, 2)
                fields["b5"] = u(packet, 5)
                fields["b7"] = u(packet, 7)
                fields["b9"] = u(packet, 9)
            }
            "ppg" -> {
                fields["raw"] = be16(packet, 2)
                fields["max"] = be16(packet, 4)
                fields["min"] = be16(packet, 6)
                fields["diff"] = be16(packet, 8)
            }
            "accel" -> {
                fun packed(i: Int): Int = signed12((u(packet, i) shl 4) or (u(packet, i + 1) and 0x0F))
                val y12 = packed(2)
                val z12 = packed(4)
                val x12 = packed(6)
                val x16 = be16Signed(packet, 2)
                val y16 = be16Signed(packet, 4)
                val z16 = be16Signed(packet, 6)
                val perG = ACCEL_12BIT_COUNTS_PER_G.toDouble()
                fields["x12"] = x12
                fields["y12"] = y12
                fields["z12"] = z12
                fields["gx12"] = x12 / perG
                fields["gy12"] = y12 / perG
                fields["gz12"] = z12 / perG
                fields["mag12"] = sqrt((x12 * x12 + y12 * y12 + z12 * z12).toDouble()) / perG
                fields["x16"] = x16
                fields["y16"] = y16
                fields["z16"] = z16
                // Long: three squares of up to 32768 do not fit an Int
                fields["mag16"] = sqrt((x16.toLong() * x16 + y16.toLong() * y16 + z16.toLong() * z16).toDouble())
            }
            else -> fields["sub"] = u(packet, 1)
        }
        return RawSample(kind, fields, toHex(packet))
    }

    // --- On-demand measurement replies (69 <type> <err> <value>) ---

    /**
     * The value byte of a measurement reply in display units.
     * Temperature is raw / 10 + 20 degrees C; the others are the byte itself.
     */
    fun measureValue(kind: MeasureKind, raw: Int): Double =
        if (kind == MeasureKind.TEMPERATURE) raw / 10.0 + 20 else raw.toDouble()

    /**
     * A reply of an SpO2 / stress / HRV / temperature measurement, or null. Never throws.
     *
     * 69 <03|08|0a|0b> <err> <value> ...; heart rate (69 01) is [parseLiveHr]'s,
     * every other type and every error reply (e9 ee) gives null.
     */
    fun parseMeasure(packet: ByteArray?): Measure? {
        if (packet == null || packet.size != PACKET_LEN) return null
        if (u(packet, 0) != OP_MEASURE) return null
        val kind = MeasureKind.fromType(u(packet, 1)) ?: return null
        return Measure(
            kind = kind,
            error = u(packet, 2),
            value = u(packet, 3),
            tailHex = toHex(packet.copyOfRange(4, 15)),
            ibiMs = le(packet, 6, 2),
        )
    }

    /** Text for a value byte: 97 %, 46 ms, 35.4 C, 42 (stress has no unit). */
    fun formatMeasureValue(kind: MeasureKind, raw: Int): String {
        val value = measureValue(kind, raw)
        val text = fixed(value, if (kind == MeasureKind.TEMPERATURE) 1 else 0)
        return if (kind.unit.isEmpty()) text else "$text ${kind.unit}"
    }

    /**
     * Python's f"{value:.<decimals>f}" (and "+.<decimals>f" with [plus]) for the small
     * numbers this file prints: rounded half-to-even on value * 10^decimals.
     * Hand-written so this module needs no java.* formatting.
     */
    fun fixed(value: Double, decimals: Int, plus: Boolean = false): String {
        var scale = 1L
        repeat(decimals) { scale *= 10 }
        val scaled = abs(value) * scale
        var whole = floor(scaled).toLong()
        val rest = scaled - whole
        if (rest > 0.5 || (rest == 0.5 && whole % 2 == 1L)) whole++
        val negative = value < 0 || (value == 0.0 && 1.0 / value < 0)
        val sign = if (negative) "-" else if (plus) "+" else ""
        val digits = (whole / scale).toString()
        if (decimals == 0) return sign + digits
        return sign + digits + "." + (whole % scale).toString().padStart(decimals, '0')
    }

    /**
     * Error replies are (request opcode | 0x80) followed by 0xee.
     *
     * `a1 ee` is ambiguous: it is the error form of the goals read (21 | 80) and
     * would also be the error form of the raw stream (a1 | 80 = a1). Which one it
     * is depends on what was asked: the raw stream takes it as a refusal of raw
     * mode, a pending goals request takes it as its own, and the two never run
     * together. describe() names both.
     */
    fun isErrorReply(packet: ByteArray?): Boolean =
        packet != null &&
            packet.size >= 2 &&
            u(packet, 1) == 0xEE &&
            u(packet, 0) and 0x80 != 0 &&
            (u(packet, 0) and 0x7F) in ALLOWED_OPCODES

    /** Short one-line decode of any received packet, for logs and the UI. Never throws. */
    fun describe(packet: ByteArray): String {
        if (packet.size != PACKET_LEN) return "malformed packet (${packet.size} bytes)"
        var text = describeBody(packet)
        if (!verifyPacket(packet)) text += " [bad checksum]"
        return text
    }

    private val HISTORY_NAMES: Map<Int, String> = mapOf(
        OP_HR_HISTORY to "heart-rate history",
        OP_STRESS_HISTORY to "stress history",
        OP_HRV_HISTORY to "HRV history",
        OP_ACTIVITY_HISTORY to "activity history",
    )

    private fun describeBody(packet: ByteArray): String {
        val op = u(packet, 0)
        if (isErrorReply(packet)) {
            if (op == OP_RAW) return "error reply to the raw stream (a1) or to opcode 0x21 (same bytes)"
            return "error reply to opcode 0x${hex2(op and 0x7F)}"
        }
        if (op == OP_BATTERY) {
            val info = parseBattery(packet)
            return "battery ${info.percent}%" + if (info.charging) " (charging)" else ""
        }
        if (op == OP_SET_TIME) {
            val caps = parseSetTimeReply(packet)
            val flags = listOf(
                "temperature" to caps.supportsTemperature,
                "realtek" to caps.realtekMcu,
                "hrv" to caps.supportsHrv,
                "stress" to caps.supportsStress,
            ).filter { it.second }.map { it.first }
            return "set-time reply, capabilities: " + if (flags.isEmpty()) "none" else flags.joinToString(", ")
        }
        if (op == OP_NOTIFICATION) {
            val note = parseNotification(packet)
            if (note.kind == "unknown") return "notification: unknown subtype 0x${hex2(u(packet, 1))}"
            val detail = note.fields.entries.joinToString(", ") { "${it.key}=${pythonStr(it.value)}" }
            return "notification: ${note.kind}" + if (detail.isNotEmpty()) " ($detail)" else ""
        }
        if (op == OP_PACKET_SIZE) return "packet-size indicator"
        if (op == OP_PHONE_NAME) return "phone-name reply"
        if (op == OP_FIND_DEVICE) return "find-device reply"
        if (op in HISTORY_NAMES) return describeHistory(packet)
        val settingKind = settingKindByOpcode(op)
        if (settingKind != null) {
            val state = try {
                parseSettingReply(packet)
            } catch (e: IllegalArgumentException) {
                return "${settingKind.key} setting reply (unrecognised)"
            }
            if (state.action == "write") return "${state.kind.key} setting write acknowledged"
            var text = "${state.kind.key} setting: " + if (state.enabled) "on" else "off"
            if (state.intervalMinutes != null) text += ", every ${state.intervalMinutes} min"
            return text
        }
        if (op == OP_GOALS) {
            val goals = parseGoals(packet)
            return "goals: ${goals.steps} steps, ${goals.sleepMinutes} min sleep"
        }
        val live = parseLiveHr(packet)
        if (live != null) {
            val name = if (live.method == "1e") "live heart rate" else "heart-rate measurement"
            if (live.error != null && live.error != 0) return "$name: ${liveHrErrorText(live.error)}"
            if (live.bpm == 0) return "$name: " + if (live.method == "1e") "not locked yet" else "still measuring"
            return "$name: ${live.bpm} bpm"
        }
        val measured = parseMeasure(packet)
        if (measured != null) {
            val name = "${measured.kind.key} measurement"
            if (measured.error != 0) return "$name: ${liveHrErrorText(measured.error)}"
            if (measured.value == 0) return "$name: still measuring"
            return "$name: ${formatMeasureValue(measured.kind, measured.value)}"
        }
        if (op == OP_MEASURE) return "measurement reply (type 0x${hex2(u(packet, 1))})"
        val raw = parseRaw(packet)
        if (raw != null) {
            val f = raw.fields
            if (raw.kind == "accel") {
                return "raw accel: 12-bit x=${fixed(f.getValue("gx12").toDouble(), 3, plus = true)} " +
                    "y=${fixed(f.getValue("gy12").toDouble(), 3, plus = true)} " +
                    "z=${fixed(f.getValue("gz12").toDouble(), 3, plus = true)} " +
                    "|g|=${fixed(f.getValue("mag12").toDouble(), 3)}; " +
                    "16-bit ${f["x16"]} ${f["y16"]} ${f["z16"]}"
            }
            if (raw.kind == "unknown") return "raw stream: unknown subtype 0x${hex2(f.getValue("sub").toInt())}"
            return "raw ${raw.kind}: " + f.entries.joinToString(" ") { "${it.key}=${it.value}" }
        }
        if (op == OP_MEASURE_STOP) return "measurement stop reply"
        return "unknown opcode 0x${hex2(op)}"
    }

    /** Booleans the way the Python tool prints them, so describe() texts are identical. */
    private fun pythonStr(value: Any): String = when (value) {
        true -> "True"
        false -> "False"
        else -> value.toString()
    }

    private fun describeHistory(packet: ByteArray): String {
        val op = u(packet, 0)
        val name = HISTORY_NAMES.getValue(op)
        val seq = u(packet, 1)
        if (seq == 0xFF) return "$name: no data"
        if (seq == 0x00 || (op == OP_ACTIVITY_HISTORY && seq == 0xF0)) return "$name: header"
        if (op == OP_ACTIVITY_HISTORY) {
            return "$name: slot ${u(packet, 4)}, packet ${u(packet, 5) + 1} of ${u(packet, 6)}"
        }
        return "$name: packet $seq"
    }

    // --- Pushes and the new replies (implemented in Pushes.kt; never throw) ---

    /** Classify a V1 notification as a push, or null if it is not one. */
    fun parsePush(packet: ByteArray?): RingPush? = Pushes.parsePush(packet)

    /** a0 C H A P mvH mvL a b c; null for anything else (or a bad checksum). */
    fun parseHwStatus(p: ByteArray?): DeviceStatus? = Pushes.parseHwStatus(p)

    /** 48 S S S 00 00 00 C C C D D D a a; null for anything else. */
    fun parseTodayTotals(p: ByteArray?): TodayTotals? = Pushes.parseTodayTotals(p)

    /** 0a 01 TF U G age H W (a read reply); null for anything else. */
    fun parseProfile(p: ByteArray?): Profile? = Pushes.parseProfile(p)

    /** 3b 01 01 MM SS; null for anything else. */
    fun parseTapMode(p: ByteArray?): TapModeState? = Pushes.parseTapMode(p)

    /** 78 T St tH tL HR s2 s1 s0 m2 m1 m0 c2 c1 c0; null for anything else. */
    fun parseSportStatus(p: ByteArray?): SportStatus? = Pushes.parseSportStatus(p)

    /** Zero-padded ASCII from byte [from] up to (not including) the checksum byte. */
    fun parseAscii(p: ByteArray?, from: Int): String = Pushes.parseAscii(p, from)

    // --- Names ---

    private val R12_PREFIXES = listOf("COLMI R12_", "R12_", "R11_", "R11C_")

    /**
     * Map a BLE advertised name to "R09" / "R12", "COLMI" for the generic
     * "COLMI Ring ..." name (model then only known from the hardware string),
     * or null if it is not one of ours.
     */
    fun ringModelFromName(name: String?): String? {
        if (name.isNullOrEmpty()) return null
        if (name.startsWith("R09_")) return "R09"
        if (R12_PREFIXES.any { name.startsWith(it) }) return "R12"
        // Newer units advertise a generic name (seen: "COLMI Ring 2" on an R09,
        // hardware RT09CR2_V3.0). The model is only known from the hardware string.
        if (name.startsWith("COLMI Ring")) return "COLMI"
        return null
    }

    /**
     * True for the firmware family the newer commands were verified against
     * (RT09CR2, firmware 3.00.03 static analysis): a DIS hardware string that
     * starts with RT09CR2. Null / blank / any other ring = false. Commands whose
     * meaning comes only from that analysis are sent only to this family.
     */
    fun isVerifiedFirmwareFamily(hardware: String?): Boolean = hardware != null && hardware.trim().startsWith("RT09CR2")

    /** Map a hardware revision string (GATT 2A27) to "R09" / "R12", or null. */
    fun ringModelFromHardware(hardware: String?): String? {
        if (hardware.isNullOrEmpty()) return null
        if (hardware.startsWith("RT09") || hardware.startsWith("R09")) return "R09"
        if (listOf("RT11", "RT12", "R11", "R12").any { hardware.startsWith(it) }) return "R12"
        return null
    }
}

/**
 * Joins big-data notifications into whole frames.
 *
 * feed(fragment) returns the complete frame (header + payload, exactly
 * len + 6 bytes) once enough bytes have arrived, else null. It then resets
 * itself for the next frame. Only the first fragment carries a header.
 *
 * If a fragment that looks like a fresh header (bc + a known reply type +
 * a sane length) arrives while a frame is unfinished, the unfinished frame
 * is dropped and assembly restarts from the new header. Problems are
 * appended to [warnings]; feed() never throws.
 */
class BigDataAssembler {
    private var buffer = ByteArray(0)
    val warnings: MutableList<String> = mutableListOf()

    /**
     * The reply types of the exchange in progress: a mid-frame
     * restart only fires for a header of one of these types, so a continuation fragment
     * that happens to start with `bc <type> <small len>` inside a long 12 / 27 / 42
     * payload does not restart assembly. Null (between exchanges) means
     * [Protocol.BIGDATA_KNOWN_TYPES].
     */
    var expected: Set<Int>? = null

    /** True while a frame has started but is not complete. */
    val pending: Boolean get() = buffer.isNotEmpty()

    fun reset() {
        buffer = ByteArray(0)
    }

    fun feed(fragment: ByteArray?): ByteArray? {
        if (fragment == null || fragment.isEmpty()) return null
        if (buffer.isNotEmpty() && looksLikeNewFrame(fragment)) {
            warnings.add("new big-data header after ${buffer.size} bytes of an unfinished frame; restarting")
            buffer = ByteArray(0)
        }
        if (buffer.isEmpty() && Protocol.u(fragment, 0) != Protocol.OP_BIGDATA) {
            warnings.add("dropped ${fragment.size} bytes that do not start a big-data frame")
            return null
        }
        buffer += fragment
        val header = Protocol.bigDataHeader(buffer) ?: return null // fewer than 6 bytes so far
        val length = header.length
        if (length > Protocol.BIGDATA_MAX_LEN) {
            warnings.add("big-data frame declares $length bytes; dropped")
            buffer = ByteArray(0)
            return null
        }
        val total = Protocol.BIGDATA_HEADER_LEN + length
        if (buffer.size < total) return null
        val frame = buffer.copyOfRange(0, total)
        val extra = buffer.copyOfRange(total, buffer.size)
        buffer = ByteArray(0)
        if (extra.isNotEmpty()) {
            if (Protocol.u(extra, 0) == Protocol.OP_BIGDATA) {
                buffer = extra // start of the next frame
            } else {
                warnings.add("dropped ${extra.size} bytes after the end of a big-data frame")
            }
        }
        return frame
    }

    private fun looksLikeNewFrame(fragment: ByteArray): Boolean {
        val header = Protocol.bigDataHeader(fragment) ?: return false
        return header.type in (expected ?: Protocol.BIGDATA_KNOWN_TYPES) && header.length <= Protocol.BIGDATA_MAX_LEN
    }
}
