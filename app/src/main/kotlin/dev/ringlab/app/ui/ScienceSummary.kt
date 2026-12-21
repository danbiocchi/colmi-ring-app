package dev.ringlab.app.ui

import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.StepCalibrationView

/**
 * The per-day text of the Data tab: heart rate from usable values with the greyed count,
 * sleep as a window and an asleep range, steps (vendor and calibrated), temperature deviation. No HRV, stress,
 * oxygen or stage lines: those are vendor values and live in the "Vendor values (debug)" section.
 */
object ScienceSummary {
    fun format(day: DayReport, stored: NightReport?, hasTemperature: Boolean, cal: StepCalibrationView? = null): String {
        // v0.14.1: the gaps of the shown window and a time asleep within it (NightShown).
        val night = stored?.let { NightShown.of(it) }
        val lines = mutableListOf(day.day.toString() + if (day.soFar) " (so far)" else "")
        // Ring numbers in the notation ("~59–83 bpm, median ~69").
        lines += "  " + Estimate.dayHr(ScienceText.dayHr("Heart rate", day.hrCount, day.hrFlagged, day.hrMin, day.hrMax, day.hrMedian))
        if (night != null && !night.hasData && night.window == null) {
            // No nightly row yet: not worked out, which is not a night without data.
            lines += "  Sleep:      not worked out yet"
        } else if (night == null || !night.hasData) {
            lines += "  Sleep:      no data for the night before"
        } else {
            val window = ScienceText.sleepWindow(night.window)
            lines += "  Sleep:      " + (window ?: "no sleep window found")
            // v0.14.1: a window from stillness alone; the reason is in the day's "Why?" (windowWhy).
            NightShown.stillOnly(night)?.takeIf { window != null }?.let { lines += "              $it" }
            // The edge detail the list leaves out, as on Day detail; the Data card puts it behind "Why?".
            ScienceText.windowWhy(night.window).takeIf { window != null && it.isNotEmpty() }?.let { lines += "  $WHY_PREFIX" + it.joinToString(" ") { s -> whySentence(s) } }
            // v0.9: the still-block / ring-record edges are detail (Day detail, behind "Why?"); the day list keeps the
            // one best estimate with "~" and "±".
            // A night synced before it ended has no time asleep yet: it is not "too much without data".
            if (!ScienceText.provisional(night.window)) {
                ScienceText.asleep(night.asleep, night.window, night.gapsText)?.let { lines += "              $it ○" }
            }
            lines += "  Resting HR: " + ScienceText.restingHr(night.rhr)
            if (hasTemperature) {
                ScienceText.temperature(night.temp)?.let {
                    lines += "  Finger temperature: " + if (it == ScienceText.FIT_HINT) it.replaceFirstChar { c -> c.lowercase() } else it
                }
            }
        }
        // The line already says "Steps", so the count stands without the word.
        lines += "  Steps:      " + stepsAfterLabel(ScienceText.steps(day, cal))
        for ((s, e) in day.gaps) lines += "  " + ScienceText.gap(s, e)
        return lines.joinToString("\n")
    }

    /** The row that holds a day's "Why?" text; the Data card shows it behind a tap, never as a row. */
    const val WHY_PREFIX = "Why: "

    /** True for the "Why?" row of a day. */
    fun whyRow(row: String): Boolean = row.trimStart().startsWith(WHY_PREFIX)

    /** The text behind the day's "Why?". */
    fun whyText(row: String): String = row.trimStart().removePrefix(WHY_PREFIX)

    private fun whySentence(s: String): String = s.replaceFirstChar { it.uppercase() }.let { if (it.endsWith(".")) it else "$it." }

    private val STEPS_WORD = Regex("""^(at least )?(~?[\d,]+) steps( ○| greyed)?(?= |$)""")

    /** "~15,188 steps (ring count)" -> "~15,188 (ring count)"; "no record (…)" unchanged. */
    fun stepsAfterLabel(text: String): String = STEPS_WORD.replace(text) { it.groupValues[1] + it.groupValues[2] + it.groupValues[3] }
}
