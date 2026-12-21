package dev.ringlab.app.ui

import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.night.SleepWindowFinder

/**
 * v0.14.1: what a night view may show of a night, so that every screen says the same and nothing contradicts the
 * window it shows:
 *  - Gaps: the engine names every gap of the night's search span (18:00 to 14:00). A night view shows only the gaps
 *    that overlap the window it shows (bedtime to wake), clipped to it; a night without a window shows the gaps on the
 *    bar's axis (21:00 to 09:00), clipped to it; a night that has not ended shows the gaps from bedtime to the end of
 *    the axis (its wake is not known yet). A gap that crosses an edge, or ends or starts just outside it, is named once,
 *    whole, as the reason that edge may be off ([edgeGapLines]); the bar draws only its part inside the window.
 *  - Time asleep: the stored range lets its high end pass the time with data by up to one hour
 *    bin, for the edge uncertainty. Shown next to the time in bed that reads as more sleep than time in bed. A night
 *    view caps the high end at the time with data inside the shown window (time in bed minus its gap minutes), and the
 *    low end at the high end; a capped range is marked [CAPPED], and its sentence says "within this window"
 *    ([ScienceText.asleep]). Stored rows are not changed.
 * Pure; [of] is idempotent.
 */
object NightShown {
    /** The bar's axis in minutes from midnight of the wake date: 21:00 the evening before to 09:00. */
    const val AXIS_FROM_MIN = -3 * 60
    const val AXIS_TO_MIN = 9 * 60
    /** A gap that ends this close before bedtime (or starts this close after wake) may hide the true edge: one hour bin. */
    const val EDGE_NEAR_MIN = SleepWindowFinder.UNC_BIN

    /** The detail key set on a time-asleep view whose range was capped at the shown window ("true"). */
    const val CAPPED = "cappedToWindow"

    /**
     * The face line of a window from stillness alone (no ring record over it, heart rate not confirming it). One
     * short sentence; the reason is [STILL_ONLY_WHY], behind "Why?".
     */
    const val STILL_ONLY = "Bedtime and wake may be further off."

    /** Behind "Why?": what was checked (no ring sleep session overlaps the window; heart rate did not confirm it). */
    const val STILL_ONLY_WHY = "No ring sleep record covers these times, and heart rate did not confirm them."

    /** "no readings 22:45–00:10 just before bedtime: it may be earlier" */
    fun beforeBedtime(start: String, end: String): String = "${ScienceText.gap(start, end)} just before bedtime: it may be earlier"

    /** "no readings 10:00–11:20 just after wake: it may be later" */
    fun afterWake(start: String, end: String): String = "${ScienceText.gap(start, end)} just after wake: it may be later"

    /** "no readings 23:30–00:15 across bedtime: it may be earlier" (a gap that runs over the bedtime shown). */
    fun acrossBedtime(start: String, end: String): String = "${ScienceText.gap(start, end)} across bedtime: it may be earlier"

    /** "no readings 09:30–10:40 across wake: it may be later" (a gap that runs over the wake shown). */
    fun acrossWake(start: String, end: String): String = "${ScienceText.gap(start, end)} across wake: it may be later"

    /** True for a line from [edgeGapLines]. */
    fun isEdgeLine(line: String): Boolean =
        line.endsWith(" just before bedtime: it may be earlier") || line.endsWith(" just after wake: it may be later") ||
            line.endsWith(" across bedtime: it may be earlier") || line.endsWith(" across wake: it may be later")

    /**
     * A clock time of the night's span as minutes from midnight of the wake date: 18:00 to 23:59 are the evening before
     * (negative), 00:00 to 17:59 the wake date. Null when the text is not a time.
     */
    fun nightMin(hhmm: String?): Int? {
        val m = ScienceText.minutesOf(hhmm)?.toInt() ?: return null
        return if (m >= SleepWindowFinder.SPAN_START_MIN) m - 1440 else m
    }

    private fun clock(m: Int): String = ScienceText.clock(m.toLong())

    /**
     * The window's bedtime and wake in [nightMin] minutes; null for a night without a window with both edges. A bedtime
     * after the span's end (14:00) that would come after wake is the afternoon before (a ring record that starts before
     * 18:00).
     */
    fun window(n: NightReport): Pair<Int, Int>? {
        val w = n.window ?: return null
        if (!n.hasData || w.status == MetricStatus.NO_DATA) return null
        var on = nightMin(ScienceText.clockText(w.detail["onset"])) ?: return null
        val wake = nightMin(ScienceText.clockText(w.detail["wake"])) ?: return null
        if (wake <= on && on >= SleepWindowFinder.SPAN_END_MIN) on -= 1440
        return if (wake > on) on to wake else null
    }

    /**
     * The stretch a night view lists gaps for: the window when it has ended; bedtime to the end of the axis (or wake,
     * if later) while it has not (the gaps after the "so far" wake are not outside the night); the axis without a window.
     */
    fun shownRange(n: NightReport): Pair<Int, Int> {
        val win = window(n) ?: return AXIS_FROM_MIN to AXIS_TO_MIN
        return if (ScienceText.provisional(n.window)) win.first to maxOf(win.second, AXIS_TO_MIN) else win
    }

    /** The gaps as [nightMin] pairs; a gap that cannot be read, or runs backwards (a clock change), is left out. */
    private fun spans(gaps: List<Pair<String, String>>): List<Pair<Int, Int>> = gaps.mapNotNull { (a, b) ->
        val s = nightMin(a) ?: return@mapNotNull null
        val e = nightMin(b) ?: return@mapNotNull null
        if (e > s) s to e else null
    }

    private fun clipSpans(spans: List<Pair<Int, Int>>, from: Int, to: Int): List<Pair<String, String>> = spans.mapNotNull { (s, e) ->
        val cs = maxOf(s, from)
        val ce = minOf(e, to)
        if (ce > cs) clock(cs) to clock(ce) else null
    }

    /** The gaps that overlap [from, to), clipped to it, as "HH:mm" pairs; a gap that cannot be read is left out. */
    fun clip(gaps: List<Pair<String, String>>, from: Int, to: Int): List<Pair<String, String>> = clipSpans(spans(gaps), from, to)

    /** The gaps a night view shows for [n] (and draws, clipped to the axis): inside [shownRange], clipped to it. */
    fun gaps(n: NightReport): List<Pair<String, String>> {
        val (from, to) = shownRange(n)
        return clip(n.gapsText, from, to)
    }

    /** The same gaps as the bar draws them: clipped to the axis as well. */
    fun onAxis(gaps: List<Pair<String, String>>): List<Pair<String, String>> = clip(gaps, AXIS_FROM_MIN, AXIS_TO_MIN)

    /** The longest time asleep the shown window allows: its time in bed less its gap minutes. Null without a window value. */
    fun asleepCap(window: MetricView?): Double? {
        val tib = window?.value ?: return null
        val gapMin = window.detail["gapMin"]?.toDoubleOrNull() ?: 0.0
        return (tib - gapMin).coerceAtLeast(0.0)
    }

    /**
     * Time asleep with its high end capped at [asleepCap] and its low end at the high end, marked [CAPPED] when the cap
     * changed it; other fields unchanged.
     */
    fun asleep(a: MetricView?, window: MetricView?): MetricView? {
        if (a == null) return null
        val cap = asleepCap(window) ?: return a
        val high = a.value?.let { minOf(it, cap) }
        val low = a.value2?.let { if (high != null) minOf(it, high) else it }
        return if (high == a.value && low == a.value2) a else a.copy(value = high, value2 = low, detail = a.detail + (CAPPED to "true"))
    }

    /** True when the shown time asleep was capped at its window ([asleep]). */
    fun capped(a: MetricView?): Boolean = a?.detail?.get(CAPPED) == "true"

    /** The night as a night view shows it: gaps of the shown window only, time asleep within it. Idempotent. */
    fun of(n: NightReport): NightReport {
        val gaps = gaps(n)
        val asleep = asleep(n.asleep, n.window)
        return if (gaps == n.gapsText && asleep === n.asleep) n else n.copy(gapsText = gaps, asleep = asleep)
    }

    /**
     * The gaps that touch an edge of a finished window: the one that crosses bedtime or ends at most [EDGE_NEAR_MIN]
     * before it (the latest such), and the one that crosses wake or starts at most that after it (the earliest).
     * Null for a night without a window or one that has not ended.
     */
    private fun edgeSpans(n: NightReport): Pair<Pair<Int, Int>?, Pair<Int, Int>?>? {
        val (on, wake) = window(n) ?: return null
        if (ScienceText.provisional(n.window)) return null
        val all = spans(n.gapsText)
        val before = all.filter { it.first < on && it.second >= on - EDGE_NEAR_MIN }.maxByOrNull { it.second }
        val after = all.filter { it != before && it.second > wake && it.first <= wake + EDGE_NEAR_MIN }.minByOrNull { it.first }
        return before to after
    }

    /**
     * The gaps listed in their own lines ("no readings 02:10–03:40"): those inside [shownRange], clipped to it, less
     * the ones that cross an edge (each of those is one line of [edgeGapLines], so no gap is named twice). Read from
     * the night as the engine gave it (before [of]).
     */
    fun listedGaps(n: NightReport): List<Pair<String, String>> {
        val (from, to) = shownRange(n)
        val edges = edgeSpans(n)
        val skip = listOfNotNull(edges?.first, edges?.second)
        return clipSpans(spans(n.gapsText).filterNot { it in skip }, from, to)
    }

    /**
     * Gaps that touch an edge of a finished window: crossing it, or ending at most [EDGE_NEAR_MIN] before bedtime
     * (starting at most that after wake). The true edge may lie in the gap. Each is said once, whole: "no readings
     * 23:30–00:15 across bedtime: it may be earlier". Read from the night as the engine gave it (before [of]); empty for
     * a night without a window or one that has not ended.
     */
    fun edgeGapLines(n: NightReport): List<String> {
        val (on, wake) = window(n) ?: return emptyList()
        val (before, after) = edgeSpans(n) ?: return emptyList()
        return listOfNotNull(
            before?.let { (s, e) -> if (e > on) acrossBedtime(clock(s), clock(e)) else beforeBedtime(clock(s), clock(e)) },
            after?.let { (s, e) -> if (s < wake) acrossWake(clock(s), clock(e)) else afterWake(clock(s), clock(e)) },
        )
    }

    /**
     * True for a finished window the app found from stillness alone: no edge from the ring's sleep record, no ring
     * session overlapping it, and heart rate not confirming it. The "±" of such a window is only the hour-bin size, not
     * how far its edges may be off: the heart-rate trim can move an edge by hours.
     */
    fun stillOnlyWindow(w: MetricView?): Boolean {
        if (w == null || w.status == MetricStatus.NO_DATA || ScienceText.provisional(w)) return false
        val d = w.detail
        // Only a stored "false" says heart rate did not confirm it; a row without the key says nothing about it.
        return d["source"] == SleepWindowFinder.SOURCE_APP && d["vendorStart"] == null && d["vendorEnd"] == null &&
            d["hrConfirmed"] == "false"
    }

    /** [STILL_ONLY] for a shown, finished window from stillness alone ([stillOnlyWindow]); null otherwise. */
    fun stillOnly(n: NightReport): String? =
        STILL_ONLY.takeIf { window(n) != null && stillOnlyWindow(n.window) }
}
