package dev.ringlab.app.ui

/**
 * The one estimate notation of v0.9: "~" right before an estimated value ("~23:06",
 * "~62 bpm", "~6 h 45") and "±" for how far off it may be ("±30 min"). It replaces the words "about", the "rough
 * estimate" / "ring estimate" chips next to values, "(uncertain)" and "ring's record, not checked" on card faces. The
 * legend (Trust legend screen) is the one place that explains it. The drawn trust mark next to a value still carries
 * its grade (half = ring estimate, hollow = rough estimate), and the words stay in its screen-reader label.
 *
 * Greyed values (may be filled in, made up by the ring's software) do not get "~": they are not estimates, they are
 * struck through and keep their words. Pure.
 */
object Estimate {
    const val TILDE = "~"
    const val PLUS_MINUS = "±"

    /** The legend line ("Not validated on this ring" stays once per card). */
    const val LEGEND_TITLE = "~ and ±"
    // "±" also gives how much your usual varies ("your usual 55 ±1"), so the key names both (one list row,
    // 12 words at most).
    const val LEGEND_TEXT = "~ = estimate from the ring, ± = how far off, or your usual's range"
    /** The first-run legend's short form (its word ceiling): no usual exists yet on the first day. */
    const val LEGEND_TEXT_FIRST_RUN = "~ = estimate from the ring, ± = how far off it may be"

    /** "~" for a value with this mark, nothing for a greyed (dashed) value or one with no mark. */
    fun tildeFor(mark: TrustMarkKind): String = if (mark == TrustMarkKind.DASHED || mark == TrustMarkKind.NONE) "" else TILDE

    /** True for the marks of an estimate: a ring estimate (half) or a rough estimate (hollow). */
    fun isEstimate(mark: TrustMarkKind): Boolean = mark == TrustMarkKind.HALF || mark == TrustMarkKind.HOLLOW

    /**
     * "~62" for an estimate; the text unchanged when it is not one, does not start with a number (words such as "No
     * value yet"), already has "~", or is a lower bound ("≥ 6,200": the sign already says what kind of number it is).
     */
    fun mark(value: String, mark: TrustMarkKind): String = if (isEstimate(mark)) approx(value) else value

    /**
     * "~23:06". Only a text that starts with a number (or its sign) gets the mark: words ("so far ~62 bpm", "No value
     * yet"), an empty text, "–", a lower bound "≥ …" and a text that already has "~" stay as they are.
     */
    fun approx(value: String): String {
        val v = value.trim()
        if (v.isEmpty() || TILDE in v) return value
        val first = v.first()
        val numeric = first.isDigit() || ((first == '+' || first == '-' || first == '−') && v.length > 1 && v[1].isDigit())
        return if (numeric) TILDE + v else value
    }

    /** "±30 min"; null for no spread. */
    fun spread(minutes: Int?, unit: String = "min"): String? = minutes?.let { "$PLUS_MINUS$it $unit" }

    /**
     * The spread of a sleep window: "±30 min" when both edges agree, "bedtime ±30 · wake ±73 min" when they differ
     * (v0.8 said "±30 / ±73 min", which was hard to place). Null when neither edge has one.
     */
    fun edges(onset: Int?, wake: Int?): String? = when {
        onset == null && wake == null -> null
        // With one edge only, the edge is named, so "±30 min" never reads as if it held for both.
        wake == null -> "bedtime $PLUS_MINUS$onset min"
        onset == null -> "wake $PLUS_MINUS$wake min"
        onset == wake -> spread(onset)
        else -> "bedtime $PLUS_MINUS$onset · wake $PLUS_MINUS$wake min"
    }

    /** "~6 h 45–9 h 32": a two-sided range keeps both ends and one "~". */
    fun range(low: String, high: String): String = "$TILDE$low–$high"

    /** Replaces a leading "about " with "~" ("about 1,650 kcal" -> "~1,650 kcal"); other text unchanged. */
    fun aboutToTilde(text: String): String = ABOUT.replace(text) { TILDE + it.groupValues[1] }

    private val ABOUT = Regex("""\babout (?=[\d±~])(\S)""")

    /**
     * The day's heart rate from the ring in the notation: "Today: 59–83 bpm, median 69 (235 readings, 8
     * greyed)" -> "Today: ~59–83 bpm, median ~69 (235 readings, 8 greyed)". The greyed readings are only counted, never
     * shown, so they get no "~". Other text unchanged.
     */
    fun dayHr(line: String): String = DAY_HR.replace(line) { m ->
        "${m.groupValues[1]}: ~${m.groupValues[2]}–${m.groupValues[3]} bpm, median ~${m.groupValues[4]}"
    }

    private val DAY_HR = Regex("""^(\s*[A-Za-z][A-Za-z ]*): (\d+)–(\d+) bpm, median (\d+)""")
}
