package dev.ringlab.app.screens.rings

import dev.ringlab.app.design.components.MonoLine
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.ringlab.app.R
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.MonoBlock
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.QuietCard
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlDialog
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.Why
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.service.ReleaseTexts
import dev.ringlab.app.service.RingRelease
import dev.ringlab.app.ui.rings.RingTexts
import dev.ringlab.app.ui.rings.RingsModel
import dev.ringlab.core.Protocol

/**
 * The ring itself: what it reported about itself, the actions on it (read settings, flash, sync, full sync, switch
 * on all measurements behind a dialog that lists the exact packets), the reports of those actions and the log.
 * Every action is the v0.6 controller call; nothing is sent without a tap.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RingDetailScreen(c: RingController, nav: Nav) {
    val canAct = c.connected && !c.busy
    val ring = c.lastRing

    // Nothing is written to the ring before the user has seen these packets and confirmed.
    c.pendingPlan?.let { plan ->
        RlDialog(
            title = RingTexts.PLAN_TITLE,
            confirmLabel = RingTexts.PLAN_CONFIRM,
            onConfirm = { c.confirmEnableAll() },
            dismissLabel = "Cancel",
            onDismiss = { c.cancelEnableAll() },
        ) {
            Text(RingTexts.planIntro(c.ringName ?: c.ringAddress), style = RlType.body, color = Rl.colors.ink)
            for ((label, packet) in plan) {
                Column {
                    Text(label, style = RlType.secondary, color = Rl.colors.ink)
                    MonoBlock(RingTexts.spacedHex(Protocol.toHex(packet)))
                }
            }
            if (c.pendingPlanNote.isNotEmpty()) Text(c.pendingPlanNote, style = RlType.bodyStrong, color = Rl.colors.ink)
            Secondary(RingTexts.PLAN_BATTERY)
        }
    }

    RlScaffold(title = RingsModel.ringTitle(c.ringName, ring?.label, c.ringAddress), onBack = nav::back, scroll = false) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(RlDimens.cardGap)) {
                    if (c.ringStatus.isNotEmpty()) Secondary(c.ringStatus)

                    // A ring paired as an input device is still connected by the phone itself.
                    val unmet by c.phoneState.unmetRequirements.collectAsState()
                    val limits = ReleaseTexts.limits(RingRelease.pairedAsInput(unmet))
                    RlCard {
                        Overline(RingsModel.connectionWord(c.connected, c.connecting, c.released))
                        val caps = c.capabilities
                        val battery = c.battery
                        // The device block only once a ring is known (no ring: every field would be empty).
                        if (c.ringAddress != null || ring != null) MonoBlock(
                            RingTexts.deviceInfo(
                                name = c.ringName ?: ring?.name, address = c.ringAddress ?: ring?.address, model = c.ringModel,
                                hardware = c.hardware, firmware = c.firmware,
                                batteryPercent = battery?.percent, charging = battery?.charging == true,
                                capabilities = caps?.let { RingTexts.capabilityNames(it.supportsTemperature, it.realtekMcu, it.supportsHrv, it.supportsStress) },
                                capabilitiesHex = caps?.rawHex,
                                // Not connected: "-", not "no reply" (the app did not ask the ring).
                                connected = c.connected,
                            ),
                        )
                        if (!c.connected && !c.connecting) {
                            if (c.rememberedNeverHere) {
                                // v0.13: on this phone's never list: no Connect here; Settings has "Allow again".
                                Text(dev.ringlab.app.service.ChoiceTexts.notUsed(ring?.label ?: ""), style = RlType.body, color = Rl.colors.ink)
                            } else if (c.released) {
                                // v0.12: released: the one line, what it does not do behind a tap, and Connect.
                                Text(ReleaseTexts.RELEASED_LINE, style = RlType.body, color = Rl.colors.ink)
                                ShortWithWhy("", limits, label = ReleaseTexts.LIMITS_LABEL)
                            } else {
                                Secondary(RingTexts.NOT_CONNECTED)
                            }
                            // v0.12: Connect here too (clears a released flag, then connects as Home's Connect does).
                            if (ring != null && !c.rememberedNeverHere) PrimaryButton(ReleaseTexts.CONNECT, onClick = { c.reconnect() })
                        }
                    }

                    RlCard(spacing = 10.dp) {
                        Overline("Actions")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrimaryButton("Sync", onClick = { c.sync() }, enabled = canAct, icon = RlIcons.Sync)
                            OutlineButton("Full sync (15 days)", onClick = { c.fullSync() }, enabled = canAct)
                        }
                        if (c.syncing) Secondary(RingTexts.SYNC_RUNNING)
                        // v0.12: the actions are off while released, and say why (they never reconnect by themselves).
                        RingRelease.blockedReason(c.released)?.let { Secondary(it) }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlineButton("Read settings", onClick = { c.readSettings() }, enabled = canAct)
                            OutlineButton("Flash LED", onClick = { c.flashLed() }, enabled = canAct)
                        }
                        OutlineButton("Switch on all measurements", onClick = { c.prepareEnableAll() }, enabled = canAct)
                        // The short note, ring_measurements_note word for word behind "Why?".
                        // v0.11: the 1.0 note for a ring on firmware 1.0.
                        ShortWithWhy(
                            stringResource(if (c.firmware10) R.string.ring_note_short_v1 else R.string.ring_note_short),
                            stringResource(if (c.firmware10) R.string.ring_measurements_note_v1 else R.string.ring_measurements_note),
                        )
                        // v0.12: "Release ring" replaces Disconnect: the app then stays away (also after a restart) until
                        // Connect. While connecting, Cancel stops only this try; Release keeps it away.
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (c.connecting) OutlineButton("Cancel", onClick = { c.disconnect() })
                            // Also when not connected, and while a newly picked ring connects.
                            if (c.connecting || c.releaseOffered) OutlineButton(ReleaseTexts.RELEASE, onClick = { c.release() })
                        }
                        // What it does not do, behind one labelled toggle (the screen keeps its word ceiling).
                        if (c.connecting || c.releaseOffered) ShortWithWhy("", limits, label = ReleaseTexts.LIMITS_SHORT_LABEL)
                        Secondary(RingTexts.ONE_THING_NOTE)
                    }

                    // These blocks wrap; nothing scrolls sideways or is cut off.
                    if (c.settingsText.isNotEmpty()) {
                        RlCard {
                            Overline("Ring settings, as read")
                            MonoBlock(c.settingsText)
                        }
                    }
                    if (c.syncText.isNotEmpty()) {
                        // The report stays, behind "Show sync report"; the same text word for word.
                        QuietCard {
                            Why(label = RingTexts.SHOW_SYNC_REPORT) { MonoBlock(c.syncText) }
                        }
                    }
                    // With no line, the header says so instead of standing over nothing.
                    Overline(RingTexts.LOG_TITLE, Modifier.padding(top = 4.dp, bottom = 6.dp))
                    if (c.log.isEmpty()) Secondary(RingTexts.LOG_EMPTY)
                }
            }
            // Each log line wraps (indented after its first line); nothing is cut at the screen edge.
            val lines = c.log
            items(lines.size) { index -> MonoLine(lines[lines.size - 1 - index], color = Rl.colors.ink2) }
        }
    }
}
