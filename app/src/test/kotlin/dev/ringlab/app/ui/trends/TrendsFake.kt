package dev.ringlab.app.ui.trends

import dev.ringlab.app.science.BaselineView
import dev.ringlab.app.science.CaptureCheckView
import dev.ringlab.app.science.ChangeView
import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.FlagStats
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.ImportReport
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.RecomputeReport
import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.science.TagEffectView
import dev.ringlab.app.science.TimingView
import dev.ringlab.app.science.UserProfile
import dev.ringlab.app.science.ValidationView
import dev.ringlab.app.science.WalkResult
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.ChangeTier
import dev.ringlab.core.science.Direction
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import java.time.ZoneId

/** A read-only ScienceFacade double for the trends models: every answer is a plain value the test sets. */
class TrendsFake(
    var temperature: Boolean = false,
    var gateList: List<GateView> = gates(have = 20),
    var nightOf: (LocalDate) -> NightReport = { night(it) },
    var dayOf: (LocalDate) -> DayReport = { day(it) },
    var changeOf: (String) -> ChangeView? = { null },
    var timingValue: TimingView = TimingView(null, 2, null, null, 5),
    var validationList: List<ValidationView> = emptyList(),
    var effects: List<TagEffectView> = emptyList(),
    var profileValue: UserProfile? = null,
    var calibration: StepCalibrationView = StepCalibrationView(false, null, null, null, mapOf("slow" to 1)),
    var shares: Map<String, Double>? = mapOf("hr" to 0.12, "steps" to 0.0, "skin_temp_c" to 0.4),
    var failing: Boolean = false,
) : ScienceFacade {
    val nightsAsked = mutableListOf<Int>()
    var dayCalls = 0

    private fun <T> read(value: () -> T): T {
        if (failing) throw IllegalStateException("store closed")
        return value()
    }

    override fun recompute(deviceId: Long, today: LocalDate, zone: ZoneId, days: Int) = RecomputeReport(days, 0, 0, 0)
    override fun recomputeIfStale(deviceId: Long, today: LocalDate, zone: ZoneId): RecomputeReport? = null
    override fun night(deviceId: Long, day: LocalDate): NightReport = read { nightOf(day) }
    override fun nights(deviceId: Long, lastDay: LocalDate, count: Int): List<NightReport> = read {
        nightsAsked += count
        (0 until count).map { nightOf(lastDay.minusDays(it.toLong())) }
    }
    override fun day(deviceId: Long, day: LocalDate): DayReport = read { dayCalls++; dayOf(day) }
    override fun change(deviceId: Long, metric: String, day: LocalDate): ChangeView? = read { changeOf(metric) }
    override fun timing(deviceId: Long, day: LocalDate): TimingView = read { timingValue }
    override fun gates(deviceId: Long): List<GateView> = read { gateList }
    override fun validations(deviceId: Long): List<ValidationView> = read { validationList }
    override fun tagEffects(deviceId: Long): List<TagEffectView> = read { effects }
    override fun captureCheck(deviceId: Long): CaptureCheckView = read {
        CaptureCheckView(2, 600.0, 1.0, false, "about 1.0 samples per second: too slow for beat timing (25 per second needed)")
    }
    override fun hasTemperature(deviceId: Long): Boolean = read { temperature }
    override fun flagStats(deviceId: Long) = FlagStats(0, 0, null)
    override fun setTag(day: LocalDate, tag: String, value: Double?, note: String?) = error("read-only")
    override fun removeTag(day: LocalDate, tag: String) = error("read-only")
    override fun tagsOn(day: LocalDate): List<Pair<String, Double?>> = emptyList()
    override fun addCountedWalk(deviceId: Long, pace: String, trueSteps: Int, ringBefore: Int, ringAfter: Int, beforeAgeS: Long?, afterAgeS: Long?): WalkResult =
        error("read-only")
    override fun stepCalibration(deviceId: Long): StepCalibrationView = read { calibration }
    override fun addReference(sourceDevice: String, sourceKind: String, metric: String, day: LocalDate, context: String, value: Double): Boolean =
        error("read-only")
    override fun importReferenceCsv(text: String): ImportReport = error("read-only")
    override fun references(): List<String> = emptyList()
    override fun setProfile(profile: UserProfile) = error("read-only")
    override fun profile(): UserProfile? = read { profileValue }
    override fun setFreeWeekdays(isoWeekdays: Set<Int>) = error("read-only")
    override fun resetBaseline(deviceId: Long, fromDay: LocalDate, reason: String) = error("read-only")
    override fun setExperimental(feature: String, on: Boolean) = error("read-only")
    override fun experimental(feature: String): Boolean = false
    override fun fallbackShares(deviceId: Long): Map<String, Double>? = read { shares }

    companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 12, 11)
        private const val LOCKED_REASON = "needs a 25 Hz raw capture; this app's raw stream delivers about 1 sample per second"

        /** The gates in the engine's own wording (Gates.evaluate). [have] = nights the resting-HR usual holds. */
        fun gates(have: Int, rawPassed: Boolean = false, temp: Boolean = false, sriPassed: Boolean = false): List<GateView> = listOf(
            GateView("raw_25hz", rawPassed, if (rawPassed) "raw capture checked" else "about 1 samples per second",
                "3 raw captures at 25 samples per second with no dropped samples, 30 minutes in all",
                "relative HRV; breathing rate and activation as experimental features"),
            GateView("trends_14_nights", have >= 14, "$have of 14 nights", "14 valid nights of resting heart rate", "deviations, trends and change text"),
            GateView("unusual_night_flags", have >= 30, "$have of 30 nights", "30 valid nights that are good enough for the calendar", "green, yellow and red calendar"),
            GateView("temperature_deviation", temp, if (temp) "16 of 14 nights" else "no temperature sensor on this ring",
                "a temperature sensor and 14 valid temperature nights", "nightly finger temperature deviation"),
            GateView("steps_calibrated", false, "1 of 3 paces", "counted walks of at least 200 steps at 3 paces that agree within ±3%", "grade B steps and context bands"),
            GateView("sleep_regularity", sriPassed, "2 days in a row", "7 days in a row with few gaps", "sleep regularity index"),
            GateView("social_jetlag", false, "5 nights in 28 (1 free, 4 work)", "14 nights in 28 with 2 free and 5 work nights", "social jetlag"),
        )

        fun baseline(state: BaselineState, nights: Int, median: Double? = 54.0, sd: Double? = 2.0) =
            BaselineView(state, nights, if (state == BaselineState.NONE) null else median, if (state == BaselineState.NONE) null else sd, 1.0, null, null)

        private fun locked(day: LocalDate, metric: String) = MetricView(metric, day, MetricStatus.LOCKED, reason = LOCKED_REASON)

        /** A finished night with a sleep window 23:30–07:00 and a resting heart rate. */
        fun night(
            day: LocalDate, rhr: Double = 55.0, grade: Grade = Grade.B, base: BaselineView = baseline(BaselineState.NONE, 9),
            flag: NightFlag = NightFlag.LEARNING, annotation: String? = null, temp: Boolean = false,
            provisional: Boolean = false, gaps: List<Pair<String, String>> = emptyList(),
        ): NightReport {
            val prov = if (provisional) mapOf("provisional" to "true") else emptyMap()
            return NightReport(
                day, hasData = true,
                window = MetricView(
                    Metrics.SLEEP_TIB, day, if (provisional) MetricStatus.INSUFFICIENT else MetricStatus.OK, value = 450.0,
                    provenance = Provenance.RING_REPORTED, grade = Grade.B, baseline = if (provisional) null else base.copy(median = base.median?.let { 440.0 }, robustSd = base.robustSd?.let { 25.0 }),
                    detail = mapOf("onset" to "23:30", "wake" to "07:00", "onsetUnc" to "30", "wakeUnc" to "30", "source" to "app", "gapMin" to "0") + prov,
                ),
                asleep = if (provisional) null else MetricView(Metrics.SLEEP_ASLEEP, day, MetricStatus.OK, value = 420.0, value2 = 335.0,
                    provenance = Provenance.RING_REPORTED, grade = Grade.C),
                rhr = MetricView(
                    Metrics.RHR, day, if (provisional) MetricStatus.INSUFFICIENT else MetricStatus.OK, value = rhr, n = 61, coverage = 61.0 / 82,
                    provenance = Provenance.RING_REPORTED, grade = grade, baseline = if (provisional) null else base, detail = prov,
                ),
                temp = if (!temp) null else MetricView(
                    Metrics.TEMP, day, MetricStatus.OK, value = 33.4, provenance = Provenance.RING_REPORTED, grade = Grade.C,
                    baseline = BaselineView(BaselineState.ESTABLISHED, 30, 33.0, 0.2, 0.1, 0.4, 2.0), detail = mapOf("band" to "0.4"),
                ),
                hrv = locked(day, Metrics.LN_RMSSD), breathing = locked(day, Metrics.BREATHING),
                flag = flag, flagDetail = listOfNotNull(annotation?.let { "annotation" to it }).toMap() + ("usualNights" to base.nights.toString()),
                tags = if (annotation != null) listOf("vaccination") else emptyList(), gapsText = gaps,
            )
        }

        /** A computed night without data: the engine stores a NO_DATA sleep row. */
        fun gapNight(day: LocalDate) = NightReport(
            day, hasData = false, window = MetricView(Metrics.SLEEP_TIB, day, MetricStatus.NO_DATA, reason = "no sleep window"),
            asleep = null, rhr = null, temp = null, hrv = locked(day, Metrics.LN_RMSSD), breathing = locked(day, Metrics.BREATHING),
            flag = NightFlag.NO_DATA, flagDetail = emptyMap(), tags = emptyList(), gapsText = emptyList(),
        )

        /** A night with no nightly row at all: not worked out yet, or before the ring was first synced. */
        fun unknownNight(day: LocalDate) = gapNight(day).copy(window = null, flag = NightFlag.LEARNING)

        /** A night with data but no reliable resting heart rate. */
        fun weakNight(day: LocalDate) = night(day).let {
            it.copy(rhr = it.rhr!!.copy(status = MetricStatus.INSUFFICIENT, value = null, n = 4, baseline = null))
        }

        fun day(
            day: LocalDate, steps: Double? = 6200.0, calibrated: Double? = null, energy: Double? = 2100.0,
            base: BaselineView? = null,
        ): DayReport {
            val today = day == TODAY
            val status = if (today) MetricStatus.INSUFFICIENT else MetricStatus.OK
            return DayReport(
                day, 90, 5, 52.0, 120.0, 68.0,
                steps = steps?.let {
                    MetricView(Metrics.STEPS, day, status, value = it, value2 = calibrated, provenance = Provenance.RING_REPORTED,
                        grade = if (calibrated != null) Grade.B else Grade.C, baseline = if (today) null else base)
                },
                energy = energy?.let {
                    MetricView(Metrics.ENERGY, day, status, value = if (today) null else it, value2 = 300.0, provenance = Provenance.RING_REPORTED,
                        grade = Grade.C, detail = mapOf("resting" to "1650", "active" to "300"))
                },
                gaps = emptyList(), soFar = today, gapHoursDaytime = 0.0,
            )
        }

        fun change(
            metric: String, mean: Double? = 55.0, delta: Double? = 1.0, tier: ChangeTier = ChangeTier.NONE,
            direction: Direction = Direction.SAME, beyond: Int = 0, provisional: Boolean = false, mayMessage: Boolean = false,
            blockedBy: String? = null, spread: Double? = 2.0,
        ) = ChangeView(metric, TODAY, if (mean == null) 2 else 7, mean, delta, tier, direction, beyond, provisional, mayMessage, blockedBy, spread)

        /** What the engine returns while the usual is being learned. */
        fun learningChange(metric: String) = change(metric, mean = null, delta = null, blockedBy = "learning", spread = null)
    }
}
