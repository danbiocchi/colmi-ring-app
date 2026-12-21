package dev.ringlab.app.screens.health

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.LinkRow
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.rememberModel
import dev.ringlab.app.ui.nights.CalendarModel
import dev.ringlab.app.ui.nights.DayDetailModel
import dev.ringlab.app.ui.nights.TagsModel
import dev.ringlab.app.design.components.RlTextField
import androidx.compose.foundation.layout.padding
import java.time.LocalDate

/**
 * Health, Tags chip: the tag editor for any night (a date stepper over wake dates) and "Your tags and their effects".
 * Content only: HealthScreen provides the title and the chips.
 */
@Composable
fun TagsTab(c: RingController, nav: Nav) {
    val today = LocalDate.now()
    var dayText by rememberSaveable { mutableStateOf(today.toString()) }
    val day = runCatching { LocalDate.parse(dayText) }.getOrNull()?.takeIf { !it.isAfter(today) } ?: today
    var changes by rememberSaveable { mutableIntStateOf(0) }

    RlCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(NightsGap)) {
            // Both steps carry their arrow, as words, so the pair looks the same.
            OutlineButton("← Earlier", onClick = { dayText = day.minusDays(1).toString() })
            // The date on one line; "Night to" is in the sub line.
            Text(
                CalendarModel.dayLabel(day), style = RlType.titleCardSmall, color = Rl.colors.ink,
                textAlign = TextAlign.Center, modifier = Modifier.weight(1f), maxLines = 1, softWrap = false,
            )
            OutlineButton("Later →", onClick = { dayText = day.plusDays(1).toString() }, enabled = day.isBefore(today))
        }
        Secondary("Named by the day you woke up.")
        // An older night is reached by typing its date (v0.6 had the typed date); the stepper is for the days around it.
        var typed by rememberSaveable { mutableStateOf("") }
        val wanted = TagsModel.typedDay(typed, today)
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(NightsGap)) {
            RlTextField(
                typed, { typed = it }, label = TagsModel.DATE_LABEL, modifier = Modifier.weight(1f),
                error = TagsModel.typedDayError(typed, today),
            )
            OutlineButton("Go", onClick = { wanted?.let { dayText = it.toString(); typed = "" } }, enabled = wanted != null, modifier = Modifier.padding(top = 8.dp))
        }
    }
    NightsTagCard(c, day, onChanged = { changes++ })
    LinkRow("Day detail", DayDetailModel.title(day), onClick = { nav.go(Dest.DayDetail(day)) })

    val effects by rememberModel(c, changes) { TagsModel.build(it) }
    effects?.let { e ->
        RlCard {
            Overline(e.title)
            for (line in e.lines) Text(line, style = RlType.body, color = Rl.colors.ink)
            Secondary(e.footer)
        }
    }
}
