package dev.ringlab.app.screens.rings

import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import androidx.compose.ui.Modifier
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.MonoMeta
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.SwitchRow
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.ui.rings.RingTexts
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.ringlab.app.design.components.RlDialog
import dev.ringlab.app.service.ChoiceTexts

/**
 * Keep-connected, the fast link option and the ring settings every sync keeps, then the
 * version. The same controller calls and sentences as the v0.6 "Background" section.
 */
@Composable
fun SettingsScreen(c: RingController, nav: Nav) {
    val gesturesOn = c.gestureSettings.collectAsState().value.enabled
    RlScaffold(title = "Settings", onBack = nav::back) {
        if (c.serviceNote.isNotEmpty()) {
            // Yellow is kept for the calendar and the unusual-for-you note: this is a plain card with the info icon.
            RlCard {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(RlIcons.Info, contentDescription = null, tint = Rl.colors.ink2, modifier = Modifier.size(RlDimens.navIcon))
                    Text(c.serviceNote, style = RlType.bodyStrong, color = Rl.colors.ink, modifier = Modifier.weight(1f))
                }
            }
        }
        RlCard(spacing = 0.dp) {
            // The switches name the background once; the overline says what the card is about.
            Overline("Connection")
            SwitchRow(RingTexts.STAY_CONNECTED, RingTexts.STAY_CONNECTED_SUB, c.stayConnected, { c.setStayConnectedOption(it) })
            if (gesturesOn) Secondary(RingTexts.GESTURES_KEEP_ON)
            SwitchRow(RingTexts.FAST_LINK, RingTexts.FAST_LINK_SUB, c.fastLinkForFullSync, { c.setFastLinkOption(it) }, divider = true)
        }
        RlCard(spacing = 10.dp) {
            Overline("Ring settings")
            val desired = c.desiredSettings
            if (desired == null) {
                Secondary(RingTexts.SETTINGS_ONLY_READ)
            } else {
                Secondary(
                    RingTexts.desiredSettings(
                        desired.hrEnabled, desired.hrInterval, desired.spo2, desired.stress, desired.hrv, desired.temperature,
                    ),
                )
                OutlineButton(RingTexts.STOP_WRITING, onClick = { c.clearDesiredSettings() })
            }
        }
        NotUsedHereCard(c)
        MonoMeta(RingTexts.version(c.appVersion), color = Rl.colors.ink3)
    }
}

/**
 * v0.13: the rings this phone never connects to (its own list, stored in this install only), each with "Allow
 * again" behind a confirm. A ring's name is shown when the app knows it (a scan, the stored rings, the remembered ring).
 */
@Composable
private fun NotUsedHereCard(c: RingController) {
    var allowAsk by remember { mutableStateOf<String?>(null) }
    fun label(address: String): String? =
        c.found.values.firstOrNull { it.address.equals(address, ignoreCase = true) }?.name
            ?: c.devices.firstOrNull { it.address.equals(address, ignoreCase = true) }?.name
            ?: c.lastRing?.takeIf { it.address.equals(address, ignoreCase = true) }?.name
    allowAsk?.let { address ->
        val name = label(address) ?: address
        RlDialog(
            title = ChoiceTexts.allowTitle(name),
            confirmLabel = ChoiceTexts.ALLOW_AGAIN,
            onConfirm = {
                c.allowAgainHere(address)
                allowAsk = null
            },
            dismissLabel = ChoiceTexts.CANCEL,
            onDismiss = { allowAsk = null },
        ) {
            Text(ChoiceTexts.ALLOW_BODY, style = RlType.body, color = Rl.colors.ink)
            Secondary(address)
        }
    }
    // Shown only when the list has a ring (Pick a ring adds one; an install may be seeded with one).
    val never = c.neverRings.sorted()
    if (never.isEmpty()) return
    RlCard(spacing = 10.dp) {
        // A title, not an overline: the overline keeps to four words (card-face limits).
        Text(ChoiceTexts.LIST_TITLE, style = RlType.bodyStrong, color = Rl.colors.ink)
        for (address in never) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    label(address)?.let { Text(it, style = RlType.bodyStrong, color = Rl.colors.ink) }
                    MonoMeta(address)
                }
                OutlineButton(ChoiceTexts.ALLOW_AGAIN, onClick = { allowAsk = address })
            }
        }
    }
}
