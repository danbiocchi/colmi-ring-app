package dev.ringlab.app.ui.nights

import dev.ringlab.app.design.CalendarCellKind
import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.ui.FakeScience
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.nights.NightsFixture.delta
import dev.ringlab.app.ui.nights.NightsFixture.gapNight
import dev.ringlab.app.ui.nights.NightsFixture.night
import dev.ringlab.app.ui.nights.NightsFixture.notWorkedOut
import dev.ringlab.app.ui.nights.NightsFixture.today
import dev.ringlab.core.science.NightFlag
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The calendar of nights. Every sentence goes through the claims lint. */
class CalendarModelTest {
    private fun fake(passed: Boolean, nightOf: (LocalDate) -> NightReport) = FakeScience(flagsPassed = passed, nightOf = nightOf)

    /** One night of every kind in the week of [today], the rest within the usual. */
    private fun mixed(day: LocalDate): NightReport = when (day) {
        today -> night(day, NightFlag.RED, delta("4.4", mapOf("elevatedNights" to "3")))
        today.minusDays(1) -> night(day, NightFlag.YELLOW, delta("3.4"), tags = listOf("alcohol"))
        today.minusDays(2) -> night(day, NightFlag.ANNOTATED, delta("2.0", mapOf("annotation" to "after vaccination tag of 2026-12-01")))
        today.minusDays(3) -> night(day, NightFlag.ANNOTATED, delta("5.0", mapOf("annotation" to "tagged illness, alcohol")), tags = listOf("illness", "alcohol"))
        today.minusDays(4) -> gapNight(day)
        today.minusDays(5) -> notWorkedOut(day)
        today.minusDays(6) -> night(day, NightFlag.NO_DATA, mapOf("baselineNights" to "40", "needNights" to "30"))
        today.minusDays(7) -> night(day, NightFlag.LEARNING, mapOf("baselineNights" to "12", "needNights" to "30"))
        else -> night(day, NightFlag.GREEN)
    }

    @Test
    fun fiveWeeksMondayFirstAndDaysToComeAreBlank() {
        val v = CalendarModel.build(fake(true, ::mixed), 1, today)
        assertEquals(CalendarModel.DAYS, v.cells.size)
        assertEquals(DayOfWeek.MONDAY, v.cells.first().day.dayOfWeek)
        assertEquals(LocalDate.of(2026, 11, 2), v.cells.first().day)
        assertEquals(LocalDate.of(2026, 12, 6), v.cells.last().day)
        for ((i, c) in v.cells.withIndex()) assertEquals(v.cells.first().day.plusDays(i.toLong()), c.day)
        // Today is a Saturday: the Sunday of the week is still to come.
        assertEquals(CalendarCellKind.FUTURE, v.cells.last().kind)
        assertEquals(1, v.cells.count { it.kind == CalendarCellKind.FUTURE })
        assertNull(v.days[today.plusDays(1)], "a day still to come has no detail row")
        assertEquals("1 Dec", v.cells.single { it.day == LocalDate.of(2026, 12, 1) }.label)
        assertEquals("30", v.cells.single { it.day == LocalDate.of(2026, 11, 30) }.label)
        assertEquals(today, v.initial)
        // Every grid day up to today lies inside the 35 nights the engine was asked for.
        assertTrue(v.cells.filter { !it.day.isAfter(today) }.all { it.day in v.days })
        saidAll(v.allText())
    }

    @Test
    fun everyCellKindOnceTheGateHasPassed() {
        val v = CalendarModel.build(fake(true, ::mixed), 1, today)
        fun cell(back: Long) = v.cells.single { it.day == today.minusDays(back) }
        assertTrue(v.coloured)
        assertNull(v.learning)
        assertEquals(CalendarCellKind.RED to "+4", cell(0).kind to cell(0).sub)
        assertEquals(CalendarCellKind.YELLOW to "+3", cell(1).kind to cell(1).sub)
        // A coloured night whose difference the engine did not give still has a sign of its own: colour is never alone.
        val bare = CalendarModel.build(fake(true) { d -> if (d == today) night(d, NightFlag.YELLOW, detail = emptyMap()) else mixed(d) }, 1, today)
        assertEquals(CalendarCellKind.YELLOW to "↑", bare.cells.single { it.day == today }.let { it.kind to it.sub })
        assertEquals(CalendarCellKind.ANNOTATED to "vax", cell(2).kind to cell(2).sub)
        assertEquals(CalendarCellKind.ANNOTATED to "ill", cell(3).kind to cell(3).sub)
        assertEquals(CalendarCellKind.NO_DATA to "", cell(4).kind to cell(4).sub)
        assertEquals(CalendarCellKind.LEARNING to "", cell(5).kind to cell(5).sub)
        assertEquals(CalendarCellKind.LEARNING to "", cell(6).kind to cell(6).sub)
        assertEquals(CalendarCellKind.LEARNING to "", cell(7).kind to cell(7).sub)
        // Within the usual is a plain cell without a number.
        assertEquals(CalendarCellKind.PLAIN to "", cell(8).kind to cell(8).sub)

        assertEquals(said("Sat 5 Dec · above your usual, second night running"), v.days.getValue(today).title)
        // The delta is a ring number, so it carries its grade words, as on Day detail
        assertEquals(said("~+4 bpm vs your usual"), v.days.getValue(today).sub)
        assertTrue("resting heart rate above your usual on 3 of the last 5 nights" in v.days.getValue(today).lines)
        assertEquals("Fri 4 Dec · above your usual", v.days.getValue(today.minusDays(1)).title)
        assertTrue("tags: alcohol" in v.days.getValue(today.minusDays(1)).lines)
        assertEquals("Thu 3 Dec · noted, not coloured", v.days.getValue(today.minusDays(2)).title)
        assertEquals("kept out of your usual: after vaccination tag of 2026-12-01", v.days.getValue(today.minusDays(2)).sub)
        assertEquals("Tue 1 Dec · no data", v.days.getValue(today.minusDays(4)).title)
        assertEquals(ScienceText.GAP_NIGHT, v.days.getValue(today.minusDays(4)).sub)
        assertTrue(ScienceText.gap("23:10", "03:40") in v.days.getValue(today.minusDays(4)).lines, "the gap is named, never filled")
        assertEquals("Mon 30 Nov · not worked out yet", v.days.getValue(today.minusDays(5)).title)
        assertEquals(ScienceText.NOT_WORKED_OUT_SHORT, v.days.getValue(today.minusDays(5)).sub)
        assertEquals("Sun 29 Nov", v.days.getValue(today.minusDays(6)).title)
        assertEquals("Sat 28 Nov · learning your usual", v.days.getValue(today.minusDays(7)).title)
        assertEquals("learning: 12 of 30 nights", v.days.getValue(today.minusDays(7)).sub)
        assertEquals("Fri 27 Nov · within your usual", v.days.getValue(today.minusDays(8)).title)
        saidAll(v.allText())
    }

    @Test
    fun noColourBeforeTheGateOnlyALearningCard() {
        val v = CalendarModel.build(fake(false, ::mixed), 1, today)
        assertFalse(v.coloured)
        assertTrue(v.cells.none { it.kind == CalendarCellKind.YELLOW || it.kind == CalendarCellKind.RED || it.kind == CalendarCellKind.PLAIN })
        // A night the engine would colour shows the learning dot and no number.
        val t = v.cells.single { it.day == today }
        assertEquals(CalendarCellKind.LEARNING to "", t.kind to t.sub)
        assertEquals("Sat 5 Dec · learning your usual", v.days.getValue(today).title)
        // A gap stays a gap whatever the gate says.
        assertEquals(CalendarCellKind.NO_DATA, v.cells.single { it.day == today.minusDays(4) }.kind)
        val l = assertNotNull(v.learning)
        assertEquals(40 to 30, l.have to l.need) // the fake gate has no "n of m": the newest night's own counts are used
        assertEquals(listOf(CalendarCellKind.ANNOTATED, CalendarCellKind.NO_DATA, CalendarCellKind.LEARNING), v.legend.map { it.kind })
        saidAll(v.allText())
    }

    @Test
    fun learningProgressComesFromTheGate() {
        val l = CalendarModel.learning(GateView(CalendarModel.FLAG_GATE, false, "12 of 30 nights", "30 nights", "the calendar colours"), null)
        assertEquals(12 to 30, l.have to l.need)
        assertEquals("Learning your usual", said(l.title))
        assertEquals(
            "Colours start after 30 usable nights. Tap a day for details.",
            said(l.body),
        )
        val none = CalendarModel.learning(null, null)
        assertEquals(0 to 30, none.have to none.need)
    }

    @Test
    fun legendWordsAndNoGreenAnywhere() {
        val legend = CalendarModel.legend(coloured = true)
        assertEquals(
            listOf(
                "3+ bpm above your usual", "4+ bpm above, two nights running",
                "tagged illness or vaccination: not coloured", "no data", "within your usual",
                "learning, or not counted",
            ),
            saidAll(legend.map { it.text }),
        )
        assertEquals(listOf("+3", "+4", "vax", "", "", ""), legend.map { it.sample })
        val v = CalendarModel.build(fake(true, ::mixed), 1, today)
        for (t in v.allText()) {
            assertFalse("green" in t.lowercase(), t)
            assertFalse("possible" in t.lowercase() || "likely" in t.lowercase(), "tier words are not night colours: $t")
        }
        assertTrue(CalendarCellKind.entries.none { it.name == "GREEN" })
    }

    @Test
    fun explainerAndTheOwnersRecordAreShown() {
        val v = CalendarModel.build(fake(true, ::mixed), 1, today)
        assertEquals(ScienceText.UNUSUAL_EXPLAINER, said(v.explainer))
        assertEquals("So far 9 of your nights were yellow or red. Of these, 6 have a tag.", said(v.record))
    }

    @Test
    fun deltaAndAnnotationLabels() {
        assertEquals("+3", CalendarModel.deltaLabel(3.4))
        assertEquals("+5", CalendarModel.deltaLabel(4.6))
        assertEquals("-2", CalendarModel.deltaLabel(-2.2))
        assertEquals("0", CalendarModel.deltaLabel(0.2))
        assertEquals("", CalendarModel.deltaLabel(null))
        assertEquals("vax", CalendarModel.annotationLabel(night(today, NightFlag.ANNOTATED, tags = listOf("vaccination"))))
        assertEquals("ill", CalendarModel.annotationLabel(night(today, NightFlag.ANNOTATED, delta("1", mapOf("annotation" to "after illness tag of 2026-12-01")))))
        assertEquals("tag", CalendarModel.annotationLabel(night(today, NightFlag.ANNOTATED)))
        assertEquals("Fri 4 Dec", CalendarModel.dayLabel(LocalDate.of(2026, 12, 4)))
        // A Monday starts its own week: the grid then ends on the Sunday six days later.
        val monday = LocalDate.of(2026, 12, 7)
        assertEquals(monday.minusWeeks(4), CalendarModel.gridStart(monday))
        assertEquals(LocalDate.of(2026, 11, 2), CalendarModel.gridStart(LocalDate.of(2026, 12, 6)))
    }
}
