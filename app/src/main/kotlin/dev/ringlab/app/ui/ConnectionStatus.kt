package dev.ringlab.app.ui

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The connection state as one glanceable indicator (v0.9: a greyed ring inside a connection
 * icon). Pure: the screens draw [ConnectionView] with design/components/Connection.kt.
 *
 * Each state has a shape as well as a colour, so it never rests on colour alone: CONNECTED = the ring in the accent
 * colour with a filled green dot; CONNECTING = a grey ring with a hollow dot; NOT_CONNECTED, BLUETOOTH_OFF and
 * NO_PERMISSION = a grey ring with a slash; NO_RING = a grey ring and a "+". One or two words stand next to it.
 * v0.12: RELEASED ("Release ring") = a grey ring with a pause mark (two bars), never the crossed ring: the user freed
 * the ring on purpose and the app will not connect until Connect.
 */
enum class ConnKind { CONNECTED, CONNECTING, NOT_CONNECTED, BLUETOOTH_OFF, NO_PERMISSION, NO_RING, RELEASED }

/** What the drawn mark at the ring shows: a filled dot, three small dots, a slash, or a "+" (no ring yet). */
/**
 * The small sign on the connection badge. v0.9: connecting is three small dots ("…", in progress) and no
 * ring a "+" (add one), so neither reads like the hollow (rough) or dashed (greyed) trust marks.
 */
enum class ConnGlyph { DOT, DOTS, SLASH, PLUS, PAUSE }

data class ConnectionView(
    val kind: ConnKind,
    /** One or two words: "Connected", "Connecting…", "Not connected", "Bluetooth off", "Needs permission", "No ring yet". */
    val words: String,
    /** The battery as the ring reported it; only while connected (no guess, no stale value). */
    val battery: Int?,
    val charging: Boolean,
    /** "as of 13:38": how old the stored data is while not connected; null while connected or never synced. */
    val asOf: String?,
) {
    val glyph: ConnGlyph get() = ConnectionStatus.glyph(kind)
    val connected: Boolean get() = kind == ConnKind.CONNECTED

    /** The screen-reader label of the whole indicator: "R09 connected, battery 72%", "Not connected, data as of 13:38". */
    fun description(ring: String?): String {
        val head = if (kind == ConnKind.CONNECTED && !ring.isNullOrBlank()) "$ring connected" else words
        val tail = listOfNotNull(
            battery?.let { "battery $it%" + if (charging) ", charging" else "" },
            asOf?.let { "data $it" },
        )
        return (listOf(head) + tail).joinToString(", ")
    }
}

object ConnectionStatus {
    const val CONNECTED = "Connected"
    const val CONNECTING = "Connecting…"
    const val NOT_CONNECTED = "Not connected"
    const val BLUETOOTH_OFF = "Bluetooth off"
    const val NO_PERMISSION = "Needs permission"
    const val NO_RING = "No ring yet"
    const val RELEASED = "Released"

    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

    /**
     * The state from what the controller and the shell publish. Order: connected, connecting, then released (v0.12,
     * the user's own choice, said before any gate), then the shell's gate (Bluetooth off, permission), then no ring
     * stored, else not connected. [gateBluetoothOff] and [gatePermission] come from the shell's ConnectionGate kind.
     */
    fun kind(
        connected: Boolean, connecting: Boolean, gateBluetoothOff: Boolean, gatePermission: Boolean, hasRing: Boolean,
        released: Boolean = false,
    ): ConnKind = when {
        connected -> ConnKind.CONNECTED
        connecting -> ConnKind.CONNECTING
        released && hasRing -> ConnKind.RELEASED
        gateBluetoothOff -> ConnKind.BLUETOOTH_OFF
        gatePermission -> ConnKind.NO_PERMISSION
        !hasRing -> ConnKind.NO_RING
        else -> ConnKind.NOT_CONNECTED
    }

    fun words(kind: ConnKind): String = when (kind) {
        ConnKind.CONNECTED -> CONNECTED
        ConnKind.CONNECTING -> CONNECTING
        ConnKind.NOT_CONNECTED -> NOT_CONNECTED
        ConnKind.BLUETOOTH_OFF -> BLUETOOTH_OFF
        ConnKind.NO_PERMISSION -> NO_PERMISSION
        ConnKind.NO_RING -> NO_RING
        ConnKind.RELEASED -> RELEASED
    }

    fun glyph(kind: ConnKind): ConnGlyph = when (kind) {
        ConnKind.CONNECTED -> ConnGlyph.DOT
        ConnKind.CONNECTING -> ConnGlyph.DOTS
        ConnKind.NOT_CONNECTED, ConnKind.BLUETOOTH_OFF, ConnKind.NO_PERMISSION -> ConnGlyph.SLASH
        ConnKind.NO_RING -> ConnGlyph.PLUS
        ConnKind.RELEASED -> ConnGlyph.PAUSE
    }

    /**
     * The whole view. The battery is shown only while connected; [lastSync] gives the "as of" of stored data while not
     * connected (nothing while connected, nothing when there is no ring or no sync yet).
     */
    fun view(
        connected: Boolean,
        connecting: Boolean,
        gateBluetoothOff: Boolean,
        gatePermission: Boolean,
        hasRing: Boolean,
        batteryPercent: Int?,
        charging: Boolean,
        lastSync: LocalDateTime?,
        now: LocalDateTime,
        released: Boolean = false,
    ): ConnectionView {
        val k = kind(connected, connecting, gateBluetoothOff, gatePermission, hasRing, released)
        return ConnectionView(
            kind = k,
            words = words(k),
            battery = batteryPercent.takeIf { k == ConnKind.CONNECTED },
            charging = charging && k == ConnKind.CONNECTED && batteryPercent != null,
            asOf = if (k == ConnKind.CONNECTED || k == ConnKind.NO_RING) null else asOf(lastSync, now),
        )
    }

    /** "as of 13:38" (today), "as of yesterday 13:38", "as of 3 Dec"; null when never synced. */
    fun asOf(last: LocalDateTime?, now: LocalDateTime): String? {
        if (last == null) return null
        val day = last.toLocalDate()
        val today = now.toLocalDate()
        return when {
            !day.isBefore(today) -> "as of ${last.format(CLOCK)}"
            day == today.minusDays(1) -> "as of yesterday ${last.format(CLOCK)}"
            else -> "as of ${day.format(DAY)}"
        }
    }
}
