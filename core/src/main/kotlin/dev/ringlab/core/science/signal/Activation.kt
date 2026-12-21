package dev.ringlab.core.science.signal

import dev.ringlab.core.science.Algo
import dev.ringlab.core.science.Baseline
import dev.ringlab.core.science.BaselineState
import kotlin.math.ln

/** One still spot of raw PPG (60-120 s). meanHr and lnRmssd are null unless valid. */
data class ActivationSpot(
    val startS: Double, val valid: Boolean, val reason: String?, val meanHr: Double?, val lnRmssd: Double?,
    val beats: Int, val validBeatShare: Double,
)

enum class ActivationLevel { CALM, USUAL, ELEVATED }

/** value and level are null when there is no value (no valid spot, or fewer than 14 spots in the time-of-day bin). */
data class ActivationResult(val value: Double?, val level: ActivationLevel?, val reason: String?, val algo: String = Algo.ACTIVATION)

/**
 * Physiological activation (heuristic, experimental): heart rate up and HRV down compared
 * with the user's usual for the same 3-hour time-of-day bin. activation = (z(HR) - z(ln RMSSD)) / 2.
 * Never called anything else in the UI. Not reachable in v0.6 (needs the 25 Hz gate).
 */
object ActivationCalc {
    const val SPOT_S = 120.0
    const val MIN_SPOT_S = 60.0
    const val MIN_BEATS = 50
    const val MIN_VALID_BEAT_SHARE = 0.80
    const val BIN_MINUTES = 180
    const val MIN_SPOTS_PER_BIN = 14
    const val ELEVATED_ABOVE = 1.0
    const val CALM_BELOW = -0.5
    const val FLOOR_HR = 1.0
    const val FLOOR_LN_RMSSD = 0.05

    const val LABEL = "physiological activation (heuristic): heart rate up and HRV down compared with your usual"
    const val R_SHORT = "shorter than 60 seconds"
    const val R_BEATS = "fewer than 50 beats"
    const val R_VALID = "fewer than 80% of beats usable"
    const val R_NO_BASELINE = "fewer than 14 valid spots at this time of day: no value"
    const val R_INVALID_SPOT = "spot not usable: no value"

    /** One spot: [ppg] of 60-120 s of still signal; [accel] axis-major arrayOf(x, y, z) in g, or null. */
    fun spot(ppg: DoubleArray, accel: Array<DoubleArray>?, fs: Double, startS: Double): ActivationSpot {
        fun invalid(reason: String, beats: Int = 0, share: Double = 0.0) = ActivationSpot(startS, false, reason, null, null, beats, share)
        if (!fs.isFinite() || fs < BeatDetector.MIN_FS) return invalid(HrvCalc.R_RATE)
        if (ppg.size < MIN_SPOT_S * fs) return invalid(R_SHORT)
        val filtered = Filters.bandpassChecked(ppg, fs)
        if (!filtered.ok) return invalid(HrvCalc.R_SHORT)
        if (accel != null) {
            val motion = HrvCalc.motionIndex(accel)
            if (motion.isNaN()) return invalid(HrvCalc.R_MOTION_DATA)
            if (motion > HrvCalc.MOTION_GATE_G) return invalid(HrvCalc.R_MOTION)
        }
        val beats = BeatDetector.detect(filtered.signal, fs)
        val c = ArtifactCorrection.correct(DoubleArray(beats.size) { beats[it].timeS })
        val share = validBeatShare(c, ppg.size / fs)
        if (c.totalBeats < MIN_BEATS) return invalid(R_BEATS, c.totalBeats, share)
        if (share < MIN_VALID_BEAT_SHARE) return invalid(R_VALID, c.totalBeats, share)
        val rr = HrvCalc.validIntervals(c)
        val meanRr = SignalMath.mean(rr) ?: return invalid(R_VALID, c.totalBeats, share)
        val rmssd = HrvCalc.rmssd(c)
        if (rmssd == null || rmssd <= 0.0) return invalid(R_VALID, c.totalBeats, share)
        return ActivationSpot(startS, true, null, 60000.0 / meanRr, ln(rmssd), c.totalBeats, share)
    }

    /**
     * Share of usable beats: 1 - corrected share - share of the spot's time not covered by valid intervals
     * (so dropped stretches, which yield no beats at all, count against the spot).
     */
    fun validBeatShare(c: Corrected, durationS: Double): Double {
        if (c.totalBeats == 0 || durationS <= 0.0) return 0.0
        val covered = HrvCalc.validIntervals(c).sum() / 1000.0
        val uncovered = (1.0 - covered / durationS).coerceIn(0.0, 1.0)
        return (1.0 - c.correctedShare - uncovered).coerceIn(0.0, 1.0)
    }

    /** 3-hour time-of-day bin (0..7) of a local minute of the day. */
    fun bin(localMinuteOfDay: Int): Int = Math.floorMod(localMinuteOfDay, 1440) / BIN_MINUTES

    /**
     * A bin baseline from earlier valid spot values of the same bin: median and 1.4826 x MAD, floored at [floorSd].
     * Fewer than 14 values gives state NONE (no value is shown).
     */
    fun binBaseline(values: List<Double>, floorSd: Double): Baseline {
        val x = values.filter { it.isFinite() }.toDoubleArray()
        if (x.size < MIN_SPOTS_PER_BIN) return Baseline(BaselineState.NONE, x.size, null, null, false, null)
        val med = SignalMath.median(x)!!
        val rsd = SignalMath.robustSd(x)!!
        val floored = rsd < floorSd
        val sd = if (floored) floorSd else rsd
        return Baseline(BaselineState.PROVISIONAL, x.size, med, sd, floored, sd)
    }

    fun activation(spot: ActivationSpot, hrBaseline: Baseline?, lnRmssdBaseline: Baseline?): ActivationResult {
        if (!spot.valid || spot.meanHr == null || spot.lnRmssd == null) return ActivationResult(null, null, R_INVALID_SPOT)
        val zHr = z(spot.meanHr, hrBaseline) ?: return ActivationResult(null, null, R_NO_BASELINE)
        val zLn = z(spot.lnRmssd, lnRmssdBaseline) ?: return ActivationResult(null, null, R_NO_BASELINE)
        val a = (zHr - zLn) / 2.0
        val level = when {
            a > ELEVATED_ABOVE -> ActivationLevel.ELEVATED
            a < CALM_BELOW -> ActivationLevel.CALM
            else -> ActivationLevel.USUAL
        }
        return ActivationResult(a, level, null)
    }

    private fun z(v: Double, b: Baseline?): Double? {
        if (b == null || b.state == BaselineState.NONE || b.n < MIN_SPOTS_PER_BIN) return null
        val med = b.median ?: return null
        val sd = b.robustSd ?: return null
        if (sd <= 0.0) return null
        return (v - med) / sd
    }
}
