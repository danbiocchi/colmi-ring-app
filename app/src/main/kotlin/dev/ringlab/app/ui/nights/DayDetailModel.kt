package dev.ringlab.app.ui.nights

import dev.ringlab.app.design.NoteKind
import dev.ringlab.app.design.TimeStretch
import dev.ringlab.app.science.BaselineView
import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.science.TagEffectView
import dev.ringlab.app.ui.Formats
import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.Estimate
import dev.ringlab.app.ui.NightShown
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.TempText
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.TrustModel
import dev.ringlab.app.ui.home.HomeCards
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

/** Which top card a night gets. */
enum class DayState { YELLOW, RED, ANNOTATED, WITHIN, LEARNING, NO_VERDICT, SO_FAR, GAP, NOT_WORKED_OUT }

/** The card at the top of the day detail. [note] set = a coloured note card; [dashed] = an empty-state card. */
data class DayTop(
    val state: DayState,
    val overline: String,
    val title: String,
    val lines: List<String>,
    val note: NoteKind? = null,
    val dashed: Boolean = false,
    /** True when the night bar (time in bed, gaps as no data) belongs inside this card. */
    val showBar: Boolean = false,
    /** Learning progress (have, need) of the calendar colours; null when the card shows none. */
    val learning: Pair<Int, Int>? = null,
)

/** One component of the night: a value with its mark, its words and, when a usual exists, where it sits against it. */
data class DayRow(
    val name: String,
    val mark: TrustMarkKind,
    /** The grade words next to the name ("B · ring estimate"); null for a row without a value. */
    val tag: String?,
    val value: String,
    val note: String?,
    val median: Double? = null,
    val spread: Double? = null,
    val low: Double? = null,
    val high: Double? = low,
    /** The validation words of a row with a value ("Not validated on this ring" or the comparison sentence). */
    val validation: String? = null,
    val validated: Boolean = false,
    /** v0.9: detail behind the row's "Why?" (the ring's record, the still-block disagreement); null for none. */
    val why: String? = null,
) {
    val showBar: Boolean get() = median != null && spread != null && low != null
}

/** One tag behind a night above the usual: what was tagged, on which night, and its own measured effect if reportable. */
data class DayReasonTag(val label: String, val night: String, val effect: String?)

/**
 * The reasons card of a yellow or red night. Tags first; never ranked; never one cause as fact. The face holds the
 * tags, [check] and [notRankedShort]; [notRanked], [common] and [sizes] stand behind its "Why?".
 */
data class DayReasons(
    val title: String,
    val tags: List<DayReasonTag>,
    val noTags: String?,
    val common: String,
    val check: String,
    val notRanked: String,
    val sizes: String,
    val notRankedShort: String = DayDetailModel.NOT_RANKED_SHORT,
) {
    /** What "Why?" opens: the full "not ranked" sentence, the ordinary causes and the study sizes. */
    val detailParts: List<String> get() = listOf(notRanked, common, sizes)
}

/** How many heart-rate readings of the day are greyed, and the words that go with them. A count, never a value. */
data class DayGreyed(val count: String, val words: String)

data class DayDetailView(
    val day: LocalDate,
    val title: String,
    val top: DayTop,
    /** The time in bed on the night axis; null when no window is known. */
    val inBed: TimeStretch?,
    /** Stretches without readings: drawn as no data on the bar, never bridged. */
    val gaps: List<TimeStretch>,
    val gapLines: List<String>,
    val rows: List<DayRow>,
    /** The row that never carries a number: name and "not measurable on this ring". */
    val cannotName: String,
    val cannotText: String,
    /** Heart-rate readings of the day that may be filled in by the ring's software; null when there are none. */
    val greyed: DayGreyed?,
    val reasons: DayReasons?,
    /** v0.14.1: [NightShown.STILL_ONLY] for a window from stillness alone; null otherwise (the reason is the Wake row's "Why?"). */
    val stillOnly: String? = null,
) {
    /** Every sentence of the view, for the claims lint in tests. */
    fun allText(): List<String> = listOf(title, top.overline, top.title) + top.lines + gapLines + listOfNotNull(stillOnly) +
        rows.flatMap { listOfNotNull(it.name, it.tag, it.value, it.note, it.validation) } + listOf(cannotName, cannotText) + listOfNotNull(greyed?.count, greyed?.words) +
        (reasons?.let { r ->
            listOf(r.title, r.common, r.check, r.notRanked, r.notRankedShort, r.sizes) + listOfNotNull(r.noTags) +
                r.tags.flatMap { listOfNotNull(it.label, it.night, it.effect) }
        } ?: emptyList())
}

/**
 * The detail of the night that ends on a day. Pure apart from the facade's reads.
 * Every number keeps its mark; a night without data stays a visible gap; causes are listed, never ranked.
 */
object DayDetailModel {
    const val NOTHING_FILLED = "Gaps are not filled in. Not used for trends or your usual."
    const val NOTHING_FILLED_SHORT = "Gaps are not filled in."
    const val NO_VERDICT = "Not judged: needs a confirmed sleep window and enough readings"
    const val NOT_JUDGED = "Not judged"
    const val NO_DATA_TITLE = "No data"
    const val THIS_NIGHT = "This night"
    const val COMMON_CAUSES = "Common ordinary causes: alcohol, a late meal, hard training, short sleep, travel, a warm room."
    /** An overline has at most 4 words; the tag rows come first, so the title need not say it. */
    const val REASONS_TITLE = "Possible reasons"
    const val NOT_RANKED = "Not ranked: the ring cannot tell which of these it was, or whether it was something else."
    /** The card face keeps both caveats of [NOT_RANKED] in short: no ranking, and it may be something else. */
    const val NOT_RANKED_SHORT = "Not ranked: it may be none of these."
    const val NO_TAGS = "No tags on this night or the 2 nights before."
    const val NO_RELIABLE = "no reliable reading"
    const val NO_VALUE = "–"
    const val OXYGEN = "Oxygen saturation"

    /** "Night to Fri 4 Dec" */
    fun title(day: LocalDate): String = "Night to ${CalendarModel.dayLabel(day)}"

    fun build(src: ScreenSources, day: LocalDate): DayDetailView = build(src.science, src.deviceId, day)

    fun build(f: ScienceFacade, deviceId: Long, day: LocalDate): DayDetailView {
        val hasTemp = f.hasTemperature(deviceId)
        val coloured = f.gates(deviceId).any { it.gate == CalendarModel.FLAG_GATE && it.passed }
        val n = f.night(deviceId, day)
        val state = state(n, coloured)
        val reasons = if (state == DayState.YELLOW || state == DayState.RED) {
            val recent = (0L..2L).flatMap { back -> f.tagsOn(day.minusDays(back)).map { Triple(it.first, it.second, back.toInt()) } }
            reasons(recent, f.tagEffects(deviceId))
        } else {
            null
        }
        return build(n, state, coloured, hasTemp, f.day(deviceId, day), reasons)
    }

    fun build(stored: NightReport, state: DayState, coloured: Boolean, hasTemp: Boolean, dayReport: DayReport?, reasons: DayReasons?): DayDetailView {
        // v0.14.1: the gaps of the window shown (clipped to it; on the axis when there is no window), each named once;
        // a gap that touches an edge from outside is one edge note; time asleep fits in the window (NightShown).
        val n = NightShown.of(stored)
        val gaps = NightShown.onAxis(n.gapsText).map { TimeStretch(it.first, it.second) }
        val windowed = NightShown.window(n) != null
        return DayDetailView(
            day = n.day,
            title = title(n.day),
            top = top(n, state, coloured, hasTemp),
            inBed = inBed(n),
            // A night without data and without stored gap times is no data over the whole axis: nothing is known of it.
            gaps = if (state == DayState.GAP && gaps.isEmpty()) listOf(TimeStretch("21:00", "09:00")) else gaps,
            // A gap that crosses an edge is one edge note, whole; the bar draws its part inside the window.
            gapLines = NightShown.listedGaps(stored).map { if (windowed) ScienceText.gap(it.first, it.second) else gapLine(it.first, it.second) } +
                NightShown.edgeGapLines(stored),
            stillOnly = NightShown.stillOnly(stored),
            rows = rows(n, state, hasTemp),
            cannotName = OXYGEN,
            cannotText = ScienceText.NOT_MEASURABLE,
            greyed = greyed(dayReport),
            reasons = reasons,
        )
    }

    fun state(n: NightReport, coloured: Boolean): DayState = when {
        !n.hasData && n.window == null -> DayState.NOT_WORKED_OUT
        !n.hasData -> DayState.GAP
        ScienceText.provisional(n.window) -> DayState.SO_FAR
        n.flag == NightFlag.ANNOTATED -> DayState.ANNOTATED
        n.flag == NightFlag.NO_DATA -> DayState.NO_VERDICT
        n.flag == NightFlag.LEARNING || !coloured -> DayState.LEARNING
        n.flag == NightFlag.YELLOW -> DayState.YELLOW
        n.flag == NightFlag.RED -> DayState.RED
        else -> DayState.WITHIN
    }

    private fun inBed(n: NightReport): TimeStretch? {
        val w = n.window ?: return null
        if (!n.hasData || w.status == MetricStatus.NO_DATA) return null
        val onset = ScienceText.clockText(w.detail["onset"]) ?: return null
        val wake = ScienceText.clockText(w.detail["wake"]) ?: return null
        return TimeStretch(onset, wake)
    }

    // ---------------------------------------------------------------- top card

    /** The app's own detail lines of the night (delta, run of nights, signals moving the same way), without tags and causes. */
    private fun flagLines(n: NightReport, coloured: Boolean, hasTemp: Boolean): List<String> =
        HealthModel.cell(n, coloured, hasTemp).detail.drop(1)
            .filterNot { it.startsWith("tags: ") || it.startsWith("Common ordinary causes") }

    private fun compared(n: NightReport): List<String> =
        ScienceText.usualNights(n.flagDetail)?.takeIf { it > 0 }
            ?.let { listOf("Your usual from $it nights.") } ?: emptyList()

    /**
     * The delta line of a yellow or red card is a ring number, so it carries the estimate mark of the
     * resting-heart-rate value (v0.9: "~+8 bpm vs your usual"), as the row below does.
     * The Calendar day row uses the same step, so the same number carries the same words there.
     */
    internal fun graded(lines: List<String>, n: NightReport): List<String> {
        val r = n.rhr?.takeIf { it.value != null && it.status == MetricStatus.OK } ?: return lines
        // v0.9: the delta of a ring number carries "~" ("~+8 bpm vs your usual"); the grade words are the row's mark.
        if (!Estimate.isEstimate(mark(r))) return lines
        return lines.map { if (DELTA_LINE.containsMatchIn(it)) Estimate.approx(it) else it }
    }

    /**
     * Card face limit of 30 words: on the yellow and red card the size of the usual joins the delta
     * line ("~+8 bpm vs your usual · usual from 41 nights", within the row limit) instead
     * of a line of its own. Without a delta line it stays its own line. No word of meaning is lost.
     */
    private fun withUsual(lines: List<String>, n: NightReport): List<String> {
        val nights = ScienceText.usualNights(n.flagDetail)?.takeIf { it > 0 } ?: return lines
        val i = lines.indexOfFirst { DELTA_LINE.containsMatchIn(it) }
        if (i < 0) return lines + compared(n)
        return lines.toMutableList().also { it[i] = it[i] + " · usual from $nights nights" }
    }

    fun top(n: NightReport, state: DayState, coloured: Boolean, hasTemp: Boolean): DayTop = when (state) {
        DayState.YELLOW -> DayTop(
            state, "Above your usual", "Resting heart rate above your usual",
            withUsual(graded(flagLines(n, coloured, hasTemp), n), n), note = NoteKind.WARN,
        )
        DayState.RED -> DayTop(
            state, "Above your usual", "Second night above your usual",
            withUsual(graded(flagLines(n, coloured, hasTemp), n), n), note = NoteKind.ALERT,
        )
        DayState.ANNOTATED -> DayTop(
            state, "Noted, not coloured", "Illness or vaccination noted",
            flagLines(n, coloured, hasTemp) + compared(n),
        )
        // The resting-heart-rate row below shows the delta with its band; the card does not repeat it.
        DayState.WITHIN -> DayTop(state, THIS_NIGHT, "Within your usual", flagLines(n, coloured, hasTemp).filterNot { DELTA_LINE.containsMatchIn(it) } + compared(n))
        DayState.LEARNING -> {
            val have = n.flagDetail["baselineNights"]?.toIntOrNull() ?: 0
            val need = n.flagDetail["needNights"]?.toIntOrNull() ?: 30
            DayTop(
                state, "Learning your usual", TrustModel.progressWords(have, need),
                // A row below may already show a provisional usual: it is for orientation, not a verdict.
                listOf("No night is marked unusual until $need nights count. A provisional usual is only a guide."),
                learning = have to need,
            )
        }
        // The overline does not contradict the bar; the reason is the sub line.
        DayState.NO_VERDICT -> DayTop(
            state, THIS_NIGHT, NOT_JUDGED,
            // "Gaps are not filled in." only when the night has a gap.
            listOf(NO_VERDICT.substringAfter(": ").replaceFirstChar { it.uppercase() } + ".") +
                (if (n.gapsText.isNotEmpty()) listOf(NOTHING_FILLED_SHORT) else emptyList()),
            dashed = true, showBar = true,
        )
        DayState.SO_FAR -> DayTop(
            state, "Night so far", "Night not finished",
            listOf(ScienceText.NIGHT_SO_FAR, "The values so far are shown without a comparison to your usual."),
            dashed = true, showBar = true,
        )
        // One overline for every night; the title says there is no data.
        DayState.GAP -> DayTop(
            state, THIS_NIGHT, NO_DATA_TITLE,
            n.gapsText.map { gapLine(it.first, it.second) } + NOTHING_FILLED, dashed = true, showBar = true,
        )
        DayState.NOT_WORKED_OUT -> DayTop(
            state, THIS_NIGHT, "Not worked out yet", listOf(ScienceText.NOT_WORKED_OUT_SHORT), dashed = true,
        )
    }

    // ---------------------------------------------------------------- component rows

    private fun mark(m: MetricView): TrustMarkKind {
        val k = TrustModel.markOf(m.grade, m.provenance)
        // A shown value never goes without a mark: with no stored provenance it reads as a rough estimate.
        return if (k == TrustMarkKind.NONE) TrustMarkKind.HOLLOW else k
    }

    private fun badge(m: MetricView): String =
        if (TrustModel.markOf(m.grade, m.provenance) == TrustMarkKind.NONE) TrustModel.badgeText(null, dev.ringlab.core.science.Provenance.RING_REPORTED)
        else TrustModel.badgeText(m.grade, m.provenance)

    private fun signed(x: Double, digits: Int): String {
        val v = if (digits == 0) ScienceText.d0(x) else ScienceText.d1(x)
        return (if (x > 0 && v != "0" && v != "0.0") "+" else "") + v
    }

    /** "your usual 54 bpm ±2 (provisional, 19 nights)"; the learning words while there is no usual; null without a baseline. */
    fun usualText(metric: String, b: BaselineView?, fallbackNights: Int? = null): String? {
        if (b == null) return fallbackNights?.let { ScienceText.usualWords(metric, null, it) }
        val median = b.median
        if (b.state == BaselineState.NONE || median == null) return ScienceText.baselineWords(BaselineState.NONE, b.nights)
        val spread = b.robustSd?.takeIf { it > 0.0 }?.let { " ±" + ScienceText.spreadText(metric, it) } ?: ""
        val provisional = if (b.state == BaselineState.PROVISIONAL) " (provisional, ${b.nights} nights)" else ""
        return "your usual ${ScienceText.value(metric, median)}$spread$provisional"
    }

    private fun usable(b: BaselineView?): BaselineView? = b?.takeIf { it.state != BaselineState.NONE && it.median != null }

    fun rows(n: NightReport, state: DayState, hasTemp: Boolean): List<DayRow> {
        if (state == DayState.NOT_WORKED_OUT) {
            return listOf(DayRow(ScienceText.label(Metrics.RHR), TrustMarkKind.NONE, null, NO_VALUE, ScienceText.NOT_WORKED_OUT_SHORT))
        }
        // A night without data says "No data" once, in the top card; no row repeats it.
        if (state == DayState.GAP) return emptyList()
        val out = mutableListOf(rhrRow(n))
        asleepRow(n, state)?.let { out += it }
        out += windowRows(n, state)
        // A night that has not ended is never placed against the usual: its rows carry no bar.
        if (hasTemp) tempRow(n)?.let { out += if (state == DayState.SO_FAR) it.copy(median = null, spread = null, low = null, high = null) else it }
        return out
    }

    fun rhrRow(n: NightReport): DayRow {
        val name = ScienceText.label(Metrics.RHR)
        val r = n.rhr
        if (r == null || r.status == MetricStatus.NO_DATA) return DayRow(name, TrustMarkKind.NONE, null, TrustModel.NO_DATA_WORDS, r?.reason)
        val count = r.n ?: 0
        val value = r.value
        if (ScienceText.provisional(r) && value != null) {
            return DayRow(name, mark(r), badge(r), "so far ~${ScienceText.value(Metrics.RHR, value)}", "$count readings; ${ScienceText.NIGHT_SO_FAR}")
        }
        if (r.status != MetricStatus.OK || value == null) {
            return DayRow(name, TrustMarkKind.NONE, null, NO_RELIABLE, ScienceText.insufficient(count, 6).substringAfter(": "))
        }
        val b = usable(r.baseline)
        val coverage = ScienceText.expectedOf(r)?.let { ScienceText.coverage(count, it) } ?: "$count readings"
        // "+7 vs your usual 55 ±1": a signed whole number, "+0" for no difference (never a bare "0 bpm").
        val deviation = b?.let { r.baseline?.deviation }
        val usual = if (b != null && deviation != null) {
            val spread = b.robustSd?.takeIf { it > 0.0 }?.let { " ±" + ScienceText.spreadText(Metrics.RHR, it) } ?: ""
            val provisional = if (b.state == BaselineState.PROVISIONAL) " (provisional, ${b.nights} nights)" else ""
            // The delta carries "~" as on the card above ("~+8 vs your usual 55 ±1").
            "${Estimate.tildeFor(mark(r))}${Formats.signedWhole(deviation)} vs your usual ${ScienceText.d0(b.median!!)}$spread$provisional"
        } else {
            usualText(Metrics.RHR, r.baseline, ScienceText.usualNights(n.flagDetail))
        }
        val note = listOfNotNull(usual, coverage).joinToString(" · ")
        return DayRow(
            name, mark(r), badge(r), ScienceText.value(Metrics.RHR, value), note, b?.median, b?.robustSd?.takeIf { it > 0.0 }, b?.let { value },
            validation = ScienceText.badge(r.validation), validated = r.validation != null,
        )
    }

    /** Time asleep: always a range and a rough estimate; no usual and no verdict for it. Absent while the night is not finished. */
    fun asleepRow(stored: NightReport, state: DayState): DayRow? {
        // v0.14.1: within the shown window; the gaps are named once, under the bar, not again in this row.
        val n = NightShown.of(stored)
        val a = n.asleep ?: return null
        if (state == DayState.SO_FAR) return null
        val text = ScienceText.asleep(a, n.window, emptyList()) ?: return null
        val name = ScienceText.label(Metrics.SLEEP_ASLEEP)
        val high = a.value
        val low = a.value2
        if (a.status != MetricStatus.OK || high == null || low == null) return DayRow(name, TrustMarkKind.NONE, null, NO_RELIABLE, text)
        val range = "${ScienceText.duration(low.roundToInt())}–${ScienceText.duration(high.roundToInt())}"
        // The hollow mark says "rough estimate"; the note keeps only what it adds ("of the 5 h with data", gaps).
        val rest = HomeCards.asleepFace(text).removePrefix("asleep ").removePrefix(Estimate.TILDE).removePrefix(range).trim()
            .removePrefix("(").replaceFirst(")", "").trim().removePrefix(";").trim()
        return DayRow(
            name, TrustMarkKind.HOLLOW, TrustModel.badgeText(Grade.C, Provenance.RING_REPORTED), range, rest.ifBlank { null },
            validation = ScienceText.badge(a.validation), validated = a.validation != null,
        )
    }

    /** "±30 min": how far the edge of the window can be off (v0.9: the source is behind "Why?"). Null when not known. */
    private fun edgeNote(w: MetricView, key: String): String? =
        Estimate.spread(w.detail[key]?.toDoubleOrNull()?.roundToInt())

    /**
     * What the Bedtime and Wake rows leave out, as one text: "Bedtime and wake follow the ring's own sleep
     * record, which the app has not checked. Bedtime: still from 21:00; ring's record starts 23:06. Wake: …". Null
     * when there is nothing more to say.
     */
    internal fun edgesWhy(w: MetricView): String? = listOfNotNull(
        // v0.14.1: why a window from stillness alone may be further off than its "±".
        NightShown.STILL_ONLY_WHY.takeIf { NightShown.stillOnlyWindow(w) },
        ScienceText.RING_RECORD_WHY.takeIf { ScienceText.fromRingRecord(w) },
    )
        .plus(ScienceText.edgeDisagreementNamed(w).map { "$it." })
        .joinToString(" ").ifEmpty { null }

    /** Bedtime, wake time and time in bed from the night's sleep window. */
    fun windowRows(n: NightReport, state: DayState): List<DayRow> {
        val w = n.window ?: return emptyList()
        val sentence = ScienceText.sleepWindow(w)
        if (w.status == MetricStatus.NO_DATA || sentence == null) {
            return listOf(DayRow(ScienceText.label(Metrics.SLEEP_TIB), TrustMarkKind.NONE, null, "no sleep window found", w.reason))
        }
        val onset = ScienceText.clockText(w.detail["onset"]) ?: return emptyList()
        val wake = ScienceText.clockText(w.detail["wake"]) ?: return emptyList()
        val soFar = state == DayState.SO_FAR
        val m = mark(w)
        val tag = badge(w)
        // A night that has not ended is not validated yet: no badge until it is finished (as on Home).
        val validation = if (soFar) null else ScienceText.badge(w.validation)
        val validated = !soFar && w.validation != null
        val out = mutableListOf(
            // v0.9: "~23:06" and "±30 min" on the face; the ring's record and any disagreement behind the row's "Why?".
            DayRow(
                ScienceText.label(Metrics.SLEEP_ONSET), m, tag, if (soFar) "so far ~$onset" else onset,
                if (soFar) ScienceText.NIGHT_SO_FAR else edgeNote(w, "onsetUnc"),
                validation = validation, validated = validated,
            ),
            // One "Why?" for both edges, under the Wake row: the ring's record and both edge lines.
            DayRow(
                ScienceText.label(Metrics.SLEEP_WAKE), m, tag, if (soFar) "so far ~$wake" else wake,
                if (soFar) ScienceText.NIGHT_SO_FAR else edgeNote(w, "wakeUnc"),
                validation = validation, validated = validated,
                why = if (soFar) null else edgesWhy(w),
            ),
        )
        val minutes = w.value
        if (minutes != null) {
            val b = if (soFar) null else usable(w.baseline)
            // The Bedtime and Wake rows say "about", ± and the record; this row gives the span and the usual.
            val note = if (soFar) sentence
            else (listOf("${Estimate.tildeFor(m)}$onset–$wake") + listOfNotNull(usualText(Metrics.SLEEP_TIB, w.baseline))).joinToString(" · ")
            val value = ScienceText.duration(minutes.roundToInt())
            out += DayRow(
                ScienceText.label(Metrics.SLEEP_TIB), m, tag, if (soFar) "so far ~$value" else value, note,
                b?.median, b?.robustSd?.takeIf { it > 0.0 }, b?.let { minutes },
                validation = validation, validated = validated,
            )
        }
        return out
    }

    /** Finger temperature as a deviation from the usual; never an absolute value. Null when the night has no temperature view. */
    fun tempRow(n: NightReport): DayRow? {
        val t = n.temp ?: return null
        val name = ScienceText.label(Metrics.TEMP)
        val sentence = ScienceText.temperature(t) ?: return DayRow(name, TrustMarkKind.NONE, null, TrustModel.NO_DATA_WORDS, t.reason)
        // The value says "no reliable reading"; the line under it gives only the reason.
        if (t.status != MetricStatus.OK || t.detail["fitHint"] == "true") {
            return DayRow(name, TrustMarkKind.NONE, null, NO_RELIABLE, sentence.removePrefix("$NO_RELIABLE: ").takeIf { it != NO_RELIABLE })
        }
        val b = usable(t.baseline)
        val deviation = b?.deviation
        if (b == null || deviation == null) return DayRow(name, mark(t), badge(t), NO_VALUE, sentence)
        // Inside the band the row says so and shows no number; outside it the signed deviation
        // always stands with its band. The band is the one the sentence under the value uses.
        val band = TempText.band(t)
        return DayRow(
            name, mark(t), badge(t), TempText.deviation(deviation, band), sentence,
            b.median, band.takeIf { it > 0.0 }, t.value,
            validation = ScienceText.badge(t.validation), validated = t.validation != null,
        )
    }

    /** "+2 bpm vs your usual": the delta line of the flag detail. */
    private val DELTA_LINE = Regex("""^~?[+\-−]?\d+(\.\d+)? bpm vs your usual""")

    private const val AXIS_START = 21 * 60
    private const val AXIS_END = 9 * 60 + 1440

    /**
     * The gap line as the night axis (21:00 to 09:00) draws it: a gap that covers the whole axis is "no
     * readings this night"; a gap that runs past either end is clipped to it. Times the line cannot read pass as given.
     */
    fun gapLine(start: String, end: String): String {
        val s = ScienceText.minutesOf(start)
        val e = ScienceText.minutesOf(end)
        if (s == null || e == null) return ScienceText.gap(start, end)
        val sN = if (s < 12 * 60) s + 1440 else s
        var eN = if (e < 12 * 60) e + 1440 else e
        if (eN <= sN) eN += 1440
        if (sN <= AXIS_START && eN >= AXIS_END) return NO_READINGS_NIGHT
        // v0.14.1: a gap wholly off the axis is not clipped into a backwards stretch ("11:20–09:00"): it passes as given.
        if (eN <= AXIS_START || sN >= AXIS_END) return ScienceText.gap(start, end)
        val from = if (sN < AXIS_START) "21:00" else start
        val to = if (eN > AXIS_END) "09:00" else end
        return ScienceText.gap(from, to)
    }

    const val NO_READINGS_NIGHT = "no readings this night"

    // ---------------------------------------------------------------- greyed readings, reasons

    /** v0.9: what the greyed row shows on its face ("not in trends"); the rest of [DayGreyed.words] is behind "Why?". */
    fun greyedFace(words: String): String = words.substringAfterLast(" · ")

    /** The words behind the greyed row's "Why?": "May be filled in by the ring's software." */
    fun greyedWhy(words: String): String = words.substringBefore(" · ").replaceFirstChar { it.uppercase() }.trimEnd('.') + "."

    /** "13 of 104 heart-rate readings of this day greyed" + "may be filled in by the ring's software. Kept out of trends." */
    fun greyed(d: DayReport?): DayGreyed? {
        if (d == null || d.hrFlagged <= 0) return null
        return DayGreyed(
            "${d.hrFlagged} of ${d.hrCount + d.hrFlagged} heart-rate readings greyed",
            // The reader learns here too that greyed readings do not feed the trends.
            "${TrustModel.GREYED_WORDS} · ${HomeCards.NOT_IN_TRENDS}",
        )
    }

    private fun nightWords(back: Int): String = when (back) {
        0 -> "this night"
        1 -> "the night before"
        else -> "$back nights before"
    }

    /**
     * The reasons card. [recent]: tag, value and how many nights back (0..2). The tags come
     * first, each with its own reportable effect on resting heart rate; then the ordinary causes. Nothing is ranked.
     */
    fun reasons(recent: List<Triple<String, Double?, Int>>, effects: List<TagEffectView>): DayReasons {
        val rhr = effects.filter { it.metric == Metrics.RHR }
        val tags = recent.sortedBy { it.third }.distinctBy { it.first }.map { (tag, value, back) ->
            DayReasonTag(
                HealthModel.tagText(tag, value).replaceFirstChar { it.titlecase(Locale.ROOT) },
                "tagged on ${nightWords(back)}",
                rhr.firstOrNull { it.tag == tag }?.let { ScienceText.tagEffect(it) },
            )
        }
        return DayReasons(
            title = REASONS_TITLE,
            tags = tags,
            noTags = if (tags.isEmpty()) NO_TAGS else null,
            common = COMMON_CAUSES,
            // The tag rows above already name the tags, so no "You tagged …" lead.
            check = ScienceText.possibleReasons(recent.map { it.first }, lead = false),
            notRanked = NOT_RANKED,
            sizes = ScienceText.REASON_SIZES,
        )
    }
}
