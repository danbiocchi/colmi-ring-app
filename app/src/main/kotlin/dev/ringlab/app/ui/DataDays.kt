package dev.ringlab.app.ui

import java.time.LocalDate

/**
 * The Data tab's day list as one card per day. The text is the one string the frozen controller joins
 * from [ScienceSummary.format]; it is only cut into blocks here, never changed: every input line lands in exactly one
 * block. Pure.
 */
object DataDays {
    /** One day: its title ("Mon 14 Dec", "Mon 14 Dec · so far"), the line it came from, and its rows (unchanged). */
    data class Day(val title: String, val head: String, val rows: List<String>)

    private val ISO = Regex("""^(\d{4}-\d{2}-\d{2})(.*)$""")

    /**
     * Cuts [text] at the lines that do not start with a space. Lines before the first such line (none in practice)
     * form a block with an empty title. Blank lines are kept in the block they fall in.
     */
    fun split(text: String, today: LocalDate = LocalDate.now()): List<Day> {
        if (text.isEmpty()) return emptyList()
        val out = mutableListOf<Day>()
        var head: String? = null
        var rows = mutableListOf<String>()
        fun flush() {
            if (head != null || rows.isNotEmpty()) out += Day(title(head.orEmpty(), today), head.orEmpty(), rows)
        }
        for (line in text.split("\n")) {
            if (line.isNotEmpty() && !line.startsWith(" ")) {
                flush()
                head = line
                rows = mutableListOf()
            } else {
                rows += line
            }
        }
        flush()
        return out
    }

    /** "2026-12-14 (so far)" -> "Mon 14 Dec · so far"; a line that is not an ISO date stays as it is. */
    fun title(head: String, today: LocalDate = LocalDate.now()): String {
        val m = ISO.matchEntire(head.trim()) ?: return head.trim()
        val day = try {
            LocalDate.parse(m.groupValues[1])
        } catch (e: Exception) {
            return head.trim()
        }
        val rest = m.groupValues[2].trim().removePrefix("(").removeSuffix(")").trim()
        return Formats.dayLabel(day, today) + if (rest.isEmpty()) "" else " · $rest"
    }

    /** A line that only names a gap ("no readings 02:00–07:00", "no readings all day"). */
    fun gapLine(row: String): Boolean = row.trim().startsWith("no readings ") && ": " !in row

    /** A row that counts greyed readings ("…, 8 greyed)") or is a greyed raw row ("~ …"). */
    fun greyedLine(row: String): Boolean = row.trim().startsWith("~") || Regex("""\b[1-9]\d* greyed\b""").containsMatchIn(row)

    /**
     * The rows of one day card with its gap lines first (right under the day's title, where they belong to
     * the whole day); every other row keeps its order. No line is dropped or changed.
     */
    fun ordered(rows: List<String>): List<String> {
        val kept = rows.filter { it.isNotBlank() }
        return kept.filter { gapLine(it) } + kept.filterNot { gapLine(it) }
    }

    /** A run of days whose rows are the same, word for word: shown once under one title. */
    data class Group(val title: String, val rows: List<String>, val days: Int)

    /**
     * Neighbouring days with the very same rows (in practice: days with nothing stored) are one card,
     * titled "Sun 13 Dec – Tue 8 Dec · each day". Every line of every day is still shown: the rows are the same text
     * for each day of the run. A day with rows of its own keeps its own card.
     */
    fun group(days: List<Day>): List<Group> {
        val out = mutableListOf<Group>()
        var i = 0
        while (i < days.size) {
            val rows = ordered(days[i].rows)
            var j = i + 1
            while (j < days.size && ordered(days[j].rows) == rows && rows.isNotEmpty()) j++
            val n = j - i
            val title = if (n == 1) days[i].title else "${days[i].title} – ${days[j - 1].title} · each day"
            out += Group(title, rows, n)
            i = j
        }
        return out
    }

    private val MINUTES = Regex(""" ?\(minutes: [^)]*\)""")

    /**
     * Removes only the "(minutes: awake …, deep …, light …, rem …)" group of a vendor sleep line: the vendor's
     * stage split is random on this ring. Every other part of the line stays.
     */
    fun stripVendorMinutes(line: String): String = MINUTES.replace(line, "")
}
