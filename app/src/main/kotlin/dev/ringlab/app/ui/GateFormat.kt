package dev.ringlab.app.ui

import dev.ringlab.app.science.GateView

/**
 * Short faces for the feature gates. The engine's texts (frozen core Gates.kt) stay the
 * source: the need text is replaced only by a short text per gate id (the need is fixed per gate) and the full need
 * goes behind "Why?"; the have text is shortened only through a tested pattern map, and any have text the map does
 * not know is shown as the engine gives it. Never a fixed "none". Pure.
 */
object GateFormat {
    /** One short need text per gate id; an unknown gate keeps the engine's need text. */
    private val NEED_SHORT = mapOf(
        // One need text for the raw capture on every screen (Trends, Activation, Limits, Calendar, Live).
        "raw_25hz" to RAW_NEED,
        "hrv_absolute_ms" to "the fast capture and chest-strap HRV on 10 nights and 10 mornings",
        "trends_14_nights" to "14 usable nights",
        "unusual_night_flags" to "30 usable nights",
        "temperature_deviation" to "a temperature sensor and 14 nights",
        "temperature_validated" to "7 nights matching a temperature logger within ±0.4 °C",
        "steps_calibrated" to "200-step counted walks at 3 paces within ±3%",
        "sleep_regularity" to "7 days in a row",
        "social_jetlag" to "14 nights in 28",
    )

    const val RAW_NEED = "3 clean fast captures"

    fun needShort(gate: String, need: String): String = NEED_SHORT[gate] ?: need.trimEnd('.')

    private val OF_NIGHTS = Regex("""^(\d+) of (\d+) nights$""")
    private val STRAP = Regex("""^(\d+) chest-strap nights and (\d+) mornings(; raw capture locked)?$""")
    private val LOGGER = Regex("""^(\d+) logger nights; not validated on this ring$""")
    private val PACES = Regex("""^(\d+) of (\d+) paces; not calibrated$""")

    /**
     * The "So far" part, shortened by known patterns: "no raw capture checked yet" -> "none", "0 of 14 nights" ->
     * "0 of 14", "1 of 3 paces; not calibrated" -> "1 of 3 paces". Unknown text passes unchanged.
     */
    fun shortHave(have: String): String {
        val h = have.trim().trimEnd('.')
        if (h == "no raw capture checked yet" || h == "no raw capture stored yet") return "none"
        OF_NIGHTS.matchEntire(h)?.let { return "${it.groupValues[1]} of ${it.groupValues[2]}" }
        STRAP.matchEntire(h)?.let {
            val n = it.groupValues[1]
            val m = it.groupValues[2]
            return if (n == "0" && m == "0") "none" else "$n nights and $m mornings"
        }
        LOGGER.matchEntire(h)?.let { return "${it.groupValues[1]} nights" }
        PACES.matchEntire(h)?.let { return "${it.groupValues[1]} of ${it.groupValues[2]} paces" }
        return h
    }

    /** "Locked: needs <short need>. So far: <short have>." (the 8.1 form). */
    fun lockedShort(g: GateView): String = ScienceText.locked("needs " + needShort(g.gate, g.need), shortHave(g.have))

    /** The detail behind "Why?" of a locked gate: the engine's need and unlock texts, word for word. */
    fun lockedDetail(g: GateView): String =
        "Needs: ${g.need.trimEnd('.')}. Unlocks: ${g.unlocks.trimEnd('.')}."

    /** An unlocked gate: the face and the detail for "Why?" (null when the face says it all). */
    data class Unlocked(val face: String, val detail: String?)

    private val HAVE_OF = Regex("""^(\d+) of (\d+) nights$""")

    /**
     * "41 of 14 nights" gives "unlocked · 41 nights (needs 14)"; any other have text gives "unlocked" with the have
     * text word for word as the detail.
     */
    fun unlocked(have: String): Unlocked {
        val h = have.trim().trimEnd('.')
        HAVE_OF.matchEntire(h)?.let { return Unlocked("unlocked · ${it.groupValues[1]} nights (needs ${it.groupValues[2]})", null) }
        return Unlocked("unlocked", h)
    }
}
