package dev.ringlab.app.science

import dev.ringlab.app.ui.HealthModel
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.Provenance
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Integration additions: the per-device entry list with a remove button
 * and the stored free weekdays. Removing an entry removes only that user-entered row and re-runs the comparison.
 */
class ReferenceEntriesTest {

    @Test
    fun `entries are listed by device and removing one re-runs the comparison and touches no ring data`() {
        val f = ScienceFixture()
        f.history(20)
        for (k in 1..6) f.engine.addReference("Polar H10", "chest_strap", Metrics.RHR, f.today.minusDays(k.toLong()), "night", 54.0)
        f.engine.addReference("Garmin", "garmin", Metrics.STEPS, f.today.minusDays(1), "day", 9000.0)
        f.recompute()

        val entries = f.engine.referenceEntries()
        assertEquals(7, entries.size)
        assertEquals(listOf("Garmin", "Polar H10"), entries.map { it.sourceDevice }.distinct())
        assertTrue(entries.all { it.provenance == Provenance.USER_ENTERED.key })
        val before = f.engine.validations(f.device).single { it.metric == Metrics.RHR }.n
        val samplesBefore = f.extra.base.samples.size
        val nightlyBefore = f.science.nightlyRows.size

        val polar = entries.filter { it.sourceDevice == "Polar H10" }
        f.engine.removeReference(polar.first().id)

        assertEquals(6, f.engine.referenceEntries().size)
        assertEquals(before - 1, f.engine.validations(f.device).single { it.metric == Metrics.RHR }.n)
        assertEquals(samplesBefore, f.extra.base.samples.size)
        assertEquals(nightlyBefore, f.science.nightlyRows.size)

        // Down to 4 pairs: under 5, so no comparison any more.
        f.engine.removeReference(polar[1].id)
        assertTrue(f.engine.validations(f.device).none { it.metric == Metrics.RHR })

        assertFailsWith<IllegalArgumentException> { f.engine.removeReference(999_999) }
    }

    @Test
    fun `free weekdays default to the weekend and read back what was saved`() {
        val f = ScienceFixture()
        assertEquals(setOf(6, 7), f.engine.freeWeekdays())
        f.engine.setFreeWeekdays(setOf(5, 6))
        assertEquals(setOf(5, 6), f.engine.freeWeekdays())
    }

    @Test
    fun `the Health model lists the entries and the stored free days and its lines pass the lint`() {
        val f = ScienceFixture()
        f.history(15)
        f.engine.addReference("Polar H10", "chest_strap", Metrics.RHR, f.today.minusDays(1), "night", 54.0)
        f.engine.addReference("Polar H10", "chest_strap", Metrics.RHR, f.today.minusDays(2), "night", 53.5)
        f.engine.setFreeWeekdays(setOf(7))
        f.recompute()
        val view = HealthModel.build(f.engine, f.device, f.today)
        val lines = view.calibration.entries
        assertEquals(2, lines.size)
        assertTrue(lines.all { it.device == "Polar H10" })
        assertTrue(lines.any { it.text.contains("Resting heart rate 53.50") && it.text.contains("(night, typed)") }, lines.toString())
        assertEquals(setOf(7), view.calibration.freeWeekdays)
        for (t in view.allText()) assertTrue(dev.ringlab.core.science.ClaimsLint.check(t).isEmpty(), t)
    }
}
