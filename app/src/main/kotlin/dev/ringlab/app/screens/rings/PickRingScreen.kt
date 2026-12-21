package dev.ringlab.app.screens.rings

import dev.ringlab.app.design.RlIcons
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.components.LinkRow
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.SwitchRow
import dev.ringlab.app.design.components.RlDialog
import dev.ringlab.app.design.components.TextLink
import dev.ringlab.app.FoundRing
import dev.ringlab.app.service.ChoiceTexts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.ConnectionGateCard
import dev.ringlab.app.ui.rings.RingTexts
import dev.ringlab.app.ui.home.OnboardingModel

/**
 * Scan and pick a ring. A scan starts only on the Scan button; a ring is connected only by tapping it. While the
 * permission is missing or Bluetooth is off the gate card stands in place of the scan.
 */
@Composable
fun PickRingScreen(c: RingController, nav: Nav, gate: ConnectionGate?, onBluetoothOff: () -> Unit) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    // v0.13: the ring waiting for the "Never use on this phone" confirm.
    var neverAsk by remember { mutableStateOf<FoundRing?>(null) }
    neverAsk?.let { ring ->
        val label = ring.name ?: ring.address
        RlDialog(
            title = ChoiceTexts.neverTitle(label),
            confirmLabel = ChoiceTexts.NEVER_CONFIRM,
            onConfirm = {
                c.neverUseHere(ring.address, ring.name)
                neverAsk = null
            },
            dismissLabel = ChoiceTexts.CANCEL,
            onDismiss = { neverAsk = null },
        ) {
            Text(ChoiceTexts.NEVER_BODY, style = RlType.body, color = Rl.colors.ink)
            Secondary(ring.address)
        }
    }
    RlScaffold(title = "Pick a ring", onBack = nav::back, scroll = false) {
        // A failed scan or connection is an alert note.
        RingStatusNote(c.ringStatus)
        // v0.13: after a failed pick the app stays disconnected; the remembered ring waits for Connect.
        val held = c.lastRing
        if (c.pickHeld && held != null && !c.connecting && !c.connected) Secondary(ChoiceTexts.notConnected(held.label))
        if (gate != null) {
            ConnectionGateCard(gate)
        } else {
            val rings = c.found.values
                .filter { showAll || it.model != null }
                .sortedWith(compareBy({ -it.rssi }, { it.address }))
            // One list: the scan card scrolls with the rings, so the list keeps its room on a short screen.
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(RlDimens.cardGap)) {
                item(key = "scan") {
                    RlCard(spacing = 8.dp) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // The controller starts no scan while a connection is being made: the button says so.
                            PrimaryButton(
                                if (c.scanning) RingTexts.SCANNING else "Scan",
                                onClick = { if (c.bluetoothOn()) c.startScan() else onBluetoothOff() },
                                enabled = !c.scanning && !c.connecting,
                            )
                            if (c.connecting) OutlineButton("Cancel", onClick = { c.disconnect() })
                        }
                        SwitchRow(OnboardingModel.ALL_DEVICES, null, showAll, { showAll = it })
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) Secondary(RingTexts.LOCATION_NOTE)
                        Secondary(RingTexts.WAKE_NOTE)
                    }
                }
                if (rings.isEmpty() && !c.scanning) {
                    // An empty list is a plain card.
                    item(key = "none") { RlCard { Secondary(RingTexts.NOTHING_LISTED) } }
                }
                items(rings, key = { it.address }) { ring ->
                    // v0.13: a ring on this phone's never list is greyed and cannot be tapped.
                    val never = c.isNeverHere(ring.address)
                    Column {
                        LinkRow(
                            ring.name ?: "(no name)", if (never) ChoiceTexts.NOT_USED else RingTexts.foundSub(ring.rssi, ring.model),
                            onClick = { c.connect(ring) }, icon = RlIcons.FoundRing, monoLine = ring.address, enabled = !never,
                        )
                        if (!never) TextLink(ChoiceTexts.NEVER_USE, onClick = { neverAsk = ring }, enabled = !c.connecting)
                    }
                }
            }
        }
    }
}

/** The ring status line: a failure as an alert note with a title (as on Home and Rings), anything else as plain text. */
@Composable
internal fun RingStatusNote(text: String) {
    if (text.isEmpty()) return
    if (dev.ringlab.app.ui.StatusKinds.classify(text) == dev.ringlab.app.ui.StatusKind.ALERT) {
        dev.ringlab.app.design.components.NoteCard(dev.ringlab.app.design.NoteKind.ALERT, title = dev.ringlab.app.ui.StatusKinds.title(text)) {
            dev.ringlab.app.ui.StatusKinds.displayBody(text).takeIf { it.isNotEmpty() }?.let { Secondary(it) }
        }
    } else {
        Secondary(text)
    }
}
