package dev.ringlab.app.ui.nights

import dev.ringlab.app.design.CalendarCell
import dev.ringlab.app.design.CalendarCellKind
import dev.ringlab.app.design.CalendarLegendItem
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.NightShown
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.TagNames
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt

/** What the row under the calendar says about the chosen day. */
data class CalendarDay(val day: LocalDate, val title: String, val sub: String?, val lines: List<String>)

/** Shown instead of colours until the unusual_night_flags gate has passed. */
data class CalendarLearning(val title: String, val have: Int, val need: Int, val body: String)

/** The Calendar chip of Health: 35 days, Monday first. */
data class CalendarView(
    val cells: List<CalendarCell>,
    /** True once the unusual_night_flags gate has passed: only then a cell may be yellow or red. */
    val coloured: Boolean,
    val learning: CalendarLearning?,
    val legend: List<CalendarLegendItem>,
    val days: Map<LocalDate, CalendarDay>,
    /** The day the row under the grid starts on: the newest night. */
    val initial: LocalDate,
    val explainer: String,
    val record: String,
) {
    /** Every sentence of the view, for the claims lint in tests. */
    fun allText(): List<String> = cells.flatMap { listOf(it.label, it.sub) } + legend.flatMap { listOf(it.sample, it.text) } +
        days.values.flatMap { listOf(it.title) + listOfNotNull(it.sub) + it.lines } +
        listOfNotNull(learning?.title, learning?.body) + listOf(explainer, record)
}

/**
 * The calendar of nights from the stored night reports. Pure apart from the facade's reads,
 * so it is built off the main thread. No green: a night within the usual is a plain cell. Yellow and red always carry
 * their number. A night without data shows the crossed ring (v0.10); nothing is filled in.
 */
object CalendarModel {
    const val DAYS = 35
    const val FLAG_GATE = "unusual_night_flags"
    private const val DEFAULT_NEED = 30

    const val WITHIN = "within your usual"
    const val ABOVE = "above your usual"
    const val ABOVE_SECOND = "above your usual, second night running"
    const val NOTED = "noted, not coloured"
    const val NO_DATA = "no data"
    const val LEARNING = "learning your usual"
    /** The start of the day line "learning: 0 of 30 nights" (HealthModel.cell). */
    const val LEARNING_LINE = "learning: "
    const val NO_VERDICT = "no verdict"
    const val NOT_WORKED_OUT = "not worked out yet"

    val LEGEND_YELLOW = CalendarLegendItem(CalendarCellKind.YELLOW, "+3", "3+ bpm above your usual")
    val LEGEND_RED = CalendarLegendItem(CalendarCellKind.RED, "+4", "4+ bpm above, two nights running")
    val LEGEND_ANNOTATED = CalendarLegendItem(CalendarCellKind.ANNOTATED, "vax", "tagged illness or vaccination: not coloured")
    val LEGEND_NO_DATA = CalendarLegendItem(CalendarCellKind.NO_DATA, "", "no data")
    val LEGEND_PLAIN = CalendarLegendItem(CalendarCellKind.PLAIN, "", "within your usual")
    val LEGEND_LEARNING = CalendarLegendItem(CalendarCellKind.LEARNING, "", "learning, or not counted")

    private val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val MONTH_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

    /** "Fri 4 Dec" */
    fun dayLabel(day: LocalDate): String = day.format(DAY_FORMAT)

    /** The Monday the five-week grid starts on: the week of [today] and the four weeks before it. */
    fun gridStart(today: LocalDate): LocalDate =
        today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(4)

    fun build(src: ScreenSources): CalendarView = build(src.science, src.deviceId, src.now.toLocalDate())

    fun build(f: ScienceFacade, deviceId: Long, today: LocalDate): CalendarView {
        val hasTemp = f.hasTemperature(deviceId)
        val gate = f.gates(deviceId).firstOrNull { it.gate == FLAG_GATE }
        val coloured = gate?.passed == true
        val nights = f.nights(deviceId, today, DAYS).map { NightShown.of(it) }.associateBy { it.day }
        val start = gridStart(today)
        val cells = ArrayList<CalendarCell>(DAYS)
        val days = LinkedHashMap<LocalDate, CalendarDay>()
        for (i in 0 until DAYS) {
            val day = start.plusDays(i.toLong())
            val n = nights[day]
            if (day.isAfter(today) || n == null) {
                cells += CalendarCell(day, cellLabel(day), "", CalendarCellKind.FUTURE)
                continue
            }
            val cell = cell(n, coloured)
            cells += cell
            days[day] = day(n, cell.kind, coloured, hasTemp)
        }
        return CalendarView(
            cells = cells,
            coloured = coloured,
            learning = if (coloured) null else learning(gate, nights[today]),
            legend = legend(coloured),
            days = days,
            initial = today,
            explainer = ScienceText.UNUSUAL_EXPLAINER,
            record = ScienceText.flagStats(f.flagStats(deviceId)),
        )
    }

    /** Day of the month; the first of a month carries the month ("1 Dec"). */
    fun cellLabel(day: LocalDate): String = if (day.dayOfMonth == 1) day.format(MONTH_FORMAT) else day.dayOfMonth.toString()

    /** True when the night was worked out and holds no data: a visible gap. */
    private fun gap(n: NightReport): Boolean = !n.hasData && n.window != null

    /** True when no nightly row is stored yet: not worked out, which is not a night without data. */
    private fun notWorkedOut(n: NightReport): Boolean = !n.hasData && n.window == null

    fun kind(n: NightReport, coloured: Boolean): CalendarCellKind = when {
        gap(n) -> CalendarCellKind.NO_DATA
        notWorkedOut(n) -> CalendarCellKind.LEARNING
        n.flag == NightFlag.ANNOTATED -> CalendarCellKind.ANNOTATED
        n.flag == NightFlag.LEARNING || n.flag == NightFlag.NO_DATA || !coloured -> CalendarCellKind.LEARNING
        n.flag == NightFlag.YELLOW -> CalendarCellKind.YELLOW
        n.flag == NightFlag.RED -> CalendarCellKind.RED
        else -> CalendarCellKind.PLAIN
    }

    fun cell(n: NightReport, coloured: Boolean): CalendarCell {
        val kind = kind(n, coloured)
        val sub = when (kind) {
            // A coloured cell never stands without a sign of its own: the difference, or the arrow when the engine gave none.
            CalendarCellKind.YELLOW, CalendarCellKind.RED -> deltaLabel(n.flagDetail["rhrDelta"]?.toDoubleOrNull()).ifEmpty { ABOVE_MARK }
            CalendarCellKind.ANNOTATED -> annotationLabel(n)
            else -> ""
        }
        return CalendarCell(n.day, cellLabel(n.day), sub, kind)
    }

    /** Stands in a yellow or red cell whose difference is not known: colour is never the only signal. */
    const val ABOVE_MARK = "↑"

    /** The rounded difference to the usual with its sign: "+3". Empty when the engine gave none. */
    fun deltaLabel(delta: Double?): String {
        if (delta == null || delta.isNaN()) return ""
        val r = delta.roundToInt()
        return if (r > 0) "+$r" else r.toString()
    }

    /** "vax" or "ill": which of the two annotated tags keeps the night out (its own tag or a carry-over). */
    fun annotationLabel(n: NightReport): String {
        val text = (n.flagDetail["annotation"].orEmpty() + " " + n.tags.joinToString(" ")).lowercase(Locale.ROOT)
        val ill = text.indexOf(TagNames.ILLNESS)
        val vax = text.indexOf(TagNames.VACCINATION)
        return when {
            ill >= 0 && (vax < 0 || ill < vax) -> "ill"
            vax >= 0 -> "vax"
            else -> "tag"
        }
    }

    private fun stateWords(n: NightReport, kind: CalendarCellKind): String = when (kind) {
        CalendarCellKind.YELLOW -> ABOVE
        CalendarCellKind.RED -> ABOVE_SECOND
        CalendarCellKind.ANNOTATED -> NOTED
        CalendarCellKind.NO_DATA -> NO_DATA
        CalendarCellKind.PLAIN -> WITHIN
        CalendarCellKind.FUTURE -> ""
        CalendarCellKind.LEARNING -> when {
            notWorkedOut(n) -> NOT_WORKED_OUT
            n.flag == NightFlag.NO_DATA -> NO_VERDICT
            else -> LEARNING
        }
    }

    /** The row under the grid: "Fri 4 Dec · above your usual" and the app's own detail lines of that night. */
    fun day(stored: NightReport, kind: CalendarCellKind, coloured: Boolean, hasTemp: Boolean): CalendarDay {
        // v0.14.1: only the gaps of the shown window, clipped to it (NightShown); idempotent.
        val n = NightShown.of(stored)
        // The detail lines are the ones the v0.6 calendar showed (HealthModel.cell): the first is the date.
        // The delta is a ring number, so it carries its grade words, as on Day detail.
        // v0.14.1: a window from stillness alone says that its edges may be further off.
        val lines = DayDetailModel.graded(HealthModel.cell(n, coloured, hasTemp).detail.drop(1), n) +
            listOfNotNull(NightShown.stillOnly(stored)) + n.gapsText.map { ScienceText.gap(it.first, it.second) }
        // A night that is not judged has the date as its title; the line below says "Not judged" once.
        val words = stateWords(n, kind)
        val title = if (words == NO_VERDICT) dayLabel(n.day) else "${dayLabel(n.day)} · $words"
        return CalendarDay(n.day, title, lines.firstOrNull(), lines)
    }

    /** "12 of 30 nights" from the gate's own words; the newest night's flag detail when the gate has no numbers. */
    fun learning(gate: GateView?, newest: NightReport?): CalendarLearning {
        val m = gate?.have?.let { Regex("""(\d+)\s+of\s+(\d+)""").find(it) }
        val have = m?.groupValues?.get(1)?.toIntOrNull() ?: newest?.flagDetail?.get("baselineNights")?.toIntOrNull() ?: 0
        val need = m?.groupValues?.get(2)?.toIntOrNull() ?: newest?.flagDetail?.get("needNights")?.toIntOrNull() ?: DEFAULT_NEED
        return CalendarLearning(
            "Learning your usual", have, need,
            "Colours start after $need usable nights. Tap a day for details.",
        )
    }

    fun legend(coloured: Boolean): List<CalendarLegendItem> =
        if (coloured) listOf(LEGEND_YELLOW, LEGEND_RED, LEGEND_ANNOTATED, LEGEND_NO_DATA, LEGEND_PLAIN, LEGEND_LEARNING)
        else listOf(LEGEND_ANNOTATED, LEGEND_NO_DATA, LEGEND_LEARNING)
}
