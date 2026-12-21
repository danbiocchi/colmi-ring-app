package dev.ringlab.app.ui

import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.rings.RingTexts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** v0.9: one estimate notation everywhere: "~" before an estimated value, "±" for how far off it may be. */
class EstimateTest {

    @Test
    fun approxMarksOnlyANumber() {
        assertEquals("~54", Estimate.approx("54"))
        assertEquals("~6,200", Estimate.approx("6,200"))
        assertEquals("~23:06", Estimate.approx("23:06"))
        assertEquals("~+8 bpm vs your usual", Estimate.approx("+8 bpm vs your usual"))
        assertEquals("~−3", Estimate.approx("−3"))
        // already marked, words, a lower bound, no value: unchanged
        assertEquals("~54", Estimate.approx("~54"))
        assertEquals("so far ~62", Estimate.approx("so far ~62"))
        assertEquals("≥ 6,200", Estimate.approx("≥ 6,200"))
        assertEquals("–", Estimate.approx("–"))
        assertEquals("", Estimate.approx(""))
        assertEquals("No value yet", Estimate.approx("No value yet"))
    }

    @Test
    fun markFollowsTheTrustMark() {
        assertEquals("~54", Estimate.mark("54", TrustMarkKind.HALF))
        assertEquals("~54", Estimate.mark("54", TrustMarkKind.HOLLOW))
        // solid (validated) and greyed (struck through instead) values get no "~"; neither does NONE
        assertEquals("54", Estimate.mark("54", TrustMarkKind.SOLID))
        assertEquals("54", Estimate.mark("54", TrustMarkKind.DASHED))
        assertEquals("54", Estimate.mark("54", TrustMarkKind.NONE))
    }

    @Test
    fun spreadEdgesAndRange() {
        assertEquals("±30 min", Estimate.spread(30))
        assertEquals("±2 bpm", Estimate.spread(2, "bpm"))
        assertNull(Estimate.spread(null))
        assertEquals("±30 min", Estimate.edges(30, 30))
        // one edge only names its edge
        assertEquals("wake ±45 min", said(Estimate.edges(null, 45)!!))
        assertEquals("bedtime ±20 min", said(Estimate.edges(20, null)!!))
        assertEquals("bedtime ±30 · wake ±73 min", said(Estimate.edges(30, 73)!!))
        assertNull(Estimate.edges(null, null))
        assertEquals("~6 h 45–9 h 32", said(Estimate.range("6 h 45", "9 h 32")))
    }

    @Test
    fun aboutBecomesTilde() {
        assertEquals("resting ~1,650, activity ~300", Estimate.aboutToTilde("resting about 1,650, activity about 300"))
        assertEquals("in bed ~00:55–07:45", Estimate.aboutToTilde("in bed about 00:55–07:45"))
        // "about" before a word stays (plain English, not a value)
        assertEquals("a note about sleep", Estimate.aboutToTilde("a note about sleep"))
    }

    @Test
    fun theLegendExplainsTheNotationOnce() {
        // "±" also names the spread of your usual; one list row (12 words at most)
        assertEquals("~ = estimate from the ring, ± = how far off, or your usual's range", said(Estimate.LEGEND_TEXT))
        val rows = TrustModel.LEGEND.filter { Estimate.LEGEND_TEXT in it.text }
        assertEquals(1, rows.size)
    }

    @Test
    fun rawRowsUseTheNotationAndGreyedRowsLoseTheirTilde() {
        assertEquals("2026-12-15 03:15  ~64.0  (300 s)  B", RingTexts.rawRowFace("2026-12-15 03:15  64.0  (300 s)  ring estimate  B"))
        assertEquals("2026-12-15 03:15  ~64.0  (300 s)  C", RingTexts.rawRowFace("2026-12-15 03:15  64.0  (300 s)  rough estimate  C"))
        assertEquals(
            "2026-12-15 03:20  99.0  (300 s)  may be filled in  X",
            RingTexts.rawRowFace("~ 2026-12-15 03:20  99.0  (300 s)  may be filled in  X"),
        )
        // a row in another shape is shown as it is
        assertEquals("no rows yet", RingTexts.rawRowFace("no rows yet"))
    }

    @Test
    fun trendNotesShowTrendOnlyAsAnIcon() {
        assertEquals(NoteGlyph.TREND_ONLY, NoteGlyphs.of("your usual 55 ±1 · trend only"))
        assertEquals("your usual 55 ±1", NoteGlyphs.face("your usual 55 ±1 · trend only"))
        assertEquals(NoteGlyph.LEARNING, NoteGlyphs.of("no reliable reading yet · learning"))
        // the word "learning" leaves the face (the hourglass says it); the count stays
        assertEquals("no reliable reading yet", NoteGlyphs.face("no reliable reading yet · learning"))
        assertEquals("no reading yet · 0 of 14", NoteGlyphs.face("no reading yet · learning 0 of 14"))
        assertEquals("learning your usual: 6 of 14 nights", NoteGlyphs.face("learning your usual: 6 of 14 nights"))
        // the engine's verdicts as glyphs; "no meaningful change" leaves the face, "above" keeps its words
        assertEquals(NoteGlyph.WITHIN, NoteGlyphs.of("your usual 54 ±2 · 7-night average ~55 · no meaningful change"))
        assertEquals("your usual 54 ±2 · 7-night average ~55", NoteGlyphs.face("your usual 54 ±2 · 7-night average ~55 · no meaningful change"))
        assertEquals(NoteGlyph.NONE, NoteGlyphs.of("no meaningful change"))
        assertEquals(NoteGlyph.ABOVE, NoteGlyphs.of("your usual 54 ±2 · likely above your usual for 2 nights"))
        assertEquals("your usual 54 ±2 · likely above your usual for 2 nights", NoteGlyphs.face("your usual 54 ±2 · likely above your usual for 2 nights"))
        assertEquals(NoteGlyph.BELOW, NoteGlyphs.of("your usual 7 h 54 ±16 min · below your usual"))
        // "possibly a little above" is within normal variation: no glyph, the words stay
        assertEquals(NoteGlyph.NONE, NoteGlyphs.of("your usual 54 ±2 · possibly a little above your usual (within normal night-to-night variation)"))
        assertEquals("trend only", NoteGlyphs.words(NoteGlyph.TREND_ONLY))
        assertEquals(NoteGlyph.NONE, NoteGlyphs.of("26 nights"))
        assertEquals(NoteGlyph.NONE, NoteGlyphs.of(null))
        assertNull(NoteGlyphs.face("trend only"))
    }
}
