package dev.ringlab.app.ui.trends

import dev.ringlab.app.design.TrendPoint
import dev.ringlab.app.science.ChangeView
import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.ReferenceCsv
import dev.ringlab.app.science.ScienceEngine
import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.science.TagEffectView
import dev.ringlab.app.science.ValidationView
import dev.ringlab.app.ui.Estimate
import dev.ringlab.app.ui.NightShown
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.TempText
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.trends.TrendsSupport.DASH
import dev.ringlab.app.ui.trends.TrendsSupport.safe
import dev.ringlab.core.science.BaselineCalc
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.ChangeCalc
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** The spans the chart of one metric can show. */
enum class TrendRange(val label: String, val days: Int) {
    WEEKS_4("4 weeks", 28), MONTHS_3("3 months", 91), YEAR_1("1 year", 365),
}

/** What a chart legend entry stands for (the screen maps it to the drawn swatch). */
enum class TrendLegendKind { NIGHT, TAGGED_NIGHT, AVERAGE, BAND, GAP, UPCOMING }

data class TrendLegendItem(val kind: TrendLegendKind, val text: String)

/** Where the note card of a metric may lead. */
enum class TrendNoteLink { COUNTED_WALK, PROFILE }

/**
 * The trend of one metric (settled or learning), as plain values built off the main thread.
 *
 * Chart: one column per day from the first stored day of the range. [points] = nights with a usable value
 * ([TrendPoint.hollow] = kept out of the usual by a tag); [gaps] = columns without data (the no-data pattern, crossed rings; never a dot,
 * never bridged); [upcoming] = days still to come while the usual is learned; [avgRuns] = the 7-night mean, one
 * list per unbroken run of nights, so the line never crosses a column without a value; [band] = the usual minus and
 * plus the user's spread, null while learning.
 */
data class MetricTrendView(
    val metric: String,
    val title: String,
    val big: String,
    val caption: String,
    val usualLine: String?,
    val verdict: String?,
    val mark: TrustMarkKind,
    val badge: String?,
    val learning: TrendLearning?,
    val lines: List<String>,
    val range: TrendRange,
    val columns: Int,
    val points: List<TrendPoint>,
    val gaps: List<Int>,
    val upcoming: List<Int>,
    val avgRuns: List<List<TrendPoint>>,
    val band: Pair<Double, Double>?,
    val yMin: Double,
    val yMax: Double,
    val yMinLabel: String?,
    val yMaxLabel: String?,
    val axis: List<String>,
    val legend: List<TrendLegendItem>,
    val chartNote: String,
    val validation: String,
    val validated: Boolean,
    val validationHint: String?,
    val canAddReference: Boolean,
    val tagEffects: List<String>,
    val tagNote: String?,
    val notes: List<String>,
    val noteLink: TrendNoteLink?,
    /** The detail behind "Why?" under the head: energy_note word for word, the regularity scale. */
    val why: String? = null,
    /** One range bar per night (column, low, high), for time asleep; the dot is its middle. */
    val ranges: List<Triple<Int, Double, Double>> = emptyList(),
    /** The sleep-timing values as rows with their grade chips, as on Trends; empty for other metrics. */
    val rows: List<TrendRowModel> = emptyList(),
) {
    /** Every sentence of the view, for the claims lint in tests. */
    fun allText(): List<String> = listOfNotNull(title, big, caption, usualLine, verdict, badge, learning?.title, learning?.body,
        yMinLabel, yMaxLabel, chartNote, validation, validationHint, tagNote, why) + lines + axis + legend.map { it.text } + tagEffects + notes +
        rows.flatMap { listOfNotNull(it.name, it.tag, it.value, it.note, it.why) }
}

/**
 * Builds [MetricTrendView]. Pure apart from the facade's reads; a year of nights is read inside
 * RingController.readModel (Dispatchers.IO), never on the main thread. Nothing is interpolated: a night without a
 * usable value has no dot, a night without data is a column of the no-data pattern (crossed rings), and the mean line stops at both.
 */
object MetricTrendModel {
    /** Most devices give consistency only, so the hint promises no "check". */
    const val REFERENCE_HINT = "Compare with another device:"
    const val REFERENCE_LINK = "Add reference readings →"
    const val NO_REFERENCE_HINT = "No reference readings yet."
    const val TAGS_NEED_USUAL = "Starts once your usual exists."
    const val WALKS_LINK = "Counted walks →"
    const val PROFILE_LINK = "Enter your profile →"
    const val ASLEEP_CHART = "Dot: middle of each night's range. Not compared with a usual."
    /** The sentence head the screen title already says (Energy estimate). */
    private const val ENERGY_PREFIX = "Estimated energy use: "
    const val ENERGY_CHART = "One dot per full day. Not compared with a usual."
    const val MID_CHART = "Dot: middle of each night's time in bed."
    const val MID_AVERAGE = "Average"
    const val TEMP_CHART = "Finger skin estimate, uncalibrated; only the change from your usual counts."

    /**
     * v0.11: the TEMP nights left off the chart because they are of the other temperature quantity (the
     * inverse of the vendor remap before firmware 1.0, the raw skin temperature on it).
     */
    fun tempOtherQuantity(n: Int): String =
        "$n earlier ${if (n == 1) "night is" else "nights are"} not shown: the ring's firmware changed how it reports temperature."
    const val NO_BAND = "No band until your usual exists."
    const val NO_POINTS = "No usable reading in this range yet."
    const val GAPS_DONT_COUNT = "Nights without data don't count."

    /** The metrics that have a detail screen: the compared ones, time asleep, sleep timing and the energy estimate. */
    val SUPPORTED: Set<String> = setOf(
        Metrics.RHR, Metrics.TEMP, Metrics.SLEEP_TIB, Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.STEPS,
        Metrics.SLEEP_ASLEEP, Metrics.SLEEP_MID, Metrics.ENERGY,
    )
    private val COMPARED: Set<String> = setOf(
        Metrics.RHR, Metrics.TEMP, Metrics.SLEEP_TIB, Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.STEPS,
    )

    /** One name per metric, as on Trends ("Middle of sleep"). */
    fun title(metric: String): String = ScienceText.label(metric)

    fun build(src: ScreenSources, metric: String, range: TrendRange): MetricTrendView =
        build(src.science, src.deviceId, src.now.toLocalDate(), metric, range)

    fun build(f: ScienceFacade, deviceId: Long, today: LocalDate, metric: String, range: TrendRange): MetricTrendView {
        val dayMetric = metric in TrendsSupport.DAY_METRICS
        val hasTemp = safe(false) { f.hasTemperature(deviceId) }
        val gates = TrendsSupport.gatesOf(f, deviceId, hasTemp)
        val need = TrendsSupport.needNights(gates)
        val cal = if (metric == Metrics.STEPS) safe<StepCalibrationView?>(null) { f.stepCalibration(deviceId) } else null
        // v0.14.1: nights as a night view shows them: gaps of the window, time asleep within it (NightShown).
        val nights = safe(emptyList<NightReport>()) { f.nights(deviceId, today, range.days) }.map { NightShown.of(it) }
        val byDay = nights.associateBy { it.day }

        // The chart starts at the first stored day inside the range: the days before the ring was first synced are
        // not gaps of the ring, so they are left off, not drawn as no data.
        val firstStored = nights.lastOrNull { it.hasData || it.window != null }?.day
        val start = maxOf(today.minusDays(range.days - 1L), firstStored ?: today)
        val past = (ChronoUnit.DAYS.between(start, today).toInt() + 1).coerceAtLeast(1)
        val days: Map<LocalDate, DayReport> = if (!dayMetric) emptyMap() else (0 until past).mapNotNull { i ->
            val d = start.plusDays(i.toLong())
            safe<DayReport?>(null) { f.day(deviceId, d) }?.let { d to it }
        }.toMap()

        val points = ArrayList<TrendPoint>()
        val ranges = ArrayList<Triple<Int, Double, Double>>()
        val gaps = ArrayList<Int>()
        var noReading = 0
        var pending = 0
        var unfinished = 0
        for (i in 0 until past) {
            val d = start.plusDays(i.toLong())
            val n = byDay[d]
            if (dayMetric) {
                val report = days[d]
                val v = report?.let { TrendsSupport.dayValue(it, metric) }
                val view = report?.let { TrendsSupport.dayView(it, metric) }
                when {
                    v != null -> points += TrendPoint(i, v, TrendsSupport.keptOut(n))
                    report == null -> pending++
                    report.soFar -> unfinished++
                    view == null || view.status == MetricStatus.NO_DATA -> gaps += i
                    else -> noReading++
                }
            } else {
                val v = n?.let { TrendsSupport.nightValue(it, metric) }
                if (v != null && metric == Metrics.SLEEP_ASLEEP) {
                    val a = n.asleep
                    if (a?.value != null && a.value2 != null) ranges += Triple(i, a.value2!!, a.value!!)
                }
                when {
                    v != null -> points += TrendPoint(i, v, TrendsSupport.keptOut(n))
                    n == null -> pending++
                    !n.hasData && n.window == null -> pending++
                    !n.hasData -> gaps += i
                    ScienceText.provisional(n.window) -> unfinished++
                    else -> noReading++
                }
            }
        }

        // v0.11: the finger temperature changes quantity where the ring's firmware changed (the inverse of
        // the vendor remap before firmware 1.0, the raw skin temperature on it). Only the nights from the last change
        // on are drawn, so no line, mean or band spans two quantities (the engine's TEMP baseline starts there too).
        var otherQuantity = 0
        if (metric == Metrics.TEMP && points.isNotEmpty()) {
            fun raw(i: Int): Boolean = byDay[start.plusDays(i.toLong())]?.temp?.detail?.get("quantity") == ScienceEngine.QUANTITY_RAW_SKIN
            val current = raw(points.last().index)
            val lastOther = points.indexOfLast { raw(it.index) != current }
            if (lastOther >= 0) {
                otherQuantity = lastOther + 1
                val kept = points.drop(lastOther + 1)
                points.clear()
                points.addAll(kept)
            }
        }

        val c = if (metric in COMPARED) safe<ChangeView?>(null) { f.change(deviceId, metric, today) } else null
        val latest = if (dayMetric) TrendsSupport.latestDay(days.values.sortedByDescending { it.day }, metric)
        else TrendsSupport.latestNight(nights, metric)
        val forcedC = TrendsSupport.forcedC(metric, c?.blockedBy, latest?.view, cal)
        // The middle of sleep has no usual of its own here. Its view is the sleep window, whose baseline is the
        // time-in-bed usual (minutes), which must never be printed as a clock time; so the usual line is hidden for it.
        val base = latest?.view?.baseline?.takeIf { metric != Metrics.SLEEP_MID }
        val mean = c?.mean7
        val delta = c?.delta
        val settled = c != null && mean != null && delta != null
        val full = if (c != null && settled) ScienceText.change(c, base?.nights, forcedC) else null
        val reason = if (c != null && !settled) ScienceText.change(c) else null
        val hasUsual = settled || (base != null && base.state != BaselineState.NONE && base.median != null)
        val isLearning = metric in COMPARED && !hasUsual && (c == null || reason == "learning your usual")

        // ---- the usual band
        val median = if (settled) mean!! - delta!! else base?.takeIf { hasUsual }?.median
        val spread = (if (settled) c!!.usualSpread else base?.takeIf { hasUsual }?.robustSd)?.takeIf { it > 0.0 }
        val band = if (metric in COMPARED && median != null && spread != null) (median - spread) to (median + spread) else null

        // ---- the 7-night mean, from the 7th night, only where the night itself has a value; none while learning
        val avgRuns = if (metric in COMPARED && hasUsual) pinToEngine(meanRuns(points, past), past, mean) else emptyList()

        // ---- No dashed "still to come" columns; the learning card above the chart says how far the usual is.
        val columns = past
        val upcoming = emptyList<Int>()

        // ---- y range
        val ys = points.map { it.value } + avgRuns.flatten().map { it.value } + listOfNotNull(band?.first, band?.second) +
            ranges.flatMap { listOf(it.second, it.third) }
        val (yMin, yMax) = yRange(metric, ys)

        // ---- head
        val unit = unitOf(metric)
        val average = if (dayMetric) "7-day average" else "7-night average"
        val (big, caption) = when {
            settled -> number(metric, mean!!) to captionOf(unit, average)
            metric == Metrics.SLEEP_ASLEEP && latest != null -> {
                val v = latest.view
                Estimate.range(ScienceText.duration(v.value2!!.roundToInt()), ScienceText.duration(v.value!!.roundToInt())) to
                    captionOf("", TrendsSupport.whenWords(metric, latest.day, today))
            }
            latest != null -> number(metric, latest.value) to captionOf(unit, TrendsSupport.whenWords(metric, latest.day, today))
            // Nights with readings but none reliable are not "no reading".
            else -> DASH to if (noReading > 0) NO_RELIABLE else TrendsSupport.NO_READING
        }
        val usualLine = when {
            full != null -> TrendsSupport.changeUsual(full)?.let { TrendsSupport.dropUnit(it) }
            base != null && hasUsual -> ScienceText.baselineWithValue(metric, base.state, base.nights, base.median)
            else -> null
        }
        val verdict = when {
            full != null -> TrendsSupport.changeTail(full)
            metric !in COMPARED -> null
            isLearning -> null
            else -> reason
        }
        val have = (base?.nights ?: if (metric == Metrics.RHR) TrendsSupport.haveNights(gates) else null) ?: 0
        val learning = if (isLearning) TrendLearning(TrendsSupport.LEARNING_TITLE, have.coerceIn(0, need), need, TrendsSupport.learningBody(need)) else null
        val hasValue = big != DASH
        // The absolute skin estimate is shown only here, in the detail view, and only with its label.
        val captionShown = if (metric == Metrics.TEMP && hasValue) "$caption · ${TempText.ABSOLUTE_LABEL}" else caption

        // ---- the sentences under the head
        val lines = headLines(f, deviceId, today, metric, byDay[today], days, cal, gates)
            // The chip grades yesterday's energy; today's line keeps its own "rough estimate".
            .map { if (metric == Metrics.ENERGY && it.startsWith(TODAY_PREFIX)) it else plainLine(it, TrendsSupport.badgeOf(latest?.view, forcedC, hasValue)) }
            .flatMap { rowsOf(it) }

        // ---- chart words
        val provisional = c?.provisional == true || base?.state == BaselineState.PROVISIONAL
        val legend = buildList {
            if (points.any { !it.hollow }) add(TrendLegendItem(TrendLegendKind.NIGHT, if (dayMetric) "a day" else "a night"))
            if (points.any { it.hollow }) add(TrendLegendItem(TrendLegendKind.TAGGED_NIGHT, "tagged: ${ScienceText.KEPT_OUT_NOTE}"))
            if (avgRuns.isNotEmpty()) add(TrendLegendItem(TrendLegendKind.AVERAGE, average))
            if (band != null && spread != null) {
                add(TrendLegendItem(TrendLegendKind.BAND, "your usual ±${ScienceText.spreadText(metric, spread)}" + if (provisional) " (provisional)" else ""))
            }
            if (gaps.isNotEmpty()) add(TrendLegendItem(TrendLegendKind.GAP, "no data"))
            if (upcoming.isNotEmpty()) add(TrendLegendItem(TrendLegendKind.UPCOMING, "still to come"))
        }
        val chartNote = buildList {
            when (metric) {
                Metrics.SLEEP_ASLEEP -> add(ASLEEP_CHART)
                Metrics.ENERGY -> add(ENERGY_CHART)
                Metrics.SLEEP_MID -> Unit   // Each dot is the value the title names; no note needed.
                else -> {
                    if (metric == Metrics.TEMP) add(TEMP_CHART)
                    if (otherQuantity > 0) add(tempOtherQuantity(otherQuantity))
                    // While learning, the learning card above says why there is no band.
                    if (!isLearning && provisional && base != null) {
                        add("Your usual is provisional (${base.nights} nights) until it holds ${BaselineCalc.ESTABLISHED_NIGHTS}.")
                    }
                }
            }
            if (points.isEmpty() && !isLearning) add(NO_POINTS)
            val what = if (dayMetric) "days" else "nights"
            if (noReading > 0) add(if (dayMetric) "$noReading $what without a full record have no dot." else "$noReading $what have no reliable reading.")
            if (unfinished > 0) add(if (dayMetric) "Today has no dot yet." else "Last night is not finished: sync again after waking.")
            if (pending > 0) add("$pending $what ${ScienceText.NOT_WORKED_OUT_SHORT}.")
            if (start.isAfter(today.minusDays(range.days - 1L))) add("Data starts ${TrendsSupport.dayLabel(start)}.")
        }.joinToString(" ")

        // ---- validation
        val validation = safe(emptyList<ValidationView>()) { f.validations(deviceId) }
            .filter { it.metric == metric }
            .sortedWith(compareByDescending<ValidationView> { it.isAccuracy }.thenByDescending { it.n }).firstOrNull()
        val canAdd = metric in ReferenceCsv.RANGES.keys

        // ---- tag effects of this metric
        val effects = safe(emptyList<TagEffectView>()) { f.tagEffects(deviceId) }.filter { it.metric == metric }
        val shown = effects.mapNotNull { ScienceText.tagEffect(it) }
        val tagNote = when {
            metric !in COMPARED -> null
            !hasUsual -> TAGS_NEED_USUAL
            // Say what was checked; with nothing checked, no count.
            shown.isEmpty() -> if (effects.isEmpty()) "No clear effect yet." else "No clear effect yet (${effects.size} tag ${if (effects.size == 1) "pair" else "pairs"} checked)."
            // Why a comparison is held back is not known here (too few nights, or an effect that includes zero): no cause is named.
            shown.size < effects.size -> "${shown.size} of ${effects.size} comparisons shown. The other tags show no clear effect yet."
            else -> null
        }

        // ---- notes
        val calibrated = cal != null && cal.calibrated
        val hasProfile = if (metric == Metrics.ENERGY) safe(false) { f.profile() != null } else true
        val notes = when (metric) {
            Metrics.STEPS -> buildList {
                // "not calibrated" once, here, next to the link.
                cal?.let { add(ScienceText.stepCalibration(it)) }
                if (calibrated) add("Calibrated steps: ${ScienceText.STEPS_HAND_NOTE}.")
                // The context bands are unlocked by the steps_calibrated gate: calibrated and the paces agree.
                if (calibrated && cal!!.pacesAgree) add(ScienceText.STEPS_CONTEXT)
            }
            // energy_note is shown once, behind "Why?" on the screen ([MetricTrendView.why]).
            Metrics.ENERGY -> if (hasProfile) emptyList() else listOf(ScienceText.PROFILE_PROMPT)
            else -> emptyList()
        }
        val noteLink = when {
            metric == Metrics.STEPS && !calibrated -> TrendNoteLink.COUNTED_WALK
            metric == Metrics.ENERGY && !hasProfile -> TrendNoteLink.PROFILE
            else -> null
        }

        return MetricTrendView(
            metric = metric, title = title(metric), big = big, caption = captionShown, usualLine = usualLine, verdict = verdict,
            mark = TrendsSupport.markOf(latest?.view, forcedC, hasValue), badge = TrendsSupport.badgeOf(latest?.view, forcedC, hasValue),
            learning = learning, lines = lines, range = range, columns = columns, points = points, gaps = gaps, upcoming = upcoming,
            avgRuns = avgRuns, band = band, yMin = yMin, yMax = yMax,
            yMinLabel = if (ys.isEmpty()) null else axisValue(metric, yMin), yMaxLabel = if (ys.isEmpty()) null else axisValue(metric, yMax),
            axis = axisLabels(start, columns, today), legend = legend, chartNote = chartNote,
            validation = ScienceText.badge(validation), validated = validation != null,
            validationHint = if (validation != null) null else if (canAdd) REFERENCE_HINT else NO_REFERENCE_HINT,
            canAddReference = canAdd, tagEffects = shown, tagNote = tagNote, notes = notes, noteLink = noteLink,
            why = when (metric) {
                Metrics.ENERGY -> if (hasProfile) ScienceText.ENERGY_NOTE else null
                Metrics.SLEEP_MID -> ScienceText.SRI_SCALE
                // v0.9: where the edges come from and where they disagree: detail behind "Why?", not on the face.
                in Metrics.SLEEP -> byDay[today]?.takeIf { it.hasData }?.let { n -> ScienceText.windowWhy(n.window).joinToString(" ").ifEmpty { null } }
                else -> null
            },
            ranges = ranges,
            // On its own screen the middle-of-sleep row is the average; its name would repeat the title.
            rows = if (metric == Metrics.SLEEP_MID) safe(emptyList()) {
                TrendsModel.timingRows(f, deviceId, today, gates, nights).map { r ->
                    if (r.name == TrendsModel.MID_NAME && r.value != TrendsSupport.DASH) r.copy(name = MID_AVERAGE) else r
                }
            } else emptyList(),
        )
    }

    /**
     * The 7-night mean per column: the mean of the nights with a value among the 7 days ending at that column, from
     * the 7th column on and only with at least [ChangeCalc.MIN_NIGHTS] of them (the engine's own rule). A column
     * without a value of its own gets no mean and ends the run, so the line is never carried across a missing night.
     */
    internal fun meanRuns(points: List<TrendPoint>, past: Int): List<List<TrendPoint>> {
        val byIndex = points.associateBy { it.index }
        val runs = ArrayList<List<TrendPoint>>()
        var run = ArrayList<TrendPoint>()
        for (i in (ChangeCalc.WINDOW_DAYS - 1) until past) {
            val window = ((i - (ChangeCalc.WINDOW_DAYS - 1))..i).mapNotNull { byIndex[it]?.value }
            if (i in byIndex && window.size >= ChangeCalc.MIN_NIGHTS) {
                run.add(TrendPoint(i, window.sum() / window.size))
            } else if (run.isNotEmpty()) {
                runs += run
                run = ArrayList()
            }
        }
        if (run.isNotEmpty()) runs += run
        // A single mean cannot be drawn as a line.
        return runs.filter { it.size >= 2 }
    }

    /**
     * The mean line is drawn from the chart's own points; the number beside the chart is the engine's 7-night mean
     * (ChangeView.mean7), which chooses its nights by the stored rows. So the two never disagree, the line's point for
     * today, when there is one, takes the engine's value. Earlier points have no engine value to take.
     */
    internal fun pinToEngine(runs: List<List<TrendPoint>>, past: Int, engineMean: Double?): List<List<TrendPoint>> {
        if (engineMean == null || runs.isEmpty()) return runs
        val last = runs.last()
        if (last.last().index != past - 1) return runs
        return runs.dropLast(1) + listOf(last.dropLast(1) + last.last().copy(value = engineMean))
    }

    private fun stepOf(metric: String): Double = when (metric) {
        Metrics.RHR -> 2.0
        Metrics.TEMP -> 0.5
        Metrics.STEPS -> 1000.0
        Metrics.ENERGY -> 100.0
        else -> 30.0 // minutes
    }

    /** The chart's value range: the shown values with some room, on round numbers. Nothing shown: an empty 0..1 range. */
    internal fun yRange(metric: String, values: List<Double>): Pair<Double, Double> {
        val real = values.filter { !it.isNaN() }
        if (real.isEmpty()) return 0.0 to 1.0
        val step = stepOf(metric)
        val lo = real.min()
        val hi = real.max()
        val pad = maxOf((hi - lo) * 0.1, step / 2)
        var yMin = floor((lo - pad) / step) * step
        val yMax = maxOf(ceil((hi + pad) / step) * step, yMin + step)
        if (metric in TrendsSupport.DAY_METRICS) yMin = maxOf(yMin, 0.0)
        return yMin to yMax
    }

    private fun unitOf(metric: String): String = when (metric) {
        Metrics.RHR -> "bpm"
        Metrics.TEMP -> "°C"
        Metrics.STEPS -> "steps"
        Metrics.ENERGY -> "kcal"
        else -> ""
    }

    /**
     * The number without its unit, in the metric's own format: "55", "33.4", "6,200", "00:55", "6 h 50". Energy is a
     * rough estimate: "~2,300" (v0.9 notation), rounded to 50 for display only.
     */
    internal fun number(metric: String, x: Double): String {
        if (metric == Metrics.ENERGY) return Estimate.TILDE + ScienceText.count(TrendsModel.round50(x).toDouble())
        return plainNumber(metric, x)
    }

    private fun plainNumber(metric: String, x: Double): String {
        val unit = unitOf(metric)
        val text = ScienceText.value(metric, x)
        return if (unit.isNotEmpty()) text.removeSuffix(" $unit") else text
    }

    internal fun axisValue(metric: String, x: Double): String =
        if (metric == Metrics.ENERGY) ScienceText.count(TrendsModel.round50(x).toDouble()) else plainNumber(metric, x)

    const val NO_RELIABLE = "no reliable reading yet"
    /** The big value when there is none (the screen draws words instead). */
    const val NO_VALUE = DASH

    /**
     * A head line holds at most 12 words. A longer "Last night: 62 bpm (rough estimate from
     * ring readings, 95 of 109 expected readings)" becomes "Last night: 62 bpm" and the words in brackets on their
     * own line. Every word stays; only the line breaks.
     */
    internal fun rowsOf(line: String): List<String> {
        val words = line.split(Regex("[\\s\u00A0\u202F]+")).count { w -> w.any { it.isLetterOrDigit() } }
        val open = line.indexOf(" (")
        if (words <= ROW_WORDS || !line.endsWith(")") || open < 0) return listOf(line)
        return listOf(line.substring(0, open), line.substring(open + 2, line.length - 1))
    }

    const val ROW_WORDS = 12
    private const val TODAY_PREFIX = "Today: "

    /**
     * A head line as drawn: no typed mark in composed prose, and grade words the chip already says are
     * not said again for the same value. Data meaning is unchanged; only repeated words go.
     */
    internal fun plainLine(line: String, chip: String?): String {
        var s = line.replace("; ○ rough estimate)", ")").replace(" ○ (", " (").replace(" ○ ", " ")
        if (chip == "rough estimate") {
            s = s.replace(", rough estimate)", ")").replace("; rough estimate)", ")").replace(" (rough estimate)", "")
        }
        return s
    }

    private fun captionOf(unit: String, what: String): String = if (unit.isEmpty()) what else "$unit · $what"

    /** Start, middle and end of the date axis; the end reads "today" when it is today. */
    internal fun axisLabels(start: LocalDate, columns: Int, today: LocalDate): List<String> {
        val end = start.plusDays((columns - 1).coerceAtLeast(0).toLong())
        fun label(d: LocalDate) = if (d == today) "today" else TrendsSupport.dayLabel(d)
        if (columns < 3) return listOf(label(start), label(end)).distinct()
        return listOf(label(start), label(start.plusDays(((columns - 1) / 2).toLong())), label(end))
    }

    private val TODAY_ENERGY = Regex("""^resting ~([\d,]+) kcal( ○)? for the whole day; activity so far ~([\d,]+)\.$""")

    /**
     * Today's energy line in sentences under 15 words, the so-far part first: "activity so far ~300
     * kcal. Resting ~1,650 for the whole day." Resting stays the whole day's figure. Other texts pass unchanged.
     * v0.9: "~" is the estimate mark (the energy mark is hollow: a rough estimate).
     */
    internal fun todayEnergy(text: String): String =
        TODAY_ENERGY.matchEntire(text)?.let {
            "activity so far ~${it.groupValues[3]} kcal${it.groupValues[2]}. Resting ~${it.groupValues[1]} for the whole day."
        } ?: text

    /** The newest night or day in the app's own full sentences (so far, not worked out, no data, gaps). */
    private fun headLines(
        f: ScienceFacade, deviceId: Long, today: LocalDate, metric: String, night: NightReport?, days: Map<LocalDate, DayReport>,
        cal: StepCalibrationView?, gates: List<GateView>,
    ): List<String> {
        if (metric == Metrics.STEPS || metric == Metrics.ENERGY) {
            val now = days[today]
            val before = days[today.minusDays(1)]
            return if (metric == Metrics.STEPS) {
                listOfNotNull(before?.let { "Yesterday: ${ScienceText.steps(it, cal)}" }, now?.let { "Today: ${ScienceText.steps(it, cal)}" })
            } else {
                val hasProfile = safe(false) { f.profile() != null }
                if (!hasProfile) emptyList()
                else listOfNotNull(
                    // When yesterday's total is the big value above, this line gives only its parts.
                    before?.let {
                        val parts = ScienceText.energyParts(it)
                        if (parts.isNotEmpty() && TrendsSupport.dayValue(it, metric) != null) "Yesterday: $parts"
                        else "Yesterday: ${ScienceText.energy(it, true).removePrefix(ENERGY_PREFIX)}"
                    },
                    now?.let { "Today: ${todayEnergy(ScienceText.energy(it, true).removePrefix(ENERGY_PREFIX))}" },
                )
            }
        }
        // The sleep-timing values are rows with chips ([MetricTrendView.rows]); no sentence repeats them.
        if (metric == Metrics.SLEEP_MID) return emptyList()
        if (night == null || (!night.hasData && night.window == null)) return listOf(ScienceText.NOT_WORKED_OUT)
        if (!night.hasData) return listOf("Last night: no data")
        val line = when (metric) {
            Metrics.RHR -> ScienceText.restingHr(night.rhr)
            Metrics.TEMP -> ScienceText.temperature(night.temp)?.let { if (it == ScienceText.FIT_HINT) it.replaceFirstChar { c -> c.lowercase() } else it }
            // The range is the big value; only a night not finished, or its gaps, add something here.
            Metrics.SLEEP_ASLEEP -> when {
                ScienceText.provisional(night.window) -> ScienceText.NIGHT_SO_FAR
                // v0.14.1: a range capped at the shown window says so.
                NightShown.capped(night.asleep) -> TrendsModel.WITHIN_SLEEP_WINDOW
                else -> null
            }
            else -> ScienceText.sleepWindow(night.window)
        }
        val out = mutableListOf<String>()
        if (line != null || metric != Metrics.SLEEP_ASLEEP) out += "Last night: ${line ?: "no reading"}"
        if (metric == Metrics.RHR) ScienceText.restingHrDetail(night.rhr)?.let { out += it }
        // v0.14.1: a window from stillness alone says so here too; the reason is behind "Why?".
        if (metric in Metrics.SLEEP) NightShown.stillOnly(night)?.let { out += it }
        for ((s, e) in night.gapsText) out += ScienceText.gap(s, e)
        return out
    }
}
