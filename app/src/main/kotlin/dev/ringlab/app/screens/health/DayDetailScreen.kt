package dev.ringlab.app.screens.health

import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.NoteKind
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.CardRow
import dev.ringlab.app.design.components.TextLink
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.design.components.EmptyStateCard
import dev.ringlab.app.design.components.LearningSegments
import dev.ringlab.app.design.components.NoteCard
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlDivider
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.ShortWithWhyContent
import dev.ringlab.app.design.components.WhyText
import dev.ringlab.app.design.components.ValidationBadge
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.design.components.SleepWindowBar
import dev.ringlab.app.design.components.TrendRow
import dev.ringlab.app.design.components.TrustMark
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.rememberModelRead
import dev.ringlab.app.ui.ModelRead
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.nights.DayDetailModel
import dev.ringlab.app.ui.nights.DayDetailView
import dev.ringlab.app.ui.nights.DayReasons
import dev.ringlab.app.ui.nights.DayTop
import java.time.LocalDate

internal val NightsGap = 8.dp

/**
 * Day detail of the night that ends on [day]: the top card by state (above your usual, noted, within,
 * learning, not enough data), the components with their marks and usual bars, the reasons (tags first, never
 * ranked) and the tags of the night. A night without data stays a gap; nothing is filled in.
 */
@Composable
fun DayDetailScreen(c: RingController, nav: Nav, day: LocalDate) {
    // The tag editor reads the stored tags of the last 35 nights from the published Health view.
    LaunchedEffect(Unit) { c.refreshHealth() }
    var changes by rememberSaveable { mutableIntStateOf(0) }
    val read by rememberModelRead(c, day, changes) { DayDetailModel.build(it, day) }
    // The note of an action belongs to the visit in which it was made: an older one is not shown again.
    var acted by rememberSaveable { mutableStateOf(false) }
    RlScaffold(DayDetailModel.title(day), onBack = nav::back) {
        val m = read.value
        if (m == null) {
            when {
                read.failed -> EmptyStateCard("This night", ModelRead.FAILED, ModelRead.FAILED_HINT)
                read.pending -> EmptyStateCard("This night", "Reading the stored night…", null)
                else -> EmptyStateCard("This night", "No ring stored yet", "Sync a ring to see nights.")
            }
        } else {
            // One top card; the night bar and its gaps stand inside it.
            NightsTopCard(m)
            NightsComponents(m)
            m.reasons?.let { NightsReasons(it) }
        }
        NightsTagCard(c, day, onChanged = { changes++; acted = true })
        if (acted && c.healthNote.isNotEmpty()) NightsActionNote(c.healthNote)
        // The one link to the legend at the end of a screen that shows marks.
        TextLink(HomeTexts.LEGEND_LINK, onClick = { nav.go(Dest.TrustLegend) })
    }
}

@Composable
private fun ColumnScope.NightsTopBody(m: DayDetailView, top: DayTop) {
    val c = Rl.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (top.note != null) {
            // The colour never stands alone: an icon and words say the same.
            Icon(RlIcons.ChangeHistory, contentDescription = null, tint = c.ink, modifier = Modifier.size(18.dp))
        }
        // "This night" under the title "Night to …" says nothing new; other overlines stay.
        if (top.overline != DayDetailModel.THIS_NIGHT) Overline(top.overline, color = if (top.note != null) c.ink else c.ink2)
    }
    Text(top.title, style = RlType.headline, color = c.ink)
    top.learning?.let { (have, need) -> LearningSegments(have, need) }
    if (top.showBar || m.inBed != null || m.gaps.isNotEmpty()) SleepWindowBar(m.inBed, m.gaps, small = true)
    for (line in top.lines) Text(line, style = RlType.secondary, color = if (top.note != null) c.ink else c.ink2)
    // The gaps of the night stay named under the bar when the card's own lines do not already name them.
    for (line in m.gapLines) if (line !in top.lines) Text(line, style = RlType.secondary, color = if (top.note != null) c.ink else c.ink2)
    // v0.14.1: a window from stillness alone says that its edges may be further off than its "±".
    m.stillOnly?.let { Text(it, style = RlType.secondary, color = if (top.note != null) c.ink else c.ink2) }
    // Each gap stays named; the five causes are one tap away.
    if (m.gapLines.isNotEmpty()) ShortWithWhy("", ScienceText.GAP_WHY, label = ScienceText.GAP_WHY_LABEL)
    if (top.note != null) {
        // The yellow/red card keeps the rule in short (the fixed text behind "Why?") and one validation mark.
        // The title already says "above your usual", so the short is the caveat alone (card face limit: 30 words).
        ShortWithWhy(ScienceText.UNUSUAL_CAUSES_SHORT, ScienceText.UNUSUAL_EXPLAINER, color = c.ink)
        ValidationBadge(ScienceText.NOT_VALIDATED, validated = false)
    }
}

@Composable
private fun NightsTopCard(m: DayDetailView) {
    val top = m.top
    when {
        top.note == NoteKind.WARN -> NoteCard(NoteKind.WARN) { NightsTopBody(m, top) }
        top.note == NoteKind.ALERT -> NoteCard(NoteKind.ALERT) { NightsTopBody(m, top) }
        // An empty or unfinished night is a plain card; dashed stays for filled-in values.
        else -> RlCard { NightsTopBody(m, top) }
    }
}

@Composable
private fun NightsComponents(m: DayDetailView) {
    val c = Rl.colors
    // One validation mark for the card when every row says the same; per row only when they differ.
    val marks = m.rows.mapNotNull { r -> r.validation?.let { it to r.validated } }.distinct()
    val oneMark = marks.size == 1 && m.rows.all { it.validation == null || it.validation == marks.single().first }
    // A yellow or red top card ends with its own validation mark, so this card's one mark moves to its
    // foot; two equal pills in a row read as a repeat. Each card still has exactly one.
    val markAtFoot = oneMark && m.top.note != null
    RlCard(padding = PaddingValues(horizontal = RlDimens.cardPadH, vertical = 4.dp), spacing = 0.dp) {
        if (oneMark && !markAtFoot) {
            Row(Modifier.padding(top = 10.dp, bottom = 2.dp)) { ValidationBadge(marks.single().first, marks.single().second) }
        }
        m.rows.forEachIndexed { i, r ->
            TrendRow(
                name = r.name, mark = r.mark, tag = r.tag, value = r.value, note = r.note,
                median = r.median, spread = r.spread, low = r.low, high = r.high,
                showBar = r.showBar, divider = i > 0 || (oneMark && !markAtFoot), validation = if (oneMark) null else r.validation,
            )
            // v0.9: the weak edge detail (the ring's record, a disagreement) only behind a tap.
            r.why?.let { ShortWithWhy("", it, Modifier.padding(bottom = 6.dp)) }
        }
        // What this ring cannot measure: words and a "not possible" icon, never a number. The dashed mark means
        // "may be filled in" and stays for greyed values only.
        CardRow(divider = m.rows.isNotEmpty()) {
            Icon(RlIcons.Block, contentDescription = null, tint = c.ink2, modifier = Modifier.size(RlDimens.mark))
            Column(Modifier.weight(1f)) {
                Text(m.cannotName, style = RlType.secondary, color = c.ink2)
                Text(m.cannotText, style = RlType.bodyStrong, color = c.ink2)
            }
        }
        m.greyed?.let { g ->
            CardRow {
                TrustMark(TrustMarkKind.DASHED)
                Column(Modifier.weight(1f)) {
                    Text(g.count, style = RlType.bodyStrong, color = c.ink2)
                    // v0.9: "not in trends" on the face; what greyed means behind "Why?" (weak data says less).
                    ShortWithWhy(DayDetailModel.greyedFace(g.words), DayDetailModel.greyedWhy(g.words))
                }
            }
        }
        if (markAtFoot) {
            Row(Modifier.padding(top = 10.dp, bottom = 10.dp)) { ValidationBadge(marks.single().first, marks.single().second) }
        }
    }
}

@Composable
private fun NightsReasons(r: DayReasons) {
    val c = Rl.colors
    // The face holds the tags, the possible reasons and "not ranked" in short; the full "not ranked"
    // sentence, the ordinary causes and the study sizes stand behind "Why?" (sizes as detail).
    RlCard {
        Overline(r.title)
        for (t in r.tags) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // "tagged on this night" is words, so it is sans secondary text, not mono.
                Text(t.label, style = RlType.bodyStrong, color = c.ink)
                Secondary(t.night)
                t.effect?.let { Secondary(it) }
            }
        }
        r.noTags?.let { Secondary(it) }
        RlDivider()
        Text(r.check, style = RlType.body, color = c.ink)
        ShortWithWhyContent(r.notRankedShort) { for (p in r.detailParts) WhyText(p) }
    }
}
