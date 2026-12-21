package dev.ringlab.app.design

/**
 * Keeps a value on one line: the spaces inside a number and its unit ("62 bpm", "9 h 07", "2,300 kcal")
 * become no-break spaces (U+00A0) at draw time. Model strings keep plain spaces, so tests stay readable. Pure.
 */
object NoBreak {
    const val NBSP = '\u00A0'

    private val UNIT = Regex("""(\d) (bpm|h|min|kcal|steps|°C|mV|nights|s|ms|g|%)(?![\p{L}\d])""")
    private val DURATION = Regex("""(\d${NBSP}h) (\d{2})(?!\d)""")
    private val SIGN = Regex("""(^|[\s(])([+±-]) (\d)""")

    fun of(text: String): String {
        var t = UNIT.replace(text) { "${it.groupValues[1]}$NBSP${it.groupValues[2]}" }
        t = DURATION.replace(t) { "${it.groupValues[1]}$NBSP${it.groupValues[2]}" }
        t = SIGN.replace(t) { "${it.groupValues[1]}${it.groupValues[2]}$NBSP${it.groupValues[3]}" }
        return t
    }
}

/** Shorthand for [NoBreak.of], for value Texts. */
fun noBreak(text: String): String = NoBreak.of(text)
