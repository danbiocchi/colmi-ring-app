package dev.ringlab.app.ui.home

import dev.ringlab.app.MemoryExtraStore
import dev.ringlab.app.science.BaselineView
import dev.ringlab.app.science.ChangeView
import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.ui.FakeScience
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.ChangeTier
import dev.ringlab.core.science.Direction
import dev.ringlab.core.science.Gates
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/** A facade double whose gates, day and failures can be set per test; everything else is [FakeScience]. */
class HomeScience(
    val base: FakeScience,
    var gateList: List<GateView>,
    var dayOf: ((LocalDate) -> DayReport)? = null,
    var failNight: Boolean = false,
) : ScienceFacade by base {
    override fun gates(deviceId: Long): List<GateView> = gateList
    override fun day(deviceId: Long, day: LocalDate): DayReport = dayOf?.invoke(day) ?: base.day(deviceId, day)
    override fun night(deviceId: Long, day: LocalDate): NightReport =
        if (failNight) throw IllegalStateException("engine failed") else base.night(deviceId, day)
}

object HomeFixtures {
    val TODAY: LocalDate = FakeScience.TODAY // Sat 5 Dec 2026
    val NOW: LocalDateTime = TODAY.atTime(9, 30)
    val ZONE: ZoneOffset = ZoneOffset.ofHours(1)

    private val locked = MetricView(Metrics.LN_RMSSD, TODAY, MetricStatus.LOCKED, reason = "locked")

    val WINDOW_DETAIL = mapOf(
        "onset" to "00:55", "wake" to "07:45", "onsetUnc" to "30", "wakeUnc" to "30", "source" to "app+vendor_hint", "gapMin" to "0",
    )

    fun window(day: LocalDate, detail: Map<String, String> = WINDOW_DETAIL) = MetricView(
        Metrics.SLEEP_TIB, day, MetricStatus.OK, value = 410.0, provenance = Provenance.RING_REPORTED, grade = Grade.B, detail = detail,
    )

    fun rhr(
        day: LocalDate, value: Double = 54.0, grade: Grade = Grade.B,
        baseline: BaselineView? = BaselineView(BaselineState.NONE, 6, null, null, null, null, null),
    ) = MetricView(
        Metrics.RHR, day, MetricStatus.OK, value = value, value2 = 51.0, n = 61, coverage = 61.0 / 82,
        provenance = Provenance.RING_REPORTED, grade = grade, baseline = baseline,
    )

    val USUAL = BaselineView(BaselineState.ESTABLISHED, 30, 54.0, 2.0, 1.0, 0.0, 0.0)

    fun night(
        day: LocalDate, flag: NightFlag = NightFlag.LEARNING, rhr: MetricView? = rhr(day),
        window: MetricView? = window(day), gaps: List<Pair<String, String>> = emptyList(), hasData: Boolean = true,
    ) = NightReport(
        day, hasData, window = window,
        asleep = if (!hasData) null else MetricView(Metrics.SLEEP_ASLEEP, day, MetricStatus.OK, value = 420.0, value2 = 335.0, grade = Grade.C),
        rhr = if (!hasData) null else rhr, temp = null, hrv = locked, breathing = locked.copy(metric = Metrics.BREATHING),
        flag = flag, flagDetail = mapOf("usualNights" to "6"), tags = emptyList(), gapsText = gaps,
    )

    /** A computed night without data: the engine stores a NO_DATA sleep row. */
    fun gapNight(day: LocalDate) = night(
        day, NightFlag.NO_DATA, window = MetricView(Metrics.SLEEP_TIB, day, MetricStatus.NO_DATA, reason = "no sleep window"), hasData = false,
    )

    /** No nightly row stored yet. */
    fun notWorkedOut(day: LocalDate) = night(day, window = null, hasData = false)

    fun gates(trendsHave: Int = 6, flagsPassed: Boolean = false) = listOf(
        GateView(Gates.RAW_25HZ, false, "no raw capture checked yet", "3 raw captures", "relative HRV"),
        GateView(Gates.TRENDS, trendsHave >= 14, "$trendsHave of 14 nights", "14 valid nights of resting heart rate", "trends"),
        GateView(Gates.NIGHT_FLAGS, flagsPassed, "${if (flagsPassed) 30 else trendsHave} of 30 nights", "30 valid nights", "the calendar"),
    )

    fun change(
        tier: ChangeTier = ChangeTier.NONE, mean: Double? = 55.0, delta: Double? = 1.0, direction: Direction = Direction.ABOVE,
        beyond: Int = 0, provisional: Boolean = false, mayMessage: Boolean = false,
    ) = ChangeView(Metrics.RHR, TODAY, 7, mean, delta, tier, direction, beyond, provisional, mayMessage, usualSpread = 2.0)

    fun steps(day: LocalDate, value: Double? = 6200.0, calibrated: Double? = null, grade: Grade = Grade.C, soFar: Boolean = true) = DayReport(
        day, 90, 0, 52.0, 120.0, 68.0,
        steps = value?.let {
            MetricView(Metrics.STEPS, day, if (soFar) MetricStatus.INSUFFICIENT else MetricStatus.OK, value = it, value2 = calibrated, grade = grade)
        },
        energy = null, gaps = emptyList(), soFar = soFar,
    )

    val CALIBRATED = StepCalibrationView(true, 1.05, 1.03, 1.06, mapOf("slow" to 1, "normal" to 1, "brisk" to 1), pacesAgree = true)

    class World(val science: HomeScience, val store: MemoryExtraStore, val deviceId: Long) {
        fun sources(
            now: LocalDateTime = NOW, lastSync: LocalDateTime? = NOW.minusMinutes(18), atRisk: List<String> = emptyList(),
        ) = ScreenSources(science, store, store, deviceId, now, ZONE, lastSync, atRisk, store.devices())
    }

    fun world(
        nightOf: (LocalDate) -> NightReport = { night(it) },
        gates: List<GateView> = gates(),
        change: ChangeView? = null,
        dayOf: ((LocalDate) -> DayReport)? = null,
        tags: Map<LocalDate, List<Pair<String, Double?>>> = emptyMap(),
        calibration: StepCalibrationView? = null,
    ): World {
        val store = MemoryExtraStore()
        val id = store.upsertDevice("AA:BB:CC:DD:E0:07", "R09_TEST", "R09", null, null)
        val base = FakeScience(nightOf = nightOf, change = { if (it == Metrics.RHR) change else null }, tags = tags)
        if (calibration != null) base.calibration = calibration
        return World(HomeScience(base, gates, dayOf), store, id)
    }

    /** Every text of the model through the claims lint. */
    fun saidAll(m: HomeModel) {
        said(m.date)
        when (val n = m.lastNight) {
            is LastNight.Window -> {
                said(n.inBed)
                said(n.windowLine)
                n.badge?.let { said(it) }
                n.edgeLines.forEach { said(it) }
                n.gapLines.forEach { said(it) }
                n.asleepLine?.let { said(it) }
                n.asleepBadge?.let { said(it) }
                n.allText().forEach { said(it) }
            }
            is LastNight.Empty -> {
                said(n.title)
                said(n.body)
                n.gapLines.forEach { said(it) }
            }
        }
        m.learning?.let {
            said(it.title)
            said(it.body)
        }
        said(m.restingHr.value)
        m.restingHr.unit?.let { said(it) }
        m.restingHr.lines.forEach { said(it) }
        m.restingHr.badge?.let { said(it) }
        said(m.steps.overline)
        said(m.steps.value)
        m.steps.lines.forEach { said(it) }
        m.steps.asOf?.let { said(it) }
        m.steps.walkLink?.let { said(it) }
        m.steps.badge?.let { said(it) }
        m.greyed?.let {
            said(it.overline)
            said(it.title)
            said(it.text)
        }
        said(m.sync.title)
        m.sync.riskLine?.let { said(it) }
        m.unusual?.let { u ->
            said(u.overline)
            said(u.headline)
            said(u.numbers)
            u.nightly?.let { said(it) }
            u.reasons?.let { said(it) }
            u.tags.forEach { said(it) }
        }
        m.quietLine?.let { said(it) }
    }
}
