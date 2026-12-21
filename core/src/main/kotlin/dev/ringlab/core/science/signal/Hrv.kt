package dev.ringlab.core.science.signal

import dev.ringlab.core.science.Algo
import dev.ringlab.core.science.Baseline
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.MetricStatus
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * One 5-minute HRV window. rmssdMs, lnRmssd, sdnnMs, meanRrMs and meanHr are null unless
 * the window is valid. reason says why a window is invalid, or carries a note on a valid one (no accelerometer).
 */
data class HrvWindow(
    val startS: Double, val valid: Boolean, val reason: String?, val rmssdMs: Double?, val lnRmssd: Double?,
    val sdnnMs: Double?, val meanRrMs: Double?, val meanHr: Double?, val beats: Int, val correctedShare: Double,
    val ectopicShare: Double, val unusableShare: Double,
)

/** The night value: median of valid-window ln RMSSD (fixed rule). Values are null unless status is OK. */
data class NightHrv(
    val status: MetricStatus, val lnRmssd: Double?, val rmssdMs: Double?, val validWindows: Int, val windows: Int,
    val medianCorrectedShare: Double?, val reason: String?, val algo: String = Algo.HRV,
)

/** A window together with its corrected interval series (breathing rate needs the intervals). */
class WindowAnalysis(val window: HrvWindow, val corrected: Corrected?)

/** HRV from raw PPG: RMSSD, ln RMSSD, SDNN and mean RR only. No frequency-domain HRV is computed anywhere. */
object HrvCalc {
    const val WINDOW_S = 300.0
    const val MOTION_GATE_G = 0.02
    const val MAX_UNUSABLE_SHARE = 0.20
    const val MAX_CORRECTED_SHARE = 0.05
    const val MIN_BEATS = 150
    const val MIN_HR = 30.0
    const val MAX_HR = 120.0
    const val MIN_VALID_WINDOWS = 6
    const val IRREGULAR_ECTOPIC_SHARE = 0.02
    const val IRREGULAR_CORRECTED_SHARE = 0.03
    const val IRREGULAR_Z = 3.0

    const val LABEL = "Pulse-derived HRV (app-computed)"
    const val TEXT_NOT_INTERPRETED = "irregular rhythm or poor signal: not interpreted"
    const val R_RATE = "sample rate below 10 Hz: no beat intervals"
    const val R_SHORT = "signal too short to filter"
    const val R_MOTION = "movement during the window"
    const val R_MOTION_DATA = "accelerometer data too short for the movement check"
    const val R_BEATS = "fewer than 150 beats"
    const val R_UNUSABLE = "more than 20% of the window without usable beat intervals"
    const val R_CORRECTED = "more than 5% of beats corrected"
    const val R_HR = "mean heart rate outside 30-120"
    const val NOTE_NO_ACCEL = "no accelerometer: movement check skipped"
    const val R_FEW_WINDOWS = "fewer than 6 valid 5-minute windows"
    const val R_NO_WINDOWS = "no windows"

    fun window(ppg: DoubleArray, accel: Array<DoubleArray>?, fs: Double, startS: Double): HrvWindow =
        analyse(ppg, accel, fs, startS).window

    /**
     * One 5-minute window: band-pass, beats, correction, gates, statistics.
     * [accel] is axis-major: arrayOf(x, y, z), each in g; null when there is no accelerometer data.
     */
    fun analyse(ppg: DoubleArray, accel: Array<DoubleArray>?, fs: Double, startS: Double): WindowAnalysis {
        fun invalid(reason: String, beats: Int = 0, c: Corrected? = null, unusable: Double = 1.0) = WindowAnalysis(
            HrvWindow(startS, false, reason, null, null, null, null, null, beats, c?.correctedShare ?: 0.0,
                c?.ectopicShare ?: 0.0, unusable), c)
        if (!fs.isFinite() || fs < BeatDetector.MIN_FS) return invalid(R_RATE)
        val filtered = Filters.bandpassChecked(ppg, fs)
        if (!filtered.ok) return invalid(R_SHORT)
        val beats = BeatDetector.detect(filtered.signal, fs)
        val c = ArtifactCorrection.correct(DoubleArray(beats.size) { beats[it].timeS })
        val validRr = validIntervals(c)
        val unusable = (1.0 - validRr.sum() / 1000.0 / WINDOW_S).coerceIn(0.0, 1.0)
        var note: String? = null
        if (accel == null) {
            note = NOTE_NO_ACCEL
        } else {
            val motion = motionIndex(accel)
            if (motion.isNaN()) return invalid(R_MOTION_DATA, c.totalBeats, c, unusable)
            if (motion > MOTION_GATE_G) return invalid(R_MOTION, c.totalBeats, c, unusable)
        }
        if (c.totalBeats < MIN_BEATS) return invalid(R_BEATS, c.totalBeats, c, unusable)
        if (unusable > MAX_UNUSABLE_SHARE) return invalid(R_UNUSABLE, c.totalBeats, c, unusable)
        if (c.correctedShare > MAX_CORRECTED_SHARE) return invalid(R_CORRECTED, c.totalBeats, c, unusable)
        val meanRr = SignalMath.mean(validRr) ?: return invalid(R_UNUSABLE, c.totalBeats, c, unusable)
        val meanHr = 60000.0 / meanRr
        if (meanHr < MIN_HR || meanHr > MAX_HR) return invalid(R_HR, c.totalBeats, c, unusable)
        val rmssd = rmssd(c) ?: return invalid(R_UNUSABLE, c.totalBeats, c, unusable)
        if (rmssd <= 0.0) return invalid(R_UNUSABLE, c.totalBeats, c, unusable)
        val window = HrvWindow(startS, true, note, rmssd, ln(rmssd), SignalMath.sd(validRr), meanRr, meanHr,
            c.totalBeats, c.correctedShare, c.ectopicShare, unusable)
        return WindowAnalysis(window, c)
    }

    fun validIntervals(c: Corrected): DoubleArray = c.rrMs.filterIndexed { i, _ -> c.valid[i] }.toDoubleArray()

    /** sqrt(mean of squared successive differences) over pairs of adjacent valid intervals; null without a pair. */
    fun rmssd(c: Corrected): Double? {
        var ss = 0.0
        var pairs = 0
        for (i in 1 until c.rrMs.size) {
            if (c.valid[i] && c.valid[i - 1]) {
                val d = c.rrMs[i] - c.rrMs[i - 1]
                ss += d * d
                pairs++
            }
        }
        return if (pairs == 0) null else sqrt(ss / pairs)
    }

    /**
     * Mean over samples of sqrt(dx^2 + dy^2 + dz^2) in g, from first differences per axis (not the difference of |a|,
     * which misses rotation). [accelG] is axis-major: arrayOf(x, y, z). NaN when there are fewer than 2 samples.
     */
    fun motionIndex(accelG: Array<DoubleArray>): Double {
        if (accelG.size != 3) return Double.NaN
        val n = minOf(accelG[0].size, accelG[1].size, accelG[2].size)
        if (n < 2) return Double.NaN
        var sum = 0.0
        for (i in 1 until n) {
            val dx = accelG[0][i] - accelG[0][i - 1]
            val dy = accelG[1][i] - accelG[1][i - 1]
            val dz = accelG[2][i] - accelG[2][i - 1]
            sum += sqrt(dx * dx + dy * dy + dz * dz)
        }
        return sum / (n - 1)
    }

    /**
     * The night value from its consecutive 5-minute windows inside the sleep window. [baseline] is the user's
     * ln RMSSD baseline (or null). A NOT_INTERPRETED night carries no value and never enters a baseline.
     */
    fun night(windows: List<HrvWindow>, baseline: Baseline?): NightHrv {
        if (windows.isEmpty()) return NightHrv(MetricStatus.NO_DATA, null, null, 0, 0, null, R_NO_WINDOWS)
        val valid = windows.filter { it.valid && it.lnRmssd != null }
        val medCorr = if (valid.isEmpty()) null else SignalMath.median(valid.map { it.correctedShare })
        if (valid.size < MIN_VALID_WINDOWS) {
            return NightHrv(MetricStatus.INSUFFICIENT, null, null, valid.size, windows.size, medCorr, R_FEW_WINDOWS)
        }
        val lnMedian = SignalMath.median(valid.map { it.lnRmssd!! })!!
        val ectopicWindows = valid.count { it.ectopicShare > IRREGULAR_ECTOPIC_SHARE }
        val ectopicRule = ectopicWindows * 3 >= valid.size
        val outlierRule = baseline != null && baseline.state != BaselineState.NONE && baseline.median != null &&
            baseline.robustSd != null && lnMedian > baseline.median + IRREGULAR_Z * baseline.robustSd &&
            medCorr != null && medCorr > IRREGULAR_CORRECTED_SHARE
        if (ectopicRule || outlierRule) {
            return NightHrv(MetricStatus.NOT_INTERPRETED, null, null, valid.size, windows.size, medCorr, TEXT_NOT_INTERPRETED)
        }
        return NightHrv(MetricStatus.OK, lnMedian, exp(lnMedian), valid.size, windows.size, medCorr, null)
    }
}
