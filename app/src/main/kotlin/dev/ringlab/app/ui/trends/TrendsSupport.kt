package dev.ringlab.app.ui.trends

import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.science.TimingView
import dev.ringlab.app.ui.GateFormat
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.TrustModel
import dev.ringlab.core.science.BaselineCalc
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Learning progress of the usual: [have] of [need] nights, from the gate or the baseline, never a fixed number. */
data class TrendLearning(val title: String, val have: Int, val need: Int, val body: String)

/** The newest stored value of a metric: its view, the plotted number and its day. */
internal data class Latest(val view: MetricView, val value: Double, val day: LocalDate)

/** What the Trends models share: which values count, how they are named, marked and worded. Pure. */
internal object TrendsSupport {
    const val TREND_GATE = "trends_14_nights"
    const val RAW_GATE = "raw_25hz"
    val TEMP_GATES = setOf("temperature_deviation", "temperature_validated")
    const val DASH = "–"
    const val LEARNING_TITLE = "Learning your usual"
    const val NO_READING = "no reading yet"

    /** The metrics the engine compares with the user's usual (science.change), in the order of the list. */
    fun compared(hasTemp: Boolean): List<String> = buildList {
        add(Metrics.RHR)
        if (hasTemp) add(Metrics.TEMP)
        addAll(listOf(Metrics.SLEEP_TIB, Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.STEPS))
    }

    val DAY_METRICS = setOf(Metrics.STEPS, Metrics.ENERGY)

    /** A failing read gives [fallback]; it never breaks the other cards. */
    inline fun <T> safe(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        fallback
    } catch (e: NotImplementedError) {
        fallback
    }

    private val DAY_FORMAT = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

    /** "4 Dec" */
    fun dayLabel(d: LocalDate): String = d.format(DAY_FORMAT)

    /** The whole numbers in a gate text: "9 of 14 nights" gives 9 and 14. */
    fun intsOf(text: String): List<Int> = Regex("\\d+").findAll(text).mapNotNull { it.value.toIntOrNull() }.toList()

    /** Nights the usual needs before anything is compared: from the trends gate, else the engine's own minimum. */
    fun needNights(gates: List<GateView>): Int =
        gates.firstOrNull { it.gate == TREND_GATE }?.let { intsOf(it.have).getOrNull(1) } ?: BaselineCalc.MIN_NIGHTS

    /** Nights the resting-heart-rate usual holds, as the trends gate counts them. */
    fun haveNights(gates: List<GateView>): Int? =
        gates.firstOrNull { it.gate == TREND_GATE }?.let { intsOf(it.have).firstOrNull() }

    fun learningBody(need: Int): String =
        "Comparisons start after $need usable nights."

    /** The stored view of a night metric. Bedtime, wake time and the middle of sleep come from the sleep window. */
    fun nightView(n: NightReport, metric: String): MetricView? = when (metric) {
        Metrics.RHR -> n.rhr
        Metrics.TEMP -> n.temp
        Metrics.SLEEP_TIB, Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.SLEEP_MID -> n.window
        Metrics.SLEEP_ASLEEP -> n.asleep
        else -> null
    }

    /** A value that may be plotted: worked out, finished, and not greyed. */
    fun usable(v: MetricView?): Boolean =
        v != null && v.status == MetricStatus.OK && !ScienceText.provisional(v) && !TrustModel.greyed(v.grade, v.provenance)

    /** Bedtime as minutes from midnight of the wake date: an evening time is negative, as the engine stores it. */
    fun onsetMinutes(w: MetricView): Double? = ScienceText.minutesOf(w.detail["onset"])?.let { if (it >= 720) it - 1440.0 else it.toDouble() }

    fun wakeMinutes(w: MetricView): Double? = ScienceText.minutesOf(w.detail["wake"])?.toDouble()

    /**
     * The number a night contributes to the chart of [metric]; null = no dot. A night that is not finished, has no
     * reliable reading or is greyed never gives a dot. Time asleep is a range: the dot is its middle.
     */
    fun nightValue(n: NightReport, metric: String): Double? {
        if (!n.hasData || ScienceText.provisional(n.window)) return null
        val v = nightView(n, metric)?.takeIf { usable(it) } ?: return null
        return when (metric) {
            Metrics.RHR, Metrics.TEMP, Metrics.SLEEP_TIB -> v.value
            Metrics.SLEEP_ONSET -> onsetMinutes(v)
            Metrics.SLEEP_WAKE -> wakeMinutes(v)
            Metrics.SLEEP_MID -> {
                val on = onsetMinutes(v)
                val wake = wakeMinutes(v)
                if (on == null || wake == null) null else (on + wake) / 2.0
            }
            Metrics.SLEEP_ASLEEP -> {
                val high = v.value
                val low = v.value2
                if (high == null || low == null) null else (high + low) / 2.0
            }
            else -> null
        }
    }

    fun dayView(d: DayReport, metric: String): MetricView? = if (metric == Metrics.ENERGY) d.energy else d.steps

    /** A full day's value; today ("so far") and a day with an incomplete record never give a dot. */
    fun dayValue(d: DayReport, metric: String): Double? {
        if (d.soFar) return null
        return dayView(d, metric)?.takeIf { usable(it) }?.value
    }

    /** True when a tag keeps the night out of the usual (illness, vaccination and their carry-over). */
    fun keptOut(n: NightReport?): Boolean = n != null && (n.flag == NightFlag.ANNOTATED || n.flagDetail["annotation"] != null)

    /** The newest night (newest first in [nights]) that gives a value for [metric]. */
    fun latestNight(nights: List<NightReport>, metric: String): Latest? {
        for (n in nights) {
            val value = nightValue(n, metric) ?: continue
            val view = nightView(n, metric) ?: continue
            return Latest(view, value, n.day)
        }
        return null
    }

    fun latestDay(days: List<DayReport>, metric: String): Latest? {
        for (d in days) {
            val value = dayValue(d, metric) ?: continue
            val view = dayView(d, metric) ?: continue
            return Latest(view, value, d.day)
        }
        return null
    }

    /** "last night", "night to 4 Dec"; for day metrics "yesterday", "4 Dec". */
    fun whenWords(metric: String, day: LocalDate, today: LocalDate): String =
        if (metric in DAY_METRICS) {
            if (day == today.minusDays(1)) "yesterday" else dayLabel(day)
        } else {
            if (day == today) "last night" else "night to ${dayLabel(day)}"
        }

    /**
     * The grade the mark and badge are drawn from: the stored grade of the newest value, lowered to C when the engine
     * says the comparison is grade C ([forcedC]). Never raised. A greyed value stays greyed.
     */
    fun gradeOf(latest: MetricView?, forcedC: Boolean): Grade? = when {
        latest?.grade == Grade.X -> Grade.X
        forcedC -> Grade.C
        else -> latest?.grade
    }

    /** Every value on these screens comes from the ring's own records: without a stored provenance it is a ring estimate. */
    fun provenanceOf(latest: MetricView?): Provenance = when (val p = latest?.provenance) {
        null, Provenance.NO_DATA -> Provenance.RING_REPORTED
        else -> p
    }

    fun markOf(latest: MetricView?, forcedC: Boolean, hasValue: Boolean): TrustMarkKind =
        if (!hasValue) TrustMarkKind.NONE else TrustModel.markOf(gradeOf(latest, forcedC), provenanceOf(latest))

    fun badgeOf(latest: MetricView?, forcedC: Boolean, hasValue: Boolean): String? =
        if (!hasValue) null else TrustModel.badgeText(gradeOf(latest, forcedC), provenanceOf(latest))

    /** The engine's rule for a comparison that is "trend only" (as HealthModel applies it). */
    fun forcedC(metric: String, blockedBy: String?, latest: MetricView?, cal: StepCalibrationView?): Boolean = when {
        blockedBy == "grade C" -> true
        metric == Metrics.TEMP -> latest?.grade != Grade.A && latest?.grade != Grade.B
        metric == Metrics.STEPS -> cal == null || !cal.calibrated || !cal.pacesAgree
        metric == Metrics.SLEEP_ASLEEP || metric == Metrics.ENERGY -> true
        else -> false
    }

    /** The part of a ScienceText.change sentence after the numbers: "no meaningful change", "too early to say", ... */
    fun changeTail(full: String): String = full.substringAfterLast(": ")

    private val UNIT = Regex("""(\d) (bpm|steps|kcal|°C|ms)\b""")

    /** "your usual 55 bpm ±1" -> "your usual 55 ±1": the unit stands next to the value on the same row. */
    fun dropUnit(text: String): String = text.replace(UNIT, "$1")

    /** "learning your usual: 0 of 14 nights" -> "learning 0 of 14"; "learning your usual" -> "learning". */
    fun shortLearning(words: String): String =
        Regex("""^learning your usual: (\d+) of (\d+) nights$""").matchEntire(words)?.let { "learning ${it.groupValues[1]} of ${it.groupValues[2]}" }
            ?: if (words == "learning your usual") "learning" else words

    /** The usual of a ScienceText.change sentence: "your usual 54 bpm ±2 (provisional, 19 nights)"; null without one. */
    fun changeUsual(full: String): String? {
        val head = full.substringBeforeLast(": ", "")
        val marker = ", your usual"
        if (marker !in head) return null
        return "your usual" + head.substringAfter(marker)
    }

    /** The three sleep-timing lines: each value, or the words for what it still needs (as the Health tab said them). */
    fun timingLines(t: TimingView, gates: List<GateView>): List<String> {
        fun need(gate: String, fallback: String) = gates.firstOrNull { it.gate == gate }?.need?.trimEnd('.') ?: fallback
        val sriOpen = gates.any { it.gate == "sleep_regularity" && it.passed }
        // The screen carries "Not validated on this ring" once; each line is short.
        return listOf(
            ScienceText.midSleep(t) ?: "Middle of sleep: ${minOf(t.nights, BaselineCalc.MIN_NIGHTS)} of ${BaselineCalc.MIN_NIGHTS} nights",
            (if (sriOpen) ScienceText.sri(t) else null)
                ?: "Sleep regularity: needs ${GateFormat.needShort("sleep_regularity", need("sleep_regularity", "7 days in a row"))}",
            ScienceText.socialJetlag(t) ?: "Free-day shift: needs ${GateFormat.needShort("social_jetlag", need("social_jetlag", "14 nights in 28"))}",
        )
    }

    fun gatesOf(f: ScienceFacade, deviceId: Long, hasTemp: Boolean): List<GateView> =
        safe(emptyList()) { f.gates(deviceId) }.filter { hasTemp || it.gate !in TEMP_GATES }
}
