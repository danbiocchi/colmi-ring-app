package dev.ringlab.app.screens.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.HeroCard
import dev.ringlab.app.design.components.MonoMeta
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.TrustLegendCard
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.ui.home.OnboardingModel
import dev.ringlab.core.science.Gates

/** How to read the marks, reachable from Rings: the legend and what "learning your usual" means. */
@Composable
fun TrustLegendScreen(nav: Nav) {
    // One name and one heading (the scaffold title).
    RlScaffold(title = OnboardingModel.LEGEND_SCREEN_TITLE, onBack = nav::back) {
        TrustLegendCard()
        LearnsYourUsualHero(detail = true)
    }
}

/** "Then it learns your usual": the empty progress of the trends gate. Nothing is compared before it is full. */
@Composable
internal fun LearnsYourUsualHero(detail: Boolean) {
    HeroCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (detail) OnboardingModel.LEARNS_TITLE_STANDALONE else OnboardingModel.LEARNS_TITLE,
                    style = RlType.titleCard, color = Rl.colors.ink, modifier = Modifier.weight(1f),
                )
                MonoMeta("${Gates.TREND_NIGHTS} nights")
            }
            // No empty bar that stands for nothing; the count is the meta above.
            // One line under the bar; with the detail line the short body would say the same twice.
            if (detail) Text(OnboardingModel.LEARNS_DETAIL, style = RlType.secondary, color = Rl.colors.ink2)
            else Text(OnboardingModel.LEARNS_BODY, style = RlType.secondary, color = Rl.colors.ink2)
        }
    }
}
