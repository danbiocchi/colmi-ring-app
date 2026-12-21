package dev.ringlab.app.ui

/**
 * The harness's word rule (shots/ShotHarness TextBlock.wordCount): pieces between whitespace or no-break
 * spaces that hold a letter or a digit.
 */
object WordCount {
    private val SPACES = Regex("[\\s\u00A0\u202F]+")

    fun of(text: String): Int = text.split(SPACES).count { piece -> piece.any { it.isLetterOrDigit() } }

    /** Sentences of a text: split after ". ", "; " and line breaks. */
    fun sentences(text: String): List<String> = text.split(Regex("""(?<=[.;])\s+|\n""")).filter { it.isNotBlank() }
}
