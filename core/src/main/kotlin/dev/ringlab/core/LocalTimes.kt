package dev.ringlab.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.number

/**
 * Arithmetic on LOCAL wall-clock times, the way the ring (and the Python
 * tool's naive datetimes) count them: seconds since 1970-01-01T00:00 with no
 * timezone and no daylight-saving jumps.
 */
internal object LocalTimes {
    const val SECONDS_PER_DAY = 86400L

    fun midnightSeconds(day: LocalDate): Long = day.toEpochDays() * SECONDS_PER_DAY

    /** Whole seconds; a fraction of a second is dropped. */
    fun toSeconds(dt: LocalDateTime): Long = midnightSeconds(dt.date) + dt.time.toSecondOfDay()

    fun dateFromSeconds(seconds: Long): LocalDate =
        LocalDate.fromEpochDays(seconds.floorDiv(SECONDS_PER_DAY).toInt())

    fun fromSeconds(seconds: Long): LocalDateTime = LocalDateTime(
        dateFromSeconds(seconds),
        LocalTime.fromSecondOfDay(seconds.mod(SECONDS_PER_DAY).toInt()),
    )

    fun minusDays(day: LocalDate, days: Int): LocalDate =
        LocalDate.fromEpochDays((day.toEpochDays() - days).toInt())

    fun month(dt: LocalDateTime): Int = dt.month.number

    fun day(dt: LocalDateTime): Int = dt.day

    /** "2026-11-30 06:40:00": Python's str(datetime), used in warning texts. */
    fun pythonStr(dt: LocalDateTime): String {
        fun two(n: Int) = n.toString().padStart(2, '0')
        return "${dt.date} ${two(dt.hour)}:${two(dt.minute)}:${two(dt.second)}"
    }
}
