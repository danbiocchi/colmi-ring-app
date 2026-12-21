package dev.ringlab.core.science.night

import dev.ringlab.core.science.EpochDay
import dev.ringlab.core.science.LocalMin
import kotlin.math.abs

/** One night's window on the local time line, keyed by its wake date. */
data class NightSpan(val day: EpochDay, val onset: LocalMin, val wake: LocalMin)

/** Sleep Regularity Index and the share of possible epoch pairs that were valid. */
data class Sri(val value: Double, val validShare: Double)

/** Sleep timing descriptions. No health claim is attached to any of these. */
object SleepTiming {
    const val SRI_MIN_VALID_SHARE = 0.8
    const val MID_SLEEP_MIN_NIGHTS = 14
    const val SRI_DAYS = 7
    const val EPOCH_MIN = 5
    const val EPOCHS_PER_DAY = 1440 / EPOCH_MIN      // 288
    const val JETLAG_MIN_FREE = 2
    const val JETLAG_MIN_WORK = 5
    /** Local minute of day from which an epoch belongs to the next night (the night search span starts at 18:00). */
    const val EVENING_FROM_MIN = 18 * 60
    val DEFAULT_FREE_DAYS: Set<Int> = setOf(6, 7)

    /**
     * SRI [Fischer 2021] over consecutive days. [nights] has one entry per consecutive day (wake date), null = no
     * window that day. 5-minute epochs of calendar days. An epoch before 18:00 of day c belongs to night c, an epoch
     * from 18:00 to night c + 1 (the night whose search span holds it). State: asleep inside that night's window,
     * awake outside it, missing when the epoch overlaps a gap or its night has no window (or lies beyond the list).
     * Pairs (day i, day i + 1) at the same clock epoch with a missing side are skipped.
     * `SRI = -100 + 200 x matches / validPairs`. Needs at least 7 days and validPairs / possiblePairs >= 0.8; else null.
     * Ring-off, charging and lockout time is therefore never counted as wake.
     */
    fun sri(nights: List<NightSpan?>, gaps: List<Gap>): Sri? {
        if (nights.size < SRI_DAYS) return null
        // 7 consecutive days with a window: one missing night anywhere, first and last included, gives null.
        if (nights.any { it == null }) return null
        val firstIdx = nights.indexOfFirst { it != null }
        if (firstIdx < 0) return null
        val baseDay = nights[firstIdx]!!.day - firstIdx
        // One entry per consecutive day; a list that breaks this is not a valid series (no guess is made).
        if (nights.withIndex().any { (i, n) -> n != null && n.day != baseDay + i }) return null
        val sortedGaps = gaps.sortedBy { it.start }

        // state[d][e]: 1 asleep, 0 awake, -1 missing
        val days = nights.size
        val state = Array(days) { IntArray(EPOCHS_PER_DAY) }
        for (d in 0 until days) {
            val calDay = baseDay + d
            for (e in 0 until EPOCHS_PER_DAY) {
                val minOfDay = e * EPOCH_MIN
                val s: LocalMin = calDay * 1440 + minOfDay
                val owner = if (minOfDay < EVENING_FROM_MIN) d else d + 1
                val night = nights.getOrNull(owner)
                state[d][e] = when {
                    night == null -> -1
                    overlapsGap(sortedGaps, s, s + EPOCH_MIN) -> -1
                    s >= night.onset && s < night.wake -> 1
                    else -> 0
                }
            }
        }
        var valid = 0
        var matches = 0
        for (d in 0 until days - 1) for (e in 0 until EPOCHS_PER_DAY) {
            val a = state[d][e]
            val b = state[d + 1][e]
            if (a < 0 || b < 0) continue
            valid++
            if (a == b) matches++
        }
        val possible = (days - 1) * EPOCHS_PER_DAY
        val share = valid.toDouble() / possible
        if (valid == 0 || share < SRI_MIN_VALID_SHARE) return null
        return Sri(-100.0 + 200.0 * matches / valid, share)
    }

    private fun overlapsGap(sorted: List<Gap>, s: LocalMin, e: LocalMin): Boolean {
        for (g in sorted) {
            if (g.start >= e) return false
            if (g.end > s) return true
        }
        return false
    }

    /** Mid-sleep (onset + tib / 2) in minutes from local midnight of the wake date; negative = before midnight. */
    fun midSleepMinutes(n: NightSpan): Double = n.onset + (n.wake - n.onset) / 2.0 - n.day * 1440.0

    /** Mean mid-sleep; null under 14 nights (the engine passes the last 28 days). */
    fun meanMidSleep(nights: List<NightSpan>): Double? {
        if (nights.size < MID_SLEEP_MIN_NIGHTS) return null
        return nights.map { midSleepMinutes(it) }.average()
    }

    /** ISO weekday (1 = Monday .. 7 = Sunday) of an epoch day. 1970-01-01 was a Thursday. */
    fun isoWeekday(day: EpochDay): Int = Math.floorMod(day + 3, 7L).toInt() + 1

    /**
     * |mean mid-sleep on free days - mean on work days|; a night's day type is the ISO weekday of its wake date.
     * Needs at least 14 nights with at least 2 free and 5 work nights; else null.
     */
    fun socialJetlag(nights: List<NightSpan>, freeWeekdays: Set<Int>): Double? {
        if (nights.size < MID_SLEEP_MIN_NIGHTS) return null
        val (free, work) = nights.partition { isoWeekday(it.day) in freeWeekdays }
        if (free.size < JETLAG_MIN_FREE || work.size < JETLAG_MIN_WORK) return null
        return abs(free.map { midSleepMinutes(it) }.average() - work.map { midSleepMinutes(it) }.average())
    }
}
