package dev.ringlab.app.design.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlGeometry
import dev.ringlab.app.design.RlPalette

/** A dashed outline (a greyed card: "made up or filled in"). */
fun Modifier.dashedBorder(color: Color, width: Dp = 1.dp, radius: Dp = 0.dp, dash: Dp = 4.dp, gap: Dp = 3.dp): Modifier =
    drawBehind {
        val w = width.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(w / 2, w / 2),
            size = Size(size.width - w, size.height - w),
            cornerRadius = CornerRadius((radius.toPx() - w / 2).coerceAtLeast(0f)),
            style = Stroke(width = w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash.toPx(), gap.toPx()))),
        )
    }

/** A dotted outline: round dots, no stripes (v0.9, the no-data look). */
fun DrawScope.drawDottedOutline(
    color: Color,
    left: Float = 0f,
    right: Float = size.width,
    radius: Float = 0f,
    top: Float = 0f,
    bottom: Float = size.height,
) {
    if (right <= left || bottom <= top) return
    val w = RlDimens.dotStroke.toPx()
    drawRoundRect(
        color,
        topLeft = Offset(left + w / 2, top + w / 2),
        size = Size(right - left - w, bottom - top - w),
        cornerRadius = CornerRadius((radius - w / 2).coerceAtLeast(0f)),
        style = Stroke(
            width = w, cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.01f, RlDimens.dotPeriod.toPx())),
        ),
    )
}

/**
 * v0.10: the "no ring data here" glyph: a small ring crossed by one slash (the ring with a no-connection sign). Drawn
 * as vectors on the canvas, never a bitmap. [halo]: a band in that colour under the slash, so it reads over the ring
 * at a large size.
 */
fun DrawScope.drawRingSlash(center: Offset, size: Float, color: Color, halo: Color? = null) {
    val stroke = size * 0.13f
    val r = size * 0.32f
    drawCircle(color, r, center, style = Stroke(stroke))
    val d = size * 0.36f
    val a = center + Offset(-d, -d)
    val b = center + Offset(d, d)
    if (halo != null) drawLine(halo, a, b, strokeWidth = stroke * 2.4f, cap = StrokeCap.Round)
    drawLine(color, a, b, strokeWidth = stroke, cap = StrokeCap.Round)
}

/**
 * v0.10: the no-data pattern on the part of the canvas from [left] to [right] and [top] to [bottom] (px): a very
 * quiet tint of [color] and the ring-with-slash glyph repeated, evenly spaced (every other row shifted by half a
 * step), at low contrast so it is easy on the eyes. No diagonal lines, no stripes. A gap stays a gap: nothing is
 * drawn as if data were there. The glyph shrinks to fit a narrow column (a chart gap) and is left out where even the
 * smallest would not fit (the tint alone stays).
 */
fun DrawScope.drawNoData(
    color: Color,
    left: Float = 0f,
    right: Float = size.width,
    radius: Float = 0f,
    top: Float = 0f,
    bottom: Float = size.height,
    glyph: Float = RlDimens.noDataGlyph.toPx(),
    /** A round place kept free of glyphs (the large picture of [NoRingBanner]): its centre and radius, px. */
    keepClear: Pair<Offset, Float>? = null,
    /**
     * The glyphs' opacity: [RlColors.noDataGlyphAlpha] (lower inside a hero card, so the pattern is as
     * quiet there as on a plain card).
     */
    glyphAlpha: Float = RlPalette.NO_DATA_GLYPH_ALPHA,
    /**
     * When the area is too narrow for a glyph of this size (px; a one-night gap in a long chart), one
     * column of glyphs of [narrowGlyph] is drawn centred on it, kept inside 0..size.width. 0 = off.
     */
    narrowGlyph: Float = 0f,
) {
    if (right <= left || bottom <= top) return
    drawRoundRect(
        color.copy(alpha = RlPalette.NO_DATA_TINT), topLeft = Offset(left, top), size = Size(right - left, bottom - top),
        cornerRadius = CornerRadius(radius),
    )
    val glyphColor = color.copy(alpha = glyphAlpha)
    // A chart gap keeps glyphs of at least [narrowGlyph], so its small crossed rings are all one size.
    val fits = RlGeometry.noDataGlyphSize(right - left, bottom - top, glyph) >= maxOf(RlDimens.noDataGlyphMin.toPx(), narrowGlyph)
    if (fits || narrowGlyph <= 0f) {
        drawNoDataGlyphs(glyphColor, left, right, top, bottom, glyph, keepClear)
    } else {
        val (l, r) = RlGeometry.glyphSpan(left, right, narrowGlyph / 0.8f, size.width)
        drawNoDataGlyphs(glyphColor, l, r, top, bottom, narrowGlyph, keepClear)
    }
}

/** The repeated glyphs of [drawNoData] alone (no tint), centred in the area, clipped to it. */
fun DrawScope.drawNoDataGlyphs(
    color: Color,
    left: Float,
    right: Float,
    top: Float,
    bottom: Float,
    glyph: Float = RlDimens.noDataGlyph.toPx(),
    keepClear: Pair<Offset, Float>? = null,
) {
    val w = right - left
    val h = bottom - top
    val g = RlGeometry.noDataGlyphSize(w, h, glyph)
    if (g < RlDimens.noDataGlyphMin.toPx()) return
    val pitch = g * RlGeometry.NO_DATA_PITCH
    val pad = g * 0.35f
    val rows = RlGeometry.patternCount(h - 2 * pad, g, pitch)
    val cols = RlGeometry.patternCount(w - 2 * pad, g, pitch)
    val y0 = top + (h - (rows - 1) * pitch) / 2
    val x0 = left + (w - (cols - 1) * pitch) / 2
    clipRect(left, top, right, bottom) {
        for (row in 0 until rows) {
            val shift = if (row % 2 == 1 && cols > 1) pitch / 2 else 0f
            for (col in 0 until cols) {
                val x = x0 + col * pitch + shift
                if (x + g / 2 > right + 0.5f) continue
                val at = Offset(x, y0 + row * pitch)
                // No glyph cut in half by the clear place: a glyph is drawn whole or not at all.
                if (keepClear != null && (at - keepClear.first).getDistance() < keepClear.second + g * 0.6f) continue
                drawRingSlash(at, g, color)
            }
        }
    }
}

/** The no-data pattern as a background (v0.10: the ring-with-slash glyph repeated on a quiet tint). */
fun Modifier.noData(color: Color, radius: Dp = 0.dp, glyphAlpha: Float = RlPalette.NO_DATA_GLYPH_ALPHA): Modifier =
    drawBehind { drawNoData(color, radius = radius.toPx(), glyphAlpha = glyphAlpha) }

/** A dotted outline as a background (v0.9; kept for reference, no longer used for no data since v0.10). */
fun Modifier.dottedBorder(color: Color, radius: Dp = 0.dp): Modifier = drawBehind { drawDottedOutline(color, radius = radius.toPx()) }
