package dev.ringlab.core.science.signal

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Synthetic PPG for the signal tests: a pulse train with known beat times, a known RMSSD, optional respiratory
 * modulation of the intervals, additive noise, slow baseline wander and dropped (held) stretches.
 * Deterministic for a given seeded [Random].
 */
object SyntheticPpg {
    fun gaussian(rng: Random): Double {
        var u = rng.nextDouble()
        while (u <= 1e-300) u = rng.nextDouble()
        return sqrt(-2.0 * ln(u)) * cos(2.0 * PI * rng.nextDouble())
    }

    fun rmssd(rr: DoubleArray): Double {
        var ss = 0.0
        for (i in 1 until rr.size) ss += (rr[i] - rr[i - 1]) * (rr[i] - rr[i - 1])
        return sqrt(ss / (rr.size - 1))
    }

    /** [n] intervals around [meanRrMs] whose RMSSD is exactly [rmssdMs] (white-noise deviations, rescaled). */
    fun rrWithRmssd(n: Int, meanRrMs: Double, rmssdMs: Double, rng: Random): DoubleArray {
        val e = DoubleArray(n) { gaussian(rng) }
        val m = e.average()
        for (i in e.indices) e[i] -= m
        val scale = rmssdMs / rmssd(e)
        return DoubleArray(n) { meanRrMs + e[it] * scale }
    }

    /** Intervals with respiratory sinus arrhythmia: amplitude [respAmpMs] at [respHz], plus white noise. */
    fun rrWithBreathing(durationS: Double, meanRrMs: Double, respHz: Double, respAmpMs: Double, noiseSdMs: Double, rng: Random): DoubleArray {
        val out = ArrayList<Double>()
        var t = 0.0
        val phase = rng.nextDouble() * 2.0 * PI
        while (t < durationS) {
            val rr = meanRrMs + respAmpMs * sin(2.0 * PI * respHz * t + phase) + noiseSdMs * gaussian(rng)
            out += rr
            t += rr / 1000.0
        }
        return out.toDoubleArray()
    }

    fun beatTimes(rrMs: DoubleArray, t0: Double = 0.5): DoubleArray {
        val t = DoubleArray(rrMs.size + 1)
        t[0] = t0
        for (i in rrMs.indices) t[i + 1] = t[i] + rrMs[i] / 1000.0
        return t
    }

    /**
     * A sampled pulse train: one Gaussian pulse (width [pulseWidthS]) peaking at each beat time, a DC offset,
     * a 0.05 Hz baseline wander and white noise of SD [noiseSd] (pulse amplitude is 1).
     */
    fun ppg(beatTimesS: DoubleArray, fs: Double, durationS: Double, rng: Random? = null, noiseSd: Double = 0.0,
            pulseWidthS: Double = 0.08, offset: Double = 5.0, wander: Double = 0.3): DoubleArray {
        val n = (durationS * fs).toInt()
        val x = DoubleArray(n) { offset + wander * sin(2.0 * PI * 0.05 * it / fs) }
        val reach = 5.0 * pulseWidthS
        for (tb in beatTimesS) {
            val lo = maxOf(0, ((tb - reach) * fs).toInt())
            val hi = minOf(n - 1, ((tb + reach) * fs).toInt() + 1)
            for (i in lo..hi) {
                val d = (i / fs - tb) / pulseWidthS
                x[i] += exp(-0.5 * d * d)
            }
        }
        if (rng != null && noiseSd > 0.0) for (i in x.indices) x[i] += noiseSd * gaussian(rng)
        return x
    }

    /** Replaces samples in [fromS, toS) by the value just before the stretch (a held, dropped stretch). */
    fun dropout(x: DoubleArray, fs: Double, fromS: Double, toS: Double): DoubleArray {
        val y = x.copyOf()
        val a = (fromS * fs).toInt().coerceIn(0, y.size)
        val b = (toS * fs).toInt().coerceIn(0, y.size)
        val hold = if (a > 0) y[a - 1] else y[0]
        for (i in a until b) y[i] = hold
        return y
    }

    /** Axis-major still accelerometer: tiny noise around gravity on z. */
    fun stillAccel(n: Int, rng: Random, noise: Double = 0.002): Array<DoubleArray> =
        arrayOf(DoubleArray(n) { noise * gaussian(rng) }, DoubleArray(n) { noise * gaussian(rng) }, DoubleArray(n) { 1.0 + noise * gaussian(rng) })

    /** Axis-major moving accelerometer: large sample-to-sample changes. */
    fun movingAccel(n: Int, rng: Random): Array<DoubleArray> =
        arrayOf(DoubleArray(n) { 0.2 * gaussian(rng) }, DoubleArray(n) { 0.2 * gaussian(rng) }, DoubleArray(n) { 1.0 + 0.2 * gaussian(rng) })

    /** A 5-minute window at 25 Hz with a known RMSSD; returns the PPG and the true intervals. */
    fun window(rmssdMs: Double, seed: Int, meanRrMs: Double = 1000.0, fs: Double = 25.0, noiseSd: Double = 0.01): Pair<DoubleArray, DoubleArray> {
        val rng = Random(seed)
        val n = (300_000.0 / meanRrMs).toInt() + 2
        val rr = rrWithRmssd(n, meanRrMs, rmssdMs, rng)
        val t = beatTimes(rr, 0.4)
        return ppg(t, fs, 300.0, rng, noiseSd) to rr
    }
}
