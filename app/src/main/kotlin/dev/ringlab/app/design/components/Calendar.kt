package dev.ringlab.app.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ringlab.app.design.CalendarCell
import dev.ringlab.app.design.CalendarCellKind
import dev.ringlab.app.design.CalendarLegendItem
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlColors
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlType
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import java.time.LocalDate

private class CellLook(val fill: Color, val edge: Color, val edgeWidth: Dp, val text: Color, val noData: Boolean = false)

private fun look(kind: CalendarCellKind, c: RlColors): CellLook = when (kind) {
    // Cell borders need 3:1 against the page; `line` is 1.3:1, so plain cells take ink3.
    CalendarCellKind.PLAIN, CalendarCellKind.LEARNING -> CellLook(c.surface, c.ink3, 1.dp, c.ink)
    // The warn fill alone is too pale against the page; a 1 dp warnInk border carries the edge.
    CalendarCellKind.YELLOW -> CellLook(c.warn, c.warnInk, 1.dp, c.onWarn)
    // Red never stands alone: it carries an ink border and its number.
    CalendarCellKind.RED -> CellLook(c.alert, c.ink, 2.dp, c.onAlert)
    CalendarCellKind.ANNOTATED -> CellLook(c.surface, c.ink2, 1.5.dp, c.ink)
    // v0.10: no data is a quiet cell with the ring-with-slash glyph under its number (the no-data pattern repeats
    // across the no-data days); no outline, no hatch.
    CalendarCellKind.NO_DATA -> CellLook(Color.Transparent, Color.Transparent, 0.dp, c.ink2, noData = true)
    CalendarCellKind.FUTURE -> CellLook(Color.Transparent, Color.Transparent, 1.dp, c.ink3)
}

/**
 * The calendar of nights: seven columns, Monday first; [cells] in date order starting on a Monday. A night without
 * data shows the crossed ring (v0.10), a learning night shows a dot, a day still to come is blank. The selected day gets an accent ring.
 */
@Composable
fun CalendarGrid(
    cells: List<CalendarCell>,
    selected: LocalDate?,
    onSelect: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    weekdays: List<String> = listOf("M", "T", "W", "T", "F", "S", "S"),
) {
    val c = Rl.colors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(RlDimens.calendarGap)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(RlDimens.calendarGap)) {
            for (d in weekdays) {
                Text(d, style = RlType.monoAxis, color = c.ink2, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            }
        }
        for (week in cells.chunked(7)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(RlDimens.calendarGap)) {
                for (cell in week) {
                    CalendarCellBox(cell, cell.day == selected, onSelect, Modifier.weight(1f))
                }
                repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun CalendarCellBox(cell: CalendarCell, selected: Boolean, onSelect: (LocalDate) -> Unit, modifier: Modifier) {
    val c = Rl.colors
    val l = look(cell.kind, c)
    val shape = RoundedCornerShape(RlDimens.calendarCellRadius)
    Box(
        modifier
            .aspectRatio(1f)
            // The selected ring is drawn outside the cell, inside the grid gap: the cell keeps its size.
            .then(
                if (selected) {
                    Modifier.drawBehind {
                        val out = 2.dp.toPx()
                        val w = 2.dp.toPx()
                        val grow = out + w / 2
                        drawRoundRect(
                            c.accent, topLeft = Offset(-grow, -grow), size = Size(size.width + 2 * grow, size.height + 2 * grow),
                            cornerRadius = CornerRadius((RlDimens.calendarCellRadius + 3.dp).toPx()), style = Stroke(w),
                        )
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .clip(shape)
                .background(l.fill)
                // v0.10: a quiet tint and the crossed ring instead of the dotted outline; the day number stays clear.
                .then(if (l.noData) Modifier.background(c.noData.copy(alpha = 0.08f)) else Modifier.border(l.edgeWidth, l.edge, shape))
                .then(
                    if (cell.kind != CalendarCellKind.FUTURE) {
                        Modifier.selectable(selected = selected, role = Role.Button, onClick = { onSelect(cell.day) })
                    } else {
                        Modifier
                    },
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // A label with its month ("1 Dec") shrinks a little at a large font (never under 12 sp)
            // and keeps 4 dp from the cell edge (the border is up to 2 dp), instead of touching it. Other labels keep
            // their size.
            BasicText(
                cell.label,
                modifier = Modifier.padding(horizontal = 4.dp),
                style = RlType.calendarDay.copy(color = l.text, textAlign = TextAlign.Center),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = 12.sp, maxFontSize = RlType.calendarDay.fontSize, stepSize = TextUnit(0.5f, TextUnitType.Sp),
                ),
            )
            if (cell.kind == CalendarCellKind.LEARNING && cell.sub.isEmpty()) {
                // C-1: a learning night is a 4 dp ink2 dot, not a typed middle dot.
                Box(Modifier.padding(top = 3.dp).size(4.dp).background(c.ink2, androidx.compose.foundation.shape.CircleShape))
            } else if (l.noData && cell.sub.isEmpty()) {
                // v0.10: the crossed ring: no ring data on this night (worn or not, the app cannot always tell).
                // Read out with the day ("8, No ring data here"); the cell merges its children.
                NoRingGlyph(Modifier.padding(top = 2.dp).size(12.dp), color = c.ink3, description = dev.ringlab.app.ui.TrustModel.NO_RING_DATA_WORDS)
            } else if (cell.sub.isNotEmpty()) {
                Text(cell.sub, style = RlType.monoBadge, color = l.text, maxLines = 1, softWrap = false)
            }
        }
    }
}

/**
 * The legend under the calendar (C-2): one item per line, an 18 dp sample cell and its words at 12 sp or more. The
 * words come from the screen model.
 */
@Composable
fun CalendarLegend(items: List<CalendarLegendItem>, modifier: Modifier = Modifier) {
    val c = Rl.colors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (item in items) {
            val l = look(item.kind, c)
            val shape = RoundedCornerShape(4.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier
                        .size(width = 30.dp, height = 18.dp)
                        .clip(shape)
                        .background(l.fill)
                        .then(
                            if (l.noData) Modifier.noData(c.noData, 4.dp, c.noDataGlyphAlpha)
                            else Modifier.border(if (l.edgeWidth > 1.5.dp) 1.5.dp else l.edgeWidth, l.edge, shape),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (l.noData) {
                        Unit
                    } else if (item.kind == CalendarCellKind.LEARNING && item.sample.isEmpty()) {
                        Box(Modifier.size(4.dp).background(c.ink2, androidx.compose.foundation.shape.CircleShape))
                    } else if (item.sample.isNotEmpty()) {
                        Text(item.sample, style = RlType.calendarLegend, color = l.text, maxLines = 1, softWrap = false)
                    }
                }
                Text(item.text, style = RlType.secondary, color = c.ink2, modifier = Modifier.weight(1f))
            }
        }
    }
}
