package dev.ringlab.core.science.signal

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The corrected interval series. rrMs[i] is the interval that ends at beatTimesS[i + 1]
 * (so rrMs.size == beatTimesS.size - 1 when there are beats). valid[i] is false for an interval outside
 * 300-2000 ms: a gap in the series, never interpolated across.
 * correctedBeats / totalBeats is the corrected share; totalBeats is the number of detected beats given in.
 */
class Corrected(
    val rrMs: DoubleArray,
    val beatTimesS: DoubleArray,
    val valid: BooleanArray,
    val correctedBeats: Int,
    val ectopicBeats: Int,
    val totalBeats: Int,
) {
    val correctedShare: Double get() = if (totalBeats == 0) 0.0 else correctedBeats.toDouble() / totalBeats
    val ectopicShare: Double get() = if (totalBeats == 0) 0.0 else ectopicBeats.toDouble() / totalBeats
    val validCount: Int get() = valid.count { it }
}

/**
 * Lipponen-Tarvainen-style interval correction. Open-implementation defaults:
 * alpha = 5.2, 91-beat threshold window, 11-beat median window, 10 ms threshold floor.
 * Classification order: extra beat (merge), missed beat (split), ectopic pair (replace both by the local
 * median), long/short (replace by the local median). Each run of in-range intervals is processed on its own.
 */
object ArtifactCorrection {
    const val MIN_RR_MS = 300.0
    const val MAX_RR_MS = 2000.0
    const val ALPHA = 5.2
    const val THRESHOLD_WINDOW = 91
    const val MEDIAN_WINDOW = 11
    const val THRESHOLD_FLOOR_MS = 10.0

    fun inRange(rr: Double): Boolean = rr.isFinite() && rr >= MIN_RR_MS && rr <= MAX_RR_MS

    fun correct(beatTimesS: DoubleArray): Corrected {
        val t = beatTimesS
        if (t.size < 2) return Corrected(DoubleArray(0), t.copyOf(), BooleanArray(0), 0, 0, t.size)
        val rr = DoubleArray(t.size - 1) { (t[it + 1] - t[it]) * 1000.0 }
        val out = Out(t[0])
        var k = 0
        while (k < rr.size) {
            if (!inRange(rr[k])) {
                out.add(rr[k], t[k + 1], false)
                k++
                continue
            }
            var e = k
            while (e < rr.size && inRange(rr[e])) e++
            correctRun(rr, t, k, e, out)
            k = e
        }
        return Corrected(out.rr.toDoubleArray(), out.times.toDoubleArray(), out.valid.toBooleanArray(),
            out.corrected, out.ectopic, t.size)
    }

    private class Out(t0: Double) {
        val rr = ArrayList<Double>()
        val times = arrayListOf(t0)
        val valid = ArrayList<Boolean>()
        var corrected = 0
        var ectopic = 0

        fun add(value: Double, endTime: Double, isValid: Boolean = inRange(value)) {
            rr += value
            times += endTime
            valid += isValid
        }
    }

    /** Intervals [s, e) of [rr] are all in range; interval i ends at t[i + 1]. */
    private fun correctRun(rr: DoubleArray, t: DoubleArray, s: Int, e: Int, out: Out) {
        val m = e - s
        val r = DoubleArray(m) { rr[s + it] }
        val dRR = DoubleArray(m) { if (it == 0) 0.0 else r[it] - r[it - 1] }
        val halfMed = MEDIAN_WINDOW / 2
        val med = DoubleArray(m) { j -> SignalMath.median(r.copyOfRange(max(0, j - halfMed), min(m, j + halfMed + 1)))!! }
        val mRR = DoubleArray(m) { r[it] - med[it] }
        val absD = DoubleArray(m) { abs(dRR[it]) }
        val absM = DoubleArray(m) { abs(mRR[it]) }
        val halfTh = THRESHOLD_WINDOW / 2
        val th1 = DoubleArray(m) { j ->
            max(THRESHOLD_FLOOR_MS, ALPHA * SignalMath.quartileDeviation(absD.copyOfRange(max(0, j - halfTh), min(m, j + halfTh + 1))))
        }
        val th2 = DoubleArray(m) { j ->
            max(THRESHOLD_FLOOR_MS, ALPHA * SignalMath.quartileDeviation(absM.copyOfRange(max(0, j - halfTh), min(m, j + halfTh + 1))))
        }
        fun endTime(j: Int) = t[s + j + 1]
        fun startTime(j: Int) = t[s + j]

        var j = 0
        while (j < m) {
            val hasNext = j + 1 < m
            if (hasNext && abs(r[j] + r[j + 1] - med[j]) < th2[j] && r[j] < med[j] - th2[j]) {
                // Extra beat: the beat between the two intervals is dropped.
                out.add(r[j] + r[j + 1], endTime(j + 1))
                out.corrected += 2
                j += 2
            } else if (abs(r[j] / 2.0 - med[j]) < th2[j]) {
                // Missed beat: split into two equal intervals with a beat inserted half-way.
                val half = r[j] / 2.0
                out.add(half, startTime(j) + half / 1000.0)
                out.add(half, endTime(j))
                out.corrected += 1
                j += 1
            } else if (hasNext && ((dRR[j] / th1[j] > 1.0 && dRR[j + 1] / th1[j + 1] < -1.0) ||
                    (dRR[j] / th1[j] < -1.0 && dRR[j + 1] / th1[j + 1] > 1.0))) {
                // Ectopic pair: both intervals become the local median; beat times are kept.
                out.add(med[j], endTime(j))
                out.add(med[j], endTime(j + 1))
                out.corrected += 2
                out.ectopic += 2
                j += 2
            } else if (abs(dRR[j] / th1[j]) > 1.0 && abs(mRR[j] / th2[j]) > 3.0) {
                // Long or short interval.
                out.add(med[j], endTime(j))
                out.corrected += 1
                j += 1
            } else {
                out.add(r[j], endTime(j))
                j += 1
            }
        }
    }
}
