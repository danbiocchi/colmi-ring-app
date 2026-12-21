package dev.ringlab.app.ui.rings

import dev.ringlab.app.ui.ScienceText

/**
 * The fixed and assembled texts of the ring detail, settings, developer, pick-a-ring and data screens.
 * Pure: plain values in, text out. The sentences are the v0.6 ones; only the places they name moved.
 */
object RingTexts {
    /** v0.10: the words read out for the pictures on the Rings hero. */
    const val RING_PICTURE = "Ring"
    const val GESTURES_ON = "Ring gestures on"
    const val GESTURES_OFF = "Ring gestures off"

    // ---- ring detail
    /** Ring details: the toggle that shows the frozen sync report. */
    const val SHOW_SYNC_REPORT = "Show sync report"
    const val SYNC_RUNNING = "Keep the app open; the screen stays on."
    const val ONE_THING_NOTE =
        "Live heart rate pauses while an action runs. Raw signal is on the Live tab."
    const val PLAN_TITLE = "Write settings to the ring?"
    const val PLAN_BATTERY = "More measurements use more battery."
    const val PLAN_CONFIRM = "Send these packets"
    const val LOG_TITLE = "Log (newest first)"
    const val LOG_EMPTY = "Nothing logged yet."
    const val NOT_CONNECTED = "Connect a ring to use these."

    /** "This changes settings on R09_1234. These packets will be sent:" */
    fun planIntro(ringLabel: String?): String =
        "This changes settings on ${ringLabel ?: "the ring"}. These packets will be sent:"

    /** A packet as spaced hex pairs ("16 02 01 05 …") from its plain hex text. */
    fun spacedHex(hex: String): String = hex.chunked(2).joinToString(" ")

    /**
     * The device block of the ring screen, as the ring reported it. [capabilities] null = no reply; the list holds the
     * names of the set capability bits. [connected] false (v0.12: e.g. released): a value the app has not
     * read shows "-", not "no reply" / "(not readable)", which would say the app asked the ring.
     */
    fun deviceInfo(
        name: String?, address: String?, model: String?, hardware: String?, firmware: String?,
        batteryPercent: Int?, charging: Boolean, capabilities: List<String>?, capabilitiesHex: String?,
        connected: Boolean = true,
    ): String {
        val noReply = if (connected) "no reply" else "-"
        val notReadable = if (connected) "(not readable)" else "-"
        return listOf(
            "Name:         ${name ?: "(no name)"}",
            "Address:      ${address ?: "-"}",
            "Model:        ${model ?: "(unknown)"}",
            "Hardware:     ${hardware ?: notReadable}",
            "Firmware:     ${firmware ?: notReadable}",
            "Battery:      " + if (batteryPercent == null) noReply else "$batteryPercent%" + if (charging) " (charging)" else "",
            "Capabilities: " + if (capabilities == null) noReply else capabilities.joinToString(", ").ifEmpty { "none" },
            "  raw reply:  ${capabilitiesHex ?: "-"}",
        ).joinToString("\n")
    }

    /** The names of the set capability bits, in the order the ring screen has always listed them. */
    fun capabilityNames(temperature: Boolean, realtek: Boolean, hrv: Boolean, stress: Boolean): List<String> = listOfNotNull(
        "temperature".takeIf { temperature },
        "realtek".takeIf { realtek },
        "hrv".takeIf { hrv },
        "stress".takeIf { stress },
    )

    // ---- settings
    const val STAY_CONNECTED = "Stay connected in the background"
    const val STAY_CONNECTED_SUB = "syncs every 3 h, before midnight and on new data"
    const val GESTURES_KEEP_ON = "Ring gestures are on, so the background connection runs anyway."
    const val FAST_LINK = "Fast link during a full sync"
    const val FAST_LINK_SUB = "experimental; only when not staying connected"
    const val SETTINGS_ONLY_READ =
        "Syncs only read ring settings until you use \"Switch on all measurements\"."
    const val STOP_WRITING = "Stop writing settings"

    /** What every sync keeps set on the ring, once the user has switched the measurements on. */
    fun desiredSettings(hrEnabled: Boolean, hrIntervalMin: Int, spo2: Boolean, stress: Boolean, hrv: Boolean, temperature: Boolean): String =
        "Ring settings kept by every sync: heart rate ${if (hrEnabled) "every $hrIntervalMin min" else "off"}, " +
            "SpO2 ${if (spo2) "on" else "off"}, stress ${if (stress) "on" else "off"}, " +
            "HRV ${if (hrv) "on" else "off"}, temperature ${if (temperature) "on" else "off"}."

    /** "RingLab v0.8": the footer of the Rings tab and the version line of Settings. */
    fun version(appVersion: String): String = "RingLab v$appVersion"

    // ---- developer
    const val PROBE_TITLE = "New data commands"
    /** The probe in short; [PROBE_NOTE] with the command list stays behind "Why?". */
    const val PROBE_SHORT = "Sends each new read once and shows the answers. Nothing is written to the ring."
    const val PROBE_NOTE =
        "Sends each new read once (48, a0, 0a, 93, 9e, 3c, 3b and the big-data reads) and shows the answers. " +
            "Nothing is written to the ring. Every packet is stored for later decoding."
    const val WORKOUT_TITLE = "Test workout"
    const val WORKOUT_NOTE = "Starts a walk workout on the ring, then stops and saves it."

    // ---- pick a ring
    const val LOCATION_NOTE = "On this Android version Location must be switched on for a scan to find anything."
    const val WAKE_NOTE = "Wake the ring on its charger, then tap it below."
    const val SCANNING = "Scanning…"
    const val NOTHING_LISTED = "Nothing listed yet."

    /** "AA:BB:CC:DD:EE:FF · RSSI -58 · R09" ("-" for an unknown model). */
    /** "R09 · signal -58": sans; the address stands on its own mono line under it. */
    fun foundSub(rssi: Int, model: String?): String = "${model ?: "-"} · signal $rssi"

    // ---- data
    const val DAYS_TITLE = "Days, newest first"
    // Most rows are rough estimates; the sub names where they come from, not a grade.
    // v0.9: the notation is said once, on the legend ("What the marks mean →" ends this screen); the list
    // starts with the quiet validation chip only.
    const val DAYS_SUB = ScienceText.NOT_VALIDATED
    const val COVERAGE_TITLE = "Stored rows"
    const val VENDOR_OPEN = "Vendor values (debug)"
    const val VENDOR_HIDE = "Hide vendor values (debug)"
    const val RAW_TITLE = "Raw readings"
    // Grade X covers likely-filled-in rows and the vendor's made-up rows.
    // v0.9: "~" now means an estimate, so greyed rows are struck through and grey, and named here.
    const val RAW_LEGEND = "Struck through, X: filled in or made up by the ring's software. Greyed, not in trends."

    /** The controller's coverage line when nothing is stored (shown only when the raw list does not say it). */
    const val COVERAGE_NONE = "Stored data: none"
    const val NO_RECEIVER = "No app can receive the file."

    fun noSamples(metric: String): String = "No ${metricLabel(metric)} readings stored."

    /** Plain labels for the stored metric ids; selection still uses the ids. Unknown ids pass unchanged. */
    private val METRIC_LABELS = mapOf(
        "hr" to "heart rate", "hr_live" to "live heart rate", "hrv" to "HRV", "hrv_spot" to "HRV spot",
        "spo2_min" to "SpO2 low", "spo2_max" to "SpO2 high", "spo2_spot" to "SpO2 spot", "stress_spot" to "stress spot",
        "skin_temp_c" to "skin temp", "skin_temp_spot_c" to "skin temp spot", "skin_temp_est_c" to "skin temp estimate",
        "distance_m" to "distance", "active_min" to "active minutes",
    )

    fun metricLabel(metric: String): String = METRIC_LABELS[metric] ?: metric

    /** True for a raw row of grade X: the controller starts those with "~"; they are drawn grey and struck through. */
    fun greyedRow(row: String): Boolean = row.startsWith("~")

    private val RAW_ROW = Regex("""^(?:~ )?(\S+ \S+)  (\S+)  (\(\d+ s\))  (.+?)  ([ABCX])$""")

    /**
     * v0.9: a raw row as drawn. The frozen controller writes "2026-12-15 03:15  64.0  (300 s)  ring estimate  B" and
     * starts grade X rows with "~". Shown: "2026-12-15 03:15  ~64.0  (300 s)  B": the letter keeps the grade (the
     * legend explains A B C X), "~" marks an estimate; a greyed row loses its "~" (it is struck through instead) and
     * keeps its words. A row in another shape is shown as it is.
     */
    fun rawRowFace(row: String): String {
        val m = RAW_ROW.matchEntire(row) ?: return row
        val (time, value, dur, words, grade) = m.destructured
        return when (grade) {
            "X" -> "$time  $value  $dur  $words  $grade"
            "A" -> "$time  $value  $dur  $grade"
            else -> "$time  ~$value  $dur  $grade"
        }
    }
}
