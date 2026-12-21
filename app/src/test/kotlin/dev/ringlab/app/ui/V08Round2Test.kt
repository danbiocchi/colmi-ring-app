package dev.ringlab.app.ui

import dev.ringlab.app.science.NightReport
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.home.HomeCards
import dev.ringlab.app.ui.live.LiveModel
import dev.ringlab.app.ui.nights.DayDetailModel
import dev.ringlab.app.ui.nights.DayDetailView
import dev.ringlab.app.ui.nights.DayState
import dev.ringlab.app.ui.nights.NightsFixture.delta
import dev.ringlab.app.ui.nights.NightsFixture.night
import dev.ringlab.app.ui.nights.NightsFixture.today
import dev.ringlab.app.ui.rings.RingTexts
import dev.ringlab.app.ui.trends.MetricTrendModel
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * v0.8 checks: the yellow and red Day detail keeps every caveat in short form, the card faces keep their word limits,
 * and the status frames are tested.
 */
class V08Round2Test {
    private fun view(n: NightReport, tags: Map<java.time.LocalDate, List<Pair<String, Double?>>> = emptyMap()): DayDetailView {
        val f = FakeScience(temperature = true, flagsPassed = true, nightOf = { n })
        f.tags = tags
        return DayDetailModel.build(f, 1, n.day).also { saidAll(it.allText()) }
    }

    /** The face of the reasons card: what shows without a tap. */
    private fun reasonsFace(v: DayDetailView): List<String> {
        val r = assertNotNull(v.reasons)
        return listOf(r.title, r.check, r.notRankedShort) + listOfNotNull(r.noTags) +
            r.tags.flatMap { listOfNotNull(it.label, it.night, it.effect) }
    }

    /** A red night says its delta with grade words and keeps "never one cause" in short. */
    @Test
    fun aRedNightKeepsEveryCaveatOnItsFaceWithinTheLimits() {
        val v = view(
            night(today, NightFlag.RED, delta("8.2", mapOf("elevatedNights" to "2")), tags = listOf("alcohol")),
            tags = mapOf(today to listOf("alcohol" to 2.0), today.minusDays(2) to listOf("hard_training" to null)),
        )
        assertEquals(DayState.RED, v.top.state)
        // The delta is a ring number: v0.9, its "~" stands before it
        val deltaLine = v.top.lines.single { it.contains("bpm vs your usual") }
        // The size of the usual follows on the same line
        assertTrue(deltaLine.startsWith("~+8 bpm vs your usual") && deltaLine.endsWith(" · usual from 40 nights"), deltaLine)

        val r = assertNotNull(v.reasons)
        // Overline within 4 words, the tags first, no "You tagged" lead (the rows name the tags)
        assertEquals("Possible reasons", r.title)
        assertEquals(listOf("tagged on this night", "tagged on 2 nights before"), r.tags.map { it.night })
        assertFalse("You tagged" in r.check, r.check)
        assertTrue(r.check.startsWith("This is consistent with alcohol, hard training,"), r.check)
        // never one cause as fact: "not ranked" and "may be none of these" stay on the face
        assertEquals("Not ranked: it may be none of these.", r.notRankedShort)
        // the long texts are behind "Why?", word for word
        assertEquals(listOf(DayDetailModel.NOT_RANKED, DayDetailModel.COMMON_CAUSES, ScienceText.REASON_SIZES), r.detailParts)
        for (line in reasonsFace(v)) assertEquals(emptyList(), CardFaceRules.problems(line.uppercase().takeIf { line == r.title } ?: line), line)
        assertFalse(reasonsFace(v).any { it == ScienceText.REASON_SIZES || it == DayDetailModel.NOT_RANKED })
    }

    /** A yellow night without tags says so and still lists the possible reasons, unranked. */
    @Test
    fun aYellowNightWithoutTagsSaysSo() {
        val v = view(night(today, NightFlag.YELLOW, delta("3.4")))
        assertEquals(DayState.YELLOW, v.top.state)
        val r = assertNotNull(v.reasons)
        assertTrue(r.tags.isEmpty())
        assertEquals(DayDetailModel.NO_TAGS, r.noTags)
        assertEquals("This is consistent with alcohol, illness, hard training or short sleep. Check your tags.", r.check)
        for (line in reasonsFace(v)) assertTrue(CardFaceRules.problems(line).isEmpty(), line)
    }

    /** With a disagreement line the wake row stays within 12 words; the bedtime row keeps the record words. */
    @Test
    fun theWakeRowWithADisagreementLineKeepsTheRowLimit() {
        val detail = mapOf(
            "onset" to "22:54", "wake" to "08:00", "onsetUnc" to "30", "wakeUnc" to "85", "source" to "app+vendor_hint", "gapMin" to "0",
            "edgeDisagrees" to "true", "stillEnd" to "08:00", "vendorEnd" to "06:35", "stillStart" to "22:54", "vendorStart" to "22:50",
        )
        val v = view(night(today, NightFlag.GREEN, windowDetail = detail))
        val bed = v.rows.single { it.name == ScienceText.label(Metrics.SLEEP_ONSET) }
        val wake = v.rows.single { it.name == ScienceText.label(Metrics.SLEEP_WAKE) }
        // v0.9: the face keeps the "±"; the ring's record and the disagreement go behind "Why?"
        assertEquals("±30 min", bed.note)
        assertEquals("±85 min", wake.note)
        // One "Why?" for both edges, under the Wake row
        assertEquals("${ScienceText.RING_RECORD_WHY} Wake: still until 08:00; ring's record ends 06:35.", wake.why)
        assertNull(bed.why)
        assertTrue(WordCount.of(wake.note!!) <= CardFaceRules.ROW, wake.note)
        val plain = view(night(today, NightFlag.GREEN))
        assertEquals("±30 min", plain.rows.single { it.name == ScienceText.label(Metrics.SLEEP_WAKE) }.note)
    }

    /** The Home card's reasons do not repeat the tag chips; Calendar's record is two short sentences. */
    @Test
    fun reasonsAndTheRecordAreShort() {
        val reasons = ScienceText.possibleReasons(listOf("alcohol", "late_meal", "hard_training"), lead = false)
        assertFalse("You tagged" in reasons)
        for (s in WordCount.sentences(reasons)) assertTrue(WordCount.of(s) <= CardFaceRules.SENTENCE, s)
        val record = ScienceText.flagStats(dev.ringlab.app.science.FlagStats(2, 2, today))
        assertEquals("So far 2 of your nights were yellow or red. Of these, 2 have a tag.", record)
        assertTrue(CardFaceRules.problems(record).isEmpty())
    }

    /** The Live hero shows its validation words with a value and none without one. */
    @Test
    fun liveHeroValidation() {
        val shown = LiveModel.heroValue(connected = true, measuring = true, bpm = 65)
        // v0.9: the same quiet chip and words as on every other card
        assertEquals(ScienceText.NOT_VALIDATED, LiveModel.heroValidation(shown))
        assertNull(LiveModel.heroValidation(LiveModel.heroValue(connected = true, measuring = false, bpm = 65)))
        assertNull(LiveModel.heroValidation(LiveModel.heroValue(connected = false, measuring = true, bpm = 65)))
    }

    /** The other controller failures are alerts, the background-sync risk a warning; no word is lost. */
    @Test
    fun controllerFailuresHaveTheirFrames() {
        val alerts = mapOf(
            "This phone has no Bluetooth LE scanner." to "No Bluetooth scanner",
            "Android did not allow scanning (permission missing)." to "Scanning not allowed",
            "Pairing failed: timeout" to "Pairing failed",
            "The ring did not respond." to "No answer from the ring",
        )
        for ((text, title) in alerts) {
            assertEquals(StatusKind.ALERT, StatusKinds.classify(text), text)
            assertEquals(title, StatusKinds.title(text), text)
            // the body keeps the controller's words: the whole text when the title is a plain-word name for it
            val body = StatusKinds.body(text)
            assertTrue(text.endsWith(body), "$text -> $body")
        }
        assertEquals("Timeout", StatusKinds.displayBody("Pairing failed: timeout"))
        assertEquals("This phone has no Bluetooth LE scanner.", StatusKinds.body("This phone has no Bluetooth LE scanner."))

        val risk = "Sync finished (1200 samples), but the app was in the background for part of it. Run it again."
        assertEquals(StatusKind.WARN, StatusKinds.classify(risk))
        assertEquals("Run the sync again", StatusKinds.title(risk))
        assertEquals(risk, StatusKinds.body(risk))
        // a finished sync without the risk words is not a warning
        assertEquals(StatusKind.QUIET, StatusKinds.classify("Sync finished (1200 samples)."))
    }

    /** A bracket right after the title belongs to it; every body is drawn with a capital first letter. */
    @Test
    fun bodiesStartWithAWord() {
        val scan = "Scan failed (Android error 2). Wait half a minute, then scan again."
        assertEquals("Scan failed (Android error 2)", StatusKinds.title(scan))
        assertEquals("Wait half a minute, then scan again.", StatusKinds.displayBody(scan))
        assertEquals("The ring did not answer in time.", StatusKinds.displayBody("Sync failed: the ring did not answer in time."))
        // the screens draw displayBody, never the raw body
        val sources = listOf("screens/rings/RingsScreen.kt", "screens/rings/PickRingScreen.kt", "screens/gestures/GesturesTabScreen.kt")
            .map { SourceTree.file("app/src/main/kotlin/dev/ringlab/app/$it").readText() }
        for (s in sources) assertFalse("StatusKinds.body(" in s)
    }

    /** Long head lines break at their bracket; today's energy keeps its grade words. */
    @Test
    fun metricHeadLines() {
        assertEquals(
            listOf("Last night: 62 bpm", "rough estimate from ring readings, 95 of 109 expected readings"),
            MetricTrendModel.rowsOf("Last night: 62 bpm (rough estimate from ring readings, 95 of 109 expected readings)"),
        )
        assertEquals(listOf("Last night: 62 bpm (ring estimate)"), MetricTrendModel.rowsOf("Last night: 62 bpm (ring estimate)"))
        val today = MetricTrendModel.todayEnergy("resting ~1,650 kcal ○ for the whole day; activity so far ~300.")
        assertEquals("activity so far ~300 kcal ○. Resting ~1,650 for the whole day.", today)
    }

    /** Home rows over 12 words split at their last " · "; the greyed line keeps its X words. */
    @Test
    fun homeRows() {
        assertEquals(
            listOf("your usual 55 ±1 · 7-night average 58", "above your usual for 2 nights"),
            HomeCards.rowsOf("your usual 55 ±1 · 7-night average 58 · above your usual for 2 nights"),
        )
        assertEquals(listOf("your usual 55 ±1 · 7-night average 56"), HomeCards.rowsOf("your usual 55 ±1 · 7-night average 56"))
        assertTrue("filled in or made up" in RingTexts.RAW_LEGEND && "not in trends" in RingTexts.RAW_LEGEND)
    }
}
