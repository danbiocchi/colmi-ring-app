package dev.ringlab.app.design.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlGeometry
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.TrendPoint
import dev.ringlab.app.ui.TrustModel
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/**
 * The chart of one metric, one column per night.
 *
 * [points]: one dot per night with a value (hollow = kept out of the usual by a tag). [gaps]: columns without data,
 * the no-data pattern over the full height (v0.10); no dot and nothing interpolated there. [band]: your usual minus and plus your spread
 * (low to high); null while learning. [avgLine]: the 7-night mean per column, from the model (only from the 7th
 * night). [upcoming]: columns of days still to come, drawn as empty dashed columns.
 */
@Composable
fun TrendChart(
    points: List<TrendPoint>,
    columns: Int,
    yMin: Double,
    yMax: Double,
    modifier: Modifier = Modifier,
    gaps: List<Int> = emptyList(),
    band: Pair<Double, Double>? = null,
    avgLine: List<TrendPoint> = emptyList(),
    /** More mean lines, one per unbroken run of nights: a line is never drawn across a night without a value. */
    avgRuns: List<List<TrendPoint>> = emptyList(),
    upcoming: List<Int> = emptyList(),
    yMinLabel: String? = null,
    yMaxLabel: String? = null,
    height: Dp = 170.dp,
    /** A thin range bar per night (column, low, high), drawn under its dot; the same data as the dots. */
    ranges: List<Triple<Int, Double, Double>> = emptyList(),
) {
    val c = Rl.colors
    // The gaps are said in words for screen readers ("2 days with no ring data").
    val gapCount = gaps.count { it in 0 until columns }
    Box(modifier.fillMaxWidth().height(height)) {
        Canvas(
            Modifier.fillMaxSize()
                .then(if (gapCount > 0) Modifier.semantics { contentDescription = TrustModel.noRingDataDays(gapCount) } else Modifier),
        ) {
            val w = size.width
            val h = size.height
            fun y(v: Double) = h * (1f - RlGeometry.yFraction(v, yMin, yMax))
            fun x(index: Int): Float? = RlGeometry.column(index, columns)?.let { (it.start + it.end) / 2 * w }
            if (band != null) {
                val top = y(maxOf(band.first, band.second))
                val bottom = y(minOf(band.first, band.second))
                drawRoundRect(c.accentSoft, Offset(0f, top), Size(w, (bottom - top).coerceAtLeast(1f)), CornerRadius(4.dp.toPx()))
                // The fill alone is under 3:1, so the band has accent edge lines at its top and bottom.
                val edge = RlDimens.bandEdge.toPx()
                drawLine(c.accent, Offset(0f, top + edge / 2), Offset(w, top + edge / 2), edge)
                drawLine(c.accent, Offset(0f, bottom - edge / 2), Offset(w, bottom - edge / 2), edge)
            }
            // v0.10: the no-data pattern (ring with a slash, repeated); no hatch, no dot, nothing interpolated.
            // A run of gap nights is one span, and a span too narrow for a glyph (3 months, 1 year)
            // still shows a column of small crossed rings centred on it, so every gap can be seen.
            for (run in RlGeometry.gapRuns(gaps, columns)) {
                val left = RlGeometry.column(run.first, columns)?.start ?: continue
                val right = RlGeometry.column(run.last, columns)?.end ?: continue
                drawNoData(
                    c.noData, left * w, right * w, glyphAlpha = c.noDataGlyphAlpha,
                    narrowGlyph = RlDimens.noDataGlyphNarrow.toPx(),
                )
            }
            for (i in upcoming) {
                val col = RlGeometry.column(i, columns) ?: continue
                // A day still to come is one dashed vertical line, nothing more.
                val cx = (col.start + col.end) / 2 * w
                drawLine(
                    c.ink3, Offset(cx, 0f), Offset(cx, h), strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())),
                )
            }
            // The mean lines first, the dots last: a night's dot is never covered by the line.
            for (run in avgRuns + listOf(avgLine)) {
                val line = Path()
                var started = false
                for (p in run.sortedBy { it.index }) {
                    val px = x(p.index) ?: continue
                    if (started) line.lineTo(px, y(p.value)) else line.moveTo(px, y(p.value))
                    started = true
                }
                if (started) drawPath(line, c.accent, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            for ((i, lo, hi) in ranges) {
                if (i in gaps) continue
                val px = x(i) ?: continue
                drawLine(c.ink2, Offset(px, y(maxOf(lo, hi))), Offset(px, y(minOf(lo, hi))), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            val r = 4.dp.toPx()
            val stroke = 1.5.dp.toPx()
            for (p in points) {
                if (p.index in gaps) continue // a gap column never carries a dot
                val px = x(p.index) ?: continue
                val centre = Offset(px, y(p.value).coerceIn(r, h - r))
                drawCircle(if (p.hollow) c.surface else c.ink, r, centre)
                drawCircle(c.ink, r - stroke / 2, centre, style = Stroke(stroke))
            }
        }
        if (yMaxLabel != null) {
            Text(yMaxLabel, style = RlType.monoAxis, color = c.ink2, maxLines = 1, softWrap = false, modifier = Modifier.align(Alignment.TopEnd).offset(y = (-6).dp))
        }
        if (yMinLabel != null) {
            Text(yMinLabel, style = RlType.monoAxis, color = c.ink2, maxLines = 1, softWrap = false, modifier = Modifier.align(Alignment.BottomEnd).offset(y = 6.dp))
        }
    }
}

/** What a chart legend entry shows before its words. */
enum class LegendSwatch { NIGHT, TAGGED_NIGHT, AVERAGE, BAND, GAP, UPCOMING }

/** One legend entry: the swatch and its words ("a night", "7-night average", "your usual", "no data"). */
@Composable
fun LegendEntry(swatch: LegendSwatch, text: String, modifier: Modifier = Modifier) {
    val c = Rl.colors
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (swatch == LegendSwatch.GAP) {
            NoDataBox(Modifier.size(width = 16.dp, height = 10.dp), radius = 2.dp)
        } else {
            val dot = swatch == LegendSwatch.NIGHT || swatch == LegendSwatch.TAGGED_NIGHT
            Canvas(Modifier.size(width = if (dot) 8.dp else 16.dp, height = 10.dp)) {
                val mid = Offset(size.width / 2, size.height / 2)
                when (swatch) {
                    LegendSwatch.NIGHT -> drawCircle(c.ink, 4.dp.toPx(), mid)
                    LegendSwatch.TAGGED_NIGHT -> drawCircle(c.ink, 3.25.dp.toPx(), mid, style = Stroke(1.5.dp.toPx()))
                    LegendSwatch.AVERAGE -> drawLine(c.accent, Offset(0f, mid.y), Offset(size.width, mid.y), 3.dp.toPx(), StrokeCap.Round)
                    LegendSwatch.BAND -> {
                        drawRoundRect(c.accentSoft, cornerRadius = CornerRadius(3.dp.toPx()))
                        val edge = RlDimens.bandEdge.toPx()
                        drawLine(c.accent, Offset(0f, edge / 2), Offset(size.width, edge / 2), edge)
                        drawLine(c.accent, Offset(0f, size.height - edge / 2), Offset(size.width, size.height - edge / 2), edge)
                    }
                    LegendSwatch.UPCOMING -> drawRoundRect(
                        c.ink3, Offset(0.5.dp.toPx(), 0.5.dp.toPx()), Size(size.width - 1.dp.toPx(), size.height - 1.dp.toPx()),
                        CornerRadius(2.dp.toPx()),
                        style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx()))),
                    )
                    LegendSwatch.GAP -> Unit
                }
            }
        }
        Text(text, style = RlType.secondarySmall, color = c.ink2)
    }
}

/** A short colour key of one line of a graph: a swatch in the line's colour and its words, 12 sp or more. */
@Composable
fun ColourKey(color: Color, text: String, modifier: Modifier = Modifier, dashed: Boolean = false) {
    val c = Rl.colors
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.size(width = 18.dp, height = 10.dp)) {
            drawLine(
                color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 2.5.dp.toPx(),
                pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx())) else null,
            )
        }
        Text(text, style = RlType.secondarySmall, color = c.ink2)
    }
}

/**
 * A raw signal as a line. The values are scaled between the smallest and the largest shown (or [min] and [max]).
 * A NaN breaks the line: a stretch without samples stays empty and is never bridged.
 */
@Composable
fun Waveform(
    points: List<Float>,
    modifier: Modifier = Modifier,
    color: Color = Rl.colors.accent,
    strokeWidth: Dp = 2.dp,
    min: Float? = null,
    max: Float? = null,
) {
    Canvas(modifier) {
        val real = points.filter { !it.isNaN() }
        if (points.size < 2 || real.isEmpty()) return@Canvas
        val lo = min ?: real.min()
        val hi = max ?: real.max()
        val span = if (hi > lo) hi - lo else 1f
        val pad = strokeWidth.toPx()
        val path = Path()
        var pen = false
        points.forEachIndexed { i, v ->
            if (v.isNaN()) {
                pen = false
                return@forEachIndexed
            }
            val px = i / (points.size - 1).toFloat() * size.width
            val t = if (hi > lo) ((v - lo) / span).coerceIn(0f, 1f) else 0.5f
            val py = pad + (1f - t) * (size.height - 2 * pad)
            if (pen) path.lineTo(px, py) else path.moveTo(px, py)
            pen = true
        }
        drawPath(path, color, style = Stroke(strokeWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
