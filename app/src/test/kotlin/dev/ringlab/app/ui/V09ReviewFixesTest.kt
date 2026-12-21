package dev.ringlab.app.ui

import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.ui.nights.NightsFixture
import dev.ringlab.app.ui.home.SyncCard
import dev.ringlab.app.ui.trends.TrendRowModel
import dev.ringlab.app.ui.trends.TrendLocked
import dev.ringlab.app.ui.trends.TrendsModel
import dev.ringlab.app.ui.trends.TrendsView
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The fixes of the v0.9 review. Pure, offline. */
class V09ReviewFixesTest {
    private val day = LocalDate.of(2026, 12, 4)

    /** A bpm value with no "~" right before it (and not a count such as "235 readings"). */
    private val bareBpm = Regex("""(?<![~\d–-])\d+(?:[–-]\d+)? bpm""")

    // ------------------------------------------------------------ ring heart-rate numbers carry "~"

    @Test
    fun homeAndDataHeartRateLinesCarryTheMark() {
        assertEquals("Last stored: ~78 bpm, 4 min ago", HomeTexts.lastStoredLine("Last stored: 78 bpm, 4 min ago"))
        assertEquals("Last stored: ~78 bpm, 4 min ago (live)", HomeTexts.lastStoredLine("Last stored: 78 bpm, 4 min ago (live)"))
        // no value shown: unchanged
        assertEquals("Last stored: nothing yet", HomeTexts.lastStoredLine("Last stored: nothing yet"))
        val none = "Last stored: no usable reading (newest 3 min ago: may be filled in by the ring's software)"
        assertEquals(none, HomeTexts.lastStoredLine(none))

        val today = ScienceText.dayHr("Today", 227, 8, 59.0, 83.0, 69.0)
        val shown = HomeTexts.estimateWords(today)
        assertEquals("Today: ~59–83 bpm, median ~69 (235 readings, 8 greyed)", shown)
        val data = Estimate.dayHr("  " + ScienceText.dayHr("Heart rate", 227, 8, 59.0, 83.0, 69.0))
        assertEquals("  Heart rate: ~59–83 bpm, median ~69 (235 readings, 8 greyed)", data)
        // words only (no value): unchanged
        assertEquals("Today: no readings yet", Estimate.dayHr("Today: no readings yet"))
        assertEquals(
            "Live today: ~58-74 bpm, avg ~63 (412 readings)",
            HomeTexts.estimateWords("Live today (ring estimate): 58-74 bpm, avg 63 (412 readings)"),
        )
        for (line in listOf(shown, data, HomeTexts.lastStoredLine("Last stored: 78 bpm, 4 min ago"))) {
            assertFalse(bareBpm.containsMatchIn(line), line)
        }
    }

    @Test
    fun recentRowsCarryTheMarkInTheSameColumnAndGreyedRowsDoNot() {
        assertEquals("19:30  ~78  █████████", HomeTexts.recentRow("19:30   78  █████████"))
        assertEquals("19:30 ~100  ██████████", HomeTexts.recentRow("19:30  100  ██████████"))
        // greyed: no "~", the word
        assertEquals("19:35   99  ██████████ greyed", HomeTexts.recentRow("19:35   99  ██████████ ~"))
        // a gap row passes
        assertEquals("— no readings 17:00-18:00 —", HomeTexts.recentRow("— no readings 17:00-18:00 —"))
        // the value column ends at the same place in all three
        val a = HomeTexts.recentRow("19:30   78  ███")
        val b = HomeTexts.recentRow("19:25  101  ███")
        val c = HomeTexts.recentRow("19:20   99  ███ ~")
        assertEquals(a.indexOf("  █"), b.indexOf("  █"))
        assertEquals(a.indexOf("  █"), c.indexOf("  █"))
    }

    // ------------------------------------------------------------ greyed (grade X) never gets "~"

    private fun window(grade: Grade) = MetricView(
        Metrics.SLEEP_TIB, day, MetricStatus.OK, value = 410.0, provenance = Provenance.RING_REPORTED, grade = grade,
        detail = mapOf("onset" to "00:55", "wake" to "07:45", "onsetUnc" to "30", "wakeUnc" to "30", "source" to "app", "gapMin" to "0"),
    )

    @Test
    fun sleepWindowOfGradeXHasNoTilde() {
        assertEquals("in bed ~00:55–07:45 ±30 min", ScienceText.sleepWindow(window(Grade.B)))
        assertEquals("in bed 00:55–07:45 ±30 min greyed", ScienceText.sleepWindow(window(Grade.X)))
    }

    @Test
    fun restingHrOfGradeXHasNoTildeAndKeepsItsWord() {
        fun rhr(g: Grade) = MetricView(
            Metrics.RHR, day, MetricStatus.OK, value = 62.0, n = 61, coverage = 61.0 / 82, provenance = Provenance.RING_REPORTED, grade = g,
        )
        assertEquals("~62 bpm (61 of 82 expected readings)", ScienceText.restingHr(rhr(Grade.B)))
        assertEquals("~62 bpm ○ (61 of 82 expected readings)", ScienceText.restingHr(rhr(Grade.C)))
        assertEquals("62 bpm greyed (61 of 82 expected readings)", ScienceText.restingHr(rhr(Grade.X)))
    }

    @Test
    fun stepsOfGradeXHaveNoTilde() {
        fun d(g: Grade) = DayReport(
            day, 0, 0, null, null, null,
            steps = MetricView(Metrics.STEPS, day, MetricStatus.OK, value = 9835.0, provenance = Provenance.RING_REPORTED, grade = g),
            energy = null, gaps = emptyList(),
        )
        assertEquals("~9,835 steps ○ (ring count)", ScienceText.steps(d(Grade.C)))
        assertEquals("9,835 steps greyed (ring count)", ScienceText.steps(d(Grade.X)))
    }

    @Test
    fun theHomeHeroClockHasNoTildeWhenGreyed() {
        assertEquals("~", Estimate.tildeFor(TrustMarkKind.HALF))
        assertEquals("~", Estimate.tildeFor(TrustMarkKind.HOLLOW))
        assertEquals("", Estimate.tildeFor(TrustMarkKind.DASHED))
        assertEquals("", Estimate.tildeFor(TrustMarkKind.NONE))
    }

    // ------------------------------------------------------------ the Data day card keeps the edge detail behind "Why?"

    @Test
    fun theDataDayHasAWhyRowForTheEdges() {
        val night = NightsFixture.night(
            day,
            windowDetail = window(Grade.B).detail + mapOf(
                "source" to "app+vendor_hint", "edgeDisagrees" to "true", "stillEnd" to "08:00", "vendorEnd" to "06:47",
                "stillStart" to "00:55", "vendorStart" to "00:50",
            ),
        )
        val dayReport = DayReport(day, 0, 0, null, null, null, steps = null, energy = null, gaps = emptyList())
        val text = ScienceSummary.format(dayReport, night, hasTemperature = false)
        val why = text.lines().single { ScienceSummary.whyRow(it) }
        assertEquals(
            "${ScienceText.RING_RECORD_WHY} Wake: still until 08:00; ring's record ends 06:47.",
            ScienceSummary.whyText(why),
        )
        // the face rows no longer hold it
        assertTrue(text.lines().filterNot { ScienceSummary.whyRow(it) }.none { "ring's record" in it })
    }

    // ------------------------------------------------------------ keys only over what they explain

    private fun view(rows: List<TrendRowModel>) = TrendsView(
        TrendsModel.INTRO, "", "", null, rows, emptyList(), TrendLocked("t", "x", locked = true), "l", "s",
    )

    @Test
    fun theTrendKeyAndTheChipStandOnlyOverWhatTheyExplain() {
        val empty = view(listOf(TrendRowModel(Metrics.RHR, "Resting heart rate", TrustMarkKind.NONE, null, "–", "no reading yet · learning 0 of 14")))
        assertFalse(empty.trendKey())
        assertFalse(empty.anyValue())
        assertFalse(TrendsModel.TREND_KEY in empty.allText())
        val rough = view(listOf(TrendRowModel(Metrics.RHR, "Resting heart rate", TrustMarkKind.HOLLOW, null, "57 bpm", "your usual 55 ±1 · trend only")))
        assertTrue(rough.trendKey())
        assertTrue(rough.anyValue())
        assertTrue(TrendsModel.TREND_KEY in rough.allText())
        // The key has no arrow ("→" means "go there")
        assertFalse("→" in TrendsModel.INTRO + TrendsModel.TREND_KEY)
    }

    // ------------------------------------------------------------ sync state as a glyph

    @Test
    fun theSyncStateIsAGlyphWithWords() {
        val today = SyncCard("Synced 09:12", null, syncedToday = true, neverSynced = false)
        val old = SyncCard("Last sync yesterday 21:40", null, syncedToday = false, neverSynced = false)
        assertEquals(HomeTexts.SyncGlyph.SYNCING, HomeTexts.syncGlyph(today, syncing = true, note = ""))
        assertEquals(HomeTexts.SyncGlyph.FAILED, HomeTexts.syncGlyph(today, syncing = false, note = "Sync failed: the ring did not answer."))
        assertEquals(HomeTexts.SyncGlyph.FAILED, HomeTexts.syncGlyph(old, syncing = false, note = "Sync was cut short."))
        assertEquals(HomeTexts.SyncGlyph.SYNCED, HomeTexts.syncGlyph(today, syncing = false, note = ""))
        assertEquals(HomeTexts.SyncGlyph.STALE, HomeTexts.syncGlyph(old, syncing = false, note = ""))
        assertEquals(HomeTexts.SyncGlyph.STALE, HomeTexts.syncGlyph(null, syncing = false, note = ""))
        for (g in HomeTexts.SyncGlyph.entries) assertTrue(g.words.isNotBlank())
    }

    // ------------------------------------------------------------ naps

    @Test
    fun napsKeepTheirCaveatBehindWhy() {
        assertTrue(HomeTexts.hasNaps(listOf("Naps today: 1 (ring's record)")))
        assertFalse(HomeTexts.hasNaps(listOf("Today: no readings yet")))
        assertTrue("not checked" in HomeTexts.NAPS_WHY)
    }
}
