package dev.ringlab.core.science.night

import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Provenance

data class EnergyProfile(val sexMale: Boolean, val ageYears: Int, val heightCm: Int, val weightKg: Double)

data class EnergyEstimate(val restingKcal: Double, val activeKcal: Double, val activeLowKcal: Double, val activeHighKcal: Double,
    val totalKcal: Double) {
    /** Always `ring_reported_unverified` and grade C. */
    val provenance: Provenance get() = NightProvenance.PROVENANCE
    val grade: Grade get() = Grade.C
}

/**
 * Rough daily energy estimate (algo `en1`). The row is OK only when the day's steps are OK;
 * the engine and the UI apply that rule (no total for an unfinished or gappy day).
 */
object EnergyCalc {
    const val WALK_METS = 3.0
    const val ML_O2_PER_KG_MIN = 3.5
    const val WALK_STEPS_PER_MIN = 100.0
    const val BAND_LOW = 0.7
    const val BAND_HIGH = 1.3
    const val TEF_DIVISOR = 0.9

    /** Mifflin-St Jeor resting metabolic rate, kcal/day. */
    fun rmr(p: EnergyProfile): Double =
        10.0 * p.weightKg + 6.25 * p.heightCm - 5.0 * p.ageYears + if (p.sexMale) 5.0 else -161.0

    /** Net kcal per step above resting, from walking at 100 steps/min = 3 METs; floored at 0. */
    fun netKcalPerStep(p: EnergyProfile): Double {
        val grossPerMin = WALK_METS * ML_O2_PER_KG_MIN * p.weightKg / 200.0
        return maxOf(0.0, (grossPerMin - rmr(p) / 1440.0) / WALK_STEPS_PER_MIN)
    }

    /** [daySteps]: calibrated steps when calibrated, else vendor steps (see [DaySteps.stepsForEnergy]). */
    fun estimate(p: EnergyProfile, daySteps: Double): EnergyEstimate {
        val resting = rmr(p)
        val active = maxOf(0.0, daySteps) * netKcalPerStep(p)
        return EnergyEstimate(resting, active, BAND_LOW * active, BAND_HIGH * active, (resting + active) / TEF_DIVISOR)
    }

    /** Rounded to the nearest 50 kcal (halves up). */
    fun round50(kcal: Double): Int = (Math.round(kcal / 50.0) * 50).toInt()
}
