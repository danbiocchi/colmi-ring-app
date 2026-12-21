package dev.ringlab.core.science

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The vendor screen rules 1-8 and the named cases. */
class VendorScreenTest {
    private val day0 = 20_000L * 1440           // local midnight of some day
    private fun at(h: Int, m: Int = 0): Long = day0 + h * 60L + m

    private fun ctx(
        live: List<HrPoint> = emptyList(), sleep: List<LongRange> = emptyList(), workouts: List<LongRange> = emptyList(),
        steps: Map<Long, Int> = emptyMap(), interval: Int = 5,
    ) = ScreenContext(live, sleep, workouts, steps, interval)

    /** Series of values every [step] minutes from [start]. */
    private fun series(start: Long, step: Int, vararg v: Double) = v.mapIndexed { i, x -> HrPoint(start + i * step, x) }

    private fun usable(t: ValueTag) = t.provenance == Provenance.RING_REPORTED
    private fun flagged(t: ValueTag) = t.provenance == Provenance.LIKELY_SUBSTITUTED && t.grade == Grade.X

    // ---- sleep state

    @Test
    fun sleepStateSpans() {
        assertEquals(emptyList(), VendorScreen.sleepStateSpans(listOf(at(23)..at(23, 50))))
        assertEquals(listOf(at(24)..at(31)), VendorScreen.sleepStateSpans(listOf(at(23)..at(31))))   // 23:00-07:00 -> 00:00-07:00
        assertEquals(emptyList(), VendorScreen.sleepStateSpans(listOf(at(1)..at(2))))                 // exactly 60 min: nothing
    }

    @Test
    fun rule1Implausible() {
        val s = series(at(12), 5, 70.0, 25.0, 70.5, 230.0, Double.NaN, 71.0)
        val tags = VendorScreen.screenHr(s, ctx())
        for (i in listOf(1, 3, 4)) assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, ScienceTags.R_IMPLAUSIBLE), tags[i])
        assertTrue(usable(tags[0]) && usable(tags[2]) && usable(tags[5]))
    }

    @Test
    fun lowValueAtSessionStartFlaggedButKeptInSleepState() {
        val start = at(23)
        val sleep = VendorScreen.sleepStateSpans(listOf(start..at(31)))
        // 45 at start + 20 min next to 52 and 54: the ring is still in its awake state
        val early = listOf(HrPoint(start + 15, 52.0), HrPoint(start + 20, 45.0), HrPoint(start + 25, 54.0))
        val t1 = VendorScreen.screenHr(early, ctx(sleep = sleep))
        assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, VendorScreen.R_LOW_FLAGGED), t1[1])
        // the same value at start + 90 with sleep-state neighbours is kept, grade C
        val late = series(start + 80, 5, 50.0, 52.0, 45.0, 51.0, 49.0)
        val t2 = VendorScreen.screenHr(late, ctx(sleep = sleep))
        assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.C, VendorScreen.R_LOW_SLEEP), t2[2])
    }

    @Test
    fun steadyLowNightInSleepStateUsableButFirstHourFlagged() {
        val start = at(23)
        val end = at(31)
        val sleep = VendorScreen.sleepStateSpans(listOf(start..end))
        val cycle = listOf(45.0, 46.0, 47.0, 48.0)
        val s = (0..((end - start) / 5).toInt()).map { HrPoint(start + it * 5L, cycle[it % 4]) }
        val tags = VendorScreen.screenHr(s, ctx(sleep = sleep))
        s.forEachIndexed { i, p ->
            if (p.t < start + 60) assertTrue(flagged(tags[i]), "first hour at +${p.t - start} min must be flagged")
            else assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.C, VendorScreen.R_LOW_SLEEP), tags[i], "+${p.t - start}")
        }
    }

    @Test
    fun awakeLowValueHasNoContinuityRescue() {
        val s = series(at(14), 5, 52.0, 47.0, 55.0)
        val tags = VendorScreen.screenHr(s, ctx())
        assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, VendorScreen.R_LOW_FLAGGED), tags[1])
    }

    @Test
    fun highBandNeedsTwoOutOfBandNeighboursWithinSix() {
        fun mid(vararg v: Double) = VendorScreen.screenHr(series(at(14), 5, *v), ctx())[v.size / 2]
        assertEquals(VendorScreen.R_HIGH_FLAGGED, mid(62.0, 62.5, 97.0, 61.0, 62.0).reason)                 // lone 97 between 62s
        assertTrue(flagged(mid(62.0, 62.5, 97.0, 61.0, 62.0)))
        assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.C, VendorScreen.R_HIGH_CONTINUOUS), mid(91.0, 97.0, 93.0))
        assertTrue(flagged(mid(96.0, 97.0, 101.0)))                                                          // in-band neighbours do not count
        assertTrue(flagged(mid(88.0, 97.0, 90.0)))                                                           // median 89: 8 bpm away
        // one out-of-band neighbour is not enough
        assertTrue(flagged(VendorScreen.screenHr(series(at(14), 5, 93.0, 97.0), ctx())[1]))
    }

    @Test
    fun highBandDuringWorkoutKept() {
        val s = series(at(18), 5, 130.0, 99.0, 135.0)
        val tags = VendorScreen.screenHr(s, ctx(workouts = listOf(at(17, 50)..at(18, 30))))
        assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.C, VendorScreen.R_HIGH_WORKOUT), tags[1])
        assertEquals(Grade.C, tags[0].grade)   // rule 8: inside a workout, grade C
        assertTrue(usable(tags[0]))
    }

    // ---- live support (rule 3)

    private val t10 = at(14, 10)
    private fun lowAt10(live: List<HrPoint>, t: Long = t10): ValueTag =
        VendorScreen.screenHr(listOf(HrPoint(t - 5, 60.0), HrPoint(t, 45.0), HrPoint(t + 5, 61.0)), ctx(live = live))[1]

    @Test
    fun liveSupport() {
        assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.C, VendorScreen.R_LOW_LIVE),
            lowAt10(listOf(HrPoint(t10 - 2, 44.0), HrPoint(t10, 46.0), HrPoint(t10 + 2, 47.0))))
        assertTrue(flagged(lowAt10(listOf(HrPoint(t10 - 1, 44.0), HrPoint(t10 + 1, 46.0)))), "2 live values: no support")
        assertTrue(flagged(lowAt10((-2..2).map { HrPoint(t10 + it, 45.0) })), "identical live values: no support")
        assertTrue(flagged(lowAt10(listOf(HrPoint(t10 - 4, 44.0), HrPoint(t10 + 4, 46.0), HrPoint(t10 + 5, 47.0), HrPoint(t10, 70.0)))),
            "outside the 3-minute window, or too far from the value")
        assertTrue(flagged(lowAt10(listOf(HrPoint(t10 - 1, 60.0), HrPoint(t10, 62.0), HrPoint(t10 + 1, 61.0)))), "more than 8 bpm away")
        // live values at minutes 30-34 of the hour are the SpO2 job's frozen value
        val t32 = at(14, 32)
        assertTrue(flagged(lowAt10(listOf(HrPoint(t32 - 2, 44.0), HrPoint(t32, 46.0), HrPoint(t32 + 2, 47.0)), t32)))
    }

    @Test
    fun liveValuesInTheLiveFallbackBandDoNotSupport() {
        val t = t10
        val s = listOf(HrPoint(t - 5, 62.0), HrPoint(t, 97.0), HrPoint(t + 5, 62.0))
        val inFallback = listOf(HrPoint(t - 1, 96.0), HrPoint(t, 97.0), HrPoint(t + 1, 98.0))
        assertTrue(flagged(VendorScreen.screenHr(s, ctx(live = inFallback))[1]))
        val real = listOf(HrPoint(t - 1, 96.0), HrPoint(t, 99.0), HrPoint(t + 1, 98.0))
        assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.C, VendorScreen.R_HIGH_LIVE), VendorScreen.screenHr(s, ctx(live = real))[1])
    }

    // ---- repeats (rules 4 and 7)

    @Test
    fun inBandRepeatFlaggedUnlessLiveSupport() {
        val start = at(23)
        val sleep = VendorScreen.sleepStateSpans(listOf(start..at(31)))
        val s = series(start + 120, 5, 50.0, 46.0, 46.0, 51.0)
        val tags = VendorScreen.screenHr(s, ctx(sleep = sleep))
        assertTrue(usable(tags[1]))
        assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, VendorScreen.R_REPEAT_IN_BAND), tags[2])
        val t = s[2].t
        val live = listOf(HrPoint(t - 1, 45.0), HrPoint(t, 46.0), HrPoint(t + 1, 47.0))
        assertEquals(VendorScreen.R_LOW_LIVE, VendorScreen.screenHr(s, ctx(sleep = sleep, live = live))[2].reason)
    }

    @Test
    fun outOfBandStaleRunAndExactPair() {
        val run = VendorScreen.screenHr(series(at(13), 5, 58.0, 60.0, 60.0, 60.0, 59.0), ctx())
        assertTrue(usable(run[1]))
        assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, VendorScreen.R_STALE), run[2])
        assertEquals(ValueTag(Provenance.LIKELY_SUBSTITUTED, Grade.X, VendorScreen.R_STALE), run[3])
        assertTrue(usable(run[4]))
        val pair = VendorScreen.screenHr(series(at(13), 5, 58.0, 60.0, 60.0, 59.0), ctx())
        assertTrue(pair.all { usable(it) && it.grade == Grade.B })
    }

    // ---- rule 8

    @Test
    fun ordinaryValuesGradeBStillGradeCMoving() {
        val s = series(at(9), 5, 62.0, 63.0, 64.0)
        assertTrue(VendorScreen.screenHr(s, ctx()).all { it == ValueTag(Provenance.RING_REPORTED, Grade.B, null) })
        val moving = VendorScreen.screenHr(s, ctx(steps = mapOf(at(9) / 60 to 21)))
        assertTrue(moving.all { usable(it) && it.grade == Grade.C })
        val still = VendorScreen.screenHr(s, ctx(steps = mapOf(at(9) / 60 to 20)))
        assertTrue(still.all { it.grade == Grade.B })
    }

    @Test
    fun neighbourWindowScalesWithInterval() {
        assertEquals(20L, VendorScreen.neighbourWindowMin(5))
        assertEquals(75L, VendorScreen.neighbourWindowMin(30))
        val s = series(at(14), 30, 91.0, 97.0, 93.0)
        assertEquals(VendorScreen.R_HIGH_CONTINUOUS, VendorScreen.screenHr(s, ctx(interval = 30))[1].reason)
        assertTrue(flagged(VendorScreen.screenHr(s, ctx(interval = 5))[1]), "with a 20 min window the 30 min neighbours are too far")
    }

    @Test
    fun idempotentAndEveryKeptInBandValueIsGradeCWithReason() {
        val rnd = Random(7)
        val start = at(22)
        val sleep = VendorScreen.sleepStateSpans(listOf(start..at(30)))
        val s = (0 until 400).map { HrPoint(start + it * 5L, (38 + rnd.nextInt(75)).toDouble()) }
        val live = (0 until 300).map { HrPoint(start + rnd.nextInt(2000).toLong(), (40 + rnd.nextInt(70)).toDouble()) }
        val c = ctx(live = live, sleep = sleep, workouts = listOf(at(26)..at(27)), steps = mapOf(at(23) / 60 to 400))
        val a = VendorScreen.screenHr(s, c)
        val b = VendorScreen.screenHr(s, c)
        assertEquals(a, b)
        assertEquals(s.size, a.size)
        var keptInBand = 0
        s.forEachIndexed { i, p ->
            val inBand = VendorScreen.inLow(p.bpm) || VendorScreen.inHigh(p.bpm)
            if (inBand && usable(a[i])) {
                keptInBand++
                assertEquals(Grade.C, a[i].grade, "kept in-band ${p.bpm} must be grade C")
                assertNotNull(a[i].reason)
            }
            if (!usable(a[i])) assertEquals(Grade.X, a[i].grade)
        }
        assertTrue(keptInBand > 0, "the random night should keep some in-band values")
    }

    @Test
    fun fallbackShare() {
        assertEquals(0.0, VendorScreen.fallbackShare(emptyList()))
        val tags = listOf(ScienceTags.initial("hr", 60.0), ScienceTags.initial("hr", 45.0), ScienceTags.initial("hr", 70.0),
            ScienceTags.initial("hrv", 40.0))
        assertEquals(0.5, VendorScreen.fallbackShare(tags))
    }
}
