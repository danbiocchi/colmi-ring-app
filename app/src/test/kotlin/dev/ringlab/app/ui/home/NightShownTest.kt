package dev.ringlab.app.ui.home

import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.NightShown
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.design.CalendarCellKind
import dev.ringlab.app.ui.nights.CalendarModel
import dev.ringlab.app.ui.nights.DayDetailModel
import dev.ringlab.app.ui.nights.DayState
import dev.ringlab.app.ui.trends.TrendsModel
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * v0.14.1, synthetic nights only: the night rules of every night view (NightShown).
 *  - time asleep never longer than the time in bed shown (high end capped at the time with data in the window);
 *  - a gap is listed only where it overlaps the shown window, clipped to it (and the bar's gaps to the axis);
 *  - each gap is named once; a gap touching an edge from outside is one edge note; a window from stillness alone
 *    says that its edges may be further off.
 */
class NightShownTest {
    private val day: LocalDate = HomeFixtures.TODAY

    /** A finished app window [onset]–[wake] of [tib] minutes, [gapMin] of them without data. */
    private fun window(
        onset: String, wake: String, tib: Double, gapMin: Int = 0, source: String = "app", hrConfirmed: Boolean = true,
        vendor: Pair<String, String>? = null, provisional: Boolean = false,
    ) = MetricView(
        Metrics.SLEEP_TIB, day, MetricStatus.OK, value = tib, provenance = Provenance.RING_REPORTED, grade = Grade.C,
        detail = buildMap {
            put("onset", onset); put("wake", wake); put("onsetUnc", "60"); put("wakeUnc", "60"); put("source", source)
            put("gapMin", gapMin.toString()); put("hrConfirmed", hrConfirmed.toString()); put("edgeDisagrees", "false")
            vendor?.let { put("vendorStart", it.first); put("vendorEnd", it.second) }
            if (provisional) put("provisional", "true")
        },
    )

    private fun night(w: MetricView?, high: Double?, low: Double?, gaps: List<Pair<String, String>>): NightReport =
        HomeFixtures.night(day, window = w, gaps = gaps).copy(
            asleep = MetricView(Metrics.SLEEP_ASLEEP, day, MetricStatus.OK, value = high, value2 = low, grade = Grade.C),
        )

    /** The shape of the reported night: a 5-hour window, the stored high end one hour bin past it, gaps outside it. */
    private val reported = night(
        window("05:00", "10:00", 300.0, hrConfirmed = false), high = 360.0, low = 195.0,
        gaps = listOf("22:45" to "00:10", "11:20" to "12:00"),
    )

    private fun card(n: NightReport) = assertIs<LastNight.Window>(HomeCards.lastNight(n, neverSynced = false, anyNightBefore = true))
    private fun detail(n: NightReport) = DayDetailModel.build(n, DayState.LEARNING, coloured = false, hasTemp = false, dayReport = null, reasons = null)

    // ---------------------------------------------------------------- asleep <= in bed

    @Test
    fun asleepHighEndIsCappedAtTheTimeInBed() {
        val c = card(reported)
        assertEquals("~5 h 00 in bed", c.inBed)
        // A range capped at the window says so ("within this window"), wherever it is shown
        assertEquals("asleep ~3 h 15–5 h 00 (within this window)", c.asleepLine)
        val row = DayDetailModel.asleepRow(reported, DayState.LEARNING)!!
        assertEquals("3 h 15–5 h 00", row.value)
        assertEquals("within this window", row.note)
        val trends = TrendsModel.asleepRow(reported)
        assertEquals("3 h 15–5 h 00", trends.value)
        assertTrue(trends.note!!.contains(TrendsModel.WITHIN_SLEEP_WINDOW), trends.note)
        val health = HealthModel.lastNight(reported, emptyList(), emptyList(), false)
        assertTrue(health.any { it.startsWith("Time asleep: asleep ~3 h 15–5 h 00 (within this window) ○") }, "$health")
        assertEquals(emptyList(), NightCardRules.check(reported, c, detail(reported)))
    }

    @Test
    fun withGapsInsideTheCapIsTheTimeWithData() {
        val n = night(window("23:00", "07:00", 480.0, gapMin = 60), high = 500.0, low = 330.0, gaps = listOf("02:00" to "03:00"))
        val c = card(n)
        // 480 in bed, 60 of them without data: at most 7 h 00 asleep, said "of the 7 h 00 with data in this window"
        assertEquals("asleep ~5 h 30–7 h 00 (of the 7 h 00 with data in this window)", c.asleepLine)
        assertEquals("of the 7 h 00 with data in this window", DayDetailModel.asleepRow(n, DayState.LEARNING)!!.note)
        assertEquals(listOf("no readings 02:00–03:00"), c.gapLines)
        assertEquals(emptyList(), NightCardRules.check(n, c, detail(n)))
    }

    @Test
    fun lowEndNeverPassesTheCappedHighEnd() {
        val a = NightShown.asleep(
            MetricView(Metrics.SLEEP_ASLEEP, day, MetricStatus.OK, value = 260.0, value2 = 230.0),
            window("01:00", "04:00", 180.0, gapMin = 0),
        )!!
        assertEquals(180.0, a.value)
        assertEquals(180.0, a.value2)
        assertTrue(NightShown.capped(a))
        // a range inside the window is left exactly as stored, two-sided, without "within this window"
        val inside = MetricView(Metrics.SLEEP_ASLEEP, day, MetricStatus.OK, value = 150.0, value2 = 90.0)
        assertTrue(inside === NightShown.asleep(inside, window("01:00", "04:00", 180.0)))
        assertFalse(NightShown.capped(inside))
        assertEquals("asleep ~1 h 30–2 h 30", ScienceText.asleep(inside, window("01:00", "04:00", 180.0), emptyList()))
    }

    // ---------------------------------------------------------------- gap clipping

    @Test
    fun gapsOutsideTheWindowAreNotListedForTheNight() {
        val c = card(reported)
        assertEquals(emptyList(), c.gapLines)
        assertEquals(emptyList(), c.gaps)
        val d = detail(reported)
        assertEquals(emptyList(), d.gapLines)
        assertEquals(emptyList(), d.gaps)
        assertFalse(HealthModel.lastNight(reported, emptyList(), emptyList(), false).any { it.startsWith("no readings") })
        assertEquals(emptyList(), CalendarModel.day(reported, CalendarCellKind.LEARNING, coloured = false, hasTemp = false).lines.filter { it.startsWith("no readings") })
    }

    @Test
    fun aGapAcrossAnEdgeIsOneLineAndTheBarDrawsItsPartInTheWindow() {
        val n = night(
            window("05:00", "10:00", 300.0, gapMin = 30), high = 280.0, low = 150.0,
            gaps = listOf("09:30" to "10:40", "04:30" to "05:20"),
        )
        val c = card(n)
        // A gap across an edge is named once, whole, as that edge's note; no clipped line beside it
        val lines = listOf(NightShown.acrossBedtime("04:30", "05:20"), NightShown.acrossWake("09:30", "10:40"))
        assertEquals(lines, c.gapLines)
        assertEquals("no readings 04:30–05:20 across bedtime: it may be earlier", lines[0])
        assertEquals(lines, detail(n).gapLines)
        val health = HealthModel.lastNight(n, emptyList(), emptyList(), false).filter { it.startsWith("no readings") }
        assertEquals(lines, health)
        // the bar draws the part inside the window, on the axis: 09:30–10:00 is past 09:00, 05:00–05:20 is drawn
        assertEquals(listOf(dev.ringlab.app.design.TimeStretch("05:00", "05:20")), c.gaps)
        assertEquals(listOf(dev.ringlab.app.design.TimeStretch("05:00", "05:20")), detail(n).gaps)
        assertEquals(emptyList(), NightCardRules.check(n, c, detail(n)))
        // 23:30–00:15 with a block from 00:00 is one line, not "00:00–00:15" and "23:30–00:00"
        val m = night(window("00:00", "07:00", 420.0, gapMin = 15), 400.0, 300.0, listOf("23:30" to "00:15"))
        assertEquals(listOf("no readings 23:30–00:15 across bedtime: it may be earlier"), card(m).gapLines)
        assertEquals(listOf(dev.ringlab.app.design.TimeStretch("00:00", "00:15")), card(m).gaps)
        assertEquals(emptyList(), NightCardRules.check(m, card(m), detail(m)))
    }

    @Test
    fun anUnfinishedNightKeepsTheGapAfterItsSoFarEnd() {
        // The ring stopped at 03:00, the sync was at 06:30; the stored gap starts at the "so far" wake
        val n = night(window("23:00", "03:00", 240.0, provisional = true), null, null, listOf("03:00" to "06:30", "19:00" to "20:00"))
        val c = card(n)
        assertTrue(c.soFar)
        assertEquals(listOf("no readings 03:00–06:30"), c.gapLines)
        assertEquals(listOf(dev.ringlab.app.design.TimeStretch("03:00", "06:30")), c.gaps)
        val d = DayDetailModel.build(n, DayState.SO_FAR, coloured = false, hasTemp = false, dayReport = null, reasons = null)
        assertEquals(listOf("no readings 03:00–06:30"), d.gapLines)
        assertTrue(HealthModel.lastNight(n, emptyList(), emptyList(), false).contains("no readings 03:00–06:30"))
        // past the axis the line keeps to it (the bar ends at 09:00); no edge notes and no stillness line while not finished
        val late = night(window("23:00", "03:00", 240.0, provisional = true, hrConfirmed = false), null, null, listOf("03:00" to "11:00"))
        assertEquals(listOf("no readings 03:00–09:00"), card(late).gapLines)
        assertNull(card(late).stillOnly)
        assertEquals(emptyList(), NightCardRules.check(n, c, d))
    }

    @Test
    fun aRingRecordFromTheAfternoonKeepsItsGapsToItsWindow() {
        // A vendor-only window 16:00–19:30 is the afternoon before, not "no window": the 21:00 gap is outside it
        val n = night(window("16:00", "19:30", 210.0, source = "vendor", vendor = "16:00" to "19:30"), 200.0, 120.0, listOf("21:00" to "22:00"))
        assertEquals(-480 to -270, NightShown.window(n))
        assertEquals(emptyList(), NightShown.of(n).gapsText)
        assertEquals(emptyList(), NightShown.listedGaps(n))
        assertEquals(emptyList(), card(n).gapLines)
    }

    @Test
    fun clockChangeNights() {
        // Fall back: a gap whose end reads before its start (the repeated hour) is dropped, never read as ~24 h
        val back = night(window("23:00", "07:00", 540.0), 500.0, 380.0, listOf("01:40" to "01:10", "03:00" to "03:30"))
        assertEquals(listOf("03:00" to "03:30"), NightShown.of(back).gapsText)
        assertEquals(listOf("no readings 03:00–03:30"), card(back).gapLines)
        assertEquals(emptyList(), NightShown.clip(listOf("01:40" to "01:10"), NightShown.AXIS_FROM_MIN, NightShown.AXIS_TO_MIN))
        assertEquals(emptyList(), NightCardRules.check(back, card(back), detail(back)))
        // spring forward: 23:00–07:00 on the clock is 420 real minutes in bed; time asleep keeps within them
        val forward = night(window("23:00", "07:00", 420.0, gapMin = 80), 400.0, 260.0, listOf("01:50" to "03:10"))
        val c = card(forward)
        assertEquals("~7 h 00 in bed", c.inBed)
        assertEquals("asleep ~4 h 20–5 h 40 (of the 5 h 40 with data in this window)", c.asleepLine)
        assertEquals(listOf("no readings 01:50–03:10"), c.gapLines)
        assertEquals(emptyList(), NightCardRules.check(forward, c, detail(forward)))
    }

    @Test
    fun aGapThatEndsJustBeforeBedtimeIsOneEdgeNote() {
        val n = night(window("01:00", "07:00", 360.0), high = 380.0, low = 240.0, gaps = listOf("23:30" to "00:30", "19:00" to "20:00"))
        val c = card(n)
        assertEquals(listOf("no readings 23:30–00:30 just before bedtime: it may be earlier"), c.gapLines)
        assertEquals(emptyList(), c.gaps)
        assertTrue(detail(n).gapLines.contains("no readings 23:30–00:30 just before bedtime: it may be earlier"))
        assertTrue(HealthModel.lastNight(n, emptyList(), emptyList(), false).contains("no readings 23:30–00:30 just before bedtime: it may be earlier"))
        assertEquals(emptyList(), NightCardRules.check(n, c, detail(n)))
    }

    @Test
    fun aGapNightIsClippedToTheAxis() {
        val n = HomeFixtures.gapNight(day).copy(gapsText = listOf("18:00" to "14:00"))
        val e = assertIs<LastNight.Empty>(HomeCards.lastNight(n, neverSynced = false, anyNightBefore = true))
        assertEquals(LastNight.Empty.Kind.GAP_NIGHT, e.kind)
        assertEquals(listOf("no readings 21:00–09:00"), e.gapLines)
        assertEquals(listOf(dev.ringlab.app.design.TimeStretch("21:00", "09:00")), e.gaps)
        val d = DayDetailModel.build(n, DayState.GAP, coloured = false, hasTemp = false, dayReport = null, reasons = null)
        assertEquals(listOf(DayDetailModel.NO_READINGS_NIGHT), d.gapLines)
    }

    @Test
    fun aGapLineWhollyOffTheAxisIsNotTurnedBackwards() {
        assertEquals("no readings 11:20–12:00", DayDetailModel.gapLine("11:20", "12:00"))
        assertEquals("no readings 18:00–20:30", DayDetailModel.gapLine("18:00", "20:30"))
        // unchanged: a gap over the axis edge is clipped to it
        assertEquals(ScienceText.gap("21:00", "03:40"), DayDetailModel.gapLine("18:00", "03:40"))
    }

    // ---------------------------------------------------------------- each gap once

    @Test
    fun eachGapIsNamedOnceAndTheAsleepLineNamesNone() {
        val n = night(window("23:00", "07:00", 480.0, gapMin = 90), high = 420.0, low = 280.0, gaps = listOf("02:10" to "03:40"))
        val c = card(n)
        assertEquals(listOf("no readings 02:10–03:40"), c.gapLines)
        assertFalse(c.asleepLine!!.contains("no data"))
        assertEquals(1, c.face().count { it.contains("02:10–03:40") })
        val row = DayDetailModel.asleepRow(n, DayState.LEARNING)!!
        assertFalse(row.note.orEmpty().contains("02:10"))
        assertEquals(1, detail(n).allText().count { it.contains("02:10–03:40") })
        assertEquals(emptyList(), NightCardRules.check(n, c, detail(n)))
    }

    // ---------------------------------------------------------------- window from stillness alone

    @Test
    fun aWindowFromStillnessAloneSaysItsEdgesMayBeFurtherOff() {
        assertEquals("Bedtime and wake may be further off.", NightShown.STILL_ONLY)
        assertEquals(NightShown.STILL_ONLY, card(reported).stillOnly)
        assertTrue(card(reported).face().contains(NightShown.STILL_ONLY))
        assertEquals(NightShown.STILL_ONLY, detail(reported).stillOnly)
        // The reason is behind "Why?" (Home's card, Day detail's Wake row), in words of what was checked
        assertEquals("No ring sleep record covers these times, and heart rate did not confirm them.", NightShown.STILL_ONLY_WHY)
        assertTrue(NightShown.STILL_ONLY_WHY in card(reported).why, "${card(reported).why}")
        assertFalse(NightShown.STILL_ONLY_WHY in card(reported).face())
        val wakeRow = detail(reported).rows.first { it.name == ScienceText.label(Metrics.SLEEP_WAKE) }
        assertTrue(wakeRow.why!!.contains(NightShown.STILL_ONLY_WHY), wakeRow.why)
        // Health says it next to the sleep lines it qualifies
        val health = HealthModel.lastNight(reported, emptyList(), emptyList(), false)
        assertEquals(health.indexOfFirst { it.startsWith("Time asleep:") } + 1, health.indexOf(NightShown.STILL_ONLY), "$health")
        // Calendar, the metric screens' head lines and the Data day text say it too
        assertTrue(NightShown.STILL_ONLY in CalendarModel.day(reported, CalendarCellKind.LEARNING, coloured = false, hasTemp = false).lines)
        val data = dev.ringlab.app.ui.ScienceSummary.format(HomeFixtures.steps(day, soFar = false), reported, hasTemperature = false)
        assertTrue(data.lines().any { it.trim() == NightShown.STILL_ONLY }, data)
        assertTrue(data.contains(NightShown.STILL_ONLY_WHY), data)
        // heart rate confirmed, or the ring's record overlaps, or a hinted edge: no such line
        assertNull(card(night(window("05:00", "10:00", 300.0, hrConfirmed = true), 300.0, 195.0, emptyList())).stillOnly)
        assertNull(card(night(window("05:00", "10:00", 300.0, hrConfirmed = false, vendor = "04:10" to "09:50"), 300.0, 195.0, emptyList())).stillOnly)
        assertNull(card(night(window("05:00", "10:00", 300.0, source = "app+vendor_hint", hrConfirmed = false, vendor = "05:10" to "09:50"), 300.0, 195.0, emptyList())).stillOnly)
        // a night that has not ended says "so far", nothing more
        assertNull(NightShown.stillOnly(night(window("05:00", "08:00", 180.0, hrConfirmed = false, provisional = true), null, null, emptyList())))
        dev.ringlab.app.ui.Said.said(NightShown.STILL_ONLY)
        dev.ringlab.app.ui.Said.said(NightShown.STILL_ONLY_WHY)
        dev.ringlab.app.ui.Said.said(NightShown.beforeBedtime("23:30", "00:30"))
        dev.ringlab.app.ui.Said.said(NightShown.afterWake("10:00", "10:40"))
        dev.ringlab.app.ui.Said.said(NightShown.acrossBedtime("23:30", "00:15"))
        dev.ringlab.app.ui.Said.said(NightShown.acrossWake("09:30", "10:40"))
        dev.ringlab.app.ui.Said.said(card(reported).asleepLine!!)
        dev.ringlab.app.ui.Said.said(TrendsModel.WITHIN_SLEEP_WINDOW)
    }

    /** The stillness night keeps the word limits on Home's hero and Day detail's top card. */
    @Test
    fun aStillnessNightKeepsTheWordLimits() {
        val words = { lines: List<String> -> lines.sumOf { dev.ringlab.app.ui.WordCount.of(it) } }
        for (s in listOf(NightShown.STILL_ONLY, NightShown.STILL_ONLY_WHY, NightShown.acrossBedtime("23:30", "00:15"))) {
            assertTrue(dev.ringlab.app.ui.CardFaceRules.problems(s).isEmpty(), s)
        }
        // Home: overline, clock, in bed, ±, asleep, stillness line, "Why?", validation; with one edge note as well
        val edged = night(window("05:00", "10:00", 300.0, hrConfirmed = false), 360.0, 195.0, listOf("04:20" to "04:40"))
        for (n in listOf(reported, edged)) {
            val c = card(n)
            val hero = listOf("Last night") + c.face() + "Why?"
            assertTrue(words(hero) <= 45, "${words(hero)} words: $hero")
        }
        // Day detail's top card as the screen draws it: overline (not "This night"), title, lines, gap lines, stillness, "Why?"
        fun top(v: dev.ringlab.app.ui.nights.DayDetailView): List<String> =
            listOfNotNull(v.top.overline.takeIf { it != DayDetailModel.THIS_NIGHT }, v.top.title) + v.top.lines +
                v.gapLines.filterNot { it in v.top.lines } + listOfNotNull(v.stillOnly) + listOfNotNull("Why?".takeIf { v.gapLines.isNotEmpty() })
        val learning = detail(reported)
        assertEquals(DayState.LEARNING, learning.top.state)
        assertTrue(words(top(learning)) <= 30, "${words(top(learning))} words: ${top(learning)}")
        for (n in listOf(reported, edged)) {
            val v = DayDetailModel.build(n, DayState.NO_VERDICT, coloured = true, hasTemp = false, dayReport = null, reasons = null)
            assertTrue(words(top(v)) <= 30, "${words(top(v))} words: ${top(v)}")
        }
    }

    // ---------------------------------------------------------------- pure helpers

    @Test
    fun nightMinutesAndIdempotence() {
        assertEquals(-75, NightShown.nightMin("22:45"))
        assertEquals(-360, NightShown.nightMin("18:00"))
        assertEquals(840, NightShown.nightMin("14:00"))
        assertEquals(10, NightShown.nightMin("00:10"))
        val once = NightShown.of(reported)
        assertEquals(once, NightShown.of(once))
        assertTrue(NightShown.of(HomeFixtures.night(day)).let { it.asleep!!.value!! <= it.window!!.value!! })
    }

    @Test
    fun everyRuleHoldsOverAWeekOfSyntheticNights() {
        val nights = listOf(
            reported,
            night(window("23:40", "07:10", 450.0), 510.0, 360.0, listOf("19:00" to "21:30", "12:00" to "13:00")),
            night(window("00:55", "07:45", 410.0, gapMin = 40, source = "app+vendor_hint", vendor = "00:50" to "07:40"), 470.0, 300.0, listOf("03:00" to "03:40")),
            night(window("02:00", "09:30", 450.0, gapMin = 30), 480.0, 310.0, listOf("08:30" to "11:00", "00:40" to "01:30")),
            night(window("21:30", "05:00", 450.0), 440.0, 300.0, listOf("18:00" to "21:10")),
            night(window("00:00", "07:00", 420.0, gapMin = 15, hrConfirmed = false), 450.0, 300.0, listOf("23:30" to "00:15", "07:00" to "07:40")),
            night(window("23:00", "03:00", 240.0, provisional = true), null, null, listOf("03:00" to "06:30")),
            night(window("23:00", "07:00", 540.0), 500.0, 380.0, listOf("01:40" to "01:10")),
            HomeFixtures.gapNight(day).copy(gapsText = listOf("18:00" to "14:00")),
            HomeFixtures.night(day, flag = NightFlag.NO_DATA, gaps = listOf("01:00" to "02:00", "10:00" to "11:00")),
        )
        for (n in nights) {
            val c = HomeCards.lastNight(n, neverSynced = false, anyNightBefore = true)
            val state = when {
                !n.hasData -> DayState.GAP
                ScienceText.provisional(n.window) -> DayState.SO_FAR
                else -> DayState.LEARNING
            }
            val d = DayDetailModel.build(n, state, coloured = false, hasTemp = false, dayReport = null, reasons = null)
            assertEquals(emptyList(), NightCardRules.check(n, c, d), "night ${n.window?.detail} gaps ${n.gapsText}")
        }
    }
}
