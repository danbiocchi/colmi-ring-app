package dev.ringlab.core

/*
 * Pushes (frames the ring sends unasked) and the newer 16-byte replies.
 * Reached through Protocol.parsePush / parseHwStatus / ...
 *
 * Pure logic, never throws: anything that does not fit gives null.
 */
internal object Pushes {
    private fun u(p: ByteArray, i: Int): Int = p[i].toInt() and 0xFF

    private fun be16(p: ByteArray, from: Int): Int = (u(p, from) shl 8) or u(p, from + 1)

    private fun be24(p: ByteArray, from: Int): Int = (u(p, from) shl 16) or (u(p, from + 1) shl 8) or u(p, from + 2)

    /** A whole, checksum-correct 16-byte packet with opcode [op]. */
    private fun isReply(p: ByteArray?, op: Int): Boolean =
        p != null && p.size == Protocol.PACKET_LEN && u(p, 0) == op && Protocol.verifyPacket(p)

    /**
     * Classify one V1 notification.
     *
     *     73 0c P C          Battery
     *     73 12 S3 C3 D3     LiveActivity (steps, calories in cal, metres; BE24 each)
     *     73 01|03|04|07     Stored(HR | SPO2 | ACTIVITY | WORKOUT)
     *     73 27|2b|2c V      StoredValue(skin_temp_c | hrv | stress, V)
     *     73 29              GestureTap(7)
     *     73 30 01           GestureTap(10)
     *     73 2a|2d A         GestureOther(subtype, A)
     *     73 anything else   Unknown (73 28 carries two state bytes, not a gesture)
     *     02 02              Shake
     *     2f n               PacketSize(n)
     *     78 ...             Sport(SportStatus)
     *     anything else      null (02 00 is the reply to 02 04 / 02 06, not a push)
     *
     * Guards: null for anything that is not 16 bytes; a frame that would classify but
     * whose checksum is wrong becomes Unknown, so a corrupt frame can never trigger a
     * phone action or a stored value.
     */
    fun parsePush(packet: ByteArray?): RingPush? {
        if (packet == null || packet.size != Protocol.PACKET_LEN) return null
        val push = classify(packet) ?: return null
        if (!Protocol.verifyPacket(packet)) return RingPush.Unknown(push.hex)
        return push
    }

    private fun classify(p: ByteArray): RingPush? {
        val hex = Protocol.toHex(p)
        return when (u(p, 0)) {
            Protocol.OP_NOTIFICATION -> when (val sub = u(p, 1)) {
                0x0C -> RingPush.Battery(u(p, 2), u(p, 3) == 1, hex)
                0x12 -> RingPush.LiveActivity(be24(p, 2), be24(p, 5), be24(p, 8), hex)
                0x01 -> RingPush.Stored(StoredKind.HR, hex)
                0x03 -> RingPush.Stored(StoredKind.SPO2, hex)
                0x04 -> RingPush.Stored(StoredKind.ACTIVITY, hex)
                0x07 -> RingPush.Stored(StoredKind.WORKOUT, hex)
                0x27 -> RingPush.StoredValue("skin_temp_c", u(p, 2), hex)
                0x2B -> RingPush.StoredValue("hrv", u(p, 2), hex)
                0x2C -> RingPush.StoredValue("stress", u(p, 2), hex)
                0x29 -> RingPush.GestureTap(7, hex)
                0x30 -> if (u(p, 2) == 0x01) RingPush.GestureTap(10, hex) else RingPush.Unknown(hex)
                0x2A, 0x2D -> RingPush.GestureOther(sub, u(p, 2), hex)
                else -> RingPush.Unknown(hex)
            }
            Protocol.OP_SHAKE -> if (u(p, 1) == 0x02) RingPush.Shake(hex) else null
            Protocol.OP_PACKET_SIZE -> RingPush.PacketSize(u(p, 1), hex)
            Protocol.OP_SPORT_STATUS -> RingPush.Sport(sportStatus(p), hex)
            else -> null
        }
    }

    /**
     * a0 C H A P mvH mvL a b c: C charger chip id, H / A sensor self-test
     * bytes (stored raw: the docs disagree on their order), P percent, mV BE16, a and the
     * BE16 b c are PPG calibration values. Charging is not in this reply.
     */
    fun parseHwStatus(p: ByteArray?): DeviceStatus? {
        if (!isReply(p, Protocol.OP_HW_STATUS)) return null
        p!!
        return DeviceStatus(
            percent = u(p, 4),
            charging = null,
            millivolts = be16(p, 5),
            chargerId = u(p, 1),
            sensorA = u(p, 2),
            sensorB = u(p, 3),
            ppgCalA = u(p, 7),
            ppgCalB = be16(p, 8),
            rawHex = Protocol.toHex(p),
        )
    }

    /** 48 S S S 00 00 00 C C C D D D a a: steps BE24, calories (cal) BE24, metres BE24, active minutes BE16. */
    fun parseTodayTotals(p: ByteArray?): TodayTotals? {
        if (!isReply(p, Protocol.OP_TODAY)) return null
        p!!
        return TodayTotals(be24(p, 1), be24(p, 7), be24(p, 10), be16(p, 13), Protocol.toHex(p))
    }

    /** 0a 01 TF U G age H W (a read reply). The write reply (0a 02 TF U) gives null. */
    fun parseProfile(p: ByteArray?): Profile? {
        if (!isReply(p, Protocol.OP_PROFILE) || u(p!!, 1) != 0x01) return null
        return Profile(u(p, 2), u(p, 3), u(p, 4), u(p, 5), u(p, 6), u(p, 7), Protocol.toHex(p))
    }

    /** 3b 01 01 MM SS: the tap mode and its sensitivity byte. */
    fun parseTapMode(p: ByteArray?): TapModeState? {
        if (!isReply(p, Protocol.OP_GESTURE) || u(p!!, 1) != 0x01 || u(p, 2) != 0x01) return null
        return TapModeState(u(p, 3), u(p, 4), Protocol.toHex(p))
    }

    /**
     * 78 T St tH tL HR s2 s1 s0 m2 m1 m0 c2 c1 c0: elapsed BE16 [3..4],
     * steps BE24 [6..8], distance in metres BE24 [9..11], calories in cal BE24 [12..14].
     */
    fun parseSportStatus(p: ByteArray?): SportStatus? {
        if (!isReply(p, Protocol.OP_SPORT_STATUS)) return null
        return sportStatus(p!!)
    }

    private fun sportStatus(p: ByteArray): SportStatus =
        SportStatus(u(p, 1), u(p, 2), be16(p, 3), u(p, 5), be24(p, 6), be24(p, 9), be24(p, 12), Protocol.toHex(p))

    /**
     * Zero-padded ASCII from [from] up to the checksum byte (or the end of a shorter array).
     * Stops at the first 0; a non-printable byte becomes '?'. Never throws.
     */
    fun parseAscii(p: ByteArray?, from: Int): String {
        if (p == null || from < 0) return ""
        val end = minOf(p.size, Protocol.PACKET_LEN - 1)
        val sb = StringBuilder()
        for (i in from until end) {
            val c = u(p, i)
            if (c == 0) break
            sb.append(if (c in 0x20..0x7E) c.toChar() else '?')
        }
        return sb.toString()
    }
}
