package dev.ringlab.app.ui

/**
 * How a status line from the controller is framed: a failure is an ALERT note with an icon and a short
 * title, a risk a WARN note, progress one quiet card with a thin bar; anything else is a plain line (QUIET). The text
 * itself is shown unchanged: only its frame changes. Pure.
 */
enum class StatusKind { ALERT, WARN, PROGRESS, QUIET }

object StatusKinds {
    private val ALERT = listOf(
        "Sync failed", "Scan failed", "Could not", "Error:", "Bluetooth is off",
        // The other controller failures get the same frame.
        NO_SCANNER, NO_SCAN_PERMISSION, "Pairing failed", RING_NO_ANSWER,
    )
    private val WARN = listOf("Sync was cut short")

    private const val NO_SCANNER = "This phone has no Bluetooth LE scanner"
    private const val NO_SCAN_PERMISSION = "Android did not allow scanning"
    private const val RING_NO_ANSWER = "The ring did not respond"
    private const val BACKGROUND_SYNC = "Sync finished ("
    private const val RUN_AGAIN = "Run it again."
    private val PROGRESS = listOf("Sync starting", "Sync:", "Connecting")

    fun classify(text: String): StatusKind {
        val t = text.trim()
        return when {
            t.isEmpty() -> StatusKind.QUIET
            ALERT.any { t.startsWith(it) } -> StatusKind.ALERT
            WARN.any { t.startsWith(it) } -> StatusKind.WARN
            t.startsWith(BACKGROUND_SYNC) && t.endsWith(RUN_AGAIN) -> StatusKind.WARN
            PROGRESS.any { t.startsWith(it) } -> StatusKind.PROGRESS
            else -> StatusKind.QUIET
        }
    }

    /**
     * The short title of an ALERT or WARN note: the known prefix in plain words ("Sync failed", "Could not find
     * R09_TEST", "Bluetooth is off"). Null for PROGRESS and QUIET (no title).
     */
    fun title(text: String): String? {
        val t = text.trim()
        val base = baseTitle(t) ?: return null
        // A bracket right after the title belongs to it ("Scan failed (Android error 2)"), so the body
        // starts with a word, not with "(".
        val rest = t.removePrefix(base)
        val close = rest.indexOf(')')
        return if (rest.startsWith(" (") && close > 0) base + rest.substring(0, close + 1) else base
    }

    private fun baseTitle(t: String): String? {
        return when (classify(t)) {
            StatusKind.ALERT -> when {
                t.startsWith("Sync failed") -> "Sync failed"
                t.startsWith("Scan failed") -> "Scan failed"
                t.startsWith("Bluetooth is off") -> "Bluetooth is off"
                t.startsWith("Error:") -> "Error"
                t.startsWith(NO_SCANNER) -> "No Bluetooth scanner"
                t.startsWith(NO_SCAN_PERMISSION) -> "Scanning not allowed"
                t.startsWith("Pairing failed") -> "Pairing failed"
                t.startsWith(RING_NO_ANSWER) -> "No answer from the ring"
                // "Could not find R09_TEST. (reason)" -> "Could not find R09_TEST"
                else -> t.substringBefore(". ").substringBefore(": ").substringBefore(" (").trimEnd('.')
            }
            StatusKind.WARN -> if (t.startsWith(BACKGROUND_SYNC)) "Run the sync again" else "Sync was cut short"
            else -> null
        }
    }

    /** What the note says under its title; empty when the title already says all of it. */
    fun body(text: String): String {
        val t = text.trim()
        val title = title(t) ?: return t
        val rest = t.removePrefix(title).trimStart('.', ':', ' ')
        return rest
    }

    /** [body] as drawn: the first letter in upper case. The stored text stays as it is. */
    fun displayBody(text: String): String = body(text).replaceFirstChar { it.uppercase() }
}

/**
 * v0.9: the state of a trend note as a glyph (colours and icons over words). Each glyph keeps its words as its
 * screen-reader label ([NoteGlyphs.words]); a glyph is a shape, never colour alone. Pure.
 * - TREND_ONLY: a rough value shown as a trend and never judged (a small chart icon, not an arrow, so an
 *   arrow always means "go there"). Its words leave the face.
 * - LEARNING: still learning the usual (an hourglass; the count stays in words, the word "learning" leaves the face).
 * - WITHIN: "no meaningful change" (an "=" in the accent colour; the words leave the face).
 * - ABOVE / BELOW: the engine's own message "likely above your usual" and the like (a triangle in the warn colour);
 *   the words stay on the face, the glyph only adds to them. Only where the engine already judges.
 * - NONE: no glyph.
 */
enum class NoteGlyph { TREND_ONLY, LEARNING, WITHIN, ABOVE, BELOW, NONE }

object NoteGlyphs {
    const val TREND_ONLY_WORDS = "trend only"
    const val LEARNING_WORDS = "learning"
    private const val TAIL = " · $TREND_ONLY_WORDS"
    private const val SEP = " · "
    private const val NO_CHANGE = "no meaningful change"
    private val ABOVE = Regex("""^(likely |very likely )?above your usual""")
    private val BELOW = Regex("""^(likely |very likely )?below your usual""")
    private val LEARNING_COUNT = Regex("""^learning (?=\d)""")

    fun of(note: String?): NoteGlyph {
        if (note == null) return NoteGlyph.NONE
        val first = note.lines().first()
        val last = first.substringAfterLast(SEP)
        return when {
            first.endsWith(TAIL) || first == TREND_ONLY_WORDS -> NoteGlyph.TREND_ONLY
            first.contains(LEARNING_WORDS) -> NoteGlyph.LEARNING
            // A line that is only these words keeps them (a lone "=" would say too little).
            last == NO_CHANGE && first.contains(SEP) -> NoteGlyph.WITHIN
            ABOVE.containsMatchIn(last) -> NoteGlyph.ABOVE
            BELOW.containsMatchIn(last) -> NoteGlyph.BELOW
            else -> NoteGlyph.NONE
        }
    }

    /** The words of a glyph, for screen readers ("trend only", "learning", "no meaningful change"); null for NONE. */
    fun words(glyph: NoteGlyph): String? = when (glyph) {
        NoteGlyph.TREND_ONLY -> TREND_ONLY_WORDS
        NoteGlyph.LEARNING -> LEARNING_WORDS
        NoteGlyph.WITHIN -> NO_CHANGE
        NoteGlyph.ABOVE -> "above your usual"
        NoteGlyph.BELOW -> "below your usual"
        NoteGlyph.NONE -> null
    }

    /**
     * The note as drawn next to its glyph: "your usual 55 ±1 · trend only" -> "your usual 55 ±1"; "your usual 54 ±2 ·
     * 7-night average 55 · no meaningful change" -> "your usual 54 ±2 · 7-night average 55"; "no reading yet · learning
     * 0 of 14" -> "no reading yet · 0 of 14". ABOVE and BELOW keep every word.
     */
    fun face(note: String?): String? {
        if (note == null) return null
        val glyph = of(note)
        val lines = note.lines()
        val first = when (glyph) {
            NoteGlyph.TREND_ONLY -> lines.first().removeSuffix(TAIL).let { if (it == TREND_ONLY_WORDS) "" else it }
            NoteGlyph.WITHIN -> lines.first().split(SEP).dropLast(1).joinToString(SEP)
            NoteGlyph.LEARNING -> lines.first().split(SEP)
                .filter { it != LEARNING_WORDS }
                .map { LEARNING_COUNT.replace(it, "") }
                .joinToString(SEP)
            else -> return note
        }
        return (listOf(first) + lines.drop(1)).filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { null }
    }
}
