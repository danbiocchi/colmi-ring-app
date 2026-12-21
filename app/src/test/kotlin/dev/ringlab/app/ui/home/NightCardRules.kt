package dev.ringlab.app.ui.home

import dev.ringlab.app.science.NightReport
import dev.ringlab.app.ui.NightShown
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.nights.DayDetailView

/**
 * v0.14.1: the night rules a night view keeps, checked on the built models (synthetic tests and the real-copy harness):
 *  1. the asleep range's high end is never longer than the time in bed the same view shows;
 *  2. a listed gap lies inside the shown window (or on the axis for a night without one), and the bar's gaps on the axis;
 *  3. each gap stretch is named once per view (no two named stretches overlap or touch: a gap across an edge is one
 *     line, not a clipped part and an edge note), and the asleep sentence names none.
 * Returns the broken rules in words; empty when all hold.
 */
object NightCardRules {
    private val DURATION = Regex("""(\d+) h (\d\d)""")
    private val STRETCH = Regex("""(\d\d:\d\d)–(\d\d:\d\d)""")
    /** The gap tail of an asleep sentence: "; no data 02:10–03:40". */
    private val NO_DATA_AT = Regex("""no data \d\d:\d\d""")

    private fun minutes(m: MatchResult): Int = m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()

    /** The high end of "asleep ~3 h 15–5 h 00 …" (the second duration), or null. */
    fun asleepHigh(text: String?): Int? = text?.let { DURATION.findAll(it).drop(1).firstOrNull()?.let(::minutes) }

    private fun stretches(lines: List<String>): List<Pair<Int, Int>> = lines.flatMap { l ->
        STRETCH.findAll(l).mapNotNull { m ->
            val s = NightShown.nightMin(m.groupValues[1]) ?: return@mapNotNull null
            val e = NightShown.nightMin(m.groupValues[2]) ?: return@mapNotNull null
            if (e > s) s to e else null
        }.toList()
    }

    private fun isEdgeNote(line: String) = NightShown.isEdgeLine(line)

    /** Two named stretches that overlap or touch are one gap said twice. */
    private fun namedTwice(named: List<Pair<Int, Int>>): Boolean =
        named.indices.any { i -> (i + 1 until named.size).any { j -> named[i].first <= named[j].second && named[j].first <= named[i].second } }

    fun check(n: NightReport, card: LastNight?, detail: DayDetailView?): List<String> {
        val out = mutableListOf<String>()
        val (from, to) = NightShown.shownRange(n)
        val tib = n.window?.value?.toInt()

        if (card is LastNight.Window) {
            val inBed = DURATION.find(card.inBed)?.let(::minutes)
            val high = asleepHigh(card.asleepLine)
            if (high != null && inBed != null && high > inBed) out += "Home: asleep up to $high min > $inBed min in bed"
            if (card.asleepLine?.let { NO_DATA_AT.containsMatchIn(it) } == true) out += "Home: the asleep line names gaps again"
            for ((s, e) in stretches(card.gapLines.filterNot(::isEdgeNote))) {
                if (s < from || e > to) out += "Home: gap ${ScienceText.clock(s.toLong())}–${ScienceText.clock(e.toLong())} outside the window"
            }
            for (g in card.gaps) {
                val s = NightShown.nightMin(g.start)!!
                val e = NightShown.nightMin(g.end)!!
                if (e <= s) out += "Home: bar gap ${g.start}–${g.end} runs backwards"
                if (s < maxOf(from, NightShown.AXIS_FROM_MIN) || e > minOf(to, NightShown.AXIS_TO_MIN)) out += "Home: bar gap ${g.start}–${g.end} outside window or axis"
            }
            val face = stretches(card.gapLines + listOfNotNull(card.asleepLine, card.stillOnly))
            if (namedTwice(face)) out += "Home: a gap is named twice on the face: ${card.face()}"
        }
        if (card is LastNight.Empty) {
            for ((s, e) in stretches(card.gapLines)) {
                if (s < NightShown.AXIS_FROM_MIN || e > NightShown.AXIS_TO_MIN) out += "Home: gap night line off the axis"
            }
        }
        if (detail != null) {
            val asleepRow = detail.rows.firstOrNull { it.name == ScienceText.label(dev.ringlab.core.science.Metrics.SLEEP_ASLEEP) }
            val high = asleepRow?.value?.let { v -> DURATION.findAll(v).drop(1).firstOrNull()?.let(::minutes) }
            if (high != null && tib != null && high > tib) out += "Day detail: asleep up to $high min > $tib min in bed"
            if (asleepRow?.note?.let { NO_DATA_AT.containsMatchIn(it) } == true) out += "Day detail: the asleep row names gaps again"
            val listed = (detail.top.lines + detail.gapLines).distinct().filterNot(::isEdgeNote)
            for ((s, e) in stretches(listed.filter { it.startsWith("no readings") })) {
                if (s < from || e > to) out += "Day detail: gap ${ScienceText.clock(s.toLong())}–${ScienceText.clock(e.toLong())} outside the window"
            }
            val named = stretches((detail.top.lines + detail.gapLines).distinct() + listOfNotNull(asleepRow?.note))
            if (namedTwice(named)) out += "Day detail: a gap is named twice: ${detail.gapLines}"
        }
        return out
    }
}
