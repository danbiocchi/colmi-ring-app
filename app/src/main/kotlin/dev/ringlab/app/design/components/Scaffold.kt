package dev.ringlab.app.design.components

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import dev.ringlab.app.design.RlGeometry
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.nav.Tab

/**
 * One screen: the title row (a tab title, or a back arrow and a detail title when [onBack] is given), [actions] at
 * the right of the title, then the cards 12 dp apart. System-bar insets and the dock belong to the shell; the content
 * keeps [LocalDockClearance] free at its end.
 * [scroll] false = the content scrolls itself (a lazy list).
 */
@Composable
fun RlScaffold(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    scroll: Boolean = true,
    /** False: the title keeps its natural width and [actions] get what is left (Home: the date is never squeezed). */
    titleFills: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Rl.colors
    // The content is at most 600 dp wide and centred; the side padding grows to 24 dp on a wide window.
    BoxWithConstraints(modifier.fillMaxSize().background(c.bg), contentAlignment = Alignment.TopCenter) {
    val padH = if (maxWidth >= RlDimens.contentMaxWidth) RlDimens.screenPadHWide else RlDimens.screenPadH
    Column(Modifier.widthIn(max = RlDimens.contentMaxWidth + padH * 2).fillMaxSize()) {
        // No title and no back arrow (the first run draws its own header in the content): only the top padding.
        if (title.isEmpty() && onBack == null) Spacer(Modifier.height(RlDimens.titlePadTop)) else Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    // The 44 dp touch box starts at 6 dp so the 24 dp arrow sits at 16 dp and the title at 52 dp.
                    // On a wide window the title row moves in with the cards (same offset as on a phone).
                    start = (if (onBack != null) 6.dp else RlDimens.titlePadH) + (padH - RlDimens.screenPadH),
                    end = RlDimens.titlePadH + (padH - RlDimens.screenPadH),
                    top = RlDimens.titlePadTop, bottom = if (onBack != null) 12.dp else RlDimens.titlePadBottom,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (onBack != null) 2.dp else 8.dp),
        ) {
            if (onBack != null) {
                Box(
                    Modifier.size(RlDimens.touchTarget).clip(CircleShape).clickable(role = Role.Button, onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) { Icon(RlIcons.Back, contentDescription = "Back", tint = c.ink, modifier = Modifier.size(24.dp)) }
            }
            Text(
                title,
                style = if (onBack != null) RlType.titleDetail else RlType.titleScreen,
                color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = if (titleFills) Modifier.weight(1f) else Modifier,
            )
            actions()
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                // v0.10: on a tab screen the last card stays clear of the floating dock (LocalDockClearance).
                .padding(start = padH, end = padH, bottom = RlDimens.screenPadBottom + LocalDockClearance.current),
            verticalArrangement = Arrangement.spacedBy(RlDimens.cardGap),
            content = content,
        )
    }
    }
}

/**
 * v0.10: the bottom space a tab screen's scrolling content keeps free under the floating dock (its height, its margin,
 * the gesture bar and a small gap), so the last item can always scroll fully above the dock. 0 on a pushed screen.
 * Provided by [RlDockFrame]; [RlScaffold] adds it to its bottom padding.
 */
val LocalDockClearance = compositionLocalOf { 0.dp }

/**
 * v0.10: the frame of the floating dock. [content] fills the whole window and scrolls under the dock; the dock floats
 * over it, inset from the screen edges by [RlDimens.dockMarginH] and [RlDimens.dockMarginBottom] above [dockInsets]
 * (the gesture bar), at most [RlDimens.dockMaxWidth] wide and centred (the fold). The content gets
 * [LocalDockClearance] so nothing ends up hidden behind the dock. [docked] false: no dock and no clearance.
 */
@Composable
fun RlDockFrame(
    docked: Boolean,
    dock: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dockInsets: WindowInsets = WindowInsets(0, 0, 0, 0),
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    var dockPx by remember { mutableIntStateOf(0) }
    val systemBottom = with(density) { dockInsets.getBottom(density).toDp() }
    // Before the dock was measured once, its least height stands in, so the first frame is never short.
    val dockHeight = if (dockPx > 0) with(density) { dockPx.toDp() } else RlDimens.dockMinHeight
    val clearance = RlGeometry.dockClearance(
        dockHeight.value, RlDimens.dockMarginBottom.value, systemBottom.value, RlDimens.dockGap.value, docked,
    ).dp
    Box(modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalDockClearance provides clearance) { content() }
        if (docked) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(dockInsets)
                    .padding(start = RlDimens.dockMarginH, end = RlDimens.dockMarginH, bottom = RlDimens.dockMarginBottom)
                    .widthIn(max = RlDimens.dockMaxWidth)
                    .fillMaxWidth()
                    .onSizeChanged { dockPx = it.height },
            ) { dock() }
        }
    }
}

/**
 * The five-tab dock (v0.10, a "floating app dock"): a fully rounded, slightly translucent pill with a soft
 * shadow, floating above the content. Each tab is its icon with a short label under it; the selected tab is tinted in
 * the accent blue (icon and label, the label bold), with no filled blob behind it. Same five tabs, same order, same
 * labels for screen readers (each tab is a selectable Tab with its label).
 */
@Composable
fun RlBottomBar(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier, tabs: List<Tab> = Tab.entries) {
    val c = Rl.colors
    val shape = RoundedCornerShape(percent = 50)
    Row(
        modifier
            .fillMaxWidth()
            .drawBehind {
                // A soft shadow drawn by hand (layers of a faint dark edge), so it shows the same on every device and
                // in the offline shots; the dock's line border carries the edge in the dark theme.
                val r = size.height / 2
                for (i in 1..8) {
                    val grow = i * 1.dp.toPx()
                    drawRoundRect(
                        Color.Black.copy(alpha = if (c.isDark) 0.05f else 0.018f),
                        topLeft = Offset(-grow, -grow + 2.dp.toPx()),
                        size = Size(size.width + 2 * grow, size.height + 2 * grow),
                        cornerRadius = CornerRadius(r + grow),
                    )
                }
            }
            .clip(shape)
            .background(c.surface.copy(alpha = DOCK_ALPHA))
            .border(RlDimens.border, c.line, shape)
            .heightIn(min = RlDimens.dockMinHeight)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (tab in tabs) {
            val on = tab == selected
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(percent = 50))
                    .selectable(selected = on, role = Role.Tab, onClick = { onSelect(tab) })
                    .heightIn(min = RlDimens.touchTarget)
                    .padding(vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
            ) {
                Icon(
                    RlIcons.of(tab), contentDescription = null,
                    tint = if (on) c.accent else c.ink2, modifier = Modifier.size(RlDimens.navIcon + 2.dp),
                )
                Text(
                    tab.label, style = if (on) RlType.navLabelSelected else RlType.navLabel,
                    color = if (on) c.accentInk else c.ink2, maxLines = 1, softWrap = false,
                )
            }
        }
    }
}

/** How much of the content shows through the dock (a little: the words on it stay readable). */
private const val DOCK_ALPHA = 0.94f

/**
 * The connection pill of Home ("R09 connected · 62%"). Connected: a pulsing accent dot on a surface pill. Not
 * connected: no fill, a hollow dot and a dashed outline, so the state does not rest on colour.
 */
@Composable
fun StatusPill(text: String, connected: Boolean, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val c = Rl.colors
    val shape = RoundedCornerShape(RlDimens.pillRadius)
    Row(
        modifier
            .clip(shape)
            .then(
                // Dashed means "made up or filled in", so a not-connected pill has a plain outline.
                if (connected) Modifier.background(c.surface).border(RlDimens.border, c.line, shape)
                else Modifier.border(RlDimens.border, c.ink3, shape),
            )
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        PulseDot(active = connected)
        // Sans 13, so the pill reads as words; the caller drops the ring name when it is tight.
        Text(text, style = RlType.secondarySmall, color = if (connected) c.ink else c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * An 8 dp dot. [active]: filled accent with a slow pulse ring. Not active: a struck-out circle, so it never reads as
 * the hollow trust mark.
 */
@Composable
fun PulseDot(active: Boolean, modifier: Modifier = Modifier) {
    val c = Rl.colors
    if (!active) {
        Canvas(modifier.size(8.dp)) {
            val w = 1.5.dp.toPx()
            val r = size.minDimension / 2 - w / 2
            drawCircle(c.ink2, r, style = Stroke(w))
            val d = r * 0.7071f
            drawLine(c.ink2, center + Offset(-d, d), center + Offset(d, -d), strokeWidth = w)
        }
        return
    }
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearOutSlowInEasing), RepeatMode.Restart),
        label = "pulse",
    )
    // The ring is drawn outside the 8 dp box, as the design's box-shadow pulse is.
    Canvas(modifier.size(8.dp)) {
        val r = size.minDimension / 2
        val t = (pulse / 0.7f).coerceAtMost(1f)
        val ring = 7.dp.toPx() * t
        if (t < 1f) drawCircle(c.accent.copy(alpha = (1f - t) * 0.6f), r + ring / 2, style = Stroke(ring.coerceAtLeast(0.1f)))
        drawCircle(c.accent, r)
    }
}
