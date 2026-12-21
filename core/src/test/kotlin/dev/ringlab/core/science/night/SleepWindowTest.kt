package dev.ringlab.core.science.night

import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.HrPoint
import dev.ringlab.core.science.LocalMin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** App sleep window. Night D = wake date; evening hours are on D - 1. */
class SleepWindowTest {
    private val prev = D - 1

    /** Hour index for a clock hour of the night: 18..23 on D - 1, 0..13 on D. */
    private fun nh(clock: Int): Long = if (clock >= 18) hourOf(prev, clock) else hourOf(D, clock)
    private fun nt(clock: Int, m: Int = 0): LocalMin = nh(clock) * 60 + m
    /** Clock hours from [from] up to (not including) [to], across midnight. */
    private fun clock(from: Int, to: Int): List<Int> {
        val out = ArrayList<Int>(); var h = from
        while (h != to) { out += h; h = (h + 1) % 24 }
        return out
    }

    private fun hr(from: LocalMin, to: LocalMin, bpm: (Int) -> Double): List<HrPoint> =
        every(from, to, 5).mapIndexed { i, t -> HrPoint(t, bpm(i)) }

    /** States: listed STILL hours, overrides, every other span hour MOVING with 500 steps. */
    private fun input(
        still: List<Int>,
        hr: List<HrPoint>,
        daytime: Double? = 70.0,
        vendor: List<VendorNight> = emptyList(),
        override: Map<Int, Pair<HourState, Int?>> = emptyMap(),
        gaps: List<Gap> = emptyList(),
    ): SleepWindowInput {
        val states = HashMap<Long, HourState>()
        val steps = HashMap<Long, Int>()
        for (h in SleepWindowFinder.spanHours(D)) { states[h] = HourState.MOVING; steps[h] = 500 }
        for (c in still) { states[nh(c)] = HourState.STILL; steps[nh(c)] = 0 }
        for ((c, p) in override) {
            states[nh(c)] = p.first
            if (p.second == null) steps.remove(nh(c)) else steps[nh(c)] = p.second!!
        }
        return SleepWindowInput(D, states, steps, hr, daytime, vendor, gaps)
    }

    private val steadyNight = hr(nt(18), nt(14)) { 55.0 }

    @Test
    fun simpleNight() {
        val w = assertNotNull(SleepWindowFinder.find(input(clock(23, 7), steadyNight)))
        assertEquals(nt(23), w.onset)
        assertEquals(nt(7), w.wake)
        assertEquals(60, w.onsetUncMin); assertEquals(60, w.wakeUncMin)
        assertEquals(480, w.tibMin); assertEquals(0, w.gapMin)
        assertEquals("app", w.source)
        assertTrue(w.hrConfirmed); assertFalse(w.edgeDisagrees)
        assertEquals(Grade.B, w.grade)
        assertEquals(Grade.C, w.asleepGrade)
        assertEquals(nt(23), w.stillStart); assertEquals(nt(7), w.stillEnd)
        assertNull(w.vendorStart)
        assertEquals("ring_reported_unverified", w.provenance.key)
        // hour-bin night by hand: covered 480, awake 0, u = 60, margin max(45, round(57.6)) = 58
        assertEquals(480 + 60, w.asleepHighMin)
        assertEquals(480 - 58 - 60, w.asleepLowMin)
    }

    @Test
    fun mergesOverOneLowStepHour() {
        val w = assertNotNull(SleepWindowFinder.find(input(clock(23, 2) + clock(3, 7), steadyNight,
            override = mapOf(2 to (HourState.MOVING to 100)))))
        assertEquals(nt(23), w.onset); assertEquals(nt(7), w.wake)
        // 151 steps: no merge, the longer part (03-07) wins
        val w2 = assertNotNull(SleepWindowFinder.find(input(clock(23, 2) + clock(3, 7), steadyNight,
            override = mapOf(2 to (HourState.MOVING to 151)))))
        assertEquals(nt(3), w2.onset); assertEquals(nt(7), w2.wake)
    }

    @Test
    fun noMergeOverAnUnknownHourWithoutVendorCover() {
        val w = assertNotNull(SleepWindowFinder.find(input(clock(23, 2) + clock(3, 7), steadyNight,
            override = mapOf(2 to (HourState.UNKNOWN to null)))))
        assertEquals(nt(3), w.onset)
        // with a vendor session over the whole unknown hour the parts merge
        val v = VendorNight(nt(23), nt(7), 0)
        val w2 = assertNotNull(SleepWindowFinder.find(input(clock(23, 2) + clock(3, 7), steadyNight, vendor = listOf(v),
            override = mapOf(2 to (HourState.UNKNOWN to null)))))
        assertEquals(nt(23), w2.onset); assertEquals(nt(7), w2.wake)
        assertEquals("app+vendor_hint", w2.source)
        assertEquals(30, w2.onsetUncMin)
    }

    @Test
    fun blockUnderThreeHoursIsDropped() {
        assertNull(SleepWindowFinder.find(input(clock(1, 3), steadyNight)))
        assertNotNull(SleepWindowFinder.find(input(clock(1, 4), steadyNight)))
    }

    @Test
    fun hrNotBelowDaytimeMedianDropsTheBlock() {
        // HR only in the middle hours (edge hours have no usable HR, so no trimming); median 72 >= daytime 70
        val mid = hr(nt(1), nt(4)) { 72.0 }
        assertNull(SleepWindowFinder.find(input(clock(23, 6), mid)))
        // 68: below the daytime median but not by the margin -> kept, not confirmed, grade C
        val w = assertNotNull(SleepWindowFinder.find(input(clock(23, 6), hr(nt(1), nt(4)) { 68.0 })))
        assertFalse(w.hrConfirmed); assertEquals(Grade.C, w.grade)
        // unknown daytime median -> kept, not confirmed
        val w2 = assertNotNull(SleepWindowFinder.find(input(clock(23, 7), steadyNight, daytime = null)))
        assertFalse(w2.hrConfirmed); assertEquals(Grade.C, w2.grade)
        // no usable HR at all -> kept, not confirmed
        val w3 = assertNotNull(SleepWindowFinder.find(input(clock(23, 7), emptyList())))
        assertFalse(w3.hrConfirmed); assertEquals(Grade.C, w3.grade)
    }

    @Test
    fun vendorHintWithinSixtyMinutesIsPlusMinusThirty() {
        val v = VendorNight(nt(23, 40), nt(6, 30), 20)
        val w = assertNotNull(SleepWindowFinder.find(input(clock(23, 7), steadyNight, vendor = listOf(v))))
        assertEquals(nt(23, 40), w.onset); assertEquals(nt(6, 30), w.wake)
        assertEquals(30, w.onsetUncMin); assertEquals(30, w.wakeUncMin)
        assertEquals("app+vendor_hint", w.source)
        assertFalse(w.edgeDisagrees)
        assertEquals(Grade.B, w.grade)
        assertEquals(nt(23, 40), w.vendorStart); assertEquals(nt(6, 30), w.vendorEnd)
        // hinted night by hand: tib 410, covered 410, awake 20, u = 30, margin max(45, round(49.2)) = 49
        assertEquals(410, w.tibMin)
        assertEquals(410 - 20 + 30, w.asleepHighMin)
        assertEquals(410 - 20 - 49 - 30, w.asleepLowMin)
    }

    @Test
    fun vendorOnlyFallbackIsPlusMinusFortyFive() {
        val v = VendorNight(nt(23), nt(6), 30)
        val w = assertNotNull(SleepWindowFinder.find(input(emptyList(), steadyNight, vendor = listOf(v))))
        assertEquals("vendor_only", w.source)
        assertEquals(nt(23), w.onset); assertEquals(nt(6), w.wake)
        assertEquals(45, w.onsetUncMin); assertEquals(45, w.wakeUncMin)
        assertFalse(w.hrConfirmed)
        assertEquals(Grade.C, w.grade)
        assertNull(w.stillStart); assertNull(w.stillEnd)
        // a vendor session under 180 minutes is not enough
        assertNull(SleepWindowFinder.find(input(emptyList(), steadyNight, vendor = listOf(VendorNight(nt(1), nt(3, 59), 0)))))
    }

    @Test
    fun noDataIsNull() {
        assertNull(SleepWindowFinder.find(input(emptyList(), emptyList())))
        assertNull(SleepWindowFinder.find(SleepWindowInput(D, emptyMap(), emptyMap(), emptyList(), null, emptyList(), emptyList())))
    }

    @Test
    fun sofaEveningIsTrimmed() {
        // still 21:00-07:00; HR 68-72 from 21:00 to 00:00, 52-56 after; daytime median 70
        val evening = hr(nt(18), nt(0)) { i -> 68.0 + (i % 5) }
        val night = hr(nt(0), nt(14)) { i -> 52.0 + (i % 5) }
        val w = assertNotNull(SleepWindowFinder.find(input(clock(21, 7), evening + night)))
        assertEquals(nt(0), w.onset)
        assertEquals(nt(7), w.wake)
        assertEquals(nt(0), w.stillStart)
        assertTrue(w.hrConfirmed)
        assertEquals(Grade.B, w.grade)
    }

    @Test
    fun edgeTrimAlsoUsesTheCentralMedianWithoutDaytime() {
        // no daytime median: the first hours at 68-72 are more than 8 above the central ~54 and are trimmed
        val evening = hr(nt(18), nt(0)) { i -> 68.0 + (i % 5) }
        val night = hr(nt(0), nt(14)) { i -> 52.0 + (i % 5) }
        val w = assertNotNull(SleepWindowFinder.find(input(clock(21, 7), evening + night, daytime = null)))
        assertEquals(nt(0), w.onset)
    }

    @Test
    fun edgesDisagree() {
        val v = VendorNight(nt(0, 55), nt(7), 0)
        val w = assertNotNull(SleepWindowFinder.find(input(clock(21, 7), steadyNight, vendor = listOf(v))))
        assertEquals(nt(21), w.onset)
        assertEquals(235, w.onsetUncMin)
        assertTrue(w.edgeDisagrees)
        assertEquals(Grade.C, w.grade)
        assertEquals(nt(21), w.stillStart)
        assertEquals(nt(0, 55), w.vendorStart)
        // the wake edge agrees and uses the hint
        assertEquals(nt(7), w.wake); assertEquals(30, w.wakeUncMin)
    }

    @Test
    fun disagreementUncertaintyIsCappedAt240() {
        val v = VendorNight(nt(2), nt(7), 0)
        val w = assertNotNull(SleepWindowFinder.find(input(clock(19, 7), steadyNight, vendor = listOf(v))))
        assertEquals(nt(19), w.onset)
        assertEquals(240, w.onsetUncMin)
    }

    @Test
    fun gapInsideTheWindow() {
        // hour states given directly (the finder's unit); a 90-minute gap 02:10-03:40
        val gap = Gap(nt(2, 10), nt(3, 40), Gap.NO_READINGS)
        val w = assertNotNull(SleepWindowFinder.find(input(clock(23, 7), steadyNight, gaps = listOf(gap))))
        assertEquals(90, w.gapMin)
        assertEquals(390, w.coveredMin)
        assertEquals(Grade.C, w.grade)                                  // over 60 gap minutes
        // covered 390, u = 60, margin max(45, round(46.8)) = 47
        assertEquals(390 + 60, w.asleepHighMin)
        assertEquals(390 - 47 - 60, w.asleepLowMin)
        // exactly 60 gap minutes still allows grade B
        val w60 = assertNotNull(SleepWindowFinder.find(input(clock(23, 7), steadyNight,
            gaps = listOf(Gap(nt(2, 10), nt(3, 10), Gap.NO_READINGS)))))
        assertEquals(Grade.B, w60.grade)
        // a gap over half the window: no asleep range
        val big = Gap(nt(0), nt(5), Gap.CHARGING)
        val w2 = assertNotNull(SleepWindowFinder.find(input(clock(23, 7), steadyNight, gaps = listOf(big))))
        assertEquals(300, w2.gapMin)
        assertNull(w2.asleepHighMin); assertNull(w2.asleepLowMin)
    }

    @Test
    fun vendorOnlyNightWithAGap() {
        val v = VendorNight(nt(23), nt(7), 0)
        val gap = Gap(nt(2, 10), nt(3, 40), Gap.NO_READINGS)
        val w = assertNotNull(SleepWindowFinder.find(input(emptyList(), steadyNight, vendor = listOf(v), gaps = listOf(gap))))
        assertEquals(90, w.gapMin)
        assertEquals(390 + 45, w.asleepHighMin)
        assertEquals(390 - 47 - 45, w.asleepLowMin)
    }

    @Test
    fun asleepRangeIsTwoSided() {
        val (high, low) = SleepWindowFinder.asleepRange(tib = 600, gapMin = 100, onsetUnc = 30, wakeUnc = 60, awakeMin = 40)
        // covered 500, base 460, u = 45, margin max(45, 60) = 60
        assertEquals(505, high)
        assertEquals(355, low)
        val (h2, l2) = SleepWindowFinder.asleepRange(tib = 200, gapMin = 0, onsetUnc = 60, wakeUnc = 60, awakeMin = 0)
        assertEquals(260, h2)
        assertEquals(95, l2)                                             // margin floor 45
        assertEquals(null to null, SleepWindowFinder.asleepRange(tib = 200, gapMin = 101, onsetUnc = 60, wakeUnc = 60, awakeMin = 0))
        assertEquals(0, SleepWindowFinder.asleepRange(tib = 100, gapMin = 0, onsetUnc = 60, wakeUnc = 60, awakeMin = 0).second)
    }

    @Test
    fun vendorAwakeIsProRatedToTheWindow() {
        assertEquals(20, SleepWindowFinder.vendorAwakeInside(VendorNight(0, 400, 40), 200, 600))
        assertEquals(40, SleepWindowFinder.vendorAwakeInside(VendorNight(0, 400, 40), 0, 400))
        assertEquals(0, SleepWindowFinder.vendorAwakeInside(null, 0, 400))
    }

    @Test
    fun tieBreaksPreferVendorOverlapThenTheLaterBlock() {
        val blocks = clock(19, 22) + clock(3, 6)
        val w = assertNotNull(SleepWindowFinder.find(input(blocks, steadyNight)))
        assertEquals(nt(3), w.stillStart)
        val v = VendorNight(nt(19), nt(22), 0)
        val w2 = assertNotNull(SleepWindowFinder.find(input(blocks, steadyNight, vendor = listOf(v))))
        assertEquals(nt(19), w2.stillStart)
    }

    @Test
    fun movingHoursOutsideTheSpanAreIgnored() {
        // a still run touching 14:00 of D is cut at the span end
        val w = assertNotNull(SleepWindowFinder.find(input(clock(9, 14), steadyNight)))
        assertEquals(nt(14), w.wake)
        assertEquals(SleepWindowFinder.spanEnd(D), w.wake)
    }

    // ---- a raised night is not censored when the vendor record supports the still block

    @Test
    fun raisedNightWithVendorSupportIsKeptAndGradeB() {
        // realistic day-night difference: daytime 62; this night sits at 60-61 (+6 on a usual 54-55)
        val raised = hr(nt(18), nt(14)) { i -> 60.0 + (i % 2) }
        val v = VendorNight(nt(23, 10), nt(6, 50), 20)
        assertNull(SleepWindowFinder.find(input(clock(23, 7), raised, daytime = 62.0)))   // no vendor record: no low-HR evidence
        val w = assertNotNull(SleepWindowFinder.find(input(clock(23, 7), raised, daytime = 62.0, vendor = listOf(v))))
        assertEquals(nt(23, 10), w.onset); assertEquals(nt(6, 50), w.wake)
        assertFalse(w.hrConfirmed)
        assertEquals(Grade.B, w.grade)
        // and resting heart rate over it stays flag-eligible
        val states = SleepWindowFinder.spanHours(D).associateWith { HourState.STILL }
        val nhr = NightlyHrCalc.compute(w, raised, states, 5)
        assertTrue(nhr.flagEligible)
        assertEquals(Grade.B, nhr.grade)
    }

    @Test
    fun raisedFirstHoursUnderAVendorSessionAreNotTrimmed() {
        // first 3 hours at 61, the rest at 55, daytime 62: the window keeps 23:00 and RHR sees the whole night
        val night = hr(nt(18), nt(2)) { 61.0 } + hr(nt(2), nt(14)) { 55.0 }
        val v = VendorNight(nt(23), nt(7), 0)
        val w = assertNotNull(SleepWindowFinder.find(input(clock(23, 7), night, daytime = 62.0, vendor = listOf(v))))
        assertEquals(nt(23), w.onset)
        // without the vendor record the old trim applies
        val w2 = assertNotNull(SleepWindowFinder.find(input(clock(23, 7), night, daytime = 62.0)))
        assertEquals(nt(2), w2.onset)
    }

    @Test
    fun asleepHighEndPassesTheCoveredTimeByAtMostOneBin() {
        // a 600-minute window whose onset disagrees by 235 min: u = 132.5, but the high end is capped at covered + 60
        val (high, _) = SleepWindowFinder.asleepRange(tib = 600, gapMin = 0, onsetUnc = 235, wakeUnc = 30, awakeMin = 0)
        assertEquals(660, high)
    }

    // ---- a stored night shaped like a real one (ring stores no row for zero-step hours)

    @Test
    fun anAwakeHourAfterTheRingsRecordIsNotPartOfTheNight() {
        // local hours 00-08 are all still (no step rows), the ring's record is 00:35-07:20, and the 08:00 hour holds
        // made-up readings of someone awake (96, 61, 108, 73, 59, 91, 84, 66, 112, 78, 63, 99)
        val awake = listOf(96.0, 61.0, 108.0, 73.0, 59.0, 91.0, 84.0, 66.0, 112.0, 78.0, 63.0, 99.0)
        val night = hr(nt(18), nt(0)) { i -> 70.0 + (i % 5) } +
            hr(nt(0), nt(8)) { i -> 52.0 + (i % 5) } +
            awake.mapIndexed { i, v -> HrPoint(nt(8, 5 * i), v) } +
            hr(nt(9), nt(14)) { i -> 75.0 + (i % 5) }
        val v = VendorNight(nt(0, 35), nt(7, 20), 10)
        val w = assertNotNull(SleepWindowFinder.find(input(clock(0, 9), night, daytime = 70.0, vendor = listOf(v))))
        assertTrue(kotlin.math.abs(w.onset - nt(0, 35)) <= 30, "onset near 00:35, got ${w.onset - nt(0)}")
        assertTrue(w.wake <= nt(8), "wake no later than 08:00, got ${w.wake - nt(0)} min after midnight")
        assertTrue((w.asleepLowMin ?: 0) <= 402, "the ring's 6 h 42 asleep lies inside the stated range (low ${w.asleepLowMin})")
    }
}
