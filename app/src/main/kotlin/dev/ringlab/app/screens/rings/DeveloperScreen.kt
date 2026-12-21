package dev.ringlab.app.screens.rings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.MonoBlock
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.ui.rings.RingTexts

/** "Probe new reads" and the test workout. Each runs only on an explicit tap. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeveloperScreen(c: RingController, nav: Nav) {
    val canAct = c.connected && !c.busy
    RlScaffold(title = "Developer", onBack = nav::back) {
        if (c.ringStatus.isNotEmpty()) Secondary(c.ringStatus)
        if (!c.connected) Secondary(RingTexts.NOT_CONNECTED)
        RlCard(spacing = 10.dp) {
            Overline(RingTexts.PROBE_TITLE)
            ShortWithWhy(RingTexts.PROBE_SHORT, RingTexts.PROBE_NOTE)
            OutlineButton("Probe new reads", onClick = { c.probeNewReads() }, enabled = canAct)
            if (c.probeText.isNotEmpty()) MonoBlock(c.probeText)
        }
        RlCard(spacing = 10.dp) {
            Overline(RingTexts.WORKOUT_TITLE)
            Secondary(RingTexts.WORKOUT_NOTE)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlineButton("Start test workout (walk)", onClick = { c.startTestWorkout() }, enabled = canAct)
                OutlineButton("Stop and save", onClick = { c.stopTestWorkout() }, enabled = canAct)
            }
            if (c.sportText.isNotEmpty()) Text(c.sportText, style = RlType.secondary, color = Rl.colors.ink)
        }
    }
}
