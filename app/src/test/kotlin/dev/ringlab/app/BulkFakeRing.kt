package dev.ringlab.app

import dev.ringlab.core.Goals
import dev.ringlab.core.Profile
import dev.ringlab.core.Protocol
import dev.ringlab.core.SettingKind
import java.time.LocalDate as JLocalDate
import java.time.ZoneOffset

/**
 * A fake R09 for the sync tests: answers every request the sync
 * may send by its SHAPE, from a small model of the ring's state, with frames built from
 * the known layouts. Settings writes change the model,
 * so a read-back sees them. History requests (15 / 37 / 39 / 43, 2a / 27 / 25) can be
 * answered from a golden capture instead ([useGolden]).
 *
 * Every write still goes through [FakeLink], which asserts the allow-list.
 * Override any answer with [v1] (by opcode) or [bulk] (by big-data command): return
 * null from an override to fall back to the default answer.
 */
class BulkFakeRing(val link: FakeLink) {
    /** The `2f n` sent before the reply to `01`; null sends none. */
    var payloadSize: Int? = 0xF4

    /** > 0: big-data frames are split into notifications of this many bytes. */
    var chunkSize: Int = 0

    // -- the ring's state --
    var hrOn = false
    var hrInterval = 30
    var spo2On = false
    var stressOn = false
    var hrvOn = false
    var temperatureOn = false
    var goals = Goals(5000, 300000, 3000, 120, 480, "")
    var profile = Profile(0, 0, 0, 30, 170, 65)
    var tapMode = 0
    var steps = 1234
    var caloriesCal = 56000
    var distanceM = 900
    var activeMin = 12
    var firmwareString = "3.00.03_260929"
    var model = "R09"

    /** Overrides by 16-byte opcode: the notifications to send, or null for the default. */
    val v1 = HashMap<Int, (ByteArray) -> List<ByteArray>?>()

    /** Overrides by big-data command: the whole frames to send, or null for the default. */
    val bulk = HashMap<Int, (ByteArray) -> List<ByteArray>?>()

    /** Commands (V1 opcode / big-data command) the ring ignores completely. */
    val silentV1 = mutableSetOf<Int>()
    val silentBulk = mutableSetOf<Int>()

    private var golden: Golden? = null

    init {
        link.onWrite = { char, data -> answer(char, data) }
    }

    /** Answer the history requests the way [g]'s ring answered the same request (by day). */
    fun useGolden(g: Golden): BulkFakeRing {
        golden = g
        return this
    }

    /** Hex of every write, in order. */
    val sent: List<String> get() = link.written.map { it.second.hex() }

    /** Hex of the big-data writes, in order. */
    val sentBulk: List<String> get() = link.written.filter { it.first == Protocol.CHAR_WRITE_V2 }.map { it.second.hex() }

    private fun v1Reply(vararg packets: ByteArray) = packets.map { Protocol.CHAR_NOTIFY_V1 to it }

    private fun answer(char: String, data: ByteArray): List<Pair<String, ByteArray>> {
        if (char == Protocol.CHAR_WRITE_V2) {
            val cmd = data[1].toInt() and 0xFF
            if (cmd in silentBulk) return emptyList()
            val frames = bulk[cmd]?.invoke(data) ?: defaultBulk(cmd, data)
            return frames.flatMap { split(it) }.map { Protocol.CHAR_NOTIFY_V2 to it }
        }
        val op = data[0].toInt() and 0xFF
        if (op in silentV1) return emptyList()
        val replies = v1[op]?.invoke(data) ?: defaultV1(op, data)
        return replies.map { Protocol.CHAR_NOTIFY_V1 to it }
    }

    private fun split(frame: ByteArray): List<ByteArray> =
        if (chunkSize <= 0) listOf(frame) else frame.toList().chunked(chunkSize).map { it.toByteArray() }

    // ------------------------------------------------------------ 16-byte

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    private fun hexOf(vararg v: Int) = v.joinToString(" ") { Protocol.toHex(byteArrayOf(it.toByte())) }

    private fun le24(v: Int) = hexOf(v and 0xFF, (v shr 8) and 0xFF, (v shr 16) and 0xFF)

    private fun be24(v: Int) = hexOf((v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF)

    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII).joinToString(" ") { Protocol.toHex(byteArrayOf(it)) }

    private fun defaultV1(op: Int, d: ByteArray): List<ByteArray> {
        val sub = u(d, 1)
        return when (op) {
            Protocol.OP_PHONE_NAME -> listOf(pkt("04 00"))
            Protocol.OP_SET_TIME -> listOfNotNull(
                payloadSize?.let { pkt("2f ${hexOf(it)}") },
                pkt("01 01 00 00 02 00 00 00 00 01 00 20 00 00 30"),
            )
            Protocol.OP_HR_SETTING -> if (sub == 0x01) listOf(pkt("16 01 ${hexOf(if (hrOn) 1 else 2, hrInterval)}")) else {
                hrOn = u(d, 2) == 0x01
                hrInterval = u(d, 3)
                listOf(pkt("16 02 01 00"))
            }
            Protocol.OP_SPO2_SETTING -> onOff(op, d, { spo2On }) { spo2On = it }
            Protocol.OP_STRESS_SETTING -> onOff(op, d, { stressOn }) { stressOn = it }
            Protocol.OP_HRV_SETTING -> onOff(op, d, { hrvOn }) { hrvOn = it }
            Protocol.OP_TEMPERATURE_SETTING -> if (u(d, 2) == 0x01) {
                listOf(pkt("3a 03 01 ${hexOf(if (temperatureOn) 1 else 0)}"))
            } else {
                temperatureOn = u(d, 3) == 0x01
                listOf(pkt("3a 03 02 ${hexOf(u(d, 3))}"))
            }
            Protocol.OP_GOALS -> if (sub == 0x01) {
                val g = goals
                listOf(
                    pkt(
                        "21 01 ${le24(g.steps)} ${le24(g.calories)} ${le24(g.distanceM)} " +
                            hexOf(g.sportMinutes and 0xFF, g.sportMinutes shr 8, g.sleepMinutes and 0xFF, g.sleepMinutes shr 8)
                    )
                )
            } else {
                fun le(i: Int, n: Int) = (0 until n).sumOf { u(d, i + it) shl (8 * it) }
                goals = Goals(le(2, 3), le(5, 3), le(8, 3), le(11, 2), le(13, 2), "")
                listOf(pkt("21 02"))
            }
            Protocol.OP_PROFILE -> if (sub == 0x01) {
                val p = profile
                listOf(pkt("0a 01 ${hexOf(p.timeFormat, p.units, p.sex, p.age, p.heightCm, p.weightKg)}"))
            } else {
                profile = Profile(u(d, 2), u(d, 3), u(d, 4), u(d, 5), u(d, 6), u(d, 7))
                listOf(pkt("0a 02 ${hexOf(u(d, 2), u(d, 3))}"))
            }
            Protocol.OP_GESTURE -> if (sub == 0x01) listOf(pkt("3b 01 01 ${hexOf(tapMode)} 01")) else {
                tapMode = u(d, 3)
                listOf(pkt("3b 02 01 ${hexOf(tapMode)}"))
            }
            Protocol.OP_SHAKE -> listOf(pkt("02 00"))
            Protocol.OP_TODAY -> listOf(pkt("48 ${be24(steps)} 00 00 00 ${be24(caloriesCal)} ${be24(distanceM)} ${hexOf(activeMin shr 8, activeMin and 0xFF)}"))
            Protocol.OP_FW_VERSION -> listOf(pkt("93 00"), pkt("93 ${ascii(firmwareString.take(14))}"))
            Protocol.OP_MODEL -> listOf(pkt("9e ${ascii(model)}"))
            Protocol.OP_FEATURES -> listOf(pkt("3c 01 02 03 04"))
            Protocol.OP_HW_STATUS -> listOf(pkt("a0 01 02 03 5c 0f a0 11 22 33"))
            Protocol.OP_HR_HISTORY, Protocol.OP_STRESS_HISTORY, Protocol.OP_HRV_HISTORY, Protocol.OP_ACTIVITY_HISTORY ->
                goldenV1(op, d) ?: listOf(pkt("${hexOf(op)} ff"))
            else -> emptyList() // c3, a1 05, ...: no reply
        }
    }

    private fun onOff(op: Int, d: ByteArray, get: () -> Boolean, set: (Boolean) -> Unit): List<ByteArray> =
        if (u(d, 1) == 0x01) listOf(pkt("${hexOf(op)} 01 ${hexOf(if (get()) 1 else 0)}")) else {
            set(u(d, 2) == 0x01)
            listOf(pkt("${hexOf(op)} 02 ${hexOf(u(d, 2))}"))
        }

    /** The capture's reply to the same request: HR by its date, the others by their day byte. */
    private fun goldenV1(op: Int, d: ByteArray): List<ByteArray>? {
        val g = golden ?: return null
        val candidates = g.requests.filter { it.writeChar == Protocol.CHAR_WRITE_V1 && u(it.tx, 0) == op }
        val match = if (op == Protocol.OP_HR_HISTORY) {
            fun date(p: ByteArray): JLocalDate {
                val ts = (0 until 4).fold(0L) { acc, i -> acc or ((p[1 + i].toLong() and 0xFF) shl (8 * i)) }
                return java.time.LocalDateTime.ofEpochSecond(ts, 0, ZoneOffset.UTC).toLocalDate()
            }
            candidates.firstOrNull { date(it.tx) == date(d) }
        } else {
            candidates.firstOrNull { u(it.tx, 1) == u(d, 1) }
        }
        return match?.rx?.filter { it.first == Protocol.CHAR_NOTIFY_V1 }?.map { it.second }
    }

    // ------------------------------------------------------------ big data

    private fun goldenBulk(cmd: Int): List<ByteArray>? {
        val g = golden ?: return null
        val r = g.requests.firstOrNull { it.writeChar == Protocol.CHAR_WRITE_V2 && u(it.tx, 1) == cmd } ?: return null
        return r.rx.filter { it.first == Protocol.CHAR_NOTIFY_V2 }.map { it.second }
    }

    private fun defaultBulk(cmd: Int, d: ByteArray): List<ByteArray> {
        val payload = d.copyOfRange(Protocol.BIGDATA_HEADER_LEN, d.size)
        return when (cmd) {
            Protocol.BIGDATA_TYPE_SPO2 -> goldenBulk(cmd) ?: listOf(big(cmd, ByteArray(0)))
            Protocol.BIGDATA_TYPE_SLEEP -> {
                val main = goldenBulk(cmd) ?: listOf(big(cmd, byteArrayOf(0)))
                if (payload.size == 2) listOf(big(Protocol.BIGDATA_TYPE_NAPS, byteArrayOf(0))) + main else main
            }
            Protocol.BIGDATA_TYPE_TEMPERATURE -> goldenBulk(cmd) ?: run {
                val days = payload[0].toInt() and 0xFF
                (days downTo 0).map { big(cmd, byteArrayOf(it.toByte(), 0x1e)) }
            }
            Protocol.BIGDATA_TYPE_SLEEP_RECORD -> listOf(big(cmd, byteArrayOf(payload[0]) + ByteArray(100)))
            Protocol.BIGDATA_TYPE_HOURLY -> listOf(big(cmd, byteArrayOf(payload[0]))) // "no record" for that day
            Protocol.BIGDATA_TYPE_WORKOUTS_REQ -> listOf(big(Protocol.BIGDATA_TYPE_WORKOUTS, byteArrayOf(0)))
            Protocol.BIGDATA_TYPE_WORKOUT_HR_REQ -> listOf(big(Protocol.BIGDATA_TYPE_WORKOUT_HR_HEAD, byteArrayOf(1) + payload))
            Protocol.BIGDATA_TYPE_IDENTITY -> {
                val name = "COLMI Ring 2".toByteArray()
                listOf(big(cmd, byteArrayOf(payload[0], 1, 6, 1, name.size.toByte()) + name))
            }
            else -> emptyList()
        }
    }

    companion object {
        /** A status frame `bc <cmd> 01 00 <crc> <s>`. */
        fun status(cmd: Int, s: Int): ByteArray = big(cmd, byteArrayOf(s.toByte()))

        /** [frame] with its CRC broken. */
        fun badCrc(frame: ByteArray): ByteArray = frame.copyOf().also { it[4] = (it[4].toInt() xor 0x5A).toByte() }

        /** The 16-byte read requests of step 1, in order, for a temperature-capable ring. */
        fun settingsReads(temperature: Boolean = true): List<String> {
            val kinds = mutableListOf(SettingKind.HR, SettingKind.SPO2, SettingKind.STRESS, SettingKind.HRV)
            if (temperature) kinds.add(SettingKind.TEMPERATURE)
            return kinds.map { Protocol.settingReadRequest(it).hex() } +
                listOf(Protocol.goalsReadRequest(), Protocol.profileReadRequest(), Protocol.tapModeReadRequest()).map { it.hex() }
        }
    }
}
