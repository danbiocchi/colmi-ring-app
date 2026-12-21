package dev.ringlab.core.science.night

import dev.ringlab.core.science.LocalMin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal const val D: Long = 20000L
internal fun at(day: Long, h: Int, m: Int = 0): LocalMin = day * 1440 + h * 60 + m
internal fun hourOf(day: Long, h: Int): Long = at(day, h) / 60
internal fun every(from: LocalMin, to: LocalMin, step: Int): List<LocalMin> = (from until to step step.toLong()).toList()

/** Gaps and hour states. */
class WearTest {

    @Test
    fun intervalIsTheMedianSpacingClamped() {
        assertEquals(5, Wear.inferIntervalMin(emptyList()))
        assertEquals(5, Wear.inferIntervalMin(listOf(0L, 30L)))           // fewer than 3 samples
        assertEquals(30, Wear.inferIntervalMin(every(0, 600, 30)))
        assertEquals(5, Wear.inferIntervalMin(every(0, 60, 1)))           // clamped up to 5
        assertEquals(60, Wear.inferIntervalMin(every(0, 1440, 120)))      // clamped down to 60
        assertEquals(10, Wear.inferIntervalMin(listOf(0L, 10L, 20L, 30L, 300L))) // one long hole does not move the median
    }

    @Test
    fun noGapWhenSamplesAreRegular() {
        val t = every(at(D, 0), at(D, 6) + 1, 5)
        assertEquals(emptyList(), Wear.gaps(t, emptyList(), at(D, 0), at(D, 6), 5))
    }

    @Test
    fun gapRunsFromPreviousPlusIntervalToNext() {
        val t = every(at(D, 0), at(D, 2) + 1, 5) + every(at(D, 3, 30), at(D, 6) + 1, 5)
        val g = Wear.gaps(t, emptyList(), at(D, 0), at(D, 6), 5)
        assertEquals(listOf(Gap(at(D, 2, 5), at(D, 3, 30), Gap.NO_READINGS)), g)
        assertEquals(85, Wear.gapMinutes(g, at(D, 0), at(D, 6)))
        assertEquals(30, Wear.gapMinutes(g, at(D, 3), at(D, 4)))
        assertEquals(0, Wear.gapMinutes(g, at(D, 4), at(D, 5)))
    }

    @Test
    fun gapThresholdIsThreeIntervalsOrThirtyMinutes() {
        // interval 5: a 30-minute spacing is not a gap, 35 is
        assertEquals(0, Wear.gaps(listOf(0L, 30L, 60L), emptyList(), 0, 60, 5).size)
        assertEquals(1, Wear.gaps(listOf(0L, 35L, 60L), emptyList(), 0, 60, 5).size)
        // interval 30: spacing of 90 is not a gap, 95 is
        assertEquals(0, Wear.gaps(listOf(0L, 90L, 120L), emptyList(), 0, 120, 30).size)
        assertEquals(listOf(Gap(30, 125, Gap.NO_READINGS)), Wear.gaps(listOf(0L, 125L, 150L), emptyList(), 0, 150, 30))
    }

    @Test
    fun edgesOfTheSpanCount() {
        val t = every(at(D, 2), at(D, 4) + 1, 5)
        val g = Wear.gaps(t, emptyList(), at(D, 0), at(D, 6), 5)
        assertEquals(listOf(Gap(at(D, 0), at(D, 2), Gap.NO_READINGS), Gap(at(D, 4, 5), at(D, 6), Gap.NO_READINGS)), g)
        // nothing at all: the whole span is one gap
        assertEquals(listOf(Gap(at(D, 0), at(D, 6), Gap.NO_READINGS)), Wear.gaps(emptyList(), emptyList(), at(D, 0), at(D, 6), 5))
        // a sample just before the span is a neighbour
        val g2 = Wear.gaps(listOf(at(D, 0) - 5) + every(at(D, 0, 10), at(D, 6) + 1, 5), emptyList(), at(D, 0), at(D, 6), 5)
        assertEquals(emptyList(), g2)
    }

    @Test
    fun chargingKind() {
        val t = every(at(D, 0), at(D, 1) + 1, 5) + every(at(D, 3), at(D, 4) + 1, 5)
        val g = Wear.gaps(t, listOf(at(D, 2)), at(D, 0), at(D, 4), 5)
        assertEquals(Gap.CHARGING, g.single().kind)
        val g2 = Wear.gaps(t, listOf(at(D, 5)), at(D, 0), at(D, 4), 5)
        assertEquals(Gap.NO_READINGS, g2.single().kind)
    }

    @Test
    fun gapMinutesCountsOverlapsOnce() {
        val g = listOf(Gap(0, 30, Gap.NO_READINGS), Gap(20, 50, Gap.CHARGING))
        assertEquals(50, Wear.gapMinutes(g, 0, 100))
        assertEquals(10, Wear.gapMinutes(g, 40, 100))
        assertEquals(0, Wear.gapMinutes(g, 100, 50))
    }

    private val day = setOf(D)
    private fun states(steps: Map<Long, Int>, hr: List<LocalMin>, gaps: List<Gap>, activityDays: Set<Long>) =
        Wear.hourStates(hourOf(D, 1)..hourOf(D, 3), steps, hr, gaps, activityDays)

    @Test
    fun hourStates() {
        val h1 = hourOf(D, 1); val h2 = hourOf(D, 2); val h3 = hourOf(D, 3)
        val hr = every(at(D, 1), at(D, 4), 5)
        val s = states(mapOf(h1 to 10, h2 to 21), hr, emptyList(), day)
        assertEquals(HourState.STILL, s[h1])
        assertEquals(HourState.MOVING, s[h2])
        // no record + HR sample + the day has activity records = still
        assertEquals(HourState.STILL, s[h3])
    }

    @Test
    fun noRecordOnADayWithoutAnyActivityRecordIsUnknown() {
        val hr = every(at(D, 1), at(D, 4), 5)
        val s = states(emptyMap(), hr, emptyList(), emptySet())
        assertTrue(s.values.all { it == HourState.UNKNOWN })
    }

    @Test
    fun noRecordAndNoHrIsUnknown() {
        val s = states(emptyMap(), emptyList(), emptyList(), day)
        assertTrue(s.values.all { it == HourState.UNKNOWN })
        // steps <= 20 but no HR in the hour is unknown too
        assertEquals(HourState.UNKNOWN, states(mapOf(hourOf(D, 1) to 0), emptyList(), emptyList(), day)[hourOf(D, 1)])
    }

    @Test
    fun oneSampleAtFivePastThenAGapIsUnknown() {
        val hr = every(at(D, 0), at(D, 1, 5) + 1, 5) + every(at(D, 2, 30), at(D, 4), 5)
        val gaps = Wear.gaps(hr, emptyList(), at(D, 0), at(D, 4), 5)
        assertEquals(listOf(Gap(at(D, 1, 10), at(D, 2, 30), Gap.NO_READINGS)), gaps)
        val s = states(mapOf(hourOf(D, 1) to 0, hourOf(D, 2) to 0, hourOf(D, 3) to 0), hr, gaps, day)
        assertEquals(HourState.UNKNOWN, s[hourOf(D, 1)])       // 50 gap minutes
        assertEquals(HourState.UNKNOWN, s[hourOf(D, 2)])       // 30 gap minutes
        assertEquals(HourState.STILL, s[hourOf(D, 3)])
    }

    @Test
    fun nineteenGapMinutesIsStillTwentyIsNot() {
        val hr = listOf(at(D, 1, 30))
        val h = hourOf(D, 1)
        assertEquals(HourState.STILL, states(mapOf(h to 0), hr, listOf(Gap(at(D, 1), at(D, 1, 19), Gap.NO_READINGS)), day)[h])
        assertEquals(HourState.UNKNOWN, states(mapOf(h to 0), hr, listOf(Gap(at(D, 1), at(D, 1, 20), Gap.NO_READINGS)), day)[h])
    }

    @Test
    fun movingWinsEvenWithoutHr() {
        val h = hourOf(D, 1)
        assertEquals(HourState.MOVING, states(mapOf(h to 500), emptyList(), emptyList(), emptySet())[h])
    }

    @Test
    fun provenanceIsRingReported() {
        assertEquals("ring_reported_unverified", NightProvenance.PROVENANCE.key)
    }
}
