package dev.ringlab.core.science.signal

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Output of [Filters.bandpassChecked]. ok = false means the input came back unchanged (too short or unusable rate). */
class Filtered(val signal: DoubleArray, val ok: Boolean)

/**
 * Zero-phase band-pass for raw PPG: a 2nd-order Butterworth high-pass at 0.5 Hz and a
 * 2nd-order Butterworth low-pass at 4.0 Hz (RBJ biquads, Q = 1/sqrt(2)), each run forward then backward.
 * Each end is padded with 3 x fs samples by odd reflection, and the padding is stripped afterwards.
 */
object Filters {
    const val LOW_HZ = 0.5
    const val HIGH_HZ = 4.0
    const val MIN_SECONDS = 2.0
    const val PAD_SECONDS = 3.0
    val BUTTERWORTH_Q: Double = 1.0 / sqrt(2.0)

    /** One normalised biquad section (a0 = 1), run in transposed direct form II. */
    class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        fun run(x: DoubleArray): DoubleArray {
            val y = DoubleArray(x.size)
            var z1 = 0.0
            var z2 = 0.0
            for (i in x.indices) {
                val xi = x[i]
                val yi = b0 * xi + z1
                z1 = b1 * xi - a1 * yi + z2
                z2 = b2 * xi - a2 * yi
                y[i] = yi
            }
            return y
        }

        /** Forward then backward: zero phase, squared magnitude response. */
        fun runZeroPhase(x: DoubleArray): DoubleArray = run(run(x).reversedArray()).reversedArray()
    }

    fun lowPass(f0: Double, fs: Double, q: Double = BUTTERWORTH_Q): Biquad {
        val w0 = 2.0 * PI * f0 / fs
        val alpha = sin(w0) / (2.0 * q)
        val c = cos(w0)
        val a0 = 1.0 + alpha
        return Biquad((1.0 - c) / 2.0 / a0, (1.0 - c) / a0, (1.0 - c) / 2.0 / a0, -2.0 * c / a0, (1.0 - alpha) / a0)
    }

    fun highPass(f0: Double, fs: Double, q: Double = BUTTERWORTH_Q): Biquad {
        val w0 = 2.0 * PI * f0 / fs
        val alpha = sin(w0) / (2.0 * q)
        val c = cos(w0)
        val a0 = 1.0 + alpha
        return Biquad((1.0 + c) / 2.0 / a0, -(1.0 + c) / a0, (1.0 + c) / 2.0 / a0, -2.0 * c / a0, (1.0 - alpha) / a0)
    }

    /** The band-passed signal; returns the input unchanged when [bandpassChecked] says not ok. */
    fun bandpass(x: DoubleArray, fs: Double): DoubleArray = bandpassChecked(x, fs).signal

    fun bandpassChecked(x: DoubleArray, fs: Double): Filtered {
        val usableRate = fs.isFinite() && fs > 2.0 * HIGH_HZ
        if (!usableRate || x.size < MIN_SECONDS * fs || x.size < 3 || x.any { !it.isFinite() }) return Filtered(x.copyOf(), false)
        val pad = min((PAD_SECONDS * fs).roundToInt(), x.size - 1)
        val n = x.size
        val padded = DoubleArray(n + 2 * pad)
        for (k in 1..pad) {
            padded[pad - k] = 2.0 * x[0] - x[k]
            padded[pad + n - 1 + k] = 2.0 * x[n - 1] - x[n - 1 - k]
        }
        System.arraycopy(x, 0, padded, pad, n)
        // Removing the mean only shortens the start-up transient; the high-pass removes DC anyway.
        val m = padded.average()
        for (i in padded.indices) padded[i] -= m
        val hp = highPass(LOW_HZ, fs).runZeroPhase(padded)
        val bp = lowPass(HIGH_HZ, fs).runZeroPhase(hp)
        return Filtered(bp.copyOfRange(pad, pad + n), true)
    }
}
