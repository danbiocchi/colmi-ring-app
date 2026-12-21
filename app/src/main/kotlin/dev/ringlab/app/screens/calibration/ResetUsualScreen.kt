package dev.ringlab.app.screens.calibration

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.QuietCard
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlDialog
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.calibration.ProfileModel

/**
 * Baseline reset: after a finger or ring-size change the usual is learned again from
 * tonight. Old nights are kept; nothing is sent to the ring.
 */
@Composable
fun ResetUsualScreen(c: RingController, nav: Nav) {
    var confirm by remember { mutableStateOf(false) }
    var acted by remember { mutableStateOf(false) }

    RlScaffold(title = "Reset your usual", onBack = nav::back) {
        RlCard {
            // A title, not a 6-word overline; the sentence does not say it again.
            Text(ProfileModel.RESET_HEAD, style = RlType.titleCardSmall, color = Rl.colors.ink)
            Text(ProfileModel.RESET_WHEN, style = RlType.body, color = Rl.colors.ink)
            // The note is said once, in the dialog where the choice is made.
            OutlineButton(ProfileModel.RESET_BUTTON, onClick = { confirm = true })
        }

        if (acted && c.healthNote.isNotEmpty()) {
            QuietCard {
                Overline("Result")
                Text(c.healthNote, style = RlType.body, color = Rl.colors.ink)
            }
        }
    }

    if (confirm) {
        RlDialog(
            title = ProfileModel.RESET_TITLE,
            confirmLabel = ProfileModel.RESET_CONFIRM,
            onConfirm = {
                confirm = false
                acted = true
                // The controller picks the first wake date from the clock and the stored night.
                c.resetBaseline(java.time.LocalDateTime.now(), ProfileModel.RESET_REASON)
            },
            dismissLabel = "Cancel",
            onDismiss = { confirm = false },
        ) {
            Text(ScienceText.RESET_NOTE, style = RlType.body, color = Rl.colors.ink)
        }
    }
}
