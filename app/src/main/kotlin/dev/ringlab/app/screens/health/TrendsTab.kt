package dev.ringlab.app.screens.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.components.EmptyStateCard
import dev.ringlab.app.design.components.LearningCard
import dev.ringlab.app.design.components.LinkRow
import dev.ringlab.app.design.components.LockedRow
import dev.ringlab.app.design.components.NavRow
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.TrendRow
import dev.ringlab.app.design.components.NoteGlyphIcon
import dev.ringlab.app.ui.NoteGlyph
import androidx.compose.ui.Alignment
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.rememberModelRead
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.ValidationBadge
import dev.ringlab.app.ui.ModelRead
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.core.science.Metrics
import dev.ringlab.app.ui.trends.TrendOpens
import dev.ringlab.app.ui.trends.TrendRowModel
import dev.ringlab.app.ui.trends.TrendsModel
import kotlinx.coroutines.delay

/**
 * Health, Trends chip. Content only: HealthScreen provides the title, the chips and the Refresh action.
 * Everything shown is built by [TrendsModel] off the main thread; this file only draws it.
 */
@Composable
fun TrendsTab(c: RingController, nav: Nav) {
    val model = rememberModelRead(c) { TrendsModel.build(it) }
    val m = model.value.value
    if (m == null) {
        // The first read takes a moment: the empty card appears only when nothing came back.
        if (model.value.failed) EmptyStateCard("Trends", ModelRead.FAILED, ModelRead.FAILED_HINT)
        else if (trendsWaited()) EmptyStateCard("Trends", TrendsModel.EMPTY_TITLE, TrendsModel.EMPTY_BODY)
        LinkRow(TrendsModel.LIMITS_TITLE, TrendsModel.LIMITS_SUB, onClick = { nav.go(Dest.Limits) })
        LinkRow(TrendsModel.LEGEND_TITLE, TrendsModel.LEGEND_SUB, onClick = { nav.go(Dest.TrustLegend) })
        return
    }
    Secondary(m.intro, Modifier.padding(horizontal = 4.dp))
    // The key of the "trend only" glyph, only when a row shows it.
    if (m.trendKey()) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            NoteGlyphIcon(NoteGlyph.TREND_ONLY)
            Secondary(TrendsModel.TREND_KEY)
        }
    }
    // v0.9: the one validation mark of the list, as the same quiet chip as on every card; only over values.
    if (m.anyValue()) ValidationBadge(ScienceText.NOT_VALIDATED, validated = false, Modifier.padding(horizontal = 4.dp))
    m.learning?.let { LearningCard(it.title, it.have, it.need, it.body) }
    RlCard(padding = PaddingValues(horizontal = RlDimens.cardPadH, vertical = 10.dp), spacing = 0.dp) {
        if (m.headerLeft.isNotEmpty() || m.headerRight.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Overline(m.headerLeft)
                Overline(m.headerRight)
            }
        }
        // The first row draws no divider above it when no header row stands there.
        val header = m.headerLeft.isNotEmpty() || m.headerRight.isNotEmpty()
        (m.rows + m.extra).forEachIndexed { i, row -> TrendsRow(row, nav, divider = i > 0 || header) }
        // The energy note once, behind a tap, under the rows.
        if (m.extra.any { it.metric == Metrics.ENERGY && it.tag != null }) {
            ShortWithWhy("", ScienceText.ENERGY_NOTE, label = TrendsModel.ENERGY_WHY)
        }
        if (m.locked.locked) {
            LockedRow(m.locked.title, m.locked.text, onClick = { nav.go(Dest.Limits) }, divider = true)
            // The full lock texts word for word, behind a tap.
            m.locked.detail?.let { ShortWithWhy("", it) }
        } else {
            NavRow(m.locked.title, m.locked.text, onClick = { nav.go(Dest.Limits) })
        }
    }
    LinkRow(m.limitsTitle, m.limitsSub, onClick = { nav.go(Dest.Limits) })
    LinkRow(TrendsModel.LEGEND_TITLE, TrendsModel.LEGEND_SUB, onClick = { nav.go(Dest.TrustLegend) })
}

@Composable
private fun TrendsRow(row: TrendRowModel, nav: Nav, divider: Boolean) {
    TrendRow(
        name = row.name, mark = row.mark, tag = row.tag, value = row.value, note = row.note,
        median = row.median, spread = row.spread, low = row.low, high = row.high, showBar = row.showBar, divider = divider,
        // v0.10: a picture per metric (a heart, footprints, a moon) before its name.
        icon = RlIcons.metric(row.metric),
        onClick = {
            nav.go(if (row.opens == TrendOpens.PROFILE) Dest.Profile else Dest.MetricTrend(row.metric))
        },
    )
    row.why?.let { ShortWithWhy("", it) }
}

/** True once the first read has had time to finish (so an empty card does not flash while it runs). */
@Composable
internal fun trendsWaited(): Boolean {
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(600)
        waited = true
    }
    return waited
}
