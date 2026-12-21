package dev.ringlab.app.screens.shell

import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.HealthSection
import dev.ringlab.app.nav.Tab
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

/**
 * v0.13: swipe between tabs. The direction of a swipe is the way the finger travels.
 * v0.14.2: the screen moves with the finger, so the next tab comes in
 * from the right, as the dock is laid out:
 * - [LEFT]: the finger moves from right to left. Forward: the next tab (Home -> Health -> ... -> Rings).
 * - [RIGHT]: the finger moves from left to right. Back: the previous tab, or one level back on a deeper screen.
 */
enum class SwipeDir(val step: Int) {
    LEFT(+1), RIGHT(-1);

    /** The sign of the finger's travel on the x axis (the screen moves the same way). */
    val sign: Float get() = if (this == LEFT) -1f else 1f

    companion object {
        /** The swipe a horizontal travel of [dx] makes; null for none. */
        fun of(dx: Float): SwipeDir? = when {
            dx > 0f -> RIGHT
            dx < 0f -> LEFT
            else -> null
        }
    }
}

/** What a swipe does. */
sealed interface SwipeAction {
    /** Show [next] (a new back stack): another tab, another Health section, or one level back. */
    data class Go(val next: List<Dest>, val kind: SwipeKind) : SwipeAction

    /** Nothing to go to: the screen moves a few dp and springs back. [tick]: with a light haptic tick (at a tab end). */
    data class Shunt(val tick: Boolean) : SwipeAction
}

enum class SwipeKind {
    /** Another main tab, as a dock tap opens it. */
    TAB,

    /** Another Health section (Calendar, Trends, Activation, Tags), as a tap on its segment opens it. */
    SECTION,

    /** One level back on a deeper screen, as the back arrow does. */
    BACK,
}

/** How a decided swipe is shown. */
enum class SwipeMotion {
    /** The old screen leaves in the finger's direction and the new one slides in behind it. */
    SLIDE,

    /** Reduce motion: the new screen shows at once. */
    SWITCH,

    /** The screen moves a few dp and springs back. */
    SHUNT,

    /** Reduce motion at an end: only the haptic tick (or nothing on a deeper screen). */
    STILL,
}

/**
 * The pure navigation decision of a swipe. Nothing here touches Compose, the controller or a ring.
 *
 * - On a tab's main screen: [SwipeDir.LEFT] opens the next tab, [SwipeDir.RIGHT] the previous one. No wrap-around:
 *   a right swipe on Home and a left swipe on Rings only shunt (with a tick).
 * - Every swipe moves one dock tab, so the dock's highlight moves with each swipe (v0.14.2: Health's sections are no
 *   longer stepped through by swiping; their segment taps open them). Arriving at Health shows the section that was
 *   last shown, as a dock tap does.
 * - On a deeper screen (anything pushed on a tab): a right swipe goes one level back; repeated right swipes reach the
 *   tab's main screen. A left swipe does nothing there (a small shunt, no tick).
 */
object TabSwipe {
    fun decide(stack: List<Dest>, dir: SwipeDir, health: HealthSection = HealthSection.CALENDAR): SwipeAction {
        val top = stack.lastOrNull() ?: return SwipeAction.Shunt(tick = false)
        if (isDeeper(stack)) return when (dir) {
            SwipeDir.RIGHT -> SwipeAction.Go(if (stack.size > 1) stack.dropLast(1) else listOf(top.tab.root), SwipeKind.BACK)
            SwipeDir.LEFT -> SwipeAction.Shunt(tick = false)
        }
        val t = top.tab.ordinal + dir.step
        if (t !in Tab.entries.indices) return SwipeAction.Shunt(tick = true)
        return SwipeAction.Go(BackStack.selectTab(stack, Tab.entries[t], health), SwipeKind.TAB)
    }

    /** True when the screen showing is not a tab's main screen. */
    fun isDeeper(stack: List<Dest>): Boolean = stack.size > 1 || stack.lastOrNull()?.isRoot == false

    /** How [action] is shown. Reduce motion (animator scale 0): no movement, the switch is instant. */
    fun motion(action: SwipeAction, reduceMotion: Boolean): SwipeMotion = when (action) {
        is SwipeAction.Go -> if (reduceMotion) SwipeMotion.SWITCH else SwipeMotion.SLIDE
        is SwipeAction.Shunt -> if (reduceMotion) SwipeMotion.STILL else SwipeMotion.SHUNT
    }

    /**
     * A swipe is decided at release and applied after the leave animation. If the stack changed in between
     * (a dock tap, the jump to Home after a connect), the swipe is dropped: what the user did last wins. [decidedOn] and
     * [now] are the encoded stacks (BackStack.encode).
     */
    fun stillCurrent(decidedOn: String, now: String): Boolean = decidedOn == now
}

/** Which way a touch is going, once it is clear. */
enum class SwipeAxis {
    /** Clearly sideways: the touch is a tab swipe. */
    HORIZONTAL,

    /** Anything else (up, down, slanted): the touch is left to the screen (scrolling, taps). */
    OTHER,
}

/**
 * The thresholds of the tab swipe, in dp (and dp per second), so they are the same on every screen density.
 * Only clearly horizontal drags count, so vertical scrolling stays smooth.
 */
object SwipeRules {
    /**
     * A swipe must be at least this many times wider than it is tall when it is claimed: 1 = anything more sideways
     * than up or down (45 degrees). v0.13 used 2 (27 degrees), which lost natural, arced thumb swipes (v0.13.1).
     */
    const val DOMINANCE = 1f

    /** A drag that went this many slops sideways without being clearly horizontal is left alone. */
    const val GIVE_UP_SLOPS = 3f

    /** A release this far from the start changes the screen. */
    const val COMMIT_DP = 96f

    /** ... or at most this share of the screen width on a narrow window. */
    const val COMMIT_SHARE = 0.3f

    /** A fling this fast changes the screen too, when it went at least [FLING_MIN_DP]. */
    const val FLING_DP_PER_S = 600f
    const val FLING_MIN_DP = 32f

    /** How far the screen moves at an end ("a little shunt"). */
    const val SHUNT_DP = 14f

    /**
     * Decides the axis of a touch that travelled [dx], [dy] (px) from its start; null while it is not clear yet.
     * Horizontal: past the touch slop and at least [DOMINANCE] times wider than tall. Other: past the slop
     * vertically, or a slanted drag past [GIVE_UP_SLOPS] slops.
     */
    fun axis(dx: Float, dy: Float, slop: Float): SwipeAxis? {
        val ax = abs(dx)
        val ay = abs(dy)
        return when {
            ax > slop && ax >= DOMINANCE * ay -> SwipeAxis.HORIZONTAL
            ay > slop -> SwipeAxis.OTHER
            ax > GIVE_UP_SLOPS * slop -> SwipeAxis.OTHER
            else -> null
        }
    }

    /** The distance a release needs, for a window [widthDp] wide. */
    fun commitDistance(widthDp: Float): Float =
        if (widthDp > 0f) minOf(COMMIT_DP, widthDp * COMMIT_SHARE) else COMMIT_DP

    /**
     * The swipe a released drag makes, or null (the screen springs back). [dxDp]: the travel; [vxDp]: the speed at
     * release (dp/s). Far enough, or a fling in the same direction; a fling back against the travel cancels.
     */
    fun commit(dxDp: Float, vxDp: Float, widthDp: Float): SwipeDir? {
        val dir = SwipeDir.of(dxDp) ?: return null
        val flingBack = abs(vxDp) >= FLING_DP_PER_S && sign(vxDp) != sign(dxDp)
        if (flingBack) return null
        val far = abs(dxDp) >= commitDistance(widthDp)
        val fling = abs(vxDp) >= FLING_DP_PER_S && abs(dxDp) >= FLING_MIN_DP
        return if (far || fling) dir else null
    }

    /**
     * Where the screen stands during a drag of [dx] (px). Following: 1:1 with the finger. Not following (an end):
     * held back, never more than [shuntPx], so it only hints at the movement.
     */
    fun offset(dx: Float, follows: Boolean, shuntPx: Float): Float =
        if (follows) dx else sign(dx) * shuntPx * (1f - exp(-abs(dx) / (shuntPx * 4f)))

    /** True when a touch that starts at [x] is the app's: not inside the system gesture insets at the edges. */
    fun startsInside(x: Float, width: Float, edgeLeft: Float, edgeRight: Float): Boolean =
        x >= edgeLeft && x <= width - edgeRight
}
