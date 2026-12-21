package dev.ringlab.app.ui

import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Provenance

/** How filled the mark next to a number is: the fill shows how far to trust the number. */
enum class TrustMarkKind { SOLID, HALF, HOLLOW, DASHED, NONE }

/**
 * One row of the legend "How far to trust a number". [mark] null = the no-data box (the ring-with-slash pattern), unless [sample] is
 * set: then the mono [sample] text stands in the mark's place ("~ ±", the grade letters), or the quiet validation
 * chip's icon when [sample] is empty (the validation key).
 */
data class TrustLegendRow(val mark: TrustMarkKind?, val title: String, val text: String, val sample: String? = null)

/**
 * Stored grade and provenance -> the mark and the badge words. Pure. A number is never drawn more trustworthy than
 * its stored grade and provenance: SOLID needs both "computed by the app" and grade A.
 */
object TrustModel {
    const val GREYED_WORDS = "may be filled in by the ring's software"
    const val VENDOR_WORDS = "made up by the ring's software"
    /** Firmware 1.0 HRV, stress and SpO2 (Provenance.RING_NOT_VALIDATED): not made up, not validated, not used. */
    const val NOT_VALIDATED_WORDS = "ring value, not validated, not used"
    const val NO_DATA_WORDS = "no data"
    /**
     * v0.10: the words of the no-data pattern (a ring with a slash, repeated), for screen readers and the legend. The
     * app cannot always tell "not worn" from "not connected", so the pattern says only that the ring gave no data here;
     * the possible reasons stay behind "Why no readings?".
     */
    const val NO_RING_DATA_WORDS = "No ring data here"
    /** A sleep bar with data and a gap (the gap lines under it say where). */
    const val PART_NO_RING_DATA_WORDS = "Part of the night has no ring data"

    /** A chart's gap columns for screen readers: "1 day with no ring data", "2 days with no ring data". */
    fun noRingDataDays(n: Int): String = if (n == 1) "1 day with no ring data" else "$n days with no ring data"

    const val NO_RING_DATA_TITLE = "Crossed rings"

    fun markOf(grade: Grade?, provenance: Provenance?): TrustMarkKind = when (provenance) {
        null, Provenance.NO_DATA -> TrustMarkKind.NONE
        // RING_NOT_VALIDATED (firmware 1.0): kept out like a made-up value; its words say why.
        Provenance.LIKELY_SUBSTITUTED, Provenance.VENDOR_SYNTHETIC, Provenance.RING_NOT_VALIDATED -> TrustMarkKind.DASHED
        // Not the ring's own numbers (a reference device, the user's entry): they carry words, not a ring mark.
        Provenance.EXTERNAL_IMPORT, Provenance.USER_ENTERED -> TrustMarkKind.NONE
        Provenance.APP_COMPUTED -> when (grade) {
            Grade.A -> TrustMarkKind.SOLID
            Grade.B -> TrustMarkKind.HALF
            Grade.C, null -> TrustMarkKind.HOLLOW
            Grade.X -> TrustMarkKind.DASHED
        }
        Provenance.RING_REPORTED -> when (grade) {
            // A ring estimate is never solid, whatever grade it was stored with.
            Grade.A, Grade.B -> TrustMarkKind.HALF
            Grade.C, null -> TrustMarkKind.HOLLOW
            Grade.X -> TrustMarkKind.DASHED
        }
    }

    /**
     * The words of the grade chip next to a value: where the value comes from and how far to trust it.
     * No grade letter on a card face: the drawn mark carries the grade; the
     * letters stay in the legend, the Data raw rows and the Ring detail tables ([gradeLetter]).
     */
    fun badgeText(grade: Grade?, provenance: Provenance?): String = when (provenance) {
        null, Provenance.NO_DATA -> NO_DATA_WORDS
        Provenance.LIKELY_SUBSTITUTED -> GREYED_WORDS
        Provenance.VENDOR_SYNTHETIC -> VENDOR_WORDS
        Provenance.RING_NOT_VALIDATED -> NOT_VALIDATED_WORDS
        Provenance.EXTERNAL_IMPORT -> "from another device"
        Provenance.USER_ENTERED -> "entered by you"
        Provenance.APP_COMPUTED -> when (grade) {
            Grade.A, Grade.B -> "computed by the app"
            Grade.C, null -> "rough estimate"
            Grade.X -> GREYED_WORDS
        }
        Provenance.RING_REPORTED -> when (grade) {
            Grade.A, Grade.B -> "ring estimate"
            Grade.C, null -> "rough estimate"
            Grade.X -> GREYED_WORDS
        }
    }

    /** The grade letter for tables and the legend key: "A", "B", "C", "X"; "" for no data and outside values. */
    fun gradeLetter(grade: Grade?, provenance: Provenance?): String = when (provenance) {
        null, Provenance.NO_DATA, Provenance.EXTERNAL_IMPORT, Provenance.USER_ENTERED -> ""
        Provenance.LIKELY_SUBSTITUTED, Provenance.VENDOR_SYNTHETIC, Provenance.RING_NOT_VALIDATED -> "X"
        else -> when (grade) {
            Grade.A -> "A"
            Grade.B -> "B"
            Grade.C, null -> "C"
            Grade.X -> "X"
        }
    }

    /** What a mark stands for, in words (read out by screen readers, shown in the legend). */
    fun markWords(mark: TrustMarkKind): String = when (mark) {
        TrustMarkKind.SOLID -> "computed by the app"
        TrustMarkKind.HALF -> "ring estimate"
        TrustMarkKind.HOLLOW -> "rough estimate"
        TrustMarkKind.DASHED -> GREYED_WORDS
        TrustMarkKind.NONE -> NO_DATA_WORDS
    }

    /** Learning progress in words: "9 of 14 nights". [have] is never shown above [need]. */
    fun progressWords(have: Int, need: Int, unit: String = "nights"): String =
        "${have.coerceIn(0, need.coerceAtLeast(0))} of $need $unit"

    /** True when the value must be drawn greyed and struck through and kept out of every trend. */
    fun greyed(grade: Grade?, provenance: Provenance?): Boolean = markOf(grade, provenance) == TrustMarkKind.DASHED

    /**
     * The legend of the marks: the only place that explains the marks, the
     * typed marks, the grade letters and the validation words.
     */
    val LEGEND: List<TrustLegendRow> = listOf(
        // v0.9: the one place that explains the estimate notation (ui/Estimate.kt).
        TrustLegendRow(null, Estimate.LEGEND_TITLE, Estimate.LEGEND_TEXT, sample = "~ ±"),
        TrustLegendRow(TrustMarkKind.SOLID, "Solid", "computed by the app · none yet on this ring"),
        TrustLegendRow(TrustMarkKind.HALF, "Half", "ring estimate · e.g. resting heart rate on a good night"),
        TrustLegendRow(
            TrustMarkKind.HOLLOW, "Hollow ○",
            // A list row of 12 words at most.
            "rough estimate, wider ± · e.g. time asleep, energy",
        ),
        TrustLegendRow(TrustMarkKind.DASHED, "Dashed, struck through", "$GREYED_WORDS · not used in trends"),
        // v0.10: the no-data pattern (a ring with a slash, repeated) instead of the dotted outline.
        TrustLegendRow(null, NO_RING_DATA_TITLE, "no ring data here"),
        TrustLegendRow(null, "Letters", "A solid · B half · C hollow · X dashed", sample = "ABCX"),
        TrustLegendRow(null, ScienceText.NOT_VALIDATED, "not yet compared with another device", sample = ""),
    )

    /**
     * v0.9: the first-run legend leaves out the grade letters (they stand only on the Data screen's raw rows; the full
     * legend under "What the marks mean" keeps them), so the new "~ and ±" row costs no words there.
     */
    val FIRST_RUN_LEGEND: List<TrustLegendRow> = LEGEND.filter { it.sample != "ABCX" }
        // On the first run there is no usual yet, so "±" keeps its short key there (word ceiling of the step).
        .map { if (it.title == Estimate.LEGEND_TITLE) it.copy(text = Estimate.LEGEND_TEXT_FIRST_RUN) else it }
}
