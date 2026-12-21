package dev.ringlab.app.sensors

import dev.ringlab.core.LiveHr
import dev.ringlab.core.Protocol
import dev.ringlab.core.RawSample
import kotlin.math.atan2
import kotlin.math.sqrt

/*
 * What the Sensors screen draws, as plain data: rolling windows of the newest
 * samples, the scaling rules, the marks and the tilt readout. No Android and no
 * Compose classes, so all of it is covered by JVM tests.
 *
 * ONE SAMPLE PER SECOND is all the stock firmware sends. Nothing here
 * interpolates or smooths: a point on a graph is a packet the ring sent.
 */

/** One value of a single-line graph. [tMs] = milliseconds since the stream started. */
data class GraphPoint(val tMs: Long, val value: Double)

/**
 * One accelerometer packet in g, from the 16-bit decode (three signed big-endian
 * values at bytes [2..3], [4..5], [6..7]; 8192 counts per g on our R09).
 * The axes are named by position: which physical axis each one is, is not known yet.
 */
data class AccelPoint(val tMs: Long, val g1: Double, val g2: Double, val g3: Double) {
    /** |g|: 1.0 while the ring is at rest, whatever its orientation. */
    val magnitude: Double get() = sqrt(g1 * g1 + g2 * g2 + g3 * g3)
}

/** A numbered marker the user dropped with the Mark button. */
data class Mark(val number: Int, val tMs: Long)

/** The orientation readout. Both angles are in degrees. */
data class Tilt(val axis1Deg: Double, val aroundAxis1Deg: Double)

/** A value as drawn on a fixed axis: [drawn] is inside the axis, [clipped] says the real value was beyond it. */
data class Clipped(val drawn: Double, val clipped: Boolean)

/** The y-axis of an auto-scaled graph. */
data class AxisRange(val low: Double, val high: Double)

object GraphMath {
    const val WINDOW = 120 // samples kept per graph; the newest is drawn at the right edge

    const val ACCEL_AXIS_G = 2.0 // the accelerometer graph is fixed at -2 g .. +2 g
    const val MAGNITUDE_AXIS_G = 3.0 // the |g| strip is fixed at 0 .. 3 g
    const val HR_AXIS_LOW = 40.0
    const val HR_AXIS_HIGH = 180.0

    const val TILT_MIN_G = 0.85 // the tilt is only shown while |g| is within these: the ring is then
    const val TILT_MAX_G = 1.15 // (nearly) at rest and the vector is gravity alone

    const val AUTO_PADDING = 0.1 // of the span, added above and below an auto-scaled window

    /** Keep [value] inside [low]..[high] for drawing and say whether it had to be cut. */
    fun clip(value: Double, low: Double, high: Double): Clipped = when {
        value > high -> Clipped(high, true)
        value < low -> Clipped(low, true)
        else -> Clipped(value, false)
    }

    /**
     * The y-axis for an auto-scaled graph: the smallest and largest value in the
     * window with [AUTO_PADDING] of the span added on both sides. Zero samples are
     * left out (the first PPG packet of a session is 0 and would flatten the rest).
     * A window whose values are all equal gets a span of 1 around that value.
     * Null if the window holds no non-zero value.
     */
    fun autoScale(values: List<Double>): AxisRange? {
        val used = values.filter { it != 0.0 }
        if (used.isEmpty()) return null
        val low = used.min()
        val high = used.max()
        val span = high - low
        if (span <= 0.0) return AxisRange(low - 0.5, high + 0.5)
        return AxisRange(low - span * AUTO_PADDING, high + span * AUTO_PADDING)
    }

    /**
     * Three labelled grid lines of an auto-scaled axis: bottom, middle, top. With a
     * span below 10 the labels get one decimal, so a nearly constant signal does not
     * show two lines with the same (rounded) number.
     */
    fun autoTicks(axis: AxisRange): List<Pair<Double, String>> {
        val decimals = if (axis.high - axis.low < 10.0) 1 else 0
        return listOf(axis.low, (axis.low + axis.high) / 2, axis.high).map { it to Protocol.fixed(it, decimals) }
    }

    /**
     * Where a mark belongs on a graph whose points arrived at [times] (ascending):
     * a fractional index into the window. A mark pressed between two samples sits
     * between them, in proportion to the time; a mark newer than the newest sample
     * sits on the newest sample. Null if the mark is older than the window (it has
     * scrolled off the left edge) or the window is empty.
     */
    fun markPosition(times: List<Long>, markMs: Long): Double? {
        if (times.isEmpty() || markMs < times.first()) return null
        val index = times.indexOfLast { it <= markMs }
        if (index == times.size - 1) return index.toDouble()
        val before = times[index]
        val after = times[index + 1]
        if (after <= before) return index.toDouble()
        return index + (markMs - before).toDouble() / (after - before)
    }

    /**
     * Tilt from one accelerometer reading (in g), or null unless |g| is within
     * [TILT_MIN_G]..[TILT_MAX_G] (while the ring moves, the vector is not gravity
     * and the angles would be meaningless).
     *
     * At rest the accelerometer measures gravity alone, so the direction of the
     * vector is the ring's orientation:
     *
     *     axis1Deg       = atan2(g1, sqrt(g2^2 + g3^2))    -90 .. +90
     *         how far axis 1 points away from the horizontal: 0 with axis 1 level,
     *         +90 with axis 1 reading +1 g, -90 with axis 1 reading -1 g
     *     aroundAxis1Deg = atan2(g2, g3)                   -180 .. +180
     *         the rotation about axis 1: 0 with axis 3 reading +1 g, +90 with
     *         axis 2 reading +1 g, +-180 with axis 3 reading -1 g
     *
     * A rotation about the vertical cannot be seen by an accelerometer (that
     * would need a gyroscope or a compass; the ring has neither).
     */
    fun tilt(g1: Double, g2: Double, g3: Double): Tilt? {
        val magnitude = sqrt(g1 * g1 + g2 * g2 + g3 * g3)
        if (magnitude < TILT_MIN_G || magnitude > TILT_MAX_G) return null
        // atan2(0, 0) is 0: with axis 1 straight up the second angle is undefined and reads 0
        val axis1 = Math.toDegrees(atan2(g1, sqrt(g2 * g2 + g3 * g3)))
        val around = Math.toDegrees(atan2(g2, g3))
        return Tilt(axis1, around)
    }

    /** Counts of the 16-bit decode -> g. */
    fun countsToG(counts: Int): Double = counts.toDouble() / Protocol.ACCEL_16BIT_COUNTS_PER_G

    /** The u16 big-endian at bytes [2..3] of an `a1 05` packet (meaning unknown; it counts up). */
    fun unknownCounter(hex: String): Int? =
        if (hex.length >= 8) hex.substring(4, 8).toIntOrNull(16) else null
}

/** The newest [capacity] items, oldest first. */
class Rolling<T>(private val capacity: Int = GraphMath.WINDOW) {
    private val items = ArrayDeque<T>()

    fun add(item: T) {
        items.addLast(item)
        while (items.size > capacity) items.removeFirst()
    }

    fun clear() = items.clear()

    fun toList(): List<T> = items.toList()

    val size: Int get() = items.size
}

/** Everything the screen draws, frozen at one moment. Lists are oldest first; the newest is drawn at the right. */
data class GraphSnapshot(
    val accel: List<AccelPoint> = emptyList(),
    val ppg: List<GraphPoint> = emptyList(),
    val spo2: List<GraphPoint> = emptyList(),
    /** HR experiment only: one point per 1e packet with a real value. */
    val hr: List<GraphPoint> = emptyList(),
    val marks: List<Mark> = emptyList(),
    /** The newest `a1 05` packet: its hex, and the u16 at [2..3]. */
    val unknownHex: String? = null,
    val unknownCounter: Int? = null,
    /** The newest bpm of the HR experiment; null while the ring has no value. */
    val bpm: Int? = null,
) {
    /** Tilt from the newest accelerometer packet; null while there is none or the ring is moving. */
    val tilt: Tilt? get() = accel.lastOrNull()?.let { GraphMath.tilt(it.g1, it.g2, it.g3) }

    val ppgAxis: AxisRange? get() = GraphMath.autoScale(ppg.map { it.value })
    val spo2Axis: AxisRange? get() = GraphMath.autoScale(spo2.map { it.value })
}

/**
 * The rolling windows behind the Sensors screen. Fed by RawSession with every
 * packet; [snapshot] is what the screen draws. Single-threaded, like its owner.
 */
class SensorGraphs(capacity: Int = GraphMath.WINDOW) {
    private val accel = Rolling<AccelPoint>(capacity)
    private val ppg = Rolling<GraphPoint>(capacity)
    private val spo2 = Rolling<GraphPoint>(capacity)
    private val hr = Rolling<GraphPoint>(capacity)
    private val marks = mutableListOf<Mark>()
    private var unknownHex: String? = null
    private var bpm: Int? = null
    private var newestMs = 0L

    fun clear() {
        accel.clear()
        ppg.clear()
        spo2.clear()
        hr.clear()
        marks.clear()
        unknownHex = null
        bpm = null
        newestMs = 0L
    }

    fun onRaw(sample: RawSample, tMs: Long) {
        newestMs = maxOf(newestMs, tMs)
        when (sample.kind) {
            "accel" -> accel.add(
                AccelPoint(
                    tMs,
                    GraphMath.countsToG(sample.int("x16") ?: 0),
                    GraphMath.countsToG(sample.int("y16") ?: 0),
                    GraphMath.countsToG(sample.int("z16") ?: 0),
                )
            )
            "ppg" -> ppg.add(GraphPoint(tMs, (sample.int("raw") ?: 0).toDouble()))
            "spo2" -> spo2.add(GraphPoint(tMs, (sample.int("raw") ?: 0).toDouble()))
            else -> if (sample.int("sub") == 0x05) unknownHex = sample.hex
        }
    }

    fun onHr(hr: LiveHr, tMs: Long) {
        newestMs = maxOf(newestMs, tMs)
        bpm = if (hr.valid) hr.bpm else null
        if (hr.valid) this.hr.add(GraphPoint(tMs, hr.bpm.toDouble()))
    }

    /** Drop a numbered marker at [tMs] (now). Numbers count up from 1 within a session. */
    fun mark(tMs: Long): Mark {
        val mark = Mark(marks.size + 1, tMs)
        marks.add(mark)
        return mark
    }

    fun snapshot(): GraphSnapshot = GraphSnapshot(
        accel = accel.toList(),
        ppg = ppg.toList(),
        spo2 = spo2.toList(),
        hr = hr.toList(),
        marks = marks.toList(),
        unknownHex = unknownHex,
        unknownCounter = unknownHex?.let { GraphMath.unknownCounter(it) },
        bpm = bpm,
    )
}

/**
 * One line of a raw session, as it is kept for the CSV export and stored in the
 * raw_samples table: an a1 packet ("spo2" / "ppg" / "accel" / "unknown"), a
 * heart-rate packet of the experiment ("hr") or a mark the user dropped ("mark").
 */
data class RawRow(
    /** UTC, ISO-8601 with milliseconds: 2026-12-02T01:11:41.144Z */
    val tUtc: String,
    val elapsedMs: Long,
    val kind: String,
    /** The whole 16-byte packet; "" for a mark. */
    val hex: String,
    /** Decoded values under the names of [RawCsv.FIELDS]; each an Int or a Double. */
    val fields: Map<String, Number>,
) {
    companion object {
        fun of(sample: RawSample, tUtc: String, elapsedMs: Long): RawRow {
            val fields = LinkedHashMap<String, Number>(sample.fields)
            if (sample.kind == "accel") {
                // the decode our hardware uses, in g (8192 counts per g)
                val g1 = GraphMath.countsToG(sample.int("x16") ?: 0)
                val g2 = GraphMath.countsToG(sample.int("y16") ?: 0)
                val g3 = GraphMath.countsToG(sample.int("z16") ?: 0)
                fields["g1"] = g1
                fields["g2"] = g2
                fields["g3"] = g3
                fields["g"] = sqrt(g1 * g1 + g2 * g2 + g3 * g3)
            }
            if (sample.kind == "unknown") GraphMath.unknownCounter(sample.hex)?.let { fields["u16"] = it }
            return RawRow(tUtc, elapsedMs, sample.kind, sample.hex, fields)
        }

        fun ofHr(hr: LiveHr, hex: String, tUtc: String, elapsedMs: Long): RawRow =
            RawRow(tUtc, elapsedMs, "hr", hex, mapOf("bpm" to hr.bpm))

        fun ofMark(mark: Mark, tUtc: String): RawRow = RawRow(tUtc, mark.tMs, "mark", "", mapOf("mark" to mark.number))
    }
}

/** The CSV of one raw session. The first 24 columns are the Python tool's (`ringlab raw --csv`), in its order. */
object RawCsv {
    /** cli.py RAW_CSV_FIELDS ... */
    val PYTHON_FIELDS: List<String> = listOf(
        "raw", "max", "min", "diff", "b5", "b7", "b9",
        "x12", "y12", "z12", "gx12", "gy12", "gz12", "mag12",
        "x16", "y16", "z16", "mag16",
        "sub", "bpm",
    )

    /**
     * ... plus what the app adds: the accelerometer in g from the 16-bit decode
     * (g1, g2, g3 = bytes [2..3], [4..5], [6..7] / 8192; g = |g|), the u16 at
     * [2..3] of an a1 05 packet, and the number of a mark.
     */
    val FIELDS: List<String> = PYTHON_FIELDS + listOf("g1", "g2", "g3", "g", "u16", "mark")

    val COLUMNS: List<String> = listOf("t_utc", "elapsed_s", "kind", "hex") + FIELDS

    /** 1234 ms -> "1.234" */
    private fun seconds(ms: Long): String = "${ms / 1000}.${(ms % 1000).toString().padStart(3, '0')}"

    private fun cell(value: Number?): String = when (value) {
        null -> ""
        is Double -> Protocol.fixed(value, 6) // like the Python tool: floats with six decimals
        is Float -> Protocol.fixed(value.toDouble(), 6)
        else -> value.toString()
    }

    fun line(row: RawRow): String =
        (listOf(row.tUtc, seconds(row.elapsedMs), row.kind, row.hex) + FIELDS.map { cell(row.fields[it]) }).joinToString(",")

    /** Header + one line per row, each ended by CR LF (what Python's csv module writes). */
    fun build(rows: List<RawRow>): String {
        val out = StringBuilder()
        out.append(COLUMNS.joinToString(",")).append("\r\n")
        for (row in rows) out.append(line(row)).append("\r\n")
        return out.toString()
    }
}
