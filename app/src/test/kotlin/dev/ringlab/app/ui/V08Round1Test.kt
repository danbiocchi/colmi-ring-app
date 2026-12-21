package dev.ringlab.app.ui

import dev.ringlab.app.data.HomeData
import dev.ringlab.app.ui.calibration.ProfileModel
import dev.ringlab.app.ui.calibration.WalkModel
import dev.ringlab.app.ui.home.HomeCards
import dev.ringlab.app.ui.home.HomeFixtures
import dev.ringlab.app.ui.home.HomeFixtures.TODAY
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.ui.live.LiveModel
import dev.ringlab.app.ui.nights.ActivationModel
import dev.ringlab.app.ui.rings.RingTexts
import dev.ringlab.app.ui.trends.LimitsModel
import dev.ringlab.app.ui.trends.MetricTrendModel
import dev.ringlab.core.science.ChangeTier
import dev.ringlab.core.science.Metrics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * v0.8 fixes: the strongest messages keep their honesty
 * marks, and the card-face word limits hold outside Home too.
 */
class V08Round1HonestyTest {
    private val w = HomeFixtures

    /** The unusual-for-you card carries one validation mark (the screen adds UNUSUAL_SHORT and "Why?"). */
    @Test
    fun theUnusualCardHasItsValidationMark() {
        val m = HomeCards.build(
            w.world(
                nightOf = { w.night(it, rhr = w.rhr(it, baseline = w.USUAL)) }, gates = w.gates(30, true),
                change = w.change(tier = ChangeTier.LIKELY, mean = 59.0, delta = 5.0, beyond = 2, mayMessage = true),
            ).sources(),
        )
        val u = assertNotNull(m.unusual, "the fixture shows the unusual card")
        assertFalse(u.validated)
        assertTrue(u.validation.contains("not validated", ignoreCase = true), u.validation)
        assertTrue(ScienceText.UNUSUAL_SHORT.isNotBlank() && ScienceText.UNUSUAL_EXPLAINER.isNotBlank())
    }

    /** A day that is not over says "so far" on the steps card face. */
    @Test
    fun stepsSoFarSaySoFar() {
        val m = HomeCards.build(w.world(dayOf = { w.steps(it, soFar = it == TODAY) }).sources())
        assertTrue(m.steps.lines.firstOrNull().orEmpty().startsWith(HomeCards.SO_FAR), "${m.steps.lines}")
    }

    /** Energy is "~" (v0.9 notation) a multiple of 50, never a bare exact-looking number. */
    @Test
    fun energyIsAboutAndRoundedTo50() {
        for (x in listOf(1234.0, 2301.0, 2324.9, 2375.0, 980.0)) {
            val shown = MetricTrendModel.number(Metrics.ENERGY, x)
            assertTrue(shown.startsWith("~"), shown)
            val n = shown.removePrefix("~").replace(",", "").toInt()
            assertEquals(0, n % 50, shown)
        }
    }

    /** With no cards on Home, Today's readings keeps the sleep and resting-heart-rate lines. */
    @Test
    fun todayLinesWithoutCardsKeepSleepAndRestingHr() {
        val home = HomeData(
            lastStored = "Last stored: 62 bpm, 14 min ago",
            today = ScienceText.dayHr("Today", 91, 13, 52.0, 115.0, 70.0),
            sleep = "Last night: in bed about 00:55–07:45 (±30 min; ring's record, not checked; ring estimate)",
            restingHr = "Resting heart rate last night: 54 bpm (ring estimate, 61 of 82 expected readings)",
        )
        val lines = HomeTexts.todayLines(home, emptyList(), cardsShown = false)
        // v0.9: the lines are kept, in the estimate notation ("about" -> "~", the grade words to "~")
        assertTrue(lines.any { it.startsWith("Last night: in bed ~00:55–07:45") } && lines.any { it.startsWith("Resting heart rate last night: ~54 bpm") }, "$lines")
    }

    /** The live heart-rate card uses the short validation words of every other card. */
    @Test
    fun liveValidationWords() {
        assertTrue(ScienceText.NOT_VALIDATED_SHORT.contains("not validated", ignoreCase = true))
    }

    /** The HRV lock on Live reads in the need/have form, the same with or without a ring. */
    @Test
    fun hrvLockLine() {
        assertEquals(listOf(LiveModel.HRV_NO_CAPTURE), LiveModel.captureLines(""))
        assertEquals(listOf(LiveModel.HRV_NO_CAPTURE), LiveModel.captureLines("Capture check: no raw capture stored yet. HRV stays locked."))
        assertTrue(Regex("""^HRV: locked\. Needs .+\. So far: none\.$""").matches(LiveModel.HRV_NO_CAPTURE), LiveModel.HRV_NO_CAPTURE)
        // A verdict of the controller passes as it is, with its own lock words.
        val failed = "Capture check: 2 sessions, 40 s, rate 1.0 per second: too slow. HRV stays locked."
        assertEquals(listOf(failed), LiveModel.captureLines(failed))
    }

    /** The raw-table key covers filled-in and made-up rows alike. */
    @Test
    fun rawKeyCoversVendorRows() {
        assertTrue("made up" in RingTexts.RAW_LEGEND && "filled in" in RingTexts.RAW_LEGEND, RingTexts.RAW_LEGEND)
    }

    /** The short ring note keeps "this firmware". */
    @Test
    fun ringNoteSaysThisFirmware() {
        assertTrue(ScienceText.RING_NOTE_SHORT.startsWith("This firmware"), ScienceText.RING_NOTE_SHORT)
    }
}

/** Overlines of 4 words, sentences of 15, list rows of 12, on screens outside Home. */
class CardFaceWordsOtherScreensTest {
    private fun limit(kind: String, max: Int, text: String?) {
        if (text.isNullOrEmpty()) return
        assertTrue(WordCount.of(text) <= max, "$kind over $max words (${WordCount.of(text)}): $text")
    }

    @Test
    fun overlines() {
        val overlines = listOf(
            HomeTexts.RECENT_TITLE, LimitsModel.CANNOT_TITLE, ProfileModel.PROFILE_TITLE, ProfileModel.FREE_TITLE,
            LiveModel.OVERLINE, ActivationModel.OVERLINE, RingTexts.RAW_TITLE, RingTexts.COVERAGE_TITLE,
            WalkModel.overline(null, "normal"), WalkModel.overline(mapOf("slow" to 1, "normal" to 1), "normal"),
            WalkModel.overline(mapOf("slow" to 1, "normal" to 1, "brisk" to 1), "brisk"),
            "Movement", "Raw signal", "Unusual nights", "What the colours mean",
        )
        for (o in overlines) limit("overline", 4, o)
    }

    @Test
    fun sentences() {
        val texts = listOf(
            LiveModel.RAW_LIMIT_SHORT, LiveModel.RAW_OFF, LiveModel.AXES_KEY, LiveModel.HRV_NO_CAPTURE, ScienceText.TEMP_LOGGER_SHORT,
            ActivationModel.NOTE, ProfileModel.RESET_WHEN, RingTexts.DAYS_SUB, RingTexts.RAW_LEGEND, HomeTexts.READ_FAILED_HINT,
            HomeTexts.FIND_SHORT, ModelRead.FAILED_HINT,
        )
        for (t in texts) WordCount.sentences(t).forEach { limit("sentence", 15, it) }
    }

    @Test
    fun legendRows() {
        for (row in TrustModel.LEGEND) limit("list row", 12, row.text)
    }

    @Test
    fun noByteOffsetsOrJargonOnTheRawFace() {
        val src = SourceTree.file("app/src/main/kotlin/dev/ringlab/app/screens/live/RawGraphs.kt").readText()
        val labels = Regex("""(?:Legend\([^,]+,\s*|AutoGraph\(\s*|Overline\(|Secondary\()"([^"]+)"""").findAll(src).map { it.groupValues[1] }.toList()
        assertTrue(labels.isNotEmpty())
        for (l in labels) {
            assertFalse(Regex("""\[\d+\.\.\d+]""").containsMatchIn(l), l)
            assertFalse("|g|" in l, l)
            assertFalse("SpO2 channel" in l, l)
        }
    }

    @Test
    fun noHexIdInSettings() {
        assertNull(Regex("""\b[0-9a-f]{2} [0-9a-f]{2}\b""").find(RingTexts.FAST_LINK_SUB), RingTexts.FAST_LINK_SUB)
    }
}
