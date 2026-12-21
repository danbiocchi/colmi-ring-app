package dev.ringlab.app.ui.nights

import dev.ringlab.app.science.BaselineView
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.ui.FakeScience
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import java.time.LocalDate

/** Night reports as the engine hands them out, for the model tests of this package. */
object NightsFixture {
    /** A Saturday. */
    val today: LocalDate = FakeScience.TODAY

    private const val LOCKED = "needs a 25 Hz raw capture; this app's raw stream delivers about 1 sample per second"

    private fun locked(metric: String, day: LocalDate) = MetricView(metric, day, MetricStatus.LOCKED, reason = LOCKED)

    val settled = BaselineView(BaselineState.ESTABLISHED, 40, 54.0, 2.0, 1.0, 5.0, 2.5)

    fun night(
        day: LocalDate,
        flag: NightFlag = NightFlag.GREEN,
        detail: Map<String, String> = mapOf("rhrDelta" to "0.6", "baselineNights" to "40", "usualNights" to "40", "needNights" to "30"),
        tags: List<String> = emptyList(),
        gaps: List<Pair<String, String>> = emptyList(),
        rhr: MetricView? = MetricView(
            Metrics.RHR, day, MetricStatus.OK, value = 59.0, value2 = 55.0, n = 61, coverage = 61.0 / 82,
            provenance = Provenance.RING_REPORTED, grade = Grade.B, baseline = settled,
        ),
        temp: MetricView? = MetricView(
            Metrics.TEMP, day, MetricStatus.OK, value = 33.9, provenance = Provenance.RING_REPORTED, grade = Grade.C,
            baseline = BaselineView(BaselineState.ESTABLISHED, 30, 33.0, 0.2, 0.1, 0.9, 4.0), detail = mapOf("band" to "0.4"),
        ),
        windowDetail: Map<String, String> = mapOf(
            "onset" to "00:55", "wake" to "07:45", "onsetUnc" to "30", "wakeUnc" to "30", "source" to "app+vendor_hint", "gapMin" to "0",
        ),
    ) = NightReport(
        day, hasData = true,
        window = MetricView(
            Metrics.SLEEP_TIB, day, MetricStatus.OK, value = 410.0, provenance = Provenance.RING_REPORTED, grade = Grade.B,
            detail = windowDetail, baseline = BaselineView(BaselineState.ESTABLISHED, 40, 430.0, 25.0, null, -20.0, -0.8),
        ),
        asleep = MetricView(Metrics.SLEEP_ASLEEP, day, MetricStatus.OK, value = 400.0, value2 = 340.0, provenance = Provenance.RING_REPORTED, grade = Grade.C),
        rhr = rhr, temp = temp,
        hrv = locked(Metrics.LN_RMSSD, day), breathing = locked(Metrics.BREATHING, day),
        flag = flag, flagDetail = detail, tags = tags, gapsText = gaps,
    )

    /** A worked-out night that holds no data: the engine stores a NO_DATA sleep row. */
    fun gapNight(day: LocalDate, gaps: List<Pair<String, String>> = listOf("23:10" to "03:40")) = night(day, NightFlag.NO_DATA, gaps = gaps).copy(
        hasData = false, window = MetricView(Metrics.SLEEP_TIB, day, MetricStatus.NO_DATA, reason = "no sleep window"),
        asleep = null, rhr = null, temp = null, flagDetail = emptyMap(),
    )

    /** No nightly row stored yet. */
    fun notWorkedOut(day: LocalDate) = night(day, NightFlag.LEARNING).copy(
        hasData = false, window = null, asleep = null, rhr = null, temp = null, flagDetail = emptyMap(),
    )

    fun delta(d: String, extra: Map<String, String> = emptyMap()) =
        mapOf("rhrDelta" to d, "baselineNights" to "40", "usualNights" to "40", "needNights" to "30") + extra
}
