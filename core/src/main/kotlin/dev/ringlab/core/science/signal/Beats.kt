package dev.ringlab.core.science.signal

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One detected pulse: the systolic peak time in seconds from the start of the signal, with sub-sample timing. */
data class Beat(val timeS: Double, val amplitude: Double)

/**
 * Systolic-peak detector for band-passed PPG.
 *
 * 8 s segments with 50% overlap, threshold 0.2 x (p95 - p5) of the segment, refractory window +/-0.3 s,
 * and mandatory 3-point parabolic sub-sample interpolation. Below 10 Hz no beats are returned.
 */
object BeatDetector {
    const val MIN_FS = 10.0
    const val SEGMENT_S = 8.0
    const val THRESHOLD_SHARE = 0.2
    const val REFRACTORY_S = 0.3

    fun detect(filtered: DoubleArray, fs: Double): List<Beat> = detect(filtered, fs, interpolate = true)

    /** [interpolate] = false exists only so tests can show what the interpolation buys; production uses true. */
    fun detect(filtered: DoubleArray, fs: Double, interpolate: Boolean): List<Beat> {
        if (!fs.isFinite() || fs < MIN_FS) return emptyList()
        val x = filtered
        val n = x.size
        if (n < 3) return emptyList()
        val segLen = max(3, (SEGMENT_S * fs).roundToInt())
        val step = max(1, segLen / 2)
        val refractory = max(1, (REFRACTORY_S * fs).roundToInt())
        val found = sortedSetOf<Int>()
        var start = 0
        while (true) {
            val end = min(start + segLen, n)
            val seg = x.copyOfRange(start, end).also { it.sort() }
            val amp = SignalMath.percentileSorted(seg, 0.95) - SignalMath.percentileSorted(seg, 0.05)
            val threshold = THRESHOLD_SHARE * amp
            if (amp > 0.0) {
                for (i in max(1, start) until min(end, n - 1)) {
                    if (i in found) continue
                    if (x[i] > x[i - 1] && x[i] >= x[i + 1] && x[i] >= threshold && isLargestInWindow(x, i, refractory)) found += i
                }
            }
            if (end >= n) break
            start += step
        }
        return found.map { i ->
            val ym = x[i - 1]
            val y0 = x[i]
            val yp = x[i + 1]
            val d = if (interpolate) parabolicOffset(ym, y0, yp) else 0.0
            Beat((i + d) / fs, y0 - 0.25 * (ym - yp) * d)
        }
    }

    /** True when x[i] is the largest value within +/-[r] samples; an equal value earlier in the window wins the tie. */
    private fun isLargestInWindow(x: DoubleArray, i: Int, r: Int): Boolean {
        for (m in max(0, i - r)..min(x.size - 1, i + r)) {
            if (m == i) continue
            if (x[m] > x[i] || (x[m] == x[i] && m < i)) return false
        }
        return true
    }

    /** Vertex offset of the parabola through (-1, ym), (0, y0), (1, yp); 0 when flat or outside +/-0.5. */
    fun parabolicOffset(ym: Double, y0: Double, yp: Double): Double {
        val den = ym - 2.0 * y0 + yp
        if (den == 0.0 || !den.isFinite()) return 0.0
        val d = 0.5 * (ym - yp) / den
        return if (!d.isFinite() || abs(d) > 0.5) 0.0 else d
    }
}
