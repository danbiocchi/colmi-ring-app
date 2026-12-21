package dev.ringlab.app

import dev.ringlab.app.data.Summaries
import dev.ringlab.app.data.UtcTime
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

class TimeTest {
    private val newYork = ZoneId.of("America/New_York")

    @Test
    fun eachTimestampGetsTheOffsetOfItsOwnDay() {
        // A week that spans the end of daylight saving time (2026-11-01 in New York).
        assertEquals("2026-10-31T16:00:00Z" to -240, UtcTime.localToUtc(LocalDateTime.of(2026, 10, 31, 12, 0), newYork))
        assertEquals("2026-11-02T17:00:00Z" to -300, UtcTime.localToUtc(LocalDateTime.of(2026, 11, 2, 12, 0), newYork))
        assertEquals("2026-12-03T05:35:00Z" to -300, UtcTime.localToUtc(LocalDateTime.of(2026, 12, 3, 0, 35), ZoneOffset.ofHours(-5)))
    }

    @Test
    fun theRepeatedHourIsReadAsItsFirstOccurrence() {
        assertEquals("2026-11-01T05:30:00Z" to -240, UtcTime.localToUtc(LocalDateTime.of(2026, 11, 1, 1, 30), newYork))
    }

    @Test
    fun theSkippedHourIsReadWithTheOffsetFromBeforeTheChange() {
        // 02:30 does not exist on 2026-03-08; a ring that was not re-synced means 07:30 UTC by it.
        val (utc, offset) = UtcTime.localToUtc(LocalDateTime.of(2026, 3, 8, 2, 30), newYork)
        assertEquals("2026-03-08T07:30:00Z", utc)
        assertEquals(-300, offset)
        assertEquals(LocalDateTime.of(2026, 3, 8, 2, 30), UtcTime.toLocal(utc, offset)) // converts back exactly
    }

    @Test
    fun utcTextRoundTrips() {
        assertEquals("2026-11-30T18:04:05Z", UtcTime.format(LocalDateTime.of(2026, 11, 30, 18, 4, 5)))
        assertEquals(LocalDateTime.of(2026, 11, 30, 18, 4, 5), UtcTime.parse("2026-11-30T18:04:05Z"))
        val micros = LocalDateTime.of(2026, 11, 30, 18, 4, 5, 123_456_000)
        assertEquals("2026-11-30T18:04:05.123456Z", UtcTime.format(micros))
        assertEquals(micros, UtcTime.parse("2026-11-30T18:04:05.123456Z"))
        assertEquals(27, UtcTime.now().length)
    }

    @Test
    fun numbersAreRoundedLikePython() {
        assertEquals("-", Summaries.num(null))
        assertEquals("62", Summaries.num(62.5)) // half to even, as Python's format does
        assertEquals("64", Summaries.num(63.5))
        assertEquals("36.0", Summaries.num(36.0, 1))
        assertEquals("1.47", Summaries.num(1.4749, 2))
    }
}
