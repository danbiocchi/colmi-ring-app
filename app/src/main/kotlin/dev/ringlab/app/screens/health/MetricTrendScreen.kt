package dev.ringlab.app.screens.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.SleepScope
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.AxisLabels
import dev.ringlab.app.design.components.EmptyStateCard
import dev.ringlab.app.design.components.GradeBadge
import dev.ringlab.app.ui.Estimate
import dev.ringlab.app.design.components.LearningSegments
import dev.ringlab.app.design.components.LegendEntry
import dev.ringlab.app.design.components.LegendSwatch
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.RangeChips
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlDivider
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.TextLink
import dev.ringlab.app.design.components.TrendChart
import dev.ringlab.app.design.components.TrendRow
import dev.ringlab.app.design.components.NoteGlyphIcon
import dev.ringlab.app.ui.NoteGlyph
import dev.ringlab.app.ui.NoteGlyphs
import dev.ringlab.app.design.components.TrustMark
import dev.ringlab.app.design.components.ValidationBadge
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.rememberModelRead
import dev.ringlab.app.ui.ModelRead
import dev.ringlab.core.science.Metrics
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.ui.TrustModel
import dev.ringlab.app.ui.trends.MetricTrendModel
import dev.ringlab.app.ui.trends.MetricTrendView
import dev.ringlab.app.ui.trends.TrendLegendKind
import dev.ringlab.app.ui.trends.TrendNoteLink
import dev.ringlab.app.ui.trends.TrendRange
import dev.ringlab.app.ui.trends.TrendsModel

/**
 * The trend of one metric (T2 settled, T3 learning). The same template for every metric of the trends list.
 * [MetricTrendModel] builds everything off the main thread (a year of nights is never read in composition);
 * this file only draws it. The chart is the design system's TrendChart: gaps show the no-data pattern (crossed
 * rings), nothing interpolated.
 */
@Composable
fun MetricTrendScreen(c: RingController, nav: Nav, metric: String) {
    var rangeIndex by rememberSaveable(metric) { mutableIntStateOf(0) }
    val range = TrendRange.entries[rangeIndex.coerceIn(0, TrendRange.entries.lastIndex)]
    val model = rememberModelRead(c, metric, range) { MetricTrendModel.build(it, metric, range) }
    val m = model.value.value
    RlScaffold(title = MetricTrendModel.title(metric), onBack = nav::back) {
        if (metric !in MetricTrendModel.SUPPORTED) {
            EmptyStateCard(null, "No trend for this value", "This value has no trend screen.")
            return@RlScaffold
        }
        if (m == null) {
            if (model.value.failed) EmptyStateCard(null, ModelRead.FAILED, ModelRead.FAILED_HINT)
            else if (trendsWaited()) EmptyStateCard(null, TrendsModel.EMPTY_TITLE, TrendsModel.EMPTY_BODY)
            return@RlScaffold
        }
        TrendHeadAndChart(m, rangeIndex) { rangeIndex = it }
        ValidationCard(m, nav)
        if (m.tagNote != null || m.tagEffects.isNotEmpty()) {
            RlCard {
                Overline("Tag effects")
                for (line in m.tagEffects) Text(line, style = RlType.bodyStrong, color = Rl.colors.ink)
                m.tagNote?.let { Secondary(it) }
            }
        }
        if (m.notes.isNotEmpty() || m.noteLink != null) {
            RlCard {
                for (line in m.notes) Secondary(line)
                when (m.noteLink) {
                    TrendNoteLink.COUNTED_WALK -> TextLink(MetricTrendModel.WALKS_LINK, onClick = { nav.go(Dest.CountedWalk) })
                    TrendNoteLink.PROFILE -> TextLink(MetricTrendModel.PROFILE_LINK, onClick = { nav.go(Dest.Profile) })
                    null -> Unit
                }
            }
        }
        // A screen that shows marks ends with the one link to the legend.
        TextLink(HomeTexts.LEGEND_LINK, onClick = { nav.go(Dest.TrustLegend) })
    }
}

/**
 * v0.10: a sleep screen draws its head and chart in the night's indigo-blue (SleepScope: the accent tokens take the
 * sleep colour; links stay the calm blue), so night reads as night; the other metrics keep the calm blue.
 */
@Composable
private fun TrendHeadAndChart(m: MetricTrendView, rangeIndex: Int, onRange: (Int) -> Unit) {
    if (m.metric in Metrics.SLEEP) SleepScope { TrendHeadAndChartBody(m, rangeIndex, onRange) } else TrendHeadAndChartBody(m, rangeIndex, onRange)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrendHeadAndChartBody(m: MetricTrendView, rangeIndex: Int, onRange: (Int) -> Unit) {
    val c = Rl.colors
    RlCard {
        // v0.10: the metric's picture at the head of the card, in ink2, as on Home and Trends.
        RlIcons.metric(m.metric)?.let { androidx.compose.material3.Icon(it, contentDescription = null, tint = c.ink2, modifier = Modifier.size(RlDimens.metricIcon + 4.dp)) }
        if (m.big == MetricTrendModel.NO_VALUE) {
            // No value is not a big accent dash; the words say it.
            Text(m.caption.replaceFirstChar { it.uppercase() }, style = RlType.titleCard, color = c.ink2)
        } else {
            FlowRow(verticalArrangement = Arrangement.spacedBy(2.dp), itemVerticalAlignment = Alignment.Bottom) {
                // A range ("5 h 35-7 h 00") does not fit the display size: it is set one step smaller. accentInk.
                // v0.9: "~" before an estimate (ui/Estimate.kt); the mark after it carries its grade.
                val big = Estimate.mark(m.big, m.mark)
                // A sleep value in the night's ink; links keep the calm blue (accentInk) on every screen.
                Text(big, style = if (big.length > 6) RlType.metric else RlType.displayMetric, color = if (m.metric in Metrics.SLEEP) c.sleepInk else c.accentInk, maxLines = 1)
                // The mark right after the value.
                TrustMark(m.mark, Modifier.padding(start = 8.dp, end = 8.dp, bottom = 10.dp))
                Text(m.caption, style = RlType.secondary, color = c.ink2, modifier = Modifier.padding(bottom = 6.dp))
            }
        }
        if (m.usualLine != null || m.verdict != null) {
            // The verdict as its glyph ("trend only": a small chart; "no meaningful change": "="), its words
            // the glyph's label; "above your usual" keeps its words next to the triangle.
            val glyph = NoteGlyphs.of(listOfNotNull(m.usualLine, m.verdict).joinToString(" · "))
            val verdictWords = m.verdict.takeIf { glyph == NoteGlyph.NONE || glyph == NoteGlyph.ABOVE || glyph == NoteGlyph.BELOW }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (glyph != NoteGlyph.NONE) NoteGlyphIcon(glyph)
                if (m.usualLine != null || verdictWords != null) Text(
                    buildAnnotatedString {
                        m.usualLine?.let { append(it) }
                        if (m.usualLine != null && verdictWords != null) append(" · ")
                        verdictWords?.let { withStyle(SpanStyle(color = c.ink, fontWeight = FontWeight.W600)) { append(it) } }
                    },
                    style = RlType.secondary, color = c.ink2,
                )
            }
        }
        // v0.9: a chip of words only for a greyed value; an estimate has "~" and its mark.
        m.badge?.let { GradeBadge(m.mark, it) }
        // A sleep screen's "Why?" holds last night's edge detail, so it stands under the "Last night:" line.
        val whyAt = if (m.why != null && m.metric in Metrics.SLEEP) m.lines.indexOfFirst { it.startsWith(LAST_NIGHT_LINE) } else -1
        if (whyAt < 0) m.why?.let { ShortWithWhy("", it) }
        m.learning?.let { l ->
            // M-6: a learning progress bar over the chart, instead of dashed "still to come" columns.
            Text(l.title, style = RlType.bodyStrong, color = c.ink, modifier = Modifier.padding(top = 4.dp))
            LearningSegments(l.have, l.need)
            Secondary(TrustModel.progressWords(l.have, l.need))
        }
        // T3: while the usual is being learned the stored nights fit the first range; the chips come with the usual.
        // (A longer range that was picked earlier keeps its chips, so it can be left again.)
        if (m.learning == null || rangeIndex != 0) {
            RangeChips(TrendRange.entries.map { it.label }, rangeIndex, onRange, Modifier.padding(top = 6.dp))
        }
        // With no dot to draw, no chart: a plot that is all gaps says nothing the note below does not.
        if (m.points.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                // One line per unbroken run of nights: the mean is never drawn across a night without a value.
                TrendChart(
                    points = m.points, columns = m.columns, yMin = m.yMin, yMax = m.yMax, gaps = m.gaps, band = m.band,
                    avgRuns = m.avgRuns, upcoming = m.upcoming, yMinLabel = m.yMinLabel, yMaxLabel = m.yMaxLabel,
                    ranges = m.ranges,
                )
            }
            AxisLabels(m.axis, Modifier.padding(top = 4.dp))
        }
        RlDivider(Modifier.padding(top = 4.dp))
        if (m.legend.isNotEmpty() && m.points.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (item in m.legend) LegendEntry(swatchOf(item.kind), item.text)
            }
        }
        if (m.chartNote.isNotEmpty()) Secondary(m.chartNote)
        // M-1: the detail lines stand under the chart.
        if (m.lines.isNotEmpty()) RlDivider(Modifier.padding(top = 4.dp))
        m.lines.forEachIndexed { i, line ->
            Secondary(line)
            if (i == whyAt) m.why?.let { ShortWithWhy("", it) }
        }
        // The sleep-timing values as rows with their chips, as on Trends.
        m.rows.forEachIndexed { i, row ->
            TrendRow(
                name = row.name, mark = row.mark, tag = row.tag, value = row.value, note = row.note,
                showBar = false,
            )
            row.why?.let { ShortWithWhy("", it) }
        }
    }
}

/** The detail line of last night on a sleep screen ("Last night: in bed ~23:06–08:00 …"). */
private const val LAST_NIGHT_LINE = "Last night:"

private fun swatchOf(kind: TrendLegendKind): LegendSwatch = when (kind) {
    TrendLegendKind.NIGHT -> LegendSwatch.NIGHT
    TrendLegendKind.TAGGED_NIGHT -> LegendSwatch.TAGGED_NIGHT
    TrendLegendKind.AVERAGE -> LegendSwatch.AVERAGE
    TrendLegendKind.BAND -> LegendSwatch.BAND
    TrendLegendKind.GAP -> LegendSwatch.GAP
    TrendLegendKind.UPCOMING -> LegendSwatch.UPCOMING
}

/** The comparison with another device in the app's own sentence, or the dashed "Not validated on this ring" card. */
@Composable
private fun ValidationCard(m: MetricTrendView, nav: Nav) {
    val c = Rl.colors
    if (m.validated) {
        ValidationBadge(m.validation, validated = true)
        return
    }
    // M-11: a plain card; the dashed outline is kept for greyed values.
    RlCard {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(RlIcons.Compare, contentDescription = null, tint = c.ink2, modifier = Modifier.size(RlDimens.chevron))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(m.validation, style = RlType.bodyStrong, color = c.ink)
                m.validationHint?.let { Secondary(it) }
                if (m.canAddReference) TextLink(MetricTrendModel.REFERENCE_LINK, onClick = { nav.go(Dest.References) })
            }
        }
    }
}
