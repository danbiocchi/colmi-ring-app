package dev.ringlab.core.science.signal

import dev.ringlab.core.science.Algo
import kotlin.math.abs
import kotlin.math.roundToInt

/** One entry per received PPG sample; seq = the stream's own counter when it has one. */
class CaptureSession(val arrivalMs: LongArray, val seq: IntArray?)

data class CaptureCheck(
    val seconds: Double, val received: Int, val rateHz: Double, val missing: Int?, val passed: Boolean, val reason: String,
    val algo: String = Algo.CAPTURE,
)

/**
 * Capture completeness check for the 25 Hz gate. A session passes only with >= 300 s,
 * a rate within 25 +/- 0.5 Hz, a sample counter showing 0 missing samples and no arrival gap over 2 s.
 * Without a counter a session cannot pass.
 */
object CaptureChecker {
    const val NOMINAL_HZ = 25.0
    const val RATE_TOLERANCE_HZ = 0.5
    const val MIN_SECONDS = 300.0
    const val MAX_GAP_MS = 2000L
    const val SLOW_HZ = 10.0
    const val GATE_SESSIONS = 3
    const val GATE_SECONDS = 1800.0
    const val DEFAULT_COUNTER_MODULO = 256

    const val R_NO_COUNTER = "no sample counter: drops cannot be ruled out"
    const val R_TOO_FEW = "too few samples"
    const val R_ORDER = "arrival times out of order"
    const val R_SHORT = "shorter than 5 minutes"
    const val R_COUNTER_SIZE = "sample counter does not match the samples"
    const val R_GAP = "a pause of more than 2 seconds"
    const val R_PASSED = "complete capture at 25 samples per second"

    fun slowReason(rateHz: Double): String {
        val n = if (rateHz >= 1.0) rateHz.roundToInt().toString() else String.format(java.util.Locale.ROOT, "%.1f", rateHz)
        return "about $n samples per second: too slow for beat timing (25 per second needed)"
    }

    fun rateReason(rateHz: Double): String =
        "about ${String.format(java.util.Locale.ROOT, "%.1f", rateHz)} samples per second: 25 ± 0.5 needed"

    fun missingReason(missing: Int): String = if (missing == 1) "1 sample missing" else "$missing samples missing"

    /**
     * [counterModulo] is the counter's width (it increments by 1 modulo this value). A step of 0 is taken as a
     * whole lost wrap (modulo - 1 missing), which errs towards failing.
     */
    fun check(session: CaptureSession, counterModulo: Int = DEFAULT_COUNTER_MODULO): CaptureCheck {
        val a = session.arrivalMs
        val received = a.size
        if (received < 2) return CaptureCheck(0.0, received, 0.0, null, false, R_TOO_FEW)
        var maxGap = 0L
        for (i in 1 until received) {
            val d = a[i] - a[i - 1]
            if (d < 0) return CaptureCheck((a.last() - a.first()) / 1000.0, received, 0.0, null, false, R_ORDER)
            if (d > maxGap) maxGap = d
        }
        val seconds = (a.last() - a.first()) / 1000.0
        val rate = if (seconds > 0.0) (received - 1) / seconds else 0.0
        val seq = session.seq
        val missing: Int? = when {
            seq == null || seq.size != received || counterModulo < 2 -> null
            else -> {
                var m = 0L
                for (i in 1 until received) {
                    val step = Math.floorMod(seq[i] - seq[i - 1], counterModulo)
                    m += if (step == 0) (counterModulo - 1).toLong() else (step - 1).toLong()
                }
                m.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
        }
        fun fail(reason: String) = CaptureCheck(seconds, received, rate, missing, false, reason)
        if (rate < SLOW_HZ) return fail(slowReason(rate))
        if (seconds < MIN_SECONDS) return fail(R_SHORT)
        if (abs(rate - NOMINAL_HZ) > RATE_TOLERANCE_HZ) return fail(rateReason(rate))
        if (seq == null) return fail(R_NO_COUNTER)
        if (missing == null) return fail(R_COUNTER_SIZE)
        if (missing > 0) return fail(missingReason(missing))
        if (maxGap > MAX_GAP_MS) return fail(R_GAP)
        return CaptureCheck(seconds, received, rate, 0, true, R_PASSED)
    }

    /** The gate passes when at least 3 sessions passed with at least 30 minutes in total. */
    fun gate(checks: List<CaptureCheck>): Boolean {
        val passed = checks.filter { it.passed }
        return passed.size >= GATE_SESSIONS && passed.sumOf { it.seconds } >= GATE_SECONDS
    }
}
