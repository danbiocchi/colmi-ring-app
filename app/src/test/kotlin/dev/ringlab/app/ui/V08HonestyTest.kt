package dev.ringlab.app.ui

import dev.ringlab.app.data.DailySummary
import dev.ringlab.app.data.HomeData
import dev.ringlab.app.data.SleepSummary
import dev.ringlab.app.data.Summaries
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.home.HomeCards
import dev.ringlab.app.ui.home.HomeFixtures
import dev.ringlab.app.ui.home.HomeFixtures.TODAY
import dev.ringlab.app.ui.home.HomeModel
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.ui.home.LastNight
import dev.ringlab.core.science.ClaimsLint
import dev.ringlab.core.science.Gates
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** StepsPrefixTest: the Data summary never says "Steps: steps:" or the word "steps" twice in a row. */
class StepsPrefixTest {
    @Test
    fun noDoubleStepsWord() {
        for (soFar in listOf(true, false)) {
            val text = ScienceSummary.format(HomeFixtures.steps(TODAY, soFar = soFar), null, hasTemperature = false)
            assertFalse("Steps: steps" in text || "Steps:      steps" in text, text)
            assertFalse(Regex("""\bsteps\W+steps\b""", RegexOption.IGNORE_CASE).containsMatchIn(text), text)
            assertTrue(text.lines().any { it.trim().startsWith("Steps:") && "6,200" in it }, text)
        }
    }
}

/** TodayLinesTest: Today's readings has no steps line and no line that repeats a Home card. */
class TodayLinesTest {
    @Test
    fun noRepeatOfAHomeCard() {
        val home = HomeData(
            lastStored = "Last stored: 62 bpm, 14 min ago",
            today = ScienceText.dayHr("Today", 91, 13, 52.0, 115.0, 70.0),
            sleep = "Last night: in bed about 00:55–07:45 (±30 min; ring's record, not checked; ring estimate)",
            restingHr = "Resting heart rate last night: 54 bpm (ring estimate, 61 of 82 expected readings)",
        )
        val extra = listOf("Ring battery: 62%, 3900 mV (read 09:12)", "${HomeTexts.RING_STEPS_PREFIX} 4,200 (ring estimate)")
        val lines = HomeTexts.todayLines(home, extra)
        assertFalse(lines.any { it.startsWith("Steps") || "steps" in it.lowercase() }, "$lines")
        for (repeat in listOf(home.lastStored, home.sleep, home.restingHr)) assertFalse(repeat in lines, repeat)
        assertEquals(listOf(Estimate.dayHr(home.today), "Ring battery: 62% (read 09:12)"), lines)
    }
}

/**
 * HonestyFacesTest: what stays on the face after the cuts. Each number keeps a drawn mark and its grade
 * words; a validation mark; coverage; the sleep-window words; "(uncertain)" when the edges disagree; the two-sided asleep
 * range with "rough estimate"; locked lines in the "Locked: … So far: …" form; greyed and vendor values never look like
 * measurements.
 */
class HonestyFacesTest {
    private fun home(): HomeModel = HomeCards.build(HomeFixtures.world().sources())

    @Test
    fun restingHeartRateCardKeepsMarkGradeValidationAndCoverage() {
        val r = home().restingHr
        assertNotEquals(TrustMarkKind.NONE, r.mark)
        assertEquals("ring estimate", r.grade)
        assertNotNull(r.badge, "a validation mark on the card")
        assertTrue(r.badge!!.contains("not validated", ignoreCase = true), r.badge)
        assertTrue(r.lines.any { "expected readings" in it }, "coverage: ${r.lines}")
    }

    @Test
    fun theHeroKeepsTheWindowWordsAndTheTwoSidedAsleepRange() {
        val n = assertIs<LastNight.Window>(home().lastNight)
        assertEquals("±30 min", n.windowNote)
        // v0.9: where the edges come from stays behind "Why?"
        assertTrue(ScienceText.RING_RECORD_WHY in n.why, "${n.why}")
        assertEquals("ring estimate", n.badge)
        val asleep = assertNotNull(n.asleepLine)
        assertTrue(Regex("""\d+ h \d{2}–\d+ h \d{2}""").containsMatchIn(asleep), asleep)
        assertEquals("rough estimate", n.asleepBadge)
        assertEquals(TrustMarkKind.HOLLOW, n.asleepMark)
    }

    @Test
    fun disagreeingEdgesNameBothStartsBehindWhy() {
        val w = MetricView(
            Metrics.SLEEP_TIB, TODAY, MetricStatus.OK, value = 410.0,
            detail = mapOf("edgeDisagrees" to "true", "stillStart" to "21:00", "vendorStart" to "00:55"),
        )
        val lines = ScienceText.edgeDisagreement(w)
        assertEquals(listOf("still from 21:00; ring's record starts 00:55"), lines)
    }

    @Test
    fun gradeWordsForBCAndX() {
        assertEquals("ring estimate", TrustModel.badgeText(Grade.B, Provenance.RING_REPORTED))
        assertEquals("rough estimate", TrustModel.badgeText(Grade.C, Provenance.RING_REPORTED))
        assertEquals(TrustModel.GREYED_WORDS, TrustModel.badgeText(Grade.X, Provenance.LIKELY_SUBSTITUTED))
        assertEquals(TrustMarkKind.DASHED, TrustModel.markOf(Grade.X, Provenance.LIKELY_SUBSTITUTED))
        // Vendor values never look like measurements: dashed, with the vendor words.
        assertEquals(TrustMarkKind.DASHED, TrustModel.markOf(Grade.X, Provenance.VENDOR_SYNTHETIC))
        assertTrue(TrustModel.VENDOR_WORDS in TrustModel.badgeText(Grade.X, Provenance.VENDOR_SYNTHETIC))
        // A ring-reported value is never "computed by the app", whatever its grade.
        for (g in Grade.entries) assertFalse("computed by the app" in TrustModel.badgeText(g, Provenance.RING_REPORTED), "$g")
    }

    @Test
    fun lockedLinesKeepTheForm() {
        val form = Regex("""^Locked: needs .+\. So far: .+\.$""")
        val ids = listOf(
            Gates.RAW_25HZ, Gates.TRENDS, Gates.NIGHT_FLAGS, "hrv_absolute_ms", "temperature_deviation", "temperature_validated",
            "steps_calibrated", "sleep_regularity", "social_jetlag", "a_gate_this_version_does_not_know",
        )
        for (id in ids) {
            val face = said(GateFormat.lockedShort(GateView(id, false, "2 of 14 nights", "something long the engine says.", "something")))
            assertTrue(form.matches(face), face)
        }
    }
}

/** CardFaceWordsTest: the word limits on the Home card faces, counted with the harness's rule. */
class CardFaceWordsTest {
    private fun faces(): List<HomeModel> {
        val w = HomeFixtures
        return listOf(
            HomeCards.build(w.world().sources()),
            HomeCards.build(w.world(nightOf = { w.night(it, rhr = w.rhr(it, baseline = w.USUAL)) }, gates = w.gates(30, true), change = w.change()).sources()),
            HomeCards.build(w.world(nightOf = { w.night(it, gaps = listOf("02:10" to "03:40")) }).sources()),
            HomeCards.build(w.world(dayOf = { w.steps(it, calibrated = 6500.0, grade = Grade.B) }, calibration = w.CALIBRATED).sources()),
            HomeCards.build(w.world(nightOf = { w.gapNight(it) }).sources()),
            // v0.14.1: a window from stillness alone (no ring record, heart rate not confirming) with an edge note
            HomeCards.build(w.world(nightOf = { stillnessNight(it) }).sources()),
        )
    }

    private fun stillnessNight(day: LocalDate) = HomeFixtures.night(
        day,
        window = HomeFixtures.window(
            day,
            mapOf("onset" to "05:00", "wake" to "10:00", "onsetUnc" to "60", "wakeUnc" to "60", "source" to "app", "gapMin" to "0", "hrConfirmed" to "false"),
        ).copy(value = 300.0, grade = Grade.C),
        gaps = listOf("04:10" to "04:40"),
    )

    @Test
    fun theStillnessNightIsInTheFaces() {
        val n = assertIs<LastNight.Window>(faces().last().lastNight)
        assertEquals(NightShown.STILL_ONLY, n.stillOnly)
        assertTrue(n.gapLines.any { NightShown.isEdgeLine(it) }, "${n.gapLines}")
    }

    private fun limit(kind: String, max: Int, text: String?) {
        if (text.isNullOrEmpty()) return
        assertTrue(WordCount.of(text) <= max, "$kind over $max words (${WordCount.of(text)}): $text")
    }

    @Test
    fun theLimits() {
        for (m in faces()) {
            limit("overline", 4, m.steps.overline)
            m.greyed?.let { limit("overline", 4, it.overline); limit("title", 5, it.title); limit("sentence", 15, it.text) }
            m.unusual?.let { limit("overline", 4, it.overline) }
            m.learning?.let { limit("title", 5, it.title); WordCount.sentences(it.body).forEach { s -> limit("sentence", 15, s) } }
            limit("title", 5, m.sync.title)
            m.sync.riskLine?.let { limit("sentence", 15, it) }
            m.quietLine?.let { limit("sentence", 15, it) }
            for (chip in listOf(m.restingHr.grade, m.restingHr.badge, m.steps.badge)) limit("chip", 8, chip)
            for (l in m.restingHr.lines + m.steps.lines) WordCount.sentences(l).forEach { limit("sentence", 15, it) }
            val other = m.restingHr.lines + listOfNotNull(m.restingHr.value, m.restingHr.unit, m.restingHr.badge, m.restingHr.grade)
            limit("other card face", 30, other.joinToString(" "))
            when (val n = m.lastNight) {
                is LastNight.Window -> {
                    limit("chip", 8, n.badge); limit("chip", 8, n.asleepBadge)
                    val hero = listOfNotNull(n.onset, n.wake, n.inBed, n.windowNote, n.badge, n.asleepLine, n.asleepBadge, n.stillOnly) + n.edgeLines + n.gapLines
                    limit("hero card face", 45, hero.joinToString(" "))
                    (n.edgeLines + n.gapLines + listOfNotNull(n.asleepLine, n.stillOnly)).forEach { limit("sentence", 15, it) }
                }
                is LastNight.Empty -> { limit("title", 5, n.title); WordCount.sentences(n.body).forEach { limit("sentence", 15, it) } }
            }
        }
    }
}

/**
 * NeverSayRenderedTest: the rendered Data vendor section and the Raw signal graph labels
 * with synthetic data. The literal scan misses text built at run time.
 */
class NeverSayRenderedTest {
    private fun patternHits(text: String): List<String> =
        ClaimsLint.NEVER_SAY_PATTERNS.filter { (_, re) -> re.containsMatchIn(text) }.map { it.first }

    @Test
    fun theVendorSectionAfterStripping() {
        val day = DailySummary(
            date = LocalDate.of(2026, 12, 4), hrMin = 52.0, hrMax = 110.0, hrAvg = 66.0, hrCount = 200, restingHr = 55.0,
            steps = 8000.0, calories = 2100.0, distanceM = 5600.0, spo2Min = 96.0, spo2Max = 99.0, hrvAvg = 41.0, stressAvg = 30.0,
            skinTempMin = 32.1, skinTempMax = 34.0,
            sleep = SleepSummary(
                LocalDateTime.of(2026, 12, 3, 22, 53), LocalDateTime.of(2026, 12, 4, 6, 38), 465, 451,
                mapOf("awake" to 14, "deep" to 70, "light" to 280, "rem" to 101), 1,
            ),
        )
        val raw = Summaries.format(day)
        // The test bites: the vendor's own text holds the stage minutes.
        assertTrue(raw.lines().any { patternHits(it).isNotEmpty() }, raw)
        val shown = raw.lines().joinToString("\n") { DataDays.stripVendorMinutes(it) }
        for (line in shown.lines()) assertTrue(patternHits(line).isEmpty(), "never-say ${patternHits(line)} in: $line")
    }

    @Test
    fun theRawGraphLabelsWithSyntheticValues() {
        val src = SourceTree.file("app/src/main/kotlin/dev/ringlab/app/screens/live/RawGraphs.kt").readText()
        val labels = Regex("""(?:Legend\([^,]+,\s*|AutoGraph\(\s*|Overline\()"([^"]+)"""").findAll(src).map { it.groupValues[1] }.toList()
        assertTrue(labels.size >= 6, "$labels")
        val values = listOf("97", "98 %", "62 bpm", "1.000 g", "—", "0.98 g (normal)")
        for (label in labels) for (v in values) {
            val rendered = "$label  $v"
            assertTrue(patternHits(rendered).isEmpty(), "never-say ${patternHits(rendered)} in: $rendered")
        }
    }
}
