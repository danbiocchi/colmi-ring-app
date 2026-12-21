package dev.ringlab.app.screens.health

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.CalendarGrid
import dev.ringlab.app.design.components.CalendarLegend
import dev.ringlab.app.design.components.EmptyStateCard
import dev.ringlab.app.design.components.LearningCard
import dev.ringlab.app.design.components.LinkRow
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlDivider
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.rememberModelRead
import dev.ringlab.app.ui.ModelRead
import dev.ringlab.app.ui.nights.ActivationModel
import dev.ringlab.app.nav.HealthSection
import dev.ringlab.app.design.components.LockedCard
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.ValidationBadge
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.nights.CalendarModel
import androidx.compose.foundation.layout.PaddingValues
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.components.LockedRow
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.design.components.TextLink
import java.time.LocalDate

/**
 * Health, Calendar chip. Content only: HealthScreen provides the title and the chips. The last five weeks,
 * Monday first; colours only once the calendar gate has passed, a learning card until then. A night without data
 * shows the no-data pattern (crossed rings, v0.10). Tap a day, then its row, for the day detail.
 */
private const val OVERLINE = "Unusual nights"

@Composable
fun CalendarTab(c: RingController, nav: Nav) {
    val read by rememberModelRead(c) { CalendarModel.build(it) }
    val m = read.value
    if (m == null) {
        when {
            // One overline for every state of this chip.
            read.failed -> EmptyStateCard(OVERLINE, ModelRead.FAILED, ModelRead.FAILED_HINT)
            read.pending -> EmptyStateCard(OVERLINE, "Reading the stored nights…", null)
            else -> EmptyStateCard(OVERLINE, HomeTexts.NO_RING, "Pick one on the Rings tab, then sync.")
        }
        return
    }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = picked?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.takeIf { it in m.days } ?: m.initial

    m.learning?.let { LearningCard(it.title, it.have, it.need, it.body, overline = OVERLINE) }
    // The same overline heads the grid in every state; with the learning card it is that card's.
    if (m.learning == null) Overline(OVERLINE, Modifier.padding(horizontal = 2.dp))
    // The grid and its legend stand on the background, not in a card, so the cells keep the full width.
    CalendarGrid(m.cells, selected, onSelect = { picked = it.toString() }, modifier = Modifier.padding(horizontal = 2.dp))
    CalendarLegend(m.legend, Modifier.padding(horizontal = 2.dp))
    m.days[selected]?.let { day ->
        // While the learning card stands above, it already gives "0 of 30 nights"; the day row
        // does not say "learning" a third time.
        val sub = day.sub?.takeUnless { m.learning != null && it.startsWith(CalendarModel.LEARNING_LINE) }
        LinkRow(day.title, sub, onClick = { nav.go(Dest.DayDetail(day.day)) })
    }
    // The "Body activation" card: locked on this ring, so it shows no number and opens the Activation chip.
    // The lock in the need/have form (need and have, the same need text as Activation); what it would be is
    // behind "Why?".
    val activation = ActivationModel.of(c.health)
    RlCard(onClick = { nav.go(Dest.Health(HealthSection.ACTIVATION)) }, padding = PaddingValues(horizontal = RlDimens.cardPadH, vertical = 4.dp), spacing = 0.dp) {
        LockedRow(ActivationModel.OVERLINE, activation.lockLine)
        ShortWithWhy("", ActivationModel.NOTE, modifier = Modifier.padding(bottom = 4.dp))
    }
    RlCard {
        Overline("What the colours mean")
        // The rule in short with its validation mark; the fixed text word for word behind "Why?".
        ShortWithWhy(ScienceText.UNUSUAL_SHORT, m.explainer, style = RlType.body, color = Rl.colors.ink)
        // A full-width card carries the full line.
        ValidationBadge(ScienceText.NOT_VALIDATED, validated = false)
        RlDivider()
        Secondary(m.record)
    }
    // The one link to the legend.
    TextLink(HomeTexts.LEGEND_LINK, onClick = { nav.go(Dest.TrustLegend) })
}
