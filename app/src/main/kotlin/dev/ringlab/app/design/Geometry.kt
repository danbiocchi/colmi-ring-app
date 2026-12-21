package dev.ringlab.app.design

/**
 * The arithmetic behind the drawn components (where a bar starts, how many segments are filled). Pure Kotlin with a
 * JVM test; the composables only draw what these return. Nothing here invents a value: what cannot be placed is null.
 */
object RlGeometry {
    /** A stretch of a bar as fractions 0..1 of its width. */
    data class Span(val start: Float, val end: Float) {
        val width: Float get() = end - start
    }

    /** Where the usual band and the value marker sit on a UsualBar. */
    data class UsualBar(
        val band: Span,
        /** A point when start == end (grades A and B), a range otherwise (grade C). */
        val marker: Span,
        /** True when the value lies beyond the bar and the marker was pinned to the edge. */
        val pinned: Boolean,
    )

    /** The band (your usual, plus and minus your own spread) always takes this share of the bar, centred. */
    const val BAND_START = 0.35f
    const val BAND_END = 0.65f

    /** Minutes of a local "HH:mm" text, or null when it is not a time. */
    fun minutesOf(time: String?): Int? {
        val parts = time?.trim()?.split(":") ?: return null
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    /**
     * The part of a time axis ([axisStartHour] o'clock, [hours] long, default 21:00 to 09:00) covered by the stretch
     * from [start] to [end] (local "HH:mm"; the stretch may cross midnight and may begin before the axis does).
     * Clipped to the axis. Null when a time cannot be read or the stretch lies outside the axis.
     */
    fun timeSpan(start: String?, end: String?, axisStartHour: Int = 21, hours: Int = 12): Span? {
        val s0 = minutesOf(start) ?: return null
        val e0 = minutesOf(end) ?: return null
        val total = hours * 60
        if (total <= 0) return null
        val axis = axisStartHour * 60
        var s = Math.floorMod(s0 - axis, 1440)
        val e = Math.floorMod(e0 - axis, 1440)
        if (s > e) s -= 1440 // began before the axis starts
        if (e <= 0 || s >= total || e <= s) return null
        return Span(s.coerceAtLeast(0) / total.toFloat(), e.coerceAtMost(total) / total.toFloat())
    }

    /** The labels under a time axis: every [step] hours from [axisStartHour], two digits ("21", "00", "03", ...). */
    fun axisLabels(axisStartHour: Int = 21, hours: Int = 12, step: Int = 3): List<String> =
        (0..hours step step).map { "%02d".format(Math.floorMod(axisStartHour + it, 24)) }

    /** How many of [need] segments are filled: [have] kept between 0 and [need]. */
    fun filledSegments(have: Int, need: Int): Int = have.coerceIn(0, need.coerceAtLeast(0))

    /**
     * A value against the user's usual. The band is [median] plus and minus [spread]; a value one spread above the
     * usual sits at the band's right edge. [low] to [high] is the value (equal for a point). Null without a usual,
     * a positive spread or a value: the bar then stays empty.
     */
    fun usualBar(median: Double?, spread: Double?, low: Double?, high: Double? = low): UsualBar? {
        if (median == null || spread == null || low == null || high == null) return null
        if (!(spread > 0.0) || median.isNaN() || low.isNaN() || high.isNaN()) return null
        val half = (BAND_END - BAND_START) / 2f
        fun at(v: Double): Float = (0.5 + (v - median) / spread * half).toFloat()
        val a = at(minOf(low, high))
        val b = at(maxOf(low, high))
        val pinned = a < 0f || b > 1f
        return UsualBar(Span(BAND_START, BAND_END), Span(a.coerceIn(0f, 1f), b.coerceIn(0f, 1f)), pinned)
    }

    /** Height of [value] between [yMin] and [yMax] as 0..1 (0 = bottom). Kept inside the chart. */
    fun yFraction(value: Double, yMin: Double, yMax: Double): Float {
        if (!(yMax > yMin)) return 0.5f
        return ((value - yMin) / (yMax - yMin)).toFloat().coerceIn(0f, 1f)
    }

    /** The column of night [index] out of [count] columns, as fractions of the chart width. */
    fun column(index: Int, count: Int): Span? {
        if (count <= 0 || index !in 0 until count) return null
        return Span(index / count.toFloat(), (index + 1) / count.toFloat())
    }

    /** Battery percent as a fraction; null when the ring has not reported one. */
    fun percentFraction(percent: Int?): Float? = percent?.coerceIn(0, 100)?.div(100f)

    /** v0.10: the no-data pattern repeats its glyph every this many glyph sizes (centre to centre). */
    const val NO_DATA_PITCH = 1.9f

    /**
     * v0.10: how many glyphs of size [glyph] fit in [length] at [pitch] centre to centre: at least one (a single glyph
     * is centred in a short span), never a part of one.
     */
    fun patternCount(length: Float, glyph: Float, pitch: Float): Int {
        if (pitch <= 0f || length <= glyph) return 1
        return ((length - glyph) / pitch).toInt() + 1
    }

    /**
     * v0.10: the gap columns of a chart as runs of consecutive columns (sorted, only columns inside
     * 0 until [count], duplicates dropped), so a gap of several nights is one no-data span with its own glyphs.
     */
    fun gapRuns(gaps: Collection<Int>, count: Int): List<IntRange> {
        val cols = gaps.filter { it in 0 until count }.distinct().sorted()
        if (cols.isEmpty()) return emptyList()
        val runs = mutableListOf<IntRange>()
        var start = cols.first()
        var last = start
        for (i in cols.drop(1)) {
            if (i == last + 1) { last = i; continue }
            runs += start..last
            start = i
            last = i
        }
        runs += start..last
        return runs
    }

    /** v0.10: the size of the no-data glyph in an area [width] x [height]: [glyph], shrunk to fit (80 % of the area). */
    fun noDataGlyphSize(width: Float, height: Float, glyph: Float): Float = minOf(glyph, width * 0.8f, height * 0.8f)

    /**
     * v0.10: where a no-data span from [start] to [end] draws its glyphs: the span itself, or, when it is
     * narrower than [minWidth], a span [minWidth] wide centred on it and kept inside 0..[total] (a one-night gap in a
     * one-year chart still shows one crossed ring). The tint stays on the span itself.
     */
    fun glyphSpan(start: Float, end: Float, minWidth: Float, total: Float): Pair<Float, Float> {
        if (end - start >= minWidth || total <= 0f) return start to end
        val width = minOf(minWidth, total)
        val left = ((start + end) / 2 - width / 2).coerceIn(0f, total - width)
        return left to left + width
    }

    /**
     * v0.10: the bottom padding a tab screen's scrolling content needs under the floating dock, in dp: the dock's own
     * height, its margin above the gesture bar, the gesture bar (system inset) and a small gap, so the last item can
     * always scroll fully above the dock. 0 when the screen has no dock (a pushed screen keeps its own inset).
     */
    fun dockClearance(dockHeight: Float, marginBottom: Float, systemBottom: Float, gap: Float, docked: Boolean): Float =
        if (!docked) 0f else dockHeight.coerceAtLeast(0f) + marginBottom + systemBottom.coerceAtLeast(0f) + gap
}
