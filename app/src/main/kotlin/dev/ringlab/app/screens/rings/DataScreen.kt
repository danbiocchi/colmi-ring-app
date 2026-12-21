package dev.ringlab.app.screens.rings

import dev.ringlab.app.design.components.MonoLine
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.design.components.TextLink
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.ringlab.app.R
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import dev.ringlab.app.design.components.NoDataBox
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.DashedCard
import dev.ringlab.app.design.components.FilterChips
import dev.ringlab.app.design.components.MonoBlock
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.RadioRow
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.ValidationBadge
import dev.ringlab.app.design.components.LabelValueRows
import dev.ringlab.app.ui.DataDays
import dev.ringlab.app.ui.ScienceSummary
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.ui.rings.RingTexts
import dev.ringlab.app.ui.rings.RingsModel

/**
 * Data and history: what the database holds for one stored ring. The per-day science text and the row counts stand
 * first; the vendor's own figures stay collapsed behind the banner; the raw samples carry provenance and grade, and
 * grade X rows are grey and start with "~".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DataScreen(c: RingController, nav: Nav) {
    val context = LocalContext.current
    // One read on opening the screen.
    LaunchedEffect(Unit) { c.refreshData() }
    // A science pass refreshes this screen only while it is showing.
    DisposableEffect(Unit) {
        c.dataTabVisible = true
        onDispose { c.dataTabVisible = false }
    }
    // The vendor's own figures, collapsed, behind the banner.
    var vendorOpen by rememberSaveable { mutableStateOf(false) }

    RlScaffold(title = "Data and history", onBack = nav::back, scroll = false) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(RlDimens.cardGap)) {
                    if (c.dataStatus.isNotEmpty()) Secondary(c.dataStatus)

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlineButton("Refresh", onClick = { c.refreshData() })
                        PrimaryButton("Share database", onClick = {
                            c.shareDatabaseIntent()?.let {
                                try {
                                    context.startActivity(Intent.createChooser(it, "Share database"))
                                } catch (e: Exception) {
                                    c.dataStatus = RingTexts.NO_RECEIVER
                                }
                            }
                        })
                    }

                    if (c.devices.isNotEmpty()) {
                        RlCard(spacing = 0.dp) {
                            Overline("Stored rings")
                            c.devices.forEachIndexed { index, device ->
                                RadioRow(
                                    icon = null, label = RingsModel.deviceTitle(device), sub = RingsModel.deviceSub(device),
                                    selected = device.id == c.dataDeviceId, onSelect = { c.selectDataDevice(device.id) },
                                    divider = index > 0,
                                )
                            }
                        }
                    }

                    // The day list as one card per day, label/value rows; the greyed words and the gap
                    // causes once for the list. Every line of the text stays (DataDays.split drops none).
                    val days = DataDays.split(c.dataScienceText)
                    // The sub and the greyed key only above days that have rows (no ring: nothing to explain).
                    val anyRows = days.any { d -> d.rows.any { it.isNotBlank() } }
                    val rows = days.flatMap { it.rows }
                    // The greyed key only when a day has greyed readings; the gap causes when a day has a gap.
                    val anyGreyed = rows.any { DataDays.greyedLine(it) }
                    val anyGap = rows.any { DataDays.gapLine(it) }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(RingTexts.DAYS_TITLE, style = RlType.titleCardSmall, color = Rl.colors.ink)
                        // The notation is explained on the legend only (link at the end of the screen);
                        // the list keeps the one quiet validation chip.
                        if (anyRows) ValidationBadge(RingTexts.DAYS_SUB, validated = false)
                        // The greyed key is its own line; the gap causes have their own named toggle,
                        // so "Why?" never reads as if it explained the line above it.
                        if (anyGreyed) Secondary(ScienceText.GREYED_HEAD)
                        if (anyGap) ShortWithWhy("", ScienceText.GAP_WHY, label = ScienceText.GAP_WHY_DATA_LABEL)
                    }
                    if (days.isEmpty()) RlCard { Secondary(RingsModel.READING) }
                    // Days with the same rows share one card; gap lines first in each card.
                    for (group in DataDays.group(days)) {
                        RlCard {
                            Text(group.title, style = RlType.bodyStrong, color = Rl.colors.ink)
                            // The day's edge detail (the ring's record, where the edges disagree) behind "Why?".
                            val shown = group.rows.filterNot { ScienceSummary.whyRow(it) }
                            // v0.10: a gap line starts with the no-data picture (the crossed ring, repeated).
                            for (gap in shown.filter { DataDays.gapLine(it) }) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    NoDataBox(Modifier.size(width = 40.dp, height = 22.dp), radius = 4.dp)
                                    Text(gap.trim(), style = RlType.body, color = Rl.colors.ink, modifier = Modifier.weight(1f))
                                }
                            }
                            LabelValueRows(shown.filterNot { DataDays.gapLine(it) })
                            group.rows.firstOrNull { ScienceSummary.whyRow(it) }?.let { ShortWithWhy("", ScienceSummary.whyText(it)) }
                        }
                    }

                    // What the database holds (row counts per metric): stored data, not vendor figures.
                    // "Stored data: none" is not repeated when the raw list below already says none.
                    if (c.coverageText.isNotEmpty() && !(c.rawRows.isEmpty() && c.coverageText.trim() == RingTexts.COVERAGE_NONE)) {
                        RlCard {
                            Overline(RingTexts.COVERAGE_TITLE)
                            MonoBlock(c.coverageText)
                        }
                    }

                    // With no ring stored there are no vendor values and no raw kinds to pick.
                    val hasRing = c.devices.isNotEmpty()
                    if (hasRing) OutlineButton(if (vendorOpen) RingTexts.VENDOR_HIDE else RingTexts.VENDOR_OPEN, onClick = { vendorOpen = !vendorOpen })
                    if (hasRing && vendorOpen) {
                        DashedCard {
                            // The short note, vendor_banner word for word behind "Why?".
                            // v0.11: a ring on firmware 1.0 gets the 1.0 words (its values are not made up, and not validated).
                            // The ring chosen here, by its own stored firmware: never the connected ring.
                            val v1 = c.dataFirmware10
                            ShortWithWhy(
                                stringResource(if (v1) R.string.vendor_short_v1 else R.string.vendor_short),
                                stringResource(if (v1) R.string.vendor_banner_v1 else R.string.vendor_banner), style = RlType.bodyStrong, color = Rl.colors.ink,
                            )
                            // Never large, never in the ink colour: these are not measurements. The vendor's random
                            // stage minutes are not shown (they stay in the database and the export).
                            MonoBlock(c.summaryText.lines().joinToString("\n") { DataDays.stripVendorMinutes(it) }, color = Rl.colors.ink3)
                        }
                    }

                    if (hasRing) RlCard(spacing = 10.dp) {
                        Overline(RingTexts.RAW_TITLE)
                        val metrics = RingController.DATA_METRICS
                        // Plain labels; the selection still uses the stored metric ids.
                        FilterChips(metrics.map { RingTexts.metricLabel(it) }, metrics.indexOf(c.dataMetric), onSelect = { c.selectMetric(metrics[it]) })
                        // The key only over rows it explains.
                        if (c.rawRows.any { RingTexts.greyedRow(it) }) Secondary(RingTexts.RAW_LEGEND)
                        if (c.rawRows.isEmpty()) Secondary(RingTexts.noSamples(c.dataMetric))
                    }
                }
            }
            // Each raw row wraps (indented after its first line), so the X words at its end stay visible.
            // Grade X rows: grey and struck through (v0.9: "~" now marks an estimate).
            items(if (c.devices.isNotEmpty()) c.rawRows else emptyList()) { row ->
                val greyed = RingTexts.greyedRow(row)
                MonoLine(
                    RingTexts.rawRowFace(row), Modifier.padding(top = 2.dp, start = 4.dp, end = 4.dp),
                    color = if (greyed) Rl.colors.ink3 else Rl.colors.ink, struck = greyed,
                )
            }
            // The one link to the legend, at the end of the screen.
            item { TextLink(HomeTexts.LEGEND_LINK, onClick = { nav.go(Dest.TrustLegend) }, modifier = Modifier.padding(top = 8.dp)) }
        }
    }
}

