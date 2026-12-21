package dev.ringlab.core

import kotlinx.datetime.LocalDate

/*
 * Synthetic frames for the formats no capture shows yet (3e, 11, 12, 42, 44/45, 5a,
 * a0, 48, 0a, 93, 9e, 3c, 78, 73 29/30), built from the documented layouts of
 * the 6e40 command and de5b bulk channels.
 */
object Frames {
    /** Day number of [date] as the ring counts it: days since 2000-01-01. */
    fun dayNumber(date: LocalDate): Long = date.toEpochDays().toLong() - LocalDate(2000, 1, 1).toEpochDays().toLong()

    fun leBytes(value: Long, size: Int): ByteArray = ByteArray(size) { ((value shr (8 * it)) and 0xFF).toByte() }

    // --- damage, for the "never throws" checks ---

    /** The frame without its last [cut] bytes. */
    fun truncated(frame: ByteArray, cut: Int = 3): ByteArray = frame.copyOf(maxOf(0, frame.size - cut))

    /** The frame with [extra] bytes after the declared length. */
    fun overLong(frame: ByteArray, extra: Int = 4): ByteArray = frame + ByteArray(extra) { 0x5A }

    /** The frame with one payload byte changed, so its CRC no longer matches. */
    fun badCrc(frame: ByteArray): ByteArray {
        val copy = frame.copyOf()
        val i = if (copy.size > Protocol.BIGDATA_HEADER_LEN) copy.size - 1 else copy.size - 1
        copy[i] = (copy[i].toInt() xor 0x01).toByte()
        return copy
    }

    // --- bc 11: sleep record ---

    fun sleepRecordBody(
        dayNumber: Long,
        state: Int = 2,
        segments: Int = 1,
        totalMin: Int = 0,
        deepMin: Int = 0,
        lightMin: Int = 0,
        awakeMin: Int = 0,
        startMin: Int = 0,
        endMin: Int = 0,
        hrBaseline: Int = 60,
        stages: List<Pair<Int, Int>> = emptyList(),
        n: Int = stages.size,
    ): ByteArray {
        val r = ByteArray(100)
        leBytes(dayNumber, 4).copyInto(r, 0)
        r[4] = state.toByte()
        r[5] = segments.toByte()
        le16(totalMin).copyInto(r, 6)
        le16(deepMin).copyInto(r, 8)
        le16(lightMin).copyInto(r, 10)
        le16(awakeMin).copyInto(r, 12)
        le16(startMin).copyInto(r, 14)
        le16(endMin).copyInto(r, 16)
        r[18] = hrBaseline.toByte()
        r[19] = n.toByte()
        for ((i, pair) in stages.take(40).withIndex()) {
            r[20 + i] = pair.first.toByte()
            r[60 + i] = pair.second.toByte()
        }
        return r
    }

    fun sleepRecord(daysAgo: Int, body: ByteArray): ByteArray = big(0x11, bytes(daysAgo) + body)

    // --- bc 12: hourly activity ---

    /** One 12-byte entry; bytes 9-11 are stale stack bytes (non-zero on purpose). */
    fun hourEntry(steps: Int, movement: Int, distanceM: Int, calories001: Int, activeMin: Int): ByteArray =
        le16(steps) + le16(movement) + le16(distanceM) + le16(calories001) + bytes(activeMin, 0xA5, 0x5A, 0x77)

    val ERASED_ENTRY: ByteArray = ByteArray(12) { 0xFF.toByte() }

    /** `[daysAgo]` + 24 entries; hours not in [entries] get [fill] (zeros by default). */
    fun hourly(daysAgo: Int, entries: Map<Int, ByteArray>, fill: ByteArray = ByteArray(12)): ByteArray {
        var payload = bytes(daysAgo)
        for (h in 0 until 24) payload += entries[h] ?: fill
        return big(0x12, payload)
    }

    // --- bc 42: workouts ---

    fun tlv(id: Int, value: Long, size: Int): ByteArray = bytes(2 + size, id) + leBytes(value, size)

    fun workoutRecord(sportType: Int, vararg tlvs: ByteArray): ByteArray {
        var body = ByteArray(0)
        for (t in tlvs) body += t
        return bytes(2 + body.size, sportType) + body
    }

    fun workouts(count: Int, vararg records: ByteArray): ByteArray {
        var payload = bytes(count)
        for (r in records) payload += r
        return big(0x42, payload)
    }

    /** A step-counting workout with every documented TLV (ids 01-09, 0d, 13). */
    fun fullWorkout(startRaw: Long, sportType: Int = 7): ByteArray = workoutRecord(
        sportType,
        tlv(0x01, startRaw, 4),
        tlv(0x02, 1800, 2),
        tlv(0x03, 4200, 2),
        tlv(0x04, 312_500, 4),
        tlv(0x05, 2, 2),
        tlv(0x06, 410, 2),
        tlv(0x07, 128, 1),
        tlv(0x08, 92, 1),
        tlv(0x09, 171, 1),
        tlv(0x0D, 166, 1),
        tlv(0x13, 5000, 4),
    )

    // --- bc 44 / 45: workout heart rate ---

    fun hrHead(chunks: Int, interval: Int): ByteArray = big(0x44, bytes(0) + le16(chunks) + bytes(interval, 0x01, 0x11))

    fun hrNotFound(type: Int, startRaw: Long): ByteArray = big(0x44, bytes(1, type) + leBytes(startRaw, 4))

    fun hrInvalidType(type: Int): ByteArray = big(0x44, bytes(2, type))

    fun hrChunk(i: Int, samples: List<Int>): ByteArray = big(0x45, le16(i) + ByteArray(samples.size) { samples[it].toByte() })

    // --- bc 5a: identity ---

    fun identity(sub: Int, vararg fields: Pair<Int, ByteArray>, count: Int = 6): ByteArray {
        var payload = bytes(sub, 0x01, count)
        for ((id, value) in fields) payload += bytes(id, value.size) + value
        return big(0x5A, payload)
    }

    fun ascii(s: String): ByteArray = s.encodeToByteArray()

    // --- 16-byte replies and pushes ---

    /** a0 C H A P mvH mvL a b c */
    fun hwStatus(charger: Int, h: Int, a: Int, percent: Int, mv: Int, ppgA: Int, ppgB: Int): ByteArray =
        pkt(0xA0, charger, h, a, percent, mv shr 8, mv and 0xFF, ppgA, ppgB shr 8, ppgB and 0xFF)

    fun be24(v: Int): IntArray = intArrayOf((v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF)

    /** 48 S S S 00 00 00 C C C D D D a a */
    fun todayTotals(steps: Int, cal: Int, metres: Int, activeMin: Int): ByteArray =
        pkt(0x48, *be24(steps), 0, 0, 0, *be24(cal), *be24(metres), activeMin shr 8, activeMin and 0xFF)

    /** 78 T St tH tL HR s2 s1 s0 m2 m1 m0 c2 c1 c0 */
    fun sportStatus(type: Int, state: Int, elapsed: Int, hr: Int, steps: Int, metres: Int, cal: Int): ByteArray =
        pkt(0x78, type, state, elapsed shr 8, elapsed and 0xFF, hr, *be24(steps), *be24(metres), *be24(cal))

    /** A 16-byte packet: [op] + ASCII text, zero padded, with checksum. */
    fun asciiReply(op: Int, text: String): ByteArray = pkt(bytes(op) + ascii(text))

    /** A packet with a wrong checksum. */
    fun badSum(packet: ByteArray): ByteArray {
        val copy = packet.copyOf()
        copy[15] = (copy[15] + 1).toByte()
        return copy
    }
}
