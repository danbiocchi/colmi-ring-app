package dev.ringlab.app.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.EventRow
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlType
import dev.ringlab.app.ui.TrustMarkKind

/** One choice of a list where exactly one is chosen (the tap action). [below] = e.g. the requirement chips of the action. */
@Composable
fun RadioRow(
    icon: ImageVector?,
    label: String,
    sub: String?,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    divider: Boolean = true,
    below: (@Composable () -> Unit)? = null,
) {
    val c = Rl.colors
    Column(modifier.fillMaxWidth()) {
        if (divider) RlDivider()
        Row(
            Modifier
                .fillMaxWidth()
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
                .heightIn(min = RlDimens.touchTarget)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (icon != null) Icon(icon, contentDescription = null, tint = if (enabled) c.ink2 else c.ink3, modifier = Modifier.size(RlDimens.navIcon))
            Column(Modifier.weight(1f)) {
                Text(
                    label, style = RlType.body.copy(fontWeight = if (selected) FontWeight.W700 else FontWeight.W500),
                    color = if (enabled) c.ink else c.ink3,
                )
                if (!sub.isNullOrEmpty()) Text(sub, style = RlType.secondary, color = c.ink2)
                if (below != null) below()
            }
            Box(
                Modifier.size(20.dp).border(2.dp, if (selected) c.accent else c.ink3, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(10.dp).background(if (selected) c.accent else Color.Transparent, CircleShape)) }
        }
    }
}

/** A setting with a switch. The whole row toggles. */
@Composable
fun SwitchRow(
    title: String,
    sub: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    divider: Boolean = false,
) {
    val c = Rl.colors
    Column(modifier.fillMaxWidth()) {
        if (divider) RlDivider()
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
                .heightIn(min = RlDimens.buttonMedium)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = RlType.bodyStrong, color = if (enabled) c.ink else c.ink3)
                if (!sub.isNullOrEmpty()) Text(sub, style = RlType.secondary, color = c.ink2)
            }
            // The row is the toggle; the switch only shows the state.
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
    }
}

/**
 * One requirement of a checklist. Met: a solid mark and "ok". Not met: the dashed mark and the action that fixes it
 * ([primary] = the accent button, otherwise outlined).
 */
@Composable
fun ChecklistRow(
    met: Boolean,
    title: String,
    sub: String?,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    primary: Boolean = true,
    divider: Boolean = true,
) {
    val c = Rl.colors
    Column(modifier.fillMaxWidth()) {
        if (divider) RlDivider()
        Row(
            Modifier.fillMaxWidth().heightIn(min = if (met) RlDimens.touchTarget else RlDimens.buttonLarge).padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TrustMark(if (met) TrustMarkKind.SOLID else TrustMarkKind.DASHED)
            Column(Modifier.weight(1f)) {
                Text(title, style = if (met) RlType.body else RlType.bodyStrong, color = if (met) c.ink2 else c.ink)
                if (!sub.isNullOrEmpty()) Text(sub, style = RlType.secondary, color = c.ink2)
            }
            when {
                met -> MonoMeta("ok")
                actionLabel != null && onAction != null ->
                    if (primary) PrimaryButton(actionLabel, onAction) else OutlineButton(actionLabel, onAction)
            }
        }
    }
}

/** A two-column table of events: the time in mono, then what happened. Quiet rows (ignored taps) are secondary. */
@Composable
fun EventLogTable(rows: List<EventRow>, modifier: Modifier = Modifier) {
    val c = Rl.colors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(row.time, style = RlType.monoMeta, color = c.ink2, modifier = Modifier.widthIn(min = 44.dp))
                Text(row.text, style = RlType.secondary, color = if (row.quiet) c.ink2 else c.ink, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** One line of a [LabelValueRows] block: the label before the first ": ", the value after it; no ": " = [label] null. */
data class LabelValue(val label: String?, val value: String)

/** Splits a line at the first ": " into a label and a value. A line without ": " is kept whole. */
fun splitLabelValue(line: String): LabelValue {
    val i = line.indexOf(": ")
    if (i <= 0) return LabelValue(null, line.trim())
    return LabelValue(line.substring(0, i).trim(), line.substring(i + 2).trim())
}

/**
 * Lines as label/value rows: the label in secondary ink2, the value in body ink on the line below. A line
 * without ": " shows as it is. Nothing of a line is dropped: label + ": " + value is the line.
 */
@Composable
fun LabelValueRows(lines: List<String>, modifier: Modifier = Modifier) {
    val c = Rl.colors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (line in lines) {
            val lv = splitLabelValue(line)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (lv.label != null) Text(lv.label, style = RlType.secondary, color = c.ink2)
                // The rough mark stays on its value's line ("min) ○" never leaves "○" alone on the next line).
                Text(keepMarkWithValue(lv.value), style = RlType.body, color = c.ink)
            }
        }
    }
}

/** A no-break space before each " ○", so the hollow mark wraps with the value it belongs to. Display only. */
fun keepMarkWithValue(text: String): String = text.replace(" ○", "\u00A0○")
