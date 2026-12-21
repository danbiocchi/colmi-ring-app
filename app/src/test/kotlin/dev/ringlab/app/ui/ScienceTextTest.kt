package dev.ringlab.app.ui

import dev.ringlab.app.science.BaselineView
import dev.ringlab.app.science.ChangeView
import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.FlagStats
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.science.TagEffectView
import dev.ringlab.app.science.TimingView
import dev.ringlab.app.science.ValidationView
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidOrNull
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.ChangeTier
import dev.ringlab.core.science.Direction
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScienceTextTest {
    private val day = LocalDate.of(2026, 12, 4)

    private fun window(
        onset: String = "00:55", wake: String = "07:45", onsetUnc: Int = 30, wakeUnc: Int = 30,
        source: String = "app+vendor_hint", gapMin: Int = 0, tib: Double = 410.0, grade: Grade = Grade.B,
        extra: Map<String, String> = emptyMap(),
    ) = MetricView(
        Metrics.SLEEP_TIB, day, MetricStatus.OK, value = tib, provenance = Provenance.RING_REPORTED, grade = grade,
        detail = mapOf(
            "onset" to onset, "wake" to wake, "onsetUnc" to "$onsetUnc", "wakeUnc" to "$wakeUnc",
            "source" to source, "gapMin" to "$gapMin", "edgeDisagrees" to "false",
        ) + extra,
    )

    private fun change(
        tier: ChangeTier, direction: Direction = Direction.ABOVE, mayMessage: Boolean = true, provisional: Boolean = false,
        nightsBeyond: Int = 0, mean: Double? = 57.0, delta: Double? = 3.0, blockedBy: String? = null, metric: String = Metrics.RHR,
    ) = ChangeView(metric, day, 7, mean, delta, tier, direction, nightsBeyond, provisional, mayMessage, blockedBy)

    // ------------------------------------------------------------ provenance, grade, badge, coverage, baseline

    @Test
    fun provenanceWordsFollowSection81() {
        assertEquals("computed by the app", said(ScienceText.provenanceWord(Provenance.APP_COMPUTED)))
        assertEquals("ring estimate", said(ScienceText.provenanceWord(Provenance.RING_REPORTED)))
        assertEquals("from ring readings", said(ScienceText.provenanceWord(Provenance.RING_REPORTED, sum = true)))
        assertEquals("may be filled in by the ring's software", said(ScienceText.provenanceWord(Provenance.LIKELY_SUBSTITUTED)))
        assertEquals("made up by the ring's software", said(ScienceText.provenanceWord(Provenance.VENDOR_SYNTHETIC)))
        assertEquals("from Polar H10", said(ScienceText.provenanceWord(Provenance.EXTERNAL_IMPORT, "Polar H10")))
        assertEquals("entered by you", said(ScienceText.provenanceWord(Provenance.USER_ENTERED)))
        assertEquals("no data", said(ScienceText.provenanceWord(Provenance.NO_DATA)))
        assertEquals("", ScienceText.gradeMarker(Grade.A))
        // v0.9: "~" marks an estimate, "○" a rough one; a greyed value says "greyed".
        assertEquals("~", ScienceText.gradeMarker(Grade.B))
        assertEquals("~ ○", ScienceText.gradeMarker(Grade.C))
        assertEquals("greyed", ScienceText.gradeMarker(Grade.X))
    }

    @Test
    fun badgeIsNotValidatedUntilAComparisonThenAccuracyOnlyForAReferee() {
        assertEquals("Not validated on this ring", said(ScienceText.badge(null)))
        val strap = ValidationView(Metrics.RHR, "Polar H10", "chest_strap", true, 12, 1.2, -2.1, 3.4, 2.0, 1.0, 0.5, false)
        assertEquals(
            "Checked against your Polar H10: reads 1 bpm higher on average, most nights within -2 to +3 bpm (12 nights).",
            said(ScienceText.badge(strap)),
        )
        val garmin = strap.copy(referenceDevice = "Garmin Venu Sq 2", referenceKind = "garmin", isAccuracy = false, n = 6, fewPairs = true, bias = -2.0)
        val g = said(ScienceText.badge(garmin))
        assertTrue(g.startsWith("Consistency with your Garmin Venu Sq 2: reads 2 bpm lower on average"), g)
        assertTrue("few nights so far" in g, g)
        assertFalse("accura" in g.lowercase(), g)
        val logger = ValidationView(Metrics.TEMP, "logger", "logger", true, 7, 0.1, -0.5, 0.7, null, null, null, true, accepted = false)
        assertTrue("too coarse to trust small changes" in said(ScienceText.badge(logger)))
    }

    @Test
    fun coverageAndBaselineWords() {
        assertEquals("38 of 82 expected readings", said(ScienceText.coverage(38, 82)))
        assertEquals("learning your usual: 6 of 14 nights", said(ScienceText.baselineWords(BaselineState.NONE, 6)))
        assertEquals("your usual (provisional, 19 nights)", said(ScienceText.baselineWords(BaselineState.PROVISIONAL, 19)))
        assertEquals("your usual", said(ScienceText.baselineWords(BaselineState.ESTABLISHED, 40)))
        assertEquals("your usual 54 bpm (provisional, 19 nights)", said(ScienceText.baselineWithValue(Metrics.RHR, BaselineState.PROVISIONAL, 19, 54.2)))
        assertEquals("learning your usual: 3 of 14 nights", said(ScienceText.baselineWithValue(Metrics.RHR, BaselineState.NONE, 3, null)))
    }

    // ------------------------------------------------------------ change sentences

    @Test
    fun changeSentencesOnlyMessageWhenAllowed() {
        assertEquals("7-night average 57 bpm, your usual 54 bpm: likely above your usual", said(ScienceText.change(change(ChangeTier.LIKELY))))
        assertEquals(
            "7-night average 57 bpm, your usual 54 bpm: above your usual for 3 nights",
            said(ScienceText.change(change(ChangeTier.VERY_LIKELY, nightsBeyond = 3))),
        )
        assertEquals(
            "7-night average 51 bpm, your usual 54 bpm: likely below your usual",
            said(ScienceText.change(change(ChangeTier.LIKELY, Direction.BELOW, mean = 51.0, delta = -3.0))),
        )
        assertEquals("7-night average 57 bpm, your usual 54 bpm: no meaningful change", said(ScienceText.change(change(ChangeTier.NONE, Direction.SAME, mayMessage = false))))
        assertEquals(
            "7-night average 57 bpm, your usual 54 bpm: possibly a little above your usual (within normal night-to-night variation)",
            said(ScienceText.change(change(ChangeTier.POSSIBLE, mayMessage = false))),
        )
        assertTrue(ScienceText.isMessage(change(ChangeTier.LIKELY)))
    }

    @Test
    fun noMessageWhileProvisional() {
        val c = change(ChangeTier.VERY_LIKELY, provisional = true, mayMessage = false, blockedBy = "provisional")
        assertEquals("7-night average 57 bpm, your usual 54 bpm (provisional, 19 nights): too early to say", said(ScienceText.change(c, 19)))
        assertFalse(ScienceText.isMessage(c))
        // even if a caller passed mayMessage = true by mistake, provisional wins
        assertFalse("above your usual" in said(ScienceText.change(c.copy(mayMessage = true), 19)).substringAfter(":"))
        assertFalse(ScienceText.isMessage(c.copy(mayMessage = true)))
    }

    @Test
    fun noMessageForGradeC() {
        val c = change(ChangeTier.VERY_LIKELY, metric = Metrics.TEMP, mean = 33.9, delta = 0.6)
        val text = said(ScienceText.change(c, gradeC = true))
        assertTrue(text.endsWith("trend only"), text)
        assertFalse(ScienceText.isMessage(c, gradeC = true))
        val viaBlocked = said(ScienceText.change(change(ChangeTier.LIKELY, mayMessage = false, blockedBy = "grade C")))
        assertTrue(viaBlocked.endsWith("trend only"), viaBlocked)
        val floor = said(ScienceText.change(change(ChangeTier.LIKELY, mayMessage = false, blockedBy = "inside the error floor")))
        assertFalse("likely above" in floor, floor)
    }

    @Test
    fun learningAndTooFewNights() {
        assertEquals("learning your usual", said(ScienceText.change(change(ChangeTier.NONE, mean = null, delta = null, blockedBy = "learning"))))
        assertEquals("not enough nights this week (need 3)", said(ScienceText.change(change(ChangeTier.NONE, mean = null, delta = null, blockedBy = "too few nights"))))
    }

    @Test
    fun possibleReasonsListTaggedCausesFirstAndNeverOneCauseAsFact() {
        assertEquals(
            "This is consistent with alcohol, illness, hard training or short sleep. Check your tags.",
            said(ScienceText.possibleReasons(emptyList())),
        )
        val tagged = said(ScienceText.possibleReasons(listOf("hard_training")))
        assertEquals(
            "You tagged hard training in the last 3 days. This is consistent with hard training, alcohol, illness or short sleep. Check your tags.",
            tagged,
        )
        said(ScienceText.REASON_SIZES)
    }

    // ------------------------------------------------------------ sleep

    @Test
    fun sleepWindowWordsByEdgeKind() {
        assertEquals("in bed ~00:55–07:45 ±30 min", saidOrNull(ScienceText.sleepWindow(window())))
        // v0.9: where the edges come from is said behind "Why?"
        assertEquals(listOf(ScienceText.RING_RECORD_WHY), ScienceText.windowWhy(window()))
        assertEquals(
            "in bed ~00:00–07:00 ±60 min",
            saidOrNull(ScienceText.sleepWindow(window(onset = "00:00", wake = "07:00", onsetUnc = 60, wakeUnc = 60, source = "app"))),
        )
        // minutes from midnight of the wake date, negative = the evening before
        assertEquals(
            "in bed ~22:55–06:30 ±45 min ○",
            saidOrNull(ScienceText.sleepWindow(window(onset = "-65", wake = "390", onsetUnc = 45, wakeUnc = 45, source = "vendor_only", grade = Grade.C))),
        )
        assertEquals(
            "in bed ~00:55–07:00 (bedtime ±30 · wake ±60 min)",
            saidOrNull(ScienceText.sleepWindow(window(wake = "07:00", wakeUnc = 60))),
        )
        assertNull(ScienceText.sleepWindow(null))
        assertNull(ScienceText.sleepWindow(MetricView(Metrics.SLEEP_TIB, day, MetricStatus.NO_DATA)))
    }

    @Test
    fun edgeDisagreementLine() {
        val w = window(
            onset = "21:00", onsetUnc = 235, source = "app", grade = Grade.C,
            extra = mapOf("edgeDisagrees" to "true", "stillStart" to "21:00", "vendorStart" to "00:55", "stillEnd" to "07:45", "vendorEnd" to "07:40"),
        )
        assertEquals(listOf("still from 21:00; ring's record starts 00:55"), ScienceText.edgeDisagreement(w).map { said(it) })
        assertEquals(emptyList(), ScienceText.edgeDisagreement(window()))
        val late = window(extra = mapOf("edgeDisagrees" to "true", "stillStart" to "00:50", "vendorStart" to "00:55", "stillEnd" to "07:00", "vendorEnd" to "09:10"))
        assertEquals(listOf("still until 07:00; ring's record ends 09:10"), ScienceText.edgeDisagreement(late).map { said(it) })
        assertEquals(listOf("Wake: still until 07:00; ring's record ends 09:10"), ScienceText.edgeDisagreementNamed(late))
    }

    @Test
    fun asleepIsATwoSidedRangeAndNeverSaysWhichWayItErrs() {
        val a = MetricView(Metrics.SLEEP_ASLEEP, day, MetricStatus.OK, value = 400.0, value2 = 310.0, grade = Grade.C)
        val gappy = window(gapMin = 90, tib = 440.0)
        val text = said(ScienceText.asleep(a, gappy, listOf("02:10" to "03:40"))!!)
        assertEquals("asleep ~5 h 10–6 h 40 (of the 5 h 50 with data); no data 02:10–03:40", text)
        val clean = said(ScienceText.asleep(a, window(), emptyList())!!)
        assertEquals("asleep ~5 h 10–6 h 40", clean)
        for (t in listOf(text, clean)) {
            for (word in listOf("overestimat", "underestimat", "more than", "less than", "at most", "at least", "probably more", "probably less")) {
                assertFalse(word in t.lowercase(), "$word in $t")
            }
        }
        val insufficient = MetricView(Metrics.SLEEP_ASLEEP, day, MetricStatus.INSUFFICIENT)
        assertEquals("time asleep: too much of the night has no data", said(ScienceText.asleep(insufficient, gappy, emptyList())!!))
    }

    // ------------------------------------------------------------ resting heart rate

    @Test
    fun restingHrShowsCoverageAndGrade() {
        val ok = MetricView(Metrics.RHR, day, MetricStatus.OK, value = 54.2, value2 = 51.0, n = 61, coverage = 61.0 / 82, provenance = Provenance.RING_REPORTED, grade = Grade.B)
        assertEquals("~54 bpm (61 of 82 expected readings)", said(ScienceText.restingHr(ok)))
        val c = ok.copy(grade = Grade.C, n = 30, coverage = 0.4)
        assertEquals("~54 bpm ○ (30 of 75 expected readings)", said(ScienceText.restingHr(c)))
        val few = MetricView(Metrics.RHR, day, MetricStatus.INSUFFICIENT, n = 4)
        assertEquals("no reliable reading: only 4 usable readings (need 6)", said(ScienceText.restingHr(few)))
        assertEquals("no data", said(ScienceText.restingHr(MetricView(Metrics.RHR, day, MetricStatus.NO_DATA))))
        assertEquals("lowest 10% of readings: 51 bpm", saidOrNull(ScienceText.restingHrDetail(ok)))
        assertNull(ScienceText.restingHrDetail(ok.copy(n = 19)))
        assertEquals("no reliable reading: only 4 usable readings (need 6)", said(ScienceText.insufficient(4, 6)))
    }

    // ------------------------------------------------------------ temperature

    @Test
    fun temperatureInsideTheBandSaysWithinYourUsual() {
        assertEquals("within your usual (±0.4 °C)", said(ScienceText.temperature(0.3, 0.4, false)))
        assertEquals("within your usual (±0.4 °C)", said(ScienceText.temperature(-0.4, 0.4, false)))
        assertEquals("0.9 °C above your usual (±0.4)", said(ScienceText.temperature(0.9, 0.4, false)))
        assertEquals("0.6 °C below your usual (±0.4)", said(ScienceText.temperature(-0.6, 0.4, false)))
        assertEquals("0.9 °C above your usual (±0.4); coarse: one 0.8 °C step", said(ScienceText.temperature(0.9, 0.4, true)))
        val view = MetricView(
            Metrics.TEMP, day, MetricStatus.OK, value = 33.2, grade = Grade.C,
            baseline = BaselineView(BaselineState.ESTABLISHED, 30, 33.0, 0.1, 0.0, 0.2, 2.0),
        )
        // the band never goes below 0.4 before the logger gate passes, even with TE = 0
        assertEquals("within your usual (±0.4 °C)", saidOrNull(ScienceText.temperature(view)))
        assertEquals(
            "Many readings failed. Check the ring's fit.",
            saidOrNull(ScienceText.temperature(view.copy(status = MetricStatus.INSUFFICIENT, detail = mapOf("fitHint" to "true")))),
        )
        assertEquals("learning your usual: 5 of 14 nights", saidOrNull(ScienceText.temperature(view.copy(baseline = BaselineView(BaselineState.NONE, 5, null, null, null, null, null)))))
    }

    // ------------------------------------------------------------ steps, energy, heart rate of a day

    private fun dayReport(steps: MetricView?, energy: MetricView? = null, soFar: Boolean = false, gapH: Double = 0.0) =
        DayReport(day, 104 - 13, 13, 52.0, 115.0, 70.0, steps, energy, listOf("13:10" to "14:25"), soFar, gapH)

    @Test
    fun incompleteDaySaysAtLeastAndTodaySaysSoFar() {
        val partial = MetricView(Metrics.STEPS, day, MetricStatus.INSUFFICIENT, value = 4200.0)
        // no grade and no calibration: grade C words (uncalibrated steps are grade C)
        assertEquals("at least 4,200 steps ○ (3 h without data) (ring count)", said(ScienceText.steps(dayReport(partial, gapH = 3.0))))
        assertEquals("~4,200 steps ○ so far (ring count)", said(ScienceText.steps(dayReport(partial, soFar = true))))
        val ok = MetricView(Metrics.STEPS, day, MetricStatus.OK, value = 8412.0, value2 = 7300.0, grade = Grade.B)
        val cal = StepCalibrationView(true, 1.15, 1.13, 1.16, mapOf("slow" to 1, "normal" to 1, "brisk" to 1), pacesAgree = true)
        val text = said(ScienceText.steps(dayReport(ok), cal))
        assertEquals("~8,412 steps on the ring; ~7,300 corrected with your walking ratio; hand movements can still add steps", text)
        val notCal = said(ScienceText.steps(dayReport(ok.copy(value2 = null, grade = Grade.C)), StepCalibrationView(false, null, null, null, emptyMap())))
        // v0.8: "not calibrated" stands on the card's status line (HomeCards.stepsLines); the sentence keeps the grade words.
        assertEquals("~8,412 steps ○ (ring count)", notCal)
        val disagree = said(ScienceText.steps(dayReport(ok), cal.copy(pacesAgree = false)))
        assertTrue("calibrated, paces disagree" in disagree, disagree)
        said(ScienceText.stepCalibration(cal))
        said(ScienceText.stepCalibration(cal.copy(calibrated = false, ratio = null)))
    }

    @Test
    fun energyFollowsTheDayStatus() {
        val steps = MetricView(Metrics.STEPS, day, MetricStatus.OK, value = 8000.0)
        val e = MetricView(Metrics.ENERGY, day, MetricStatus.OK, value = 2150.0, value2 = 350.0, grade = Grade.C, detail = mapOf("resting" to "1600"))
        assertEquals(
            // v0.8: the energy note stands once behind "Why?" on Trends; v0.9: "~" and the hollow "○" for a rough estimate.
            "Estimated energy use: ~2,150 kcal ○ (resting ~1,600, activity ~350, likely 250–450).",
            said(ScienceText.energy(dayReport(steps, e), true)),
        )
        val partial = e.copy(status = MetricStatus.INSUFFICIENT, value2 = 200.0)
        val text = said(ScienceText.energy(dayReport(steps, partial, gapH = 3.0), true))
        assertEquals("Estimated energy use: resting ~1,600 kcal ○; activity at least 200 (3 h without data).", text)
        assertFalse("2,150" in text)
        assertTrue("so far" in said(ScienceText.energy(dayReport(steps, partial, soFar = true), true)))
        // the engine stores INSUFFICIENT energy with value = null; that is not "no step record"
        val engineLike = partial.copy(value = null)
        assertEquals(
            "resting ~1,600 kcal ○ for the whole day; activity so far ~200.",
            said(ScienceText.energy(dayReport(steps, engineLike, soFar = true), true)),
        )
        assertEquals(
            "Estimated energy use: resting ~1,600 kcal ○; activity at least 200 (3 h without data).",
            said(ScienceText.energy(dayReport(steps, engineLike, gapH = 3.0), true)),
        )
        assertEquals("Estimated energy use: no step record for this day.",
            said(ScienceText.energy(dayReport(steps, e.copy(status = MetricStatus.NO_DATA, value = null)), true)))
        assertEquals(ScienceText.PROFILE_PROMPT, said(ScienceText.energy(dayReport(steps, e), false)))
        assertFalse("burn" in ScienceText.ENERGY_NOTE.lowercase())
    }

    @Test
    fun dayHeartRateUsesUsableValuesAndCountsTheGreyed() {
        assertEquals(
            "Today: 52–115 bpm, median 70 (104 readings, 13 greyed)",
            said(ScienceText.dayHr("Today", 91, 13, 52.0, 115.0, 70.0)),
        )
        assertEquals("Today: no readings yet", said(ScienceText.dayHr("Today", 0, 0, null, null, null)))
        assertTrue("greyed" in said(ScienceText.dayHr("Today", 0, 2, null, null, null)))
    }

    // ------------------------------------------------------------ gaps, locked, gates, timing, flags, tag effects

    @Test
    fun gapTextNamesAllFiveCauses() {
        // v0.8: the gap stays named; the five causes stand once behind "Why?" (GAP_WHY).
        assertEquals("no readings 02:10–03:40", said(ScienceText.gap("02:10", "03:40")))
        val text = said(ScienceText.GAP_WHY)
        for (cause in listOf("off the finger", "on the charger", "held still for over 2½ hours", "automatic heart rate switched off", "not synced in time")) {
            assertTrue(cause in text, "$cause missing: $text")
        }
        said(ScienceText.GAP_NIGHT)
        said(ScienceText.NOT_MEASURABLE)
    }

    @Test
    fun lockedTextAndGates() {
        assertEquals(
            "Locked: needs a 25 Hz raw capture. So far: about 1.0 samples per second.",
            said(ScienceText.locked("needs a 25 Hz raw capture", "about 1.0 samples per second.")),
        )
        val g = GateView("raw_25hz", false, "no session passed", "3 sessions of 5 min at 25 Hz", "relative HRV")
        assertEquals(
            "Fast raw capture: Locked: 3 sessions of 5 min at 25 Hz. So far: no session passed. Unlocks: relative HRV.",
            said(ScienceText.gate(g)),
        )
        assertTrue(said(ScienceText.gate(g.copy(passed = true))).contains("unlocked"))
    }

    @Test
    fun timingFlagStatsAndTagEffects() {
        val t = TimingView(78.4, 7, 215.0, 45.0, 20)
        assertEquals("Sleep regularity 78 (max 100) · 7 days", saidOrNull(ScienceText.sri(t)))
        // a 20-day run still describes the 7-day index, with its share of time with data
        assertEquals(
            "Sleep regularity 78 (max 100) · 7 days, 92% with data",
            saidOrNull(ScienceText.sri(TimingView(78.4, 20, 215.0, 45.0, 20, 0.92))),
        )
        assertEquals("Average middle of sleep 03:35 (20 nights)", saidOrNull(ScienceText.midSleep(t)))
        assertEquals("Free-day shift: 45 min (free days vs work days)", saidOrNull(ScienceText.socialJetlag(t)))
        assertNull(ScienceText.sri(TimingView(null, 0, null, null, 3)))
        assertEquals("So far 9 of your nights were yellow or red. Of these, 6 have a tag.", said(ScienceText.flagStats(FlagStats(9, 6, day))))
        said(ScienceText.flagStats(FlagStats(0, 0, null)))
        val effect = TagEffectView("alcohol", Metrics.RHR, 6, 31, 3.2, 2.1, 4.9, true)
        assertEquals(
            "On nights you tagged alcohol, your resting heart rate was about 3 bpm higher (2 to 5) than on other nights. From 6 tagged and 31 other nights.",
            saidOrNull(ScienceText.tagEffect(effect)),
        )
        assertNull(ScienceText.tagEffect(effect.copy(reportable = false)))
        // clock metrics are later/earlier, durations longer/shorter, steps are plural and the day after
        val onset = said(ScienceText.tagEffect(TagEffectView("late_meal", Metrics.SLEEP_ONSET, 12, 30, 35.0, 20.0, 50.0, true))!!)
        assertTrue("bedtime was about 35 min later (20 to 50 min)" in onset, onset)
        val steps = said(ScienceText.tagEffect(TagEffectView("alcohol", Metrics.STEPS, 12, 30, -1500.0, -2500.0, -500.0, true))!!)
        assertTrue(steps.startsWith("On days after nights you tagged alcohol, your steps were about 1,500 fewer (500 to 2,500)"), steps)
        assertFalse("steps was" in steps)
    }

    @Test
    fun temperatureBadgeNeverClaimsTheSameReading() {
        val v = ValidationView(Metrics.TEMP, "Logger", "logger", true, 8, 0.0, -0.3, 0.3, null, 1.0, 0.0, true, accepted = true, deviationsOnly = true)
        val b = said(ScienceText.badge(v))
        assertFalse("reads the same" in b, b)
        assertEquals("Night-to-night changes checked against your Logger: most nights within ±0.3 °C (8 nights; few nights so far). " +
            "Absolute temperature not compared.", b)
        val flat = said(ScienceText.badge(v.copy(accepted = false, note = "too little variation to check")))
        assertTrue("too little variation to check" in flat, flat)
        // even a stored row without the flag is treated as deviations only
        assertFalse("reads the same" in said(ScienceText.badge(v.copy(deviationsOnly = false))))
    }

    @Test
    fun gradeCNeverGivesAMessageOfAnyTier() {
        for (tier in listOf(ChangeTier.NONE, ChangeTier.POSSIBLE)) {
            val c = ChangeView(Metrics.RHR, day, 7, 56.0, 2.0, tier, Direction.ABOVE, 0, false, false, "grade C", 2.0)
            val text = said(ScienceText.change(c))
            assertTrue(text.endsWith(": trend only"), text)
            assertTrue("your usual 54 bpm ±2" in text, text)
        }
    }

    @Test
    fun fixedTextsPassTheLint() {
        for (t in listOf(
            ScienceText.CANNOT_BP_GLUCOSE, ScienceText.CANNOT_SPO2, ScienceText.CANNOT_STAGES, ScienceText.CANNOT_STRESS,
            ScienceText.VENDOR_BANNER, ScienceText.UNUSUAL_EXPLAINER, ScienceText.STEPS_HAND_NOTE, ScienceText.NOT_VALIDATED,
            ScienceText.STEPS_CONTEXT, ScienceText.ENERGY_NOTE, ScienceText.PROFILE_PROMPT, ScienceText.RING_NOTE,
            ScienceText.TEMP_LOGGER_NOTE, ScienceText.WALK_INSTRUCTIONS, ScienceText.PROFILE_NOTE, ScienceText.RESET_NOTE,
            ScienceText.CARRY_OVER_NOTE, ScienceText.KEPT_OUT_NOTE, ScienceText.GREYED_LEGEND,
        )) said(t)
        assertNotNull(ScienceText.UNUSUAL_EXPLAINER.takeIf { "not validated on this ring" in it })
    }
}
