package dev.ringlab.app.gesture.engine

import dev.ringlab.app.gesture.ActionRegistry
import dev.ringlab.app.gesture.Engine
import dev.ringlab.app.gesture.GestureAction
import dev.ringlab.app.gesture.GestureBinding
import dev.ringlab.app.gesture.GestureKind
import dev.ringlab.app.gesture.GestureSettings
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.gesture.RingTransport

/**
 * Tap modes of `3b 02 01 <mode> 00`.
 *
 * [ALLOWED] is exactly the allow-list of the protocol layer: 00, 01, 05, 06,
 * 07, 0A. The swipe modes 02 / 04 and the stubs 03 / 08 / 09 are never
 * written; the engine refuses them before they reach the ring adapter, and
 * the adapter's Protocol builder refuses them again.
 */
object TapModes {
    const val OFF = 0
    const val HID_NEXT = 1
    const val HID_VOLUME_DOWN = 5
    const val HID_PLAY_PAUSE = 6
    const val APP_7 = 7
    const val APP_10 = 10

    val ALLOWED: Set<Int> = setOf(OFF, HID_NEXT, HID_VOLUME_DOWN, HID_PLAY_PAUSE, APP_7, APP_10)
    val APP_EVENT_MODES: Set<Int> = setOf(APP_7, APP_10)

    fun appEventMode(wanted: Int): Int = if (wanted in APP_EVENT_MODES) wanted else APP_10

    /** "app10", "app7", "hid5", "off": the transport column of gesture_events. */
    fun label(mode: Int?): String? = when (mode) {
        null -> null
        OFF -> "off"
        APP_7, APP_10 -> "app$mode"
        else -> "hid$mode"
    }
}

/** Stable action ids (stored in the settings; never rename one). */
object ActionIds {
    const val MEDIA_NEXT = "media.next"
    const val MEDIA_PREVIOUS = "media.previous"
    const val MEDIA_PLAY_PAUSE = "media.play_pause"
    const val FEED_NEXT = "feed.next"
    const val FEED_PREVIOUS = "feed.previous"
    const val PAGE_NEXT = "page.next"
    const val CAMERA_RINGLAB = "camera.ringlab"
    const val CAMERA_PHONE = "camera.phone"
}

/**
 * Optional side interface for an action: requirements that make it work
 * better but are not needed for it to run (a chip and a checklist item, never
 * a blocker). Example: camera.ringlab can open its camera from the background
 * only with the accessibility service.
 */
interface RecommendsRequirements {
    val recommended: Set<Requirement>
}

/** What the ring must be set to now, and why. */
data class TransportDecision(
    /** Tap mode to write (0 = off). */
    val mode: Int,
    val transport: RingTransport?,
    /** The bound action wants HID but no ring input device is present: stays in app mode. */
    val hidAbsent: Boolean = false,
    /** RING_ONLY with an action the ring cannot do natively. */
    val unsupported: Boolean = false,
)

/**
 * `(gesture, foregroundPkg) -> binding -> action`, and the tap mode the ring
 * needs. Pure.
 */
class Resolver(private val registry: ActionRegistry) {
    companion object {
        /** Ring-native (RING_ONLY) modes: the ring itself sends the HID key; our app does nothing. */
        val RING_ONLY_MODES: Map<String, Int> = mapOf(
            ActionIds.MEDIA_NEXT to TapModes.HID_NEXT,
            ActionIds.MEDIA_PLAY_PAUSE to TapModes.HID_PLAY_PAUSE,
            ActionIds.CAMERA_PHONE to TapModes.HID_VOLUME_DOWN,
        )

        /** Checklist items that never block the engine; they are shown, and their absence is a fault chip. */
        val SOFT: Set<Requirement> =
            setOf(Requirement.NOTIFICATIONS, Requirement.BATTERY_UNRESTRICTED, Requirement.SCREEN_ON_UNLOCKED)

        fun ringOnlyMode(actionId: String?): Int? = actionId?.let { RING_ONLY_MODES[it] }
    }

    /** Per-app bindings first (packages contains [pkg]), then the default binding (packages null). */
    fun binding(s: GestureSettings, gesture: GestureKind, pkg: String?): GestureBinding? {
        val candidates = s.bindings.filter { it.gesture == gesture }
        if (pkg != null) candidates.firstOrNull { it.packages?.contains(pkg) == true }?.let { return it }
        return candidates.firstOrNull { it.packages == null }
    }

    fun action(s: GestureSettings, gesture: GestureKind, pkg: String?): GestureAction? =
        binding(s, gesture, pkg)?.let { registry.byId(it.actionId) }

    /** True when a DOUBLE_TAP binding applies in [pkg]: single taps must then wait for the double window. */
    fun doubleBound(s: GestureSettings, pkg: String?): Boolean = binding(s, GestureKind.DOUBLE_TAP, pkg) != null

    /**
     * The tap mode for [pkg] in front. APP engine: the app-event mode (10 or 7),
     * or the HID mode the bound tap action asks for (camera.phone in a camera
     * app: 5), but only while the ring's input device is present ([hidPresent]);
     * without it the ring would send HID reports into the void. RING_ONLY: the
     * native mode of the default tap binding (1 / 6 / 5), or 0 when the bound
     * action has none.
     */
    fun transport(s: GestureSettings, pkg: String?, hidPresent: Boolean): TransportDecision {
        val appMode = TapModes.appEventMode(s.appEventMode)
        if (s.engine == Engine.RING_ONLY) {
            val id = binding(s, GestureKind.TAP, null)?.actionId
            val m = ringOnlyMode(id) ?: return TransportDecision(TapModes.OFF, null, unsupported = true)
            return TransportDecision(m, RingTransport.Hid(m))
        }
        val action = action(s, GestureKind.TAP, pkg)
        var t: RingTransport = action?.transport(pkg, appMode) ?: RingTransport.AppEvents(appMode)
        if (action?.id == ActionIds.CAMERA_PHONE && s.cameraPhoneAlwaysHid) t = RingTransport.Hid(TapModes.HID_VOLUME_DOWN)
        return when (t) {
            is RingTransport.AppEvents -> TransportDecision(TapModes.appEventMode(t.mode), RingTransport.AppEvents(TapModes.appEventMode(t.mode)))
            is RingTransport.Hid ->
                if (t.mode !in TapModes.ALLOWED || t.mode in TapModes.APP_EVENT_MODES || t.mode == TapModes.OFF) {
                    TransportDecision(appMode, RingTransport.AppEvents(appMode))
                } else if (hidPresent) {
                    TransportDecision(t.mode, t)
                } else {
                    TransportDecision(appMode, RingTransport.AppEvents(appMode), hidAbsent = true)
                }
        }
    }

    /** Every action any binding of [s] can run. */
    fun boundActions(s: GestureSettings): List<GestureAction> {
        val ids = buildList {
            s.bindings.forEach { b -> if (b.gesture != GestureKind.SHAKE || s.shakeEnabled) add(b.actionId) }
        }.distinct()
        return ids.mapNotNull { registry.byId(it) }
    }

    /**
     * Requirements without which the engine cannot do anything useful: it stays
     * in NEEDS_SETUP until they are met. Bluetooth always; the background
     * service for the APP engine (our app performs the action); a bond for
     * RING_ONLY; plus each bound action's own hard requirements.
     */
    fun hardRequirements(s: GestureSettings): Set<Requirement> {
        val out = mutableSetOf(Requirement.BLUETOOTH)
        if (s.engine == Engine.RING_ONLY) {
            out += Requirement.BOND_HID
            return out
        }
        out += Requirement.SERVICE
        boundActions(s).forEach { out += it.requirements }
        out -= SOFT
        return out
    }

    /** Everything the checklist may show for [s]: the hard ones plus the recommended and soft ones. */
    fun relevantRequirements(s: GestureSettings): Set<Requirement> {
        val out = hardRequirements(s).toMutableSet()
        out += Requirement.NOTIFICATIONS
        out += Requirement.BATTERY_UNRESTRICTED
        if (s.engine == Engine.APP) {
            boundActions(s).forEach { a ->
                out += a.requirements
                if (a is RecommendsRequirements) out += a.recommended
            }
        }
        out -= Requirement.SCREEN_ON_UNLOCKED // a condition of the moment, not a setup step
        return out
    }
}
