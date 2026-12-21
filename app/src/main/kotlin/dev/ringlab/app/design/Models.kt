package dev.ringlab.app.design

import java.time.LocalDate

/** Plain values the drawn components take (no Compose type, so pure screen models can build them). */

/** The two notes that may use colour, each with a border as well. */
enum class NoteKind { WARN, ALERT }

/**
 * One cell of the calendar of nights. PLAIN = within your usual; YELLOW and RED carry their number in [CalendarCell.sub];
 * ANNOTATED = tagged illness or vaccination (outlined, never coloured); NO_DATA = a quiet tint and a crossed ring (v0.10); LEARNING = a dot (learning,
 * or the night does not count); FUTURE = a day still to come (blank).
 */
enum class CalendarCellKind { PLAIN, YELLOW, RED, ANNOTATED, NO_DATA, LEARNING, FUTURE }

data class CalendarCell(
    val day: LocalDate,
    /** Day of the month, or "1 Dec" on the first of a month. */
    val label: String,
    /** The number or short tag under the day ("+3", "vax"); empty for none. */
    val sub: String,
    val kind: CalendarCellKind,
)

/** One line of the calendar legend: a sample cell and its words. */
data class CalendarLegendItem(val kind: CalendarCellKind, val sample: String, val text: String)

/** A node of the gesture chain ring -> phone -> action. OK = filled; WAITING = outlined; BROKEN = dashed. */
enum class ChainNodeState { OK, WAITING, BROKEN }

/** A link of the chain: SOLID = passes; DOTTED = paused; DASHED = broken. */
enum class ChainLinkState { SOLID, DOTTED, DASHED }

data class ChainNode(val label: String, val sub: String, val state: ChainNodeState)

/** One night of a trend chart: its column and value. [hollow] = kept out of the usual by a tag. */
data class TrendPoint(val index: Int, val value: Double, val hollow: Boolean = false)

/** One row of an event table. [quiet] = drawn in the secondary colour (an ignored tap). */
data class EventRow(val time: String, val text: String, val quiet: Boolean = false)

/** A stretch on the night axis, local "HH:mm" to "HH:mm". */
data class TimeStretch(val start: String, val end: String)
