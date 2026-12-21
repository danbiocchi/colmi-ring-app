package dev.ringlab.app.design.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlGeometry
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.ui.TrustLegendRow
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.TrustModel

/**
 * The trust mark: how filled it is shows how far to trust the number next to it. SOLID filled; HALF left half filled;
 * HOLLOW outline; DASHED dashed outline; NONE draws nothing and takes no room.
 */
@Composable
fun TrustMark(mark: TrustMarkKind, modifier: Modifier = Modifier, size: Dp = RlDimens.mark) {
    if (mark == TrustMarkKind.NONE) return
    val c = Rl.colors
    val words = TrustModel.markWords(mark)
    Canvas(modifier.size(size).semantics { contentDescription = words }) {
        val stroke = RlDimens.markBorder.toPx()
        val r = this.size.minDimension / 2
        val inner = r - stroke / 2
        when (mark) {
            TrustMarkKind.SOLID -> drawCircle(c.ink, r)
            TrustMarkKind.HALF -> {
                drawArc(
                    c.ink, startAngle = 90f, sweepAngle = 180f, useCenter = true,
                    topLeft = Offset(center.x - r, center.y - r), size = Size(2 * r, 2 * r),
                )
                drawCircle(c.ink, inner, style = Stroke(stroke))
            }
            TrustMarkKind.HOLLOW -> drawCircle(c.ink2, inner, style = Stroke(stroke))
            TrustMarkKind.DASHED -> {
                // The dashed outline in ink2, 1.5 dp, so it keeps 3:1 against every surface.
                val dash = (2 * Math.PI.toFloat() * inner) / 12f
                drawCircle(c.ink2, inner, style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))))
            }
            TrustMarkKind.NONE -> Unit
        }
    }
}

/**
 * The grade chip of a greyed value (may be filled in or made up by the ring's software): its drawn dashed mark and its
 * words, so it never looks like a measurement. v0.9: an estimate (half or hollow mark) gets no chip of words; its
 * value carries "~" (ui/Estimate.kt) and its mark, and this draws nothing for it.
 */
@Composable
fun GradeBadge(mark: TrustMarkKind, text: String, modifier: Modifier = Modifier) {
    if (mark != TrustMarkKind.DASHED) return
    val c = Rl.colors
    Row(
        modifier
            .dashedBorder(c.ink3, RlDimens.border, RlDimens.badgeRadius)
            .padding(horizontal = RlDimens.badgePadH, vertical = RlDimens.badgePadV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TrustMark(mark, size = RlDimens.markInBadge)
        Text(text, style = RlType.chipSmall, color = c.ink2)
    }
}

/**
 * The validation mark, one per card that shows a ring number. Not [validated], v0.9: a small, quiet chip
 * (a soft fill, a small compare icon and the words, ScienceText.NOT_VALIDATED or its short form); the same look on
 * every screen, no dashed box. Validated: a small solid card with the comparison sentence (ScienceText.badge).
 */
@Composable
fun ValidationBadge(text: String, validated: Boolean, modifier: Modifier = Modifier) {
    val c = Rl.colors
    if (!validated) {
        NotValidatedChip(text, modifier)
    } else {
        // A card with an ink2 outline, so a comparison that exists stands out from the quiet "not validated" chip.
        val shape = RoundedCornerShape(RlDimens.cardRadius)
        Row(
            modifier
                .fillMaxWidth()
                .background(c.surface, shape)
                .border(RlDimens.border, c.ink2, shape)
                .padding(horizontal = RlDimens.cardPadH, vertical = RlDimens.smallCardPadV),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(RlIcons.Compare, contentDescription = null, tint = c.ink2, modifier = Modifier.size(RlDimens.navIcon))
            Text(text, style = RlType.secondary, color = c.ink, modifier = Modifier.weight(1f))
        }
    }
}

/** The quiet "Not validated on this ring" chip: soft fill, a 14 dp compare icon, the words in secondarySmall ink2. */
@Composable
fun NotValidatedChip(text: String, modifier: Modifier = Modifier) {
    val c = Rl.colors
    Row(
        modifier
            .background(c.surface2, RoundedCornerShape(RlDimens.pillRadius))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(RlIcons.Compare, contentDescription = null, tint = c.ink2, modifier = Modifier.size(14.dp))
        Text(text, style = RlType.secondarySmall, color = c.ink2)
    }
}

/**
 * A value that may be filled in by the ring's software: grey, struck through, with the dashed mark and the words.
 * Never large, never in a trend. Put it in a DashedCard when it stands alone.
 */
@Composable
fun GreyedValue(
    text: String,
    modifier: Modifier = Modifier,
    words: String? = TrustModel.GREYED_WORDS,
    style: TextStyle = RlType.titleCard,
) {
    val c = Rl.colors
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            TrustMark(TrustMarkKind.DASHED)
            Text(text, style = style.copy(textDecoration = TextDecoration.LineThrough), color = c.ink3)
        }
        if (!words.isNullOrEmpty()) Text(words, style = RlType.secondary, color = c.ink2)
    }
}

/**
 * A box of the no-data look (v0.10: a quiet tint and the ring-with-slash glyph repeated; no hatch, no stripes). A gap
 * is shown as a gap. Read out as "No ring data here": the app cannot always tell "not worn" from "not connected".
 */
@Composable
fun NoDataBox(modifier: Modifier = Modifier, radius: Dp = 3.dp) {
    val c = Rl.colors
    Box(
        modifier
            .noData(c.noData, radius, c.noDataGlyphAlpha)
            .semantics { contentDescription = TrustModel.NO_RING_DATA_WORDS },
    )
}

/**
 * Learning progress: a thin 6 dp bar, [have] of [need] filled. The count is always said in
 * words next to it ("9 of 14 nights"), so the bar never stands alone.
 */
@Composable
fun LearningSegments(have: Int, need: Int, modifier: Modifier = Modifier) {
    val c = Rl.colors
    val filled = RlGeometry.filledSegments(have, need)
    val fraction = if (need <= 0) 0f else filled.toFloat() / need
    Canvas(modifier.fillMaxWidth().height(RlDimens.progressHeight)) {
        val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
        drawRoundRect(c.surface2, cornerRadius = r)
        drawRoundRect(c.ink2, cornerRadius = r, style = Stroke(RlDimens.border.toPx()))
        val w = fraction * size.width
        // Every progress bar fills with accent (battery, sync and learning look the same).
        if (w > 0f) drawRoundRect(c.accent, size = Size(w.coerceAtLeast(size.height), size.height), cornerRadius = r)
    }
}

/** A card that says what is still being learned: title, segments, "n of need nights", the reason in plain words. */
@Composable
fun LearningCard(
    title: String,
    have: Int,
    need: Int,
    body: String?,
    modifier: Modifier = Modifier,
    overline: String? = null,
    unit: String = "nights",
) {
    val c = Rl.colors
    RlCard(modifier) {
        if (overline != null) Overline(overline)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = RlType.titleCard, color = c.ink, modifier = Modifier.weight(1f))
            MonoMeta(TrustModel.progressWords(have, need, unit))
        }
        LearningSegments(have, need)
        if (!body.isNullOrEmpty()) Text(body, style = RlType.secondary, color = c.ink2)
    }
}

/** A locked feature as a row: lock, what it is, what it needs and what there is so far (ScienceText.locked). */
@Composable
fun LockedRow(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    divider: Boolean = false,
) {
    val c = Rl.colors
    CardRow(modifier, onClick = onClick, divider = divider) {
        Icon(RlIcons.Lock, contentDescription = "Locked", tint = c.ink2, modifier = Modifier.size(RlDimens.chevron))
        Column(Modifier.weight(1f)) {
            Text(title, style = RlType.bodyStrong, color = c.ink)
            if (text.isNotEmpty()) Text(text, style = RlType.secondary, color = c.ink2)
        }
        if (onClick != null) {
            Icon(RlIcons.ChevronRight, contentDescription = null, tint = c.ink2, modifier = Modifier.size(RlDimens.chevron))
        }
    }
}

/** A locked feature as its own card. No number is shown for a locked feature. */
@Composable
fun LockedCard(title: String, text: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    RlCard(modifier, onClick = onClick, padding = androidx.compose.foundation.layout.PaddingValues(horizontal = RlDimens.cardPadH, vertical = 4.dp)) {
        LockedRow(title, text)
    }
}

/** Something this ring cannot measure: plain words and a "not possible" icon, never a number. */
@Composable
fun CannotCard(text: String, modifier: Modifier = Modifier, title: String? = null) {
    val c = Rl.colors
    RlCard(modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // "cannot measure" has its own icon; the dashed mark means "may be filled in".
            Icon(RlIcons.Block, contentDescription = null, tint = c.ink2, modifier = Modifier.size(RlDimens.mark).padding(top = 2.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (title != null) Text(title, style = RlType.bodyStrong, color = c.ink)
                Text(text, style = RlType.secondary, color = c.ink2)
            }
        }
    }
}

/**
 * An honest empty state ("No night yet", "not worked out yet"): a plain card, no placeholder number. Dashed cards
 * are kept for made-up or filled-in values.
 */
@Composable
fun EmptyStateCard(
    overline: String?,
    title: String,
    body: String?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val c = Rl.colors
    RlCard(modifier, onClick = onClick) {
        if (overline != null) Overline(overline)
        Text(title, style = RlType.titleCard, color = c.ink)
        if (!body.isNullOrEmpty()) Text(body, style = RlType.secondary, color = c.ink2)
    }
}

/** The legend "how to read the marks": ~ and ±, the marks, no data, letters and the validation chip. */
@Composable
fun TrustLegendCard(modifier: Modifier = Modifier, rows: List<TrustLegendRow> = TrustModel.LEGEND) {
    val c = Rl.colors
    RlCard(modifier, padding = androidx.compose.foundation.layout.PaddingValues(horizontal = RlDimens.cardPadH, vertical = 4.dp), spacing = 0.dp) {
        rows.forEachIndexed { i, row ->
            CardRow(divider = i > 0) {
                // The key column has room for "ABCX" on one line at a large font.
                Box(Modifier.width(maxOf(RlDimens.markLegend + 14.dp, 52.dp)), contentAlignment = Alignment.Center) {
                    val mark = row.mark
                    when {
                        mark != null -> TrustMark(mark, size = RlDimens.markLegend)
                        row.sample == null -> NoDataBox(Modifier.size(width = RlDimens.markLegend + 6.dp, height = RlDimens.markLegend - 6.dp))
                        // The quiet chip's icon, as it stands on the cards.
                        row.sample.isEmpty() -> Box(
                            Modifier.background(c.surface2, RoundedCornerShape(RlDimens.pillRadius)).padding(horizontal = 8.dp, vertical = 4.dp),
                        ) { Icon(RlIcons.Compare, contentDescription = null, tint = c.ink2, modifier = Modifier.size(16.dp)) }
                        else -> Text(row.sample, style = RlType.monoBadge, color = c.ink, maxLines = 1, softWrap = false)
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(row.title, style = RlType.bodyStrong, color = c.ink)
                    Text(row.text, style = RlType.secondary, color = c.ink2)
                }
            }
        }
    }
}
