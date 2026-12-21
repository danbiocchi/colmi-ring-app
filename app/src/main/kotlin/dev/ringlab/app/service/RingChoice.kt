package dev.ringlab.app.service

import android.content.Context
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * v0.13: which ring the app may open, and the name it shows. Three user-facing fixes:
 *
 * - **A1, no silent fallback after a failed pick.** When a ring picked in Pick ring does not connect (GATT 147 / 133:
 *   too far), the app says "Could not connect to <name>" with the reason and stays disconnected. The old remembered
 *   ring stays remembered but is HELD: no automatic path (app open, reconnect rounds, keep-connected loop, Bluetooth
 *   back on, screen-on retry, service start) reaches it until the user taps Connect or picks a ring again. The hold is
 *   stored ([PREF_PICK_HOLD]) so a process restart does not undo it.
 * - **A2, fresh names.** On every successful connect the remembered name is refreshed from the best current source
 *   ([freshName]): the scan record's name when the connect came from a scan, else Android's BluetoothDevice.name, else
 *   the saved one. Names are display only; the identity stays the address.
 * - **A3, a per-phone "never connect" list** ([PREF_NEVER]). A ring on it is never opened by any path on THIS install
 *   (openRing's last gate, next to the released flag), shown greyed in Pick ring, and, when it is the remembered ring,
 *   treated as released. Never a hard-coded address: the list lives in this install's SharedPreferences only, so the
 *   same code on another phone has its own list.
 *
 * Pure apart from [SharedPrefsRingChoices]; the JVM tests pin every rule.
 */
object RingChoice {
    /** The SharedPreferences file: the same one as the remembered ring and the released flags. */
    const val PREFS = RingRelease.PREFS

    /** A string set of upper-case addresses ("AA:BB:..."): rings this install never connects to. */
    const val PREF_NEVER = "never_connect_rings"

    /** A string: the remembered ring's address while it is held after a failed pick (A1). Absent = not held. */
    const val PREF_PICK_HOLD = "pick_failed_hold"

    /** Same key as the released flags: trimmed, upper case. */
    fun key(address: String): String = RingRelease.key(address)

    /** A list as read from the file (it may have been written by hand): trimmed, upper case, no blanks. */
    fun normalise(raw: Collection<String?>?): Set<String> =
        raw.orEmpty().filterNotNull().map(::key).filter { it.isNotEmpty() }.toSet()

    // ---------------------------------------------------------------- A3: never connect on this phone

    fun isNever(never: Set<String>, address: String?): Boolean = address != null && key(address) in never

    fun neverUse(never: Set<String>, address: String): Set<String> = never + key(address)

    fun allowAgain(never: Set<String>, address: String): Set<String> = never - key(address)

    /** A ring in Pick ring may be tapped to connect unless it is on the list. */
    fun pickable(never: Set<String>, address: String): Boolean = !isNever(never, address)

    // ---------------------------------------------------------------- A1: the hold after a failed pick

    /** Is the remembered ring held (a pick failed and the user has not acted since)? */
    fun isHeld(hold: String?, remembered: String?): Boolean =
        hold != null && remembered != null && key(hold) == key(remembered)

    /**
     * A pick ended. [ok]: it connected (the picked ring is now the remembered one: no hold). Otherwise (failed or
     * cancelled) the ring that is still remembered is held; with no remembered ring nothing is held (there is nothing
     * the app could fall back to).
     */
    fun holdAfterPick(ok: Boolean, remembered: String?): String? = if (ok) null else remembered?.let(::key)

    /**
     * The hold stored when a pick STARTS, so a process killed during the pick (connect's finally never
     * runs) still finds the old ring held at the next start. Picking the remembered ring itself holds nothing: it is the
     * ring the user asked for. openRing's refusal matches only the held address, so the picked ring still opens; a
     * successful connect clears the hold (rememberRing), a failed one sets [holdAfterPick].
     */
    fun holdDuringPick(picked: String, remembered: String?): String? =
        remembered?.let(::key)?.takeIf { it.isNotEmpty() && it != key(picked) }

    /**
     * The keep-connected service is wanted only while the remembered ring is neither released nor held.
     * While held its loop never starts, so a running service would only say "waiting for it", which is not true.
     */
    fun serviceWanted(gesturesEnabled: Boolean, stayConnected: Boolean, released: Boolean, held: Boolean): Boolean =
        RingRelease.serviceWanted(gesturesEnabled, stayConnected, released || held)

    /**
     * The service note (Settings, Gestures) when the service is [wanted] (gestures or "stay connected" on) but off:
     * the never list first, then released, then held. Empty when it is not wanted or nothing keeps it off.
     */
    fun serviceNote(wanted: Boolean, released: Boolean, neverHere: Boolean, held: Boolean): String = when {
        !wanted -> ""
        neverHere -> ChoiceTexts.SERVICE_OFF
        released -> ReleaseTexts.SERVICE_OFF
        held -> ChoiceTexts.HELD
        else -> ""
    }

    /**
     * May an automatic path reach the remembered ring? (RingRelease.mayReachByItself with the hold added to the
     * in-memory Cancel.) [released] already covers a remembered ring on the never list.
     */
    fun mayReachByItself(released: Boolean, userDisconnected: Boolean, held: Boolean): Boolean =
        RingRelease.mayReachByItself(released, userDisconnected || held)

    /**
     * openRing's v0.13 gate, right after the released gate: a ring on the never list, or the remembered ring while it
     * is held, is never opened. Connect and Pick ring clear the hold before they open; nothing clears the never list
     * but "Allow again". Null = may open; else the words to show.
     */
    fun refusal(never: Set<String>, hold: String?, address: String, label: String): String? = when {
        isNever(never, address) -> ChoiceTexts.notUsed(label)
        hold != null && key(hold) == key(address) -> ChoiceTexts.HELD
        else -> null
    }

    // ---------------------------------------------------------------- A2: the name

    /**
     * The best current name of a ring: the scan record's name (when this connect came from a scan), else Android's
     * BluetoothDevice.name (read by the caller, SecurityException caught), else the name saved before. Blank names do
     * not count. Display only: the identity stays the address.
     */
    fun freshName(scanName: String?, deviceName: String?, saved: String?): String? =
        scanName?.takeIf { it.isNotBlank() } ?: deviceName?.takeIf { it.isNotBlank() } ?: saved?.takeIf { it.isNotBlank() }
}

/** The words of the ring choice. Plain and short. */
object ChoiceTexts {
    const val NOT_USED = "Not used on this phone"
    const val NEVER_USE = "Never use on this phone"
    const val ALLOW_AGAIN = "Allow again"
    const val LIST_TITLE = NOT_USED
    const val CANCEL = "Cancel"
    const val NEVER_CONFIRM = "Never use"
    const val NEVER_BODY = "The app will not connect to it or sync it on this phone. You can allow it again in Settings."
    const val ALLOW_BODY = "The app may connect to it again when you pick it or tap Connect."

    /** Said when a held ring would be opened (should not happen: every automatic path checks the hold first). */
    const val HELD = "Not connected. Tap Connect or pick a ring."

    /** Settings note while the remembered ring is on the list (instead of the released note). */
    const val SERVICE_OFF = "This ring is not used on this phone. The background connection is off."

    fun neverTitle(label: String): String = "Never use $label on this phone?"

    fun allowTitle(label: String): String = "Use $label again?"

    fun notUsed(label: String): String = "$label is not used on this phone."

    /** Home and Rings after a failed pick, above Connect: the ring Connect means. */
    fun notConnected(rememberedLabel: String): String = "$rememberedLabel · not connected"

    /**
     * "Could not connect to <name>" with the reason. The link's reasons begin with "Could not connect to <address>":
     * that part is replaced by the name, so the line says it once ("Could not connect to Alex's R09 (Android GATT
     * status 147).").
     */
    fun couldNotConnect(label: String, address: String, reason: String): String {
        val head = "Could not connect to $label"
        val r = reason.trim()
        val prefix = "Could not connect to $address"
        if (r.startsWith(prefix, ignoreCase = true)) {
            val rest = r.substring(prefix.length).trimStart()
            return when {
                rest.isEmpty() -> "$head."
                rest.startsWith("(") -> "$head $rest"
                else -> head + rest
            }
        }
        return if (r.isEmpty()) "$head." else "$head. $r"
    }
}

/** Where the never list and the hold live: SharedPreferences in the app ([SharedPrefsRingChoices]), a map in tests. */
interface RingChoiceStore {
    fun loadNever(): Set<String>
    fun saveNever(never: Set<String>)
    fun loadHold(): String?
    fun saveHold(hold: String?)
}

/**
 * The never list and the hold of this process: read once from [store] at start (an install can be seeded by
 * writing the prefs file while the app is stopped), written back on every change. [onChange] mirrors them into
 * Compose state.
 */
class RingChoices(private val store: RingChoiceStore, private val onChange: (Set<String>, String?) -> Unit = { _, _ -> }) {
    var never: Set<String> = RingChoice.normalise(store.loadNever())
        private set
    var hold: String? = store.loadHold()?.let(RingChoice::key)?.takeIf { it.isNotEmpty() }
        private set

    fun isNever(address: String?): Boolean = RingChoice.isNever(never, address)

    fun isHeld(remembered: String?): Boolean = RingChoice.isHeld(hold, remembered)

    fun setNever(next: Set<String>): Boolean {
        val n = RingChoice.normalise(next)
        if (n == never) return false
        never = n
        store.saveNever(n)
        onChange(never, hold)
        return true
    }

    fun setHold(next: String?): Boolean {
        val h = next?.let(RingChoice::key)?.takeIf { it.isNotEmpty() }
        if (h == hold) return false
        hold = h
        store.saveHold(h)
        onChange(never, hold)
        return true
    }
}

/**
 * The never list and the hold in the "ringlab" SharedPreferences file (the remembered ring's file). Written with
 * commit() on one background thread, like the released flags: in order, never on the main thread. The in-memory
 * values change at once, so the gates never wait for the disk.
 */
class SharedPrefsRingChoices(context: Context, private val writer: Executor = WRITER) : RingChoiceStore {
    private val prefs = context.getSharedPreferences(RingChoice.PREFS, Context.MODE_PRIVATE)

    override fun loadNever(): Set<String> = RingChoice.normalise(prefs.getStringSet(RingChoice.PREF_NEVER, null))

    override fun saveNever(never: Set<String>) {
        val copy = HashSet(never)
        writer.execute {
            prefs.edit().apply {
                if (copy.isEmpty()) remove(RingChoice.PREF_NEVER) else putStringSet(RingChoice.PREF_NEVER, copy)
            }.commit()
        }
    }

    override fun loadHold(): String? = prefs.getString(RingChoice.PREF_PICK_HOLD, null)

    override fun saveHold(hold: String?) {
        writer.execute {
            prefs.edit().apply {
                if (hold == null) remove(RingChoice.PREF_PICK_HOLD) else putString(RingChoice.PREF_PICK_HOLD, hold)
            }.commit()
        }
    }

    private companion object {
        val WRITER: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "ringlab-ring-choice").apply { isDaemon = true } }
    }
}
