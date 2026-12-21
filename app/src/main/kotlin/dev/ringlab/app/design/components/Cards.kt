package dev.ringlab.app.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ringlab.app.design.HeroScope
import dev.ringlab.app.design.NoteKind
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType

private val CardPadding = PaddingValues(horizontal = RlDimens.cardPadH, vertical = RlDimens.cardPadV)

/** The dark hero card. Everything inside draws with the hero colour scope (ink = light, accent = glow). */
@Composable
fun HeroCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    spacing: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val hero = Rl.colors.hero
    val shape = RoundedCornerShape(RlDimens.heroRadius)
    HeroScope {
        Column(
            modifier
                .fillMaxWidth()
                .shadow(RlDimens.heroShadow, shape, clip = false, ambientColor = hero, spotColor = hero)
                .clip(shape)
                .background(hero)
                .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
                .padding(
                    start = RlDimens.heroPadH, end = RlDimens.heroPadH,
                    top = RlDimens.heroPadTop, bottom = RlDimens.heroPadBottom,
                ),
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content,
        )
    }
}

/** The standard card: surface, a 1 dp line border, radius 16. */
@Composable
fun RlCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    padding: PaddingValues = CardPadding,
    spacing: Dp = 7.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(RlDimens.cardRadius)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Rl.colors.surface)
            .border(RlDimens.border, Rl.colors.line, shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/** A quiet card without a border (the sync card). */
@Composable
fun QuietCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(RlDimens.cardRadius)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Rl.colors.surface2)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = RlDimens.cardPadH, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

/**
 * A note that may use colour: a risk (WARN) or a failure (ALERT). The colour never stands alone:
 * the border, an icon and a short [title] carry the meaning too. Text inside uses ink or ink2 only.
 */
@Composable
fun NoteCard(
    kind: NoteKind,
    modifier: Modifier = Modifier,
    title: String? = null,
    /**
     * A note whose own text is its head (no separate title): drawn next to the icon in strong
     * text, so the icon shows without a title that would only repeat the note.
     */
    head: String? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val c = Rl.colors
    val shape = RoundedCornerShape(RlDimens.cardRadius)
    val (fill, edge, width) = when (kind) {
        NoteKind.WARN -> Triple(c.warnSoft, c.warnInk, RlDimens.border)
        NoteKind.ALERT -> Triple(c.alertSoft, c.alert, RlDimens.alertBorder)
    }
    Column(
        modifier.fillMaxWidth().clip(shape).background(fill).border(width, edge, shape).padding(CardPadding),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        val top = title ?: head
        if (top != null) {
            Row(
                verticalAlignment = if (title != null) Alignment.CenterVertically else Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    if (kind == NoteKind.ALERT) RlIcons.Error else RlIcons.Warn, contentDescription = null,
                    tint = if (kind == NoteKind.ALERT) c.alert else c.warnInk,
                    modifier = Modifier.size(20.dp).then(if (title != null) Modifier else Modifier.padding(top = 1.dp)),
                )
                Text(top, style = RlType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
            }
        }
        content()
    }
}

/**
 * A dashed card means "made up or filled in": the vendor's figures, a greyed value. Empty states,
 * status and other rings use a plain or quiet card. [fill]: surface2 for a greyed value, else the surface.
 */
@Composable
fun DashedCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    fill: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(RlDimens.cardRadius)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .then(if (fill != null) Modifier.background(fill) else Modifier)
            .dashedBorder(Rl.colors.ink3, RlDimens.border, RlDimens.cardRadius)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(CardPadding),
        verticalArrangement = Arrangement.spacedBy(7.dp),
        content = content,
    )
}

/** A small card that opens another screen: title, one line under it, a chevron. [dashed] = a stored, not connected thing. */
@Composable
fun LinkRow(
    title: String,
    sub: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    dashed: Boolean = false,
    mono: Boolean = false,
    /** A machine id (an address) on its own mono line under the sub. */
    monoLine: String? = null,
    /** v0.13: false = greyed, cannot be tapped, no chevron (a ring not used on this phone). */
    enabled: Boolean = true,
) {
    val c = Rl.colors
    val shape = RoundedCornerShape(RlDimens.smallCardRadius)
    val ink = if (enabled) c.ink else c.ink3
    val ink2 = if (enabled) c.ink2 else c.ink3
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .then(
                if (dashed) Modifier.dashedBorder(c.ink3, RlDimens.border, RlDimens.smallCardRadius)
                else Modifier.background(c.surface).border(RlDimens.border, c.line, shape),
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = RlDimens.touchTarget)
            .padding(horizontal = RlDimens.smallCardPadH, vertical = RlDimens.smallCardPadV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = ink2, modifier = Modifier.size(RlDimens.navIcon))
        // A stored, not connected thing carries the hollow dot of the design.
        else if (dashed) PulseDot(active = false, modifier = Modifier.size(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = RlType.bodyStrong, color = ink)
            if (!sub.isNullOrEmpty()) {
                Text(sub, style = if (mono) RlType.monoMeta else RlType.secondary, color = ink2)
            }
            if (!monoLine.isNullOrEmpty()) Text(monoLine, style = RlType.monoMeta, color = ink2)
        }
        if (enabled) Icon(RlIcons.ChevronRight, contentDescription = null, tint = c.ink2, modifier = Modifier.size(RlDimens.chevron))
    }
}

/** A 1 dp divider in the line colour. */
@Composable
fun RlDivider(modifier: Modifier = Modifier, color: Color = Rl.colors.line) {
    Box(modifier.fillMaxWidth().height(RlDimens.border).background(color))
}

/** One row inside a card, with a divider above it (rows are separated by lines, never by boxes). */
@Composable
fun CardRow(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    divider: Boolean = true,
    minHeight: Dp = RlDimens.touchTarget,
    content: @Composable RowScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        if (divider) RlDivider()
        Row(
            Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
                .heightIn(min = minHeight)
                .padding(vertical = RlDimens.rowPadV),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

/** A row that opens something: title, optional line under it, optional value at the right, a chevron. */
@Composable
fun NavRow(
    title: String,
    sub: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    value: String? = null,
    divider: Boolean = true,
) {
    val c = Rl.colors
    CardRow(modifier, onClick = onClick, divider = divider) {
        Column(Modifier.weight(1f)) {
            Text(title, style = RlType.bodyStrong, color = c.ink)
            if (!sub.isNullOrEmpty()) Text(sub, style = RlType.secondary, color = c.ink2)
        }
        if (!value.isNullOrEmpty()) MonoMeta(value)
        Icon(RlIcons.ChevronRight, contentDescription = null, tint = c.ink2, modifier = Modifier.size(RlDimens.chevron))
    }
}

/** The mono overline of a card ("LAST NIGHT"): upper case, one line, 4 words at most. */
@Composable
fun Overline(text: String, modifier: Modifier = Modifier, color: Color = Rl.colors.ink2) {
    Text(text.uppercase(), modifier = modifier, style = RlType.monoLabel, color = color, maxLines = 1, softWrap = false)
}

/** A mono count or time ("9 of 14 nights"). */
@Composable
fun MonoMeta(text: String, modifier: Modifier = Modifier, color: Color = Rl.colors.ink2) {
    Text(text, modifier = modifier, style = RlType.monoMeta, color = color)
}

/**
 * Mono text for packets, reports, raw rows and the log: lines never wrap; the whole block scrolls
 * sideways as one, so columns stay lined up. While more text lies past the right edge, the edge fades out
 * so a cut line never looks complete. Pass all lines of a list as one block, not one block per line.
 */
@Composable
fun MonoBlock(text: String, modifier: Modifier = Modifier, color: Color = Rl.colors.ink) {
    MonoBlock(androidx.compose.ui.text.AnnotatedString(text), modifier, color)
}

/**
 * One machine line (a log line, a raw row) that wraps instead of running off the screen: the lines after
 * the first are indented, so each entry still reads as one line. Used one per lazy item, so long lists stay lazy.
 */
@Composable
fun MonoLine(text: String, modifier: Modifier = Modifier, color: Color = Rl.colors.ink, struck: Boolean = false) {
    Text(
        text, modifier = modifier.fillMaxWidth(), color = color, softWrap = true,
        style = RlType.monoBlock.copy(
            textIndent = androidx.compose.ui.text.style.TextIndent(restLine = 16.sp),
            // v0.9: a greyed raw row is struck through (it no longer starts with "~", which now marks an estimate).
            textDecoration = if (struck) androidx.compose.ui.text.style.TextDecoration.LineThrough else null,
        ),
    )
}

/** [MonoBlock] with styled spans (the Data raw rows: grade X rows greyed inside one block). */
@Composable
fun MonoBlock(text: androidx.compose.ui.text.AnnotatedString, modifier: Modifier = Modifier, color: Color = Rl.colors.ink) {
    // v0.13.1: long lines wrap instead of scrolling sideways, so a sideways swipe anywhere changes the tab, also over
    // this element. The tab swipe claims sideways drags before any child.
    Box(modifier.fillMaxWidth()) {
        Text(text, style = RlType.monoBlock, color = color, softWrap = true)
    }
}

/** Secondary text under a value: sans 14, ink2. */
@Composable
fun Secondary(text: String, modifier: Modifier = Modifier, color: Color = Rl.colors.ink2) {
    Text(text, modifier = modifier, style = RlType.secondary, color = color)
}

/** A meta line (a count, a time, a pill): sans 13, ink2. */
@Composable
fun Meta(text: String, modifier: Modifier = Modifier, color: Color = Rl.colors.ink2) {
    Text(text, modifier = modifier, style = RlType.secondarySmall, color = color)
}
