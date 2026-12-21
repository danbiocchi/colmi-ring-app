package dev.ringlab.app.ui.home

import dev.ringlab.app.data.UtcTime
import dev.ringlab.app.design.TimeStretch
import dev.ringlab.app.science.ChangeView
import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.ui.Estimate
import dev.ringlab.app.ui.NightShown
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.TrustModel
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.Direction
import dev.ringlab.core.science.Gates
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Learning progress of one gate: [have] of [need] nights. */
data class Learning(val have: Int, val need: Int, val title: String, val body: String)

/** What the "Last night" card shows. */
sealed interface LastNight {
    /** A sleep window was worked out. [soFar]: the night had not ended at the last sync (no asleep line, no badge). */
    data class Window(
        val onset: String,
        val wake: String,
        /** "~7 h 26 in bed"; "so far" for an unfinished night. */
        val inBed: String,
        val stretch: TimeStretch,
        /** Stretches without readings: drawn as the no-data pattern (crossed rings) on the bar, never bridged. */
        val gaps: List<TimeStretch>,
        /** "in bed ~23:42–07:08 ±30 min" (the full sentence, for Data and the claims lint). */
        val windowLine: String,
        val mark: TrustMarkKind,
        val badge: String?,
        /** Where the still block and the ring's record disagree; empty when they agree. v0.9: behind "Why?" only. */
        val edgeLines: List<String>,
        /** "no readings 02:10-03:40 (ring off the finger, ...)" per gap. */
        val gapLines: List<String>,
        /** "asleep ~6 h 35–7 h 05"; null for an unfinished night or when nothing can be said. */
        val asleepLine: String?,
        val asleepMark: TrustMarkKind,
        val asleepBadge: String?,
        val soFar: Boolean,
        /** v0.9: the spread of the window, said once: "±30 min" or "bedtime ±30 · wake ±73 min"; "" when none. */
        val windowNote: String = "",
        /** The validation words of the window ("Not validated on this ring" or the comparison); null for an unfinished night. */
        val validation: String? = null,
        val validated: Boolean = false,
        /** The same for time asleep; null when no asleep line is shown. */
        val asleepValidation: String? = null,
        val asleepValidated: Boolean = false,
        /**
         * v0.9: what the face leaves out, behind one "Why?": that the edges follow the ring's own record (not checked),
         * where the still block and that record disagree, and the grade words of the window.
         */
        val why: List<String> = emptyList(),
        /**
         * v0.14.1: [NightShown.STILL_ONLY] when the window comes from stillness alone (no ring record, heart rate not
         * confirming it): its "±" is only the hour bin, the edges may be further off. Null otherwise. The reason,
         * [NightShown.STILL_ONLY_WHY], is behind "Why?" ([why]).
         */
        val stillOnly: String? = null,
    ) : LastNight {
        /** Every sentence of the card, for the claims lint in tests. */
        fun allText(): List<String> =
            listOfNotNull(inBed, windowLine, windowNote, badge, asleepLine, asleepBadge, validation, asleepValidation, stillOnly) +
                edgeLines + gapLines + why

        /** What the card shows without a tap (v0.9): the clock with "~", the duration, the spread, gaps, asleep, one chip. */
        fun face(): List<String> = listOfNotNull(
            "${Estimate.tildeFor(mark)}$onset–$wake", inBed.takeIf { it.isNotEmpty() && !soFar }, windowNote.takeIf { it.isNotEmpty() },
            asleepLine, asleepBadge.takeIf { asleepMark == TrustMarkKind.DASHED },
        ) + gapLines + listOfNotNull(stillOnly, validation ?: asleepValidation)
    }

    /** No window to show. */
    data class Empty(
        val kind: Kind,
        val title: String,
        val body: String,
        /** What is drawn as no data on the small bar; empty = an empty track. */
        val gaps: List<TimeStretch>,
        val gapLines: List<String>,
        /** False = no bar at all (nothing is known about the night yet). */
        val showBar: Boolean,
    ) : LastNight {
        enum class Kind { NO_NIGHT, NOT_WORKED_OUT, GAP_NIGHT }
    }
}

/** The resting heart rate of last night. [value] "–" = nothing to show; the reason is in [lines]. */
data class RestingHrCard(
    val value: String,
    val unit: String?,
    val mark: TrustMarkKind,
    val lines: List<String>,
    /** The usual band of the bar; null = no usual yet, the bar is not drawn. */
    val usualMedian: Double?,
    val usualSpread: Double?,
    /** Last night's value on the bar. */
    val barValue: Double?,
    /** The validation words; null = no badge (nothing to validate, or the night is not finished). */
    val badge: String?,
    val validated: Boolean,
    /** The grade chip words ("rough estimate", "ring estimate"); null = no chip (no value). */
    val grade: String? = null,
)

/** Today's steps. [value] "–" = no total stored for today. */
data class StepsCard(
    val overline: String,
    val value: String,
    val mark: TrustMarkKind,
    val lines: List<String>,
    /** "as of 09:12": when the newest total of today was read; null when unknown. */
    val asOf: String?,
    /** The link to the counted walks; null once calibrated. */
    val walkLink: String?,
    /** The validation words; null when there is no step total to validate. */
    val badge: String? = null,
    val validated: Boolean = false,
    /** The grade chip words; null = no chip (no step total). */
    val grade: String? = null,
)

/** Today's heart-rate readings that may be filled in by the ring's software: a count ("8 of 233"), never a value. */
data class GreyedCard(val overline: String, val title: String, val text: String, val why: String? = null)

data class SyncCard(
    /** "Synced 09:12", "Last sync yesterday 21:40", "Last sync Wed 9 Dec 21:40", "Not synced yet". */
    val title: String,
    /** "Data at risk at the next midnight: SpO2, naps, ...": the detail behind "Which data?"; null when nothing is at risk. */
    val riskLine: String?,
    val syncedToday: Boolean,
    val neverSynced: Boolean,
)

/** The unusual-for-you note; only built when the app may message (ScienceText.isMessage). */
data class UnusualNote(
    val overline: String,
    /** "Resting heart rate: likely above your usual for 2 nights" */
    val headline: String,
    /** "7-night mean 58 bpm, your usual 54 bpm ±2" */
    val numbers: String,
    /** "Wed ~58, Thu ~59 bpm"; null without nightly values. */
    val nightly: String?,
    /** Possible reasons, never one cause as fact; null when the change is below your usual. */
    val reasons: String?,
    /** Tags of the last 3 days: "alcohol · Wed". */
    val tags: List<String>,
    /** The one validation mark of the card: "Not validated on this ring" or the comparison words. */
    val validation: String = ScienceText.NOT_VALIDATED,
    val validated: Boolean = false,
) {
    /** The caveat in short; the fixed explainer stays word for word behind "Why?". */
    val short: String get() = ScienceText.UNUSUAL_CAUSES_SHORT

    /**
     * The "7-night average …, your usual …" line stands on the face only when there are no nightly values.
     * With them it opens with "Why?": the Resting HR card just below shows the same average and usual with its grade
     * chip, and the face keeps the limit of 30 words.
     */
    val numbersOnFace: Boolean get() = nightly == null

    /** What the card shows without a tap, in order (the tag chips and the Day detail link aside). */
    fun face(): List<String> = listOf(overline.uppercase(), headline) + listOfNotNull(numbers.takeIf { numbersOnFace }, nightly) +
        listOf(short, WHY, validation)

    /** What opens with "Why?", in order. */
    fun why(): List<String> = listOfNotNull(numbers.takeIf { !numbersOnFace }, reasons) + ScienceText.UNUSUAL_EXPLAINER

    private companion object {
        const val WHY = "Why?"
    }
}

/** Everything the Home screen draws from stored data. Connection state is added by the screen (see [HomeTexts]). */
data class HomeModel(
    val today: LocalDate,
    /** "Fri 11 Dec" */
    val date: String,
    val lastNight: LastNight,
    /** Null once the trends gate has passed (or when the gates could not be read). */
    val learning: Learning?,
    /** True: the learning card stands alone (no night yet). False: it sits inside the resting heart rate card. */
    val learningStandalone: Boolean,
    val restingHr: RestingHrCard,
    val steps: StepsCard,
    val greyed: GreyedCard?,
    val sync: SyncCard,
    val unusual: UnusualNote?,
    val quietLine: String?,
)

/**
 * Builds [HomeModel]. Pure: it reads the engine and the store through [ScreenSources]
 * and composes every science sentence from [ScienceText]. Nothing here is a sample number; what is not known is said
 * to be not known.
 */
object HomeCards {
    const val NIGHTS_LOOKED_AT = 7
    const val NO_VALUE = "–"
    const val NO_NIGHT_TITLE = "No night yet"
    const val NO_NIGHT_BODY = "Wear the ring tonight and sync in the morning."
    const val NOT_WORKED_OUT_BODY = "No result is stored for last night yet."
    const val GAP_NIGHT_BODY = "Gaps are not filled in. Not used for trends or your usual."
    const val NEEDS_ONE_NIGHT = "needs one usable night"
    const val NOT_COMPARED = "not compared yet"
    const val NO_STEPS = "No steps from the ring yet today."
    const val SO_FAR = "so far"
    /** Greyed readings do not feed the trends; the Data legend says the same. */
    const val NOT_IN_TRENDS = "not in trends"
    const val AT_LEAST_SIGN = "≥ "
    const val WALK_LINK = "Counted walks →"
    const val NOT_SYNCED = "Not synced yet"
    const val RHR_OVERLINE = "Resting HR"
    const val STEPS_OVERLINE = "Steps"
    const val GREYED_OVERLINE = "HR today"
    const val UNUSUAL_OVERLINE = "Unusual for you"
    /** What the screen draws for a card without a value. */
    const val NO_VALUE_TEXT = "No value yet"
    const val RISK_TITLE = "Sync before midnight"
    const val RISK_BODY = "Some data on the ring is at risk."
    const val RISK_WHY = "Which data?"
    const val QUIET_ALL = "Last $NIGHTS_LOOKED_AT nights: nothing unusual for you."

    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val WEEKDAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
    private val HAVE = Regex("""(\d+) of (\d+)""")

    /** "Fri 11 Dec" */
    fun dateText(day: LocalDate): String = DATE.format(day)

    private fun hm(t: LocalDateTime): String = "%02d:%02d".format(Locale.ROOT, t.hour, t.minute)

    /** A failing engine call counts as "not known", never as a crash and never as a made-up value. */
    private fun <T> safe(read: () -> T): T? = try {
        read()
    } catch (e: Exception) {
        null
    } catch (e: NotImplementedError) {
        null
    }

    /** What Home shows when no ring was ever stored (the model of the screen before the first sync). */
    fun noRing(now: LocalDateTime): HomeModel {
        val today = now.toLocalDate()
        return HomeModel(
            today = today, date = dateText(today),
            lastNight = noNight(),
            learning = learningOf(0, Gates.TREND_NIGHTS), learningStandalone = true,
            restingHr = emptyRhr(NEEDS_ONE_NIGHT),
            steps = StepsCard(STEPS_OVERLINE, NO_VALUE, TrustMarkKind.NONE, listOf(NO_STEPS), null, null),
            greyed = null,
            sync = SyncCard(NOT_SYNCED, null, syncedToday = false, neverSynced = true),
            unusual = null, quietLine = null,
        )
    }

    fun build(src: ScreenSources): HomeModel {
        val f = src.science
        val id = src.deviceId
        val today = src.now.toLocalDate()

        val report = safe { f.night(id, today) }
        val nights = safe { f.nights(id, today, NIGHTS_LOOKED_AT) }.orEmpty()
        val gates = safe { f.gates(id) }.orEmpty()
        val day = safe { f.day(id, today) }
        val cal = safe { f.stepCalibration(id) }
        val change = safe { f.change(id, Metrics.RHR, today) }

        val learning = learning(gates)
        val anyNight = nights.any { it.hasData } || (learning?.have ?: 0) > 0 || gates.any { it.gate == Gates.TRENDS && it.passed }
        val lastNight = lastNight(report, neverSynced = src.lastSyncLocal == null, anyNightBefore = anyNight)
        val standalone = lastNight is LastNight.Empty && lastNight.kind == LastNight.Empty.Kind.NO_NIGHT

        val unusual = change?.let { c -> unusual(c, report, nights, tagsOfLastDays(src, today)) }
        return HomeModel(
            today = today, date = dateText(today),
            lastNight = lastNight,
            learning = learning, learningStandalone = standalone,
            restingHr = restingHr(report, lastNight, change, inCardLearning = learning != null && !standalone),
            steps = steps(day, cal, asOf(src, today)),
            greyed = greyed(day),
            sync = sync(src.lastSyncLocal, src.now, src.dataAtRisk),
            unusual = unusual,
            quietLine = quietLine(gates, nights),
        )
    }

    // ---------------------------------------------------------------- learning

    /** The trends gate as progress; null once it has passed or when its words hold no count. */
    fun learning(gates: List<GateView>): Learning? {
        val g = gates.firstOrNull { it.gate == Gates.TRENDS } ?: return null
        if (g.passed) return null
        val m = HAVE.find(g.have) ?: return null
        val need = m.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
        return learningOf(m.groupValues[1].toIntOrNull() ?: 0, need)
    }

    private fun learningOf(have: Int, need: Int) = Learning(
        have.coerceIn(0, need), need, "Learning your usual",
        "Comparisons start after $need usable nights.",
    )

    // ---------------------------------------------------------------- last night

    private fun noNight() = LastNight.Empty(
        LastNight.Empty.Kind.NO_NIGHT, NO_NIGHT_TITLE, NO_NIGHT_BODY, emptyList(), emptyList(), showBar = true,
    )

    private fun stretches(gaps: List<Pair<String, String>>) = gaps.map { TimeStretch(it.first, it.second) }

    /** A ring-derived value never gets a better mark than its stored grade; a value without a stored tag is drawn hollow. */
    private fun markOf(m: MetricView): TrustMarkKind {
        val provenance = if (m.provenance == Provenance.NO_DATA && m.value != null) Provenance.RING_REPORTED else m.provenance
        return TrustModel.markOf(m.grade, provenance)
    }

    private fun badgeOf(m: MetricView): String {
        val provenance = if (m.provenance == Provenance.NO_DATA && m.value != null) Provenance.RING_REPORTED else m.provenance
        return TrustModel.badgeText(m.grade, provenance)
    }

    fun lastNight(stored: NightReport?, neverSynced: Boolean, anyNightBefore: Boolean): LastNight {
        // v0.14.1: the card shows the gaps of the window it shows (clipped to it), each once, and a time asleep that
        // fits in that window (NightShown). A gap that crosses an edge or touches it from outside is one edge note.
        val edgeGapLines = stored?.let { NightShown.edgeGapLines(it) }.orEmpty()
        val listedGaps = stored?.let { NightShown.listedGaps(it) }.orEmpty()
        val stillOnly = stored?.let { NightShown.stillOnly(it) }
        val report = stored?.let { NightShown.of(it) }
        val w = report?.window
        if (report == null || w == null) {
            // No nightly row is stored: not worked out, which is not a night without data.
            return if (neverSynced && !anyNightBefore) noNight()
            else LastNight.Empty(
                LastNight.Empty.Kind.NOT_WORKED_OUT, ScienceText.NOT_WORKED_OUT_SHORT.replaceFirstChar { it.uppercase() },
                NOT_WORKED_OUT_BODY, emptyList(), emptyList(), showBar = false,
            )
        }
        val line = ScienceText.sleepWindow(w)
        val onset = ScienceText.clockText(w.detail["onset"])
        val wake = ScienceText.clockText(w.detail["wake"])
        val gapLines = listedGaps.map { ScienceText.gap(it.first, it.second) }
        if (!report.hasData || line == null || onset == null || wake == null) {
            if (!anyNightBefore) return noNight()
            // A night without data is no data from end to end unless the engine names the stretches.
            val noData = stretches(NightShown.onAxis(report.gapsText)).ifEmpty { listOf(TimeStretch("21:00", "09:00")) }
            return LastNight.Empty(LastNight.Empty.Kind.GAP_NIGHT, ScienceText.GAP_NIGHT, GAP_NIGHT_BODY, noData, gapLines, showBar = true)
        }
        val soFar = ScienceText.provisional(w)
        // The gaps are named once, in their own lines: the asleep sentence does not repeat them (v0.14.1).
        val asleep = if (soFar) null else ScienceText.asleep(report.asleep, w, emptyList())
        // Time asleep is a rough estimate whatever was stored with it: never drawn better than hollow.
        val asleepGreyed = report.asleep?.let { TrustModel.greyed(it.grade, it.provenance) } == true
        val asleepMark = if (asleepGreyed) TrustMarkKind.DASHED else TrustMarkKind.HOLLOW
        return LastNight.Window(
            onset = onset, wake = wake,
            inBed = when {
                soFar -> "so far"
                w.value != null -> "${ScienceText.tilde(w.grade)}${ScienceText.duration(w.value.roundToInt())} in bed"
                else -> ""
            },
            stretch = TimeStretch(onset, wake),
            gaps = stretches(NightShown.onAxis(report.gapsText)),
            windowLine = line,
            mark = markOf(w),
            badge = if (soFar) null else badgeOf(w),
            edgeLines = ScienceText.edgeDisagreementNamed(w),
            gapLines = gapLines + edgeGapLines,
            asleepLine = asleep?.let { asleepFace(it) },
            asleepMark = asleepMark,
            asleepBadge = when {
                asleep == null -> null
                asleepGreyed -> TrustModel.badgeText(Grade.X, Provenance.RING_REPORTED)
                else -> TrustModel.badgeText(Grade.C, Provenance.RING_REPORTED)
            },
            soFar = soFar,
            windowNote = if (soFar) "" else ScienceText.windowSpread(w).let { (a, b) -> Estimate.edges(a, b) }.orEmpty(),
            // Every number carries its validation words; a night that has not ended has none yet.
            validation = if (soFar) null else ScienceText.badge(w.validation),
            validated = !soFar && w.validation != null,
            asleepValidation = if (asleep == null) null else ScienceText.badge(report.asleep?.validation),
            asleepValidated = asleep != null && report.asleep?.validation != null,
            why = if (soFar) emptyList() else ScienceText.windowWhy(w) + listOfNotNull(
                badgeOf(w).takeIf { it.isNotEmpty() }?.let { "Bedtime and wake: $it." },
                asleep?.let { "Time asleep: ${TrustModel.badgeText(if (asleepGreyed) Grade.X else Grade.C, Provenance.RING_REPORTED)}." },
            ),
            stillOnly = stillOnly,
        )
    }

    /**
     * The window sentence without the times (the card shows them large): what stands in its brackets, its parts joined
     * by " · ". The grade words are left out when the chip next to the line says the same.
     */
    fun windowNote(windowLine: String, badge: String?): String {
        val inside = inBrackets(windowLine) ?: return ""
        val parts = inside.split("; ")
        val last = parts.last().removePrefix("○ ").removePrefix("~ ")
        val keep = if (parts.size > 1 && !badge.isNullOrEmpty() && last == badge) parts.dropLast(1) else parts
        return keep.joinToString(" · ")
    }

    /**
     * Time asleep on the hero: "asleep ~6 h 51–9 h 49". The two-sided range stays; the hollow mark says "rough
     * estimate" (v0.9: no chip). Older texts with the words in brackets lose them.
     */
    fun asleepFace(line: String): String =
        line.replace(" (rough estimate)", "").replace("(rough estimate, ", "(")

    // ---------------------------------------------------------------- resting heart rate

    private fun emptyRhr(reason: String) = RestingHrCard(NO_VALUE, null, TrustMarkKind.NONE, listOf(reason), null, null, null, null, false)

    /** "54 bpm (ring estimate, 61 of 82 expected readings)" -> "ring estimate, 61 of 82 expected readings". */
    private fun inBrackets(text: String): String? =
        text.substringAfter('(', "").substringBeforeLast(')', "").takeIf { it.isNotBlank() }

    fun restingHr(report: NightReport?, lastNight: LastNight, change: ChangeView?, inCardLearning: Boolean): RestingHrCard {
        if (lastNight is LastNight.Empty) {
            return when (lastNight.kind) {
                LastNight.Empty.Kind.NO_NIGHT -> emptyRhr(NEEDS_ONE_NIGHT)
                LastNight.Empty.Kind.NOT_WORKED_OUT -> emptyRhr(ScienceText.NOT_WORKED_OUT_SHORT)
                LastNight.Empty.Kind.GAP_NIGHT -> emptyRhr(ScienceText.restingHr(null))
            }
        }
        val r = report?.rhr
        if (report == null || r == null || r.status == MetricStatus.NO_DATA) return emptyRhr(ScienceText.restingHr(r))
        val text = ScienceText.restingHr(r)
        if (ScienceText.provisional(r) && r.value != null) {
            // A night synced before it ended: the value so far, no comparison, no badge.
            return RestingHrCard(
                "~" + ScienceText.d0(r.value), "bpm so far", markOf(r), listOfNotNull(inBrackets(text)), null, null, null, null, false,
            )
        }
        if (r.status != MetricStatus.OK || r.value == null) return emptyRhr(text)

        val lines = mutableListOf<String>()
        // "last night, from ring readings · 95 of 109 expected readings": provenance and coverage; the grade words
        // are the chip under the value.
        val expected = ScienceText.expectedOf(r)
        val n = r.n ?: 0
        // v0.9: "last night · 93 of 106 expected readings": the "~" on the value says it is an estimate from the ring.
        lines += "last night · " + if (expected != null) ScienceText.coverage(n, expected) else "$n readings"
        val base = r.baseline
        val hasUsual = base != null && base.state != BaselineState.NONE && base.median != null
        var spread: Double? = null
        if (hasUsual) {
            spread = (change?.usualSpread ?: base!!.robustSd)?.takeIf { it > 0.0 }
            if (change != null && change.mean7 != null && change.delta != null) {
                // "your usual 54 ±2 · 7-night average 55 · no meaningful change": one line, the usual first. A line
                // over 12 words ("… · above your usual for 2 nights") puts the change words on their own line.
                // The 7-night average is a ring number, as on Trends: "7-night average ~57".
                lines += rowsOf(markAverage(ScienceText.compactChange(change, base!!.nights), markOf(r)))
            } else {
                lines += ScienceText.usualWords(Metrics.RHR, base, ScienceText.usualNights(report.flagDetail))
            }
        } else if (inCardLearning) {
            // The learning segments under the value say how far the usual is.
            lines += NOT_COMPARED
        } else {
            lines += ScienceText.usualWords(Metrics.RHR, base, ScienceText.usualNights(report.flagDetail))
        }
        return RestingHrCard(
            value = Estimate.mark(ScienceText.d0(r.value), markOf(r)), unit = "bpm", mark = markOf(r), lines = lines,
            usualMedian = if (hasUsual) base!!.median else null,
            usualSpread = if (hasUsual) spread else null,
            barValue = r.value,
            badge = ScienceText.badge(r.validation), validated = r.validation != null,
            grade = badgeOf(r),
        )
    }

    /** "7-night average 57" -> "7-night average ~57" for an estimate; a greyed value keeps no "~". */
    internal fun markAverage(line: String, mark: TrustMarkKind): String {
        val t = Estimate.tildeFor(mark)
        return if (t.isEmpty()) line else AVERAGE.replace(line) { "${it.groupValues[1]}$t${it.groupValues[2]}" }
    }

    private val AVERAGE = Regex("""(7-night average )(\d)""")

    /** One list row holds at most 12 words; a longer "a · b · c" line becomes "a · b" and "c". */
    internal fun rowsOf(line: String): List<String> {
        val words = line.split(Regex("[\\s\u00A0\u202F]+")).count { w -> w.any { it.isLetterOrDigit() } }
        val parts = line.split(" · ")
        if (words <= ROW_WORDS || parts.size < 2) return listOf(line)
        return listOf(parts.dropLast(1).joinToString(" · "), parts.last())
    }

    const val ROW_WORDS = 12

    // ---------------------------------------------------------------- steps and greyed readings

    fun steps(day: DayReport?, cal: StepCalibrationView?, asOf: String?): StepsCard {
        val s = day?.steps
        val overline = STEPS_OVERLINE
        val link = if (cal != null && !cal.calibrated) WALK_LINK else null
        if (day == null || s == null || s.status == MetricStatus.NO_DATA || s.value == null) {
            return StepsCard(overline, NO_VALUE, TrustMarkKind.NONE, listOf(NO_STEPS), null, link)
        }
        val agree = cal != null && cal.calibrated && cal.pacesAgree && s.value2 != null
        val mark = when {
            // The full greyed rule (grade X, or a value the ring's software may have filled in).
            s.grade == Grade.X || TrustModel.greyed(s.grade, s.provenance) -> TrustMarkKind.DASHED
            agree && s.grade != Grade.C -> TrustMarkKind.HALF
            else -> TrustMarkKind.HOLLOW
        }
        // A finished day with hours without data is a lower bound: the big number says so too, not only the line under it.
        val atLeast = !day.soFar && s.status != MetricStatus.OK
        // Today's count is a part-day total; "so far" stands with its time,
        // above the validation mark, not as a loose footer under it.
        // A line that already says "so far" (the calibrated count) keeps it; it is not said twice.
        val lines = stepsLines(day, cal)
        val soFarLine = if (day.soFar && lines.none { SO_FAR in it }) listOf(if (asOf != null) "so far · ${asOf.removePrefix("as of ")}" else SO_FAR) else emptyList()
        return StepsCard(
            overline, if (atLeast) AT_LEAST_SIGN + ScienceText.count(s.value) else Estimate.mark(ScienceText.count(s.value), mark), mark,
            soFarLine + lines, if (day.soFar) null else asOf, link,
            badge = ScienceText.badge(s.validation), validated = s.validation != null,
            grade = if (mark == TrustMarkKind.DASHED) TrustModel.GREYED_WORDS
            else ScienceText.plainGradeWords(s.grade ?: if (s.value2 == null) Grade.C else null).ifEmpty { null },
        )
    }

    /**
     * The lines under the step total: "ring count · not calibrated" before the counted walks; "at least 6,200
     * steps (3 h without data)" for a finished day with gaps; the calibrated count with the hand note once calibrated.
     */
    fun stepsLines(day: DayReport, cal: StepCalibrationView?): List<String> {
        val s = day.steps ?: return emptyList()
        val v = s.value ?: return emptyList()
        val out = mutableListOf<String>()
        val calibrated = s.value2
        out += if (calibrated == null && cal != null && !cal.calibrated) "ring count · not calibrated" else "ring count"
        val gap = if (day.gapHoursDaytime > 0) " (${ScienceText.hours(day.gapHoursDaytime)} without data)" else ""
        if (!day.soFar && s.status != MetricStatus.OK) out += "at least ${ScienceText.count(v)} steps$gap"
        else if (gap.isNotEmpty()) out += gap.trim().removePrefix("(").removeSuffix(")")
        if (calibrated != null) {
            val pre = if (day.soFar) "so far ~" else if (s.status != MetricStatus.OK) "at least " else "~"
            out += "$pre${ScienceText.count(calibrated)} ${ScienceText.STEPS_HAND_NOTE}"
            if (cal != null && cal.calibrated && !cal.pacesAgree) out += "calibrated, paces disagree"
        }
        return out
    }

    /** "as of 09:12" from the newest total the ring gave for today; null when there is none. */
    private fun asOf(src: ScreenSources, today: LocalDate): String? {
        val t = safe { src.extra.latestTodayTotals(src.deviceId) } ?: return null
        if (t.localDate != today.toString()) return null
        return asOfText(t.tUtc, src.zone)
    }

    fun asOfText(tUtc: String, zone: ZoneId): String? = try {
        "as of " + hm(UtcTime.parse(tUtc).atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime())
    } catch (e: Exception) {
        null
    }

    fun greyed(day: DayReport?): GreyedCard? {
        if (day == null || day.hrFlagged <= 0) return null
        val total = day.hrCount + day.hrFlagged
        // "8 of 236 greyed" under "HR today", then the provenance words as on Day detail,
        // so the line stays within 12 words. Every caveat stays: greyed, may be filled in, not in trends.
        // v0.9: weak data says less; the count and "not in trends" stay, what greyed means is behind "Why?".
        return GreyedCard(GREYED_OVERLINE, "${day.hrFlagged} of $total greyed", NOT_IN_TRENDS, why = TrustModel.GREYED_WORDS.replaceFirstChar { it.uppercase() } + ".")
    }

    // ---------------------------------------------------------------- sync

    fun sync(last: LocalDateTime?, now: LocalDateTime, atRisk: List<String>): SyncCard {
        val risk = if (atRisk.isEmpty()) null else "Data at risk at the next midnight: ${atRisk.joinToString(", ")}."
        if (last == null) return SyncCard(NOT_SYNCED, risk, syncedToday = false, neverSynced = true)
        val today = now.toLocalDate()
        val day = last.toLocalDate()
        val title = when {
            !day.isBefore(today) -> "Synced ${hm(last)}"
            day == today.minusDays(1) -> "Last sync yesterday ${hm(last)}"
            else -> "Last sync ${dateText(day)} ${hm(last)}"
        }
        return SyncCard(title, risk, syncedToday = !day.isBefore(today), neverSynced = false)
    }

    // ---------------------------------------------------------------- unusual for you, the quiet line

    private fun tagsOfLastDays(src: ScreenSources, today: LocalDate): List<Pair<LocalDate, String>> =
        (0L..2L).flatMap { back ->
            val d = today.minusDays(back)
            safe { src.science.tagsOn(d) }.orEmpty().map { d to it.first }
        }

    /** Only when the app may message (grade A or B, a usual that is not provisional, a likely change). */
    fun unusual(c: ChangeView, report: NightReport?, nights: List<NightReport>, tags: List<Pair<LocalDate, String>>): UnusualNote? {
        if (!ScienceText.isMessage(c)) return null
        val sentence = ScienceText.change(c, report?.rhr?.baseline?.nights)
        val shown = nights.filter { n ->
            n.rhr?.let { it.status == MetricStatus.OK && it.value != null && !ScienceText.provisional(it) && markOf(it) != TrustMarkKind.DASHED } == true
        }
            .take(maxOf(2, c.nightsBeyond).coerceAtMost(NIGHTS_LOOKED_AT))
            .reversed()
        // The words follow the weakest stored grade among the shown nights: one rough estimate makes the line one.
        val rough = shown.any { markOf(it.rhr!!) != TrustMarkKind.HALF }
        val words = TrustModel.markWords(if (rough) TrustMarkKind.HOLLOW else TrustMarkKind.HALF)
        // v0.9: "Wed ~58, Thu ~59 bpm": the "~" carries the estimate, "○" a rough one; the grade words go to "Why?".
        val nightly = if (shown.isEmpty()) null
        else shown.joinToString(", ") { "${WEEKDAY.format(it.day)} ~${ScienceText.d0(it.rhr!!.value!!)}" } + " bpm" + if (rough) " ○" else ""
        return UnusualNote(
            overline = UNUSUAL_OVERLINE,
            headline = ScienceText.label(Metrics.RHR) + ": " + sentence.substringAfter(": "),
            numbers = sentence.substringBefore(": "),
            nightly = nightly,
            // The tag chips on the card name the tags, so the reasons do not start "You tagged …".
            reasons = listOfNotNull(
                if (nightly != null) "Nightly values: $words." else null,
                if (c.direction == Direction.ABOVE) ScienceText.possibleReasons(tags.map { it.second }, lead = false) else null,
            ).joinToString(" ").ifEmpty { null },
            tags = tags.map { (d, tag) -> "${ScienceText.tagLabel(tag)} · ${WEEKDAY.format(d)}" },
            validation = ScienceText.badge(report?.rhr?.validation),
            validated = report?.rhr?.validation != null,
        )
    }

    /**
     * Said only when the calendar gate has passed and none of the last 7 nights is yellow or red. Nights that could
     * not be judged (no data, tagged, learning) are not counted as quiet: the line then names how many were judged.
     */
    fun quietLine(gates: List<GateView>, nights: List<NightReport>): String? {
        if (gates.none { it.gate == Gates.NIGHT_FLAGS && it.passed }) return null
        val last = nights.take(NIGHTS_LOOKED_AT)
        if (last.any { it.flag == NightFlag.YELLOW || it.flag == NightFlag.RED }) return null
        val judged = last.count { it.flag == NightFlag.GREEN }
        return when {
            judged == 0 -> null
            judged >= NIGHTS_LOOKED_AT -> QUIET_ALL
            else -> "Last $NIGHTS_LOOKED_AT nights: nothing unusual for you ($judged judged)."
        }
    }
}
