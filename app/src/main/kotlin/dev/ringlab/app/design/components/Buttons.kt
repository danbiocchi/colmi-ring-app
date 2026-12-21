package dev.ringlab.app.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType

private val Pill = RoundedCornerShape(RlDimens.pillRadius)

/** The accent pill button. Heights of the design: 44 (rows), 48, 52 (the one main action of a screen). */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = RlDimens.buttonSmall,
    icon: ImageVector? = null,
) {
    val c = Rl.colors
    val fg = if (enabled) c.onAccent else c.ink3
    Row(
        modifier
            .clip(Pill)
            .background(if (enabled) c.accent else c.surface2)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = height)
            .padding(horizontal = if (height > RlDimens.buttonSmall) 22.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        Text(text, style = if (height > RlDimens.buttonSmall) RlType.buttonLarge else RlType.button, color = fg, maxLines = 1)
    }
}

/** The outlined pill button (an ink border): the second action next to a primary one. */
@Composable
fun OutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = RlDimens.buttonSmall,
    icon: ImageVector? = null,
) {
    val c = Rl.colors
    val fg = if (enabled) c.ink else c.ink3
    Row(
        modifier
            .clip(Pill)
            // Inside a hero the outline is the hero's line colour.
            .border(RlDimens.border, if (enabled && !c.isHero) c.ink else c.line, Pill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = height)
            .padding(horizontal = if (height > RlDimens.buttonSmall) 22.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        Text(text, style = if (height > RlDimens.buttonSmall) RlType.buttonLarge else RlType.button, color = fg, maxLines = 1)
    }
}

/** A text link in the accent colour ("Day detail →"). The arrow is part of [text]. */
@Composable
fun TextLink(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color? = null,
) {
    val c = Rl.colors
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = RlDimens.touchTarget)
            .padding(horizontal = 2.dp),
        contentAlignment = Alignment.CenterStart,
    ) { Text(text, style = RlType.chip, color = if (enabled) color ?: c.accentInk else c.ink3) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceChips(
    options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier,
    padH: Dp, padV: Dp, small: Boolean,
) {
    val c = Rl.colors
    // Chips wrap (FlowRow) instead of running off the edge at a large font; 8 dp gaps.
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier
                    .minimumInteractiveComponentSize()
                    .clip(Pill)
                    .background(if (on) c.ink else Color.Transparent)
                    .border(RlDimens.border, if (on) c.ink else c.line, Pill)
                    .selectable(selected = on, role = Role.Tab, onClick = { onSelect(i) })
                    .padding(horizontal = padH, vertical = padV),
                contentAlignment = Alignment.Center,
            ) { Text(label, style = if (small) RlType.chipSmall else RlType.chip, color = if (on) c.bg else c.ink2, maxLines = 1) }
        }
    }
}

/** Section chips (Calendar · Trends · Activation · Tags): the selected one is filled with ink. */
@Composable
fun FilterChips(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    ChoiceChips(options, selected, onSelect, modifier, RlDimens.chipPadH, RlDimens.chipPadV, small = false)
}

/**
 * The Health sections (Calendar · Trends · Activation · Tags) as one segmented control
 * that always fits one row: four equal segments over the full width, the selected one filled with ink. At a large
 * font a label that would not fit shrinks a little (never under 12 sp) instead of wrapping the row. Same choices
 * and the same callback as [FilterChips]; each segment is a Tab with its selected state.
 */
@Composable
fun SegmentedTabs(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = Rl.colors
    Row(
        modifier
            .fillMaxWidth()
            .clip(Pill)
            .border(RlDimens.border, c.line, Pill)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = RlDimens.touchTarget)
                    .clip(Pill)
                    .background(if (on) c.ink else Color.Transparent)
                    .selectable(selected = on, role = Role.Tab, onClick = { onSelect(i) })
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    style = RlType.chip.copy(color = if (on) c.bg else c.ink2, textAlign = TextAlign.Center),
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = RlType.chip.fontSize, stepSize = TextUnit(0.5f, TextUnitType.Sp)),
                )
            }
        }
    }
}

/** Range chips of a chart (4 weeks · 3 months · 1 year). */
@Composable
fun RangeChips(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    ChoiceChips(options, selected, onSelect, modifier, 11.dp, 6.dp, small = true)
}

/**
 * A tag of a night. [on] = the night carries it: filled with ink, with a check, so the state does not rest on the
 * fill alone. [small] = the pill inside the unusual-for-you note.
 */
@Composable
fun TagChip(
    label: String, on: Boolean, onToggle: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    small: Boolean = false,
    /** The chip whose value field is open: a 2 dp accent outline. */
    editing: Boolean = false,
) {
    val c = Rl.colors
    val fg = if (on) c.bg else if (enabled) c.ink2 else c.ink3
    Row(
        modifier
            .minimumInteractiveComponentSize()
            .clip(Pill)
            .background(if (on) c.ink else Color.Transparent)
            .border(if (editing) 2.dp else RlDimens.border, if (on) c.ink else if (editing) c.accent else c.ink3, Pill)
            .toggleable(value = on, enabled = enabled, role = Role.Checkbox, onValueChange = onToggle)
            .padding(
                horizontal = if (small) 10.dp else RlDimens.tagChipPadH,
                vertical = if (small) 6.dp else RlDimens.tagChipPadV,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (on && !small) Icon(RlIcons.Check, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
        Text(label, style = if (small) RlType.chipSmall else RlType.chip, color = fg, maxLines = 1)
    }
}

/** A small ink-outlined pill that does something ("+ Add tag" inside the unusual-for-you note). */
@Composable
fun SmallPill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Rl.colors
    Box(
        modifier
            .minimumInteractiveComponentSize()
            .clip(Pill)
            .border(RlDimens.border, c.ink, Pill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = RlType.chipSmall, color = c.ink, maxLines = 1) }
}

/** Felt stress 1 to 5 as five round digits, each at least 44 dp. [selected] null = not set; tapping the set one clears it. */
@Composable
fun StressDigits(selected: Int?, onSelect: (Int?) -> Unit, modifier: Modifier = Modifier, range: IntRange = 1..5) {
    val c = Rl.colors
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (n in range) {
            val on = n == selected
            Box(
                Modifier
                    .size(RlDimens.touchTarget)
                    .clip(CircleShape)
                    .background(if (on) c.ink else Color.Transparent)
                    .border(RlDimens.border, if (on) c.ink else c.ink3, CircleShape)
                    .selectable(selected = on, role = Role.RadioButton, onClick = { onSelect(if (on) null else n) }),
                contentAlignment = Alignment.Center,
            ) { Text(n.toString(), style = RlType.titleCardSmall, color = if (on) c.bg else c.ink2) }
        }
    }
}
