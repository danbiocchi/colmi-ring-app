package dev.ringlab.app.ui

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
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidAll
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A ScienceFacade double: plain values, records user actions. */
class FakeScience(
    var temperature: Boolean = true,
    var flagsPassed: Boolean = false,
    var rawPassed: Boolean = false,
    var change: (String) -> ChangeView? = { null },
    var nightOf: (LocalDate) -> NightReport,
    var profileValue: UserProfile? = null,
    var calibration: StepCalibrationView = StepCalibrationView(false, null, null, null, mapOf("slow" to 1)),
    var tags: Map<LocalDate, List<Pair<String, Double?>>> = emptyMap(),
    var validationList: List<ValidationView> = emptyList(),
    var effects: List<TagEffectView> = emptyList(),
) : ScienceFacade {
    val actions = mutableListOf<String>()
    var dbCalls = 0

    private fun call() { dbCalls++ }

    override fun recompute(deviceId: Long, today: LocalDate, zone: ZoneId, days: Int) = RecomputeReport(days, 0, 0, 0).also { call() }
    override fun recomputeIfStale(deviceId: Long, today: LocalDate, zone: ZoneId): RecomputeReport? { call(); return null }
    override fun night(deviceId: Long, day: LocalDate): NightReport { call(); return nightOf(day) }
    override fun nights(deviceId: Long, lastDay: LocalDate, count: Int): List<NightReport> {
        call(); return (0 until count).map { nightOf(lastDay.minusDays(it.toLong())) }
    }
    override fun day(deviceId: Long, day: LocalDate): DayReport {
        call()
        val today = day == TODAY
        val steps = MetricView(Metrics.STEPS, day, if (today) MetricStatus.INSUFFICIENT else MetricStatus.OK, value = 6200.0, grade = Grade.C)
        val energy = MetricView(Metrics.ENERGY, day, steps.status, value = 2100.0, value2 = 300.0, grade = Grade.C)
        return DayReport(day, 90, 5, 52.0, 120.0, 68.0, steps, energy, emptyList(), soFar = today, gapHoursDaytime = if (today) 1.0 else 0.0)
    }
    override fun change(deviceId: Long, metric: String, day: LocalDate): ChangeView? { call(); return change(metric) }
    override fun timing(deviceId: Long, day: LocalDate) = TimingView(null, 0, null, null, 5).also { call() }
    override fun gates(deviceId: Long): List<GateView> {
        call()
        return listOf(
            GateView("raw_25hz", rawPassed, "no session passed", "3 sessions of 5 min at 25 Hz", "relative HRV"),
            GateView("trends_14_nights", true, "20 nights", "14 nights", "trends"),
            GateView("unusual_night_flags", flagsPassed, "20 nights", "30 nights", "the calendar colours"),
            GateView("temperature_deviation", temperature, if (temperature) "16 nights" else "no sensor", "a sensor and 14 nights", "nightly deviation"),
            GateView("temperature_validated", false, "no logger nights", "7 logger nights within 0.4 C", "grade B"),
            GateView("steps_calibrated", false, "1 pace", "3 paces that agree", "grade B"),
            GateView("sleep_regularity", false, "2 days in a row", "7 days in a row with few gaps", "sleep regularity"),
            GateView("social_jetlag", false, "5 nights", "14 nights with 2 free and 5 work nights", "social jetlag"),
        )
    }
    override fun validations(deviceId: Long) = validationList.also { call() }
    override fun tagEffects(deviceId: Long) = effects.also { call() }
    override fun captureCheck(deviceId: Long) =
        CaptureCheckView(2, 600.0, 1.0, false, "about 1.0 samples per second: too slow for beat timing (25 per second needed)").also { call() }
    override fun hasTemperature(deviceId: Long) = temperature.also { call() }
    override fun flagStats(deviceId: Long) = FlagStats(9, 6, TODAY.minusDays(40)).also { call() }
    override fun setTag(day: LocalDate, tag: String, value: Double?, note: String?) { actions += "setTag $day $tag $value" }
    override fun removeTag(day: LocalDate, tag: String) { actions += "removeTag $day $tag" }
    override fun tagsOn(day: LocalDate) = (tags[day] ?: emptyList()).also { call() }
    override fun addCountedWalk(deviceId: Long, pace: String, trueSteps: Int, ringBefore: Int, ringAfter: Int, beforeAgeS: Long?, afterAgeS: Long?) =
        WalkResult(true, (ringAfter - ringBefore).toDouble() / trueSteps, null, calibration)
    override fun stepCalibration(deviceId: Long) = calibration.also { call() }
    override fun addReference(sourceDevice: String, sourceKind: String, metric: String, day: LocalDate, context: String, value: Double) = true
    override fun importReferenceCsv(text: String) = ImportReport(0, 0, emptyList())
    override fun references() = listOf("Polar H10").also { call() }
    override fun setProfile(profile: UserProfile) { profileValue = profile }
    override fun profile() = profileValue.also { call() }
    override fun setFreeWeekdays(isoWeekdays: Set<Int>) {}
    override fun resetBaseline(deviceId: Long, fromDay: LocalDate, reason: String) {}
    override fun setExperimental(feature: String, on: Boolean) {}
    override fun experimental(feature: String) = false.also { call() }

    companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 12, 5)
    }
}

class HealthModelTest {
    private val today = FakeScience.TODAY
    private val locked = MetricView(Metrics.LN_RMSSD, today, MetricStatus.LOCKED, reason = "needs a 25 Hz raw capture; this app's raw stream delivers about 1 sample per second")

    private fun night(day: LocalDate, flag: NightFlag = NightFlag.LEARNING, temp: Boolean = true, hasData: Boolean = true, tags: List<String> = emptyList(), detail: Map<String, String> = emptyMap()) = NightReport(
        day, hasData,
        window = if (!hasData) null else MetricView(
            Metrics.SLEEP_TIB, day, MetricStatus.OK, value = 410.0, provenance = Provenance.RING_REPORTED, grade = Grade.B,
            detail = mapOf("onset" to "00:55", "wake" to "07:45", "onsetUnc" to "30", "wakeUnc" to "30", "source" to "app+vendor_hint", "gapMin" to "0"),
        ),
        asleep = if (!hasData) null else MetricView(Metrics.SLEEP_ASLEEP, day, MetricStatus.OK, value = 420.0, value2 = 335.0, grade = Grade.C),
        rhr = if (!hasData) null else MetricView(
            Metrics.RHR, day, MetricStatus.OK, value = 54.0, value2 = 51.0, n = 61, coverage = 61.0 / 82,
            provenance = Provenance.RING_REPORTED, grade = Grade.B,
            baseline = BaselineView(BaselineState.NONE, 6, null, null, null, null, null),
        ),
        temp = if (!temp || !hasData) null else MetricView(
            Metrics.TEMP, day, MetricStatus.OK, value = 33.4, grade = Grade.C,
            baseline = BaselineView(BaselineState.PROVISIONAL, 16, 33.0, 0.2, 0.1, 0.9, 4.0), detail = mapOf("oneBucket" to "true"),
        ),
        hrv = locked, breathing = locked.copy(metric = Metrics.BREATHING),
        flag = flag, flagDetail = detail, tags = tags,
        gapsText = if (hasData) listOf("02:10" to "03:40") else emptyList(),
    )

    /** A computed night without data: the engine stores a NO_DATA sleep row (window present, status NO_DATA). */
    private fun gapNight(day: LocalDate, flag: NightFlag = NightFlag.LEARNING) =
        night(day, flag, hasData = false).copy(window = MetricView(Metrics.SLEEP_TIB, day, MetricStatus.NO_DATA, reason = "no sleep window"))

    private fun fake(temp: Boolean = true) = FakeScience(temperature = temp, nightOf = { night(it, temp = temp) })

    @Test
    fun cardModelsFromAFakeFacadeAndEverySentencePassesTheLint() {
        val f = fake()
        f.tags = mapOf(today to listOf("alcohol" to 3.0))
        f.change = { m -> if (m == Metrics.RHR) ChangeView(m, today, 7, 57.0, 3.0, ChangeTier.LIKELY, Direction.ABOVE, 2, false, true) else null }
        f.effects = listOf(TagEffectView("alcohol", Metrics.RHR, 6, 31, 3.2, 2.1, 4.9, true), TagEffectView("travel", Metrics.RHR, 5, 31, 1.0, -1.0, 3.0, false))
        val h = HealthModel.build(f, 1, today, "Ring step total today: 4,210 (stored 3 min ago)", 4210)
        saidAll(h.allText())

        assertTrue(h.ready)
        assertTrue(h.lastNight.any { it.startsWith("Sleep: in bed ~00:55–07:45 ±30 min") }, "${h.lastNight}")
        assertTrue(h.lastNight.any { it.startsWith("Time asleep: asleep ~5 h 35–6 h 50 (within this window) ○") }, "${h.lastNight}")
        assertTrue(
            h.lastNight.any { it == "Resting heart rate: ~54 bpm (61 of 82 expected readings) · learning your usual: 6 of 14 nights · Not validated on this ring" },
            "${h.lastNight}",
        )
        assertTrue(
            h.lastNight.any { it.startsWith("Finger temperature: 0.9 °C above your usual (±0.4); coarse: one 0.8 °C step (provisional, 16 nights) ○") },
            "${h.lastNight}",
        )
        assertTrue(h.lastNight.contains("Tags: alcohol (3 drinks)"))
        assertTrue(h.lastNight.any { it.startsWith("no readings 02:10–03:40") })

        val rhrTrend = h.trends.single { it.startsWith("Resting heart rate:") }
        assertTrue("likely above your usual for 2 nights" in rhrTrend, rhrTrend)
        assertTrue("You tagged alcohol in the last 3 days" in rhrTrend, rhrTrend)

        assertEquals(HealthModel.CALENDAR_DAYS, h.calendar.size)
        assertTrue(h.explainer.contains("So far 9 of your nights were yellow or red. Of these, 6 have a tag."))
        assertEquals(ScienceText.UNUSUAL_EXPLAINER, h.explainer.first())

        assertTrue(h.steps.any { it.startsWith("Today: ~6,200 steps ○ so far") }, "${h.steps}")
        assertTrue(h.steps.contains("Yesterday: ${ScienceText.PROFILE_PROMPT}"))
        assertFalse(h.steps.contains(ScienceText.STEPS_CONTEXT)) // only next to calibrated steps

        assertEquals(1, h.tagEffects.count { it.startsWith("On nights you tagged") })
        assertTrue(h.tagEffects.contains("1 of 2 comparisons shown."))

        assertTrue(h.locked.any { it.startsWith("HRV: Locked: needs a 25 Hz raw capture") })
        assertTrue(h.locked.any { it.startsWith("Breathing rate: Locked:") })
        assertTrue(h.experimental.none { it.enabled }) // toggles disabled while raw_25hz is locked
        assertEquals(HealthModel.CANNOT, h.cannot)
        assertEquals(4210, h.calibration.todaySteps)
        assertTrue(h.calibration.hasTemperature)
    }

    @Test
    fun anR12LikeDeviceShowsNoTemperatureAnywhere() {
        val f = fake(temp = false)
        f.validationList = listOf(ValidationView(Metrics.TEMP, "logger", "logger", true, 7, 0.0, -0.3, 0.3, null, null, null, true, true))
        val h = HealthModel.build(f, 2, today)
        saidAll(h.allText())
        for (line in h.allText()) assertFalse("temperature" in line.lowercase(), "temperature shown for a ring without a sensor: $line")
        assertFalse(h.calibration.hasTemperature)
    }

    @Test
    fun noMessageWhileProvisionalOrGradeC() {
        val f = fake()
        f.change = { m ->
            when (m) {
                Metrics.RHR -> ChangeView(m, today, 7, 58.0, 4.0, ChangeTier.VERY_LIKELY, Direction.ABOVE, 3, true, false, "provisional")
                Metrics.TEMP -> ChangeView(m, today, 7, 33.8, 0.8, ChangeTier.VERY_LIKELY, Direction.ABOVE, 3, false, true)
                Metrics.STEPS -> ChangeView(m, today, 6, 9000.0, 2500.0, ChangeTier.VERY_LIKELY, Direction.ABOVE, 3, false, true)
                else -> null
            }
        }
        val h = HealthModel.build(f, 1, today)
        saidAll(h.trends)
        assertTrue(h.trends.single { it.startsWith("Resting heart rate:") }.endsWith("too early to say"), "${h.trends}")
        assertTrue(h.trends.single { it.startsWith("Finger temperature:") }.endsWith("trend only"), "${h.trends}")
        assertTrue(h.trends.single { it.startsWith("Steps:") }.endsWith("trend only"), "${h.trends}") // not calibrated: grade C
        assertTrue(h.trends.none { "check your tags" in it })
    }

    @Test
    fun calendarCellsGreyUntilTheGateThenColoursAnnotatedNeverColoured() {
        val red = night(today, NightFlag.RED, detail = mapOf("rhrDelta" to "4.6"))
        val learning = HealthModel.cell(red, colours = false)
        assertEquals(CellColor.NONE, learning.color)
        assertEquals("·", learning.symbol)
        val coloured = HealthModel.cell(red, colours = true)
        assertEquals(CellColor.RED, coloured.color)
        saidAll(coloured.detail)
        assertTrue(coloured.detail.contains("+5 bpm vs your usual"), "${coloured.detail}")
        // benign reasons first, never a disease word
        assertTrue(coloured.detail.any { it.startsWith("Common ordinary causes: alcohol") })
        val ill = HealthModel.cell(night(today, NightFlag.ANNOTATED, tags = listOf("illness"), detail = mapOf("annotation" to "after illness tag of 2026-12-03", "rhrDelta" to "6")), colours = true)
        assertEquals(CellColor.NONE, ill.color)
        assertEquals("◆", ill.symbol)
        saidAll(ill.detail)
        val gap = HealthModel.cell(gapNight(today, NightFlag.NO_DATA), colours = true)
        assertTrue(gap.detail.contains(ScienceText.GAP_NIGHT))
        // no nightly row stored yet: not worked out, never "no data"
        val notYet = HealthModel.cell(night(today, NightFlag.NO_DATA, hasData = false), colours = true)
        assertTrue(notYet.detail.contains(ScienceText.NOT_WORKED_OUT_SHORT), "${notYet.detail}")
        assertFalse(notYet.detail.contains(ScienceText.GAP_NIGHT))
        val learn = HealthModel.cell(night(today, NightFlag.LEARNING, detail = mapOf("baselineNights" to "12", "needNights" to "30")), colours = false)
        assertTrue(learn.detail.contains("learning: 12 of 30 nights"), "${learn.detail}")
    }

    @Test
    fun aGapNightIsShownAsNoDataNeverAsWake() {
        val f = FakeScience(nightOf = { gapNight(it) })
        val h = HealthModel.build(f, 1, today)
        saidAll(h.lastNight)
        assertEquals(ScienceText.GAP_NIGHT, h.lastNight.first())
        for (line in h.lastNight) assertFalse("awake" in line.lowercase() || "wake time" in line.lowercase(), line)
    }

    @Test
    fun aFacadeThatIsNotBuiltYetGivesOneLinePerCardNotACrash() {
        val broken = object : ScienceFacade by FakeScience(nightOf = { throw NotImplementedError() }) {
            override fun gates(deviceId: Long): List<GateView> = throw IllegalStateException("store closed")
        }
        val h = HealthModel.build(broken, 1, today)
        assertTrue(h.ready)
        assertTrue(h.lastNight.single().contains("not available yet"))
        saidAll(h.allText())
    }

    @Test
    fun calibratedStepsGetTheContextAndProfileGivesTheEnergyLine() {
        val f = fake()
        f.calibration = StepCalibrationView(true, 1.12, 1.10, 1.14, mapOf("slow" to 2, "normal" to 1, "brisk" to 1), pacesAgree = true)
        f.profileValue = UserProfile(true, 1988, 180, 78.5)
        val h = HealthModel.build(f, 1, today)
        saidAll(h.steps)
        assertTrue(h.steps.contains(ScienceText.STEPS_CONTEXT))
        assertTrue(h.steps.any { it.startsWith("Yesterday: Estimated energy use: ~2,100 kcal") }, "${h.steps}")
        assertEquals(said(ScienceText.stepCalibration(f.calibration)), h.calibration.stepCalibration)
    }

    @Test
    fun tagTexts() {
        assertEquals("vaccination (dose 2)", said(HealthModel.tagText("vaccination", 2.0)))
        assertEquals("felt stress (4 of 5)", said(HealthModel.tagText("felt_stress", 4.0)))
        assertEquals("hot room", said(HealthModel.tagText("hot_room", null)))
    }

    @Test
    fun aPastNightsTagIsTickedAndRemovable() {
        val f = fake()
        val past = today.minusDays(3)
        f.tags = mapOf(past to listOf("illness" to null), today to listOf("alcohol" to 2.0))
        val h = HealthModel.build(f, 1, today)
        // The editor ticks from the typed night's entry: a ticked tag is removed by its tap, not set again.
        assertEquals(listOf("illness" to null), h.tagsByDay[past])
        assertEquals(listOf("alcohol" to 2.0), h.tagsByDay[today])
        assertEquals(listOf("alcohol" to 2.0), h.nightTags)
        assertEquals(null, h.tagsByDay[today.minusDays(4)])
        // the view holds exactly the calendar's 35 nights
        f.tags = mapOf(today.minusDays(HealthModel.CALENDAR_DAYS.toLong()) to listOf("travel" to null), today.minusDays(34) to listOf("travel" to null))
        val h2 = HealthModel.build(f, 1, today)
        assertEquals(setOf(today.minusDays(34)), h2.tagsByDay.keys)
    }

    @Test
    fun aNightWithoutAStoredRowIsNotWorkedOutYetNotNoData() {
        val f = FakeScience(nightOf = { night(it, hasData = false) }) // window == null: no nightly row
        val h = HealthModel.build(f, 1, today)
        saidAll(h.lastNight)
        assertEquals(ScienceText.NOT_WORKED_OUT, h.lastNight.first())
        assertTrue(h.lastNight.none { it == ScienceText.GAP_NIGHT })
    }

    @Test
    fun anInsufficientNightWithAThirtyNightUsualNeverSaysZeroNights() {
        val f = FakeScience(nightOf = { d ->
            val n = night(d, detail = mapOf("baselineNights" to "0", "usualNights" to "30", "needNights" to "30"))
            n.copy(rhr = MetricView(Metrics.RHR, d, MetricStatus.INSUFFICIENT, n = 8, reason = "too few readings"))
        })
        val h = HealthModel.build(f, 1, today)
        saidAll(h.lastNight)
        val line = h.lastNight.single { it.startsWith("Resting heart rate:") }
        assertFalse("0 of 14" in line, line)
        assertTrue("your usual holds 30 nights" in line, line)
        // under 14 nights the learning words keep the real count
        val few = FakeScience(nightOf = { d -> night(d, detail = mapOf("baselineNights" to "30", "usualNights" to "9")).copy(rhr = null) })
        assertTrue(HealthModel.build(few, 1, today).lastNight.any { "learning your usual: 9 of 14 nights" in it })
    }

    @Test
    fun calendarDetailUsesLabelsAndShowsTheElevatedRun() {
        val red = night(today, NightFlag.RED, detail = mapOf("rhrDelta" to "4.6", "corroborating" to "temp_nft", "elevatedRun" to "true"))
        val cell = HealthModel.cell(red, colours = true)
        saidAll(cell.detail)
        assertTrue(cell.detail.contains("moving the same way: finger temperature"), "${cell.detail}")
        assertTrue(cell.detail.none { "temp_nft" in it })
        assertTrue(cell.detail.contains("resting heart rate above your usual on at least 3 of the last 5 nights"), "${cell.detail}")
        val counted = HealthModel.cell(night(today, NightFlag.RED, detail = mapOf("elevatedNights" to "4")), colours = true)
        assertTrue(said(counted.detail.single { "last 5 nights" in it }).endsWith("on 4 of the last 5 nights"))
        assertTrue(HealthModel.cell(night(today, NightFlag.GREEN), colours = true).detail.none { "last 5 nights" in it })
    }

    @Test
    fun theDataHonestyCardDescribesTheFallbackShare() {
        val rows = listOf(
            dev.ringlab.app.data.StoredSample("hr", "2026-12-04T10:00:00Z", 300, 60.0, 60, provenance = Provenance.RING_REPORTED.key),
            dev.ringlab.app.data.StoredSample("hr", "2026-12-04T10:05:00Z", 300, 97.0, 60, provenance = Provenance.LIKELY_SUBSTITUTED.key),
            dev.ringlab.app.data.StoredSample("hr", "2026-12-04T10:10:00Z", 300, 61.0, 60, provenance = Provenance.RING_REPORTED.key),
            dev.ringlab.app.data.StoredSample("hr", "2026-12-04T10:15:00Z", 300, 62.0, 60, provenance = Provenance.RING_REPORTED.key),
            dev.ringlab.app.data.StoredSample("hr_live", "2026-12-04T10:15:00Z", 1, 0.0, 60, provenance = Provenance.LIKELY_SUBSTITUTED.key),
        )
        val shares = HealthModel.fallbackShares(rows)
        assertEquals(mapOf("hr" to 0.25), shares, "live readings are not listed")
        val f = fake()
        val h = HealthModel.build(f, 1, today, fallbackShares = shares)
        saidAll(h.honesty)
        assertTrue(h.honesty.contains("Heart rate (5-minute readings): 25%"), "${h.honesty}")
        assertTrue(h.allText().containsAll(h.honesty))
        for (line in h.honesty) assertFalse("score" in line.lowercase() || "quality" in line.lowercase(), line)
        assertEquals(emptyList(), HealthModel.build(f, 1, today).honesty, "no card without the shares")
        assertEquals(listOf("No readings stored in the last 14 days."), saidAll(HealthModel.honesty(emptyMap())))
        assertTrue(HealthModel.honesty(mapOf("skin_temp_c" to 0.1), hasTemp = false).none { "temperature" in it.lowercase() })
    }

    @Test
    fun aBaselineResetStartsAtTonightsWakeDate() {
        // daytime / evening: tonight wakes tomorrow
        assertEquals(today.plusDays(1), HealthModel.resetStartDay(today.atTime(12, 0), lastNightHasWindow = true))
        assertEquals(today.plusDays(1), HealthModel.resetStartDay(today.atTime(22, 30), lastNightHasWindow = false))
        // 00:30, new finger, not slept yet: the night to come wakes today
        assertEquals(today, HealthModel.resetStartDay(today.atTime(0, 30), lastNightHasWindow = false))
        // 03:00 after a night already stored for today: that night is the old finger's
        assertEquals(today.plusDays(1), HealthModel.resetStartDay(today.atTime(3, 0), lastNightHasWindow = true))
        assertEquals(today.plusDays(1), HealthModel.resetStartDay(today.atTime(4, 0), lastNightHasWindow = false))
    }
}
