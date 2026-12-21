package dev.ringlab.core.science.night

import dev.ringlab.core.science.Grade
import kotlin.test.Test
import kotlin.test.assertEquals

/** Energy estimate. */
class EnergyTest {
    private val man = EnergyProfile(sexMale = true, ageYears = 40, heightCm = 180, weightKg = 80.0)
    private val woman = EnergyProfile(sexMale = false, ageYears = 30, heightCm = 165, weightKg = 60.0)

    @Test
    fun mifflinByHand() {
        assertEquals(800.0 + 1125.0 - 200.0 + 5.0, EnergyCalc.rmr(man), 1e-9)          // 1730
        assertEquals(600.0 + 1031.25 - 150.0 - 161.0, EnergyCalc.rmr(woman), 1e-9)     // 1320.25
    }

    @Test
    fun stepCost() {
        // gross 3 x 3.5 x 80 / 200 = 4.2 kcal/min; net per step (4.2 - 1730 / 1440) / 100
        val net = (4.2 - 1730.0 / 1440.0) / 100.0
        assertEquals(net, EnergyCalc.netKcalPerStep(man), 1e-12)
        // floored at 0 when the resting rate per minute exceeds the walking cost
        assertEquals(0.0, EnergyCalc.netKcalPerStep(EnergyProfile(true, 18, 250, 10.0)))
    }

    @Test
    fun bandAndTotal() {
        val e = EnergyCalc.estimate(man, 10000.0)
        val active = 10000.0 * (4.2 - 1730.0 / 1440.0) / 100.0
        assertEquals(1730.0, e.restingKcal, 1e-9)
        assertEquals(active, e.activeKcal, 1e-9)
        assertEquals(0.7 * active, e.activeLowKcal, 1e-9)
        assertEquals(1.3 * active, e.activeHighKcal, 1e-9)
        assertEquals((1730.0 + active) / 0.9, e.totalKcal, 1e-9)
        assertEquals(2250, EnergyCalc.round50(e.totalKcal))                             // 2255.4
        assertEquals(Grade.C, e.grade)
        assertEquals("ring_reported_unverified", e.provenance.key)
        // no steps: activity 0, total = RMR / 0.9
        val zero = EnergyCalc.estimate(woman, 0.0)
        assertEquals(0.0, zero.activeKcal)
        assertEquals(1320.25 / 0.9, zero.totalKcal, 1e-9)
    }

    @Test
    fun round50() {
        assertEquals(2300, EnergyCalc.round50(2275.0))
        assertEquals(2250, EnergyCalc.round50(2274.9))
        assertEquals(0, EnergyCalc.round50(24.9))
        assertEquals(50, EnergyCalc.round50(25.0))
        assertEquals(1600, EnergyCalc.round50(1612.0))
    }
}
