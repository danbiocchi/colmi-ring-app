package dev.ringlab.app.ui

import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.ReferenceEntryView
import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.science.UserProfile
import dev.ringlab.app.science.ValidationView
import dev.ringlab.core.science.Direction
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.TagNames
import java.time.LocalDate
import java.util.Locale

/** Colour of one calendar cell. NONE = grey dot or tag mark, never a colour. */
enum class CellColor { NONE, GREEN, YELLOW, RED }

/** One day of the unusual-nights calendar. */
data class CalendarCell(val day: LocalDate, val symbol: String, val color: CellColor, val detail: List<String>)

/** One experimental toggle: its stored state and whether it can be switched (never while raw_25hz is locked). */
data class ExperimentalToggle(val feature: String, val label: String, val on: Boolean, val enabled: Boolean)

/** One stored reference entry as a line of the per-device list, with the id its remove button uses. */
data class ReferenceEntryLine(val id: Long, val device: String, val text: String)

/** What the "Check and calibrate" card shows. */
data class CalibrationModel(
    val walksByPace: Map<String, Int> = emptyMap(),
    val stepCalibration: String = "",
    val references: List<String> = emptyList(),
    /** Every stored reference entry, grouped by device in this order. */
    val entries: List<ReferenceEntryLine> = emptyList(),
    /** The stored free weekdays (ISO 1..7) the checkboxes start from. */
    val freeWeekdays: Set<Int> = setOf(6, 7),
    val validations: List<String> = emptyList(),
    val profile: UserProfile? = null,
    val hasTemperature: Boolean = false,
    val todayTotal: String = "",
    /** The newest stored today step total of the ring, to prefill the walk form (the user can correct it). */
    val todaySteps: Int? = null,
)

/** The Health tab, card by card, as plain text built off the main thread. */
data class HealthView(
    val ready: Boolean = false,
    val night: LocalDate? = null,
    val lastNight: List<String> = emptyList(),
    val nightTags: List<Pair<String, Double?>> = emptyList(),
    /** The tags of the last [HealthModel.CALENDAR_DAYS] nights by wake date, so a past night's tags can be seen and removed. */
    val tagsByDay: Map<LocalDate, List<Pair<String, Double?>>> = emptyMap(),
    val trends: List<String> = emptyList(),
    val calendar: List<CalendarCell> = emptyList(),
    val calendarNote: String = "",
    val explainer: List<String> = emptyList(),
    val steps: List<String> = emptyList(),
    val regularity: List<String> = emptyList(),
    val tagEffects: List<String> = emptyList(),
    /** The "Data honesty" card: share of values per metric that may not enter metrics. A description, never a score. */
    val honesty: List<String> = emptyList(),
    val locked: List<String> = emptyList(),
    val experimental: List<ExperimentalToggle> = emptyList(),
    val cannot: List<String> = HealthModel.CANNOT,
    val calibration: CalibrationModel = CalibrationModel(),
) {
    /** Every sentence of the view, for the claims lint in tests. */
    fun allText(): List<String> = lastNight + trends + listOf(calendarNote) + calendar.flatMap { it.detail + it.symbol } +
        explainer + steps + regularity + tagEffects + honesty + locked + experimental.map { it.label } + cannot +
        calibration.validations + calibration.references + calibration.entries.map { it.text } + listOf(calibration.stepCalibration, calibration.todayTotal)
}

/**
 * Builds [HealthView] from a [ScienceFacade]. Pure apart from the facade's reads: every facade call touches the
 * database, so the controller runs this on Dispatchers.IO and publishes the result. A failing card shows one
 * line saying so; it never breaks the others.
 */
object HealthModel {
    val CANNOT: List<String> = listOf(
        ScienceText.CANNOT_BP_GLUCOSE, ScienceText.CANNOT_SPO2, ScienceText.CANNOT_STAGES, ScienceText.CANNOT_STRESS,
    )

    const val EXP_BREATHING = "breathing_rate"
    const val EXP_ACTIVATION = "activation"
    const val CALENDAR_DAYS = 35
    const val RAW_GATE = "raw_25hz"
    private const val FLAG_GATE = "unusual_night_flags"
    private const val TREND_GATE = "trends_14_nights"
    private val TEMP_GATES = setOf("temperature_deviation", "temperature_validated")

    private fun <T> card(name: String, block: () -> T, fallback: (String) -> T): T = try {
        block()
    } catch (e: Exception) {
        fallback("$name: not available yet (${e.message ?: e.javaClass.simpleName})")
    } catch (e: NotImplementedError) {
        fallback("$name: not available yet")
    }

    private fun lines(name: String, block: () -> List<String>): List<String> = card(name, block) { listOf(it) }

    fun build(
        f: ScienceFacade, deviceId: Long, today: LocalDate, todayTotal: String = "", todaySteps: Int? = null,
        fallbackShares: Map<String, Double>? = null,
    ): HealthView {
        val hasTemp = card("temperature", { f.hasTemperature(deviceId) }) { false }
        val gates = card("gates", { f.gates(deviceId) }) { emptyList() }
            .filter { hasTemp || it.gate !in TEMP_GATES }
        val validations = card("validations", { f.validations(deviceId) }) { emptyList() }
            .filter { hasTemp || it.metric != Metrics.TEMP }
        // v0.14.1: lastNight applies NightShown itself (it needs the gaps outside the window for the edge notes).
        val night = card("night", { f.night(deviceId, today) }) { null }
        val tagsByDay = (0L until CALENDAR_DAYS).associate { back ->
            val d = today.minusDays(back)
            d to card("tags", { f.tagsOn(d) }) { emptyList() }
        }.filterValues { it.isNotEmpty() }
        val tags = tagsByDay[today] ?: emptyList()
        val recentTags = (0L..2L).flatMap { back -> tagsByDay[today.minusDays(back)].orEmpty().map { it.first } }
        val cal = card("steps", { f.stepCalibration(deviceId) }) { null }
        val profile = card("profile", { f.profile() }) { null }
        val rawPassed = gates.any { it.gate == RAW_GATE && it.passed }
        return HealthView(
            ready = true,
            night = today,
            lastNight = lastNight(night, tags, validations, hasTemp),
            nightTags = tags,
            tagsByDay = tagsByDay,
            trends = lines("Trends") { trends(f, deviceId, today, gates, night, recentTags, hasTemp, cal) },
            calendar = card("calendar", { calendar(f, deviceId, today, gates, hasTemp) }) { emptyList() },
            calendarNote = calendarNote(gates),
            explainer = listOf(ScienceText.UNUSUAL_EXPLAINER) +
                lines("Your record") { listOf(ScienceText.flagStats(f.flagStats(deviceId))) },
            steps = lines("Steps") { steps(f, deviceId, today, cal, profile, validations) },
            regularity = lines("Regularity") { regularity(f, deviceId, today, gates) },
            tagEffects = lines("Tag effects") { tagEffects(f, deviceId) },
            honesty = honesty(fallbackShares, hasTemp),
            locked = lines("Locked") { locked(f, deviceId, night, gates) },
            experimental = listOf(
                ExperimentalToggle(EXP_BREATHING, "Breathing rate (experimental)", card("toggle", { f.experimental(EXP_BREATHING) }) { false }, rawPassed),
                ExperimentalToggle(EXP_ACTIVATION, "Body activation (experimental)", card("toggle", { f.experimental(EXP_ACTIVATION) }) { false }, rawPassed),
            ),
            calibration = CalibrationModel(
                walksByPace = cal?.walksByPace ?: emptyMap(),
                stepCalibration = cal?.let { ScienceText.stepCalibration(it) } ?: "",
                references = card("references", { f.references() }) { emptyList() },
                entries = card("references", { f.referenceEntries().map { entryLine(it) } }) { emptyList() },
                freeWeekdays = card("free days", { f.freeWeekdays() }) { setOf(6, 7) },
                validations = validations.map { "${ScienceText.label(it.metric)}: ${ScienceText.badge(it)}" },
                profile = profile,
                hasTemperature = hasTemp,
                todayTotal = todayTotal,
                todaySteps = todaySteps,
            ),
        )
    }

    /** "2026-12-03  Resting heart rate 52 bpm (night, typed)": the entry as stored, no judgement attached. */
    fun entryLine(e: ReferenceEntryView): ReferenceEntryLine {
        val v = if (e.value == Math.rint(e.value)) e.value.toLong().toString() else String.format(Locale.ROOT, "%.2f", e.value)
        val how = if (e.provenance == Provenance.EXTERNAL_IMPORT.key) "imported" else "typed"
        return ReferenceEntryLine(e.id, e.sourceDevice, "${e.day}  ${ScienceText.label(e.metric)} $v${e.unit?.let { " $it" } ?: ""} (${e.context}, $how)")
    }

    private fun badgeFor(metric: String, validations: List<ValidationView>): String =
        ScienceText.badge(validations.firstOrNull { it.metric == metric })

    private fun marker(m: MetricView?): String = if (m?.grade == Grade.C) " ○" else ""

    // ---------------------------------------------------------------- 1. last night

    fun lastNight(stored: NightReport?, tags: List<Pair<String, Double?>>, validations: List<ValidationView>, hasTemp: Boolean): List<String> {
        if (stored == null) return listOf("Last night: not available yet")
        // v0.14.1: the gaps of the shown window only and a time asleep within it (NightShown).
        val n = NightShown.of(stored)
        val out = mutableListOf<String>()
        if (!n.hasData && n.window == null) {
            // No nightly row stored yet: not worked out, which is not a night without data.
            out += ScienceText.NOT_WORKED_OUT
        } else if (!n.hasData) {
            out += ScienceText.GAP_NIGHT
        } else {
            val window = ScienceText.sleepWindow(n.window)
            val soFar = ScienceText.provisional(n.window)
            if (window == null) {
                out += "Sleep: no sleep window found"
            } else if (soFar) {
                // Synced before the night ended: the values so far, no badge, no time asleep, no usual.
                out += "Sleep: $window"
            } else {
                out += "Sleep: $window · ${badgeFor(Metrics.SLEEP_TIB, validations)}"
                out += ScienceText.edgeDisagreement(n.window)
                ScienceText.asleep(n.asleep, n.window, emptyList())?.let { out += "Time asleep: $it ○ · ${ScienceText.NOT_VALIDATED}" }
                // v0.14.1: next to the sleep lines it qualifies.
                NightShown.stillOnly(stored)?.let { out += it }
            }
            val rhr = n.rhr
            out += if (ScienceText.provisional(rhr)) "Resting heart rate: ${ScienceText.restingHr(rhr)}"
            else "Resting heart rate: ${ScienceText.restingHr(rhr)} · " +
                ScienceText.usualWords(Metrics.RHR, rhr?.baseline, baselineNights(n)) +
                " · ${badgeFor(Metrics.RHR, validations)}"
            ScienceText.restingHrDetail(rhr)?.let { out += "  $it" }
            if (hasTemp) {
                ScienceText.temperature(n.temp)?.let {
                    out += "Finger temperature: $it${marker(n.temp)} · ${badgeFor(Metrics.TEMP, validations)}"
                }
            }
        }
        out += "Tags: " + if (tags.isEmpty()) "none" else tags.joinToString(", ") { tagText(it.first, it.second) }
        // v0.14.1: the gaps of the shown window only, each once; a gap crossing or touching an edge is one edge note.
        for ((s, e) in NightShown.listedGaps(stored)) out += ScienceText.gap(s, e)
        out += NightShown.edgeGapLines(stored)
        return out
    }

    /** The nights the resting-HR usual holds as of this night, from the RHR baseline (set for every night, OK or not). */
    fun baselineNights(n: NightReport): Int? = ScienceText.usualNights(n.flagDetail)

    fun tagText(tag: String, value: Double?): String {
        val label = ScienceText.tagLabel(tag)
        if (value == null) return label
        val v = if (value == Math.floor(value)) value.toLong().toString() else ScienceText.d1(value)
        return when (tag) {
            TagNames.ALCOHOL -> "$label ($v drinks)"
            TagNames.VACCINATION -> "$label (dose $v)"
            TagNames.FELT_STRESS -> "$label ($v of 5)"
            else -> "$label ($v)"
        }
    }

    // ---------------------------------------------------------------- 2. trends

    private fun trends(
        f: ScienceFacade, deviceId: Long, today: LocalDate, gates: List<GateView>, night: NightReport?,
        recentTags: List<String>, hasTemp: Boolean, cal: StepCalibrationView?,
    ): List<String> {
        val out = mutableListOf("Each line compares the ring with your own usual. ${ScienceText.NOT_VALIDATED}.")
        gates.firstOrNull { it.gate == TREND_GATE }?.takeIf { !it.passed }?.let {
            out += "Learning your usual: ${it.have.trimEnd('.')} (needs ${it.need.trimEnd('.')})"
        }
        val metrics = buildList {
            add(Metrics.RHR)
            if (hasTemp) add(Metrics.TEMP)
            addAll(listOf(Metrics.SLEEP_TIB, Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.STEPS))
        }
        for (metric in metrics) {
            val c = f.change(deviceId, metric, today)
            val label = ScienceText.label(metric)
            if (c == null) {
                out += "$label: learning your usual"
                continue
            }
            val gradeC = when (metric) {
                Metrics.TEMP -> night?.temp?.grade != Grade.B && night?.temp?.grade != Grade.A
                Metrics.STEPS -> cal == null || !cal.calibrated || !cal.pacesAgree
                else -> false
            }
            val nights = when (metric) {
                Metrics.RHR -> night?.rhr?.baseline?.nights
                Metrics.TEMP -> night?.temp?.baseline?.nights
                Metrics.SLEEP_TIB -> night?.window?.baseline?.nights
                else -> null
            }
            var line = "$label: ${ScienceText.change(c, nights, gradeC)}"
            if (metric == Metrics.RHR && c.direction == Direction.ABOVE && ScienceText.isMessage(c, gradeC)) {
                line += ". " + ScienceText.possibleReasons(recentTags)
            }
            out += line
        }
        return out
    }

    // ---------------------------------------------------------------- 3. calendar

    private fun calendarNote(gates: List<GateView>): String {
        val g = gates.firstOrNull { it.gate == FLAG_GATE } ?: return "Calendar: learning your usual."
        return if (g.passed) "Green, yellow and red show your resting heart rate against your own usual. Tap a day."
        else "Calendar: learning your usual (${g.have.trimEnd('.')}; needs ${g.need.trimEnd('.')}). Tap a day for its details."
    }

    private fun calendar(f: ScienceFacade, deviceId: Long, today: LocalDate, gates: List<GateView>, hasTemp: Boolean): List<CalendarCell> {
        val colours = gates.any { it.gate == FLAG_GATE && it.passed }
        return f.nights(deviceId, today, CALENDAR_DAYS).map { cell(NightShown.of(it), colours, hasTemp) }
    }

    fun cell(n: NightReport, colours: Boolean, hasTemp: Boolean = true): CalendarCell {
        val d = n.flagDetail
        val detail = mutableListOf(n.day.toString())
        val delta = d["rhrDelta"]?.toDoubleOrNull()
        fun deltaLine() = delta?.let {
            // Whole bpm, signed; "+0 bpm vs your usual" for no difference (display rounding only).
            "${Formats.signedBpm(it)} vs your usual"
        }
        val (symbol, color) = when (n.flag) {
            NightFlag.ANNOTATED -> "◆" to CellColor.NONE
            NightFlag.GREEN -> if (colours) "●" to CellColor.GREEN else "·" to CellColor.NONE
            NightFlag.YELLOW -> if (colours) "●" to CellColor.YELLOW else "·" to CellColor.NONE
            NightFlag.RED -> if (colours) "●" to CellColor.RED else "·" to CellColor.NONE
            NightFlag.LEARNING, NightFlag.NO_DATA -> "·" to CellColor.NONE
        }
        when (n.flag) {
            NightFlag.LEARNING -> detail += if (!n.hasData && n.window == null) ScienceText.NOT_WORKED_OUT_SHORT
            else "learning: ${d["baselineNights"] ?: "0"} of ${d["needNights"] ?: "30"} nights"
            NightFlag.NO_DATA -> detail += if (!n.hasData && n.window == null) ScienceText.NOT_WORKED_OUT_SHORT
            else if (!n.hasData) ScienceText.GAP_NIGHT
            else "Not judged: needs a confirmed sleep window and enough readings"
            NightFlag.ANNOTATED -> {
                d["annotation"]?.let { detail += "kept out of your usual: $it" }
                deltaLine()?.let { detail += it }
            }
            else -> {
                if (colours) deltaLine()?.let { detail += it }
                else detail += "learning your usual"
            }
        }
        if (d["elevatedRun"] == "true" || d["elevatedNights"] != null) {
            // Tonight and at least 2 of the 4 nights before (the engine may give the exact count).
            val n5 = d["elevatedNights"]?.toIntOrNull()
            detail += if (n5 != null) "resting heart rate above your usual on $n5 of the last 5 nights"
            else "resting heart rate above your usual on at least 3 of the last 5 nights"
        }
        d["corroborating"]?.takeIf { it.isNotBlank() }?.let { c ->
            val names = c.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() && (hasTemp || !it.contains("temp", ignoreCase = true)) }
            // Metric keys (temp_nft) are shown by their labels.
            if (names.isNotEmpty()) detail += "moving the same way: ${names.joinToString(", ") { ScienceText.label(it).lowercase(Locale.ROOT) }}"
        }
        if (n.tags.isNotEmpty()) detail += "tags: " + n.tags.joinToString(", ") { ScienceText.tagLabel(it) }
        if (n.flag == NightFlag.YELLOW || n.flag == NightFlag.RED) {
            detail += "Common ordinary causes: alcohol, a late meal, hard training, short sleep, travel, a warm room."
        }
        return CalendarCell(n.day, symbol, color, detail)
    }

    // ---------------------------------------------------------------- 4. steps and energy

    private fun steps(
        f: ScienceFacade, deviceId: Long, today: LocalDate, cal: StepCalibrationView?, profile: UserProfile?,
        validations: List<ValidationView>,
    ): List<String> {
        val yesterday: DayReport = f.day(deviceId, today.minusDays(1))
        val now: DayReport = f.day(deviceId, today)
        val out = mutableListOf(
            "Yesterday: ${ScienceText.steps(yesterday, cal)}",
            "Today: ${ScienceText.steps(now, cal)}",
            "Steps: ${badgeFor(Metrics.STEPS, validations)}",
        )
        // The context bands are unlocked by the steps_calibrated gate: calibrated AND the paces agree.
        if (cal?.calibrated == true && cal.pacesAgree) out += ScienceText.STEPS_CONTEXT
        out += "Yesterday: ${ScienceText.energy(yesterday, profile != null)}"
        if (profile != null) out += "Today: ${ScienceText.energy(now, true)}"
        if (profile != null) out += "Energy: ${ScienceText.NOT_VALIDATED}"
        return out
    }

    // ---------------------------------------------------------------- 5. regularity

    private fun regularity(f: ScienceFacade, deviceId: Long, today: LocalDate, gates: List<GateView>): List<String> {
        val t = f.timing(deviceId, today)
        fun need(gate: String, fallback: String) = gates.firstOrNull { it.gate == gate }?.need?.trimEnd('.') ?: fallback
        // The index is shown only when its gate passed (7 consecutive days with a window, enough data).
        val sriOpen = gates.any { it.gate == "sleep_regularity" && it.passed }
        val nv = " · ${ScienceText.NOT_VALIDATED}"
        return listOf(
            (if (sriOpen) ScienceText.sri(t)?.let { it + nv } else null)
                ?: "Sleep regularity: ${need("sleep_regularity", "needs 7 days in a row with few gaps")}",
            ScienceText.midSleep(t)?.let { it + nv } ?: "Middle of sleep: needs 14 nights (${t.nights} so far)",
            ScienceText.socialJetlag(t)?.let { it + nv } ?: "Free-day shift: ${need("social_jetlag", "needs 14 nights")}",
        )
    }

    // ---------------------------------------------------------------- 6. tag effects

    private fun tagEffects(f: ScienceFacade, deviceId: Long): List<String> {
        val all = f.tagEffects(deviceId)
        val shown = all.mapNotNull { ScienceText.tagEffect(it) }
        if (shown.isEmpty()) return listOf(if (all.isEmpty()) "No clear tag effect yet." else "No clear tag effect yet (${all.size} tag and metric pairs checked).")
        return shown + "${shown.size} of ${all.size} comparisons shown."
    }

    // ---------------------------------------------------------------- data honesty

    /** Days the fallback share covers. */
    const val HONESTY_DAYS = 14

    private val HONESTY_LABELS = mapOf(
        "hr" to "Heart rate (5-minute readings)", "steps" to "Steps (hourly records)", "skin_temp_c" to "Finger temperature readings",
    )

    /**
     * The "Data honesty" card from the share per stored metric over the last [HONESTY_DAYS] days of values that may not
     * enter any metric. A description of the stored data, never a quality score; live heart rate is not listed.
     */
    fun honesty(shares: Map<String, Double>?, hasTemp: Boolean = true): List<String> {
        if (shares == null) return emptyList()
        val shown = shares.filterKeys { it != dev.ringlab.app.data.HomeSummary.LIVE_METRIC && (hasTemp || !it.contains("temp")) }
        if (shown.isEmpty()) return listOf("No readings stored in the last $HONESTY_DAYS days.")
        return listOf("Last $HONESTY_DAYS days, greyed (may be filled in by the ring's software):") +
            shown.toSortedMap().map { (metric, share) ->
                "${HONESTY_LABELS[metric] ?: metric}: ${Math.round(share * 100)}%"
            }
    }

    /** The share per metric from stored rows (hr_live excluded): rows whose tag is not usable, over all rows of the metric. */
    fun fallbackShares(rows: List<dev.ringlab.app.data.StoredSample>): Map<String, Double> =
        rows.filter { it.metric != dev.ringlab.app.data.HomeSummary.LIVE_METRIC }.groupBy { it.metric }
            .mapValues { (_, v) -> v.count { !it.tag.provenance.usable }.toDouble() / v.size }

    // ---------------------------------------------------------------- 7. locked

    private fun locked(f: ScienceFacade, deviceId: Long, night: NightReport?, gates: List<GateView>): List<String> {
        val out = gates.map { ScienceText.gate(it) }.toMutableList()
        val capture = card("capture", { f.captureCheck(deviceId).verdict }) { "no raw session checked" }
        val reason = night?.hrv?.reason ?: "needs a 25 Hz raw capture; this app's raw stream delivers about 1 sample per second"
        val breathing = night?.breathing?.reason ?: reason
        out += "HRV: ${ScienceText.locked(reason, capture)}"
        out += "Breathing rate: ${ScienceText.locked(breathing, capture)}"
        out += "Body activation: ${ScienceText.locked(reason, capture)}"
        return out
    }

    /** Before this local hour a reset with no night stored yet for today's wake date means tonight wakes today. */
    const val RESET_MORNING_HOUR = 4

    /**
     * The first wake date of a baseline reset pressed at [now]: nights are keyed by wake date, so "from tonight" is
     * normally tomorrow and last night (wake date today, old finger) stays in the old usual. Pressed after
     * midnight but before the morning ([RESET_MORNING_HOUR]) with no night window stored yet for today's wake date
     * ([lastNightHasWindow] false), the night still to come wakes today, so the new usual starts today.
     */
    fun resetStartDay(now: java.time.LocalDateTime, lastNightHasWindow: Boolean): LocalDate {
        val today = now.toLocalDate()
        return if (now.hour < RESET_MORNING_HOUR && !lastNightHasWindow) today else today.plusDays(1)
    }

    fun paceLabel(pace: String): String = pace.replaceFirstChar { it.titlecase(Locale.ROOT) }
}
