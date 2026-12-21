package dev.ringlab.app.screens.shell

import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.HealthSection
import dev.ringlab.app.nav.Tab

/**
 * The back stack of the app shell, as pure functions over a list of [Dest].
 * The first entry is always a tab root; the last entry is the screen that shows. Nothing here touches Compose,
 * the controller or a ring.
 */
object BackStack {
    /** Where the app opens: Home when a ring is remembered, else the Rings tab (as the 0.6 app opened on its scan screen). */
    fun start(ringKnown: Boolean): List<Dest> = listOf(if (ringKnown) Dest.Home else Dest.Rings)

    /**
     * Opens [dest]. A tab root replaces the whole stack (a tab switch). A screen that is already in the stack is
     * returned to (no loops); anything else is pushed on top.
     */
    fun go(stack: List<Dest>, dest: Dest): List<Dest> = when {
        stack.isEmpty() || dest.isRoot -> listOf(dest)
        stack.last() == dest -> stack
        dest in stack -> stack.subList(0, stack.indexOf(dest) + 1).toList()
        else -> stack + dest
    }

    /**
     * A tap on a bottom tab: that tab's root, alone. The Health tab keeps the chip that is showing, and comes back
     * on the chip that was last shown ([health]) after another tab was visited.
     */
    fun selectTab(stack: List<Dest>, tab: Tab, health: HealthSection = HealthSection.CALENDAR): List<Dest> {
        val only = stack.singleOrNull()
        return when {
            only != null && only.tab == tab && only.isRoot -> stack
            tab == Tab.HEALTH -> listOf(Dest.Health(health))
            else -> listOf(tab.root)
        }
    }

    /** The Health chip to come back to: the one of [dest] when it is a Health chip, else [last]. */
    fun healthSection(dest: Dest, last: HealthSection): HealthSection = if (dest is Dest.Health) dest.section else last

    /**
     * The system back gesture and the back arrow: the screen below; from a tab root other than Home, Home;
     * from Home null (the app is left).
     */
    fun back(stack: List<Dest>): List<Dest>? = when {
        stack.size > 1 -> stack.dropLast(1)
        stack.lastOrNull() != Dest.Home -> listOf(Dest.Home)
        else -> null
    }

    /** True when [back] stays inside the app. */
    fun handlesBack(stack: List<Dest>): Boolean = back(stack) != null

    /** The saved form: one route per line. */
    fun encode(stack: List<Dest>): String = stack.joinToString("\n") { it.route() }

    /**
     * Restores [saved]. A line that is not a route is dropped; a stack that does not start on a tab root gets the
     * root of its first screen's tab below it; nothing usable gives [fallback].
     */
    fun decode(saved: String?, fallback: List<Dest>): List<Dest> {
        val parsed = saved.orEmpty().split('\n').mapNotNull { Dest.parse(it) }
        if (parsed.isEmpty()) return fallback
        val rooted = if (parsed.first().isRoot) parsed else listOf(parsed.first().tab.root) + parsed
        // A root further up would have replaced the stack when it was opened: keep what follows the last one.
        val lastRoot = rooted.indexOfLast { it.isRoot }
        return rooted.subList(lastRoot, rooted.size).distinct()
    }

    /**
     * The key under which a screen's own saved state (scroll position, picked day) is kept: one per route, so each
     * Health chip keeps its own scroll position and its own picked day.
     */
    fun stateKey(dest: Dest): String = dest.route()
}

/** What the shell does when the showing screen changes (the kept behaviours of the 0.6 `App()`). */
enum class ShellEffect {
    /** Home was left: its note goes. */
    CLEAR_HOME_NOTE,

    /** The ring screens were left: their status line goes. */
    CLEAR_RING_STATUS,

    /** Data and history was left: its status line goes. */
    CLEAR_DATA_STATUS,

    /** Raw signal was left: the controller stops the raw stream and a measurement (`c.leaveSensors()`). */
    LEAVE_RAW_SIGNAL,

    /** Home was entered: its stored-data lines are read again. */
    REFRESH_HOME,
}

object ShellRules {
    /** The screens that show `c.ringStatus`. The line stays while the user moves between them. */
    val RING_SCREENS: Set<Dest> = setOf(Dest.Rings, Dest.RingDetail, Dest.PickRing, Dest.Developer)

    /** A status line belongs to the screen that produced it: it is cleared on the way out. */
    fun effects(from: Dest?, to: Dest): Set<ShellEffect> {
        if (from == to) return emptySet()
        val out = LinkedHashSet<ShellEffect>()
        if (from == Dest.Home) out += ShellEffect.CLEAR_HOME_NOTE
        if (from in RING_SCREENS && to !in RING_SCREENS) out += ShellEffect.CLEAR_RING_STATUS
        if (from == Dest.Data) out += ShellEffect.CLEAR_DATA_STATUS
        if (from == Dest.RawSignal) out += ShellEffect.LEAVE_RAW_SIGNAL
        if (to == Dest.Home) out += ShellEffect.REFRESH_HOME
        return out
    }

    /** What stands in the way of Bluetooth: the permission first; Bluetooth off only while no ring link is up or being made. */
    fun gateKind(granted: Boolean, bluetoothOn: Boolean, connected: Boolean, connecting: Boolean): ConnectionGate.Kind? = when {
        !granted -> ConnectionGate.Kind.PERMISSION
        !bluetoothOn && !connected && !connecting -> ConnectionGate.Kind.BLUETOOTH_OFF
        else -> null
    }

    /** The bottom bar stands on the five tab roots only; a pushed screen has its back arrow. */
    fun showsBottomBar(top: Dest): Boolean = top.isRoot

    /** The result line of a user action ("Tag saved…") belongs to the screen it was made on: it goes when the screen changes. */
    fun clearsHealthNote(from: Dest?, to: Dest): Boolean = from != to

    /** The first run is shown only when no ring is remembered and it was never finished. */
    fun showOnboarding(ringKnown: Boolean, onboardingDone: Boolean): Boolean = !ringKnown && !onboardingDone

    /** The screen stays on while a sync, live heart rate, the raw stream or a measurement runs. */
    fun keepScreenOn(syncing: Boolean, liveRunning: Boolean, rawRunning: Boolean, measuring: Boolean): Boolean =
        syncing || liveRunning || rawRunning || measuring

    /** A new request to show Home (a ring was just connected). [seen] is the count already acted on. */
    fun homeRequested(requests: Int, seen: Int): Boolean = requests > seen

    const val BLUETOOTH_SETTINGS_FAILED = "Could not open the Bluetooth settings."
}
