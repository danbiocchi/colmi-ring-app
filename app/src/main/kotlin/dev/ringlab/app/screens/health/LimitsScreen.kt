package dev.ringlab.app.screens.health

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.ringlab.app.R
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.design.components.TrustMark
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.CannotCard
import dev.ringlab.app.design.components.CardRow
import dev.ringlab.app.design.components.LockedRow
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.design.components.TextLink
import dev.ringlab.app.screens.common.rememberModel
import dev.ringlab.app.ui.trends.LimitRow
import dev.ringlab.app.ui.trends.LimitsModel

/**
 * Health → Limits: every gate (locked or unlocked) in its own words, the locked features, the data-honesty lines
 * and the four things this ring cannot measure. The gate rows come from [LimitsModel], read off the main thread;
 * the four fixed texts are string resources and show even before any ring is stored.
 */
@Composable
fun LimitsScreen(c: RingController, nav: Nav) {
    val model = rememberModel(c) { LimitsModel.build(it) }
    val m = model.value
    RlScaffold(title = LimitsModel.TITLE, onBack = nav::back) {
        if (m == null) {
            // An empty state is a plain card.
            if (trendsWaited()) RlCard { Secondary(LimitsModel.GATES_EMPTY) }
        } else {
            if (m.gates.isNotEmpty()) LimitRowsCard(LimitsModel.GATES_TITLE, m.gates)
            LimitRowsCard(LimitsModel.FEATURES_TITLE, m.features)
            RlCard {
                Overline(LimitsModel.HONESTY_TITLE)
                if (m.honesty.isEmpty()) Secondary(LimitsModel.HONESTY_EMPTY)
                m.honesty.forEachIndexed { i, line ->
                    if (i == 0) Secondary(line) else Text(line, style = RlType.body, color = Rl.colors.ink)
                }
            }
        }
        // Each short text with its fixed text word for word behind "Why?". One card with a row per
        // item. A "not possible" icon, not the dashed mark (which means "may be filled in").
        RlCard(padding = PaddingValues(horizontal = RlDimens.cardPadH, vertical = 10.dp), spacing = 0.dp) {
            Overline(LimitsModel.CANNOT_TITLE)
            // v0.11: the 1.0 items for a ring on firmware 1.0 (the vendor items before the model is read).
            (m?.cannot ?: LimitsModel.CANNOT).forEachIndexed { i, item ->
                CardRow(divider = i > 0) {
                    Icon(RlIcons.Block, contentDescription = null, tint = Rl.colors.ink2, modifier = Modifier.size(RlDimens.chevron))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        item.title?.let { Text(it, style = RlType.bodyStrong, color = Rl.colors.ink) }
                        ShortWithWhy(stringResource(shortRes(item.key)), stringResource(cannotRes(item.key)))
                    }
                }
            }
        }
        // The one link to the legend.
        TextLink(HomeTexts.LEGEND_LINK, onClick = { nav.go(Dest.TrustLegend) })
    }
}

/** The short text of one "cannot measure" item. */
private fun shortRes(key: String): Int = when (key) {
    "cannot_bp_glucose" -> R.string.limits_bp_short
    "cannot_spo2", "cannot_spo2_v1" -> R.string.limits_spo2_short
    "cannot_stages", "cannot_stages_v1" -> R.string.limits_stages_short
    else -> R.string.limits_stress_short
}

/** The string resource of one fixed "cannot measure" text (StringsScienceTest keeps it equal to ScienceText). */
private fun cannotRes(key: String): Int = when (key) {
    "cannot_bp_glucose" -> R.string.cannot_bp_glucose
    "cannot_spo2" -> R.string.cannot_spo2
    "cannot_stages" -> R.string.cannot_stages
    "cannot_spo2_v1" -> R.string.cannot_spo2_v1
    "cannot_stages_v1" -> R.string.cannot_stages_v1
    "cannot_stress_v1" -> R.string.cannot_stress_v1
    else -> R.string.cannot_stress
}

@Composable
private fun LimitRowsCard(title: String, rows: List<LimitRow>) {
    val c = Rl.colors
    RlCard(padding = PaddingValues(horizontal = RlDimens.cardPadH, vertical = 10.dp), spacing = 0.dp) {
        Overline(title)
        rows.forEachIndexed { i, row ->
            if (row.locked) {
                LockedRow(row.title, row.text, divider = i > 0)
            } else {
                CardRow(divider = i > 0) {
                    Icon(RlIcons.Check, contentDescription = "Unlocked", tint = c.accent, modifier = Modifier.size(RlDimens.chevron))
                    Column(Modifier.weight(1f)) {
                        Text(row.title, style = RlType.bodyStrong, color = c.ink)
                        Text(row.text, style = RlType.secondary, color = c.ink2)
                    }
                }
            }
            // The Why stands under the text column, not at the card's edge.
            row.detail?.let { ShortWithWhy("", it, modifier = Modifier.padding(start = RlDimens.chevron + 10.dp)) }
        }
    }
}
