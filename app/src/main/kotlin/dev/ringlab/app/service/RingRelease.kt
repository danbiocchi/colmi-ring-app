package dev.ringlab.app.service

import android.content.Context
import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.sensors.RingActivities
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * v0.12 "Release ring". The PC firmware tools need the ring's one Bluetooth
 * connection. "Disconnect" kept the app away only until Android restarted the process; "Release ring" ends the
 * connection the same way and stores a released flag for that ring, so it stays released (across process death and
 * reboot) until the user taps Connect.
 *
 * The flag is per ring: a set of addresses in the app's SharedPreferences file (the file that holds the remembered
 * ring). Every automatic path to a ring only ever opens the remembered ring, so "the remembered ring is released"
 * blocks all of them. Picking another ring is not blocked by an old ring's flag.
 *
 * Releasing sends nothing new: it ends what runs exactly as Disconnect always did ([endRingConnection]: the stop
 * packets, then the link closes). It does not switch Bluetooth off and cannot stop the ring advertising, so another
 * phone or app can still connect to it.
 *
 * Pure apart from [SharedPrefsReleaseFlags]; the JVM tests pin every gate.
 */
object RingRelease {
    /** The SharedPreferences file of the remembered ring (RingController's PREFS) and the key of the flag. */
    const val PREFS = "ringlab"
    const val PREF_RELEASED = "released_rings"

    /** RingController's key of the remembered ring's address (read at boot, where no controller runs). */
    const val PREF_LAST_ADDRESS = "last_ring_address"

    /** Addresses are compared without case (Android reports them upper case; a typed one may not be). */
    fun key(address: String): String = address.trim().uppercase(Locale.ROOT)

    /** Is the ring at [address] released? Null (no ring) is never released. */
    fun isReleased(released: Set<String>, address: String?): Boolean = address != null && key(address) in released

    /**
     * Release: the ring that is connected or being connected, and the remembered ring (they differ only while a newly
     * picked ring is being connected; the automatic paths only open the remembered one).
     */
    fun release(released: Set<String>, vararg addresses: String?): Set<String> =
        released + addresses.filterNotNull().filter { it.isNotBlank() }.map(::key)

    /** Connect (Home, Ring details, Rings, Live) or a ring picked in Pick ring: that ring is no longer released. */
    fun clearedByUser(released: Set<String>, address: String?): Set<String> =
        if (address == null) released else released - key(address)

    /**
     * A ring was remembered after a successful connect. The other rings are no longer the remembered one (forgotten for
     * the automatic paths), so their flags are dropped: an old flag never blocks the new ring and never comes back.
     */
    fun remembered(released: Set<String>, address: String): Set<String> = released.filter { it == key(address) }.toSet()

    // ---------------------------------------------------------------- the gates

    /**
     * Every path that would reach the ring by itself asks this: app open (autoConnect), the reconnect rounds, the
     * keep-connected reconnect loop, the service start, Bluetooth coming back on, the screen-on retry, the sync timers and
     * alarms, a push-driven fetch, the foreground sync. [userDisconnected] is the in-memory Cancel / Pick another ring.
     */
    fun mayReachByItself(released: Boolean, userDisconnected: Boolean): Boolean = !released && !userDisconnected

    /** The last gate, in openRing itself: a released ring is never opened. Connect clears the flag before it connects. */
    fun mayOpen(released: Boolean): Boolean = !released

    /** The keep-connected service (gestures or "stay connected") is wanted only while the remembered ring is not released. */
    fun serviceWanted(gesturesEnabled: Boolean, stayConnected: Boolean, released: Boolean): Boolean =
        ServicePolicy.keepConnected(gesturesEnabled, stayConnected) && !released

    /** BOOT_COMPLETED / package replaced: start the service only when it is wanted and the remembered ring is not released. */
    fun startAtBoot(gesturesEnabled: Boolean, stayConnected: Boolean, released: Boolean): Boolean =
        serviceWanted(gesturesEnabled, stayConnected, released)

    /**
     * The Release button is offered whenever a ring is known and not released: connected, connecting, waiting in the
     * background, and also idle (when the PC tool already holds the ring, the phone shows "Could not find";
     * releasing then must not need a connect first). Releasing with no link only stores the flag, stops the service and
     * cancels the alarms.
     */
    fun offerRelease(released: Boolean, ringKnown: Boolean, connected: Boolean, connecting: Boolean): Boolean =
        !released && (ringKnown || connected || connecting)

    /**
     * The remembered ring is bonded (paired as an input device for gestures). Android's HID host then
     * connects to it by itself whenever it advertises; releasing cannot stop that. [unmet]: the gesture requirements
     * not met now (AndroidPhoneState), where BOND_HID means "not bonded".
     */
    fun pairedAsInput(unmet: Set<Requirement>): Boolean = Requirement.BOND_HID !in unmet

    /** The note on Gestures and Settings when the background connection is wanted but the ring is released. */
    fun serviceNote(wanted: Boolean, released: Boolean): String = if (wanted && released) ReleaseTexts.SERVICE_OFF else ""

    /** A manual action that needs the ring (Sync, Live, a spot check, the raw stream): the short reason it is off, or null. */
    fun blockedReason(released: Boolean): String? = if (released) ReleaseTexts.ACTIONS_OFF else null
}

/** The words of the released state. Plain and short; the honest limits stay behind "Why?". */
object ReleaseTexts {
    const val RELEASE = "Release ring"
    const val CONNECT = "Connect"
    const val RELEASED = "Released"
    const val RELEASED_LINE = "The app will not connect until you tap Connect."

    /** Behind "Why?": what releasing cannot do. */
    const val LIMITS =
        "Releasing ends this app's connection and keeps it ended, also after a restart. It does not switch Bluetooth " +
            "off. It cannot stop the ring advertising. Another phone or app can still connect to it."

    /** Added to [LIMITS] when the ring is paired as an input device (gestures' "Pair once"). */
    const val PAIRED =
        "It is paired as an input device, so the phone itself still connects to it. Unpair it in Bluetooth settings to free it."

    /** What releasing cannot do, for this ring. */
    fun limits(pairedAsInput: Boolean): String = if (pairedAsInput) "$LIMITS $PAIRED" else LIMITS

    /** Why the background connection (gestures, stay connected) is off while released. */
    const val SERVICE_OFF = "Ring released. The background connection starts again when you tap Connect."

    /** Said on release when a test workout may still run on the ring (the ring keeps it). */
    const val WORKOUT_RUNS = "A test workout still runs on the ring. Connect, then tap \"Stop and save\" to end it."

    /** The status words after a release; [workoutRuns]: a test workout may still run on the ring. */
    fun status(workoutRuns: Boolean): String = if (workoutRuns) "$STATUS $WORKOUT_RUNS" else STATUS

    /** The label of the "Why?" toggle next to the released line. */
    const val LIMITS_LABEL = "What it does not do"

    /** The same toggle under Ring details' Release button, short (the screen keeps its word ceiling). */
    const val LIMITS_SHORT_LABEL = "Limits"

    /** The reason under actions that need the ring. */
    const val ACTIONS_OFF = "Ring released. Tap Connect to use it."

    /** The status lines after a release. */
    const val STATUS = "Ring released."

    /** Read out for the greyed sync button. */
    const val SYNC_OFF = "Sync now: ring released"

    /** Read out for the pause badge. */
    const val PICTURE = "Ring released: the app does not connect to it"
}

/**
 * What Disconnect and Release ring do: whatever runs gets its stop / off packet (live heart rate, the raw stream, a
 * measurement), then the link closes (close() waits ~300 ms after the last stop packet).
 *
 * A sync (or a data fetch, a settings read, a probe) runs inside [RingActivities.exclusive], which holds
 * the activities' lock until it ends; stopAll would wait for it, a minute or more for a full sync. Everything else was
 * stopped before that block started and these blocks only read, so no stop packet is due while one runs
 * ([RingActivities.cuttableRuns]): the link is closed at once instead. The block then ends as on a lost link: a sync's
 * run is finished with an "aborted" note, what was fetched is kept, and the pending pushes are written (onGone).
 * Closing sends nothing. Short writes (gesture tap mode, settings, the workout's start / stop, pairing) are waited
 * for, as before. The watch lasts until the link is closed, so a read that gets the lock just after stopAll is cut too.
 */
suspend fun endRingConnection(activities: RingActivities, c: RingConnection, reason: String) = coroutineScope {
    val cut = launch {
        activities.cuttableRuns.first { it }
        c.close()
    }
    try {
        activities.stopAll(reason)
        c.close()
    } finally {
        cut.cancel()
    }
}

/** Where the released flags live: SharedPreferences in the app ([SharedPrefsReleaseFlags]), a map in the JVM tests. */
interface ReleaseFlagStore {
    fun load(): Set<String>
    fun save(released: Set<String>)

    /** The remembered ring's address (RingController's saved ring), or null. */
    fun rememberedAddress(): String?

    /** v0.13: this install's never-connect list (RingChoice.PREF_NEVER in the same file); empty by default. */
    fun neverConnect(): Set<String> = emptySet()

    /** v0.13: the stored hold after a failed pick (RingChoice.PREF_PICK_HOLD in the same file), or null. */
    fun pickHold(): String? = null
}

/**
 * The released flags of this process: read once from [store], written back on every change, so they survive process
 * death and reboot. [onChange] lets the controller mirror them into Compose state.
 */
class ReleasedRings(private val store: ReleaseFlagStore, private val onChange: (Set<String>) -> Unit = {}) {
    var flags: Set<String> = store.load()
        private set

    fun isReleased(address: String?): Boolean = RingRelease.isReleased(flags, address)

    /**
     * Is the remembered ring released? (The boot receiver asks this; no controller runs there.) v0.13: a remembered
     * ring on this phone's never list counts as released, so the boot start is skipped for it too.
     */
    val rememberedReleased: Boolean
        get() = store.rememberedAddress().let {
            isReleased(it) || RingChoice.isNever(RingChoice.normalise(store.neverConnect()), it) ||
                // Held after a failed pick: the service is not wanted, so the boot start is skipped too.
                RingChoice.isHeld(store.pickHold(), it)
        }

    /** Store [next] when it differs. True when something changed. */
    fun update(next: Set<String>): Boolean {
        if (next == flags) return false
        flags = next
        store.save(next)
        onChange(next)
        return true
    }
}

/**
 * The released flags in the remembered ring's SharedPreferences file.
 *
 * Written with commit() (it returns once the file is on disk), on one background thread, so the main
 * thread never waits for the disk and the writes keep their order. The in-memory [ReleasedRings.flags] change at once,
 * so the gates never wait for the write.
 */
class SharedPrefsReleaseFlags(context: Context, private val writer: Executor = WRITER) : ReleaseFlagStore {
    private val prefs = context.getSharedPreferences(RingRelease.PREFS, Context.MODE_PRIVATE)

    override fun load(): Set<String> = prefs.getStringSet(RingRelease.PREF_RELEASED, null)?.toSet() ?: emptySet()

    override fun save(released: Set<String>) {
        val copy = HashSet(released)
        writer.execute {
            prefs.edit().apply {
                if (copy.isEmpty()) remove(RingRelease.PREF_RELEASED) else putStringSet(RingRelease.PREF_RELEASED, copy)
            }.commit()
        }
    }

    private companion object {
        /** One thread for every write of the flag: in order, never on the main thread. */
        val WRITER: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "ringlab-release-flag").apply { isDaemon = true } }
    }

    override fun rememberedAddress(): String? = prefs.getString(RingRelease.PREF_LAST_ADDRESS, null)

    override fun neverConnect(): Set<String> = RingChoice.normalise(prefs.getStringSet(RingChoice.PREF_NEVER, null))

    override fun pickHold(): String? = prefs.getString(RingChoice.PREF_PICK_HOLD, null)
}
