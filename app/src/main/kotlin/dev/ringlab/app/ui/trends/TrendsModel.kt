package dev.ringlab.app.ui.trends

import dev.ringlab.app.science.ChangeView
import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.science.TimingView
import dev.ringlab.app.ui.NightShown
import dev.ringlab.app.ui.NoteGlyph
import dev.ringlab.app.ui.NoteGlyphs
import dev.ringlab.app.ui.GateFormat
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.TempText
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.TrustModel
import dev.ringlab.app.ui.trends.TrendsSupport.DASH
import dev.ringlab.app.ui.trends.TrendsSupport.safe
import dev.ringlab.core.science.BaselineCalc
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import kotlin.math.roundToInt

/** Where a tap on a trend row leads. */
enum class TrendOpens { METRIC, PROFILE }

/**
 * One row of the trends list (T1). [median], [spread] and [low]..[high] place the marker on the usual bar; all null
 * = no usual yet, the bar stays empty. [learning] = the usual of this metric is still being learned.
 */
data class TrendRowModel(
    val metric: String,
    val name: String,
    val mark: TrustMarkKind,
    val tag: String?,
    val value: String,
    val note: String,
    val median: Double? = null,
    val spread: Double? = null,
    val low: Double? = null,
    val high: Double? = low,
    val showBar: Boolean = true,
    val learning: Boolean = false,
    val opens: TrendOpens = TrendOpens.METRIC,
    /** What stands behind "Why?" under the row (the full need of a locked timing value); null = no Why. */
    val why: String? = null,
)

/** The HRV and breathing-rate row: locked behind the 25 Hz raw capture gate. [detail]: the full gate texts behind "Why?". */
data class TrendLocked(val title: String, val text: String, val locked: Boolean, val detail: String? = null)

/** Health → Trends (T1), as plain values built off the main thread. */
data class TrendsView(
    val intro: String,
    val headerLeft: String,
    val headerRight: String,
    /** Set while the trends gate has not passed: nothing is compared yet. */
    val learning: TrendLearning?,
    /** The metrics the engine compares with the usual. */
    val rows: List<TrendRowModel>,
    /** Rows without a usual band: time asleep, sleep timing, energy. */
    val extra: List<TrendRowModel>,
    val locked: TrendLocked,
    val limitsTitle: String,
    val limitsSub: String,
) {
    /** The "trend only" key stands only when a row shows the glyph. */
    fun trendKey(): Boolean = (rows + extra).any { NoteGlyphs.of(it.note) == NoteGlyph.TREND_ONLY }

    /** The validation chip stands only when a row shows a value. */
    fun anyValue(): Boolean = (rows + extra).any { it.value != TrendsSupport.DASH }

    /** Every sentence of the view, for the claims lint in tests. */
    fun allText(): List<String> = listOf(intro, headerLeft, headerRight, locked.title, locked.text, limitsTitle, limitsSub) +
        listOfNotNull(TrendsModel.TREND_KEY.takeIf { trendKey() }) +
        listOfNotNull(learning?.title, learning?.body) +
        (rows + extra).flatMap { listOfNotNull(it.name, it.tag, it.value, it.note) }
}

/**
 * Builds [TrendsView] from the science facade. Pure apart from the facade's reads, so it runs inside
 * RingController.readModel (Dispatchers.IO). Every comparison sentence is ScienceText.change: while the usual is
 * provisional it says "too early to say", for a grade C metric "trend only"; nothing here judges a value itself.
 */
object TrendsModel {
    /** v0.9: the validation mark is the quiet chip under this line. */
    const val INTRO = "Compared with your own usual."
    /**
     * The key of the "trend only" glyph (a small chart, not an arrow), drawn after the glyph and only
     * when a row shows it.
     */
    const val TREND_KEY = "= trend only, not judged."
    /** No column header; each row's sub line names its own span ("7-night average", "yesterday", ...). */
    const val HEADER_LEFT = ""
    const val HEADER_RIGHT = ""
    const val LOCKED_TITLE = "HRV and breathing rate"
    const val LIMITS_TITLE = "Limits of this ring"
    const val LIMITS_SUB = "what it cannot measure · locked"
    const val LEGEND_TITLE = "What the marks mean"
    const val LEGEND_SUB = "How far to trust each number"
    const val ASLEEP_NOTE = "last night · not compared with a usual"
    /** v0.14.1: what a time asleep capped at last night's shown window adds where the window is not on the same card. */
    const val WITHIN_SLEEP_WINDOW = "range within its sleep window"
    const val TIMING_NAME = "Sleep timing"
    const val EMPTY_TITLE = "Nothing to show yet"
    const val EMPTY_BODY = "Connect the ring and sync to see trends."
    const val NOT_COMPUTED_YET = "this app version does not work these out yet"
    const val ENERGY_WHY = "Why?"
    const val MID_NAME = "Middle of sleep"
    const val SRI_NAME = "Sleep regularity"
    const val SHIFT_NAME = "Free-day shift"
    private const val LOCKED_REASON = "needs a 25 Hz raw capture; this app's raw stream delivers about 1 sample per second"

    fun build(src: ScreenSources): TrendsView = build(src.science, src.deviceId, src.now.toLocalDate())

    fun build(f: ScienceFacade, deviceId: Long, today: LocalDate): TrendsView {
        val hasTemp = safe(false) { f.hasTemperature(deviceId) }
        val gates = TrendsSupport.gatesOf(f, deviceId, hasTemp)
        val need = TrendsSupport.needNights(gates)
        // v0.14.1: nights as a night view shows them: gaps of the window, time asleep within it (NightShown).
        val nights = safe(emptyList<NightReport>()) { f.nights(deviceId, today, 7) }.map { NightShown.of(it) }
        val night = nights.firstOrNull { it.day == today }
        val yesterday = safe<DayReport?>(null) { f.day(deviceId, today.minusDays(1)) }
        val cal = safe<StepCalibrationView?>(null) { f.stepCalibration(deviceId) }
        val trendGate = gates.firstOrNull { it.gate == TrendsSupport.TREND_GATE }
        val learning = trendGate?.takeIf { !it.passed }?.let {
            TrendLearning(TrendsSupport.LEARNING_TITLE, TrendsSupport.haveNights(gates) ?: 0, need, TrendsSupport.learningBody(need))
        }
        val rows = TrendsSupport.compared(hasTemp).map { metric ->
            val c = safe<ChangeView?>(null) { f.change(deviceId, metric, today) }
            val latest = if (metric == Metrics.STEPS) TrendsSupport.latestDay(listOfNotNull(yesterday), metric)
            else TrendsSupport.latestNight(nights, metric)
            // Nights with readings, none of them reliable, are not "no reading".
            val unreliable = metric != Metrics.STEPS && nights.any { n ->
                n.hasData && !ScienceText.provisional(n.window) &&
                    TrendsSupport.nightView(n, metric)?.let { it.status != MetricStatus.NO_DATA } == true
            }
            comparedRow(metric, c, latest, night, cal, today, need, TrendsSupport.haveNights(gates), unreliable)
        }
        val extra = listOf(asleepRow(night)) + timingRows(f, deviceId, today, gates, nights) + energyRow(f, yesterday)
        return TrendsView(INTRO, HEADER_LEFT, HEADER_RIGHT, learning, rows, extra, locked(f, deviceId, gates, night), LIMITS_TITLE, LIMITS_SUB)
    }

    /** One compared metric: the 7-night mean against the usual, or the newest value while there is nothing to compare. */
    internal fun comparedRow(
        metric: String, c: ChangeView?, latest: Latest?, night: NightReport?, cal: StepCalibrationView?,
        today: LocalDate, need: Int, rhrHave: Int?, unreliable: Boolean = false,
    ): TrendRowModel {
        val name = ScienceText.label(metric)
        val forcedC = TrendsSupport.forcedC(metric, c?.blockedBy, latest?.view, cal)
        val mean = c?.mean7
        val delta = c?.delta
        if (c != null && mean != null && delta != null) {
            val baselineNights = when (metric) {
                Metrics.RHR -> night?.rhr?.baseline?.nights
                Metrics.TEMP -> night?.temp?.baseline?.nights
                Metrics.SLEEP_TIB -> night?.window?.baseline?.nights
                else -> null
            }
            val full = ScienceText.change(c, baselineNights, forcedC)
            // The usual first, without the unit the value beside it shows, then the verdict words.
            val notes = mutableListOf(
                listOfNotNull(TrendsSupport.changeUsual(full)?.let { TrendsSupport.dropUnit(it) }, TrendsSupport.changeTail(full)).joinToString(" · "),
            )
            if (metric == Metrics.TEMP) ScienceText.temperature(night?.temp)?.let { notes += "last night: $it" }
            // Finger temperature is only ever a deviation with its band here; the absolute estimate is for the detail screen.
            val shown = if (metric == Metrics.TEMP) TempText.deviation(delta, c.usualSpread?.takeIf { it > 0.0 }?.let { maxOf(it, 0.4) } ?: 0.4)
            else ScienceText.value(metric, mean)
            return TrendRowModel(
                metric, name, TrendsSupport.markOf(latest?.view, forcedC, true), TrendsSupport.badgeOf(latest?.view, forcedC, true),
                shown, notes.joinToString("\n"),
                median = mean - delta, spread = c.usualSpread?.takeIf { it > 0.0 }, low = mean,
            )
        }
        // Nothing to compare: the usual is still being learned, or this week has too few nights.
        val reason = c?.let { ScienceText.change(it) }
        val isLearning = c == null || reason == "learning your usual"
        val have = latest?.view?.baseline?.nights ?: if (metric == Metrics.RHR) rhrHave else null
        val words = when {
            !isLearning -> reason.orEmpty()
            have != null -> ScienceText.baselineWords(BaselineState.NONE, have.coerceAtMost(need), need)
            else -> "learning your usual"
        }
        // Without a usual there is no deviation to show for finger temperature, and the absolute estimate is not a row value.
        val value = latest?.takeIf { metric != Metrics.TEMP }?.let { ScienceText.value(metric, it.value) }
        val short = TrendsSupport.shortLearning(words)
        val none = if (unreliable) MetricTrendModel.NO_RELIABLE else TrendsSupport.NO_READING
        val note = if (latest != null) "${TrendsSupport.whenWords(metric, latest.day, today)} · $short" else "$none · $short"
        return TrendRowModel(
            metric, name, TrendsSupport.markOf(latest?.view, forcedC, value != null), TrendsSupport.badgeOf(latest?.view, forcedC, value != null),
            value ?: DASH, note, learning = isLearning,
        )
    }

    /** Time asleep: last night's two-sided range, always a rough estimate, never compared with a usual. */
    internal fun asleepRow(stored: NightReport?): TrendRowModel {
        val night = stored?.let { NightShown.of(it) }
        val name = ScienceText.label(Metrics.SLEEP_ASLEEP)
        val a = night?.asleep
        val soFar = ScienceText.provisional(night?.window)
        val high = a?.value
        val low = a?.value2
        if (night != null && night.hasData && !soFar && a != null && a.status == MetricStatus.OK && high != null && low != null) {
            val greyed = TrustModel.greyed(a.grade, a.provenance)
            val grade = if (greyed) Grade.X else Grade.C
            return TrendRowModel(
                Metrics.SLEEP_ASLEEP, name, TrustModel.markOf(grade, Provenance.RING_REPORTED), TrustModel.badgeText(grade, Provenance.RING_REPORTED),
                "${ScienceText.duration(low.roundToInt())}–${ScienceText.duration(high.roundToInt())}",
                // The range is the value; the chip says "rough estimate"; gaps of the night stay named.
                listOfNotNull(ASLEEP_NOTE, WITHIN_SLEEP_WINDOW.takeIf { NightShown.capped(a) }, night.gapsText.takeIf { it.isNotEmpty() }?.let { g -> "no data " + g.joinToString(", ") { "${it.first}–${it.second}" } })
                    .joinToString("\n"),
                showBar = false,
            )
        }
        val why = when {
            night == null || (!night.hasData && night.window == null) -> ScienceText.NOT_WORKED_OUT_SHORT
            !night.hasData -> "no data last night"
            soFar -> ScienceText.NIGHT_SO_FAR
            else -> ScienceText.asleep(a, night.window, night.gapsText) ?: "no time asleep worked out for last night"
        }
        return TrendRowModel(Metrics.SLEEP_ASLEEP, name, TrustMarkKind.NONE, null, DASH, why, showBar = false)
    }

    /**
     * Sleep timing as three rows: the middle of sleep, the regularity index ("max 100": it can be
     * below 0) and the free-day shift (social jetlag), each with its own mark, or what it still needs. The tab's intro
     * says "Not validated on this ring" once for all of them. Each row opens the middle-of-sleep screen, as before.
     */
    internal fun timingRows(f: ScienceFacade, deviceId: Long, today: LocalDate, gates: List<GateView>, nights: List<NightReport>): List<TrendRowModel> {
        val t = safe<TimingView?>(null) { f.timing(deviceId, today) }
            ?: return listOf(TrendRowModel(Metrics.SLEEP_MID, TIMING_NAME, TrustMarkKind.NONE, null, DASH, "Sleep timing: not available yet", showBar = false))
        val latest = TrendsSupport.latestNight(nights, Metrics.SLEEP_MID)
        fun need(gate: String) = GateFormat.needShort(gate, gates.firstOrNull { it.gate == gate }?.need ?: "")
        val sriOpen = gates.any { it.gate == "sleep_regularity" && it.passed }
        val mid = t.midSleepMin
        val sri = t.sri?.takeIf { sriOpen }
        val shift = t.socialJetlagMin
        fun row(name: String, has: Boolean, value: String, note: String) = TrendRowModel(
            Metrics.SLEEP_MID, name, TrendsSupport.markOf(latest?.view, false, has), TrendsSupport.badgeOf(latest?.view, false, has),
            value, note, showBar = false,
        )
        return listOf(
            if (mid != null) row(MID_NAME, true, ScienceText.value(Metrics.SLEEP_MID, mid), "${t.nights} nights")
            else row(MID_NAME, false, DASH, "${minOf(t.nights, BaselineCalc.MIN_NIGHTS)} of ${BaselineCalc.MIN_NIGHTS} nights"),
            if (sri != null) row(SRI_NAME, true, ScienceText.d0(sri), "max 100 · " + ScienceText.sriNote(t))
            else row(SRI_NAME, false, DASH, "needs " + need("sleep_regularity")),
            if (shift != null) row(SHIFT_NAME, true, "${ScienceText.d0(shift)} min", "free vs work days")
            // The face keeps "14 nights in 28"; the engine's full need (free and work nights) is behind Why?.
            else row(SHIFT_NAME, false, DASH, "needs " + need("social_jetlag")).copy(
                why = gates.firstOrNull { it.gate == "social_jetlag" }?.need?.trimEnd('.')?.let { "Needs: $it." } ?: SHIFT_WHY,
            ),
        )
    }

    /** Sleep timing: the middle of sleep with the regularity index and social jetlag, or what each still needs. */
    internal fun timingRow(f: ScienceFacade, deviceId: Long, today: LocalDate, gates: List<GateView>, nights: List<NightReport>): TrendRowModel {
        val t = safe<TimingView?>(null) { f.timing(deviceId, today) }
            ?: return TrendRowModel(Metrics.SLEEP_MID, TIMING_NAME, TrustMarkKind.NONE, null, DASH, "Sleep timing: not available yet", showBar = false)
        val lines = TrendsSupport.timingLines(t, gates)
        val mid = t.midSleepMin
        val latest = TrendsSupport.latestNight(nights, Metrics.SLEEP_MID)
        return TrendRowModel(
            Metrics.SLEEP_MID, TIMING_NAME,
            TrendsSupport.markOf(latest?.view, false, mid != null), TrendsSupport.badgeOf(latest?.view, false, mid != null),
            mid?.let { ScienceText.value(Metrics.SLEEP_MID, it) } ?: DASH, lines.joinToString("\n"), showBar = false,
        )
    }

    /** Energy: yesterday's rough estimate (a full day), or the prompt for the profile. Never a 7-night average. */
    internal fun energyRow(f: ScienceFacade, yesterday: DayReport?): TrendRowModel {
        val name = ScienceText.label(Metrics.ENERGY)
        val hasProfile = safe(false) { f.profile() != null }
        if (!hasProfile) {
            return TrendRowModel(Metrics.ENERGY, name, TrustMarkKind.NONE, null, DASH, ScienceText.PROFILE_PROMPT, showBar = false, opens = TrendOpens.PROFILE)
        }
        if (yesterday == null) {
            return TrendRowModel(Metrics.ENERGY, name, TrustMarkKind.NONE, null, DASH, "Energy estimate: not available yet", showBar = false)
        }
        val e = yesterday.energy
        val total = e?.takeIf { it.status == MetricStatus.OK }?.value
        val sentence = "Yesterday: ${ScienceText.energy(yesterday, true)}"
        if (total == null) return TrendRowModel(Metrics.ENERGY, name, TrustMarkKind.NONE, null, DASH, sentence, showBar = false)
        // The value is "~2,300 kcal" (v0.9); the sub gives the parts; energy_note stays behind "Why?" on the screen.
        return TrendRowModel(
            Metrics.ENERGY, name, TrustModel.markOf(Grade.C, Provenance.RING_REPORTED), TrustModel.badgeText(Grade.C, Provenance.RING_REPORTED),
            "~${ScienceText.count(round50(total))} kcal", "yesterday · " + ScienceText.energyParts(yesterday), showBar = false,
        )
    }

    /** The full need of the free-day shift when the gate gives none. */
    const val SHIFT_WHY = "Needs 14 nights in 28, with at least 2 free and 5 work nights."

    internal fun round50(x: Double): Int = (x / 50.0).roundToInt() * 50

    /** The HRV and breathing-rate row, in the words of the raw_25hz gate (ScienceText.locked). */
    internal fun locked(f: ScienceFacade, deviceId: Long, gates: List<GateView>, night: NightReport?): TrendLocked {
        val g = gates.firstOrNull { it.gate == TrendsSupport.RAW_GATE }
        if (g != null) {
            // The row stays locked while the app computes no HRV, also once the capture gate has passed (as on Limits).
            return if (g.passed) TrendLocked(LOCKED_TITLE, "${ScienceText.gate(g)} · $NOT_COMPUTED_YET", locked = true)
            // The short need; the engine's full need and unlock texts behind "Why?".
            else TrendLocked(LOCKED_TITLE, GateFormat.lockedShort(g), locked = true, detail = "${GateFormat.lockedDetail(g)} So far: ${g.have.trimEnd('.')}.")
        }
        val capture = safe("no raw session checked") { f.captureCheck(deviceId).verdict }
        return TrendLocked(LOCKED_TITLE, ScienceText.locked(night?.hrv?.reason ?: LOCKED_REASON, capture), locked = true)
    }
}
