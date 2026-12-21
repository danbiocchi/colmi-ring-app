package dev.ringlab.app.ui

import dev.ringlab.app.ui.Said.said
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Provenance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Grade and provenance -> mark and badge words. Every sentence goes through the claims lint. */
class TrustModelTest {
    private val grades: List<Grade?> = Grade.entries + null
    private val provenances: List<Provenance?> = Provenance.entries + null

    @Test
    fun theMarkOfEveryGradeAndProvenance() {
        val expected = mutableMapOf<Pair<Grade?, Provenance?>, TrustMarkKind>()
        for (g in grades) {
            expected[g to null] = TrustMarkKind.NONE
            expected[g to Provenance.NO_DATA] = TrustMarkKind.NONE
            expected[g to Provenance.LIKELY_SUBSTITUTED] = TrustMarkKind.DASHED
            expected[g to Provenance.VENDOR_SYNTHETIC] = TrustMarkKind.DASHED
            // v0.11: firmware 1.0 values that are not validated (HRV, stress, SpO2) are kept out like made-up ones
            expected[g to Provenance.RING_NOT_VALIDATED] = TrustMarkKind.DASHED
            expected[g to Provenance.EXTERNAL_IMPORT] = TrustMarkKind.NONE
            expected[g to Provenance.USER_ENTERED] = TrustMarkKind.NONE
        }
        expected[Grade.A to Provenance.APP_COMPUTED] = TrustMarkKind.SOLID
        expected[Grade.B to Provenance.APP_COMPUTED] = TrustMarkKind.HALF
        expected[Grade.C to Provenance.APP_COMPUTED] = TrustMarkKind.HOLLOW
        expected[Grade.X to Provenance.APP_COMPUTED] = TrustMarkKind.DASHED
        expected[null to Provenance.APP_COMPUTED] = TrustMarkKind.HOLLOW
        expected[Grade.A to Provenance.RING_REPORTED] = TrustMarkKind.HALF
        expected[Grade.B to Provenance.RING_REPORTED] = TrustMarkKind.HALF
        expected[Grade.C to Provenance.RING_REPORTED] = TrustMarkKind.HOLLOW
        expected[Grade.X to Provenance.RING_REPORTED] = TrustMarkKind.DASHED
        expected[null to Provenance.RING_REPORTED] = TrustMarkKind.HOLLOW
        assertEquals(grades.size * provenances.size, expected.size, "the table covers every combination")
        for (g in grades) for (p in provenances) {
            assertEquals(expected.getValue(g to p), TrustModel.markOf(g, p), "grade $g, provenance $p")
        }
    }

    @Test
    fun solidOnlyForAppComputedGradeA() {
        for (g in grades) for (p in provenances) {
            val solid = TrustModel.markOf(g, p) == TrustMarkKind.SOLID
            assertEquals(g == Grade.A && p == Provenance.APP_COMPUTED, solid, "grade $g, provenance $p")
        }
    }

    @Test
    fun aValueThatMayBeFilledInIsAlwaysDashedAndGreyed() {
        for (g in grades) {
            for (p in listOf(Provenance.LIKELY_SUBSTITUTED, Provenance.VENDOR_SYNTHETIC)) {
                assertEquals(TrustMarkKind.DASHED, TrustModel.markOf(g, p))
                assertTrue(TrustModel.greyed(g, p))
            }
        }
        for (p in provenances) assertEquals(p != null && p != Provenance.NO_DATA && p != Provenance.EXTERNAL_IMPORT && p != Provenance.USER_ENTERED, TrustModel.greyed(Grade.X, p), "$p")
        assertFalse(TrustModel.greyed(Grade.B, Provenance.RING_REPORTED))
        assertFalse(TrustModel.greyed(Grade.C, Provenance.RING_REPORTED))
        assertFalse(TrustModel.greyed(null, null))
    }

    @Test
    fun theBadgeWordsOfThePlan() {
        assertEquals("computed by the app", said(TrustModel.badgeText(Grade.A, Provenance.APP_COMPUTED)))
        assertEquals("ring estimate", said(TrustModel.badgeText(Grade.B, Provenance.RING_REPORTED)))
        assertEquals("rough estimate", said(TrustModel.badgeText(Grade.C, Provenance.RING_REPORTED)))
        assertEquals("may be filled in by the ring's software", said(TrustModel.badgeText(Grade.X, Provenance.RING_REPORTED)))
        assertEquals("may be filled in by the ring's software", said(TrustModel.badgeText(Grade.X, Provenance.LIKELY_SUBSTITUTED)))
        assertEquals("made up by the ring's software", said(TrustModel.badgeText(Grade.X, Provenance.VENDOR_SYNTHETIC)))
        assertEquals("no data", said(TrustModel.badgeText(null, null)))
        assertEquals("no data", said(TrustModel.badgeText(Grade.B, Provenance.NO_DATA)))
        // a ring estimate stored with grade A is still called a ring estimate
        assertEquals("ring estimate", said(TrustModel.badgeText(Grade.A, Provenance.RING_REPORTED)))
        assertEquals("rough estimate", said(TrustModel.badgeText(null, Provenance.RING_REPORTED)))
    }

    @Test
    fun everyBadgePassesTheClaimsLintAndAgreesWithItsMark() {
        for (g in grades) for (p in provenances) {
            val text = said(TrustModel.badgeText(g, p))
            assertTrue(text.isNotBlank())
            when (TrustModel.markOf(g, p)) {
                TrustMarkKind.SOLID -> assertEquals("computed by the app", text)
                TrustMarkKind.HALF -> assertTrue(text.endsWith("ring estimate") || text == "computed by the app", text)
                TrustMarkKind.HOLLOW -> assertEquals("rough estimate", text)
                TrustMarkKind.DASHED -> assertTrue(
                    text.startsWith(TrustModel.GREYED_WORDS) || text.startsWith(TrustModel.VENDOR_WORDS) ||
                        (p == Provenance.RING_NOT_VALIDATED && text == TrustModel.NOT_VALIDATED_WORDS), text,
                )
                TrustMarkKind.NONE -> assertTrue(text in setOf("no data", "from another device", "entered by you"), text)
            }
            // "computed by the app" is never said of a ring estimate or a greyed value
            if (p != Provenance.APP_COMPUTED || g == Grade.X || g == Grade.C || g == null) assertFalse("computed by the app" in text, "$g $p: $text")
        }
    }

    @Test
    fun theBadgeWordsMatchTheWordsScienceTextUses() {
        assertEquals(ScienceText.provenanceWord(Provenance.LIKELY_SUBSTITUTED), TrustModel.GREYED_WORDS)
        assertEquals(ScienceText.provenanceWord(Provenance.VENDOR_SYNTHETIC), TrustModel.VENDOR_WORDS)
        assertEquals(ScienceText.provenanceWord(Provenance.NO_DATA), TrustModel.NO_DATA_WORDS)
        assertEquals(ScienceText.provenanceWord(Provenance.APP_COMPUTED), TrustModel.markWords(TrustMarkKind.SOLID))
        assertEquals(ScienceText.provenanceWord(Provenance.RING_REPORTED), TrustModel.markWords(TrustMarkKind.HALF))
        assertEquals(ScienceText.gradeWords(Grade.B), TrustModel.markWords(TrustMarkKind.HALF))
        assertTrue(ScienceText.gradeWords(Grade.C).endsWith(TrustModel.markWords(TrustMarkKind.HOLLOW)))
        assertTrue(ScienceText.gradeWords(Grade.X).endsWith(TrustModel.markWords(TrustMarkKind.DASHED)))
    }

    @Test
    fun markWordsPassTheLint() {
        for (m in TrustMarkKind.entries) assertTrue(said(TrustModel.markWords(m)).isNotBlank())
    }

    @Test
    fun theLegendHasTheFiveRowsOfThePlanAndPassesTheLint() {
        val rows = TrustModel.LEGEND
        // v0.9: the "~ and ±" notation first, explained once; greyed is "struck through"; v0.10: no data is the
        // crossed-ring pattern
        assertEquals(
            listOf("~ and ±", "Solid", "Half", "Hollow ○", "Dashed, struck through", "Crossed rings", "Letters", "Not validated on this ring"),
            rows.map { it.title },
        )
        assertEquals(
            listOf(null, TrustMarkKind.SOLID, TrustMarkKind.HALF, TrustMarkKind.HOLLOW, TrustMarkKind.DASHED, null, null, null),
            rows.map { it.mark },
        )
        assertEquals(Estimate.LEGEND_TEXT, rows[0].text)
        assertEquals("~ = estimate from the ring, ± = how far off, or your usual's range", rows[0].text)
        // the first run has no usual yet: the short key (its word ceiling)
        assertEquals(Estimate.LEGEND_TEXT_FIRST_RUN, TrustModel.FIRST_RUN_LEGEND[0].text)
        assertEquals("ABCX", rows[6].sample)
        for (r in rows) {
            said(r.title)
            said(r.text)
        }
        // Nothing on this ring is computed from a raw signal yet, and the legend says so
        assertTrue("none yet on this ring" in rows[1].text)
        assertTrue(rows[2].text.startsWith("ring estimate"))
        assertTrue(rows[3].text.startsWith("rough estimate"))
        assertTrue(rows[4].text.startsWith("may be filled in by the ring's software"))
        assertEquals("no ring data here", rows[5].text)
    }

    @Test
    fun progressWords() {
        assertEquals("9 of 14 nights", said(TrustModel.progressWords(9, 14)))
        assertEquals("0 of 30 nights", said(TrustModel.progressWords(0, 30)))
        assertEquals("14 of 14 nights", said(TrustModel.progressWords(31, 14)))
        assertEquals("0 of 14 nights", said(TrustModel.progressWords(-2, 14)))
        assertEquals("2 of 3 walks", said(TrustModel.progressWords(2, 3, "walks")))
    }
}
