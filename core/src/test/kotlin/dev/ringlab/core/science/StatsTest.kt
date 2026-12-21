package dev.ringlab.core.science

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StatsTest {
    private val e = 1e-9

    @Test
    fun medianAndPercentile() {
        assertNull(Stats.median(emptyList()))
        assertEquals(3.0, Stats.median(listOf(5.0, 1.0, 3.0)))
        assertEquals(2.5, Stats.median(listOf(4.0, 1.0, 2.0, 3.0)))
        val x = listOf(10.0, 20.0, 30.0, 40.0, 50.0)
        assertEquals(10.0, Stats.percentile(x, 0.0))
        assertEquals(50.0, Stats.percentile(x, 1.0))
        assertEquals(14.0, Stats.percentile(x, 0.1)!!, e)   // position 0.4
        assertEquals(46.0, Stats.percentile(x, 0.9)!!, e)
        assertEquals(7.0, Stats.percentile(listOf(7.0), 0.37))
    }

    @Test
    fun madAndRobustSd() {
        val x = listOf(1.0, 2.0, 3.0, 4.0, 100.0)
        assertEquals(1.0, Stats.mad(x))
        assertEquals(1.4826, Stats.robustSd(x)!!, e)
        assertEquals(0.0, Stats.mad(listOf(5.0, 5.0, 5.0, 9.0)))
        assertNull(Stats.robustSd(emptyList()))
    }

    @Test
    fun meanSdTrimmed() {
        assertNull(Stats.mean(emptyList()))
        assertEquals(2.0, Stats.mean(listOf(1.0, 2.0, 3.0)))
        assertNull(Stats.sd(listOf(1.0)))
        assertEquals(1.0, Stats.sd(listOf(1.0, 2.0, 3.0))!!, e)
        // 10 values, 20%: drop 2 at each end
        val x = listOf(100.0, 1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, -50.0)
        assertEquals((2.0 + 3 + 4 + 5 + 6 + 7) / 6, Stats.trimmedMean(x, 0.2)!!, e)
        assertEquals(2.0, Stats.trimmedMean(listOf(1.0, 2.0, 3.0), 0.2))   // floor(0.6) = 0 dropped
        assertNull(Stats.trimmedMean(emptyList(), 0.2))
    }
}
