package dev.ringlab.app.ui

import dev.ringlab.app.science.ChangeView
import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.FlagStats
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.science.TagEffectView
import dev.ringlab.app.science.TimingView
import dev.ringlab.app.science.ValidationView
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.ChangeTier
import dev.ringlab.core.science.Direction
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.FirmwareRules
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.ValueTag
import dev.ringlab.core.science.TagNames
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * The only place user-facing science sentences are built. Pure Kotlin:
 * every screen calls it, and ScienceTextTest / HealthModelTest pass every sentence through
 * ClaimsLint. The fixed texts are kept here AND in res/values/strings_science.xml;
 * a test asserts both copies are equal.
 */
object ScienceText {
    // ---------------------------------------------------------------- fixed texts

    const val CANNOT_BP_GLUCOSE =
        "This ring cannot measure blood pressure or blood glucose. No ring has been shown to measure them reliably. The app never asks the ring for them."
    const val CANNOT_SPO2 =
        "Oxygen saturation is not measurable on this ring. The ring's software cannot report values below 93% and " +
            "fills background readings with 96-99%, so its numbers say nothing about low oxygen."
    const val CANNOT_STAGES =
        "Sleep stages are not measurable on this ring. The ring's software draws its light, deep and REM split at " +
            "random, so the app shows only when you were asleep."
    const val CANNOT_STRESS =
        "Stress is not measurable on this ring. The ring's stress and HRV numbers are made up by its software."
    const val VENDOR_BANNER =
        "Vendor values. These numbers are made up or substituted by the ring's software. They are not measurements " +
            "and the app does not use them."
    const val UNUSUAL_EXPLAINER =
        "A yellow or red night means your resting heart rate was above your own usual. Most such nights have " +
            "ordinary causes: alcohol, a late meal, hard training, short sleep, travel, a warm room. In one study of " +
            "other devices about 1 ordinary day in 8 was flagged. Even with a much stricter rule, at the height of " +
            "the pandemic only about 15 of 100 flagged days were an infection, and in ordinary times fewer. This is " +
            "not validated on this ring."
    const val STEPS_HAND_NOTE = "corrected with your walking ratio; hand movements can still add steps"
    const val NOT_VALIDATED = "Not validated on this ring"
    const val STEPS_CONTEXT =
        "Studies link about 7,000 steps a day with better health; gains level off around 6,000-8,000 a day at 60 " +
            "and over and 8,000-10,000 under 60. Those studies used other devices."
    const val ENERGY_NOTE =
        "A rough estimate: the resting figure is typically within about 10% and can be off by more; activity is " +
            "counted from steps only."
    // ---------------------------------------------------------------- v0.8 short faces
    // A card shows the short text; the fixed text above stays word for word behind "Why?". Each short text is also in
    // res/values/strings_science.xml (StringsScienceTest keeps both copies equal). None of the keys starts with cannot_.

    const val NOT_VALIDATED_SHORT = "not validated"
    const val UNUSUAL_SHORT = "Yellow or red: resting heart rate above your usual. Most have ordinary causes."
    /**
     * The caveat in short on a card that already says "above your usual" in its title (Home "Unusual
     * for you", the yellow and red Day-detail card). The same last sentence as [UNUSUAL_SHORT]; the fixed text stays
     * word for word behind "Why?", and the card keeps its validation mark.
     */
    const val UNUSUAL_CAUSES_SHORT = "Most have ordinary causes."
    const val VENDOR_SHORT = "Made up or filled in by the ring's software. Not measurements; not used."
    // The finding is about this firmware; the same words as the Rings row ("not used").
    const val RING_NOTE_SHORT =
        "This firmware makes up HRV, stress and SpO2: not used. Heart rate and temperature: screened first."
    const val LIMITS_BP_SHORT = "This ring cannot measure blood pressure or blood glucose."
    const val LIMITS_SPO2_SHORT = "Not measurable on this ring."
    const val LIMITS_STAGES_SHORT = "Not measurable on this ring; the app shows only when you slept."
    const val LIMITS_STRESS_SHORT = "Not measurable on this ring."
    const val RAW_CANNOT_SHORT = "Oxygen saturation and stress are not measurable on this ring."

    /** The one line above lists of days with greyed readings and gaps (Data); the gap causes are behind "Why?". */
    const val GREYED_HEAD = "Greyed: may be filled in by the ring's software."
    const val GAP_WHY_LABEL = "Why?"
    /** On Data the gap causes stand under the list's key lines, away from any gap line: the label names them. */
    const val GAP_WHY_DATA_LABEL = "Why no readings?"

    const val PROFILE_PROMPT = "Add your profile to see an estimate."
    const val RING_NOTE =
        "On this firmware the ring's HRV, stress and SpO2 numbers are made up by its software and the app ignores " +
            "them. Heart rate and temperature are used after screening."

    // ---------------------------------------------------------------- firmware 1.0 (app v0.11)
    // Shown instead of the vendor texts above for a ring that runs the custom firmware 1.0 (it makes no values up).
    // The texts above stay word for word for every other ring. Each is also in strings_science.xml.

    const val CANNOT_SPO2_V1 =
        "Oxygen saturation is not measurable on this ring. On firmware 1.0 the ring sends what its software library " +
            "computes, or no value. That output is not validated, so the app does not use it."
    const val CANNOT_STAGES_V1 =
        "Sleep stages are not measurable on this ring. Firmware 1.0 stores every minute asleep as plain asleep, with " +
            "no light, deep and REM split, so the app shows only when you were asleep."
    const val CANNOT_STRESS_V1 =
        "Stress is not measurable on this ring. On firmware 1.0 the ring's stress and HRV numbers are derived from " +
            "heart-rate changes, not from single beats, and the app does not use them."
    const val VENDOR_BANNER_V1 =
        "Ring values. Before firmware 1.0 these numbers were made up or substituted by the ring's software. On " +
            "firmware 1.0 they are not made up, but they are not validated either, and the app does not use them."
    const val RING_NOTE_V1 =
        "On firmware 1.0 the ring's HRV and stress numbers are derived from heart-rate changes and its SpO2 numbers " +
            "are not validated; the app ignores them. Heart rate and temperature are used after a plausibility check; " +
            "firmware 1.0 makes no values up."
    const val VENDOR_SHORT_V1 = "Not validated, and made up before firmware 1.0. Not used."
    const val RING_NOTE_SHORT_V1 = "Firmware 1.0: HRV, stress and SpO2 not validated, not used. Heart rate and temperature: used."

    const val TEMP_LOGGER_NOTE =
        "Needs 7 nights. It counts only if the two agree within about 0.4 °C on most nights; otherwise the app " +
            "keeps showing temperature as a rough estimate."
    /** The counted walk as numbered steps; the 5-second rule is behind "Why?" ([WALK_WHY]). */
    val WALK_STEPS: List<String> = listOf(
        "Ring on your non-writing hand.",
        "Start walking; after about 15 steps tap Start.",
        "Count to 200, tap Stop, walk on a few steps.",
        "Keep the ring connected.",
    )
    const val WALK_WHY = "Start and Stop take the ring's step total only when it arrived in the last 5 seconds."
    const val WALK_INSTRUCTIONS =
        "Wear the ring on your non-writing hand. Start walking. After about 15 steps tap Start and count from 1. " +
            "At 200 tap Stop and keep walking a few more steps. Keep the ring connected: Start and Stop take the " +
            "ring's step total only when it arrived in the last 5 seconds."
    const val TEMP_LOGGER_SHORT =
        // 12 words; the tolerance in the same form as on Limits.
        "Temperature logger: needs 7 nights within ±0.4 °C; until then a rough estimate."
    const val PROFILE_NOTE = "Kept on this phone, not sent to the ring."
    const val RESET_NOTE = "Your usual restarts tonight. Old nights stay stored."
    const val CARRY_OVER_NOTE = "the following nights are kept out too, until your values settle"
    const val KEPT_OUT_NOTE = "not in your usual"

    /** Temperature readings failed through the night (fit hint). */
    const val FIT_HINT = "Many readings failed. Check the ring's fit."

    /** The five causes of a stretch without readings. */
    const val GAP_CAUSES =
        "ring off the finger, on the charger, held still for over 2½ hours, automatic heart rate switched off, " +
            "or the data was not synced in time"
    /** The gap causes as the detail of a "Why?": the gap line itself stays visible. */
    const val GAP_WHY = "No readings means: $GAP_CAUSES."
    const val GAP_NIGHT = "No data for this night."
    /** No nightly row is stored yet for the night: it was not worked out, which is not a no-data night. */
    const val NOT_WORKED_OUT = "Last night: not worked out yet: sync to update"
    const val NOT_WORKED_OUT_SHORT = "not worked out yet: sync to update"
    /** A night synced before it ended: its values are kept as "so far", with no comparison to the usual. */
    const val NIGHT_SO_FAR = "night not finished: sync again after waking"

    /** True when the engine marked this night row as provisional (the night had not ended at the last pass). */
    fun provisional(m: MetricView?): Boolean = m?.detail?.get("provisional") == "true"
    const val NOT_MEASURABLE = "not measurable on this ring"
    /**
     * v0.9: "~" now means "estimate from the ring" (ui/Estimate.kt), so a greyed row is named "greyed" and this key
     * says what that means. (The stored rows of the frozen data layer still end in "~"; the screens show "greyed".)
     */
    const val GREYED_LEGEND = "greyed = may be filled in by the ring's software"
    const val NO_CHANGE = "no meaningful change"

    // ---------------------------------------------------------------- small formatters

    private val US = Locale.US

    /** "4,200" */
    fun count(x: Double): String = String.format(US, "%,d", x.roundToLong())
    fun count(x: Int): String = String.format(US, "%,d", x)

    /** One decimal, "0.9". */
    fun d1(x: Double): String = String.format(Locale.ROOT, "%.1f", x)

    /** Whole number, "54". */
    fun d0(x: Double): String = x.roundToLong().toString()

    /** "5 h 10" */
    fun duration(minutes: Int): String {
        val m = minutes.coerceAtLeast(0)
        return "${m / 60} h ${"%02d".format(Locale.ROOT, m % 60)}"
    }

    /** Minutes from local midnight (may be negative or over 1440) as "HH:mm". */
    fun clock(minutes: Long): String {
        val m = Math.floorMod(minutes, 1440L)
        return "%02d:%02d".format(Locale.ROOT, m / 60, m % 60)
    }

    /** A detail value that is either "HH:mm" already or minutes from midnight of the wake date. */
    fun clockText(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (':' in raw) return raw.trim()
        return raw.trim().toDoubleOrNull()?.let { clock(it.roundToLong()) }
    }

    /** A detail value as minutes from midnight (accepts "HH:mm" or a number). */
    fun minutesOf(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val t = raw.trim()
        if (':' in t) {
            val parts = t.split(':')
            val h = parts.getOrNull(0)?.toLongOrNull() ?: return null
            val m = parts.getOrNull(1)?.toLongOrNull() ?: return null
            return h * 60 + m
        }
        return t.toDoubleOrNull()?.roundToLong()
    }

    private fun signed(x: Double, unit: String, digits: Int): String {
        val v = if (digits == 0) d0(x) else d1(x)
        return (if (x > 0 && v != "0" && v != "0.0") "+" else "") + v + unit
    }

    // ---------------------------------------------------------------- provenance and grade

    /** Provenance words. [sum] = for sums and nightly values ("from ring readings"). */
    fun provenanceWord(p: Provenance, device: String? = null, sum: Boolean = false): String = when (p) {
        Provenance.APP_COMPUTED -> "computed by the app"
        Provenance.RING_REPORTED -> if (sum) "from ring readings" else "ring estimate"
        Provenance.LIKELY_SUBSTITUTED -> "may be filled in by the ring's software"
        Provenance.VENDOR_SYNTHETIC -> "made up by the ring's software"
        Provenance.EXTERNAL_IMPORT -> "from ${device ?: "another device"}"
        Provenance.USER_ENTERED -> "entered by you"
        Provenance.NO_DATA -> "no data"
        Provenance.RING_NOT_VALIDATED -> TrustModel.NOT_VALIDATED_WORDS
    }

    /**
     * Firmware 1.0: the tag reason that says what a 1.0 value is ("derived from heart
     * rate, not used", "not validated, not used", "raw skin temperature (firmware 1.0)", "taken while the firmware
     * changed: not used"); null for every other tag, so old rows show what they showed before.
     */
    fun firmwareNote(tag: ValueTag): String? = tag.reason?.takeIf { it in FirmwareRules.REASONS }

    /**
     * The words of a grade, for screen readers, "Why?" and the legend: A nothing; B "ring estimate"; C "○ rough
     * estimate"; X the greyed words. v0.9: card faces show "~" and the drawn mark instead (ui/Estimate.kt).
     */
    fun gradeWords(g: Grade?): String = when (g) {
        Grade.A, null -> ""
        Grade.B -> "ring estimate"
        Grade.C -> "○ rough estimate"
        Grade.X -> "may be filled in by the ring's software"
    }

    /** A: nothing; B: "~" (an estimate); C: "~ ○" (a rough estimate, hollow); X: "greyed". "~" is never a greyed mark. */
    fun gradeMarker(g: Grade?): String = when (g) {
        Grade.A, null -> ""
        Grade.B -> "~"
        Grade.C -> "~ ○"
        Grade.X -> "greyed"
    }

    // ---------------------------------------------------------------- badges, coverage, baselines

    private fun unitOf(metric: String): String = when (metric) {
        Metrics.RHR -> " bpm"
        Metrics.TEMP -> " °C"
        Metrics.STEPS -> " steps"
        Metrics.ENERGY -> " kcal"
        Metrics.LN_RMSSD -> ""
        Metrics.BREATHING -> " per minute"
        in Metrics.SLEEP -> " min"
        else -> ""
    }

    private fun digitsOf(metric: String): Int = when (metric) {
        Metrics.TEMP, Metrics.LN_RMSSD, Metrics.BREATHING -> 1
        else -> 0
    }

    fun label(metric: String): String = when (metric) {
        Metrics.RHR -> "Resting heart rate"
        Metrics.TEMP -> "Finger temperature"
        Metrics.STEPS -> "Steps"
        Metrics.ENERGY -> "Energy"
        Metrics.SLEEP_TIB -> "Time in bed"
        Metrics.SLEEP_ONSET -> "Bedtime"
        Metrics.SLEEP_WAKE -> "Wake time"
        Metrics.SLEEP_MID -> "Middle of sleep"
        Metrics.SLEEP_ASLEEP -> "Time asleep"
        Metrics.LN_RMSSD -> "HRV"
        Metrics.BREATHING -> "Breathing rate"
        else -> metric
    }

    /** "Not validated on this ring" until a comparison exists; then a sentence on the comparison. */
    fun badge(v: ValidationView?): String {
        if (v == null) return NOT_VALIDATED
        val unit = unitOf(v.metric)
        val digits = if (v.metric == Metrics.RHR || v.metric == Metrics.STEPS) 0 else 1
        fun n(x: Double) = if (digits == 0) d0(x) else d1(x)
        if (v.deviationsOnly || v.metric == Metrics.TEMP) {
            // Each device's own mean is removed before comparing, so there is no bias to report: only how closely
            // the night-to-night changes follow the reference. The absolute value is never compared.
            val half = (v.loaHigh - v.loaLow) / 2.0
            val lead = if (v.isAccuracy) "Night-to-night changes checked against your ${v.referenceDevice}"
            else "Night-to-night changes compared with your ${v.referenceDevice}"
            val tail = buildList {
                if (v.fewPairs) add("few nights so far")
                if (v.accepted == false) add(v.note ?: "too coarse to trust small changes")
            }
            return "$lead: most nights within ±${d1(half)}$unit (${v.n} nights" +
                (if (tail.isEmpty()) "" else "; " + tail.joinToString("; ")) + "). Absolute temperature not compared."
        }
        val way = when {
            abs(v.bias) < 1e-9 -> "reads the same on average"
            v.bias > 0 -> "reads ${n(abs(v.bias))}$unit higher on average"
            else -> "reads ${n(abs(v.bias))}$unit lower on average"
        }
        val lead = if (v.isAccuracy) "Checked against your ${v.referenceDevice}" else "Consistency with your ${v.referenceDevice}"
        val tail = buildList {
            if (v.fewPairs) add("few nights so far")
            if (v.accepted == false) add("too coarse to trust small changes")
        }
        return "$lead: $way, most nights within ${signed(v.loaLow, "", digits)} to ${signed(v.loaHigh, unit, digits)}" +
            " (${v.n} nights" + (if (tail.isEmpty()) "" else "; " + tail.joinToString("; ")) + ")."
    }

    /** "38 of 82 expected readings" */
    fun coverage(counted: Int, expected: Int): String = "$counted of $expected expected readings"

    /** NONE: "learning your usual: n of 14 nights"; PROVISIONAL: "your usual (provisional, n nights)"; ESTABLISHED: "your usual". */
    fun baselineWords(state: BaselineState, nights: Int, need: Int = 14): String = when (state) {
        BaselineState.NONE -> "learning your usual: $nights of $need nights"
        BaselineState.PROVISIONAL -> "your usual (provisional, $nights nights)"
        BaselineState.ESTABLISHED -> "your usual"
    }

    /** The usual's night count of a night report's flag detail ("usualNights"). */
    fun usualNights(flagDetail: Map<String, String>): Int? = flagDetail["usualNights"]?.toIntOrNull()

    /**
     * The "your usual" words of a night's resting heart rate. A night without its own baseline (an insufficient night,
     * or one not worked out yet) takes the count of nights the usual holds from [fallbackNights], never 0.
     */
    fun usualWords(metric: String, base: dev.ringlab.app.science.BaselineView?, fallbackNights: Int?, need: Int = 14): String {
        if (base != null) return baselineWithValue(metric, base.state, base.nights, base.median)
        val n = fallbackNights ?: 0
        return if (n < need) baselineWords(BaselineState.NONE, n, need) else "your usual holds $n nights; this night is not compared"
    }

    /** As [baselineWords] with the median: "your usual 54 bpm (provisional, 19 nights)". */
    fun baselineWithValue(metric: String, state: BaselineState, nights: Int, median: Double?): String {
        if (state == BaselineState.NONE || median == null) return baselineWords(BaselineState.NONE, nights)
        val v = value(metric, median)
        return if (state == BaselineState.PROVISIONAL) "your usual $v (provisional, $nights nights)" else "your usual $v"
    }

    fun value(metric: String, x: Double): String = when (metric) {
        Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.SLEEP_MID -> clock(x.roundToLong())
        Metrics.SLEEP_TIB, Metrics.SLEEP_ASLEEP -> duration(x.roundToInt())
        Metrics.STEPS, Metrics.ENERGY -> count(x) + unitOf(metric)
        else -> (if (digitsOf(metric) == 0) d0(x) else d1(x)) + unitOf(metric)
    }

    // ---------------------------------------------------------------- change sentences

    /** The user's own night-to-night spread in the metric's unit: "2" (bpm), "0.2" (°C), "25 min", "1,200" (steps). */
    fun spreadText(metric: String, sd: Double): String = when (metric) {
        in Metrics.SLEEP -> "${sd.roundToInt()} min"
        Metrics.STEPS, Metrics.ENERGY -> count(sd)
        else -> if (digitsOf(metric) == 0) d0(sd) else d1(sd)
    }

    private fun aboveBelow(d: Direction): String = if (d == Direction.BELOW) "below" else "above"

    /**
     * The trend line of one metric. Messages ("likely above your usual") only when
     * [ChangeView.mayMessage] and the metric is not grade C ([gradeC]); while the baseline is
     * provisional, or for grade C, only the numbers and the reason ("too early to say", "trend only").
     */
    fun change(c: ChangeView, baselineNights: Int? = null, gradeC: Boolean = false): String {
        val mean = c.mean7
        val delta = c.delta
        if (mean == null || delta == null) {
            return if (c.blockedBy == "learning") "learning your usual" else "not enough nights this week (need 3)"
        }
        val median = mean - delta
        val nights = baselineNights?.let { ", $it nights" } ?: ""
        val spread = c.usualSpread?.takeIf { it > 0.0 }?.let { " ±" + spreadText(c.metric, it) } ?: ""
        val usual = if (c.provisional) "your usual ${value(c.metric, median)}$spread (provisional$nights)" else "your usual ${value(c.metric, median)}$spread"
        val numbers = "7-night average ${value(c.metric, mean)}, $usual"
        val trendOnly = gradeC || c.blockedBy == "grade C"
        return when {
            c.provisional -> "$numbers: too early to say"
            trendOnly -> "$numbers: trend only"
            c.tier == ChangeTier.NONE -> "$numbers: $NO_CHANGE"
            c.tier == ChangeTier.POSSIBLE ->
                "$numbers: possibly a little ${aboveBelow(c.direction)} your usual (within normal night-to-night variation)"
            c.mayMessage -> {
                val core = if (c.tier == ChangeTier.LIKELY) "likely ${aboveBelow(c.direction)} your usual" else "${aboveBelow(c.direction)} your usual"
                val run = if (c.nightsBeyond >= 2) " for ${c.nightsBeyond} nights" else ""
                "$numbers: $core$run"
            }
            else -> "$numbers: " + when (c.blockedBy) {
                null -> "trend only"
                "provisional" -> "too early to say"
                else -> "trend only (${c.blockedBy})"
            }
        }
    }

    /**
     * [change] as one short line, the usual first: "your usual 54 bpm ±2 · 7-night average 55 bpm · no
     * meaningful change". Same numbers and the same verdict words as [change]; only the order and the joins differ.
     */
    fun compactChange(c: ChangeView, baselineNights: Int? = null, gradeC: Boolean = false): String {
        val sentence = change(c, baselineNights, gradeC)
        if (!sentence.startsWith("7-night average ")) return sentence
        // The card's value already says "bpm" (the card face stays within 30 words).
        val numbers = sentence.substringBefore(": ").replace(" bpm", "")
        val verdict = sentence.substringAfter(": ", "")
        val mean = numbers.substringBefore(", ")
        val usual = numbers.substringAfter(", ", "")
        return listOf(usual, mean, verdict).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** True when [change] made a message (a sentence about a likely change), not just numbers. */
    fun isMessage(c: ChangeView, gradeC: Boolean = false): Boolean =
        c.mean7 != null && !c.provisional && !gradeC && c.blockedBy != "grade C" && c.mayMessage &&
            (c.tier == ChangeTier.LIKELY || c.tier == ChangeTier.VERY_LIKELY)

    private val TAG_REASON = mapOf(
        TagNames.ALCOHOL to "alcohol", TagNames.ILLNESS to "illness",
        TagNames.HARD_TRAINING to "hard training", TagNames.SHORT_SLEEP to "short sleep",
        TagNames.LATE_MEAL to "a late meal", TagNames.TRAVEL to "travel", TagNames.HOT_ROOM to "a warm room",
        TagNames.CAFFEINE_LATE to "late caffeine",
    )

    /**
     * Possible reasons for a resting heart rate above usual; tags of the last 3 days first. Never one cause as fact.
     * [lead] = false where the screen already shows the tags (the Day-detail tag rows, the Home tag chips): the
     * "You tagged …" sentence would only repeat them. Two short sentences, not one of 17 words.
     */
    fun possibleReasons(recentTags: List<String>, lead: Boolean = true): String {
        val base = listOf("alcohol", "illness", "hard training", "short sleep")
        val tagged = recentTags.mapNotNull { TAG_REASON[it] }.distinct()
        val ordered = (tagged + base).distinct()
        val list = reasonList(ordered)
        val first = if (!lead || tagged.isEmpty()) "" else "You tagged ${tagged.joinToString(", ")} in the last 3 days. "
        return "${first}This is consistent with $list. $CHECK_TAGS"
    }

    const val CHECK_TAGS = "Check your tags."

    /** Word limit for the sentence "This is consistent with …". */
    private const val REASON_SENTENCE_WORDS = 15

    /**
     * "alcohol, illness or short sleep". With many tagged causes the sentence would pass 15 words, so
     * it names the first causes in order (tagged ones first) and ends "or other causes"; the tag rows or chips on the
     * same card name every tag, and "Common ordinary causes" stays behind Why?. Never one cause as fact.
     */
    private fun reasonList(ordered: List<String>): String {
        fun join(items: List<String>, last: String) =
            if (items.isEmpty()) last else items.joinToString(", ") + " or " + last
        fun words(list: String) = "This is consistent with $list.".split(' ').count { it.isNotBlank() }
        if (ordered.size == 1) return ordered[0]
        val all = join(ordered.dropLast(1), ordered.last())
        if (words(all) <= REASON_SENTENCE_WORDS) return all
        var keep = ordered.size - 1
        while (keep > 1 && words(join(ordered.take(keep), OTHER_CAUSES)) > REASON_SENTENCE_WORDS) keep--
        return join(ordered.take(keep), OTHER_CAUSES)
    }

    private const val OTHER_CAUSES = "other causes"

    /** Literature sizes, shown as detail only (behind "Why?" on Day detail). */
    const val REASON_SIZES =
        "From studies of other devices: alcohol about +1 to +9 bpm depending on amount; short sleep about +1% per " +
            "10% less weekly sleep."

    // ---------------------------------------------------------------- night: window, asleep, heart rate, temperature

    /**
     * "no readings 02:10–03:40"; a whole-day gap ("00:00" to "00:00") is "no readings all day". The five causes
     * are not repeated per gap: they stand once behind "Why?" ([GAP_WHY]).
     */
    fun gap(start: String, end: String): String = if (start == end) "no readings all day" else "no readings $start–$end"

    /** "no reliable reading: only 4 usable readings (need 6)" */
    fun insufficient(n: Int, need: Int): String = "no reliable reading: only $n usable readings (need $need)"

    /** "Locked: <need>. So far: <have>." */
    fun locked(need: String, have: String): String = "Locked: ${need.trimEnd('.')}. So far: ${have.trimEnd('.')}."

    /** The two edge spreads of a window in minutes (bedtime, wake); null where the engine gave none. */
    fun windowSpread(w: MetricView?): Pair<Int?, Int?> =
        (w?.detail?.get("onsetUnc")?.toDoubleOrNull()?.roundToInt()) to (w?.detail?.get("wakeUnc")?.toDoubleOrNull()?.roundToInt())

    /** True when the window's edges came from the ring's own sleep record, which the app has not checked. */
    fun fromRingRecord(w: MetricView?): Boolean = w?.detail?.get("source").orEmpty().contains("vendor")

    /** v0.9: what used to stand in the window's brackets, now said once behind "Why?" (never on a card face). */
    const val RING_RECORD_WHY = "Bedtime and wake follow the ring's own sleep record, which the app has not checked."

    /**
     * The sleep window (SLEEP_TIB view with the detail keys of NightReport.window), v0.9 notation:
     * "in bed ~00:55–07:45 ±30 min", "in bed ~23:06–08:00 (bedtime ±30 · wake ±73 min)". The grade is the drawn mark
     * (or "~" alone in plain text); that the edges come from the ring's record is said behind "Why?"
     * ([RING_RECORD_WHY], [windowWhy]). Null when there is no window.
     */
    fun sleepWindow(w: MetricView?): String? {
        if (w == null || w.status == MetricStatus.NO_DATA) return null
        val d = w.detail
        val onset = clockText(d["onset"]) ?: return null
        val wake = clockText(d["wake"]) ?: return null
        if (provisional(w)) return "so far ~$onset–$wake ($NIGHT_SO_FAR)"
        val (onsetUnc, wakeUnc) = windowSpread(w)
        val spread = Estimate.edges(onsetUnc, wakeUnc)
        val tail = when {
            spread == null -> ""
            spread.startsWith(Estimate.PLUS_MINUS) -> " $spread"
            else -> " ($spread)"
        }
        return "in bed ${tilde(w.grade)}$onset–$wake$tail${roughMark(w.grade)}"
    }

    /**
     * "~" before a value of this grade: every estimate gets it; a greyed value (grade X: may be filled in or
     * made up by the ring's software) does not, it is not an estimate (it is struck through where drawn, " greyed" in text).
     */
    fun tilde(g: Grade?): String = if (g == Grade.X) "" else Estimate.TILDE

    /**
     * v0.9: the plain-text mark of a value's grade after it: " ○" for a rough estimate (grade C), " greyed" for grade
     * X, nothing for B ("~" before the value already says "estimate") or A.
     */
    fun roughMark(g: Grade?): String = when (g) {
        Grade.C -> " ○"
        Grade.X -> " greyed"
        else -> ""
    }

    /**
     * What the window's face leaves out, for its "Why?": where the edges come from and where the still block and the
     * ring's record disagree. Empty when there is nothing more to say.
     */
    fun windowWhy(w: MetricView?): List<String> =
        listOfNotNull(
            // v0.14.1: a window from stillness alone; its face says "Bedtime and wake may be further off."
            NightShown.STILL_ONLY_WHY.takeIf { NightShown.stillOnlyWindow(w) },
            RING_RECORD_WHY.takeIf { fromRingRecord(w) },
        ) + edgeDisagreementNamed(w)

    /**
     * When the still block and the ring's record differ by more than an hour at an edge:
     * "still from 21:00; ring's record starts 00:55". Empty when they agree. v0.9: detail only (behind "Why?"); the
     * face shows the one best estimate with "~" and its "±", which already says how far off it may be.
     */
    fun edgeDisagreement(w: MetricView?): List<String> {
        if (w == null || w.detail["edgeDisagrees"] != "true") return emptyList()
        val d = w.detail
        val out = mutableListOf<String>()
        val ss = minutesOf(d["stillStart"]); val vs = minutesOf(d["vendorStart"])
        val se = minutesOf(d["stillEnd"]); val ve = minutesOf(d["vendorEnd"])
        fun far(a: Long?, b: Long?) = a != null && b != null && abs(circular(a - b)) > 60
        if (far(ss, vs)) out += "still from ${clock(ss!!)}; ring's record starts ${clock(vs!!)}"
        if (far(se, ve)) out += "still until ${clock(se!!)}; ring's record ends ${clock(ve!!)}"
        if (out.isEmpty() && ss != null && vs != null) out += "still from ${clock(ss)}; ring's record starts ${clock(vs)}"
        return out
    }

    /**
     * The edge lines with the edge they are about, behind "Why?": "Wake: still until 08:00; ring's record
     * ends 06:54". Under a Bedtime or Wake row they stay bare.
     */
    fun edgeDisagreementNamed(w: MetricView?): List<String> = edgeDisagreement(w).map {
        when {
            it.startsWith("still until ") -> "Wake: $it"
            it.startsWith("still from ") -> "Bedtime: $it"
            else -> it
        }
    }

    private fun circular(diff: Long): Long {
        val m = Math.floorMod(diff, 1440L)
        return if (m > 720) m - 1440 else m
    }

    /**
     * Time asleep, always a two-sided range, v0.9: "asleep ~6 h 35–7 h 05", its hollow mark saying
     * "rough estimate"; never which way it errs. [gaps]: the night's gaps as local "HH:mm" pairs.
     */
    /** v0.14.1: what a time asleep capped at its window adds ("asleep ~3 h 15–5 h 00 (within this window)"). */
    const val WITHIN_WINDOW = "within this window"

    fun asleep(a: MetricView?, window: MetricView?, gaps: List<Pair<String, String>>): String? {
        if (a == null || a.status == MetricStatus.NO_DATA) return null
        val noData = if (gaps.isEmpty()) "" else "; no data " + gaps.joinToString(", ") { "${it.first}–${it.second}" }
        val high = a.value
        val low = a.value2
        if (a.status == MetricStatus.INSUFFICIENT || high == null || low == null) {
            return "time asleep: too much of the night has no data$noData"
        }
        val gapMin = window?.detail?.get("gapMin")?.toDoubleOrNull()?.roundToInt() ?: 0
        val tib = window?.value?.roundToInt()
        // v0.14.1: a range capped at the shown window ([NightShown.asleep]) says so: it covers the window as
        // shown, not how far its edges may be off (that is the window's own "±" and its notes).
        val capped = NightShown.capped(a)
        val ofData = when {
            gapMin > 0 && tib != null -> " (of the ${duration(tib - gapMin)} with data${if (capped) " in this window" else ""})"
            capped -> " ($WITHIN_WINDOW)"
            else -> ""
        }
        return "asleep ${Estimate.range(duration(low.roundToInt()), duration(high.roundToInt()))}$ofData$noData"
    }

    /**
     * Nightly resting HR, v0.9: "~54 bpm (61 of 82 expected readings)", grade C "~54 bpm ○ (…)" (hollow: a rough
     * estimate), insufficient "no reliable reading: only 4 usable readings (need 6)", no window "no data".
     */
    fun restingHr(r: MetricView?): String {
        if (r == null || r.status == MetricStatus.NO_DATA) return "no data"
        val n = r.n ?: 0
        val expected = expectedOf(r)
        if (provisional(r) && r.value != null) return "so far ~${d0(r.value)} bpm ($n readings; $NIGHT_SO_FAR)"
        if (r.status != MetricStatus.OK || r.value == null) return insufficient(n, 6)
        val cov = if (expected != null) coverage(n, expected) else "$n readings"
        return "${tilde(r.grade)}${d0(r.value)} bpm${roughMark(r.grade)} ($cov)"
    }

    /** The lowest tenth, detail only and only with 20 or more readings (value2 is null below that). */
    fun restingHrDetail(r: MetricView?): String? {
        val p10 = r?.value2 ?: return null
        if ((r.n ?: 0) < 20) return null
        return "lowest 10% of readings: ${d0(p10)} bpm"
    }

    fun expectedOf(m: MetricView): Int? {
        m.detail["expected"]?.toDoubleOrNull()?.let { return it.roundToInt() }
        val n = m.n ?: return null
        val c = m.coverage ?: return null
        if (c <= 0.0) return null
        return (n / c).roundToInt()
    }

    /**
     * Temperature as a deviation with its band: inside the band "within your usual (±0.4 °C)",
     * outside "0.9 °C above your usual (±0.4)"; "coarse: one 0.8 °C step" when the night sat in one reported step.
     */
    fun temperature(deviation: Double, band: Double, oneBucket: Boolean): String {
        val b = maxOf(band, 0.0)
        val core = if (abs(deviation) <= b) {
            "within your usual (±${d1(b)} °C)"
        } else {
            "${d1(abs(deviation))} °C ${if (deviation > 0) "above" else "below"} your usual (±${d1(b)})"
        }
        return if (oneBucket) "$core; coarse: one 0.8 °C step" else core
    }

    private val VALID_TEMP = Regex("""^only (\d+) valid temperature readings? in the sleep window \(need (\d+)\)$""")

    /**
     * The engine's reason in the app's words ("valid" -> "usable"): "only 0 valid
     * temperature readings in the sleep window (need 8)" -> "only 0 usable readings (need 8)". A reason this map does
     * not know is shown as the engine gives it.
     */
    fun reasonWords(reason: String): String =
        VALID_TEMP.matchEntire(reason.trim())?.let { "only ${it.groupValues[1]} usable readings (need ${it.groupValues[2]})" } ?: reason

    /** Temperature of one night from its view; null when nothing can be said. */
    fun temperature(t: MetricView?): String? {
        if (t == null || t.status == MetricStatus.NO_DATA) return null
        if (t.detail["fitHint"] == "true") return FIT_HINT
        if (t.status != MetricStatus.OK) return "no reliable reading" + (t.reason?.let { ": ${reasonWords(it)}" } ?: "")
        val b = t.baseline
        if (b == null || b.state == BaselineState.NONE || b.deviation == null) {
            return baselineWords(BaselineState.NONE, b?.nights ?: 0)
        }
        val band = t.detail["band"]?.toDoubleOrNull() ?: maxOf(0.4, b.te ?: 0.0)
        val text = temperature(b.deviation, band, t.detail["oneBucket"] == "true")
        return if (b.state == BaselineState.PROVISIONAL) "$text (provisional, ${b.nights} nights)" else text
    }

    // ---------------------------------------------------------------- day: steps, energy, heart rate

    /**
     * "Today: 52–115 bpm, median 70 (104 readings, 13 greyed)". The greyed words ("may be filled in by the ring's
     * software") stand once at the head of the list or on the card that shows this line.
     */
    fun dayHr(prefix: String, usable: Int, flagged: Int, min: Double?, max: Double?, median: Double?): String {
        if (usable == 0 || min == null || max == null || median == null) {
            return if (flagged == 0) "$prefix: no readings yet"
            else "$prefix: no usable readings ($flagged greyed)"
        }
        val total = usable + flagged
        return "$prefix: ${d0(min)}–${d0(max)} bpm, median ${d0(median)} ($total readings" +
            (if (flagged > 0) ", $flagged greyed" else "") + ")"
    }

    /** "3 h", "12.5 h": hours rounded to the half hour. */
    fun hours(h: Double): String = hoursText(h)

    private fun hoursText(h: Double): String {
        val r = (h * 2).roundToInt() / 2.0
        return if (r == r.roundToInt().toDouble()) "${r.roundToInt()} h" else "${d1(r)} h"
    }

    /**
     * Steps of a day, v0.9 notation: OK "~15,188 steps (ring count)"; today "~9,628 steps so far (ring count)";
     * incomplete "at least 4,200 steps (3 h without data) (ring count)"; none "no record (12.5 h without data)"
     * (never "steps: no record" after a "Steps:" label). Calibrated: the ring count, then "~8,100 corrected with your
     * walking ratio; ...". The grade is the drawn mark next to the value where there is one.
     */
    fun steps(d: DayReport, cal: StepCalibrationView? = null): String {
        val s = d.steps
        if (s == null || s.status == MetricStatus.NO_DATA || s.value == null) {
            return if (d.gapHoursDaytime > 0) "no record (${hoursText(d.gapHoursDaytime)} without data)" else "no record"
        }
        val vendor = count(s.value)
        val calibrated = s.value2
        val gapNote = if (d.gapHoursDaytime > 0) " (${hoursText(d.gapHoursDaytime)} without data)" else ""
        // v0.9: "~" for the ring's count (an estimate); a lower bound keeps "at least" and no "~". Without a stored
        // grade, uncalibrated steps are a rough estimate (grade C): " ○" after the word.
        val grade = s.grade ?: if (cal != null && cal.calibrated && cal.pacesAgree) Grade.B else Grade.C
        val mark = roughMark(grade)
        val t = tilde(grade)
        val main = when {
            d.soFar -> "$t$vendor steps$mark so far$gapNote"
            s.status != MetricStatus.OK -> "at least $vendor steps$mark$gapNote"
            else -> "$t$vendor steps$mark"
        }
        if (calibrated == null) return "$main (ring count)"
        val pre = if (d.soFar) "so far ~" else if (s.status != MetricStatus.OK) "at least " else "~"
        val agree = if (cal != null && cal.calibrated && !cal.pacesAgree) "; calibrated, paces disagree" else ""
        return "$main on the ring; $pre${count(calibrated)} $STEPS_HAND_NOTE$agree"
    }

    /** The grade words without the typed mark: B "ring estimate", C "rough estimate", X the greyed words. */
    fun plainGradeWords(g: Grade?): String = gradeWords(g).removePrefix("○ ").removePrefix("~ ")

    /** "Walks done: slow 0, normal 1, brisk 0. One per pace needed." (Counted walk). */
    fun walksDone(c: StepCalibrationView): String =
        "Walks done: " + listOf("slow", "normal", "brisk").joinToString(", ") { "$it ${c.walksByPace[it] ?: 0}" } +
            ". One per pace needed."

    /** How many of the 3 paces have an accepted walk: "1 of 3 paces". */
    fun pacesWalked(c: StepCalibrationView): String =
        "${listOf("slow", "normal", "brisk").count { (c.walksByPace[it] ?: 0) > 0 }} of 3 paces"

    private fun round50(x: Double): Int = ((x / 50.0).roundToInt() * 50)

    /**
     * Energy of a day, v0.9 notation. OK: "Estimated energy use: ~2,300 kcal (resting ~1,650, …)";
     * incomplete: "resting ~1,600 kcal; activity at least 200 (x h without data)" with no total; no profile: the prompt.
     */
    fun energy(d: DayReport, hasProfile: Boolean): String {
        val e = d.energy
        if (!hasProfile) return PROFILE_PROMPT
        if (e == null || e.status == MetricStatus.NO_DATA) return "Estimated energy use: no step record for this day."
        // An unfinished or gappy day has no total (value null): resting from the detail, activity (a lower bound) in value2.
        val active = e.value2 ?: e.detail["active"]?.toDoubleOrNull() ?: 0.0
        val resting = e.detail["resting"]?.toDoubleOrNull()
            ?: e.value?.let { it * 0.9 - active }
            ?: return "Estimated energy use: no step record for this day."
        // v0.9: energy is a rough estimate (grade C): " ○" after its first figure.
        val mark = roughMark(e.grade ?: Grade.C)
        if (d.soFar) {
            // Always shown after "Today: "; resting stays the whole day's figure, activity the part so far.
            return "resting ~${count(round50(resting))} kcal$mark for the whole day; activity so far ~${count(round50(active))}."
        }
        if (e.status != MetricStatus.OK || e.value == null) {
            val gap = if (d.gapHoursDaytime > 0) "${hoursText(d.gapHoursDaytime)} without data; " else ""
            return "Estimated energy use: resting ~${count(round50(resting))} kcal$mark; activity at least ${count(round50(active))}" +
                (if (gap.isEmpty()) "." else " (${gap.removeSuffix("; ")}).")
        }
        val total = e.value
        val low = e.detail["activeLow"]?.toDoubleOrNull() ?: (0.7 * active)
        val high = e.detail["activeHigh"]?.toDoubleOrNull() ?: (1.3 * active)
        // energy_note (the fixed text) is no longer appended: each screen shows it once, behind "Why?".
        return "Estimated energy use: ~${count(round50(total))} kcal$mark (resting ~${count(round50(resting))}, " +
            "activity ~${count(round50(active))}, likely ${count(round50(low))}–${count(round50(high))})."
    }

    /**
     * The parts of a full day's energy estimate for the line under the value: "resting ~1,650, activity ~400
     * (300–550)". Empty when the day has no full estimate.
     */
    fun energyParts(d: DayReport): String {
        val e = d.energy ?: return ""
        if (e.status != MetricStatus.OK || e.value == null) return ""
        val active = e.value2 ?: e.detail["active"]?.toDoubleOrNull() ?: 0.0
        val resting = e.detail["resting"]?.toDoubleOrNull() ?: (e.value * 0.9 - active)
        val low = e.detail["activeLow"]?.toDoubleOrNull() ?: (0.7 * active)
        val high = e.detail["activeHigh"]?.toDoubleOrNull() ?: (1.3 * active)
        return "resting ~${count(round50(resting))}, activity ~${count(round50(active))} " +
            "(${count(round50(low))}–${count(round50(high))})"
    }

    /** The counted-walk calibration sentence. */
    fun stepCalibration(c: StepCalibrationView): String {
        if (!c.calibrated || c.ratio == null) return "Not calibrated: ${pacesWalked(c)} walked."
        val range = if (c.ratioLow != null && c.ratioHigh != null) " (range ${ratio(c.ratioLow)}–${ratio(c.ratioHigh)})" else ""
        val agree = if (c.pacesAgree) "the paces agree within ±3%" else "calibrated, paces disagree"
        return "Checked against your counted walks: ring counts ${ratio(c.ratio)} ×$range; $agree."
    }

    private fun ratio(x: Double): String = String.format(Locale.ROOT, "%.2f", x)

    // ---------------------------------------------------------------- gates, flags, timing, tag effects

    fun gate(g: GateView): String =
        if (g.passed) "${gateLabel(g.gate)}: unlocked (${g.have.trimEnd('.')})"
        else "${gateLabel(g.gate)}: ${locked(g.need, g.have)} Unlocks: ${g.unlocks.trimEnd('.')}."

    fun gateLabel(gate: String): String = when (gate) {
        "raw_25hz" -> "Fast raw capture"
        "hrv_absolute_ms" -> "HRV in milliseconds"
        "trends_14_nights" -> "Trends"
        "unusual_night_flags" -> "Unusual-night calendar"
        "temperature_deviation" -> "Temperature deviation"
        "temperature_validated" -> "Temperature check"
        "steps_calibrated" -> "Step calibration"
        "sleep_regularity" -> "Sleep regularity"
        "social_jetlag" -> "Free-day shift"
        else -> gate
    }

    /** "So far 9 of your nights were yellow or red. Of these, 6 have a tag." */
    fun flagStats(f: FlagStats): String =
        if (f.flagged == 0) "No coloured night yet."
        // Two sentences, not one of 16 words.
        else "So far ${f.flagged} of your nights were yellow or red. Of these, ${f.flaggedWithTag} have a tag."

    /** The index is always computed over the last 7 days; [TimingView.sriDays] is the run of days, for the gate only. */
    /** "Regularity 94 (max 100) · 7 days, 89% with data". The index can be below 0: "max 100", never "of 100". */
    fun sri(t: TimingView): String? = t.sri?.let { "Sleep regularity ${d0(it)} (max 100) · " + sriNote(t) }

    /** "7 days, 89% with data". */
    fun sriNote(t: TimingView): String = "7 days" + (t.sriValidShare?.let { v -> ", ${(v * 100).roundToInt()}% with data" } ?: "")

    /** What the regularity scale means, behind "Why?". */
    const val SRI_SCALE = "100 = the same sleep and wake times every day."

    fun midSleep(t: TimingView): String? = t.midSleepMin?.let {
        "Average middle of sleep ${clock(it.roundToLong())} (${t.nights} nights)"
    }

    fun socialJetlag(t: TimingView): String? = t.socialJetlagMin?.let {
        "Free-day shift: ${d0(it)} min (free days vs work days)"
    }

    fun tagLabel(tag: String): String = when (tag) {
        TagNames.HOT_ROOM -> "hot room"
        TagNames.HARD_TRAINING -> "hard training"
        TagNames.LATE_MEAL -> "late meal"
        TagNames.CAFFEINE_LATE -> "late caffeine"
        TagNames.SHORT_SLEEP -> "short sleep"
        TagNames.FELT_STRESS -> "felt stress"
        else -> tag
    }

    /** Only reportable effects: "On nights you tagged alcohol, your resting heart rate was about 3 bpm higher (2 to 5) ..." */
    fun tagEffect(t: TagEffectView): String? {
        if (!t.reportable || t.diff == null || t.ciLow == null || t.ciHigh == null) return null
        val unit = unitOf(t.metric)
        val digits = digitsOf(t.metric)
        fun n(x: Double) = if (digits == 0) d0(x) else d1(x)
        val clockMetric = t.metric == Metrics.SLEEP_ONSET || t.metric == Metrics.SLEEP_WAKE || t.metric == Metrics.SLEEP_MID
        val way = when {
            clockMetric -> if (t.diff > 0) "later" else "earlier"
            t.metric in Metrics.SLEEP -> if (t.diff > 0) "longer" else "shorter"
            else -> if (t.diff > 0) "higher" else "lower"
        }
        val lo = minOf(abs(t.ciLow), abs(t.ciHigh)); val hi = maxOf(abs(t.ciLow), abs(t.ciHigh))
        val size = if (t.metric in Metrics.SLEEP) "${abs(t.diff).roundToInt()} min" else "${n(abs(t.diff))}$unit"
        val range = if (t.metric in Metrics.SLEEP) "${lo.roundToInt()} to ${hi.roundToInt()} min" else "${n(lo)} to ${n(hi)}"
        if (t.metric == Metrics.STEPS) {
            val more = if (t.diff > 0) "more" else "fewer"
            return "On days after nights you tagged ${tagLabel(t.tag)}, your steps were about ${count(abs(t.diff))} $more " +
                "(${count(lo)} to ${count(hi)}) than on other days. From ${t.tagged} tagged and ${t.untagged} other days."
        }
        return "On nights you tagged ${tagLabel(t.tag)}, your ${label(t.metric).lowercase(Locale.ROOT)} was about " +
            "$size $way ($range) than on other nights. From ${t.tagged} tagged and ${t.untagged} other nights."
    }
}
