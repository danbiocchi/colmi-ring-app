package dev.ringlab.core.science

import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChangeTest {
    private val asOf = 10_000L

    private fun base(n: Int, median: Double = 52.0, sd: Double = 2.0, te: Double = 2.0): Baseline {
        val state = when {
            n < 14 -> BaselineState.NONE
            n < 28 -> BaselineState.PROVISIONAL
            else -> BaselineState.ESTABLISHED
        }
        return if (state == BaselineState.NONE) Baseline(state, n, null, null, false, null) else Baseline(state, n, median, sd, false, te)
    }

    private fun week(vararg v: Double): List<NightPoint> = v.mapIndexed { i, x -> NightPoint(asOf - (v.size - 1 - i), x, false) }
    private fun flat(value: Double, nights: Int = 7) = week(*DoubleArray(nights) { value })
    private fun se(te: Double, nights: Int, n: Int) = te * sqrt(1.0 / nights + 1.57 / n)

    private fun c(metric: String, recent: List<NightPoint>, b: Baseline, loa: Double? = null, unc: Double? = null) =
        ChangeCalc.compute(metric, recent, asOf, b, loa, unc)

    @Test
    fun tierBoundaries() {
        assertEquals(ChangeTier.NONE, ChangeCalc.tierFor(0.999))
        assertEquals(ChangeTier.POSSIBLE, ChangeCalc.tierFor(1.0))
        assertEquals(ChangeTier.POSSIBLE, ChangeCalc.tierFor(1.499))
        assertEquals(ChangeTier.LIKELY, ChangeCalc.tierFor(1.5))
        assertEquals(ChangeTier.LIKELY, ChangeCalc.tierFor(2.769))
        assertEquals(ChangeTier.VERY_LIKELY, ChangeCalc.tierFor(2.77))
        val b = base(60, te = 10.0)
        val s = se(10.0, 7, 60)   // about 4.1 bpm, so every delta below is above the 1 bpm floor
        for ((k, tier) in listOf(0.9 to ChangeTier.NONE, 1.2 to ChangeTier.POSSIBLE, 2.0 to ChangeTier.LIKELY, 3.0 to ChangeTier.VERY_LIKELY)) {
            val r = c(Metrics.RHR, flat(52.0 + k * s), b)
            assertEquals(tier, r.tier, "k=$k")
            assertEquals(k, r.ratio!!, 1e-9)
        }
    }

    @Test
    fun seIncludesTheBaselineMedianUncertainty() {
        val delta = 1.4
        val with60 = c(Metrics.RHR, flat(52.0 + delta), base(60))
        val with14 = c(Metrics.RHR, flat(52.0 + delta), base(14))
        assertEquals(ChangeTier.LIKELY, with60.tier)
        assertEquals(ChangeTier.POSSIBLE, with14.tier)
        assertEquals(delta / se(2.0, 7, 60), with60.ratio!!, 1e-9)
        assertEquals(delta / se(2.0, 7, 14), with14.ratio!!, 1e-9)
        assertEquals(Direction.ABOVE, with60.direction)
        assertTrue(with60.messageOk)
        assertNull(with60.blockedBy)
    }

    @Test
    fun fewerThanThreeNights() {
        val r = c(Metrics.RHR, week(60.0, 61.0), base(60))
        assertEquals(ChangeTier.NONE, r.tier)
        assertNull(r.mean7)
        assertEquals(2, r.nights)
        // nights older than 6 days do not count
        val old = listOf(NightPoint(asOf - 7, 60.0, false), NightPoint(asOf - 8, 60.0, false), NightPoint(asOf, 60.0, false))
        assertEquals(1, c(Metrics.RHR, old, base(60)).nights)
        val three = c(Metrics.RHR, week(60.0, 60.0, 60.0), base(60))
        assertEquals(3, three.nights)
        assertEquals(60.0, three.mean7)
    }

    @Test
    fun errorFloorWithoutValidation() {
        val r = c(Metrics.RHR, flat(52.9), base(60, te = 0.1))
        assertEquals(ChangeTier.NONE, r.tier)
        assertEquals(ChangeCalc.BLOCKED_FLOOR, r.blockedBy)
        assertEquals(Direction.SAME, r.direction)
        assertFalse(r.messageOk)
        assertEquals(ChangeTier.VERY_LIKELY, c(Metrics.RHR, flat(53.0), base(60, te = 0.1)).tier)
    }

    @Test
    fun loaCap() {
        val b = base(60, te = 0.5)
        val cap = 6.0 / sqrt(7.0)   // 2.27
        assertEquals(ChangeTier.NONE, c(Metrics.RHR, flat(52.0 + 2.0), b, loa = 6.0).tier)
        assertEquals(ChangeTier.NONE, c(Metrics.RHR, flat(52.0 + cap - 1e-6), b, loa = 6.0).tier)
        assertEquals(ChangeTier.VERY_LIKELY, c(Metrics.RHR, flat(52.0 + cap + 1e-6), b, loa = 6.0).tier)
        assertEquals(ChangeTier.VERY_LIKELY, c(Metrics.RHR, flat(52.0 + 2.0), b).tier)
    }

    @Test
    fun sleepRule() {
        val m = Metrics.SLEEP_TIB
        val r25 = c(m, flat(445.0), base(60, median = 420.0, sd = 10.0, te = 10.0), unc = 20.0)
        assertEquals(ChangeTier.POSSIBLE, r25.tier)
        assertEquals(ChangeCalc.BLOCKED_SLEEP, r25.blockedBy)
        val r35under = c(m, flat(455.0), base(60, median = 420.0, sd = 20.0, te = 10.0), unc = 20.0)
        assertEquals(ChangeTier.POSSIBLE, r35under.tier)
        val r35over = c(m, flat(455.0), base(60, median = 420.0, sd = 15.0, te = 10.0), unc = 30.0)
        assertEquals(ChangeTier.VERY_LIKELY, r35over.tier)
        assertNull(r35over.blockedBy)
        assertTrue(r35over.messageOk)
        // the edge uncertainty raises the bar above 30 minutes
        val r35unc = c(m, flat(455.0), base(60, median = 420.0, sd = 15.0, te = 10.0), unc = 40.0)
        assertEquals(ChangeTier.POSSIBLE, r35unc.tier)
        // the same 25 min change on resting HR-like scales is not touched by the sleep rule
        assertEquals(ChangeTier.VERY_LIKELY, c(Metrics.STEPS, flat(7000.0), base(60, median = 6000.0, sd = 300.0, te = 300.0)).tier)
    }

    @Test
    fun provisionalNeverMessages() {
        val r = c(Metrics.RHR, flat(56.0), base(20))
        assertEquals(ChangeTier.VERY_LIKELY, r.tier)
        assertFalse(r.messageOk)
        assertEquals(ChangeCalc.BLOCKED_PROVISIONAL, r.blockedBy)
        assertTrue(c(Metrics.RHR, flat(56.0), base(28)).messageOk)
        val possible = c(Metrics.RHR, flat(53.2), base(60))
        assertEquals(ChangeTier.POSSIBLE, possible.tier)
        assertFalse(possible.messageOk)
    }

    @Test
    fun noBaseline() {
        val r = c(Metrics.RHR, flat(70.0), base(10))
        assertEquals(ChangeTier.NONE, r.tier)
        assertNull(r.mean7); assertNull(r.delta); assertNull(r.ratio)
        assertFalse(r.messageOk)
    }

    @Test
    fun nightsBeyondAndBelow() {
        val r = c(Metrics.RHR, week(53.0, 52.0, 55.0, 53.0, 56.0, 57.0), base(60))
        assertEquals(2, r.nightsBeyond)
        val below = c(Metrics.RHR, week(51.0, 47.0, 48.0, 47.0), base(60))
        assertEquals(Direction.BELOW, below.direction)
        assertEquals(3, below.nightsBeyond)
    }

    @Test
    fun oneCoarseTemperatureStepIsNotAChange() {
        // 40 stable nights (MAD 0, TE at its 0.1 floor); 2 of the last 7 nights one 0.8 °C step higher: delta 0.23
        val b = Baseline(BaselineState.ESTABLISHED, 40, 33.95, 0.1, true, 0.1)
        val r = c(Metrics.TEMP, week(33.95, 33.95, 34.75, 33.95, 33.95, 34.75, 33.95), b)
        assertEquals(ChangeTier.NONE, r.tier, "inside the 0.4 °C band")
        assertFalse(r.messageOk)
        // a real shift beyond the band still counts
        val shifted = c(Metrics.TEMP, flat(34.75), b)
        assertTrue(shifted.tier >= ChangeTier.LIKELY, "${shifted.tier}")
    }
}
