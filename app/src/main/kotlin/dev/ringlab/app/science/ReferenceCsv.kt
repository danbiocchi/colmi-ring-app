package dev.ringlab.app.science

import dev.ringlab.core.science.Metrics
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlin.math.ln

/**
 * Reference values from another device, pasted as CSV.
 *
 * Header required: `date,metric,value,device,kind[,context]` (columns found by name, any order). `metric` is one of
 * [METRICS] (`rmssd_ms` is stored as `ln_rmssd` with ln); `kind` one of [KINDS]; `context` one of [CONTEXTS], default
 * `night`. Onset and wake may be given as clock times `HH:MM`: minutes from midnight of the wake date, and times from
 * 12:00 to 23:59 are the evening before (negative minutes). Bad lines are rejected with their line number and reason;
 * good lines are kept. Pure: no store, no clock.
 */
object ReferenceCsv {
    val METRICS: Set<String> = setOf(Metrics.RHR, Metrics.STEPS, Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.SLEEP_TIB,
        Metrics.TEMP, Metrics.LN_RMSSD, "rmssd_ms")
    val KINDS: Set<String> = setOf("chest_strap", "logger", "counted", "garmin", "ring", "other")
    val CONTEXTS: Set<String> = setOf("night", "morning", "day")
    val CLOCK_METRICS: Set<String> = setOf(Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE)
    private val REQUIRED = listOf("date", "metric", "value", "device", "kind")

    /**
     * Plausible range of each metric as given (before `rmssd_ms` becomes ln): one table for the CSV import, the engine's
     * addReference and the typed form. Clock metrics are minutes from midnight of the wake date
     * (-720 = 12:00 the evening before, 840 = 14:00).
     */
    val RANGES: Map<String, ClosedFloatingPointRange<Double>> = mapOf(
        Metrics.RHR to 25.0..150.0,
        Metrics.STEPS to 0.0..100_000.0,
        Metrics.SLEEP_ONSET to -720.0..840.0,
        Metrics.SLEEP_WAKE to -720.0..840.0,
        Metrics.SLEEP_TIB to 60.0..960.0,
        Metrics.LN_RMSSD to 0.0..ln(300.0),
        "rmssd_ms" to 1.0..300.0,
        Metrics.TEMP to 20.0..45.0,
    )

    private fun num(x: Double): String = if (x == Math.rint(x)) x.toLong().toString() else String.format(java.util.Locale.ROOT, "%.2f", x)

    /** A value for [convert] from a number: whole numbers without a decimal point (clock minutes are whole). */
    fun text(value: Double): String = if (value == Math.rint(value) && kotlin.math.abs(value) < 1e15) value.toLong().toString() else value.toString()

    /** One accepted line, already converted (metric renamed, value converted). */
    data class Entry(val line: Int, val day: LocalDate, val metric: String, val value: Double, val device: String, val kind: String,
        val context: String, val unit: String?)

    data class Result(val entries: List<Entry>, val rejected: List<String>)

    fun unitOf(metric: String): String? = when (metric) {
        Metrics.RHR -> "bpm"
        Metrics.STEPS -> "steps"
        Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.SLEEP_TIB -> "min"
        Metrics.TEMP -> "C"
        Metrics.LN_RMSSD -> "ln ms"
        else -> null
    }

    /**
     * Converts one value of [metric] (as given) to the stored metric and value. Returns null with a reason when the
     * value is not acceptable. Shared with typed entries.
     */
    fun convert(metric: String, raw: String): Pair<Pair<String, Double>?, String?> {
        val m = metric.trim()
        if (m !in METRICS) return null to "unknown metric '$m'"
        val text = raw.trim()
        if (m in CLOCK_METRICS && ':' in text) {
            val minutes = (if (m == Metrics.SLEEP_WAKE) wakeMinutes(text) else clockMinutes(text))
                ?: return null to if (m == Metrics.SLEEP_WAKE && clockMinutes(text) != null) "wake time '$text' is after 14:00 (wake times are on the wake date)"
                else "bad clock time '$text' (use HH:MM)"
            return (m to minutes) to null
        }
        // 23.30 for a bedtime is a clock time typed with a dot, not 23.3 minutes.
        if (m in CLOCK_METRICS && ('.' in text || ',' in text)) {
            return null to "clock time '$text' given as a decimal: use HH:MM (for example 23:30) or whole minutes"
        }
        val v = text.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null to "value '$text' is not a number"
        if (m == "rmssd_ms" && v <= 0.0) return null to "rmssd_ms must be above 0"
        RANGES[m]?.let { r ->
            if (v < r.start || v > r.endInclusive) return null to "value '$text' out of range for $m (${num(r.start)} to ${num(r.endInclusive)})"
        }
        if (m == "rmssd_ms") return (Metrics.LN_RMSSD to ln(v)) to null
        return (m to v) to null
    }

    /** A wake time "HH:MM" as minutes from midnight of the wake date: always that date, up to the 14:00 search limit; later is refused. */
    fun wakeMinutes(text: String): Double? {
        val m = clockMinutes(text) ?: return null
        val sameDay = if (m < 0) m + 1440 else m
        return if (sameDay <= 14 * 60) sameDay else null
    }

    /** "HH:MM" to minutes from midnight of the wake date; 12:00-23:59 is the evening before (bedtimes). */
    fun clockMinutes(text: String): Double? {
        val parts = text.trim().split(':')
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val mi = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || mi !in 0..59 || parts[1].length != 2) return null
        val m = h * 60 + mi
        return (if (h >= 12) m - 1440 else m).toDouble()
    }

    fun parse(text: String): Result {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val headerIdx = lines.indexOfFirst { it.isNotBlank() }
        if (headerIdx < 0) return Result(emptyList(), listOf("empty file: header date,metric,value,device,kind[,context] required"))
        val header = split(lines[headerIdx]).map { it.trim().lowercase() }
        val missing = REQUIRED.filter { it !in header }
        if (missing.isNotEmpty()) {
            return Result(emptyList(), listOf("line ${headerIdx + 1}: header must hold date,metric,value,device,kind[,context]; missing ${missing.joinToString(",")}"))
        }
        val col = header.withIndex().associate { it.value to it.index }
        val entries = ArrayList<Entry>()
        val rejected = ArrayList<String>()
        for (i in headerIdx + 1 until lines.size) {
            val line = lines[i]
            if (line.isBlank()) continue
            val no = i + 1
            fun reject(reason: String) { rejected += "line $no: $reason" }
            val cells = split(line)
            fun cell(name: String): String? = col[name]?.let { cells.getOrNull(it) }?.trim()
            val dateText = cell("date")
            val metric = cell("metric")
            val valueText = cell("value")
            val device = cell("device")
            val kind = cell("kind")
            if (dateText.isNullOrEmpty() || metric.isNullOrEmpty() || valueText.isNullOrEmpty() || device.isNullOrEmpty() || kind.isNullOrEmpty()) {
                reject("missing a value (date, metric, value, device and kind are required)"); continue
            }
            val day = try { LocalDate.parse(dateText) } catch (e: DateTimeParseException) { null }
            if (day == null) { reject("bad date '$dateText' (use YYYY-MM-DD)"); continue }
            if (kind !in KINDS) { reject("unknown kind '$kind' (one of ${KINDS.joinToString(", ")})"); continue }
            val context = cell("context")?.takeIf { it.isNotEmpty() } ?: "night"
            if (context !in CONTEXTS) { reject("unknown context '$context' (night, morning or day)"); continue }
            val (converted, why) = convert(metric, valueText)
            if (converted == null) { reject(why ?: "bad value"); continue }
            entries += Entry(no, day, converted.first, converted.second, device, kind, context, unitOf(converted.first))
        }
        return Result(entries, rejected)
    }

    /** Splits one CSV line; double quotes may enclose a cell holding commas ("" is a quote). */
    internal fun split(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out += sb.toString(); sb.clear() }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }
}
