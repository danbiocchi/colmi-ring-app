package dev.ringlab.app.ui.calibration

import dev.ringlab.app.science.ReferenceEntryView
import dev.ringlab.app.science.ValidationView
import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.ReferenceInput
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.core.science.Metrics
import java.time.LocalDate

/**
 * The reference readings screen as plain values: stored entries per device,
 * the comparisons as validation cards and the checks of the typed form. Pure; the only reads are in [ReferencesModel.build].
 */

/** [text] "Sat 12 Dec · 54 bpm", [sub] "Resting heart rate · night · typed". */
data class ReferenceEntryRow(val id: Long, val text: String, val sub: String = "")

data class ReferenceDeviceGroup(val device: String, val count: String, val entries: List<ReferenceEntryRow>)

/** One comparison of a ring metric with a reference device. */
data class ComparisonCard(
    val metric: String,
    val title: String,
    /** The sentence of ScienceText.badge: "Checked against" only for a referee device, else "Consistency with". */
    val text: String,
    /** "checked against a reference" or "consistency only", plus "few nights so far" and "not accepted" when so. */
    val tag: String,
    val referee: Boolean,
    val fewNights: Boolean,
)

data class ReferencesView(
    val devices: List<String> = emptyList(),
    val groups: List<ReferenceDeviceGroup> = emptyList(),
    val comparisons: List<ComparisonCard> = emptyList(),
    /** Labels of the metrics no reference device has been compared with yet. */
    val notValidated: List<String> = emptyList(),
    val hasTemperature: Boolean = false,
) {
    fun allText(): List<String> = devices + groups.flatMap { g -> listOf(g.device, g.count) + g.entries.flatMap { listOf(it.text, it.sub) } } +
        comparisons.flatMap { listOf(it.title, it.text, it.tag) } + notValidated
}

object ReferencesModel {
    val KINDS: List<String> = listOf("chest_strap", "logger", "counted", "garmin", "ring", "other")
    const val DEFAULT_KIND = "chest_strap"
    const val DEFAULT_METRIC = Metrics.RHR
    const val DEFAULT_CONTEXT = "night"
    const val TAG_REFEREE = "checked against a reference"
    const val TAG_CONSISTENCY = "consistency only"
    const val FEW_NIGHTS = "few nights so far"
    const val NOT_ACCEPTED = "not accepted"
    const val NO_ENTRIES_TITLE = "No reference readings yet"
    const val NO_ENTRIES_BODY = "Type a reading of another device for a night, or paste a CSV. Until then every value " +
        "of this ring stays marked as not validated."
    const val NEED_DEVICE = "Type the device name."
    const val NEED_DAY = "Type the night as 2026-12-04."
    const val INTRO = "Another device's reading, used only to compare."
    /** While the stored entries are read, say so (as Profile does); never "nothing stored". */
    const val NOT_READ = "Reading…"

    /** The metrics without a comparison, in one line under the validation mark. */
    fun noComparison(labels: List<String>): String =
        "No comparison yet: " + labels.joinToString(", ") { it.replaceFirstChar { c -> c.lowercase() } } + "."

    /** The ring metrics a comparison can exist for, in the order the screen lists the ones without one. */
    private fun comparable(hasTemperature: Boolean): List<String> =
        listOfNotNull(Metrics.RHR, Metrics.SLEEP_TIB, Metrics.STEPS, Metrics.TEMP.takeIf { hasTemperature })

    /** Runs on Dispatchers.IO inside the controller's science section (rememberModel). */
    fun build(src: ScreenSources): ReferencesView = of(
        devices = src.science.references(),
        entries = src.science.referenceEntries(),
        validations = src.science.validations(src.deviceId),
        hasTemperature = src.science.hasTemperature(src.deviceId),
    )

    fun of(devices: List<String>, entries: List<ReferenceEntryView>, validations: List<ValidationView>, hasTemperature: Boolean): ReferencesView {
        val groups = entries.groupBy { it.sourceDevice }.map { (device, rows) ->
            ReferenceDeviceGroup(
                device, if (rows.size == 1) "1 entry" else "${rows.size} entries",
                rows.map { entryRow(it) },
            )
        }
        val compared = validations.map { it.metric }.toSet()
        return ReferencesView(
            devices = (devices + groups.map { it.device }).distinct(),
            groups = groups,
            comparisons = validations.map { card(it) },
            notValidated = comparable(hasTemperature).filter { it !in compared }.map { ScienceText.label(it) },
            hasTemperature = hasTemperature,
        )
    }

    /** The day as on every other screen, the value first; what and how in the line under it. */
    fun entryRow(e: dev.ringlab.app.science.ReferenceEntryView, today: java.time.LocalDate = java.time.LocalDate.now()): ReferenceEntryRow {
        val v = if (e.value == Math.rint(e.value)) e.value.toLong().toString() else String.format(java.util.Locale.ROOT, "%.2f", e.value)
        val how = if (e.provenance == dev.ringlab.core.science.Provenance.EXTERNAL_IMPORT.key) "imported" else "typed"
        return ReferenceEntryRow(
            e.id,
            "${dev.ringlab.app.ui.Formats.dayLabel(e.day, today)} · $v${e.unit?.let { " $it" } ?: ""}",
            "${ScienceText.label(e.metric)} · ${e.context} · $how",
        )
    }

    fun card(v: ValidationView): ComparisonCard = ComparisonCard(
        metric = v.metric,
        title = ScienceText.label(v.metric),
        text = ScienceText.badge(v),
        tag = listOfNotNull(
            if (v.isAccuracy) TAG_REFEREE else TAG_CONSISTENCY,
            FEW_NIGHTS.takeIf { v.fewPairs },
            NOT_ACCEPTED.takeIf { v.accepted == false },
        ).joinToString(" · "),
        referee = v.isAccuracy,
        fewNights = v.fewPairs,
    )

    /** The kind as a label ("logger" shows as "temp logger"); the stored kind id is unchanged. */
    fun kindLabel(kind: String): String = when (kind) {
        "logger" -> "temp logger"
        // Plain names; the stored kind id is unchanged.
        "counted" -> "counted walk"
        "garmin" -> "Garmin"
        else -> kind.replace('_', ' ')
    }

    fun metricLabel(metric: String): String = if (metric == ReferenceInput.RMSSD_MS) "HRV (RMSSD, ms)" else ScienceText.label(metric)

    /** The night as typed (2026-12-04); null when it is not a date. */
    fun day(text: String): LocalDate? = runCatching { LocalDate.parse(text.trim()) }.getOrNull()

    /**
     * Why the typed entry cannot be saved yet, in the order the form is filled in; [valueWhy] is the reason of
     * ReferenceInput.check. A blank value field is not an error until the rest is right: the hint already says what to type.
     */
    fun formReason(device: String, dayText: String, valueText: String, valueWhy: String?): String? = when {
        device.isBlank() -> NEED_DEVICE
        day(dayText) == null -> NEED_DAY
        valueText.isBlank() -> null
        else -> valueWhy
    }

    fun canSave(device: String, dayText: String, value: Double?): Boolean = device.isNotBlank() && day(dayText) != null && value != null

    /** "Paired as: night" for the form, from the one context that pairs for the metric. */
    fun contextLine(metric: String): String = "Context: ${ReferenceInput.context(metric, DEFAULT_CONTEXT)}"

    /** The temperature logger note, shown only for a ring with a temperature sensor. */
    fun tempLoggerNote(): String = ScienceText.TEMP_LOGGER_SHORT

    /** The full logger rule, behind "Why?". */
    fun tempLoggerDetail(): String =
        "Temperature logger (kind logger, metric ${ScienceText.label(Metrics.TEMP)}): ${ScienceText.TEMP_LOGGER_NOTE}"
}
