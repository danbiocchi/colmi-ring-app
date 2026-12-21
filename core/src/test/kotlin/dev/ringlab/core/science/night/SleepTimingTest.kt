package dev.ringlab.core.science.night

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sleep timing. */
class SleepTimingTest {
    private fun night(day: Long, onsetH: Int, onsetM: Int = 0, wakeH: Int, wakeM: Int = 0): NightSpan {
        val onset = if (onsetH >= 18) at(day - 1, onsetH, onsetM) else at(day, onsetH, onsetM)
        return NightSpan(day, onset, at(day, wakeH, wakeM))
    }
    private fun week(start: Long = D) = (0 until 7).map { night(start + it, 23, wakeH = 7) }

    @Test
    fun identicalNightsGive100() {
        val s = assertNotNull(SleepTiming.sri(week(), emptyList()))
        assertEquals(100.0, s.value, 1e-9)
        // the evening of the last day belongs to a night beyond the list: 72 epochs missing
        assertEquals((1728.0 - 72) / 1728, s.validShare, 1e-9)
    }

    @Test
    fun shiftedNightsGiveLess() {
        val nights = (0 until 7).map { i -> if (i % 2 == 0) night(D + i, 23, wakeH = 7) else night(D + i, 0, wakeH = 8) }
        val s = assertNotNull(SleepTiming.sri(nights, emptyList()))
        // 24 mismatching epochs per pair (23-24 and 07-08), 12 in the last pair (its evening is missing)
        val valid = 1728 - 72
        val mismatches = 5 * 24 + 12
        assertEquals(-100.0 + 200.0 * (valid - mismatches) / valid, s.value, 1e-9)
        assertTrue(s.value < 100.0)
    }

    @Test
    fun aMissingDayGivesNull() {
        val nights: List<NightSpan?> = week().mapIndexed { i, n -> if (i == 3) null else n }
        assertNull(SleepTiming.sri(nights, emptyList()))
        assertNull(SleepTiming.sri(week().take(6), emptyList()))
        assertNull(SleepTiming.sri(List(7) { null }, emptyList()))
        // the first and the last night count too (a null first night gave 100)
        assertNull(SleepTiming.sri(week().mapIndexed { i, n -> if (i == 0) null else n }, emptyList()))
        assertNull(SleepTiming.sri(week().mapIndexed { i, n -> if (i == 6) null else n }, emptyList()))
    }

    @Test
    fun gapEpochsAreSkippedNotCountedAsAwake() {
        // a 3 h daytime gap on one day: those epochs are missing, not awake, so identical nights still give 100
        val gap = Gap(at(D + 3, 12), at(D + 3, 15), Gap.NO_READINGS)
        val s = assertNotNull(SleepTiming.sri(week(), listOf(gap)))
        assertEquals(100.0, s.value, 1e-9)
        assertEquals((1728.0 - 72 - 2 * 36) / 1728, s.validShare, 1e-9)
        // a gap at night is not counted as wake either
        val nightGap = Gap(at(D + 3, 2), at(D + 3, 5), Gap.CHARGING)
        assertEquals(100.0, assertNotNull(SleepTiming.sri(week(), listOf(nightGap))).value, 1e-9)
    }

    @Test
    fun underEightyPercentValidPairsIsNull() {
        val wholeDay = Gap(at(D + 2, 0), at(D + 3, 0), Gap.NO_READINGS)
        assertNull(SleepTiming.sri(week(), listOf(wholeDay)))
        // 18 h gap on one day: 2 x 216 + 72 missing = 1224 / 1728 = 70.8% -> null
        val longGap = Gap(at(D + 2, 0), at(D + 2, 18), Gap.NO_READINGS)
        assertNull(SleepTiming.sri(week(), listOf(longGap)))
        // 12 h gap: 2 x 144 + 72 missing -> 79.2% -> null; 11 h: 80.6% -> present
        assertNull(SleepTiming.sri(week(), listOf(Gap(at(D + 2, 0), at(D + 2, 12), Gap.NO_READINGS))))
        assertNotNull(SleepTiming.sri(week(), listOf(Gap(at(D + 2, 0), at(D + 2, 11), Gap.NO_READINGS))))
    }

    @Test
    fun midSleep() {
        assertEquals(180.0, SleepTiming.midSleepMinutes(night(D, 23, wakeH = 7)), 1e-9)
        assertEquals(120.0, SleepTiming.midSleepMinutes(night(D, 22, wakeH = 6)), 1e-9)
        assertEquals(-30.0, SleepTiming.midSleepMinutes(night(D, 20, wakeH = 3)), 1e-9)
        assertEquals(195.0, SleepTiming.midSleepMinutes(night(D, 23, 30, wakeH = 7)), 1e-9)
    }

    @Test
    fun meanMidSleepNeeds14Nights() {
        val n13 = (0 until 13).map { night(D + it, 23, wakeH = 7) }
        assertNull(SleepTiming.meanMidSleep(n13))
        val n14 = n13 + night(D + 13, 0, wakeH = 8)
        assertEquals((13 * 180.0 + 240.0) / 14, assertNotNull(SleepTiming.meanMidSleep(n14)), 1e-9)
    }

    @Test
    fun isoWeekday() {
        assertEquals(4, SleepTiming.isoWeekday(0))       // 1970-01-01, Thursday
        assertEquals(5, SleepTiming.isoWeekday(D))       // 2024-10-04, Friday
        assertEquals(1, SleepTiming.isoWeekday(D + 3))
        assertEquals(3, SleepTiming.isoWeekday(-1))
    }

    @Test
    fun socialJetlagThresholds() {
        val monday = D + 3
        fun nights(count: Int) = (0 until count).map { i ->
            val day = monday + i
            if (SleepTiming.isoWeekday(day) in SleepTiming.DEFAULT_FREE_DAYS) night(day, 1, wakeH = 9) else night(day, 23, wakeH = 7)
        }
        assertEquals(120.0, assertNotNull(SleepTiming.socialJetlag(nights(14), SleepTiming.DEFAULT_FREE_DAYS)), 1e-9)
        assertNull(SleepTiming.socialJetlag(nights(13), SleepTiming.DEFAULT_FREE_DAYS))
        // fewer than 2 free nights
        assertNull(SleepTiming.socialJetlag(nights(14), emptySet()))
        // fewer than 5 work nights
        assertNull(SleepTiming.socialJetlag(nights(14), setOf(1, 2, 3, 4, 5, 6)))
        // exactly 2 free nights (Sundays) is enough
        assertNotNull(SleepTiming.socialJetlag(nights(14), setOf(7)))
    }
}
