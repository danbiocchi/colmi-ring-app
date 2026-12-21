package dev.ringlab.app.gesture.ui

import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.app.design.ChainLinkState
import dev.ringlab.app.design.ChainNode
import dev.ringlab.app.design.ChainNodeState
import dev.ringlab.app.design.EventRow
import dev.ringlab.app.gesture.Engine
import dev.ringlab.app.gesture.GestureSettings
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.gesture.engine.GestureFaults
import dev.ringlab.app.gesture.engine.GesturePhase
import dev.ringlab.app.gesture.engine.GestureUiState
import dev.ringlab.app.gesture.engine.Resolver
import dev.ringlab.app.gesture.engine.TapModes
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The one answer of the Gestures screen: will a tap do anything right now?
 * NOT_ARMED = the engine runs but the ring's tap mode is off.
 */
enum class GestureChainState(val word: String) {
    OFF("Off"),
    NEEDS_SETUP("Needs setup"),
    WAITING_FOR_RING("Waiting for ring"),
    SETTING_UP("Setting up"),
    ARMED("Armed"),
    NOT_ARMED("Not armed"),
    PAUSED("Paused"),
    UNSUPPORTED_RING("Not supported on this ring"),
}

/** The icon next to the status word; the screen maps it to RlIcons. */
enum class GestureChainIcon { CHECK, PAUSE, ERROR, BLOCK, WAIT, OFF }

/**
 * What the status hero shows. [sentence] says in plain words what a tap does now; [engineLine] is the engine's own
 * status line ([statusLine]) with the tap mode, shown small. [nodes] are Ring, Phone, Action; [links] the two between.
 */
data class GestureChain(
    val state: GestureChainState,
    val icon: GestureChainIcon,
    val word: String,
    val sentence: String,
    val engineLine: String,
    val nodes: List<ChainNode>,
    val links: List<ChainLinkState>,
)

/** Engine state -> the status hero. Pure: no Android, no Compose. Every text follows the engine state, never a guess. */
object GestureChainModel {
    const val NO_RING = "no ring yet"
    const val CANNOT_FIRE = "cannot fire"
    const val WAITING = "waiting"
    const val READY = "ready"

    fun clock(minuteOfDay: Int): String {
        val m = ((minuteOfDay % 1440) + 1440) % 1440
        return "%02d:%02d".format(Locale.ROOT, m / 60, m % 60)
    }

    fun state(ui: GestureUiState, s: GestureSettings): GestureChainState = when (ui.phase) {
        GesturePhase.OFF -> GestureChainState.OFF
        GesturePhase.NEEDS_SETUP -> GestureChainState.NEEDS_SETUP
        GesturePhase.WAIT_LINK -> GestureChainState.WAITING_FOR_RING
        GesturePhase.VERIFY -> GestureChainState.SETTING_UP
        GesturePhase.PAUSED ->
            if (GestureFaults.UNSUPPORTED_RING in ui.faults) GestureChainState.UNSUPPORTED_RING else GestureChainState.PAUSED
        GesturePhase.ARMED -> if (ui.armedMode == TapModes.OFF) GestureChainState.NOT_ARMED else GestureChainState.ARMED
        // A phase this screen does not know: never shown as armed.
        else -> if (s.enabled) GestureChainState.SETTING_UP else GestureChainState.OFF
    }

    /** The requirements that keep the engine in "Needs setup" (the soft ones never block it). */
    fun blocking(ui: GestureUiState): List<Requirement> =
        GestureRequirementText.ORDER.filter { it in ui.unmet && it !in Resolver.SOFT }

    private fun things(n: Int) = if (n == 1) "1 thing" else "$n things"

    /**
     * @param ringLabel the ring's name ("R09"), null when no ring is known.
     * @param tapActionLabel the registry label of the action a tap is bound to, null when none is.
     */
    fun build(ui: GestureUiState, s: GestureSettings, ringLabel: String?, tapActionLabel: String?): GestureChain {
        val state = state(ui, s)
        val ring = ringLabel?.takeIf { it.isNotBlank() }
        val name = ring ?: "the ring"
        val action = tapActionLabel?.takeIf { it.isNotBlank() }
        val actionSub = action ?: "no action set"
        fun ringSub(what: String) = if (ring == null) what else "$ring · $what"
        fun node(label: String, sub: String, st: ChainNodeState) = ChainNode(label, sub, st)
        fun ringNode(sub: String, st: ChainNodeState) = node("Ring", sub, st)
        fun phoneNode(sub: String, st: ChainNodeState) = node("Phone", sub, st)
        fun actionNode(sub: String, st: ChainNodeState) = node("Action", sub, st)
        val charging = if (GestureFaults.CHARGING in ui.faults) " The ring is charging." else ""
        val open = GestureRequirementText.ORDER.count { it in ui.unmet }
        val phoneReady = if (open == 0) READY else "$READY · ${things(open)} to check"

        val icon: GestureChainIcon
        val sentence: String
        val nodes: List<ChainNode>
        val links: List<ChainLinkState>
        when (state) {
            GestureChainState.OFF -> {
                icon = GestureChainIcon.OFF
                sentence = "Gestures are switched off. RingLab does nothing when you tap the ring."
                nodes = listOf(
                    ringNode(ring ?: NO_RING, ChainNodeState.WAITING),
                    phoneNode("gestures off", ChainNodeState.WAITING),
                    actionNode(actionSub, ChainNodeState.WAITING),
                )
                links = listOf(ChainLinkState.DOTTED, ChainLinkState.DOTTED)
            }
            GestureChainState.NEEDS_SETUP -> {
                icon = GestureChainIcon.ERROR
                val missing = blocking(ui)
                sentence = if (missing.isEmpty()) {
                    "Something is missing on this phone. See \"Needed on this phone\" below."
                } else {
                    "${things(missing.size)} missing on this phone: " +
                        missing.joinToString(", ") { GestureRequirementText.short(it) } + ". A tap does nothing until then."
                }
                nodes = listOf(
                    ringNode(ring ?: NO_RING, ChainNodeState.WAITING),
                    phoneNode(if (missing.isEmpty()) "setup missing" else "${things(missing.size)} missing", ChainNodeState.BROKEN),
                    actionNode(CANNOT_FIRE, ChainNodeState.BROKEN),
                )
                links = listOf(ChainLinkState.DASHED, ChainLinkState.DASHED)
            }
            GestureChainState.WAITING_FOR_RING -> {
                icon = GestureChainIcon.WAIT
                sentence = "The ring is not connected. Gestures arm on their own when it is back."
                nodes = listOf(
                    ringNode(ringSub("not connected"), ChainNodeState.BROKEN),
                    phoneNode(phoneReady, ChainNodeState.OK),
                    actionNode(WAITING, ChainNodeState.WAITING),
                )
                links = listOf(ChainLinkState.DASHED, ChainLinkState.DOTTED)
            }
            GestureChainState.SETTING_UP -> {
                val fault = GestureFaults.FAULT_RING in ui.faults
                icon = if (fault) GestureChainIcon.ERROR else GestureChainIcon.WAIT
                sentence = if (fault) {
                    "The ring did not answer. RingLab is trying again; you can also tap Re-arm now under Advanced."
                } else {
                    "Setting up the ring. A tap counts once this is done."
                }
                nodes = listOf(
                    ringNode(ringSub(if (fault) "did not answer" else "setting up"), if (fault) ChainNodeState.BROKEN else ChainNodeState.WAITING),
                    phoneNode(phoneReady, ChainNodeState.OK),
                    actionNode(WAITING, ChainNodeState.WAITING),
                )
                links = listOf(if (fault) ChainLinkState.DASHED else ChainLinkState.DOTTED, ChainLinkState.DOTTED)
            }
            GestureChainState.UNSUPPORTED_RING -> {
                icon = GestureChainIcon.BLOCK
                sentence = "Gestures support only the R09 (RT09CR2) for now. A tap on this ring does nothing in RingLab."
                nodes = listOf(
                    ringNode(ringSub("not supported"), ChainNodeState.BROKEN),
                    phoneNode(READY, ChainNodeState.WAITING),
                    actionNode(CANNOT_FIRE, ChainNodeState.BROKEN),
                )
                links = listOf(ChainLinkState.DASHED, ChainLinkState.DASHED)
            }
            GestureChainState.PAUSED -> {
                icon = GestureChainIcon.PAUSE
                val until = s.quietHours?.let { clock(it.endMinute) }
                sentence = if (until != null) "Quiet hours until $until. Taps are ignored." else "Paused. Taps are ignored."
                nodes = listOf(
                    ringNode(ringSub("connected"), ChainNodeState.OK),
                    phoneNode(if (until != null) "quiet hours to $until" else "paused", ChainNodeState.WAITING),
                    actionNode(WAITING, ChainNodeState.WAITING),
                )
                links = listOf(ChainLinkState.SOLID, ChainLinkState.DOTTED)
            }
            GestureChainState.NOT_ARMED -> {
                icon = GestureChainIcon.ERROR
                sentence = if (s.engine == Engine.RING_ONLY) {
                    "Ring only cannot do this action. Pick another action, or the App engine under Advanced."
                } else {
                    "The ring's tap mode is off, so a tap does nothing. Tap Re-arm now under Advanced."
                }
                nodes = listOf(
                    ringNode(ringSub("taps off"), ChainNodeState.BROKEN),
                    phoneNode(phoneReady, ChainNodeState.OK),
                    actionNode(CANNOT_FIRE, ChainNodeState.BROKEN),
                )
                links = listOf(ChainLinkState.DASHED, ChainLinkState.DASHED)
            }
            GestureChainState.ARMED -> {
                icon = GestureChainIcon.CHECK
                val native = ui.armedMode == TapModes.HID_NEXT || ui.armedMode == TapModes.HID_PLAY_PAUSE
                sentence = when {
                    ui.armedMode == TapModes.HID_VOLUME_DOWN ->
                        "A tap on $name presses the camera shutter: the ring sends Volume Down itself."
                    native && action != null -> "A tap on $name does: $action. The ring sends the key itself."
                    native -> "A tap on $name sends a media key. The ring sends the key itself."
                    action != null -> "A tap on $name does: $action."
                    else -> "A tap on $name reaches the phone, but no action is set."
                } + charging
                val actionOk = action != null || ui.armedMode == TapModes.HID_VOLUME_DOWN || native
                nodes = listOf(
                    ringNode(ringSub("taps on"), ChainNodeState.OK),
                    phoneNode(phoneReady, ChainNodeState.OK),
                    actionNode(
                        if (ui.armedMode == TapModes.HID_VOLUME_DOWN) "camera shutter" else actionSub,
                        if (actionOk) ChainNodeState.OK else ChainNodeState.BROKEN,
                    ),
                )
                links = listOf(ChainLinkState.SOLID, if (actionOk) ChainLinkState.SOLID else ChainLinkState.DASHED)
            }
        }
        return GestureChain(state, icon, state.word, sentence, statusLine(ui, s), nodes, links)
    }
}

/** The words of the checklist "Needed on this phone". Pure. */
object GestureRequirementText {
    /** The order of the checklist. SCREEN_ON_UNLOCKED is a condition of the moment, never a setup step. */
    val ORDER: List<Requirement> = listOf(
        Requirement.BLUETOOTH,
        Requirement.NOTIFICATIONS,
        Requirement.BATTERY_UNRESTRICTED,
        Requirement.SERVICE,
        Requirement.ACCESSIBILITY,
        Requirement.BOND_HID,
        Requirement.CAMERA_PERMISSION,
    )

    fun title(r: Requirement): String = when (r) {
        Requirement.BLUETOOTH -> "Bluetooth permission"
        Requirement.NOTIFICATIONS -> "Notifications"
        Requirement.BATTERY_UNRESTRICTED -> "Keep connected in background"
        Requirement.SERVICE -> "Background connection"
        Requirement.ACCESSIBILITY -> "Accessibility: RingLab gestures"
        Requirement.BOND_HID -> "Pair ring as input device"
        Requirement.CAMERA_PERMISSION -> "Camera permission"
        Requirement.SCREEN_ON_UNLOCKED -> "Screen on"
    }

    /** The name inside a sentence ("2 things missing on this phone: Bluetooth permission, background connection"). */
    fun short(r: Requirement): String = when (r) {
        Requirement.BLUETOOTH -> "Bluetooth permission"
        Requirement.NOTIFICATIONS -> "notifications"
        Requirement.BATTERY_UNRESTRICTED -> "battery unrestricted"
        Requirement.SERVICE -> "background connection"
        Requirement.ACCESSIBILITY -> "Accessibility service"
        Requirement.BOND_HID -> "pairing as input device"
        Requirement.CAMERA_PERMISSION -> "camera permission"
        Requirement.SCREEN_ON_UNLOCKED -> "screen on"
    }

    fun detail(r: Requirement): String = when (r) {
        Requirement.BLUETOOTH -> "Needed to talk to the ring."
        Requirement.NOTIFICATIONS -> "Shows that gestures are on and lets you pause them."
        Requirement.BATTERY_UNRESTRICTED -> "Lets the ring connection survive battery saving."
        Requirement.SERVICE -> "Starts when gestures are on and Bluetooth is allowed."
        Requirement.ACCESSIBILITY ->
            "Needed for swipes and to know which app is in front. If Android says the setting is restricted " +
                "(Android 13+, app not from a store): App info › ⋮ › Allow restricted settings, then try again."
        Requirement.BOND_HID -> "One-time pairing so the ring can be a camera shutter."
        Requirement.CAMERA_PERMISSION -> "For the RingLab camera."
        Requirement.SCREEN_ON_UNLOCKED -> ""
    }

    /** The button that removes the obstacle; null = nothing to press (the background connection starts by itself). */
    fun action(r: Requirement): String? = when (r) {
        Requirement.BLUETOOTH, Requirement.NOTIFICATIONS, Requirement.BATTERY_UNRESTRICTED, Requirement.CAMERA_PERMISSION -> "Fix"
        Requirement.ACCESSIBILITY -> "Turn on"
        Requirement.BOND_HID -> "Pair once"
        Requirement.SERVICE, Requirement.SCREEN_ON_UNLOCKED -> null
    }

    /** True = the accent button (the engine cannot run without it); false = outlined (it works without, less well). */
    fun primary(r: Requirement): Boolean = r !in Resolver.SOFT

    /** The checklist rows: the missing ones first (in [ORDER]), then the met ones of [relevant]. */
    fun rows(unmet: Set<Requirement>, relevant: Set<Requirement>): List<Pair<Requirement, Boolean>> =
        ORDER.filter { it in unmet }.map { it to false } + ORDER.filter { it in relevant && it !in unmet }.map { it to true }
}

/** The stored gesture events as the rows of "Recent taps". Pure. */
object GestureEventText {
    const val EMPTY = "No tap stored yet. Knock the ring firmly once while gestures are armed."

    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val DAY_TIME = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)

    private val SKIP_WORDS = mapOf(
        "quiet" to "quiet hours",
        "walking" to "walking",
        "screen_off" to "screen off",
        "unbound" to "no action set",
        "rate_limit" to "too soon after the last one",
        "locked" to "phone locked",
        "hid_absent" to "ring input device missing",
        "shake_off" to "shake is off",
        "a11y_off" to "Accessibility off",
    )

    private fun plain(code: String) = code.replace('_', ' ')

    /** Local time of a stored UTC text: "09:02" today, "Thu 23:14" on another day; the raw tail when unreadable. */
    fun time(tUtc: String, zone: ZoneId, now: LocalDateTime): String = try {
        val local = LocalDateTime.parse(tUtc.removeSuffix("Z")).atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime()
        (if (local.toLocalDate() == now.toLocalDate()) TIME else DAY_TIME).format(local)
    } catch (_: Exception) {
        tUtc.takeLast(12)
    }

    /** One tap or shake in words; null for rows that are not a tap or a shake (system notes stay in the full log). */
    fun text(row: GestureEventRow, label: (String) -> String?): Pair<String, Boolean>? {
        val what = when {
            row.kind == "shake" -> "shake"
            row.kind == "tap" && row.gesture == "double" -> "double tap"
            row.kind == "tap" -> "tap"
            else -> return null
        }
        val action = row.actionId?.let { label(it) ?: it }
        val result = row.result
        return when {
            result == "ok" -> "$what → ${action ?: "action"}" to false
            result == "skipped:ring_only" -> "$what · the ring sent the key itself" to true
            result.startsWith("skipped:") -> {
                val why = result.removePrefix("skipped:")
                "$what ignored · ${SKIP_WORDS[why] ?: plain(why)}" to true
            }
            result.startsWith("failed:") ->
                "$what → ${action ?: "action"} · failed: ${plain(result.removePrefix("failed:"))}" to false
            else -> "$what · ${plain(result)}" to true
        }
    }

    /** The newest [limit] taps and shakes, newest first (the order the store returns). */
    fun rows(
        events: List<GestureEventRow>,
        zone: ZoneId,
        now: LocalDateTime,
        limit: Int = 6,
        label: (String) -> String?,
    ): List<EventRow> = events.asSequence()
        .mapNotNull { row -> text(row, label)?.let { (text, quiet) -> EventRow(time(row.tUtc, zone, now), text, quiet) } }
        .take(limit)
        .toList()
}
