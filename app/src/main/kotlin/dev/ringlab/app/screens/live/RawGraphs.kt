package dev.ringlab.app.screens.live

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.MonoBlock
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.RlDivider
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.sensors.AxisRange
import dev.ringlab.app.sensors.GraphMath
import dev.ringlab.app.sensors.GraphPoint
import dev.ringlab.app.sensors.GraphSnapshot
import dev.ringlab.app.sensors.Mark
import dev.ringlab.core.Protocol

/** One line of a graph: a value per window slot (null = no point there), oldest first. */
private class GraphLine(val color: Color, val values: List<Double?>, val dashed: Boolean = false)

private fun signed(value: Double, decimals: Int): String = Protocol.fixed(value, decimals, plus = true)

/**
 * A line graph on a Compose Canvas (no chart library). The window is always
 * [GraphMath.WINDOW] samples wide with the NEWEST at the right edge, so a
 * short session starts at the right and grows to the left. The y-axis is
 * [low]..[high] with a light grid line and a label at each of [ticks]. A value
 * beyond the axis is drawn on the edge with a dot (it was clipped). [marks]
 * are (fractional index into the window's samples, number). A slot without a
 * sample breaks the line; nothing is bridged.
 */
@Composable
private fun LineGraph(
    lines: List<GraphLine>,
    low: Double,
    high: Double,
    ticks: List<Pair<Double, String>>,
    marks: List<Pair<Double, Int>>,
    height: Dp,
    reference: Double? = null,
) {
    val measurer = rememberTextMeasurer()
    val c = Rl.colors
    val gridColor = c.line
    val markColor = c.ink
    val referenceColor = c.ink
    val labelStyle = RlType.monoAxis.copy(color = c.ink2)
    val markStyle = RlType.monoAxis.copy(color = c.ink, fontWeight = FontWeight.W700)
    Canvas(Modifier.fillMaxWidth().height(height)) {
        // The gutter is as wide as the widest y label, so no label sits inside the plot.
        val widest = ticks.maxOfOrNull { measurer.measure(it.second, labelStyle).size.width.toFloat() } ?: 0f
        val gutter = maxOf(44.dp.toPx(), widest + 8.dp.toPx())
        val top = 12.dp.toPx() // room for the mark numbers
        val bottom = 4.dp.toPx()
        val plotWidth = size.width - gutter - 4.dp.toPx()
        val plotHeight = size.height - top - bottom
        if (plotWidth <= 0f || plotHeight <= 0f || high <= low) return@Canvas
        fun y(value: Double): Float = top + plotHeight * ((high - value) / (high - low)).toFloat()
        val slots = GraphMath.WINDOW - 1

        /** x of sample [index] of a window holding [count] samples: the newest sits at the right edge. */
        fun x(index: Double, count: Int): Float = gutter + plotWidth * ((slots - (count - 1 - index)) / slots).toFloat()

        for ((value, label) in ticks) {
            val at = y(value)
            drawLine(gridColor, Offset(gutter, at), Offset(gutter + plotWidth, at), strokeWidth = 1.dp.toPx())
            val layout = measurer.measure(label, labelStyle)
            val labelY = (at - layout.size.height / 2f).coerceIn(0f, maxOf(0f, size.height - layout.size.height))
            drawText(layout, topLeft = Offset((gutter - layout.size.width - 4.dp.toPx()).coerceAtLeast(0f), labelY))
        }
        for (line in lines) {
            val count = line.values.size
            val path = Path()
            var open = false
            for ((index, value) in line.values.withIndex()) {
                if (value == null) {
                    open = false
                    continue
                }
                val px = x(index.toDouble(), count)
                // A series can hold more samples than the window; points left of the plot are not drawn,
                // so no line or dot crosses the y labels in the gutter.
                if (px < gutter - 0.5f) {
                    open = false
                    continue
                }
                val drawn = GraphMath.clip(value, low, high)
                val py = y(drawn.drawn)
                if (open) path.lineTo(px, py) else path.moveTo(px, py)
                open = true
                // every sample is a packet the ring sent: show it as a dot, larger when it was clipped
                drawCircle(line.color, radius = if (drawn.clipped) 4.dp.toPx() else 1.5.dp.toPx(), center = Offset(px, py))
            }
            drawPath(
                path, line.color,
                style = Stroke(
                    width = 1.5.dp.toPx(),
                    pathEffect = if (line.dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx())) else null,
                ),
            )
        }
        // The reference line is drawn over the data, so it stays visible where the data sits on it.
        if (reference != null) {
            drawLine(
                referenceColor, Offset(gutter, y(reference)), Offset(gutter + plotWidth, y(reference)),
                strokeWidth = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
            )
        }
        val count = lines.maxOfOrNull { it.values.size } ?: 0
        for ((position, number) in marks) {
            if (count == 0) continue
            val px = x(position, count)
            if (px < gutter) continue
            drawLine(markColor, Offset(px, top), Offset(px, top + plotHeight), strokeWidth = 1.dp.toPx())
            val layout = measurer.measure(number.toString(), markStyle)
            drawText(layout, topLeft = Offset((px - layout.size.width / 2f).coerceIn(0f, maxOf(0f, size.width - layout.size.width)), 0f))
        }
    }
}

/** "━━ name  value" in the colour of its line. */
@Composable
private fun Legend(color: Color, name: String, value: String) {
    val c = Rl.colors
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = color, fontWeight = FontWeight.W700)) { append("━━ ") }
            append(name)
            append("   ")
            withStyle(RlType.monoMeta.toSpanStyle().copy(color = c.ink)) { append(value) }
        },
        style = RlType.secondary, color = c.ink2,
    )
}

private fun marksFor(times: List<Long>, marks: List<Mark>): List<Pair<Double, Int>> =
    marks.mapNotNull { mark -> GraphMath.markPosition(times, mark.tMs)?.let { it to mark.number } }

@Composable
private fun AutoGraph(title: String, unitNote: String, points: List<GraphPoint>, axis: AxisRange?, marks: List<Mark>, color: Color) {
    val newest = points.lastOrNull()?.value
    Legend(color, title, if (newest == null) "—" else Protocol.fixed(newest, 0) + unitNote)
    if (axis == null) {
        Secondary("No non-zero sample in the window yet.")
        return
    }
    LineGraph(
        // zero samples are not drawn (the first packet of a session is 0) and do not set the scale
        lines = listOf(GraphLine(color, points.map { if (it.value == 0.0) null else it.value })),
        low = axis.low, high = axis.high, ticks = GraphMath.autoTicks(axis),
        marks = marksFor(points.map { it.tMs }, marks), height = 120.dp,
    )
}

/**
 * Every graph of the raw stream (the content of the old Sensors screen): accelerometer, |g|, the optical signal, the
 * second optical channel, the unknown a1 05 packet, the heart-rate experiment and the tilt. Colours are the design
 * tokens: accent, ink, ink2 (dashed) and warn.
 */
@Composable
internal fun RawGraphs(g: GraphSnapshot, withHr: Boolean) {
    val c = Rl.colors
    val c1 = c.accent
    val c2 = c.ink
    val c3 = c.ink2
    // warnInk keeps 3:1 on the surface (warn yellow does not).
    val other = c.warnInk
    val limit = GraphMath.ACCEL_AXIS_G

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Overline("Accelerometer (g)")
        Secondary("Last ${GraphMath.WINDOW} samples, newest right.")
        val newest = g.accel.lastOrNull()
        fun shown(value: Double?): String = when {
            value == null -> "—"
            kotlin.math.abs(value) > limit -> "${signed(value, 3)} g  (beyond ±2 g: drawn on the edge)"
            else -> "${signed(value, 3)} g"
        }
        // No byte offsets on the face.
        Legend(c1, "axis 1", shown(newest?.g1))
        Legend(c2, "axis 2", shown(newest?.g2))
        Legend(c3, "axis 3 (dashed)", shown(newest?.g3))
        val accelTimes = g.accel.map { it.tMs }
        val accelMarks = marksFor(accelTimes, g.marks)
        LineGraph(
            lines = listOf(
                GraphLine(c1, g.accel.map { it.g1 }),
                GraphLine(c2, g.accel.map { it.g2 }),
                GraphLine(c3, g.accel.map { it.g3 }, dashed = true),
            ),
            low = -limit, high = limit,
            ticks = listOf(-2.0 to "−2 g", -1.0 to "−1 g", 0.0 to "0", 1.0 to "+1 g", 2.0 to "+2 g"),
            marks = accelMarks, height = 200.dp,
        )
        val magnitude = newest?.magnitude
        Legend(
            // Plain words for |g|.
            other, "total (dashed = 1 g at rest)",
            when {
                magnitude == null -> "—"
                magnitude > GraphMath.MAGNITUDE_AXIS_G -> "${Protocol.fixed(magnitude, 3)} g  (beyond 3 g: drawn on the edge)"
                else -> "${Protocol.fixed(magnitude, 3)} g"
            },
        )
        LineGraph(
            lines = listOf(GraphLine(other, g.accel.map { it.magnitude })),
            low = 0.0, high = GraphMath.MAGNITUDE_AXIS_G,
            // Three labels on a taller graph, so they do not touch at a large font.
            ticks = listOf(0.0 to "0", 1.0 to "1 g", 3.0 to "3 g"),
            marks = accelMarks, height = 100.dp, reference = 1.0,
        )

        RlDivider(Modifier.padding(vertical = 6.dp))
        AutoGraph("pulse signal (raw)", "", g.ppg, g.ppgAxis, g.marks, c1)
        RlDivider(Modifier.padding(vertical = 6.dp))
        AutoGraph("second light channel (raw)", "", g.spo2, g.spo2Axis, g.marks, c3)

        RlDivider(Modifier.padding(vertical = 6.dp))
        // The card is named in words; the bytes stay in the block.
        Overline("Unknown packet A1 05")
        // "none yet" is words, so it is sans; only the bytes are mono.
        if (g.unknownHex == null) Secondary("None yet.")
        else MonoBlock("unknown counter (u16 at [2..3]): ${g.unknownCounter ?: "—"}\n${g.unknownHex.chunked(2).joinToString(" ")}")

        if (withHr) {
            RlDivider(Modifier.padding(vertical = 6.dp))
            Legend(c2, "Heart rate (experiment, 1e stream)", if (g.bpm == null) "— bpm" else "${g.bpm} bpm")
            LineGraph(
                lines = listOf(GraphLine(c2, g.hr.map { it.value })),
                low = GraphMath.HR_AXIS_LOW, high = GraphMath.HR_AXIS_HIGH,
                ticks = listOf(40.0 to "40", 75.0 to "75", 110.0 to "110", 145.0 to "145", 180.0 to "180"),
                marks = marksFor(g.hr.map { it.tMs }, g.marks), height = 120.dp,
            )
        }

        RlDivider(Modifier.padding(vertical = 6.dp))
        val tilt = g.tilt
        Overline("Tilt")
        Secondary("Shown only while the hand is nearly still.")
        Row {
            MonoBlock(
                when {
                    newest == null -> "no accelerometer sample yet"
                    tilt == null -> "— (the ring is moving: total ${Protocol.fixed(newest.magnitude, 2)} g)"
                    else -> "tilt ${signed(tilt.axis1Deg, 0)}° · twist ${signed(tilt.aroundAxis1Deg, 0)}°"
                },
            )
        }
        Secondary("Turn your hand to see the angles change.")
    }
}
