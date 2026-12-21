package dev.ringlab.app.design

import dev.ringlab.app.ui.SourceTree
import dev.ringlab.app.ui.TrustModel
import dev.ringlab.app.ui.home.HomeCards
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.ui.home.OnboardingModel
import dev.ringlab.app.ui.home.SyncButtonKind
import dev.ringlab.app.ui.home.SyncButtons
import dev.ringlab.app.ui.nights.DayDetailModel
import dev.ringlab.app.ui.rings.RingsModel
import dev.ringlab.core.science.Metrics
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** v0.10 fix pass: one check per fix where a check can be written. */
class ReviewFixesV10Test {
    private val base = "app/src/main/kotlin/dev/ringlab/app"

    /** The chart is about 340 dp wide on the phone and 170 dp high (dp used as px here: the rule scales with density). */
    private val chartWidth = 340f
    private val chartHeight = 170f

    /** The glyph size a gap run of [run] columns out of [columns] gets, as drawNoData decides it. */
    private fun glyphFor(run: Int, columns: Int): Float {
        val width = run * chartWidth / columns
        val narrow = RlDimens.noDataGlyphNarrow.value
        val plain = RlGeometry.noDataGlyphSize(width, chartHeight, RlDimens.noDataGlyph.value)
        if (plain >= maxOf(RlDimens.noDataGlyphMin.value, narrow)) return plain
        val (l, r) = RlGeometry.glyphSpan(0f, width, narrow / 0.8f, chartWidth)
        return RlGeometry.noDataGlyphSize(r - l, chartHeight, narrow)
    }

    @Test
    fun finding1EveryChartGapShowsAGlyphAtEveryRange() {
        // 4 weeks, 3 months, 1 year (MetricTrendModel's TrendRange)
        for (columns in listOf(28, 91, 365)) for (run in listOf(1, 2, 10)) {
            val g = glyphFor(run, columns)
            assertTrue(g >= RlDimens.noDataGlyphNarrow.value, "a $run-night gap at $columns columns draws a glyph ($g dp)")
        }
        // consecutive gap columns are one run; out-of-range and repeated columns are dropped
        assertEquals(listOf(2..3, 7..7, 9..11), RlGeometry.gapRuns(listOf(11, 2, 3, 7, 9, 10, 10, 400, -1), 365))
        assertEquals(emptyList(), RlGeometry.gapRuns(emptyList(), 28))
        // the glyph span of a narrow run is centred on it and stays inside the chart
        assertEquals(10f to 20f, RlGeometry.glyphSpan(10f, 20f, 5f, 100f))
        assertEquals(10f to 20f, RlGeometry.glyphSpan(14.5f, 15.5f, 10f, 100f))
        assertEquals(0f to 10f, RlGeometry.glyphSpan(0f, 1f, 10f, 100f))
        assertEquals(90f to 100f, RlGeometry.glyphSpan(99f, 100f, 10f, 100f))
        val charts = SourceTree.file("$base/design/components/Charts.kt").readText()
        assertTrue("RlGeometry.gapRuns(gaps, columns)" in charts && "narrowGlyph = RlDimens.noDataGlyphNarrow.toPx()" in charts)
    }

    @Test
    fun finding2TheWordsNoLongerSayBlank() {
        for (t in listOf(HomeCards.GAP_NIGHT_BODY, DayDetailModel.NOTHING_FILLED, DayDetailModel.NOTHING_FILLED_SHORT, OnboardingModel.SYNC_INTRO)) {
            assertFalse("blank" in t, t)
            assertTrue("not filled" in t, t)
        }
    }

    @Test
    fun findings3And4TheNoDataWordsSayWhatIsThere() {
        val bars = SourceTree.file("$base/design/components/Bars.kt").readText()
        assertTrue("filled == null -> dev.ringlab.app.ui.TrustModel.NO_RING_DATA_WORDS" in bars)
        assertTrue("gapSpans.isNotEmpty() -> dev.ringlab.app.ui.TrustModel.PART_NO_RING_DATA_WORDS" in bars)
        assertEquals("1 day with no ring data", TrustModel.noRingDataDays(1))
        assertEquals("2 days with no ring data", TrustModel.noRingDataDays(2))
        for (t in listOf(TrustModel.PART_NO_RING_DATA_WORDS, TrustModel.noRingDataDays(3))) assertFalse("worn" in t, "never claims why: $t")
        val calendar = SourceTree.file("$base/design/components/Calendar.kt").readText()
        assertTrue("description = dev.ringlab.app.ui.TrustModel.NO_RING_DATA_WORDS" in calendar)
    }

    @Test
    fun finding5LinksKeepTheCalmBlueOnSleepScreens() {
        for (t in listOf(RlPalette.Light, RlPalette.Dark)) {
            val s = RlPalette.sleepScope(t)
            assertEquals(t.accentInk, s.accentInk, "links stay the calm blue")
            assertEquals(t.sleep, s.accent)
            assertEquals(t.sleepSoft, s.accentSoft)
        }
    }

    @Test
    fun finding6RingsAndHomeReadTheSameSyncedToday() {
        val now = LocalDateTime.of(2026, 12, 18, 14, 0)
        assertTrue(RingsModel.syncedToday(now.minusHours(3), now))
        assertFalse(RingsModel.syncedToday(now.minusDays(1), now))
        assertFalse(RingsModel.syncedToday(null, now))
        for (last in listOf(now.minusHours(3), now.minusDays(1), null)) {
            val home = HomeTexts.syncGlyph(HomeCards.sync(last, now, emptyList()), syncing = false, note = "")
            val rings = HomeTexts.syncGlyph(RingsModel.syncedToday(last, now), syncing = false, note = "")
            assertEquals(home, rings, "last sync $last")
        }
        assertEquals(SyncButtonKind.DONE, SyncButtons.of(true, false, false, HomeTexts.syncGlyph(true, false, "")).kind)
        val rings = SourceTree.file("$base/screens/rings/RingsScreen.kt").readText()
        assertTrue("HomeTexts.syncGlyph(model?.syncedToday == true, c.syncing, c.homeNote)" in rings)
    }

    @Test
    fun findings7And11OnlyTheSyncButtonsShowTheSyncArrowsInAHeaderOrTheSyncRow() {
        val health = SourceTree.file("$base/screens/health/HealthScreen.kt").readText()
        assertTrue("RlIcons.Recompute" in health && "RlIcons.Sync," !in health)
        assertNotEquals(RlIcons.Sync, RlIcons.Recompute)
        val home = SourceTree.file("$base/screens/home/HomeScreen.kt").readText()
        assertTrue("HomeTexts.SyncGlyph.STALE -> RlIcons.LastSync" in home)
        assertTrue("HomeTexts.SyncGlyph.SYNCING -> RlIcons.SyncRunning" in home)
    }

    @Test
    fun finding8ThePatternIsAsQuietInsideAHeroAsOnACard() {
        fun glyphContrast(noData: Long, bg: Long, alpha: Float): Double {
            val tint = RlPalette.over(noData, RlPalette.NO_DATA_TINT, bg)
            return RlPalette.contrast(RlPalette.over(noData, alpha, tint), tint)
        }
        for (t in listOf(RlPalette.Light, RlPalette.Dark)) {
            val plain = glyphContrast(t.noData, t.surface, RlPalette.NO_DATA_GLYPH_ALPHA)
            val h = RlPalette.heroScope(t)
            val hero = glyphContrast(h.noData, h.bg, RlPalette.NO_DATA_GLYPH_ALPHA_HERO)
            assertTrue(hero <= 2.3, "hero pattern stays soft: $hero")
            assertTrue(hero >= 1.4, "hero pattern can still be seen: $hero")
            assertTrue(abs(hero - plain) <= 0.4, "hero $hero vs card $plain")
        }
    }

    @Test
    fun findings10And17And12TheSyncButtonAndBattery() {
        val conn = SourceTree.file("$base/design/components/Connection.kt").readText()
        // ready to sync: a filled accent disc with onAccent arrows (5.16:1 light, 7.73:1 dark); the disc stands out
        assertTrue("else -> c.accent\n" in conn && "else -> c.onAccent\n" in conn)
        for (t in listOf(RlPalette.Light, RlPalette.Dark)) {
            assertTrue(RlPalette.contrast(t.onAccent, t.accent) >= 4.5)
            assertTrue(RlPalette.contrast(t.accent, t.bg) >= 3.0)
            // the low battery inside the hero is amber and keeps 3:1 on the hero
            assertTrue(RlPalette.contrast(t.warn, t.hero) >= 3.0)
        }
        // a running sync has a still sign (the progress ring), not only the turning arrows
        assertTrue("sweepAngle = 270f" in conn)
        assertTrue("val lowColor = if (c.isHero) c.warn else c.alert" in conn)
    }

    @Test
    fun finding13TheGateCardShowsTheNoRingPictureOnHome() {
        val gate = SourceTree.file("$base/screens/common/ConnectionGateCard.kt").readText()
        assertEquals(2, Regex("""if \(showRing\) NoRingBanner\(""").findAll(gate).count())
        val home = SourceTree.file("$base/screens/home/HomeScreen.kt").readText()
        assertTrue("ConnectionGateCard(gate, showRing = hasRing)" in home)
    }

    @Test
    fun finding15EachSleepRowHasItsOwnPicture() {
        val pics = Metrics.SLEEP.mapNotNull { RlIcons.metric(it) }
        assertEquals(pics.size, pics.distinct().size, "sleep metrics: ${Metrics.SLEEP}")
    }

    private fun abs(x: Double) = kotlin.math.abs(x)
}
