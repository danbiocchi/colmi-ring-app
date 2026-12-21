package dev.ringlab.app.ui.calibration

import dev.ringlab.app.MemoryExtraStore
import dev.ringlab.app.science.ReferenceEntryView
import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.science.UserProfile
import dev.ringlab.app.science.ValidationView
import dev.ringlab.app.ui.FakeScience
import dev.ringlab.app.ui.ReferenceInput
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Reference readings, profile and reset texts. Every sentence passes the claims lint. */
class ReferencesModelTest {
    private val day = LocalDate.of(2026, 12, 3)
    private val strap = ValidationView(Metrics.RHR, "Polar H10", "chest_strap", true, 21, -1.2, -4.1, 1.7, null, null, null, fewPairs = false)
    private val garmin = ValidationView(Metrics.RHR, "Garmin Venu Sq 2", "garmin", false, 5, 1.0, -3.0, 5.0, null, null, null, fewPairs = true)
    private val entries = listOf(
        ReferenceEntryView(1, "Polar H10", "chest_strap", Metrics.RHR, day, "night", 52.0, "bpm", Provenance.USER_ENTERED.key),
        ReferenceEntryView(2, "Polar H10", "chest_strap", Metrics.RHR, day.plusDays(1), "night", 53.0, "bpm", Provenance.EXTERNAL_IMPORT.key),
        ReferenceEntryView(3, "Garmin Venu Sq 2", "garmin", Metrics.STEPS, day, "day", 8400.0, "steps", Provenance.USER_ENTERED.key),
    )

    private fun sources(science: ScienceFacade): ScreenSources {
        val store = MemoryExtraStore()
        return ScreenSources(science, store, store, 1L, LocalDateTime.of(2026, 12, 5, 10, 0), ZoneId.of("UTC"), null, emptyList(), emptyList())
    }

    @Test
    fun theFixedTextsPassTheLint() {
        saidAll(
            listOf(
                ReferencesModel.TAG_REFEREE, ReferencesModel.TAG_CONSISTENCY, ReferencesModel.FEW_NIGHTS, ReferencesModel.NOT_ACCEPTED,
                ReferencesModel.NO_ENTRIES_TITLE, ReferencesModel.NO_ENTRIES_BODY, ReferencesModel.NEED_DEVICE, ReferencesModel.NEED_DAY,
                ReferencesModel.INTRO, ReferencesModel.NOT_READ, ReferencesModel.tempLoggerNote(),
                ReferenceInput.CSV_LABEL, ReferenceInput.CSV_EXAMPLE,
                ProfileModel.PROFILE_TITLE, ProfileModel.FREE_TITLE, ProfileModel.FREE_BODY, ProfileModel.NEED_NUMBERS, ProfileModel.NO_PROFILE,
                ProfileModel.RESET_TITLE, ProfileModel.RESET_WHEN, ProfileModel.RESET_BUTTON, ProfileModel.RESET_CONFIRM, ProfileModel.RESET_REASON,
                ScienceText.PROFILE_NOTE, ScienceText.RESET_NOTE,
            ),
        )
        assertTrue(ScienceText.TEMP_LOGGER_NOTE in ReferencesModel.tempLoggerDetail())
        for (k in ReferencesModel.KINDS) said(ReferencesModel.kindLabel(k))
        for (m in ReferenceInput.metrics(true)) {
            said(ReferencesModel.metricLabel(m)); said(ReferenceInput.hint(m)); said(ReferencesModel.contextLine(m))
        }
    }

    @Test
    fun buildReadsEntriesComparisonsAndTheSensor() {
        val fake = FakeScience(nightOf = { error("not read") }, validationList = listOf(strap), temperature = true)
        val science = object : ScienceFacade by fake {
            override fun referenceEntries() = entries
        }
        val view = ReferencesModel.build(sources(science))
        saidAll(view.allText())
        assertEquals(listOf("Polar H10", "Garmin Venu Sq 2"), view.devices)
        assertEquals(2, view.groups.size)
        assertEquals(1, view.comparisons.size)
        assertTrue(view.hasTemperature)
    }

    @Test
    fun entriesAreGroupedByDeviceWithTheirIds() {
        val view = ReferencesModel.of(listOf("Polar H10"), entries, emptyList(), hasTemperature = false)
        saidAll(view.allText())
        assertEquals(listOf("Polar H10", "Garmin Venu Sq 2"), view.groups.map { it.device })
        assertEquals(listOf("2 entries", "1 entry"), view.groups.map { it.count })
        assertEquals(listOf(1L, 2L), view.groups[0].entries.map { it.id })
        // The day as on every other screen and the value first; what and how in the line under it.
        fun day(d: Int) = dev.ringlab.app.ui.Formats.dayLabel(java.time.LocalDate.of(2026, 12, d))
        assertEquals("${day(3)} · 52 bpm", view.groups[0].entries[0].text)
        assertEquals("Resting heart rate · night · typed", view.groups[0].entries[0].sub)
        assertEquals("${day(4)} · 53 bpm", view.groups[0].entries[1].text)
        assertEquals("Resting heart rate · night · imported", view.groups[0].entries[1].sub)
        assertEquals("${day(3)} · 8400 steps", view.groups[1].entries[0].text)
        assertEquals("Steps · day · typed", view.groups[1].entries[0].sub)
    }

    @Test
    fun nothingStoredMeansEveryMetricIsNotValidated() {
        val view = ReferencesModel.of(emptyList(), emptyList(), emptyList(), hasTemperature = false)
        assertTrue(view.groups.isEmpty())
        assertTrue(view.comparisons.isEmpty())
        assertEquals(listOf("Resting heart rate", "Time in bed", "Steps"), view.notValidated)
        assertEquals(
            listOf("Resting heart rate", "Time in bed", "Steps", "Finger temperature"),
            ReferencesModel.of(emptyList(), emptyList(), emptyList(), hasTemperature = true).notValidated,
        )
    }

    @Test
    fun checkedAgainstOnlyForARefereeDevice() {
        val referee = ReferencesModel.card(strap)
        assertEquals("Resting heart rate", referee.title)
        assertEquals(said(ScienceText.badge(strap)), referee.text)
        assertTrue(referee.text.startsWith("Checked against your Polar H10"))
        assertEquals("checked against a reference", said(referee.tag))
        assertTrue(referee.referee)
        assertFalse(referee.fewNights)

        val other = ReferencesModel.card(garmin)
        assertTrue(said(other.text).startsWith("Consistency with your Garmin Venu Sq 2"))
        assertFalse("Checked against" in other.text)
        assertTrue("few nights so far" in other.text)
        assertEquals("consistency only · few nights so far", said(other.tag))
        assertFalse(other.referee)
        assertTrue(other.fewNights)
    }

    @Test
    fun aComparedMetricLeavesTheNotValidatedList() {
        val view = ReferencesModel.of(listOf("Polar H10"), entries, listOf(strap), hasTemperature = false)
        assertEquals(listOf("Time in bed", "Steps"), view.notValidated)
    }

    @Test
    fun aTemperatureComparisonThatIsNotAcceptedSaysSo() {
        val logger = ValidationView(
            Metrics.TEMP, "iButton", "logger", true, 8, 0.0, -0.9, 0.9, null, null, null, fewPairs = false,
            accepted = false, deviationsOnly = true, note = "too coarse to trust small changes",
        )
        val card = ReferencesModel.card(logger)
        assertEquals("checked against a reference · not accepted", said(card.tag))
        assertTrue("Absolute temperature not compared." in said(card.text))
    }

    @Test
    fun theFormSaysWhatIsMissingInOrder() {
        val (ok, why) = ReferenceInput.check(Metrics.RHR, "54")
        assertEquals(54.0, ok)
        assertEquals(ReferencesModel.NEED_DEVICE, ReferencesModel.formReason(" ", "2026-12-04", "54", why))
        assertEquals(ReferencesModel.NEED_DAY, ReferencesModel.formReason("Polar H10", "4 Dec", "54", why))
        assertNull(ReferencesModel.formReason("Polar H10", "2026-12-04", "", "Type a value."))
        assertNull(ReferencesModel.formReason("Polar H10", "2026-12-04", "54", why))
        val (bad, badWhy) = ReferenceInput.check(Metrics.RHR, "540")
        assertNull(bad)
        assertEquals(said(badWhy!!), ReferencesModel.formReason("Polar H10", "2026-12-04", "540", badWhy))

        assertTrue(ReferencesModel.canSave("Polar H10", " 2026-12-04 ", ok))
        assertFalse(ReferencesModel.canSave("", "2026-12-04", ok))
        assertFalse(ReferencesModel.canSave("Polar H10", "yesterday", ok))
        assertFalse(ReferencesModel.canSave("Polar H10", "2026-12-04", bad))
        assertEquals(LocalDate.of(2026, 12, 4), ReferencesModel.day("2026-12-04"))
        assertNull(ReferencesModel.day("2026-13-04"))
    }

    @Test
    fun theContextIsTheOneThatPairs() {
        assertEquals("Context: night", ReferencesModel.contextLine(Metrics.RHR))
        assertEquals("Context: day", ReferencesModel.contextLine(Metrics.STEPS))
        assertEquals("Context: morning", ReferencesModel.contextLine(ReferenceInput.RMSSD_MS))
        assertEquals("chest strap", ReferencesModel.kindLabel("chest_strap"))
        assertEquals("HRV (RMSSD, ms)", ReferencesModel.metricLabel(ReferenceInput.RMSSD_MS))
        assertTrue(ReferencesModel.DEFAULT_KIND in ReferencesModel.KINDS)
    }

    @Test
    fun theProfileFormKeepsItsChecks() {
        assertEquals(UserProfile(true, 1990, 178, 72.5), ProfileModel.parse(true, " 1990", "178 ", "72.5"))
        assertNull(ProfileModel.parse(false, "1990", "178.5", "72"))
        assertNull(ProfileModel.parse(false, "", "178", "72"))
        assertNull(ProfileModel.reason(true, "", "", ""))
        assertNull(ProfileModel.reason(true, "1990", "178", "72"))
        assertEquals(ProfileModel.NEED_NUMBERS, ProfileModel.reason(true, "1990", "178", "heavy"))
        assertEquals("72", ProfileModel.weight(72.0))
        assertEquals("72.5", ProfileModel.weight(72.5))
    }

    @Test
    fun theFreeDays() {
        val fake = FakeScience(nightOf = { error("not read") }, profileValue = UserProfile(false, 1985, 165, 60.0))
        val view = ProfileModel.build(sources(fake))
        assertEquals(UserProfile(false, 1985, 165, 60.0), view.profile)
        assertEquals(setOf(6, 7), view.freeWeekdays)
        assertEquals(said("Sat, Sun"), ProfileModel.freeText(view.freeWeekdays))
        assertEquals(setOf(5, 6, 7), ProfileModel.toggled(view.freeWeekdays, 5, true))
        assertEquals(setOf(7), ProfileModel.toggled(view.freeWeekdays, 6, false))
        assertEquals(said("none"), ProfileModel.freeText(emptySet()))
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), ProfileModel.WEEKDAYS.map { it.first })
    }
}
