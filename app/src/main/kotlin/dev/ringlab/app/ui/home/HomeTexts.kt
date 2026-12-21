package dev.ringlab.app.ui.home

import dev.ringlab.app.data.HomeData
import dev.ringlab.app.ui.ConnKind
import dev.ringlab.app.ui.ConnectionView
import dev.ringlab.app.ui.Estimate

/**
 * The words of the Home screen that depend on the connection (state the controller publishes), kept out of the
 * composables so they have a JVM test. Pure.
 */
object HomeTexts {
    /** The one button of Home's connection card while connecting. Same action as before: disconnect. */
    const val CANCEL_CONNECTING = "Cancel connecting"

    const val NO_RING = "No ring yet"
    /** The one no-ring pattern; the "Pick a ring" button stands right under it. */
    const val NO_RING_LINE = "No ring yet."
    const val NOT_CONNECTED = "Not connected."
    const val SYNC_RUNNING = "Sync running…"
    const val SYNC_FOREGROUND = "Keep the app open."
    const val SYNC_BACKGROUND = "Sync running in the background connection."
    const val READING = "Reading what is stored on this phone…"
    const val READ_FAILED = "Could not read the stored data."
    const val READ_FAILED_HINT = "\"Today's readings\" below shows what is stored. Open Home again to retry."
    const val SYNC_NOT_READ = "Last sync: not read yet"
    const val LEGEND_LINK = "What the marks mean →"
    const val TODAY_TITLE = "Today's readings"
    const val RECENT_TITLE = "Last 3 hours"
    const val RECENT_NONE = "None stored for the last 3 hours. \"Sync now\" fetches them."

    const val PERMISSION_NEARBY = "Allow \"Nearby devices\" so the app can reach the ring."
    const val PERMISSION_LOCATION =
        "To find the ring, Android needs the Location permission (Bluetooth scanning counts as location on this " +
            "Android version). The app does not use your location."
    const val PERMISSION_HELP = "No prompt? Settings > Apps > Ringlab > Permissions."
    const val BLUETOOTH_OFF_TITLE = "Bluetooth is off"
    const val BLUETOOTH_OFF = "Turn it on, then tap Check again."
    /** The short tip when the ring is not found; RingController.FIND_HINT stays word for word behind "Why?". */
    const val FIND_SHORT = "Close other ring apps (QRing, Gadgetbridge) or wake it on its charger."

    /**
     * v0.10, pictures before words: the head of each Home card is the metric's icon plus only the words the icon does
     * not say. The icon's own words are read out (contentDescription). The model's overlines stay as they were.
     */
    const val RHR_FACE = "Resting"
    const val RHR_ICON = "Resting heart rate"
    const val STEPS_ICON = "Steps"
    const val GREYED_FACE = "Today"
    const val GREYED_ICON = "Heart rate today"
    const val SLEEP_ICON = "Sleep"
    /** The large not-connected picture on Home, read out: no ring data is coming in (not why). */
    const val NO_RING_DATA_PICTURE = "Ring not connected: no ring data coming in"

    /** The words that stay next to the footprints on the Steps card: the overline without "Steps" ("" for "Steps"). */
    fun stepsFace(overline: String): String = overline.removePrefix("Steps").trim()

    /** The pill next to the date: "R09 connected · 62% · charging", "R09 connecting…", "R09 not connected", "No ring yet". */
    fun statusPill(ring: String?, connected: Boolean, connecting: Boolean, percent: Int?, charging: Boolean): String {
        if (ring.isNullOrBlank()) return if (connected) "Ring connected" else NO_RING
        return when {
            connected -> "$ring connected" + (percent?.let { " · $it%" } ?: "") + if (charging) " · charging" else ""
            connecting -> "$ring connecting…"
            else -> "$ring not connected"
        }
    }

    /** Where the connection stands, for the row under the header; null while connected (the pill says it). */
    fun stageLine(connected: Boolean, homeStage: String, hasRing: Boolean): String? = when {
        connected -> null
        homeStage.isNotEmpty() -> homeStage
        !hasRing -> NO_RING_LINE
        else -> NOT_CONNECTED
    }

    /**
     * "Connect" before the first try, "Try again" once a stage line tells how the last one went. v0.13: [held] (a
     * pick failed): "Connect", because the button connects the remembered ring, not the ring that just failed.
     */
    fun connectLabel(homeStage: String, held: Boolean = false): String = if (homeStage.isEmpty() || held) "Connect" else "Try again"

    /** v0.13: after a failed pick, the way to try the picked ring again. */
    const val PICK_RING = "Pick a ring"

    /** The sync card becomes the hero when nothing was synced today and the ring is not connected. */
    fun syncIsHero(sync: SyncCard, connected: Boolean, syncing: Boolean): Boolean = !sync.syncedToday && !connected && !syncing

    /**
     * The sync state as its own glyph: a check when synced today, the sync arrows in the
     * accent colour while a sync runs, an alert sign when the last sync failed or was cut short, the grey sync arrows
     * otherwise. The words are the glyph's label ([SyncGlyph.words]); the title next to it stays.
     */
    enum class SyncGlyph(val words: String) {
        SYNCED("Synced today"), SYNCING("Syncing"), FAILED("Sync failed"), STALE("Not synced today")
    }

    fun syncGlyph(sync: SyncCard?, syncing: Boolean, note: String): SyncGlyph = syncGlyph(sync?.syncedToday == true, syncing, note)

    /**
     * The same state from the one fact "synced today" (Home reads it from its sync card, Rings from its
     * own model, both from the stored last sync), so the two sync buttons always agree.
     */
    fun syncGlyph(syncedToday: Boolean, syncing: Boolean, note: String): SyncGlyph {
        val t = note.trim()
        return when {
            syncing -> SyncGlyph.SYNCING
            t.startsWith("Sync failed") || t.startsWith("Sync was cut short") -> SyncGlyph.FAILED
            syncedToday -> SyncGlyph.SYNCED
            else -> SyncGlyph.STALE
        }
    }

    fun syncTitle(sync: SyncCard?, syncing: Boolean): String = if (syncing) SYNC_RUNNING else sync?.title ?: SYNC_NOT_READ

    /**
     * Where the not-connected controls stand: in the hero when nothing was synced today, else below the cards
     * (last night keeps leading and the layout does not jump when the ring connects). Null while connected.
     */
    enum class ControlsPlace { HERO, BELOW_CARDS }

    fun controlsPlace(connected: Boolean, gateUp: Boolean, heroSync: Boolean): ControlsPlace? = when {
        connected || gateUp -> null
        heroSync -> ControlsPlace.HERO
        else -> ControlsPlace.BELOW_CARDS
    }

    /**
     * v0.12 "Release ring": the released card stands at the top of Home while the remembered ring is released and not
     * connected or connecting (Connect starts a connect at once). A gate card (Bluetooth off, permission) comes first.
     */
    fun releasedCard(released: Boolean, connected: Boolean, connecting: Boolean, gateUp: Boolean): Boolean =
        released && !connected && !connecting && !gateUp

    /** A sync runs only while the app is open, unless the background connection or the gestures hold the ring. */
    fun syncRunningLine(background: Boolean): String = if (background) SYNC_BACKGROUND else SYNC_FOREGROUND

    /** The sentences of the permission card: the permission Android asks for depends on its version. */
    fun permissionLines(android12OrLater: Boolean): List<String> =
        listOf(if (android12OrLater) PERMISSION_NEARBY else PERMISSION_LOCATION, PERMISSION_HELP)

    /**
     * The lines of the collapsed "Today's readings" block. The lines the cards above
     * already show are left out: last stored, last night, resting heart rate and the ring's step
     * total (it called uncalibrated steps a "ring estimate" while the Steps card says "rough estimate").
     * The day's heart rate, live readings, naps, battery and workouts stay.
     */
    fun todayLines(home: HomeData, extra: List<String>, cardsShown: Boolean = true): List<String> = buildList {
        add(home.today)
        if (home.liveToday.isNotEmpty()) add(home.liveToday)
        // When the cards are not drawn (the Home read failed or still runs), the lines they would repeat
        // come back, so last night, resting heart rate and the ring's steps stay on the screen.
        if (!cardsShown) {
            add(home.sleep)
            if (home.restingHr.isNotEmpty()) add(home.restingHr)
        }
        if (home.naps.isNotEmpty()) add(home.naps)
        addAll(extra.filter { !it.startsWith(RING_STEPS_PREFIX) || !cardsShown }.map(::batteryWords))
    }.map(::estimateWords)

    /**
     * v0.9: the lines the frozen data layer words for Home, in the one estimate notation: "avg 104 bpm ○ rough
     * estimate" -> "avg ~104 bpm ○", "4,200 (ring estimate)" -> "~4,200", "Live today (ring estimate): 58-74 bpm" ->
     * "Live today: ~58-74 bpm", "about 1,650" -> "~1,650". Other lines pass.
     */
    fun estimateWords(line: String): String {
        var t = AVG_ROUGH.replace(line) { "avg ~${it.groupValues[1]} bpm ○" }
        t = RING_EST.replace(t) { "~${it.groupValues[1]}" }
        t = t.replace(NAPS_RECORD, NAPS_RECORD_SHORT)
        t = LIVE_TODAY.replace(t) { "Live today: ~${it.groupValues[1]}" }
        // The live average and the day's heart rate are ring numbers too: "avg ~63", "~59–83 bpm, median ~69".
        if (t.startsWith("Live today: ~")) t = LIVE_AVG.replace(t) { ", avg ~${it.groupValues[1]}" }
        t = Estimate.dayHr(t)
        // Lines the frozen summary still builds in the old words (its fallback when the engine fails):
        // "(±45 min; ring's record, not checked)" -> "±45 min"; "54 bpm (ring estimate, 61 of …" -> "~54 bpm (61 of …".
        t = OLD_WINDOW.replace(t) { " ±${it.groupValues[1]} min" }
        t = OLD_BPM.replace(t) { "~${it.groupValues[1]} bpm${if (it.groupValues[2] == "rough") " ○" else ""} (" }
        return Estimate.aboutToTilde(t)
    }

    private val AVG_ROUGH = Regex("""avg (\d+) bpm ○ rough estimate""")
    private val RING_EST = Regex("""(\d[\d,.]*) \(ring estimate\)""")
    private const val NAPS_RECORD = "(ring record, not checked)"
    private val LIVE_TODAY = Regex("""^Live today \(ring estimate\): (\d.*)$""")
    private const val NAPS_RECORD_SHORT = "(ring's record)"
    private val LIVE_AVG = Regex(""", avg (\d)""")

    /** What "(ring's record)" after the naps leaves out, behind one "Why?" under Today's readings. */
    const val NAPS_WHY = "Naps follow the ring's own record, which the app has not checked."

    /** True when a line of the block names the naps as the ring's record (then [NAPS_WHY] stands under the block). */
    fun hasNaps(lines: List<String>): Boolean = lines.any { it.contains(NAPS_RECORD_SHORT) }

    /**
     * The newest stored reading is a ring number: "Last stored: 78 bpm, 4 min ago" -> "Last stored: ~78 bpm,
     * 4 min ago". "nothing yet" and "no usable reading (…greyed…)" stay as they are (no value is shown).
     */
    fun lastStoredLine(line: String): String = LAST_STORED.replace(line) { "Last stored: ~${it.groupValues[1]} bpm" }

    private val LAST_STORED = Regex("""^Last stored: (\d[\d,.]*) bpm""")
    private val OLD_WINDOW = Regex(""" \(±(\d+) min; ring's record, not checked(?:; (?:ring|rough) estimate)?\)""")
    private val OLD_BPM = Regex("""(?<![~\d])(\d[\d,.]*) bpm \((ring|rough) estimate, """)

    /**
     * v0.9: a "Last 3 hours" row the frozen data layer marks greyed with a trailing "~" says "greyed" instead: "~" now
     * means an estimate. The key above the rows ([ScienceText.GREYED_LEGEND]) says what greyed means.
     * A usable row is a ring number, so it gets "~" in the same column: "19:30   78  ███" ->
     * "19:30  ~78  ███". Greyed rows keep no "~"; gap rows ("— no readings … —") pass unchanged.
     */
    fun recentRow(row: String): String {
        if (row.endsWith(" ~")) return row.dropLast(2) + " greyed"
        val m = RECENT.find(row) ?: return row
        val value = "~" + m.groupValues[2]
        return m.groupValues[1] + " " + value.padStart(4) + row.substring(m.range.last + 1)
    }

    private val RECENT = Regex("""^(\d\d:\d\d) +(\d+)(?=  )""")

    /** Home says the battery in percent; the millivolts stay on Ring details. Other lines pass unchanged. */
    fun batteryWords(line: String): String =
        if (line.startsWith(BATTERY_PREFIX)) line.replace(MILLIVOLTS, "") else line

    private const val BATTERY_PREFIX = "Ring battery"
    private val MILLIVOLTS = Regex(""",\s*\d+ mV""")

    /** True when the block has something to open: a stored reading, a recent row or a line other than the empty ones. */
    fun hasStored(home: HomeData, lines: List<String>): Boolean {
        val empty = HomeData()
        return home.lastStored != empty.lastStored || home.recent.isNotEmpty() ||
            lines.any { it.isNotBlank() && it != empty.today && it != empty.sleep }
    }

    /**
     * The sync stage in plain words ("Sync: today: totals" -> "Reading today's totals"). The stage names
     * come from the frozen sync session; a name this table does not know is shown as it is.
     */
    fun stageWords(text: String): String {
        val t = text.trim()
        if (!t.startsWith(SYNC_STAGE)) return t
        val stage = t.removePrefix(SYNC_STAGE)
        return STAGES.firstOrNull { (prefix, _) -> stage.startsWith(prefix) }?.second ?: t
    }

    /** Replaces a known "(Sync: stage)" inside a longer line, for the ring-busy text. */
    fun stageWordsInline(text: String): String {
        val m = Regex("""\((Sync: [^)]*)\)""").find(text) ?: return text
        val plain = stageWords(m.groupValues[1])
        if (plain == m.groupValues[1]) return text
        return text.replaceRange(m.range, "(" + plain.replaceFirstChar { it.lowercase() } + ")")
    }

    private const val SYNC_STAGE = "Sync: "
    private val STAGES = listOf(
        "today: totals" to "Reading today's totals",
        "setting the ring clock" to "Setting the ring clock",
        "identity:" to "Reading the ring's identity",
        "settings: read" to "Reading ring settings",
        "settings: write" to "Writing ring settings",
    )

    /** The frozen ring step line (HomeSummary.ringStepsLine) that todayLines leaves out. */
    const val RING_STEPS_PREFIX = "Steps so far on the ring:"

    /**
     * v0.9: the words of the connection pill next to its badge: the ring's name while connected ("Connected" at a
     * large font), with "charging" when it is; otherwise the state in one or two words ("Not connected").
     */
    fun pillLabel(view: ConnectionView, ring: String?, large: Boolean): String = when {
        view.kind != ConnKind.CONNECTED -> view.words
        else -> (if (large || ring.isNullOrBlank()) view.words else ring) + if (view.charging) " · charging" else ""
    }

    /** "Connected · synced 17:23": the pill without the ring name, for a tight row. */
    fun shortPill(pill: String, ring: String?): String =
        if (ring.isNullOrBlank()) pill else pill.removePrefix("$ring ").replaceFirstChar { it.uppercase() }
}
