package dev.ringlab.app.science

import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.Provenance
import org.junit.jupiter.api.Test
import java.time.LocalDate
import kotlin.math.ln
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReferenceCsvTest {

    @Test
    fun `a good file is read with defaults and units`() {
        val r = ReferenceCsv.parse(
            """
            date,metric,value,device,kind,context
            2026-12-01,rhr_night,54,Polar H10,chest_strap,night
            2026-12-02,steps_day,8012,Counted,counted,day
            2026-12-03,temp_nft,33.1,"Logger, wrist",logger,
            """.trimIndent(),
        )
        assertEquals(emptyList(), r.rejected)
        assertEquals(3, r.entries.size)
        val first = r.entries[0]
        assertEquals(LocalDate.of(2026, 12, 1), first.day)
        assertEquals(Metrics.RHR, first.metric)
        assertEquals(54.0, first.value)
        assertEquals("bpm", first.unit)
        assertEquals(2, first.line)
        assertEquals("Logger, wrist", r.entries[2].device, "a quoted cell may hold a comma")
        assertEquals("night", r.entries[2].context, "context defaults to night")
    }

    @Test
    fun `bad lines are reported with their numbers and good lines are kept`() {
        val r = ReferenceCsv.parse(
            """
            date,metric,value,device,kind
            2026-12-01,rhr_night,54,Polar,chest_strap
            2026-13-01,rhr_night,54,Polar,chest_strap
            2026-12-02,blood_pressure,120,Cuff,other
            2026-12-03,rhr_night,abc,Polar,chest_strap
            2026-12-04,rhr_night,55,Polar,doctor

            2026-12-05,rhr_night,,Polar,chest_strap
            2026-12-06,rmssd_ms,0,Polar,chest_strap
            """.trimIndent(),
        )
        assertEquals(1, r.entries.size)
        assertEquals(6, r.rejected.size)
        assertTrue(r.rejected[0].startsWith("line 3:"), r.rejected[0])
        assertTrue(r.rejected[1].startsWith("line 4:") && r.rejected[1].contains("unknown metric"))
        assertTrue(r.rejected[2].startsWith("line 5:") && r.rejected[2].contains("not a number"))
        assertTrue(r.rejected[3].startsWith("line 6:") && r.rejected[3].contains("unknown kind"))
        assertTrue(r.rejected[4].startsWith("line 8:"))
        assertTrue(r.rejected[5].startsWith("line 9:"))
    }

    @Test
    fun `a missing header column rejects the file`() {
        val r = ReferenceCsv.parse("date,metric,value\n2026-12-01,rhr_night,54\n")
        assertEquals(0, r.entries.size)
        assertTrue(r.rejected.single().contains("missing device,kind"))
        assertTrue(ReferenceCsv.parse("").rejected.single().contains("header"))
    }

    @Test
    fun `rmssd_ms is stored as ln_rmssd`() {
        val r = ReferenceCsv.parse("date,metric,value,device,kind,context\n2026-12-01,rmssd_ms,42,Polar,chest_strap,morning\n")
        val e = r.entries.single()
        assertEquals(Metrics.LN_RMSSD, e.metric)
        assertEquals(ln(42.0), e.value, 1e-12)
        assertEquals("morning", e.context)
    }

    @Test
    fun `clock times give minutes from midnight of the wake date, evening times before it`() {
        val r = ReferenceCsv.parse(
            "date,metric,value,device,kind\n" +
                "2026-12-01,sleep_onset_min,23:40,Garmin,garmin\n" +
                "2026-12-01,sleep_onset_min,00:20,Garmin,garmin\n" +
                "2026-12-01,sleep_wake_min,07:05,Garmin,garmin\n" +
                "2026-12-01,sleep_onset_min,12:00,Garmin,garmin\n" +
                "2026-12-01,sleep_onset_min,25:00,Garmin,garmin\n",
        )
        assertEquals(listOf(-20.0, 20.0, 425.0, -720.0), r.entries.map { it.value })
        assertEquals(1, r.rejected.size)
        assertTrue(r.rejected.single().contains("clock time"))
        assertNull(ReferenceCsv.clockMinutes("7:5"))
    }

    @Test
    fun `the engine stores CSV lines as external imports and reports added and updated`() {
        val f = ScienceFixture()
        val csv = "date,metric,value,device,kind\n2026-12-01,rhr_night,54,Polar,chest_strap\n2026-12-02,rhr_night,55,Polar,chest_strap\nbad\n"
        val first = f.engine.importReferenceCsv(csv)
        assertEquals(2, first.added)
        assertEquals(0, first.updated)
        assertEquals(1, first.rejected.size)
        val second = f.engine.importReferenceCsv(csv)
        assertEquals(0, second.added)
        assertEquals(2, second.updated)
        val rows = f.science.imports(Metrics.RHR, "Polar")
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.provenance == Provenance.EXTERNAL_IMPORT.key })
        f.engine.addReference("Polar", "chest_strap", Metrics.RHR, LocalDate.of(2026, 12, 3), "night", 53.0)
        assertEquals(Provenance.USER_ENTERED.key, f.science.imports(Metrics.RHR, "Polar").last().provenance)
    }

    @Test
    fun `a clock metric given as a decimal and out-of-range values are rejected on every path (review C7)`() {
        val csv = "date,metric,value,device,kind\n" +
            "2026-12-01,sleep_onset_min,23.30,Garmin,garmin\n" +
            "2026-12-01,sleep_wake_min,\"7,15\",Garmin,garmin\n" +
            "2026-12-01,rhr_night,5,Polar,chest_strap\n" +
            "2026-12-01,temp_nft,360,Logger,logger\n" +
            "2026-12-01,sleep_tib_min,20,Garmin,garmin\n" +
            "2026-12-01,steps_day,-3,Garmin,garmin\n" +
            "2026-12-01,rmssd_ms,900,Polar,chest_strap\n" +
            "2026-12-01,sleep_onset_min,-30,Garmin,garmin\n" +
            "2026-12-01,rhr_night,54,Polar,chest_strap\n"
        val r = ReferenceCsv.parse(csv)
        assertEquals(listOf(Metrics.SLEEP_ONSET to -30.0, Metrics.RHR to 54.0), r.entries.map { it.metric to it.value })
        assertEquals(7, r.rejected.size, r.rejected.joinToString("\n"))
        assertTrue(r.rejected[0].startsWith("line 2:") && "decimal" in r.rejected[0], r.rejected[0])
        assertTrue("decimal" in r.rejected[1], r.rejected[1])
        assertTrue(r.rejected.drop(2).all { "out of range" in it }, r.rejected.joinToString("\n"))
        // the same table rejects through the engine
        val f = ScienceFixture()
        val rep = f.engine.importReferenceCsv(csv)
        assertEquals(2, rep.added)
        assertEquals(7, rep.rejected.size)
        assertTrue(runCatching { f.engine.addReference("Polar", "chest_strap", Metrics.RHR, LocalDate.of(2026, 12, 3), "night", 5.0) }.isFailure)
        assertTrue(runCatching { f.engine.addReference("Garmin", "garmin", Metrics.SLEEP_ONSET, LocalDate.of(2026, 12, 3), "night", 23.3) }.isFailure)
        assertTrue(f.engine.addReference("Garmin", "garmin", Metrics.SLEEP_ONSET, LocalDate.of(2026, 12, 3), "night", -30.0))
        // the form and the CSV share one table
        for ((m, r2) in ReferenceCsv.RANGES) {
            val spec = dev.ringlab.app.ui.ReferenceInput.SPECS.getValue(m)
            assertEquals(r2.start, spec.min, m); assertEquals(r2.endInclusive, spec.max, m)
        }
    }
}
