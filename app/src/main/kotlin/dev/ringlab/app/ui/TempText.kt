package dev.ringlab.app.ui

import dev.ringlab.app.science.MetricView
import java.util.Locale
import kotlin.math.abs

/**
 * Finger temperature as a value on a row: only the deviation from the user's
 * usual, always with its band; inside the band words and no number. The absolute skin estimate appears only in the
 * detail view and only with [ABSOLUTE_LABEL]. Pure; the sentences themselves stay ScienceText.temperature.
 */
object TempText {
    const val WITHIN = "within your usual"
    const val ABSOLUTE_LABEL = "finger skin estimate, uncalibrated"

    /** The band ScienceText.temperature uses for a night: the stored display band, else the 0.4 °C floor or the user's TE. */
    fun band(t: MetricView): Double = t.detail["band"]?.toDoubleOrNull() ?: maxOf(0.4, t.baseline?.te ?: 0.0)

    /** "within your usual" inside the band (no number); "+0.9 °C (±0.4)" outside it. */
    fun deviation(deviation: Double, band: Double): String {
        val b = maxOf(band, 0.0)
        if (abs(deviation) <= b) return WITHIN
        val sign = if (deviation > 0) "+" else "−"
        return "$sign${d1(abs(deviation))} °C (±${d1(b)})"
    }

    private fun d1(x: Double): String = String.format(Locale.ROOT, "%.1f", x)
}
