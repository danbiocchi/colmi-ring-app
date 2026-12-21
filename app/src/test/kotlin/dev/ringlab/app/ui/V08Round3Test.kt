package dev.ringlab.app.ui

import dev.ringlab.app.science.NightReport
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.home.HomeCards
import dev.ringlab.app.ui.home.HomeFixtures
import dev.ringlab.app.ui.nights.CalendarModel
import dev.ringlab.app.ui.nights.DayDetailModel
import dev.ringlab.app.ui.nights.DayDetailView
import dev.ringlab.app.ui.nights.DayState
import dev.ringlab.app.ui.nights.NightsFixture.delta
import dev.ringlab.app.ui.nights.NightsFixture.night
import dev.ringlab.app.ui.nights.NightsFixture.today
import dev.ringlab.core.science.ChangeTier
import dev.ringlab.core.science.NightFlag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * More v0.8 fixes: the "other card face"
 * limit of 30 words on the Home unusual card and the yellow and red Day-detail card, the grade words
 * of the Calendar day row, and the possible-reasons sentence with many tags.
 */
class V08Round3Test {
    private fun words(lines: List<String>) = lines.sumOf { WordCount.of(it) }

    private fun dayView(n: NightReport): DayDetailView {
        val f = FakeScience(temperature = true, flagsPassed = true, nightOf = { n })
        return DayDetailModel.build(f, 1, n.day).also { saidAll(it.allText()) }
    }

    /** The face of the yellow or red top card as the screen draws it: overline, title, lines, short, "Why?", mark. */
    private fun topFace(v: DayDetailView): List<String> =
        listOf(v.top.overline.uppercase(), v.top.title) + v.top.lines +
            listOf(ScienceText.UNUSUAL_CAUSES_SHORT, "Why?", ScienceText.NOT_VALIDATED)

    /** The Home card keeps the caveat short, "Why?", the validation mark and the graded nightly values. */
    @Test
    fun theHomeUnusualCardFaceIsWithinThirtyWordsAndKeepsEveryMark() {
        val w = HomeFixtures
        val m = HomeCards.build(
            w.world(
                nightOf = { w.night(it, rhr = w.rhr(it, baseline = w.USUAL)) }, gates = w.gates(30, true),
                change = w.change(tier = ChangeTier.LIKELY, mean = 59.0, delta = 5.0, beyond = 2, mayMessage = true),
            ).sources(),
        )
        val u = assertNotNull(m.unusual, "the fixture shows the unusual card")
        val face = u.face()
        assertTrue(ScienceText.UNUSUAL_CAUSES_SHORT in face, "$face")
        assertTrue("Why?" in face, "$face")
        assertTrue(face.any { it.contains("not validated", ignoreCase = true) }, "$face")
        val nightly = assertNotNull(u.nightly)
        // v0.9: each nightly value carries "~"; the grade words are behind "Why?"
        assertTrue(nightly in face && nightly.contains("~"), nightly)
        assertTrue(words(face) <= 30, "${words(face)} words: $face")
        // the 7-night average opens first with "Why?"; the explainer stays word for word behind it
        assertFalse(u.numbers in face)
        assertEquals(u.numbers, u.why().first())
        assertTrue(u.why().any { "Nightly values: ring estimate." in it }, "${u.why()}")
        assertEquals(ScienceText.UNUSUAL_EXPLAINER, u.why().last())
        for (line in face) assertTrue(CardFaceRules.problems(line).isEmpty(), line)
        // without nightly values the numbers stay on the face, so the card always shows a number
        val bare = u.copy(nightly = null)
        assertTrue(bare.numbers in bare.face())
        assertFalse(bare.numbers in bare.why())
    }

    /** The red and the yellow top card stay within 30 words; the size of the usual joins the delta line. */
    @Test
    fun theYellowAndRedTopCardsAreWithinThirtyWords() {
        // As in the harness world E: the engine's delta and usual, no run-of-nights or "moving the same way" line. Those
        // lines are the night's own findings and stay on the face when the engine gives them.
        val red = dayView(night(today, NightFlag.RED, delta("8.2", mapOf("usualNights" to "41"))))
        val yellow = dayView(night(today, NightFlag.YELLOW, delta("8.0")))
        assertEquals(DayState.RED, red.top.state)
        assertEquals(DayState.YELLOW, yellow.top.state)
        for (v in listOf(red, yellow)) {
            val face = topFace(v)
            assertTrue(words(face) <= 30, "${words(face)} words: $face")
            val deltaLine = v.top.lines.single { it.contains("bpm vs your usual") }
            assertTrue(deltaLine.startsWith("~"), deltaLine)
            for (line in face) assertTrue(CardFaceRules.problems(line).isEmpty(), line)
        }
        assertTrue(red.top.lines.single { it.contains("bpm vs your usual") }.endsWith(" · usual from 41 nights"))
        assertTrue(yellow.top.lines.single { it.contains("bpm vs your usual") }.endsWith(" · usual from 40 nights"))
        assertFalse((red.top.lines + yellow.top.lines).any { it.startsWith("Your usual from") })
    }

    /** The same ring number on the Calendar day row carries the same grade words as on Day detail. */
    @Test
    fun theCalendarDayRowGradesItsDelta() {
        val f = FakeScience(flagsPassed = true, nightOf = { d ->
            if (d == today) night(d, NightFlag.RED, delta("8.2", mapOf("elevatedNights" to "2"))) else night(d, NightFlag.GREEN)
        })
        val v = CalendarModel.build(f, 1, today)
        val sub = assertNotNull(v.days.getValue(today).sub)
        assertTrue(sub.startsWith("~+8 bpm vs your usual"), sub)
        val day = dayView(night(today, NightFlag.RED, delta("8.2", mapOf("elevatedNights" to "2"))))
        assertTrue(day.top.lines.single { it.contains("bpm vs your usual") }.startsWith(sub), "Day detail and Calendar agree")
        saidAll(v.allText())
    }

    /** With four or more tagged causes the sentence stays within 15 words and never names one cause as fact. */
    @Test
    fun possibleReasonsWithManyTagsStayWithinFifteenWords() {
        val three = ScienceText.possibleReasons(listOf("alcohol", "late_meal", "hard_training"), lead = false)
        assertEquals("This is consistent with alcohol, a late meal, hard training, illness or short sleep. Check your tags.", three)
        val sets = listOf(
            listOf("alcohol", "late_meal", "hard_training", "caffeine_late"),
            listOf("late_meal", "caffeine_late", "hot_room"),
            listOf("alcohol", "late_meal", "hard_training", "caffeine_late", "travel", "hot_room", "illness", "short_sleep"),
        )
        for (tags in sets) {
            for (lead in listOf(false, true)) {
                val text = ScienceText.possibleReasons(tags, lead = lead)
                val sentence = text.substringAfter("This is consistent with ").substringBefore(". ")
                assertTrue(WordCount.of("This is consistent with $sentence.") <= CardFaceRules.SENTENCE, text)
                assertTrue(text.endsWith(ScienceText.CHECK_TAGS), text)
                assertTrue(" or " in sentence, "never one cause: $text")
                saidAll(listOf(text))
            }
        }
        assertEquals(
            "This is consistent with alcohol, a late meal, hard training, late caffeine or other causes. Check your tags.",
            ScienceText.possibleReasons(sets[0], lead = false),
        )
    }
}
