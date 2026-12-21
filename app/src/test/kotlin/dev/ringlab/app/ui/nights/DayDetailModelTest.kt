package dev.ringlab.app.ui.nights

import dev.ringlab.app.design.NoteKind
import dev.ringlab.app.design.TimeStretch
import dev.ringlab.app.science.BaselineView
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.TagEffectView
import dev.ringlab.app.ui.FakeScience
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.nights.NightsFixture.delta
import dev.ringlab.app.ui.nights.NightsFixture.gapNight
import dev.ringlab.app.ui.nights.NightsFixture.night
import dev.ringlab.app.ui.nights.NightsFixture.notWorkedOut
import dev.ringlab.app.ui.nights.NightsFixture.today
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The day detail in every state. Every sentence goes through the claims lint. */
class DayDetailModelTest {
    private fun view(n: NightReport, passed: Boolean = true, temp: Boolean = true, configure: FakeScience.() -> Unit = {}): DayDetailView {
        val f = FakeScience(temperature = temp, flagsPassed = passed, nightOf = { n })
        f.configure()
        return DayDetailModel.build(f, 1, n.day).also { saidAll(it.allText()) }
    }

    private fun DayDetailView.row(name: String) = rows.single { it.name == name }

    @Test
    fun theTitleNamesTheNightByItsWakeDate() {
        assertEquals("Night to Sat 5 Dec", said(DayDetailModel.title(today)))
    }

    @Test
    fun aYellowNightIsAWarnNoteWithTheAppsOwnLinesAndUnrankedReasons() {
        val n = night(today, NightFlag.YELLOW, delta("3.4", mapOf("corroborating" to "temp_nft")), tags = listOf("alcohol"))
        val v = view(n) {
            tags = mapOf(today to listOf("alcohol" to 3.0), today.minusDays(2) to listOf("travel" to null, "alcohol" to 1.0))
            effects = listOf(
                TagEffectView("alcohol", Metrics.RHR, 6, 31, 3.2, 2.1, 4.9, true),
                TagEffectView("alcohol", Metrics.SLEEP_TIB, 6, 31, -20.0, -30.0, -10.0, true),
                TagEffectView("travel", Metrics.RHR, 5, 31, 1.0, -1.0, 3.0, false),
            )
        }
        assertEquals(DayState.YELLOW, v.top.state)
        assertEquals(NoteKind.WARN, v.top.note)
        assertEquals("Above your usual", v.top.overline)
        assertEquals("Resting heart rate above your usual", v.top.title)
        assertEquals(
            listOf(
                // The delta is a ring number, so it carries the estimate mark (v0.9: "~")
                // The size of the usual joins the delta line (30 words on the card face)
                "~+3 bpm vs your usual · usual from 40 nights",
                "moving the same way: finger temperature",
            ),
            v.top.lines,
        )
        assertFalse(v.top.showBar)

        val r = assertNotNull(v.reasons)
        assertEquals("Possible reasons", r.title)
        // The night's own tag first, then the tags of the two nights before; a tag is listed once.
        assertEquals(listOf("Alcohol (3 drinks)", "Travel"), r.tags.map { it.label })
        assertEquals(listOf("tagged on this night", "tagged on 2 nights before"), r.tags.map { it.night })
        assertEquals(
            "On nights you tagged alcohol, your resting heart rate was about 3 bpm higher (2 to 5) than on other nights. From 6 tagged and 31 other nights.",
            r.tags[0].effect,
        )
        assertNull(r.tags[1].effect, "an effect that is not reportable is never shown")
        assertNull(r.noTags)
        assertEquals(DayDetailModel.COMMON_CAUSES, r.common)
        // The tag rows name the tags, so no "You tagged" lead; the long texts stand behind "Why?".
        assertEquals(ScienceText.possibleReasons(listOf("alcohol", "travel", "alcohol"), lead = false), r.check)
        assertFalse("You tagged" in r.check, r.check)
        assertTrue(r.check.endsWith("Check your tags."))
        assertEquals(ScienceText.REASON_SIZES, r.sizes)
        assertTrue(r.notRanked.startsWith("Not ranked"))
        assertEquals(DayDetailModel.NOT_RANKED_SHORT, r.notRankedShort)
        assertEquals(listOf(DayDetailModel.NOT_RANKED, DayDetailModel.COMMON_CAUSES, ScienceText.REASON_SIZES), r.detailParts)
        for (t in v.allText()) {
            assertFalse(Regex("most likely|likely change|caused by|because of", RegexOption.IGNORE_CASE).containsMatchIn(t), t)
        }
    }

    @Test
    fun aRedNightIsAnAlertNoteAndWithoutTagsSaysSo() {
        val v = view(night(today, NightFlag.RED, delta("4.6", mapOf("elevatedNights" to "3"))))
        assertEquals(DayState.RED, v.top.state)
        assertEquals(NoteKind.ALERT, v.top.note)
        assertEquals("Second night above your usual", v.top.title)
        assertTrue("resting heart rate above your usual on 3 of the last 5 nights" in v.top.lines)
        val r = assertNotNull(v.reasons)
        assertTrue(r.tags.isEmpty())
        assertEquals("No tags on this night or the 2 nights before.", r.noTags)
        assertEquals("This is consistent with alcohol, illness, hard training or short sleep. Check your tags.", r.check)
    }

    @Test
    fun coloursNeedTheGate() {
        val v = view(night(today, NightFlag.RED, delta("4.6")), passed = false)
        assertEquals(DayState.LEARNING, v.top.state)
        assertNull(v.top.note)
        assertNull(v.reasons)
    }

    @Test
    fun anAnnotatedNightIsAPlainCardKeptOutOfTheUsual() {
        val v = view(night(today, NightFlag.ANNOTATED, delta("5.0", mapOf("annotation" to "tagged illness")), tags = listOf("illness")))
        assertEquals(DayState.ANNOTATED, v.top.state)
        assertNull(v.top.note)
        assertFalse(v.top.dashed)
        assertEquals("Noted, not coloured", v.top.overline)
        assertEquals("kept out of your usual: tagged illness", v.top.lines.first())
        assertTrue("+5 bpm vs your usual" in v.top.lines, "${v.top.lines}")
        assertNull(v.reasons)
    }

    @Test
    fun aNightWithinTheUsualAndItsComponents() {
        val v = view(night(today, NightFlag.GREEN, gaps = listOf("02:10" to "03:40")))
        assertEquals(DayState.WITHIN, v.top.state)
        assertEquals("Within your usual", v.top.title)
        assertNull(v.top.note)
        assertEquals(TimeStretch("00:55", "07:45"), v.inBed)
        assertEquals(listOf(TimeStretch("02:10", "03:40")), v.gaps)
        assertEquals(listOf(ScienceText.gap("02:10", "03:40")), v.gapLines)
        assertEquals(
            listOf("Resting heart rate", "Time asleep", "Bedtime", "Wake time", "Time in bed", "Finger temperature"),
            v.rows.map { it.name },
        )

        val rhr = v.row("Resting heart rate")
        assertEquals("59 bpm", rhr.value)
        assertEquals(TrustMarkKind.HALF, rhr.mark)
        assertEquals("ring estimate", rhr.tag)
        // The delta carries "~", as on the top card
        assertEquals("~+5 vs your usual 54 ±2 · 61 of 82 expected readings", rhr.note)
        assertEquals(Triple(54.0, 2.0, 59.0), Triple(rhr.median, rhr.spread, rhr.low))
        assertTrue(rhr.showBar)

        val asleep = v.row("Time asleep")
        assertEquals("5 h 40–6 h 40", asleep.value)
        assertEquals(TrustMarkKind.HOLLOW, asleep.mark)
        assertEquals("rough estimate", asleep.tag)
        // v0.14.1: the gap is named once, under the bar (gapLines), not again in this row
        assertNull(asleep.note)
        assertEquals(listOf("no readings 02:10–03:40"), v.gapLines)
        assertFalse(asleep.showBar, "time asleep is never compared with a usual")

        // v0.9: the row's half mark says "estimate"; "±" says how far off; the ring's record is behind "Why?"
        assertEquals("00:55", v.row("Bedtime").value)
        assertEquals("±30 min", v.row("Bedtime").note)
        // One "Why?" for both edges, under the Wake row
        assertNull(v.row("Bedtime").why)
        assertTrue(ScienceText.RING_RECORD_WHY in v.row("Wake time").why.orEmpty(), "${v.row("Wake time").why}")
        assertEquals("07:45", v.row("Wake time").value)
        assertFalse(v.row("Bedtime").showBar)

        val tib = v.row("Time in bed")
        assertEquals("6 h 50", tib.value)
        assertEquals(TrustMarkKind.HALF, tib.mark)
        assertEquals(
            // v0.8: the window words stand once, on the Bedtime row above; the chip says "ring estimate"
            // The span is a ring estimate too
            "~00:55–07:45 · your usual 7 h 10 ±25 min",
            tib.note,
        )
        assertEquals(Triple(430.0, 25.0, 410.0), Triple(tib.median, tib.spread, tib.low))

        val temp = v.row("Finger temperature")
        // Outside the band the signed deviation always stands with its band.
        assertEquals("+0.9 °C (±0.4)", temp.value)
        assertEquals(TrustMarkKind.HOLLOW, temp.mark)
        // Every number of the night carries the validation words, as v0.6 showed them.
        for (name in listOf("Resting heart rate", "Time asleep", "Bedtime", "Wake time", "Time in bed", "Finger temperature")) {
            val r = v.row(name)
            assertEquals(ScienceText.NOT_VALIDATED, r.validation, name)
            assertFalse(r.validated, name)
            assertTrue(r.validation!! in v.allText(), name)
        }
        assertEquals("rough estimate", temp.tag)
        assertEquals("0.9 °C above your usual (±0.4)", temp.note)
        assertEquals(Triple(33.0, 0.4, 33.9), Triple(temp.median, temp.spread, temp.low))
    }

    @Test
    fun oxygenIsARowWithoutANumberAndTheRingsSpo2IsNeverShown() {
        for (n in listOf(night(today), gapNight(today), notWorkedOut(today))) {
            val v = view(n)
            assertEquals("Oxygen saturation", v.cannotName)
            assertEquals(ScienceText.NOT_MEASURABLE, v.cannotText)
            assertFalse((v.cannotName + v.cannotText).any { it.isDigit() })
            assertTrue(v.rows.none { "oxygen" in it.name.lowercase() || "spo2" in it.name.lowercase() })
            assertTrue(v.allText().none { "%" in it }, "no percentage anywhere on the day detail")
        }
    }

    @Test
    fun aRingWithoutTheSensorShowsNoTemperature() {
        val v = view(night(today, NightFlag.YELLOW, delta("3.4", mapOf("corroborating" to "temp_nft")), temp = null), temp = false)
        for (t in v.allText()) assertFalse("temperature" in t.lowercase(), t)
    }

    @Test
    fun aGapNightIsADashedCardWithTheHatchedBarAndNothingFilledIn() {
        val v = view(gapNight(today))
        assertEquals(DayState.GAP, v.top.state)
        assertTrue(v.top.dashed)
        assertTrue(v.top.showBar)
        // One overline for every night; the title says there is no data.
        assertEquals(DayDetailModel.THIS_NIGHT, v.top.overline)
        assertEquals(DayDetailModel.NO_DATA_TITLE, v.top.title)
        assertEquals(listOf(DayDetailModel.gapLine("23:10", "03:40"), DayDetailModel.NOTHING_FILLED), v.top.lines)
        assertEquals(ScienceText.gap("23:10", "03:40"), DayDetailModel.gapLine("23:10", "03:40"))
        // A gap past the night axis is clipped to it; a gap over the whole axis says so.
        assertEquals(ScienceText.gap("21:00", "03:40"), DayDetailModel.gapLine("18:00", "03:40"))
        assertEquals(DayDetailModel.NO_READINGS_NIGHT, DayDetailModel.gapLine("12:00", "11:59"))
        assertNull(v.inBed, "no window is drawn for a night without data")
        assertEquals(listOf(TimeStretch("23:10", "03:40")), v.gaps)
        // "No data" stands once, in the top card; no row repeats it.
        assertTrue(v.rows.isEmpty())
        assertNull(v.reasons)
        // Without stored gap times the whole axis is hatched.
        assertEquals(listOf(TimeStretch("21:00", "09:00")), view(gapNight(today, gaps = emptyList())).gaps)
    }

    @Test
    fun aNightNotWorkedOutYetSaysSoAndIsNotAGap() {
        val v = view(notWorkedOut(today))
        assertEquals(DayState.NOT_WORKED_OUT, v.top.state)
        assertTrue(v.top.dashed)
        assertFalse(v.top.showBar)
        assertEquals("Not worked out yet", v.top.title)
        assertEquals(listOf(ScienceText.NOT_WORKED_OUT_SHORT), v.top.lines)
        assertEquals(DayDetailModel.NO_VALUE, v.rows.single().value)
        assertTrue(v.gaps.isEmpty())
    }

    @Test
    fun learningShowsProgressAndTheLearningWordsOfTheUsual() {
        val learning = BaselineView(BaselineState.NONE, 6, null, null, null, null, null)
        val base = night(today, NightFlag.LEARNING, mapOf("baselineNights" to "6", "usualNights" to "6", "needNights" to "30"))
        val v = view(base.copy(rhr = base.rhr!!.copy(baseline = learning), temp = base.temp!!.copy(baseline = learning)), passed = false)
        assertEquals(DayState.LEARNING, v.top.state)
        assertEquals(6 to 30, v.top.learning)
        assertEquals("6 of 30 nights", v.top.title)
        assertEquals(
            listOf("No night is marked unusual until 30 nights count. A provisional usual is only a guide."),
            v.top.lines,
        )
        val rhr = v.row("Resting heart rate")
        assertEquals("learning your usual: 6 of 14 nights · 61 of 82 expected readings", rhr.note)
        assertFalse(rhr.showBar, "no bar before a usual exists")
        val temp = v.row("Finger temperature")
        assertEquals(DayDetailModel.NO_VALUE, temp.value)
        assertEquals("learning your usual: 6 of 14 nights", temp.note)
        assertFalse(temp.showBar)
    }

    @Test
    fun aProvisionalUsualIsNamedAsProvisional() {
        val b = BaselineView(BaselineState.PROVISIONAL, 19, 54.0, 2.0, 1.0, 1.0, 0.5)
        assertEquals("your usual 54 bpm ±2 (provisional, 19 nights)", said(DayDetailModel.usualText(Metrics.RHR, b)!!))
        assertEquals("your usual 54 bpm", DayDetailModel.usualText(Metrics.RHR, b.copy(state = BaselineState.ESTABLISHED, robustSd = null)))
        assertNull(DayDetailModel.usualText(Metrics.RHR, null))
        assertEquals("your usual holds 20 nights; this night is not compared", said(DayDetailModel.usualText(Metrics.RHR, null, 20)!!))
    }

    @Test
    fun tooFewReadingsGiveNoValueAndNoVerdict() {
        val base = night(today, NightFlag.NO_DATA, mapOf("baselineNights" to "40", "needNights" to "30"), gaps = listOf("01:00" to "05:30"))
        val n = base.copy(
            rhr = MetricView(Metrics.RHR, today, MetricStatus.INSUFFICIENT, n = 4, provenance = Provenance.RING_REPORTED),
            asleep = MetricView(Metrics.SLEEP_ASLEEP, today, MetricStatus.INSUFFICIENT),
            temp = MetricView(Metrics.TEMP, today, MetricStatus.INSUFFICIENT, reason = "too few readings"),
        )
        val v = view(n)
        assertEquals(DayState.NO_VERDICT, v.top.state)
        assertTrue(v.top.dashed && v.top.showBar)
        assertEquals("This night", v.top.overline)
        assertEquals(DayDetailModel.NOT_JUDGED, v.top.title)
        assertEquals(listOf("Needs a confirmed sleep window and enough readings.", DayDetailModel.NOTHING_FILLED_SHORT), v.top.lines)
        val rhr = v.row("Resting heart rate")
        assertEquals("no reliable reading", rhr.value)
        assertEquals("only 4 usable readings (need 6)", rhr.note)
        assertEquals(TrustMarkKind.NONE, rhr.mark)
        assertFalse(rhr.showBar)
        assertEquals("no reliable reading", v.row("Time asleep").value)
        // v0.14.1: the gap is named once, under the bar, not again in this row
        assertEquals("time asleep: too much of the night has no data", v.row("Time asleep").note)
        assertEquals("no reliable reading", v.row("Finger temperature").value)
        // The value says "no reliable reading"; the note gives only the reason.
        assertEquals("too few readings", v.row("Finger temperature").note)
    }

    @Test
    fun aNightNotFinishedShowsValuesSoFarWithoutAComparison() {
        val base = night(today, NightFlag.LEARNING)
        val n = base.copy(
            window = base.window!!.let { it.copy(detail = it.detail + ("provisional" to "true")) },
            rhr = base.rhr!!.copy(detail = mapOf("provisional" to "true")),
        )
        val v = view(n)
        assertEquals(DayState.SO_FAR, v.top.state)
        assertEquals("Night so far", v.top.overline)
        assertTrue(ScienceText.NIGHT_SO_FAR in v.top.lines)
        assertEquals("so far ~59 bpm", v.row("Resting heart rate").value)
        assertFalse(v.row("Resting heart rate").showBar)
        assertTrue(v.rows.none { it.name == "Time asleep" }, "no time asleep before the night has ended")
        assertEquals("so far ~6 h 50", v.row("Time in bed").value)
        assertEquals("so far ~00:55–07:45 (night not finished: sync again after waking)", v.row("Time in bed").note)
        assertTrue(v.rows.none { it.showBar })
    }

    @Test
    fun aGreyedValueKeepsTheDashedMarkAndGreyedReadingsAreCounted() {
        val base = night(today)
        val v = view(base.copy(rhr = base.rhr!!.copy(grade = Grade.X)))
        assertEquals(TrustMarkKind.DASHED, v.row("Resting heart rate").mark)
        assertEquals("may be filled in by the ring's software", v.row("Resting heart rate").tag)
        // The fake day holds 90 usable and 5 greyed readings.
        val g = assertNotNull(v.greyed)
        assertEquals("5 of 95 heart-rate readings greyed", g.count)
        assertEquals("may be filled in by the ring's software · not in trends", g.words)
        assertNull(DayDetailModel.greyed(null))
    }

    @Test
    fun aValueWithoutStoredProvenanceReadsAsARoughEstimate() {
        val base = night(today)
        val v = view(base.copy(temp = base.temp!!.copy(provenance = Provenance.NO_DATA, grade = null)))
        assertEquals(TrustMarkKind.HOLLOW, v.row("Finger temperature").mark)
        assertEquals("rough estimate", v.row("Finger temperature").tag)
    }
}
