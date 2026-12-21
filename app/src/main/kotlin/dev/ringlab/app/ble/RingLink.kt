package dev.ringlab.app.ble

/** A failure with a plain-language message that is safe to show the user. */
class RingError(message: String) : Exception(message)

const val DISCONNECTED_MESSAGE = "The ring disconnected."

/**
 * An open GATT link to one ring: services discovered, device info read,
 * notifications switched on. Implemented by AndroidRingLink on a phone and by
 * a fake in the unit tests. [RingConnection] is the only user.
 */
interface RingLink {
    interface Listener {
        /** One notification, in arrival order. [charUuid] is lower-case. */
        fun onNotification(charUuid: String, data: ByteArray)

        fun onDisconnected()
    }

    val address: String
    val name: String?
    val hardware: String?
    val firmware: String?

    /** The ring has the 16-byte command characteristic (6e400002). */
    val hasCommandWrite: Boolean

    /** The ring has the big-data write characteristic (de5bf72a). */
    val hasBigDataWrite: Boolean

    /** Characteristics whose notifications are on (lower-case UUIDs). */
    val notifyChars: List<String>

    /**
     * The negotiated ATT MTU, or null when it is not known (no MTU exchange, or a
     * fake link). The default keeps the other test fakes compiling.
     */
    val mtu: Int? get() = null

    var listener: Listener?

    /** Write one 16-byte command to CHAR_WRITE_V1. Implementations re-check the allowlist. */
    suspend fun writeCommand(packet: ByteArray)

    /** Write one big-data request to CHAR_WRITE_V2. Implementations re-check the allowlist. */
    suspend fun writeBigData(data: ByteArray)

    /** Disconnect and release the link. Safe to call more than once. */
    suspend fun close()
}
