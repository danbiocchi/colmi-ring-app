package dev.ringlab.app.ui

import java.io.File

/**
 * The card-face word limits, checked on rendered text: every block of a
 * harness text dump, so composed rows and texts of every state are covered, not only hand-picked constants.
 *
 * - An overline (a block whose letters are all capitals) has at most [OVERLINE] words.
 * - A block that ends a sentence ("." "!" "?") is split into sentences; each has at most [SENTENCE] words.
 * - Any other block is a row; it has at most [ROW] words.
 *
 * Named exceptions (not card faces, or frozen):
 * - lines with a typed mark (○ ◐ ●) or starting "~ ": typed marks are allowed only in text-only lines that come as one
 *   string from the frozen controller (Data day rows, the Live workout line) and in raw rows (mono);
 * - [FROZEN]: texts from frozen files, which stay as they are.
 *
 * Collapsed "Why?" content is not composed, so it is not in a dump and not checked (not a card face).
 */
object CardFaceRules {
    const val OVERLINE = 4
    const val SENTENCE = 15
    const val ROW = 12

    /** Frozen texts, with the file they come from. */
    val FROZEN: Map<String, String> = mapOf(
        "A TAP ON THE RING DOES" to "gesture/ui/GesturesScreen.kt (frozen Gestures content)",
    )

    private val TYPED = Regex("[○◐●]")
    private val COUNT = Regex("""\s+\[\d+]$""")

    fun exempt(text: String): Boolean = TYPED.containsMatchIn(text) || text.startsWith("~ ") || RAW_ROW.containsMatchIn(text) || text in FROZEN

    /** v0.9: a raw row (mono, from the frozen controller) no longer starts with "~ " when greyed; it starts with its time. */
    private val RAW_ROW = Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}  """)

    /** The problems of one block, as "<kind> <words>: <text>"; empty when it keeps the limits. */
    fun problems(text: String): List<String> {
        val t = text.trim()
        if (t.isEmpty() || exempt(t)) return emptyList()
        val letters = t.filter { it.isLetter() }
        val words = WordCount.of(t)
        if (letters.length >= 2 && letters.all { it.isUpperCase() }) {
            return if (words > OVERLINE) listOf("overline $words: $t") else emptyList()
        }
        val sentences = t.split(Regex("""(?<=[.!?])\s+""")).filter { it.isNotBlank() }
        return if (sentences.size > 1 || t.last() in ".!?") {
            sentences.mapNotNull { s -> WordCount.of(s).takeIf { it > SENTENCE }?.let { "sentence $it: $s" } }
        } else {
            if (words > ROW) listOf("row $words: $t") else emptyList()
        }
    }

    /** The blocks of a harness dump (`- text   [n]` lines), without the word count. */
    fun blocks(dump: File): List<String> =
        dump.readLines().filter { it.startsWith("- ") }.map { it.removePrefix("- ").replace(COUNT, "").trim() }

    /** Every problem in every dump of [dir] (`<state>: <problem>`), sorted by state. */
    fun check(dir: File): List<String> =
        (dir.listFiles { f -> f.name.endsWith(".txt") } ?: emptyArray()).sortedBy { it.name }.flatMap { f ->
            blocks(f).flatMap { b -> problems(b).map { "${f.name.removeSuffix(".txt")}: $it" } }
        }
}
