package dev.ringlab.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** "03 57 00" or "035700" -> bytes. */
fun hx(s: String): ByteArray {
    val clean = s.replace(" ", "")
    require(clean.length % 2 == 0) { "odd hex: $s" }
    return ByteArray(clean.length / 2) { clean.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}

fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

/** Hand-build a received 16-byte packet (any opcode) with a valid checksum. */
fun pkt(body: ByteArray): ByteArray {
    require(body.size <= 15)
    val packet = body.copyOf(16)
    packet[15] = (packet.take(15).sumOf { it.toInt() and 0xFF } and 0xFF).toByte()
    return packet
}

fun pkt(bodyHex: String): ByteArray = pkt(hx(bodyHex))

fun pkt(vararg head: Int): ByteArray = pkt(bytes(*head))

/** Hand-build a big-data frame: bc <type> <len LE16> <crc LE16> <payload>. */
fun big(kind: Int, payload: ByteArray): ByteArray {
    val crc = Protocol.crc16Modbus(payload)
    return bytes(0xBC, kind, payload.size and 0xFF, payload.size shr 8, crc and 0xFF, crc shr 8) + payload
}

fun le16(value: Int): ByteArray = bytes(value and 0xFF, (value shr 8) and 0xFF)

fun d(year: Int, month: Int, day: Int): LocalDate = LocalDate(year, month, day)

fun dt(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0, second: Int = 0): LocalDateTime =
    LocalDateTime(year, month, day, hour, minute, second)

fun ByteArray.hex(): String = Protocol.toHex(this)

fun <C : HistoryCollector> feedAll(collector: C, packets: List<ByteArray?>): C {
    for (packet in packets) collector.feed(packet)
    return collector
}

fun byStart(samples: List<Sample>, metric: String? = null): Map<LocalDateTime, Double> =
    samples.filter { metric == null || it.metric == metric }.associate { it.start to it.value }
