package dev.ringlab.core.science

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Excluded nights and illness / vaccination carry-over. */
class ExclusionsTest {
    private val d = 20_425L   // 2025-12-03
    private val shown = Baseline(BaselineState.PROVISIONAL, 20, 52.0, 2.0, false, 2.0)
    private val noBaseline: (EpochDay, Set<EpochDay>) -> Baseline? = { _, _ -> null }

    private fun ex(tags: Map<EpochDay, Map<String, Double?>>, rhr: Map<EpochDay, Double> = emptyMap(),
        b: (EpochDay, Set<EpochDay>) -> Baseline? = { _, _ -> shown }) = Exclusions.days(tags, rhr, b)

    @Test
    fun aTagExcludesItsOwnNight() {
        for (tag in TagNames.EXCLUDE_FROM_BASELINE - TagNames.CARRY_OVER) {
            assertEquals(mapOf(d to "tagged $tag"), ex(mapOf(d to mapOf(tag to null))), tag)
        }
        for (tag in TagNames.ALL - TagNames.EXCLUDE_FROM_BASELINE) {
            assertEquals(emptyMap(), ex(mapOf(d to mapOf(tag to 1.0))), tag)
        }
        assertEquals(mapOf(d to "tagged alcohol, travel"), ex(mapOf(d to mapOf(TagNames.TRAVEL to null, TagNames.ALCOHOL to 3.0))))
    }

    @Test
    fun vaccinationExcludesFourNightsOrSixForDoseTwo() {
        val one = ex(mapOf(d to mapOf(TagNames.VACCINATION to 1.0)))
        assertEquals(setOf(d, d + 1, d + 2, d + 3), one.keys)
        assertEquals("tagged vaccination", one[d])
        assertEquals("after vaccination tag of 2025-12-03", one[d + 1])
        assertEquals(setOf(d, d + 1, d + 2, d + 3), ex(mapOf(d to mapOf(TagNames.VACCINATION to null))).keys)
        assertEquals((0L..5L).map { d + it }.toSet(), ex(mapOf(d to mapOf(TagNames.VACCINATION to 2.0))).keys)
    }

    @Test
    fun illnessCarriesUntilTwoSettledNights() {
        val rhr = mapOf(d + 1 to 60.0, d + 2 to 53.0, d + 3 to 58.0, d + 4 to 52.0, d + 5 to 51.0, d + 6 to 52.0)
        val out = ex(mapOf(d to mapOf(TagNames.ILLNESS to null)), rhr)
        assertEquals(setOf(d, d + 1, d + 2, d + 3), out.keys)
        assertEquals("after illness tag of 2025-12-03", out[d + 2])
    }

    @Test
    fun illnessStopsAfterSevenNights() {
        val rhr = (1L..12L).associate { d + it to 60.0 }
        assertEquals((0L..7L).map { d + it }.toSet(), ex(mapOf(d to mapOf(TagNames.ILLNESS to null)), rhr).keys)
    }

    @Test
    fun illnessWithoutBaselineExcludesThreeNights() {
        val rhr = (1L..12L).associate { d + it to 52.0 }
        assertEquals(setOf(d, d + 1, d + 2, d + 3), ex(mapOf(d to mapOf(TagNames.ILLNESS to null)), rhr, noBaseline).keys)
        val none = Baseline(BaselineState.NONE, 5, null, null, false, null)
        assertEquals(setOf(d, d + 1, d + 2, d + 3), ex(mapOf(d to mapOf(TagNames.ILLNESS to null)), rhr) { _, _ -> none }.keys)
    }

    @Test
    fun missingNightIsNotSettled() {
        val rhr = mapOf(d + 1 to 52.0, d + 3 to 52.0, d + 4 to 52.0)
        assertEquals(setOf(d, d + 1, d + 2), ex(mapOf(d to mapOf(TagNames.ILLNESS to null)), rhr).keys)
    }

    @Test
    fun laterIllnessTagTakesOver() {
        val rhr = (1L..20L).associate { d + it to 60.0 }
        val out = ex(mapOf(d to mapOf(TagNames.ILLNESS to null), d + 3 to mapOf(TagNames.ILLNESS to null)), rhr)
        assertEquals((0L..10L).map { d + it }.toSet(), out.keys)
        assertEquals("tagged illness", out[d + 3])
        assertEquals("after illness tag of 2025-12-06", out[d + 8])
    }

    @Test
    fun baselineAtSeesTheExclusionsSoFar() {
        var seen: Set<EpochDay>? = null
        ex(mapOf(d - 5 to mapOf(TagNames.ALCOHOL to 1.0), d to mapOf(TagNames.ILLNESS to null))) { day, so ->
            if (day == d) seen = so
            shown
        }
        assertTrue(seen!!.contains(d - 5))
    }

    @Test
    fun carryOverReasons() {
        assertTrue(Exclusions.isCarryOver("tagged illness"))
        assertTrue(Exclusions.isCarryOver("tagged illness, alcohol"))
        assertTrue(Exclusions.isCarryOver("after vaccination tag of 2025-12-03"))
        assertFalse(Exclusions.isCarryOver("tagged alcohol"))
        assertFalse(Exclusions.isCarryOver(null))
    }
}
