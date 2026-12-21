package dev.ringlab.core.science

import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Agreement of the ring with a reference device: Bland-Altman, Deming and acceptance. */
class AgreementTest {
    private val e = 1e-9

    @Test
    fun blandAltmanByHand() {
        val pairs = listOf(Pair2(60.0, 58.0), Pair2(62.0, 61.0), Pair2(55.0, 55.0), Pair2(70.0, 67.0), Pair2(65.0, 64.0))
        val a = AgreementCalc.compute(pairs)!!
        assertEquals(5, a.n)
        assertEquals(1.4, a.bias, e)
        val sd = sqrt(5.2 / 4)
        assertEquals(sd, a.sdDiff, e)
        assertEquals(1.4 - 1.96 * sd, a.loaLow, e)
        assertEquals(1.4 + 1.96 * sd, a.loaHigh, e)
        assertEquals((2.0 / 58 + 1.0 / 61 + 0.0 + 3.0 / 67 + 1.0 / 64) / 5 * 100, a.mape!!, e)
        assertTrue(a.fewPairs)
    }

    @Test
    fun demingRecoversAKnownLine() {
        val exact = (50..69).map { Pair2(2.0 + 1.1 * it, it.toDouble()) }
        val a = AgreementCalc.compute(exact)!!
        assertEquals(1.1, a.demingSlope!!, 1e-9)
        assertEquals(2.0, a.demingIntercept!!, 1e-6)
        assertFalse(a.fewPairs)
        // symmetric noise on both sides
        val noisy = (50..89).map {
            val s = if (it % 2 == 0) 0.3 else -0.3
            val r = if ((it / 2) % 2 == 0) 0.3 else -0.3
            Pair2(2.0 + 1.1 * it + s, it.toDouble() + r)
        }
        val b = AgreementCalc.compute(noisy)!!
        assertEquals(1.1, b.demingSlope!!, 0.05)
        assertEquals(2.0, b.demingIntercept!!, 3.0)
    }

    @Test
    fun zeroCovarianceAndTooFewPairs() {
        val flatRef = (1..6).map { Pair2(50.0 + it, 60.0) }
        val a = AgreementCalc.compute(flatRef)!!
        assertNull(a.demingSlope)
        assertNull(a.demingIntercept)
        assertNull(AgreementCalc.compute((1..4).map { Pair2(it.toDouble(), it.toDouble()) }))
        assertNotNull(AgreementCalc.compute((1..5).map { Pair2(it.toDouble(), it + 0.5) }))
        assertNull(AgreementCalc.compute((0..5).map { Pair2(it.toDouble(), it.toDouble()) })!!.mape, "a reference of 0 skips MAPE")
    }

    @Test
    fun isAccuracyOnlyForReferees() {
        val kinds = listOf("chest_strap", "logger", "counted", "garmin", "ring", "other")
        val metrics = Metrics.BASELINED + listOf(Metrics.SLEEP_ASLEEP, Metrics.ENERGY)
        val referees = setOf("chest_strap" to Metrics.RHR, "chest_strap" to Metrics.LN_RMSSD, "logger" to Metrics.TEMP, "counted" to Metrics.STEPS)
        for (k in kinds) for (m in metrics) {
            assertEquals((k to m) in referees, AgreementCalc.isAccuracy(k, m), "$k + $m")
        }
        assertTrue(AgreementCalc.isAccuracy("chest_strap", "rhr_night"))
        assertFalse(AgreementCalc.isAccuracy("chest_strap", "sleep_onset_min"))
        assertFalse(AgreementCalc.isAccuracy("counted", "rhr_night"))
    }

    @Test
    fun temperatureAcceptance() {
        // a logger that varied (SD 0.4) and a ring that follows it (slope 1.0)
        fun ag(n: Int, half: Double) = Agreement(n, 0.1, half / 1.96, 0.1 - half, 0.1 + half, null, 1.0, 0.0, n < 10, 0.4, 1.2)
        assertFalse(AgreementCalc.temperatureAccepted(ag(6, 0.3)))
        assertTrue(AgreementCalc.temperatureAccepted(ag(7, 0.3)))
        assertTrue(AgreementCalc.temperatureAccepted(ag(7, 0.4)))
        assertFalse(AgreementCalc.temperatureAccepted(ag(7, 0.41)))
        assertFalse(AgreementCalc.temperatureAccepted(ag(20, 0.6)))
        // without the reference spread nothing is accepted
        assertFalse(AgreementCalc.temperatureAccepted(ag(7, 0.3).copy(refSd = null)))
    }

    /** Mean-centred nightly deviations, as the engine pairs them. */
    private fun centred(ring: List<Double>, ref: List<Double>): List<Pair2> {
        val rm = ring.average(); val fm = ref.average()
        return ring.indices.map { Pair2(ring[it] - rm, ref[it] - fm) }
    }

    @Test
    fun aConstantRingIsNotAccepted() {
        val ref = listOf(-0.2, -0.1, 0.0, 0.1, 0.2, -0.15, 0.15, 0.05)
        val a = AgreementCalc.compute(centred(ref.map { 34.0 }, ref))!!
        assertTrue(AgreementCalc.halfWidth(a) <= 0.4)                     // the old rule passed this
        assertFalse(AgreementCalc.temperatureAccepted(a))
        assertEquals(AgreementCalc.R_TEMP_FLAT, AgreementCalc.temperatureRejectReason(a))
    }

    @Test
    fun anAntiCorrelatedRingIsNotAccepted() {
        // small logger deviations, ring deviations the exact opposite (slope -1)
        val ref = listOf(-0.1, -0.05, 0.0, 0.05, 0.1, -0.08, 0.08, 0.0)
        val a = AgreementCalc.compute(centred(ref.map { -it }, ref))!!
        assertTrue(AgreementCalc.halfWidth(a) <= 0.4)                     // the old rule passed this
        assertFalse(AgreementCalc.temperatureAccepted(a))
        // with a slope check alone (spread forced large enough) it is still refused
        val forced = a.copy(refSd = 0.5, refRange = 1.0, sdDiff = 0.1)
        assertEquals(AgreementCalc.R_TEMP_NOT_TRACKING, AgreementCalc.temperatureRejectReason(forced))
    }

    @Test
    fun aRingThatTracksAVaryingLoggerIsAccepted() {
        val ref = listOf(-0.5, -0.3, 0.0, 0.3, 0.5, -0.4, 0.4, 0.0, 0.2, -0.2)
        val noise = listOf(0.05, -0.05, 0.08, -0.02, 0.0, 0.04, -0.06, 0.03, -0.03, 0.01)
        val a = AgreementCalc.compute(centred(ref.indices.map { 34.0 + ref[it] + noise[it] }, ref))!!
        assertNull(AgreementCalc.temperatureRejectReason(a))
        assertTrue(AgreementCalc.temperatureAccepted(a))
    }
}
