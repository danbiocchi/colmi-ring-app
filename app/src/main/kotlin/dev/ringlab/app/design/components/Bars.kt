package dev.ringlab.app.design.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlGeometry
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.TimeStretch
import dev.ringlab.app.ui.Estimate
import dev.ringlab.app.ui.NoteGlyph
import dev.ringlab.app.ui.NoteGlyphs
import androidx.compose.foundation.layout.size
import dev.ringlab.app.ui.TrustMarkKind
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription

/** Evenly spread mono labels under a bar or chart ("21 00 03 06 09", "14 Nov  28 Nov  11 Dec"). */
@Composable
fun AxisLabels(labels: List<String>, modifier: Modifier = Modifier) {
    val c = Rl.colors
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        for (label in labels) Text(label, style = RlType.monoAxis, color = c.ink2)
    }
}

/**
 * The night on a 12-hour axis (21:00 to 09:00): the time in bed filled with the night's indigo-blue (v0.10), every gap
 * cut out and filled with the no-data pattern (the ring-with-slash glyph, repeated). A gap is cut out of the fill and
 * never bridged. [inBed] null = no window known: the whole track shows the pattern.
 * [small] = the 26 dp version of the empty and day-detail cards.
 */
@Composable
fun SleepWindowBar(
    inBed: TimeStretch?,
    gaps: List<TimeStretch>,
    modifier: Modifier = Modifier,
    axisStartHour: Int = 21,
    hours: Int = 12,
    small: Boolean = false,
    showAxis: Boolean = true,
) {
    val c = Rl.colors
    val filled = inBed?.let { RlGeometry.timeSpan(it.start, it.end, axisStartHour, hours) }
    val gapSpans = gaps.mapNotNull { RlGeometry.timeSpan(it.start, it.end, axisStartHour, hours) }
    val height = if (small) RlDimens.sleepBarSmallHeight else RlDimens.sleepBarHeight
    val radius = if (small) RlDimens.sleepBarSmallRadius else RlDimens.sleepBarRadius
    // v0.10: the pattern has its words for screen readers; the app cannot tell "not worn" from "not connected".
    // "No ring data here" only when the whole night has none; a night with data and a gap says "part".
    val noDataWords = when {
        filled == null -> dev.ringlab.app.ui.TrustModel.NO_RING_DATA_WORDS
        gapSpans.isNotEmpty() -> dev.ringlab.app.ui.TrustModel.PART_NO_RING_DATA_WORDS
        else -> null
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Canvas(
            Modifier.fillMaxWidth().height(height)
                .then(if (noDataWords != null) Modifier.semantics { contentDescription = noDataWords } else Modifier),
        ) {
            val r = CornerRadius(radius.toPx())
            drawRoundRect(c.surface2, cornerRadius = r)
            if (filled == null && gapSpans.isEmpty()) {
                // Nothing is known about the night: the whole track is the no-data pattern.
                drawNoData(c.noData, radius = r.x, glyphAlpha = c.noDataGlyphAlpha)
                return@Canvas
            }
            if (filled != null) {
                drawRoundRect(
                    c.sleep, topLeft = Offset(filled.start * size.width, 0f),
                    size = Size(filled.width * size.width, size.height), cornerRadius = r,
                )
            }
            for (g in gapSpans) {
                val left = g.start * size.width
                val right = g.end * size.width
                drawRect(c.surface2, topLeft = Offset(left, 0f), size = Size(right - left, size.height))
                // v0.10: a gap is the no-data pattern (ring with a slash, repeated); never diagonal lines, never bridged.
                drawNoData(c.noData, left, right, glyphAlpha = c.noDataGlyphAlpha)
            }
        }
        if (showAxis) AxisLabels(RlGeometry.axisLabels(axisStartHour, hours))
    }
}

/**
 * A value against your usual: the soft band is your usual plus and minus your own spread; the marker is the value.
 * A point for a ring estimate, a range capsule for a rough estimate ([low] to [high]). Without a usual
 * ([median] or [spread] null) the bar stays empty: nothing is compared yet. A greyed value never gets a marker.
 */
@Composable
fun UsualBar(
    median: Double?,
    spread: Double?,
    low: Double?,
    mark: TrustMarkKind,
    modifier: Modifier = Modifier,
    high: Double? = low,
) {
    val c = Rl.colors
    val g = RlGeometry.usualBar(median, spread, low, high)
    Canvas(modifier.fillMaxWidth().height(RlDimens.rangeBarHeight)) {
        val h = size.height
        val r = CornerRadius(h / 2)
        drawRoundRect(c.surface2, cornerRadius = r)
        if (g == null) return@Canvas
        drawRoundRect(
            c.accentSoft, topLeft = Offset(g.band.start * size.width, 0f),
            size = Size(g.band.width * size.width, h), cornerRadius = r,
        )
        // 1.5 dp accent edge lines, so the band keeps 3:1 against the track (the fill alone does not).
        val edge = RlDimens.bandEdge.toPx()
        for (x in listOf(g.band.start * size.width, g.band.end * size.width)) {
            drawLine(c.accent, Offset(x, 0f), Offset(x, h), strokeWidth = edge)
        }
        if (mark == TrustMarkKind.DASHED || mark == TrustMarkKind.NONE) return@Canvas
        // The marker is at least a dot wide and stays inside the bar.
        val centre = (g.marker.start + g.marker.end) / 2 * size.width
        val width = (g.marker.width * size.width).coerceAtLeast(h)
        val left = (centre - width / 2).coerceIn(0f, (size.width - width).coerceAtLeast(0f))
        val stroke = RlDimens.markBorder.toPx()
        val box = Rect(left, 0f, left + width, h)
        // A surface halo, so a band edge never runs through the marker and makes a new shape.
        val halo = RlDimens.bandEdge.toPx()
        drawRoundRect(c.surface, Offset(box.left - halo, 0f), Size(width + 2 * halo, h), r)
        when (mark) {
            TrustMarkKind.SOLID -> drawRoundRect(c.ink, box.topLeft, box.size, r)
            TrustMarkKind.HALF -> {
                clipRect(right = box.left + width / 2) { drawRoundRect(c.ink, box.topLeft, box.size, r) }
                drawRoundRect(
                    c.ink, Offset(box.left + stroke / 2, stroke / 2), Size(width - stroke, h - stroke),
                    CornerRadius((h - stroke) / 2), style = Stroke(stroke),
                )
            }
            else -> drawRoundRect(
                c.ink2, Offset(box.left + stroke / 2, stroke / 2), Size(width - stroke, h - stroke),
                CornerRadius((h - stroke) / 2), style = Stroke(stroke),
            )
        }
    }
}

/** A plain progress bar. [fraction] null = not known: the no-data pattern, never drawn empty or full. */
@Composable
fun SegmentBar(fraction: Float?, modifier: Modifier = Modifier, color: Color = Rl.colors.ink, height: Dp = RlDimens.rangeBarHeight) {
    val c = Rl.colors
    Canvas(modifier.fillMaxWidth().height(height)) {
        val r = CornerRadius(size.height / 2)
        if (fraction == null) {
            drawNoData(c.noData, radius = size.height / 2, glyphAlpha = c.noDataGlyphAlpha)
            return@Canvas
        }
        drawRoundRect(c.surface2, cornerRadius = r)
        val w = fraction.coerceIn(0f, 1f) * size.width
        if (w > 0f) drawRoundRect(color, size = Size(w.coerceAtLeast(size.height), size.height), cornerRadius = r)
    }
}

/**
 * A thin 6 dp accent progress bar (progress is one quiet card with a thin bar). [fraction] null = the
 * amount is not known: a flat, light accent tint over the whole width, with no left-anchored part, so it never reads as
 * a share done (no animation, so the shots stay the same; no stripes since v0.9).
 */
@Composable
fun ProgressLine(fraction: Float?, modifier: Modifier = Modifier) {
    val c = Rl.colors
    Canvas(modifier.fillMaxWidth().height(RlDimens.progressHeight)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(c.surface2, cornerRadius = r)
        drawRoundRect(c.line, cornerRadius = r, style = Stroke(RlDimens.border.toPx()))
        if (fraction == null) {
            // v0.9: no stripes; a flat accent tint over the whole width, so it never reads as a share done.
            drawRoundRect(c.accent.copy(alpha = 0.45f), cornerRadius = r)
            return@Canvas
        }
        val w = fraction.coerceIn(0f, 1f) * size.width
        if (w > 0f) drawRoundRect(c.accent, size = Size(w.coerceAtLeast(size.height), size.height), cornerRadius = r)
    }
}

/** The ring's battery as the ring reported it; the no-data pattern when it has not reported one. No remaining-time guess. */
@Composable
fun BatteryBar(percent: Int?, modifier: Modifier = Modifier) {
    SegmentBar(RlGeometry.percentFraction(percent), modifier, color = Rl.colors.accent)
}

/**
 * A metric card: overline, the value with its unit and its trust mark right after it, the grade chip,
 * an optional bar, at most 3 lines under it, an optional badge and a footer. A value is never ellipsized: when it
 * does not fit it steps down to the dense size, and its card is full width on Home. A value with the dashed mark is
 * drawn grey and struck through, in a dashed card. [value] is text: pass the app's own words for an empty state.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MetricCard(
    overline: String,
    value: String,
    unit: String?,
    mark: TrustMarkKind,
    lines: List<String>,
    modifier: Modifier = Modifier,
    footer: String? = null,
    dense: Boolean = false,
    onClick: (() -> Unit)? = null,
    bar: (@Composable () -> Unit)? = null,
    badge: (@Composable () -> Unit)? = null,
    /** The grade words of the value ("rough estimate"): read out with the value; a chip only for a greyed value. */
    grade: String? = null,
    /** An empty state ("No value yet"): drawn in titleCardSmall ink2, no mark. */
    empty: Boolean = false,
    /** v0.10: the metric's picture before the overline (a heart, footprints); [iconLabel] is read out for it. */
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    iconLabel: String? = null,
) {
    val c = Rl.colors
    val greyed = mark == TrustMarkKind.DASHED
    val body: @Composable () -> Unit = {
        if (icon != null) IconOverline(icon, overline, iconLabel) else Overline(overline)
        if (empty) {
            Text(value, style = RlType.titleCardSmall, color = c.ink2)
        } else {
            // The chip stands next to the value and wraps under it only when it does not fit.
            // v0.9: an estimate carries "~" before its value and its drawn mark after it; no grade chip of words.
            // Only a greyed value keeps a chip (its words), so it never looks like a measurement.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                FitValueRow(Estimate.mark(value, mark), unit, mark, dense, greyed, grade)
                if (greyed && !grade.isNullOrEmpty()) GradeBadge(mark, grade)
            }
        }
        if (bar != null) bar()
        // "trend only", "no meaningful change" and the like as their glyph (words for screen readers).
        for (line in lines) NoteLine(line)
        // A time ("as of 09:12") belongs to the value, so it stands above the validation mark.
        if (!footer.isNullOrEmpty()) Text(footer, style = RlType.secondarySmall, color = c.ink2)
        if (badge != null) badge()
    }
    // A greyed value stands on surface2 inside the dashed outline.
    if (greyed) DashedCard(modifier, onClick = onClick, fill = c.surface2) { body() } else RlCard(modifier, onClick = onClick) { body() }
}

/**
 * v0.10: a card's head as a picture: the metric's icon, then the overline words that the picture does not already say
 * (none at all for steps: the footprints say it). [label] is read out for the icon.
 */
@Composable
fun IconOverline(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, label: String?, tint: Color = Rl.colors.ink2) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        androidx.compose.material3.Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(RlDimens.metricIcon))
        if (text.isNotEmpty()) Overline(text)
    }
}

/** The value, its unit and the mark on one baseline; the value steps down one size instead of being cut. */
@Composable
fun FitValueRow(
    value: String,
    unit: String?,
    mark: TrustMarkKind,
    dense: Boolean,
    greyed: Boolean = mark == TrustMarkKind.DASHED,
    /** The grade words, read out after the value (the "~" alone says little to a screen reader). */
    spoken: String? = null,
) {
    val c = Rl.colors
    var small by remember(value) { mutableStateOf(dense) }
    Row(
        Modifier.then(
            if (!spoken.isNullOrEmpty()) Modifier.semantics(mergeDescendants = true) { stateDescription = spoken } else Modifier,
        ),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            value,
            style = (if (small) RlType.metricDense else RlType.metric)
                .copy(textDecoration = if (greyed) TextDecoration.LineThrough else TextDecoration.None),
            color = if (greyed) c.ink3 else c.ink, maxLines = 1, softWrap = false,
            onTextLayout = { if (it.hasVisualOverflow && !small) small = true },
        )
        if (!unit.isNullOrEmpty()) Text(unit, style = RlType.secondary, color = c.ink2, maxLines = 1, softWrap = false)
        TrustMark(mark)
    }
}

/**
 * One metric of the trends list: name; the value with "~" when it is an estimate and its mark; the usual bar at the
 * right; a note under both. A greyed value keeps its words as a chip.
 * The bar is empty until a usual exists.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TrendRow(
    name: String,
    mark: TrustMarkKind,
    tag: String?,
    value: String,
    note: String?,
    modifier: Modifier = Modifier,
    median: Double? = null,
    spread: Double? = null,
    low: Double? = null,
    high: Double? = low,
    showBar: Boolean = true,
    divider: Boolean = true,
    onClick: (() -> Unit)? = null,
    /** The validation words of the value ("Not validated on this ring" or the comparison sentence); null = none. */
    validation: String? = null,
    /** v0.10: the metric's picture before its name (decorative: the name says it). */
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    val c = Rl.colors
    val greyed = mark == TrustMarkKind.DASHED
    val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f
    CardRow(modifier, onClick = onClick, divider = divider) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // The name in secondary ink2, then the value at rowValue with its mark right after it.
                    if (icon == null) Text(name, style = RlType.secondary, color = c.ink2) else Row(
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        androidx.compose.material3.Icon(icon, contentDescription = null, tint = c.ink2, modifier = Modifier.size(18.dp))
                        Text(name, style = RlType.secondary, color = c.ink2)
                    }
                    // The grade words are the trust system of the row: a chip of words next to the value,
                    // under it only when it does not fit; never cut off.
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            // Words for a missing value ("no reliable reading") are not drawn as a value.
                            val words = value.none { it.isDigit() } && value != "–"
                            Text(
                                if (words) value else Estimate.mark(value, mark),
                                style = (if (words) RlType.secondary else RlType.rowValue)
                                    .copy(textDecoration = if (greyed) TextDecoration.LineThrough else TextDecoration.None),
                                color = if (greyed) c.ink3 else if (words) c.ink2 else c.ink,
                            )
                            TrustMark(mark)
                        }
                        // v0.9: "~" and the mark carry an estimate; a chip of words only for a greyed value.
                        if (greyed && !tag.isNullOrEmpty()) GradeBadge(mark, tag)
                    }
                }
                if (showBar && !largeText) UsualBar(median, spread, low, mark, Modifier.width(92.dp), high)
            }
            // At font scale 1.3 or more the mini bar goes under the value line, at a readable width.
            if (showBar && largeText) UsualBar(median, spread, low, mark, Modifier.width(160.dp), high)
            // v0.9: "trend only" is an icon (its words are the icon's label); learning gets an hourglass; the engine's
            // verdict a glyph.
            NoteLine(note, RlType.secondarySmall)
            if (!validation.isNullOrEmpty()) Text(validation, style = RlType.secondarySmall, color = c.ink2)
        }
    }
}

/**
 * A note with its status glyph in front: trend only (a small chart), learning (an hourglass),
 * no meaningful change ("=" in the accent colour), above or below your usual (a triangle in the warn colour, its words
 * kept). The glyph's words are its screen-reader label; the rest of the note stays as text. A note without a glyph is
 * plain text.
 */
@Composable
fun NoteLine(note: String?, style: androidx.compose.ui.text.TextStyle = RlType.secondary, color: androidx.compose.ui.graphics.Color = Rl.colors.ink2) {
    val glyph = NoteGlyphs.of(note)
    val shown = NoteGlyphs.face(note)
    if (glyph == NoteGlyph.NONE && shown.isNullOrEmpty()) return
    if (glyph == NoteGlyph.NONE) {
        Text(shown!!, style = style, color = color)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NoteGlyphIcon(glyph)
        if (!shown.isNullOrEmpty()) Text(shown, style = style, color = color)
    }
}

/** The glyph of [NoteLine] alone, with its words as the screen-reader label. */
@Composable
fun NoteGlyphIcon(glyph: NoteGlyph) {
    val c = Rl.colors
    val words = NoteGlyphs.words(glyph)
    when (glyph) {
        NoteGlyph.TREND_ONLY -> androidx.compose.material3.Icon(
            dev.ringlab.app.design.RlIcons.TrendOnly, contentDescription = words, tint = c.ink2, modifier = Modifier.size(16.dp),
        )
        NoteGlyph.LEARNING -> androidx.compose.material3.Icon(
            dev.ringlab.app.design.RlIcons.Learning, contentDescription = words, tint = c.ink2, modifier = Modifier.size(14.dp),
        )
        NoteGlyph.WITHIN -> Text(
            "=", style = RlType.bodyStrong, color = c.accentInk,
            modifier = Modifier.semantics { contentDescription = words.orEmpty() },
        )
        NoteGlyph.ABOVE -> androidx.compose.material3.Icon(
            dev.ringlab.app.design.RlIcons.Above, contentDescription = words, tint = c.warnInk, modifier = Modifier.size(20.dp),
        )
        NoteGlyph.BELOW -> androidx.compose.material3.Icon(
            dev.ringlab.app.design.RlIcons.Below, contentDescription = words, tint = c.warnInk, modifier = Modifier.size(20.dp),
        )
        NoteGlyph.NONE -> Unit
    }
}
