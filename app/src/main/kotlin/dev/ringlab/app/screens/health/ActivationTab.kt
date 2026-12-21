package dev.ringlab.app.screens.health

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import androidx.compose.material3.Text
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.EmptyStateCard
import dev.ringlab.app.design.components.LinkRow
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.Meta
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.SwitchRow
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.ui.nights.ActivationModel

/**
 * Health, Activation chip. HRV, breathing rate and activation are locked until the 25 Hz capture works: each is a
 * locked card with its gate words and no number, the two experimental switches cannot be moved, and no timeline is
 * drawn. Content only: HealthScreen provides the title and the chips.
 */
@Composable
fun ActivationTab(c: RingController, nav: Nav) {
    val m = ActivationModel.of(c.health)
    if (!m.ready) {
        EmptyStateCard(m.overline, "Reading the database…", null)
        return
    }
    // The note says "a pattern guess"; no chip repeats it.
    RlCard {
        Overline(m.overline)
        Secondary(m.note)
    }
    // One card for the three locked features, one lock line, the full texts behind "Why?".
    RlCard(onClick = { nav.go(Dest.Limits) }) {
        Text(m.lockTitle, style = RlType.bodyStrong, color = Rl.colors.ink)
        ShortWithWhy(m.lockLine, m.lockDetail)
    }
    if (m.switches.isNotEmpty()) {
        RlCard(padding = PaddingValues(horizontal = RlDimens.cardPadH, vertical = 4.dp), spacing = 0.dp) {
            m.switches.forEachIndexed { i, s ->
                SwitchRow(
                    title = s.label, sub = s.sub, checked = s.on,
                    onCheckedChange = { c.setExperimental(s.feature, it) },
                    enabled = s.enabled, divider = i > 0,
                )
            }
        }
    }
    LinkRow(ActivationModel.LIMITS_TITLE, ActivationModel.LIMITS_SUB, onClick = { nav.go(Dest.Limits) })
}
