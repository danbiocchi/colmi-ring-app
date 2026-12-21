package dev.ringlab.app.ui

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Display formats of v0.8. Rounding here is for display only: the model values are unchanged. Pure. */
object Formats {
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val DAY_YEAR = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)

    /** A whole-number signed bpm delta: "+2 bpm", "+0 bpm", "-1 bpm". Never "same as your usual". */
    fun signedBpm(delta: Double): String {
        val r = delta.roundToLong()
        return (if (r >= 0) "+$r" else "-${-r}") + " bpm"
    }

    /** As [signedBpm] without the unit: "+2", "+0", "-1". */
    fun signedWhole(delta: Double): String {
        val r = delta.roundToLong()
        return if (r >= 0) "+$r" else "-${-r}"
    }

    /** Energy rounded to 50 for display: "~2,300 kcal" (v0.9 notation). */
    fun energy(kcal: Double): String = "~" + String.format(Locale.US, "%,d", ((kcal / 50.0).roundToInt() * 50)) + " kcal"

    /** "Mon 14 Dec"; the year is added only when it is not the current year ("Mon 14 Dec 2025"). */
    fun dayLabel(day: LocalDate, today: LocalDate = LocalDate.now()): String =
        if (day.year == today.year) DAY.format(day) else DAY_YEAR.format(day)

    /** An en dash range "a–b": ranges built in ui/ use the en dash; ISO dates keep their hyphens. */
    fun range(a: String, b: String): String = "$a–$b"
}
