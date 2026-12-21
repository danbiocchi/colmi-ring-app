package dev.ringlab.app.ui.trends

import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.trends.TrendsFake.Companion.TODAY
import dev.ringlab.app.ui.trends.TrendsFake.Companion.baseline
import dev.ringlab.app.ui.trends.TrendsFake.Companion.night
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.Metrics
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * MetricTrendMidSleepTest: the middle-of-sleep screen has no usual of its own. The night's window carries
 * the time-in-bed baseline (a duration, 440 min); it must never be printed as a clock time ("07:20") or as a usual.
 */
class MetricTrendMidSleepTest {
    @Test
    fun aDurationBaselineIsNeverPrintedAsAClockTime() {
        val f = TrendsFake(nightOf = { night(it, base = baseline(BaselineState.ESTABLISHED, 40)) })
        val v = MetricTrendModel.build(f, 1L, TODAY, Metrics.SLEEP_MID, TrendRange.WEEKS_4)
        saidAll(v.allText())
        assertNull(v.usualLine)
        assertNull(v.band)
        assertFalse(v.allText().any { "07:20" in it }, "${v.allText()}")
        assertFalse(v.allText().any { "your usual" in it }, "${v.allText()}")
    }
}
