package dev.ringlab.app.ui

import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The card-face word limits hold on the rendered text of every harness state
 * (the newest of handoff/v10, v09, v08 text/after that is there; written by the screenshot harness). The harness runs the same check in its after phase,
 * so a new dump that breaks a limit fails there first; this test keeps the stored dumps honest in the normal suite.
 */
class CardFaceDumpsTest {
    private val after = listOf("handoff/v10/text/after", "handoff/v09/text/after", "handoff/v08/text/after")
        .map { SourceTree.file(it) }.firstOrNull { it.isDirectory && (it.listFiles()?.isNotEmpty() == true) }

    @Test
    fun everyAfterDumpKeepsTheCardFaceLimits() {
        assumeTrue(after != null, "no handoff/v08..v10 text/after dumps in this checkout (the hand-off folder is not part of every checkout): skipped")
        val dir = after!!
        assertTrue((dir.listFiles { f -> f.name.endsWith(".txt") }?.size ?: 0) > 90, "the after dumps are there")
        assertEquals(emptyList(), CardFaceRules.check(dir))
    }

    @Test
    fun theRuleSeesOverlinesSentencesAndRows() {
        assertEquals(listOf("overline 5: POSSIBLE REASONS, YOUR TAGS FIRST"), CardFaceRules.problems("POSSIBLE REASONS, YOUR TAGS FIRST"))
        assertTrue(CardFaceRules.problems("POSSIBLE REASONS").isEmpty())
        val wake = "±85 min; ring's record, not checked · still until 08:00; ring's record ends 06:35 (uncertain)"
        assertEquals(listOf("row 14: $wake"), CardFaceRules.problems(wake))
        val long = "Not ranked: the ring cannot tell which of these it was, or whether it was something else."
        assertEquals(listOf("sentence 17: $long"), CardFaceRules.problems(long))
        assertTrue(CardFaceRules.problems("So far 2 of your nights were yellow or red. Of these, 2 have a tag.").isEmpty())
        // typed-mark lines from the frozen controller and raw rows are not card faces
        assertTrue(CardFaceRules.problems("Recent workouts: type 7 2026-12-13 18:05, 31 min, avg 104 bpm ○ rough estimate").isEmpty())
        assertTrue(CardFaceRules.problems("A TAP ON THE RING DOES").isEmpty())
    }
}
