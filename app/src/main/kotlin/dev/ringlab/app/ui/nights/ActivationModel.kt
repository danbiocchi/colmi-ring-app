package dev.ringlab.app.ui.nights

import dev.ringlab.app.ui.ExperimentalToggle
import dev.ringlab.app.ui.HealthView
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.GateFormat
import dev.ringlab.core.science.Metrics

/** One locked feature: its name and the gate words ("Locked: … So far: …"). No number is ever shown for it. */
data class LockedFeature(val title: String, val text: String)

/** One experimental switch. [sub] says why it cannot be switched while the capture is locked. */
data class ActivationSwitch(val feature: String, val label: String, val sub: String?, val on: Boolean, val enabled: Boolean)

/** The Activation chip of Health: locked cards and the two switches. No timeline. */
data class ActivationView(
    val ready: Boolean,
    val overline: String,
    val badge: String,
    val locked: List<LockedFeature>,
    val switches: List<ActivationSwitch>,
    val note: String,
) {
    fun allText(): List<String> = listOf(overline, badge, note, lockTitle, lockLine, lockDetail) + locked.flatMap { listOf(it.title, it.text) } +
        switches.flatMap { listOfNotNull(it.label, it.sub) }

    /** The three locked features as one card: "HRV · Breathing rate · Body activation". */
    val lockTitle: String get() = locked.joinToString(" · ") { it.title }

    /** The one lock line in the 8.1 form, short ("Locked: needs a fast raw capture. So far: none."). */
    val lockLine: String get() = locked.map { ActivationModel.lockShort(it.text) }.distinct().joinToString(" ")

    /** The full lock texts word for word, behind "Why?". */
    val lockDetail: String get() = locked.map { it.text }.distinct().joinToString(" ")
}

/**
 * Built from the published [HealthView] (its locked lines and experimental toggles), so nothing is read from the
 * database here. HRV, breathing rate and activation stay locked until the 25 Hz capture gate passes; until then no
 * timeline is drawn and the switches cannot be moved.
 */
object ActivationModel {
    const val OVERLINE = "Body activation"
    const val BADGE = "pattern guess"
    /** The lock card below says "locked" once; the disabled switches need no sub line. */
    const val LOCKED_SUB = "locked"
    const val NOTE = "A pattern guess, not a measurement."
    /** A feature whose line is missing still shows its need. */
    const val LOCKED_FALLBACK = "Locked: needs ${GateFormat.RAW_NEED}."
    const val LIMITS_TITLE = "Limits of this ring"
    const val LIMITS_SUB = "what it cannot measure · locked"
    const val ACTIVATION_TITLE = "Body activation"

    /** The three locked features in the order shown. */
    val TITLES: List<String> = listOf(ScienceText.label(Metrics.LN_RMSSD), ScienceText.label(Metrics.BREATHING), ACTIVATION_TITLE)

    fun of(h: HealthView): ActivationView = ActivationView(
        ready = h.ready,
        overline = OVERLINE,
        badge = BADGE,
        locked = locked(h.locked),
        switches = h.experimental.map { switch(it) },
        note = NOTE,
    )

    /** The lines "<feature>: Locked: …" of the Health view, split into title and gate words. */
    fun locked(lines: List<String>): List<LockedFeature> = TITLES.map { title ->
        // A feature whose line is missing (the read failed) still shows as locked, never as a value.
        LockedFeature(title, lines.firstOrNull { it.startsWith("$title: ") }?.removePrefix("$title: ") ?: LOCKED_FALLBACK)
    }

    private val RAW_LOCK = Regex("""^Locked: needs a 25 Hz raw capture[^.]*\. So far: (.*)$""")

    /** "Locked: needs a 25 Hz raw capture; … So far: no raw capture stored yet." -> "Locked: needs 3 clean fast captures. So far: none." */
    fun lockShort(text: String): String =
        RAW_LOCK.matchEntire(text.trim())?.let { ScienceText.locked("needs ${GateFormat.RAW_NEED}", GateFormat.shortHave(it.groupValues[1])) } ?: text

    fun switch(t: ExperimentalToggle): ActivationSwitch =
        ActivationSwitch(t.feature, t.label, null, t.on, t.enabled)
}
