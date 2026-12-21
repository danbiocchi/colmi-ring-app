package dev.ringlab.app.ui.calibration

import dev.ringlab.app.science.UserProfile
import dev.ringlab.app.ui.ScreenSources

/** Profile for the energy estimate and the free weekdays as plain values. */
data class ProfileView(val profile: UserProfile? = null, val freeWeekdays: Set<Int> = setOf(6, 7))

object ProfileModel {
    const val PROFILE_TITLE = "Energy profile"
    const val FREE_TITLE = "Free days"
    const val FREE_BODY = "Your usual days off. Used only for the free-day shift."
    const val NEED_NUMBERS = "Type the birth year and the height in cm as whole numbers and the weight in kg, for example 1990, 178 and 72.5."
    const val NO_PROFILE = "No profile stored yet: without it no energy estimate is shown."
    const val RESET_TITLE = "Learn your usual again?"
    const val RESET_HEAD = "After a ring or finger change"
    const val RESET_WHEN = "Your old usual no longer fits."
    const val RESET_BUTTON = "I changed finger or ring size"
    /** The dialog note already says it restarts tonight. */
    const val RESET_CONFIRM = "Reset"
    const val RESET_REASON = "finger or ring size changed"

    /** ISO weekday (1 = Monday) with its short name. */
    val WEEKDAYS: List<Pair<Int, String>> = listOf(1 to "Mon", 2 to "Tue", 3 to "Wed", 4 to "Thu", 5 to "Fri", 6 to "Sat", 7 to "Sun")

    /** Runs on Dispatchers.IO inside the controller's science section (rememberModel). */
    fun build(src: ScreenSources): ProfileView = ProfileView(src.science.profile(), src.science.freeWeekdays())

    /** The profile as typed, or null while a field is not a number (the same checks as the v0.6 form). */
    fun parse(male: Boolean, birthYear: String, heightCm: String, weightKg: String): UserProfile? {
        val by = birthYear.trim().toIntOrNull() ?: return null
        val cm = heightCm.trim().toIntOrNull() ?: return null
        val kg = weightKg.trim().toDoubleOrNull() ?: return null
        return UserProfile(male, by, cm, kg)
    }

    /** Said under the form once every field holds something that still does not parse. */
    fun reason(male: Boolean, birthYear: String, heightCm: String, weightKg: String): String? =
        if (birthYear.isNotBlank() && heightCm.isNotBlank() && weightKg.isNotBlank() && parse(male, birthYear, heightCm, weightKg) == null) NEED_NUMBERS else null

    fun toggled(free: Set<Int>, iso: Int, on: Boolean): Set<Int> = if (on) free + iso else free - iso

    const val NOT_READ = "Reading…"

    /** The chosen weekdays as saved screen state: "6,7". */
    fun encodeDays(free: Set<Int>): String = free.sorted().joinToString(",")

    fun decodeDays(text: String): Set<Int> = text.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }.toSet()

    /** "Sat, Sun" or "none". */
    fun freeText(free: Set<Int>): String = WEEKDAYS.filter { it.first in free }.joinToString(", ") { it.second }.ifEmpty { "none" }

    fun weight(kg: Double): String = if (kg == Math.rint(kg)) kg.toLong().toString() else kg.toString()
}
