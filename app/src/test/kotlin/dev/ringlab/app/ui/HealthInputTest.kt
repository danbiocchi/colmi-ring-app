package dev.ringlab.app.ui

import dev.ringlab.app.science.ReferenceCsv
import dev.ringlab.app.ui.Said.said
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.TagNames
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.time.LocalDate
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pure checks behind the Health tab's input forms. */
class HealthInputTest {
    private val today = LocalDate.of(2026, 12, 5)

    // ---------------------------------------------------------------- counted walk step totals

    @Test
    fun aStepTotalIsTakenOnlyWhenConnectedAndAtMostFiveSecondsOld() {
        val live = LiveSteps()
        val none = live.read(connected = true, nowMs = 10_000, today = today)
        assertNull(none.steps)
        assertEquals(LiveSteps.NONE_YET, said(none.note))

        live.onReading(4210, atMs = 10_000, day = today)
        val fresh = live.read(connected = true, nowMs = 14_000, today = today)
        assertEquals(4210, fresh.steps)
        assertEquals(4L, fresh.ageS)
        assertEquals("Ring step total: 4,210 (received 4 s ago)", said(fresh.note))

        val edge = live.read(connected = true, nowMs = 15_000, today = today)
        assertEquals(4210, edge.steps) // exactly 5 s is still fresh

        val old = live.read(connected = true, nowMs = 15_001, today = today)
        assertNull(old.steps, "a reading older than 5 s is never handed over")
        assertEquals(5L, old.ageS)
        assertTrue(said(old.note).startsWith("No fresh step total from the ring"), old.note)

        val off = live.read(connected = false, nowMs = 11_000, today = today)
        assertNull(off.steps, "nothing while the ring is not connected")
        assertEquals(LiveSteps.NOT_CONNECTED, said(off.note))

        // a reading from yesterday (the total starts again at midnight) is never today's
        val dayBefore = LiveSteps().apply { onReading(9000, 10_000, today.minusDays(1)) }
        assertNull(dayBefore.read(true, 11_000, today).steps)

        live.clear()
        assertNull(live.read(true, 10_001, today).steps)
    }

    @Test
    fun aWalkAcrossMidnightOrWithAnOldTotalIsRefused() {
        assertNull(WalkCheck.refuse(today, today, today, 2, 3))
        assertEquals(WalkCheck.NEEDS_LIVE_TOTALS, said(WalkCheck.refuse(null, null, today, null, null)!!), "typed totals are refused")
        assertEquals(WalkCheck.NEEDS_LIVE_TOTALS, WalkCheck.refuse(today, today, today, 2, null), "one typed total is refused too")
        assertEquals(WalkCheck.NEEDS_LIVE_TOTALS, WalkCheck.refuse(today, today, today, null, 2))
        for (note in listOf(LiveSteps.NOT_CONNECTED, LiveSteps.NONE_YET, LiveSteps.stale(9))) {
            assertFalse("type" in note, "the notes never point to typing the totals: $note")
        }
        assertEquals(WalkCheck.CROSSES_MIDNIGHT, said(WalkCheck.refuse(today.minusDays(1), today, today, 1, 1)!!))
        assertEquals(WalkCheck.CROSSES_MIDNIGHT, WalkCheck.refuse(today.minusDays(1), null, today, 1, null))
        val old = WalkCheck.refuse(today, today, today, 1, 6)
        assertNotNull(old)
        said(old)
    }

    // ---------------------------------------------------------------- tag values

    @Test
    fun tagValuesAreCheckedPerTag() {
        assertEquals(3.0 to null, TagInput.check(TagNames.ALCOHOL, "3"))
        assertEquals(0.0 to null, TagInput.check(TagNames.ALCOHOL, "0"))
        assertNull(TagInput.check(TagNames.ALCOHOL, "-1").first)
        assertEquals(2.0 to null, TagInput.check(TagNames.VACCINATION, "2"))
        val dose3 = TagInput.check(TagNames.VACCINATION, "3")
        assertNull(dose3.first, "a '3' typed for alcohol never becomes vaccination dose 3")
        said(dose3.second!!)
        assertEquals(4.0 to null, TagInput.check(TagNames.FELT_STRESS, "4"))
        assertNull(TagInput.check(TagNames.FELT_STRESS, "6").first)
        assertNull(TagInput.check(TagNames.FELT_STRESS, "2.5").first)
        assertNull(TagInput.check(TagNames.FELT_STRESS, "x").first)
        assertEquals(null to null, TagInput.check(TagNames.TRAVEL, "3"), "tags without a value ignore the field")
        assertEquals(null to null, TagInput.check(TagNames.ALCOHOL, " "), "a blank field saves no value")
    }

    // ---------------------------------------------------------------- typed reference entries

    @Test
    fun clockTimesAreTypedAsHhMmAndDecimalsAreRefusedForClockMetrics() {
        assertEquals(-30.0, ReferenceInput.check(Metrics.SLEEP_ONSET, "23:30").first)
        assertEquals(15.0, ReferenceInput.check(Metrics.SLEEP_ONSET, "00:15").first)
        assertEquals(435.0, ReferenceInput.check(Metrics.SLEEP_WAKE, "07:15").first)
        val decimal = ReferenceInput.check(Metrics.SLEEP_ONSET, "23.30")
        assertNull(decimal.first, "23.30 is never stored as 23.3 minutes")
        assertTrue(said(decimal.second!!).contains("HH:MM"))
        assertNull(ReferenceInput.check(Metrics.SLEEP_WAKE, "15:00").first, "wake times are on the wake date up to 14:00")
        said(ReferenceInput.check(Metrics.SLEEP_WAKE, "15:00").second!!)
        assertEquals(-30.0, ReferenceInput.check(Metrics.SLEEP_ONSET, "-30").first, "minutes still work")
        assertNull(ReferenceInput.check(Metrics.SLEEP_ONSET, "900").first)
    }

    @Test
    fun valuesOutsideAPlausibleRangeAreRefusedWithTheReason() {
        assertEquals(54.0, ReferenceInput.check(Metrics.RHR, "54").first)
        for ((metric, bad) in listOf(
            Metrics.RHR to "300", Metrics.RHR to "10", Metrics.STEPS to "200000", Metrics.SLEEP_TIB to "30",
            Metrics.TEMP to "50", ReferenceInput.RMSSD_MS to "0", ReferenceInput.RMSSD_MS to "400", Metrics.LN_RMSSD to "8",
        )) {
            val (v, why) = ReferenceInput.check(metric, bad)
            assertNull(v, "$metric $bad")
            assertTrue(said(why!!).startsWith("Out of range"), why)
        }
        val nan = ReferenceInput.check(Metrics.RHR, "abc")
        assertNull(nan.first)
        said(nan.second!!)
        assertEquals(42.0, ReferenceInput.check(ReferenceInput.RMSSD_MS, "42").first)
        // the engine converts rmssd_ms to ln: the typed ms value is what the form passes on
        assertEquals(ln(42.0), ReferenceCsv.convert(ReferenceInput.RMSSD_MS, "42.0").first!!.second, 1e-9)
    }

    @Test
    fun theFormOffersRmssdShowsUnitAndExampleAndLocksTheContextThatPairs() {
        assertTrue(ReferenceInput.RMSSD_MS in ReferenceInput.metrics(true))
        assertTrue(Metrics.TEMP !in ReferenceInput.metrics(false))
        assertTrue(ReferenceInput.metrics(true).all { it in ReferenceCsv.METRICS }, "every offered metric is one the engine takes")
        for (m in ReferenceInput.metrics(true)) said(ReferenceInput.hint(m))
        assertTrue(ReferenceInput.hint(Metrics.SLEEP_ONSET).contains("like 23:30"))
        assertEquals("night", ReferenceInput.context(Metrics.RHR, "morning"))
        assertEquals("night", ReferenceInput.context(Metrics.SLEEP_WAKE, "day"))
        assertEquals("day", ReferenceInput.context(Metrics.STEPS, "night"))
        assertEquals("morning", ReferenceInput.context(ReferenceInput.RMSSD_MS, "night"))
        assertEquals("morning", ReferenceInput.context(Metrics.LN_RMSSD, "night"))
    }

    // ---------------------------------------------------------------- CSV label and test plan

    @Test
    fun theCsvLabelSaysTheHeaderComesFirstAndItsExampleImports() {
        said(ReferenceInput.CSV_LABEL)
        assertTrue(ReferenceInput.CSV_LABEL.startsWith("Paste CSV like this") && ReferenceInput.CSV_EXAMPLE.startsWith("date,metric,value,device,kind"))
        val r = ReferenceCsv.parse(ReferenceInput.CSV_EXAMPLE)
        assertEquals(1, r.entries.size, "${r.rejected}")
        assertEquals(emptyList(), r.rejected)
    }

    @Test
    fun theTestPlanSaysTheSameAsTheCsvLabel() {
        // The test plan lives in the project's docs folder, beside the app; a source-only copy does not have it.
        val planFile = File(SourceTree.root.parentFile, "docs/09-app-v0.6-test-plan.md")
        assumeTrue(planFile.isFile, "docs/09-app-v0.6-test-plan.md is not in this checkout: skipped")
        val plan = planFile.readText()
        assertTrue("The first line of the pasted CSV must be the header" in plan)
        assertTrue("2026-12-01,rhr_night,55,Polar H10,chest_strap" in plan)
    }
}
