package dev.ringlab.app.ui.rings

import dev.ringlab.app.MemoryExtraStore
import dev.ringlab.app.MemoryStore
import dev.ringlab.app.data.Coverage
import dev.ringlab.app.data.StoredDevice
import dev.ringlab.app.science.BaselineView
import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.science.UserProfile
import dev.ringlab.app.ui.CalibrationModel
import dev.ringlab.app.ui.FakeScience
import dev.ringlab.app.ui.ReferenceEntryLine
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Rings tab model. Every sentence goes through the claims lint. */
class RingsModelTest {
    private val today: LocalDate = FakeScience.TODAY
    private val now: LocalDateTime = today.atTime(10, 30)
    private val locked = MetricView(Metrics.LN_RMSSD, today, MetricStatus.LOCKED, reason = "needs a 25 Hz raw capture")

    private fun metric(name: String, grade: Grade?, provenance: Provenance = Provenance.RING_REPORTED, value: Double? = 54.0, status: MetricStatus = MetricStatus.OK, baseline: BaselineView? = null) =
        MetricView(name, today, status, value = value, provenance = provenance, grade = grade, baseline = baseline)

    private fun night(
        rhr: MetricView? = metric(Metrics.RHR, Grade.B),
        window: MetricView? = metric(Metrics.SLEEP_TIB, Grade.B, value = 410.0),
        temp: MetricView? = metric(Metrics.TEMP, Grade.C, value = 33.4),
        detail: Map<String, String> = emptyMap(),
    ) = NightReport(
        today, hasData = rhr != null || window != null, window = window, asleep = null, rhr = rhr, temp = temp,
        hrv = locked, breathing = locked.copy(metric = Metrics.BREATHING),
        flag = NightFlag.LEARNING, flagDetail = detail, tags = emptyList(), gapsText = emptyList(),
    )

    private fun day(steps: MetricView?) = DayReport(today, 90, 5, 52.0, 120.0, 68.0, steps, null, emptyList(), soFar = true)

    private val notCalibrated = StepCalibrationView(false, null, null, null, mapOf("slow" to 1))
    private val calibrated = StepCalibrationView(true, 1.06, 1.04, 1.07, mapOf("slow" to 1, "normal" to 1, "brisk" to 1), pacesAgree = true)

    private fun lint(rows: List<HeroRow>): List<HeroRow> {
        for (r in rows) {
            said(r.title)
            said(r.badge)
        }
        return rows
    }

    // ---------------------------------------------------------------- hero rows

    @Test
    fun theHeroRowsFollowTheStoredGradesAndNeverSayRawSignal() {
        val rows = lint(RingsModel.heroRows(night(), day(metric(Metrics.STEPS, Grade.C, value = 6200.0)), notCalibrated, hasTemperature = true))
        assertEquals(
            listOf(
                HeroRow(TrustMarkKind.HALF, "Resting heart rate, sleep window", "ring estimate"),
                HeroRow(TrustMarkKind.HOLLOW, "Steps, finger temperature", "rough estimate"),
                HeroRow(TrustMarkKind.DASHED, "HRV, stress and SpO2 numbers", "made up by the ring's software · not used"),
            ),
            rows,
        )
        // nothing on this ring is computed from a raw signal
        assertTrue(rows.none { it.mark == TrustMarkKind.SOLID })
        assertTrue(rows.none { "raw signal" in it.badge || "computed by the app" in it.badge })
    }

    @Test
    fun onFirmware10TheHrvRowSaysNotValidatedInsteadOfMadeUp() {
        // v0.11: the ring's own HRV / stress / SpO2 numbers are not made up on 1.0, but still not used
        val rows = lint(RingsModel.heroRows(night(), day(metric(Metrics.STEPS, Grade.C, value = 6200.0)), notCalibrated, hasTemperature = true, firmware10 = true))
        val ring = rows.last()
        assertEquals(TrustMarkKind.DASHED, ring.mark)
        assertEquals("HRV, stress and SpO2 numbers", ring.title)
        assertTrue("made up" !in ring.badge, ring.badge)
        assertTrue("not validated" in ring.badge && "not used" in ring.badge, ring.badge)
        // the other rows are as on older firmware
        assertEquals(
            RingsModel.heroRows(night(), day(metric(Metrics.STEPS, Grade.C, value = 6200.0)), notCalibrated, hasTemperature = true).dropLast(1),
            rows.dropLast(1),
        )
    }

    @Test
    fun aRingEstimateStoredWithGradeAIsStillHalf() {
        val rows = lint(RingsModel.heroRows(night(rhr = metric(Metrics.RHR, Grade.A), window = metric(Metrics.SLEEP_TIB, Grade.A)), null, null, false))
        assertEquals(HeroRow(TrustMarkKind.HALF, "Resting heart rate, sleep window", "ring estimate"), rows[0])
    }

    @Test
    fun metricsOfOneRowWithDifferentGradesGetTheirOwnRows() {
        val rows = lint(
            RingsModel.heroRows(
                night(rhr = metric(Metrics.RHR, Grade.C)),
                day(metric(Metrics.STEPS, Grade.B, value = 6200.0)), calibrated, hasTemperature = true,
            ),
        )
        assertEquals(
            listOf(
                HeroRow(TrustMarkKind.HOLLOW, "Resting heart rate", "rough estimate"),
                HeroRow(TrustMarkKind.HALF, "Sleep window", "ring estimate"),
                HeroRow(TrustMarkKind.HALF, "Steps", "ring estimate"),
                HeroRow(TrustMarkKind.HOLLOW, "Finger temperature", "rough estimate"),
            ),
            rows.dropLast(1),
        )
        assertEquals(TrustMarkKind.DASHED, rows.last().mark)
    }

    @Test
    fun aGreyedNightValueIsShownDashedNeverBetter() {
        val rows = lint(RingsModel.heroRows(night(rhr = metric(Metrics.RHR, Grade.X, Provenance.LIKELY_SUBSTITUTED)), null, null, false))
        assertEquals(HeroRow(TrustMarkKind.DASHED, "Resting heart rate", "may be filled in by the ring's software"), rows[0])
        assertEquals(HeroRow(TrustMarkKind.HALF, "Sleep window", "ring estimate"), rows[1])
    }

    @Test
    fun withoutANightNothingIsGradedAndNoGradeLetterIsShown() {
        val none = lint(RingsModel.heroRows(null, null, null, hasTemperature = true))
        assertEquals(HeroRow(TrustMarkKind.HOLLOW, "Resting heart rate, sleep window", RingsModel.NOT_GRADED), none[0])
        assertEquals(HeroRow(TrustMarkKind.HOLLOW, "Steps, finger temperature", RingsModel.NOT_GRADED), none[1])
        assertEquals(3, none.size)
        // a gap night: views without a value, or with status NO_DATA, are not graded either
        val gap = RingsModel.heroRows(
            night(rhr = metric(Metrics.RHR, Grade.B, value = null), window = metric(Metrics.SLEEP_TIB, Grade.B, status = MetricStatus.NO_DATA), temp = null),
            day(null), null, hasTemperature = false,
        )
        assertEquals(HeroRow(TrustMarkKind.HOLLOW, "Resting heart rate, sleep window", RingsModel.NOT_GRADED), gap[0])
        assertEquals(HeroRow(TrustMarkKind.HOLLOW, "Steps", RingsModel.NOT_GRADED), gap[1])
        // a value whose stored provenance is "no data" carries no grade
        val noProvenance = RingsModel.heroRows(night(rhr = metric(Metrics.RHR, Grade.B, Provenance.NO_DATA), window = null), null, null, false)
        assertEquals(HeroRow(TrustMarkKind.HOLLOW, "Resting heart rate, sleep window", RingsModel.NOT_GRADED), noProvenance[0])
    }

    @Test
    fun stepsWithoutAStoredGradeTakeTheCountedWalks() {
        assertEquals(HeroRow(TrustMarkKind.HOLLOW, "Steps", "rough estimate"), RingsModel.heroRows(null, day(null), notCalibrated, false)[1])
        assertEquals(HeroRow(TrustMarkKind.HALF, "Steps", "ring estimate"), RingsModel.heroRows(null, day(null), calibrated, false)[1])
        // calibrated but the paces disagree: still a rough estimate
        assertEquals(
            HeroRow(TrustMarkKind.HOLLOW, "Steps", "rough estimate"),
            RingsModel.heroRows(null, null, calibrated.copy(pacesAgree = false), false)[1],
        )
        // the stored grade of today wins over the calibration
        assertEquals(
            HeroRow(TrustMarkKind.HOLLOW, "Steps", "rough estimate"),
            RingsModel.heroRows(null, day(metric(Metrics.STEPS, Grade.C, value = 100.0, status = MetricStatus.INSUFFICIENT)), calibrated, false)[1],
        )
    }

    @Test
    fun aRingWithoutTheSensorHasNoTemperatureInTheRows() {
        val rows = RingsModel.heroRows(night(), null, notCalibrated, hasTemperature = false)
        assertTrue(rows.none { "temperature" in it.title.lowercase() })
    }

    @Test
    fun theLastRowNeverShowsANumber() {
        val last = RingsModel.heroRows(night(), null, null, true).last()
        assertFalse(last.title.any { it.isDigit() && it != '2' }, last.title) // "SpO2" only
        assertFalse(last.badge.any { it.isDigit() }, last.badge)
        assertTrue(last.badge.endsWith("not used"))
    }

    // ---------------------------------------------------------------- hero texts

    @Test
    fun connectionWords() {
        assertEquals("Connected", said(RingsModel.connectionWord(connected = true, connecting = false)))
        assertEquals("Connected", RingsModel.connectionWord(connected = true, connecting = true))
        assertEquals("Connecting", said(RingsModel.connectionWord(connected = false, connecting = true)))
        assertEquals("Not connected", said(RingsModel.connectionWord(connected = false, connecting = false)))
    }

    @Test
    fun syncedText() {
        assertEquals("not synced yet", said(RingsModel.syncedText(null, now)))
        assertEquals("synced 09:12", said(RingsModel.syncedText(today.atTime(9, 12), now)))
        assertEquals("synced yesterday 21:40", said(RingsModel.syncedText(today.minusDays(1).atTime(21, 40), now)))
        assertEquals("synced 3 Dec", said(RingsModel.syncedText(LocalDate.of(2026, 12, 3).atTime(8, 0), now)))
    }

    @Test
    fun theBatteryTextHasNoRemainingTime() {
        assertEquals("62%", said(RingsModel.batteryText(62, charging = false)))
        assertEquals("62% · charging", said(RingsModel.batteryText(62, charging = true)))
        assertEquals("battery not read", said(RingsModel.batteryText(null, charging = false)))
        for (t in listOf(RingsModel.batteryText(62, false), RingsModel.batteryText(5, true))) {
            assertFalse("day" in t || "hour" in t || "about" in t, t)
        }
    }

    @Test
    fun theRingTitle() {
        assertEquals("R09_1234", RingsModel.ringTitle("R09_1234", "old name", "AA:BB"))
        assertEquals("old name", RingsModel.ringTitle(null, "old name", "AA:BB"))
        assertEquals("AA:BB", RingsModel.ringTitle(" ", null, "AA:BB"))
        assertEquals("No ring yet", said(RingsModel.ringTitle(null, null, null)))
    }

    // ---------------------------------------------------------------- your usual

    @Test
    fun theUsualGoesFromLearningToProvisionalToSettled() {
        fun check(u: UsualProgress): UsualProgress {
            said(u.title); said(u.meta); said(u.body)
            assertTrue(u.have in 0..u.need, "$u")
            return u
        }
        val unknown = check(RingsModel.usual(null))
        assertEquals("Your usual", unknown.title)
        assertEquals("not worked out yet", unknown.meta)
        assertEquals(0 to 14, unknown.have to unknown.need)

        val zero = check(RingsModel.usual(0))
        assertEquals(Triple("Your usual · learning", "0 of 14 nights", 0), Triple(zero.title, zero.meta, zero.have))
        val nine = check(RingsModel.usual(9))
        assertEquals("9 of 14 nights", nine.meta)
        assertEquals(9 to 14, nine.have to nine.need)
        assertTrue("Comparisons start after 14 usable nights" in nine.body)
        assertEquals("Your usual · learning", check(RingsModel.usual(13)).title)

        val fourteen = check(RingsModel.usual(14))
        assertEquals("Your usual · provisional", fourteen.title)
        assertEquals("14 of 28 nights", fourteen.meta)
        assertEquals(14 to 28, fourteen.have to fourteen.need)
        val twentyTwo = check(RingsModel.usual(22))
        assertEquals("22 of 28 nights", twentyTwo.meta)
        assertTrue("too early to say" in twentyTwo.body)
        assertEquals("Your usual · provisional", check(RingsModel.usual(27)).title)

        val settled = check(RingsModel.usual(28))
        // the nights stand in the line under it, not in a chip as well.
        assertEquals("Your usual", settled.title)
        assertEquals("", settled.meta)
        assertTrue("from 28 nights" in settled.body)
        assertEquals(28 to 28, settled.have to settled.need)
        val long = check(RingsModel.usual(60))
        assertEquals("", long.meta)
        assertEquals(28 to 28, long.have to long.need)
        assertTrue("from 60 nights" in long.body)
    }

    @Test
    fun theUsualNightsComeFromTheNightNeverFromAFixedNumber() {
        assertEquals(19, RingsModel.usualNights(night(detail = mapOf("usualNights" to "19", "baselineNights" to "12"))))
        val base = BaselineView(BaselineState.PROVISIONAL, 16, 54.0, 2.0, 1.0, 0.0, 0.0)
        assertEquals(16, RingsModel.usualNights(night(rhr = metric(Metrics.RHR, Grade.B, baseline = base))))
        assertEquals(null, RingsModel.usualNights(night()))
    }

    // ---------------------------------------------------------------- stored rings, data

    private val r09 = StoredDevice(1, "AA:BB:CC:DD:E0:07", "R09_TEST", "R09", "RT09CR2", "3.10.25")
    private val r12 = StoredDevice(2, "AA:BB:CC:DD:EE:FF", null, "R12", null, null)
    private val bare = StoredDevice(3, "11:22:33:44:55:66", " ", null, null, null)

    @Test
    fun otherStoredRingsShowNameModelAndAddressOnly() {
        val rows = RingsModel.otherRings(listOf(r09, r12, bare), shownId = 1)
        assertEquals(
            listOf(
                // the address on its own mono line.
                StoredRingRow(2, "(no name)", "stored · not connected · R12", "AA:BB:CC:DD:EE:FF"),
                StoredRingRow(3, "(no name)", "stored · not connected", "11:22:33:44:55:66"),
            ),
            rows,
        )
        for (r in rows) {
            said(r.title); said(r.sub)
            // no "last seen", no tap-event claim
            assertFalse("last seen" in r.sub || "tap" in r.sub, r.sub)
        }
        assertEquals(emptyList(), RingsModel.otherRings(listOf(r09), shownId = 1))
        assertEquals("R09_TEST", RingsModel.deviceTitle(r09))
        assertEquals("R09 · AA:BB:CC:DD:E0:07", RingsModel.deviceSub(r09))
    }

    @Test
    fun theDataSummarySaysOnlyWhatTheCoverageGives() {
        assertEquals("Stored on this phone · export", said(RingsModel.dataSummary(null)))
        assertEquals("Nothing stored yet · export", said(RingsModel.dataSummary(emptyList())))
        val cov = listOf(
            Coverage("hr", "2026-11-04T10:00:00Z", "2026-12-05T08:00:00Z", 4000),
            Coverage("steps", "2026-11-02T00:00:00Z", "2026-12-05T08:00:00Z", 900),
        )
        assertEquals("Stored since 2 Nov 2026 · export", said(RingsModel.dataSummary(cov)))
        assertEquals("Stored on this phone · export", RingsModel.dataSummary(listOf(Coverage("hr", "?", "?", 1))))
        assertEquals("Stored on this phone · export", RingsModel.dataSummary(listOf(Coverage("hr", "2026-13-40", "?", 1))))
    }

    // ---------------------------------------------------------------- calibration rows

    @Test
    fun theCountedWalksRow() {
        val none = CalibrationModel()
        assertEquals("Reading …", RingsModel.walksSub(false, none))
        assertEquals("Steps not calibrated", said(RingsModel.walksSub(true, none)))
        assertEquals("0 of 3 paces", said(RingsModel.walksValue(none)))
        val one = CalibrationModel(walksByPace = notCalibrated.walksByPace, stepCalibration = ScienceText.stepCalibration(notCalibrated))
        assertEquals("1 of 3 paces", RingsModel.walksValue(one))
        assertEquals("Steps not calibrated", said(RingsModel.walksSub(true, one)))
        val all = CalibrationModel(walksByPace = calibrated.walksByPace + ("slow" to 4), stepCalibration = ScienceText.stepCalibration(calibrated))
        assertEquals("3 of 3 paces", RingsModel.walksValue(all))
        assertEquals(said(ScienceText.stepCalibration(calibrated)), RingsModel.walksSub(true, all))
        // an unknown pace name never counts
        assertEquals(0, RingsModel.pacesDone(CalibrationModel(walksByPace = mapOf("sprint" to 2, "slow" to 0))))
    }

    @Test
    fun theReferenceReadingsRow() {
        assertEquals("Reading …", RingsModel.referencesSub(false, CalibrationModel()))
        assertEquals("none yet · not validated", said(RingsModel.referencesSub(true, CalibrationModel())))
        val entries = listOf(ReferenceEntryLine(1, "Polar H10", "2026-12-03  Resting heart rate 52 bpm (night, typed)"))
        assertEquals(
            "Polar H10 · 1 entry · no comparison yet",
            said(RingsModel.referencesSub(true, CalibrationModel(references = listOf("Polar H10"), entries = entries))),
        )
        assertEquals(
            "Polar H10, Garmin Venu Sq 2 · 2 entries · no comparison yet",
            said(RingsModel.referencesSub(true, CalibrationModel(references = listOf("Garmin Venu Sq 2"), entries = entries + entries))),
        )
        assertEquals("Polar H10 · no comparison yet", said(RingsModel.referencesSub(true, CalibrationModel(references = listOf("Polar H10")))))
        val v = "Resting heart rate: Consistency with your Garmin Venu Sq 2: reads 1 bpm lower on average, most nights within -4 to +2 bpm (21 nights)."
        assertEquals(v, said(RingsModel.referencesSub(true, CalibrationModel(validations = listOf(v), entries = entries))))
        assertEquals("$v (+1 more)", said(RingsModel.referencesSub(true, CalibrationModel(validations = listOf(v, "Steps: x")))))
    }

    @Test
    fun theProfileRow() {
        assertEquals("Reading …", RingsModel.profileSub(false, CalibrationModel()))
        assertEquals(
            "not set · free days: Sat, Sun",
            said(RingsModel.profileSub(true, CalibrationModel())),
        )
        val p = CalibrationModel(profile = UserProfile(true, 1990, 180, 75.0), freeWeekdays = setOf(7, 5))
        assertEquals("male, born 1990, 180 cm, 75 kg · free days: Fri, Sun", said(RingsModel.profileSub(true, p)))
        val q = CalibrationModel(profile = UserProfile(false, 1985, 165, 61.5), freeWeekdays = emptySet())
        assertEquals("female, born 1985, 165 cm, 61.5 kg · free days: none", said(RingsModel.profileSub(true, q)))
        assertEquals("Mon, Sun", RingsModel.freeDaysText(setOf(7, 1, 9, 0)))
    }

    @Test
    fun theFixedLinesPassTheLint() {
        for (t in listOf(
            RingsModel.READING, RingsModel.NOT_SYNCED, RingsModel.NOT_WORKED_OUT, RingsModel.NOT_GRADED, RingsModel.DATA_FALLBACK,
            RingsModel.NO_RING_TITLE, RingsModel.NO_RING_BODY, RingsModel.USUAL_OF, RingsModel.RESET_SUB, RingsModel.LEGEND_SUB,
            RingsModel.DETAIL_SUB, RingsModel.SETTINGS_SUB, RingsModel.DEVELOPER_SUB, RingsModel.PICK_SUB, RingsModel.PICK_FIRST_SUB,
        )) assertTrue(said(t).isNotBlank())
    }

    // ---------------------------------------------------------------- build

    private fun sources(science: FakeScience, lastSync: LocalDateTime?, devices: List<StoredDevice> = listOf(r09, r12)): ScreenSources {
        val store = MemoryStore()
        return ScreenSources(science, store, MemoryExtraStore(store), 1, now, ZoneId.of("UTC"), lastSync, emptyList(), devices)
    }

    @Test
    fun buildReadsTheSourcesOnce() {
        val science = FakeScience(temperature = true, nightOf = { night(detail = mapOf("usualNights" to "22")) }, calibration = calibrated)
        val view = RingsModel.build(sources(science, today.atTime(9, 12)))
        assertEquals("synced 09:12", view.synced)
        assertEquals("Your usual · provisional", view.usual.title)
        assertEquals("22 of 28 nights", view.usual.meta)
        assertEquals(listOf(StoredRingRow(2, "(no name)", "stored · not connected · R12", "AA:BB:CC:DD:EE:FF")), view.otherRings)
        assertEquals("Nothing stored yet · export", view.dataSummary)
        assertEquals(TrustMarkKind.HALF, view.heroRows.first().mark)
        assertEquals(TrustMarkKind.DASHED, view.heroRows.last().mark)
        lint(view.heroRows)
        // one read each: night, day, step calibration, temperature
        assertEquals(4, science.dbCalls)
    }

    @Test
    fun aFailingScienceReadLeavesTheHonestEmptyForm() {
        val science = FakeScience(nightOf = { throw IllegalStateException("no table") })
        val view = RingsModel.build(sources(science, null, devices = listOf(r09)))
        assertEquals("not synced yet", view.synced)
        assertEquals("not worked out yet", view.usual.meta)
        assertEquals(0, view.usual.have)
        assertEquals(RingsModel.NOT_GRADED, view.heroRows.first().badge)
        assertEquals(emptyList(), view.otherRings)
    }
}
