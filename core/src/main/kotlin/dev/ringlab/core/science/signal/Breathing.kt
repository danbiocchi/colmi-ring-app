package dev.ringlab.core.science.signal

import dev.ringlab.core.science.Algo
import dev.ringlab.core.science.MetricStatus
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Night breathing rate (experimental). breathsPerMin is null unless status is OK: no estimate is never a guess. */
data class BreathingNight(
    val status: MetricStatus, val breathsPerMin: Double?, val peakHz: Double?, val snr: Double?,
    val windowsUsed: Int, val windows: Int, val shareUsed: Double, val reason: String?, val algo: String = Algo.BREATHING,
)

/**
 * Breathing rate from the beat-interval series of valid night windows: resample the
 * intervals to 4 Hz, remove the mean, Hann window, direct DFT on 0.10-0.50 Hz in 0.005 Hz steps, average over
 * the night, accept the peak only with SNR >= 2.5 and at least 6 windows. Night only, never in motion
 * (windows that failed the HRV gates, including the movement gate, do not contribute).
 */
object BreathingCalc {
    const val RESAMPLE_HZ = 4.0
    const val F_MIN = 0.10
    const val F_MAX = 0.50
    const val F_STEP = 0.005
    const val MIN_SNR = 2.5
    const val MIN_WINDOWS = 6
    const val SNR_EXCLUDE_HZ = 0.02
    const val MIN_INTERVALS = 30

    const val R_FEW_WINDOWS = "fewer than 6 usable windows: no estimate"
    const val R_LOW_SNR = "no clear breathing rhythm: no estimate"
    const val R_NO_WINDOWS = "no windows"

    val GRID: DoubleArray = DoubleArray(((F_MAX - F_MIN) / F_STEP).roundToInt() + 1) { F_MIN + it * F_STEP }

    /** Power on [GRID] for one window's intervals; null when there are too few valid intervals. */
    fun windowSpectrum(c: Corrected): DoubleArray? {
        val ts = ArrayList<Double>()
        val vs = ArrayList<Double>()
        for (i in c.rrMs.indices) {
            if (c.valid[i]) {
                ts += c.beatTimesS[i + 1]
                vs += c.rrMs[i]
            }
        }
        if (ts.size < MIN_INTERVALS) return null
        val t0 = ts.first()
        val n = ((ts.last() - t0) * RESAMPLE_HZ).toInt() + 1
        if (n < 16) return null
        val x = DoubleArray(n)
        var j = 0
        for (k in 0 until n) {
            val t = t0 + k / RESAMPLE_HZ
            while (j < ts.size - 2 && ts[j + 1] < t) j++
            val span = ts[j + 1] - ts[j]
            val w = if (span <= 0.0) 0.0 else ((t - ts[j]) / span).coerceIn(0.0, 1.0)
            x[k] = vs[j] + (vs[j + 1] - vs[j]) * w
        }
        val mean = x.average()
        var wSum = 0.0
        for (k in 0 until n) {
            val w = 0.5 * (1.0 - cos(2.0 * PI * k / (n - 1)))
            x[k] = (x[k] - mean) * w
            wSum += w * w
        }
        // Linear interpolation between beats (spacing T = mean interval) is a triangle filter with power response
        // sinc^4(f T). Dividing it out keeps a flat (white) interval spectrum flat, so the slope it would add
        // cannot pass for a breathing peak. Only the shape is corrected; the SNR rule itself is unchanged.
        val meanT = (ts.last() - t0) / (ts.size - 1)
        return DoubleArray(GRID.size) { g ->
            val f = GRID[g]
            var re = 0.0
            var im = 0.0
            for (k in 0 until n) {
                val ph = 2.0 * PI * f * k / RESAMPLE_HZ
                re += x[k] * cos(ph)
                im -= x[k] * sin(ph)
            }
            val sinc = sinc(f * meanT)
            (re * re + im * im) / wSum / (sinc * sinc * sinc * sinc)
        }
    }

    private fun sinc(x: Double): Double = if (abs(x) < 1e-12) 1.0 else sin(PI * x) / (PI * x)

    /** The night estimate from all windows of the night; only valid windows contribute. */
    fun night(windows: List<WindowAnalysis>): BreathingNight {
        if (windows.isEmpty()) return BreathingNight(MetricStatus.NO_DATA, null, null, null, 0, 0, 0.0, R_NO_WINDOWS)
        val spectra = windows.filter { it.window.valid }.mapNotNull { a -> a.corrected?.let { windowSpectrum(it) } }
        return fromSpectra(spectra, windows.size)
    }

    fun fromSpectra(spectra: List<DoubleArray>, windowsTotal: Int): BreathingNight {
        val used = spectra.size
        val share = if (windowsTotal == 0) 0.0 else used.toDouble() / windowsTotal
        if (used < MIN_WINDOWS) {
            return BreathingNight(MetricStatus.INSUFFICIENT, null, null, null, used, windowsTotal, share, R_FEW_WINDOWS)
        }
        val avg = DoubleArray(GRID.size) { g -> spectra.sumOf { it[g] } / used }
        var peak = 0
        for (g in avg.indices) if (avg[g] > avg[peak]) peak = g
        val fStar = GRID[peak]
        val others = avg.indices.filter { abs(GRID[it] - fStar) > SNR_EXCLUDE_HZ + 1e-9 }.map { avg[it] }
        val noise = if (others.isEmpty()) 0.0 else others.average()
        val snr = if (noise > 0.0) avg[peak] / noise else 0.0
        if (snr < MIN_SNR) {
            return BreathingNight(MetricStatus.INSUFFICIENT, null, null, snr, used, windowsTotal, share, R_LOW_SNR)
        }
        return BreathingNight(MetricStatus.OK, fStar * 60.0, fStar, snr, used, windowsTotal, share, null)
    }
}
