package dev.ringlab.app.ui.trends

import dev.ringlab.app.design.TrendPoint
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.science.TagEffectView
import dev.ringlab.app.science.TimingView
import dev.ringlab.app.science.UserProfile
import dev.ringlab.app.science.ValidationView
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.trends.TrendsFake.Companion.TODAY
import dev.ringlab.app.ui.trends.TrendsFake.Companion.baseline
import dev.ringlab.app.ui.trends.TrendsFake.Companion.change
import dev.ringlab.app.ui.trends.TrendsFake.Companion.day
import dev.ringlab.app.ui.trends.TrendsFake.Companion.gapNight
import dev.ringlab.app.ui.trends.TrendsFake.Companion.gates
import dev.ringlab.app.ui.trends.TrendsFake.Companion.learningChange
import dev.ringlab.app.ui.trends.TrendsFake.Companion.night
import dev.ringlab.app.ui.trends.TrendsFake.Companion.unknownNight
import dev.ringlab.app.ui.trends.TrendsFake.Companion.weakNight
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The trend of one metric (settled or learning): every state. All text goes through the claims lint (Said.said). */
class MetricTrendModelTest {
    private val established = baseline(BaselineState.ESTABLISHED, 40)

    private fun build(f: TrendsFake, metric: String = Metrics.RHR, range: TrendRange = TrendRange.WEEKS_4): MetricTrendView =
        MetricTrendModel.build(f, 1L, TODAY, metric, range).also { saidAll(it.allText()) }

    private fun back(n: Int): LocalDate = TODAY.minusDays(n.toLong())

    /** Learning: the ring was first synced 11 days ago; 2 of those nights have no data; 9 nights count. */
    private fun learningFake() = TrendsFake(
        gateList = gates(have = 9), changeOf = { learningChange(it) },
        nightOf = { d ->
            when {
                d.isBefore(back(10)) -> unknownNight(d)
                d == back(6) || d == back(3) -> gapNight(d)
                else -> night(d, rhr = 50.0 + d.dayOfMonth % 5)
            }
        },
    )

    @Test
    fun learningShowsLastNightTheProgressTheGapsAndTheDaysToComeButNoBandAndNoLine() {
        val v = build(learningFake())
        assertEquals("Resting heart rate", v.title)
        assertEquals("51", v.big)                                   // 11 Dec: 50 + 11 % 5
        assertEquals("bpm · last night", v.caption)
        assertNull(v.usualLine); assertNull(v.verdict)
        assertEquals(TrendLearning("Learning your usual", 9, 14, said("Comparisons start after 14 usable nights.")), v.learning)
        assertEquals(TrustMarkKind.HALF, v.mark)
        assertEquals("ring estimate", v.badge)
        // v0.8: the 11 stored days only; no dashed "still to come" columns (the learning card says how far).
        assertEquals(11, v.columns)
        assertTrue(v.upcoming.isEmpty())
        assertEquals(listOf(4, 7), v.gaps)
        assertEquals(9, v.points.size)
        assertTrue(v.points.none { it.index in v.gaps }, "a gap never carries a dot")
        assertNull(v.band)
        assertTrue(v.avgRuns.isEmpty())
        assertEquals(listOf("1 Dec", "6 Dec", "today"), v.axis)
        assertEquals(listOf(TrendLegendKind.NIGHT, TrendLegendKind.GAP), v.legend.map { it.kind })
        assertEquals(
            // The learning card already says there is no band yet.
            said("Data starts 1 Dec."),
            v.chartNote,
        )
        assertEquals(ScienceText.NOT_VALIDATED, v.validation)
        assertFalse(v.validated)
        assertTrue(v.canAddReference)
        assertEquals(MetricTrendModel.REFERENCE_HINT, v.validationHint)
        assertEquals(MetricTrendModel.TAGS_NEED_USUAL, v.tagNote)
        assertTrue(v.tagEffects.isEmpty())
        assertEquals(listOf(said("Last night: ~51 bpm (61 of 82 expected readings)")), v.lines)
        assertFalse(v.allText().any { ScienceText.NO_CHANGE in it })
    }

    @Test
    fun settledShowsTheMeanTheUsualBandTheLineFromTheSeventhNightAndTheVerdict() {
        val f = TrendsFake(nightOf = { night(it, rhr = 54.0 + it.dayOfMonth % 3, base = established) }, changeOf = { change(it) })
        val v = build(f)
        assertEquals("55", v.big)
        assertEquals("bpm · 7-night average", v.caption)
        assertEquals("your usual 54 ±2", v.usualLine)
        assertEquals(ScienceText.NO_CHANGE, v.verdict)
        assertNull(v.learning)
        assertEquals(28, v.columns)
        assertEquals(28, v.points.size)
        assertTrue(v.upcoming.isEmpty()); assertTrue(v.gaps.isEmpty())
        assertEquals(52.0 to 56.0, v.band)
        // One unbroken line, starting at the 7th night (index 6).
        assertEquals(1, v.avgRuns.size)
        assertEquals((6..27).toList(), v.avgRuns.single().map { it.index })
        val first7 = v.points.filter { it.index <= 6 }.map { it.value }.average()
        assertEquals(first7, v.avgRuns.single().first().value, 1e-9)
        assertEquals(listOf(TrendLegendKind.NIGHT, TrendLegendKind.AVERAGE, TrendLegendKind.BAND), v.legend.map { it.kind })
        assertEquals("your usual ±2", v.legend.last().text)
        assertEquals("", v.chartNote)
        assertEquals(listOf("14 Nov", "27 Nov", "today"), v.axis)
        assertTrue(v.yMin <= 52.0 && v.yMax >= 56.0)
        assertEquals("50", v.yMinLabel); assertEquals("58", v.yMaxLabel)
        assertEquals("No clear effect yet.", v.tagNote)
    }

    @Test
    fun aProvisionalUsualIsTooEarlyToSayAndSaysSoOnTheBand() {
        val prov = baseline(BaselineState.PROVISIONAL, 19)
        val f = TrendsFake(nightOf = { if (it.isBefore(back(18))) unknownNight(it) else night(it, base = prov) }, changeOf = { change(it, provisional = true) })
        val v = build(f)
        assertEquals("too early to say", v.verdict)
        assertEquals("your usual 54 ±2 (provisional, 19 nights)", v.usualLine)
        assertEquals(said("your usual ±2 (provisional)"), v.legend.first { it.kind == TrendLegendKind.BAND }.text)
        assertTrue(v.chartNote.startsWith(said("Your usual is provisional (19 nights) until it holds 28.")))
        assertNull(v.learning)
        assertEquals(19, v.columns)
        assertTrue(v.upcoming.isEmpty())
        assertFalse(v.allText().any { ScienceText.NO_CHANGE in it })
    }

    @Test
    fun gradeCIsTrendOnlyAndHollow() {
        val f = TrendsFake(nightOf = { night(it, grade = Grade.C, base = established) }, changeOf = { change(it, blockedBy = "grade C") })
        val v = build(f)
        assertEquals("trend only", v.verdict)
        assertEquals(TrustMarkKind.HOLLOW, v.mark)
        assertEquals("rough estimate", v.badge)
        assertFalse(v.allText().any { ScienceText.NO_CHANGE in it })
    }

    @Test
    fun gapsAreHatchedAndTheMeanLineStopsAtThem() {
        val f = TrendsFake(
            nightOf = { if (it == back(8) || it == back(7)) gapNight(it) else night(it, base = established) }, changeOf = { change(it) },
        )
        val v = build(f)
        assertEquals(listOf(19, 20), v.gaps)
        assertEquals(26, v.points.size)
        assertEquals(2, v.avgRuns.size)
        assertEquals((6..18).toList(), v.avgRuns[0].map { it.index })
        assertEquals((21..27).toList(), v.avgRuns[1].map { it.index })
        assertTrue(v.avgRuns.flatten().none { it.index in v.gaps })
        assertTrue(v.legend.any { it.kind == TrendLegendKind.GAP && it.text == "no data" })
    }

    @Test
    fun aNightKeptOutByATagIsAHollowDot() {
        val f = TrendsFake(
            nightOf = { if (it == back(2)) night(it, rhr = 61.0, base = established, flag = NightFlag.ANNOTATED, annotation = "vaccination") else night(it, base = established) },
            changeOf = { change(it) },
        )
        val v = build(f)
        assertEquals(listOf(25), v.points.filter { it.hollow }.map { it.index })
        assertEquals(said("tagged: not in your usual"), v.legend.first { it.kind == TrendLegendKind.TAGGED_NIGHT }.text)
    }

    @Test
    fun nightsWithoutAUsableValueHaveNoDotAndAreCounted() {
        val f = TrendsFake(
            nightOf = {
                when (it) {
                    TODAY -> night(it, rhr = 60.0, provisional = true)
                    back(1) -> weakNight(it)
                    back(2) -> night(it, rhr = 97.0, grade = Grade.X, base = established)
                    back(3) -> unknownNight(it)
                    else -> night(it, base = established)
                }
            },
            changeOf = { change(it) },
        )
        val v = build(f)
        assertEquals(24, v.points.size)
        assertTrue(v.points.none { it.index >= 24 })
        assertTrue(v.gaps.isEmpty(), "a night with data but no reliable reading is not a no-data night")
        assertEquals(
            said("2 nights have no reliable reading. Last night is not finished: sync again after waking. 1 nights not worked out yet: sync to update."),
            v.chartNote,
        )
        // A head line over 12 words puts its bracket on its own line; every word stays.
        assertEquals(listOf(said("Last night: so far ~60 bpm"), said("61 readings; night not finished: sync again after waking")), v.lines)
    }

    @Test
    fun lastNightNotWorkedOutOrWithoutDataIsSaidSo() {
        val pending = build(TrendsFake(nightOf = { if (it == TODAY) unknownNight(it) else night(it, base = established) }, changeOf = { change(it) }))
        assertEquals(listOf(ScienceText.NOT_WORKED_OUT), pending.lines)
        val gap = build(TrendsFake(nightOf = { if (it == TODAY) gapNight(it) else night(it, base = established) }, changeOf = { change(it) }))
        assertEquals(listOf(said("Last night: no data")), gap.lines)
        assertEquals(listOf(27), gap.gaps)
    }

    @Test
    fun nothingStoredGivesNoValueNoDotAndNoInventedAxis() {
        val f = TrendsFake(gateList = gates(have = 0), nightOf = { unknownNight(it) }, changeOf = { learningChange(it) })
        val v = build(f)
        assertEquals("–", v.big)
        assertEquals("no reading yet", v.caption)
        assertEquals(TrustMarkKind.NONE, v.mark); assertNull(v.badge)
        assertTrue(v.points.isEmpty()); assertTrue(v.gaps.isEmpty())
        assertNull(v.yMinLabel); assertNull(v.yMaxLabel)
        assertEquals(0, v.learning?.have)
        assertEquals(1, v.columns)
        assertTrue(v.upcoming.isEmpty())
        // v0.8: while learning, the learning card says it; the chart adds no second line
        assertFalse(MetricTrendModel.NO_POINTS in v.chartNote)
        // A failing store reads the same way: nothing is made up.
        val failed = build(TrendsFake(failing = true))
        assertEquals("–", failed.big)
        assertTrue(failed.points.isEmpty())
    }

    @Test
    fun theLongerRangesReadMoreNightsAndStartAtTheFirstStoredDay() {
        val f = TrendsFake(nightOf = { if (it.isBefore(back(59))) unknownNight(it) else night(it, base = established) }, changeOf = { change(it) })
        val weeks = build(f, range = TrendRange.WEEKS_4)
        assertEquals(28, weeks.columns)
        val months = build(f, range = TrendRange.MONTHS_3)
        assertEquals(60, months.columns)
        assertEquals(60, months.points.size)
        assertEquals(said("Data starts 13 Oct."), months.chartNote)
        val year = build(f, range = TrendRange.YEAR_1)
        assertEquals(60, year.columns)
        assertEquals(listOf(28, 91, 365), f.nightsAsked)
        assertEquals(listOf("4 weeks", "3 months", "1 year"), TrendRange.entries.map { it.label })
    }

    @Test
    fun theComparisonIsOnlyTheBadgeSentence() {
        val garmin = ValidationView(Metrics.RHR, "Garmin Venu Sq 2", "wearable", false, 21, -1.2, -4.1, 1.7, null, null, null, false)
        val f = TrendsFake(nightOf = { night(it, base = established) }, changeOf = { change(it) }, validationList = listOf(garmin))
        val v = build(f)
        assertTrue(v.validated)
        assertEquals(said("Consistency with your Garmin Venu Sq 2: reads 1 bpm lower on average, most nights within -4 to +2 bpm (21 nights)."), v.validation)
        assertEquals(ScienceText.badge(garmin), v.validation)
        assertNull(v.validationHint)
        val all = v.allText().joinToString("\n")
        assertFalse("bias" in all); assertFalse("limits" in all); assertFalse("-1.2" in all); assertFalse("−1.2" in all)
        // A referee device is "Checked against"; it wins over a consistency comparison.
        f.validationList = listOf(garmin, garmin.copy(referenceDevice = "Polar H10", referenceKind = "chest_strap", isAccuracy = true, n = 8))
        assertTrue(build(f).validation.startsWith("Checked against your Polar H10"))
        // Another metric's comparison is not shown here.
        f.validationList = listOf(garmin.copy(metric = Metrics.STEPS))
        assertFalse(build(f).validated)
    }

    @Test
    fun tagEffectsAreTheAppsSentencesForThisMetricOnly() {
        val alcohol = TagEffectView("alcohol", Metrics.RHR, 11, 30, 3.0, 2.0, 5.0, true)
        val weak = TagEffectView("travel", Metrics.RHR, 10, 30, 0.4, -1.0, 2.0, false)
        val other = TagEffectView("alcohol", Metrics.SLEEP_TIB, 11, 30, -20.0, -35.0, -5.0, true)
        val f = TrendsFake(nightOf = { night(it, base = established) }, changeOf = { change(it) }, effects = listOf(alcohol, weak, other))
        val v = build(f)
        assertEquals(listOf(said("On nights you tagged alcohol, your resting heart rate was about 3 bpm higher (2 to 5) than on other nights. From 11 tagged and 30 other nights.")), v.tagEffects)
        // No cause is named for the comparison that is held back (too few nights, or an effect that includes zero).
        assertEquals(said("1 of 2 comparisons shown. The other tags show no clear effect yet."), v.tagNote)
        assertEquals(1, build(f, Metrics.SLEEP_TIB).tagEffects.size)
    }

    @Test
    fun bedtimeIsPlottedAroundMidnightAndLabelledAsAClock() {
        val f = TrendsFake(nightOf = { night(it, base = established) },
            changeOf = { change(it, mean = -30.0, delta = 10.0, spread = 25.0) })
        val v = build(f, Metrics.SLEEP_ONSET)
        assertEquals("Bedtime", v.title)
        assertEquals("23:30", v.big)
        assertEquals("7-night average", v.caption)
        assertTrue(v.points.all { it.value == -30.0 })
        assertEquals("your usual 23:20 ±25 min", v.usualLine)
        assertEquals(-65.0 to -15.0, v.band)
        assertEquals("22:30", v.yMinLabel); assertEquals("00:00", v.yMaxLabel)
        assertEquals(listOf(said("Last night: in bed ~23:30–07:00 ±30 min")), v.lines)
        val wake = build(f, Metrics.SLEEP_WAKE)
        assertTrue(wake.points.all { it.value == 420.0 })
        val tib = build(TrendsFake(nightOf = { night(it, base = established) }, changeOf = { change(it, mean = 450.0, delta = 10.0, spread = 25.0) }), Metrics.SLEEP_TIB)
        assertEquals("7 h 30", tib.big)
    }

    @Test
    fun timeAsleepIsARangeWithItsMiddleAsTheDotAndNoUsual() {
        val v = build(TrendsFake(nightOf = { night(it, base = established) }, changeOf = { error("time asleep is never compared") }), Metrics.SLEEP_ASLEEP)
        assertEquals("~5 h 35–7 h 00", v.big)
        assertEquals("last night", v.caption)
        assertEquals(TrustMarkKind.HOLLOW, v.mark)
        assertEquals("rough estimate", v.badge)
        assertTrue(v.points.all { it.value == 377.5 })
        assertNull(v.band); assertTrue(v.avgRuns.isEmpty()); assertNull(v.usualLine); assertNull(v.verdict); assertNull(v.learning); assertNull(v.tagNote)
        assertTrue(v.chartNote.startsWith(MetricTrendModel.ASLEEP_CHART))
        // v0.8: the range and its "rough estimate" chip stand at the top; no line repeats them
        assertTrue(v.lines.isEmpty(), "${v.lines}")
        assertFalse(v.canAddReference)
        assertEquals(MetricTrendModel.NO_REFERENCE_HINT, v.validationHint)
    }

    @Test
    fun sleepTimingPlotsTheMiddleOfTheNightAndSaysTheTimingLines() {
        val f = TrendsFake(nightOf = { night(it, base = established) }, timingValue = TimingView(null, 2, 195.0, null, 20))
        val v = build(f, Metrics.SLEEP_MID)
        // The screen is named for what it plots.
        assertEquals("Middle of sleep", v.title)
        assertTrue(v.points.all { it.value == 195.0 })               // the middle of 23:30–07:00 is 03:15
        assertEquals("03:15", v.big)
        assertNull(v.band); assertTrue(v.avgRuns.isEmpty())
        // The timing figures are rows (as on Trends), not sentences under the value.
        assertTrue(v.lines.isEmpty(), "${v.lines}")
        assertTrue(v.rows.isNotEmpty(), "${v.rows}")
        assertTrue(v.chartNote.isEmpty(), v.chartNote)
        assertEquals(MetricTrendModel.MID_AVERAGE, v.rows.first().name)
    }

    @Test
    fun stepsAreDaysTodayIsSoFarAndTheContextNeedsCalibratedPacesThatAgree() {
        val base = baseline(BaselineState.ESTABLISHED, 40, median = 6000.0, sd = 1200.0)
        val f = TrendsFake(nightOf = { night(it, base = established) }, dayOf = { day(it, base = base) },
            changeOf = { change(it, mean = 6200.0, delta = 200.0, spread = 1200.0) })
        val v = build(f, Metrics.STEPS)
        assertEquals("6,200", v.big)
        assertEquals("steps · 7-day average", v.caption)
        assertEquals("trend only", v.verdict)
        assertEquals(TrustMarkKind.HOLLOW, v.mark)
        assertEquals(27, v.points.size)                               // today has no dot
        assertTrue(v.points.none { it.index == 27 })
        assertEquals(28, f.dayCalls)
        assertEquals(4800.0 to 7200.0, v.band)
        assertTrue("Today has no dot yet." in v.chartNote)
        assertEquals("a day", v.legend.first().text)
        // The chip says "rough estimate"; the line does not say it again.
        assertEquals(said("Today: ~6,200 steps so far (ring count)"), v.lines.last())
        assertEquals(listOf(said("Not calibrated: 1 of 3 paces walked.")), v.notes)
        assertEquals(TrendNoteLink.COUNTED_WALK, v.noteLink)
        assertFalse(v.notes.any { ScienceText.STEPS_CONTEXT in it || ScienceText.STEPS_HAND_NOTE in it })

        // Calibrated but the paces disagree: the hand note, still no context bands.
        f.calibration = StepCalibrationView(true, 1.06, 1.0, 1.12, mapOf("slow" to 1, "normal" to 1, "brisk" to 1), pacesAgree = false)
        f.dayOf = { day(it, calibrated = 5850.0, base = base) }
        val disagree = build(f, Metrics.STEPS)
        assertTrue(disagree.notes.any { ScienceText.STEPS_HAND_NOTE in it })
        assertFalse(ScienceText.STEPS_CONTEXT in disagree.notes)
        assertEquals("trend only", disagree.verdict)
        assertNull(disagree.noteLink)

        // Calibrated and the paces agree: the context bands appear.
        f.calibration = f.calibration.copy(ratioLow = 1.04, ratioHigh = 1.08, pacesAgree = true)
        val agreed = build(f, Metrics.STEPS)
        assertEquals(ScienceText.STEPS_CONTEXT, agreed.notes.last())
        assertEquals(TrustMarkKind.HALF, agreed.mark)
        assertEquals(ScienceText.NO_CHANGE, agreed.verdict)
    }

    @Test
    fun aDayWithoutAStepRecordIsAHatchedGap() {
        val f = TrendsFake(nightOf = { night(it, base = established) }, dayOf = { if (it == back(4)) day(it, steps = null) else day(it) },
            changeOf = { change(it, mean = 6200.0, delta = 200.0, spread = 1200.0) })
        val v = build(f, Metrics.STEPS)
        assertEquals(listOf(23), v.gaps)
        assertEquals(26, v.points.size)
    }

    @Test
    fun energyIsARoughDailyEstimateWithItsNoteOrTheProfilePrompt() {
        val f = TrendsFake(nightOf = { night(it, base = established) }, changeOf = { error("energy is never compared") })
        val prompt = build(f, Metrics.ENERGY)
        assertEquals(listOf(ScienceText.PROFILE_PROMPT), prompt.notes)
        assertEquals(TrendNoteLink.PROFILE, prompt.noteLink)
        assertTrue(prompt.lines.isEmpty())
        f.profileValue = UserProfile(true, 1990, 180, 80.0)
        val v = build(f, Metrics.ENERGY)
        assertEquals("Energy", v.title)
        // Energy is "~" (v0.9 notation), rounded to 50.
        assertEquals("~2,100", v.big)
        assertEquals("kcal · yesterday", v.caption)
        assertEquals(TrustMarkKind.HOLLOW, v.mark)
        // v0.8: the energy note stands once behind "Why?"
        assertTrue(v.notes.isEmpty())
        assertEquals(ScienceText.ENERGY_NOTE, v.why)
        assertNull(v.noteLink); assertNull(v.band); assertTrue(v.avgRuns.isEmpty()); assertNull(v.verdict)
        assertTrue(v.chartNote.startsWith(MetricTrendModel.ENERGY_CHART))
        assertEquals(2, v.lines.size)
        // The so-far part first, under 15 words; resting stays the whole day's figure.
        assertEquals("Today: activity so far ~300 kcal ○. Resting ~1,650 for the whole day.", v.lines[1])
    }

    @Test
    fun fingerTemperatureSaysItsBandNotABareNumber() {
        val f = TrendsFake(temperature = true, gateList = gates(have = 40, temp = true), nightOf = { night(it, base = established, temp = true) },
            changeOf = { change(it, mean = 33.4, delta = 0.4, spread = 0.2) })
        val v = build(f, Metrics.TEMP)
        assertEquals("33.4", v.big)
        // The absolute skin estimate is shown only in this detail view and only with its label.
        assertEquals(said("°C · 7-night average · finger skin estimate, uncalibrated"), v.caption)
        assertTrue(MetricTrendModel.TEMP_CHART in v.chartNote, v.chartNote)
        assertEquals("trend only", v.verdict)
        assertEquals(listOf(said("Last night: within your usual (±0.4 °C)")), v.lines)
        assertEquals(TrustMarkKind.HOLLOW, v.mark)
    }

    @Test
    fun theTemperatureChartNeverSpansTheFirmware10QuantityChange() {
        // Remapped nights (stock firmware) up to 15 days ago, raw skin nights (firmware 1.0)
        // from 14 days ago. The engine's TEMP baseline starts at the change; the chart must not mix the two either.
        fun tempNight(d: LocalDate): dev.ringlab.app.science.NightReport {
            val n = night(d, base = established, temp = true)
            if (d.isBefore(back(14))) return n
            val t = n.temp!!
            return n.copy(temp = t.copy(value = 34.4, detail = t.detail + ("quantity" to dev.ringlab.app.science.ScienceEngine.QUANTITY_RAW_SKIN)))
        }
        val f = TrendsFake(temperature = true, gateList = gates(have = 40, temp = true), nightOf = { tempNight(it) },
            changeOf = { change(it, mean = 34.4, delta = 0.1, spread = 0.2) })
        val v = build(f, Metrics.TEMP)
        assertEquals(28, v.columns)
        // only the 15 raw nights are drawn; the 13 remapped ones are left off and the note says why
        assertEquals((13 until 28).toList(), v.points.map { it.index })
        assertTrue(v.points.all { it.value == 34.4 })
        assertTrue(v.avgRuns.isNotEmpty() && v.avgRuns.flatten().all { it.index >= 13 && it.value == 34.4 }, "${v.avgRuns}")
        assertTrue(said(MetricTrendModel.tempOtherQuantity(13)) in v.chartNote, v.chartNote)
        assertEquals("1 earlier night is not shown: the ring's firmware changed how it reports temperature.", MetricTrendModel.tempOtherQuantity(1))
        // a ring that never changed quantity: every night drawn, no note
        val same = build(TrendsFake(temperature = true, gateList = gates(have = 40, temp = true), nightOf = { night(it, base = established, temp = true) },
            changeOf = { change(it, mean = 33.4, delta = 0.4, spread = 0.2) }), Metrics.TEMP)
        assertEquals(28, same.points.size)
        assertFalse("not shown" in same.chartNote, same.chartNote)
    }

    @Test
    fun theMeanLineNeedsThreeNightsInTheWeekAndNeverCrossesAMissingNight() {
        fun pts(vararg i: Int) = i.map { TrendPoint(it, 50.0 + it) }
        assertTrue(MetricTrendModel.meanRuns(pts(0, 1, 2, 3, 4, 5), 6).isEmpty(), "no line before the 7th night")
        val full = MetricTrendModel.meanRuns(pts(0, 1, 2, 3, 4, 5, 6, 7), 8).single()
        assertEquals(listOf(6, 7), full.map { it.index })
        assertEquals(53.0, full[0].value, 1e-9); assertEquals(54.0, full[1].value, 1e-9)
        // Only two nights in the week ending at column 8 and 9: no mean there.
        assertTrue(MetricTrendModel.meanRuns(pts(8, 9), 10).isEmpty())
        // A missing night splits the line; a single mean on its own is not drawn.
        val split = MetricTrendModel.meanRuns(pts(0, 1, 2, 3, 4, 5, 6, 7, 9, 10, 11), 12)
        assertEquals(listOf(listOf(6, 7), listOf(9, 10, 11)), split.map { run -> run.map { it.index } })
    }

    @Test
    fun theValueRangeAndTheLabelsAreRound() {
        assertEquals(0.0 to 1.0, MetricTrendModel.yRange(Metrics.RHR, emptyList()))
        assertEquals(50.0 to 58.0, MetricTrendModel.yRange(Metrics.RHR, listOf(52.0, 56.0)))
        assertEquals(0.0 to 8000.0, MetricTrendModel.yRange(Metrics.STEPS, listOf(300.0, 7200.0)))
        val (lo, hi) = MetricTrendModel.yRange(Metrics.RHR, listOf(55.0))
        assertTrue(lo < 55.0 && hi > 55.0)
        assertEquals("55", MetricTrendModel.number(Metrics.RHR, 55.2))
        assertEquals("6,200", MetricTrendModel.number(Metrics.STEPS, 6200.0))
        assertEquals("33.4", MetricTrendModel.number(Metrics.TEMP, 33.44))
        assertEquals("23:30", MetricTrendModel.number(Metrics.SLEEP_ONSET, -30.0))
        assertEquals("7 h 30", MetricTrendModel.number(Metrics.SLEEP_TIB, 450.0))
        assertEquals(listOf("1 Dec", "7 Dec", "14 Dec"), MetricTrendModel.axisLabels(LocalDate.of(2026, 12, 1), 14, TODAY))
        assertEquals(listOf("today"), MetricTrendModel.axisLabels(TODAY, 1, TODAY))
    }

    @Test
    fun theFixedTextsPassTheLint() {
        saidAll(listOf(MetricTrendModel.REFERENCE_HINT, MetricTrendModel.REFERENCE_LINK, MetricTrendModel.NO_REFERENCE_HINT, MetricTrendModel.TAGS_NEED_USUAL,
            MetricTrendModel.WALKS_LINK, MetricTrendModel.PROFILE_LINK, MetricTrendModel.ASLEEP_CHART, MetricTrendModel.ENERGY_CHART, MetricTrendModel.MID_CHART,
            MetricTrendModel.NO_POINTS, MetricTrendModel.GAPS_DONT_COUNT))
        assertNotNull(MetricTrendModel.SUPPORTED.firstOrNull { it == Metrics.RHR })
        for (m in MetricTrendModel.SUPPORTED) said(MetricTrendModel.title(m))
    }
}
