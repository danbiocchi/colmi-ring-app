package dev.ringlab.app.design.components

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlType
import dev.ringlab.app.ui.ConnGlyph
import dev.ringlab.app.ui.ConnKind
import dev.ringlab.app.ui.ConnectionView

/**
 * The connection badge (v0.9): a ring drawn inside a round badge. Connected: the ring in the accent colour and a
 * small filled green dot. Connecting: a grey ring and three small dots ("…"). Not connected, Bluetooth off, no
 * permission: a grey ring with one slash across the badge. No ring: a grey ring and a "+". Released (v0.12): a grey
 * ring and a pause mark (two bars). None of these signs is a
 * hollow or dashed circle, so they never read as the trust marks. Shape and colour both carry the state;
 * the words stand next to it (and in [description] for screen readers).
 */
@Composable
fun ConnectionBadge(kind: ConnKind, modifier: Modifier = Modifier, size: Dp = RlDimens.connectionBadge, description: String? = null) {
    val c = Rl.colors
    val glyph = dev.ringlab.app.ui.ConnectionStatus.glyph(kind)
    Canvas(
        modifier.size(size).then(
            if (description != null) Modifier.semantics { contentDescription = description } else Modifier,
        ),
    ) {
        val s = this.size.minDimension
        val mid = center
        val on = kind == ConnKind.CONNECTED
        // The badge: a soft disc behind the ring (v0.10: inside a hero the hero's track, so the blue ring keeps 3:1).
        drawCircle(if (on && !c.isHero) c.accentSoft else c.surface2, s / 2)
        // The ring itself: a thick circle, like the ring on a finger.
        val ringStroke = s * 0.12f
        val ringR = s * 0.26f
        drawCircle(if (on) c.accent else c.ink3, ringR, mid, style = Stroke(ringStroke))
        val dotR = s * 0.15f
        val dotC = Offset(s * 0.80f, s * 0.80f)
        when (glyph) {
            ConnGlyph.DOT -> {
                drawCircle(c.surface, dotR + s * 0.05f, dotC)
                drawCircle(c.ok, dotR, dotC)
            }
            ConnGlyph.DOTS -> {
                // Three small dots on a halo, like "…": still on its way.
                val r = s * 0.045f
                val y = s * 0.82f
                drawRoundRect(
                    c.surface, Offset(s * 0.50f, y - r * 2.6f), Size(s * 0.50f, r * 5.2f), CornerRadius(r * 2.6f),
                )
                for (i in 0..2) drawCircle(c.ink2, r, Offset(s * 0.60f + i * s * 0.15f, y))
            }
            ConnGlyph.SLASH -> {
                // One slash across the badge, with a halo so it reads over the ring.
                val a = Offset(s * 0.18f, s * 0.18f)
                val b = Offset(s * 0.82f, s * 0.82f)
                drawLine(c.surface2, a, b, strokeWidth = s * 0.16f, cap = StrokeCap.Round)
                drawLine(c.ink2, a, b, strokeWidth = s * 0.08f, cap = StrokeCap.Round)
            }
            ConnGlyph.PAUSE -> {
                // v0.12, released: two short upright bars on a halo at the lower right, like a pause sign. Not the
                // slash: the ring is not lost, the user freed it and the app waits for Connect.
                drawCircle(c.surface, dotR + s * 0.06f, dotC)
                val h = dotR * 0.80f
                val w = s * 0.065f
                val gap = s * 0.055f
                for (x in listOf(dotC.x - gap, dotC.x + gap)) {
                    drawLine(c.ink2, Offset(x, dotC.y - h), Offset(x, dotC.y + h), strokeWidth = w, cap = StrokeCap.Round)
                }
            }
            ConnGlyph.PLUS -> {
                // A "+" on a halo: no ring yet, add one.
                drawCircle(c.surface, dotR + s * 0.05f, dotC)
                val h = dotR * 0.75f
                val w = s * 0.06f
                drawLine(c.ink2, Offset(dotC.x - h, dotC.y), Offset(dotC.x + h, dotC.y), strokeWidth = w, cap = StrokeCap.Round)
                drawLine(c.ink2, Offset(dotC.x, dotC.y - h), Offset(dotC.x, dotC.y + h), strokeWidth = w, cap = StrokeCap.Round)
            }
        }
    }
}

/**
 * A small battery: an outline, its fill to [percent], a nub. Drawn only for a battery the ring reported. [width]: 20 dp
 * in the Home pill, larger on Rings (v0.10: the battery as a picture, not a bar).
 */
@Composable
fun BatteryGlyph(percent: Int, modifier: Modifier = Modifier, width: Dp = 20.dp) {
    val c = Rl.colors
    Canvas(modifier.size(width = width, height = width * 0.55f)) {
        val w = 1.5.dp.toPx()
        val nub = 2.dp.toPx()
        val body = Size(size.width - nub - w, size.height - w)
        val r = CornerRadius(2.dp.toPx())
        drawRoundRect(c.ink2, Offset(w / 2, w / 2), body, r, style = Stroke(w))
        drawRoundRect(c.ink2, Offset(size.width - nub, size.height * 0.3f), Size(nub, size.height * 0.4f), CornerRadius(1.dp.toPx()))
        val inner = 2 * w
        val fill = (body.width - 2 * inner + w) * (percent.coerceIn(0, 100) / 100f)
        val low = percent < 20
        if (fill > 0f) {
            // Inside the hero the low fill is amber (warn, about 9:1 on the hero); the alert red is
            // under 3:1 on the light hero. The percent stands next to it, so colour is never the only sign.
            val lowColor = if (c.isHero) c.warn else c.alert
            drawRoundRect(
                if (low) lowColor else c.ink, Offset(inner, inner), Size(fill, size.height - 2 * inner), CornerRadius(1.dp.toPx()),
            )
        }
    }
}

/**
 * The connection pill of Home (v0.9): the badge, the ring's name (connected) or the state words, and the battery as
 * a small glyph and its percent while connected. [label] is the visible text; the pill reads out [view]'s description.
 */
@Composable
fun ConnectionPill(view: ConnectionView, label: String, ring: String?, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val c = Rl.colors
    val shape = RoundedCornerShape(RlDimens.pillRadius)
    val description = view.description(ring)
    Row(
        modifier
            .clip(shape)
            .border(RlDimens.border, if (view.connected) c.line else c.ink3, shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            // The visible words stay in the tree; the state is added for screen readers ("Connected", "Not connected").
            .semantics(mergeDescendants = true) { stateDescription = description }
            .padding(start = 5.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        ConnectionBadge(view.kind)
        Text(
            label, style = RlType.secondarySmall, color = if (view.connected) c.ink else c.ink2,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
        )
        view.battery?.let {
            BatteryGlyph(it)
            Text("$it%", style = RlType.secondarySmall, color = c.ink, maxLines = 1, softWrap = false)
        }
    }
}

/** The state as a row: the large badge and its words, for a card's head (Rings hero). [meta] right-aligned text. */
@Composable
fun ConnectionHeader(view: ConnectionView, ring: String?, modifier: Modifier = Modifier, meta: String? = null) {
    val c = Rl.colors
    Row(
        modifier.semantics(mergeDescendants = true) { stateDescription = view.description(ring) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ConnectionBadge(view.kind, size = RlDimens.connectionBadgeLarge)
        Text(view.words, style = RlType.bodyStrong, color = if (view.connected) c.ink else c.ink2, modifier = Modifier.weight(1f))
        if (!meta.isNullOrEmpty()) MonoMeta(meta)
    }
}

/**
 * v0.10: the "no ring data" glyph alone: a ring crossed by one slash, for a small place (a calendar day, a gap line).
 * [description] null = decorative (the words stand next to it).
 */
@Composable
fun NoRingGlyph(modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = Rl.colors.ink3, description: String? = null) {
    Canvas(modifier.then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)) {
        drawRingSlash(center, size.minDimension, color)
    }
}

/**
 * v0.10: the not-connected illustration: a band of the no-data pattern (the crossed ring, repeated, quiet) with one
 * large, clear, greyed ring and a no-connection slash in the middle. The words stand next to it ([description] is read
 * out). It says "no ring data is coming in", not why: not worn, out of reach and switched off look the same to the app.
 */
@Composable
fun NoRingBanner(description: String, modifier: Modifier = Modifier, height: Dp = RlDimens.noRingBanner) {
    val c = Rl.colors
    val shape = RoundedCornerShape(RlDimens.smallCardRadius)
    Canvas(
        modifier.fillMaxWidth().height(height).clip(shape).semantics { contentDescription = description },
    ) {
        drawRoundRect(c.surface2)
        val big = RlDimens.noRingIllustration.toPx().coerceAtMost(size.height * 0.8f)
        // The pattern keeps a clear round place in the middle, so the large glyph stands out from it.
        drawNoData(c.noData, keepClear = center to big * 0.62f, glyphAlpha = c.noDataGlyphAlpha)
        drawRingSlash(center, big, c.ink3, halo = c.surface2)
    }
}

/**
 * v0.10: the sync button at the top right of Home and Rings: the sync arrows in a soft accent disc. The icon shows the
 * state ([SyncButton]): idle arrows; turning arrows while a sync runs; the arrows with a small check when synced today;
 * the arrows with "!" when the last sync failed; grey and off when no ring is connected or the ring is busy. The
 * state is read out ([SyncButton.description]); colour is never the only sign. [onClick] is the same action as the
 * "Sync now" of v0.9 (RingController.sync).
 */
@Composable
fun SyncIconButton(state: dev.ringlab.app.ui.home.SyncButton, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Rl.colors
    val on = state.enabled
    val kind = state.kind
    val spinning = kind == dev.ringlab.app.ui.home.SyncButtonKind.SYNCING
    val turn = if (spinning) {
        val t by androidx.compose.animation.core.rememberInfiniteTransition(label = "sync").animateFloat(
            initialValue = 0f, targetValue = -360f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                androidx.compose.animation.core.tween(1200, easing = androidx.compose.animation.core.LinearEasing),
            ),
            label = "sync",
        )
        t
    } else {
        0f
    }
    // Ready to sync (idle or synced) is a filled blue disc with light arrows, the most visible
    // thing in the header; a running sync is the soft disc with a blue progress ring round it (a still cue, also with
    // animations off); failed is the soft red disc with the warn arrows; off is grey.
    val disc = when (kind) {
        dev.ringlab.app.ui.home.SyncButtonKind.DISABLED -> c.surface2
        dev.ringlab.app.ui.home.SyncButtonKind.FAILED -> c.alertSoft
        dev.ringlab.app.ui.home.SyncButtonKind.SYNCING -> c.accentSoft
        else -> c.accent
    }
    val tint = when (kind) {
        dev.ringlab.app.ui.home.SyncButtonKind.DISABLED -> c.ink3
        dev.ringlab.app.ui.home.SyncButtonKind.FAILED -> c.alert
        dev.ringlab.app.ui.home.SyncButtonKind.SYNCING -> c.accentInk
        else -> c.onAccent
    }
    Box(
        modifier
            .size(RlDimens.touchTarget)
            .clip(CircleShape)
            .clickable(enabled = on, role = Role.Button, onClickLabel = state.description, onClick = onClick)
            .semantics { contentDescription = state.description },
        contentAlignment = Alignment.Center,
    ) {
        if (spinning) {
            // The still sign of a running sync: a three-quarter accent ring round the disc.
            Canvas(Modifier.size(RlDimens.headerButton + 4.dp)) {
                val w = 2.5.dp.toPx()
                drawArc(
                    c.accent, startAngle = -90f, sweepAngle = 270f, useCenter = false,
                    topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w),
                    style = Stroke(w, cap = StrokeCap.Round),
                )
            }
        }
        Box(Modifier.size(if (spinning) RlDimens.headerButton - 4.dp else RlDimens.headerButton).background(disc, CircleShape), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(
                if (kind == dev.ringlab.app.ui.home.SyncButtonKind.FAILED) dev.ringlab.app.design.RlIcons.SyncProblem else dev.ringlab.app.design.RlIcons.Sync,
                contentDescription = null, tint = tint,
                modifier = Modifier.size(24.dp).graphicsLayer { rotationZ = turn },
            )
            if (kind == dev.ringlab.app.ui.home.SyncButtonKind.DONE) {
                // A small check on a halo at the lower right: synced today.
                Box(
                    Modifier.align(Alignment.BottomEnd).size(16.dp).background(c.surface, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    androidx.compose.material3.Icon(dev.ringlab.app.design.RlIcons.Check, contentDescription = null, tint = c.accentInk, modifier = Modifier.size(12.dp))
                }
            }
        }
    }
}
