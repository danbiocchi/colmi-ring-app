package dev.ringlab.core.science

import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Personal baseline. */
class BaselineTest {
    private val asOf = 10_000L
    private val floor = BaselineCalc.floorFor(Metrics.RHR)

    /** n nights ending the day before asOf, values from [value]. */
    private fun nights(n: Int, gapEvery: Int = 0, value: (Int) -> Double = { 50.0 + (it % 5) }): List<NightPoint> =
        (1..n).map { k -> NightPoint(asOf - k * (if (gapEvery > 0) gapEvery else 1).toLong(), value(k), false) }

    @Test
    fun stateThresholds() {
        val b13 = BaselineCalc.compute(nights(13), asOf, null, floor)
        assertEquals(BaselineState.NONE, b13.state)
        assertEquals(13, b13.n)
        assertNull(b13.median); assertNull(b13.robustSd); assertNull(b13.te)
        assertEquals(BaselineState.PROVISIONAL, BaselineCalc.compute(nights(14), asOf, null, floor).state)
        assertEquals(BaselineState.PROVISIONAL, BaselineCalc.compute(nights(27), asOf, null, floor).state)
        assertEquals(BaselineState.ESTABLISHED, BaselineCalc.compute(nights(28), asOf, null, floor).state)
        val b80 = BaselineCalc.compute(nights(80), asOf, null, floor)
        assertEquals(60, b80.n, "only the most recent 60 nights")
    }

    @Test
    fun medianAndRobustSd() {
        // values 50..54 repeating: median 52, MAD 1
        val b = BaselineCalc.compute(nights(20), asOf, null, floor)
        val values = nights(20).map { it.value }
        assertEquals(Stats.median(values), b.median)
        assertEquals(1.4826 * Stats.mad(values)!!, b.robustSd!!, 1e-12)
        assertFalse(b.madFloor)
    }

    @Test
    fun ownNightTaggedNightsEpochAndLookback() {
        val base = nights(14)
        // tonight's own value is never in its own baseline
        val withTonight = base + NightPoint(asOf, 200.0, false)
        assertEquals(BaselineCalc.compute(base, asOf, null, floor), BaselineCalc.compute(withTonight, asOf, null, floor))
        // an excluded night does not count
        val oneExcluded = base.mapIndexed { i, p -> if (i == 0) p.copy(excluded = true) else p }
        assertEquals(BaselineState.NONE, BaselineCalc.compute(oneExcluded, asOf, null, floor).state)
        // epoch cut: nights before the epoch start are ignored
        val b = BaselineCalc.compute(nights(30), asOf, asOf - 14, floor)
        assertEquals(14, b.n)
        assertEquals(BaselineState.NONE, BaselineCalc.compute(nights(30), asOf, asOf - 13, floor).state)
        // lookback: nights older than 90 days are ignored
        val sparse = nights(20, gapEvery = 6)   // days asOf-6 .. asOf-120
        assertEquals(15, BaselineCalc.compute(sparse, asOf, null, floor).n)
    }

    @Test
    fun madZeroFallsBackToLongRunThenFloor() {
        // recent 20 nights all 50 (MAD 0); older nights in the epoch vary
        val recent = (1..20).map { NightPoint(asOf - it, 50.0, false) }
        val old = (100..119).map { NightPoint(asOf - it, if (it % 2 == 0) 48.0 else 56.0, false) }   // outside the 90-day lookback
        val b = BaselineCalc.compute(recent + old, asOf, null, floor)
        assertTrue(b.madFloor)
        val longRun = Stats.robustSd((recent + old).map { it.value })!!
        assertTrue(longRun > 0)
        assertEquals(longRun, b.robustSd)
        val flat = BaselineCalc.compute(recent, asOf, null, floor)
        assertTrue(flat.madFloor)
        assertEquals(floor, flat.robustSd)
        assertEquals(50.0, flat.median)
    }

    @Test
    fun typicalErrorFromConsecutivePairsOrFallback() {
        // 14 consecutive nights: 13 pairs, alternating 50/54 -> differences +-4
        val alt = (1..14).map { NightPoint(asOf - it, if (it % 2 == 0) 50.0 else 54.0, false) }
        val b = BaselineCalc.compute(alt, asOf, null, floor)
        val diffs = alt.sortedBy { it.day }.zipWithNext { a, c -> c.value - a.value }
        assertEquals(Stats.sd(diffs)!! / sqrt(2.0), b.te!!, 1e-12)
        // every other day: no consecutive pairs -> TE = robust SD
        val sparse = (1..14).map { NightPoint(asOf - 2L * it, if (it % 2 == 0) 50.0 else 54.0, false) }
        val s = BaselineCalc.compute(sparse, asOf, null, floor)
        assertEquals(s.robustSd, s.te)
        // 9 pairs only: fallback
        val few = (1..10).map { NightPoint(asOf - it, 50.0 + it, false) } + (1..6).map { NightPoint(asOf - 20L - 2 * it, 52.0, false) }
        val f = BaselineCalc.compute(few, asOf, null, floor)
        assertEquals(f.robustSd, f.te)
    }

    @Test
    fun zAndFloors() {
        val b = Baseline(BaselineState.PROVISIONAL, 20, 52.0, 2.0, false, 2.0)
        assertEquals(1.5, BaselineCalc.z(55.0, b))
        assertNull(BaselineCalc.z(55.0, Baseline(BaselineState.NONE, 3, null, null, false, null)))
        assertEquals(1.0, BaselineCalc.floorFor(Metrics.RHR))
        assertEquals(0.05, BaselineCalc.floorFor(Metrics.LN_RMSSD))
        assertEquals(0.1, BaselineCalc.floorFor(Metrics.TEMP))
        assertEquals(0.3, BaselineCalc.floorFor(Metrics.BREATHING))
        for (m in Metrics.SLEEP) assertEquals(15.0, BaselineCalc.floorFor(m))
        assertEquals(250.0, BaselineCalc.floorFor(Metrics.STEPS))
        for (m in Metrics.BASELINED) assertTrue(BaselineCalc.floorFor(m) > 0.0, m)
    }
}
