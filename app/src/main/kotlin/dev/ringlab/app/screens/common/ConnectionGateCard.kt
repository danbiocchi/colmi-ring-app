package dev.ringlab.app.screens.common

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.NoteCard
import dev.ringlab.app.design.components.NoRingBanner
import dev.ringlab.app.design.NoteKind
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.ui.home.HomeTexts

/**
 * What stands in the way of Bluetooth (the permission is missing, or Bluetooth is off), with the buttons to remove it.
 * Shown on Home, Live, Rings and the first step of the first run. Nothing is sent to a ring from here.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectionGateCard(gate: ConnectionGate, showRing: Boolean = false) {
    val c = Rl.colors
    // A status note: the title says what stands in the way, the body what to do, the buttons as before.
    // [showRing] (Home, a ring is known): the same no-ring-data picture as the not-connected card, above
    // the card's own words. The card keeps its warn or alert frame.
    when (gate.kind) {
        ConnectionGate.Kind.PERMISSION -> NoteCard(NoteKind.WARN, title = "Permission needed") {
            if (showRing) NoRingBanner(HomeTexts.NO_RING_DATA_PICTURE, height = 72.dp)
            val lines = HomeTexts.permissionLines(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            Text(lines.first(), style = RlType.body, color = c.ink)
            PrimaryButton("Grant permission", onClick = gate.onGrant)
            for (line in lines.drop(1)) Text(line, style = RlType.secondary, color = c.ink2)
            if (gate.note.isNotEmpty()) Text(gate.note, style = RlType.secondary, color = c.ink)
        }
        // "Bluetooth is off" is a failure everywhere (StatusKinds says ALERT too).
        ConnectionGate.Kind.BLUETOOTH_OFF -> NoteCard(NoteKind.ALERT, title = HomeTexts.BLUETOOTH_OFF_TITLE) {
            if (showRing) NoRingBanner(HomeTexts.NO_RING_DATA_PICTURE, height = 72.dp)
            Text(HomeTexts.BLUETOOTH_OFF, style = RlType.body, color = c.ink)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton("Bluetooth settings", onClick = gate.onBluetoothSettings)
                OutlineButton("Check again", onClick = gate.onCheckAgain)
            }
            if (gate.note.isNotEmpty()) Text(gate.note, style = RlType.secondary, color = c.ink)
        }
    }
}
