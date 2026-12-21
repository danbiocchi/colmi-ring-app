package dev.ringlab.app.screens.rings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.BatteryGlyph
import dev.ringlab.app.design.components.NoRingBanner
import dev.ringlab.app.design.components.SyncIconButton
import dev.ringlab.app.ui.home.SyncButtons
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.collectAsState
import dev.ringlab.app.design.components.ConnectionHeader
import dev.ringlab.app.ui.ConnectionStatus
import java.time.LocalDateTime
import dev.ringlab.app.design.components.HeroCard
import dev.ringlab.app.design.components.LearningSegments
import dev.ringlab.app.design.components.LinkRow
import dev.ringlab.app.design.components.MonoMeta
import dev.ringlab.app.design.components.NavRow
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlDivider
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.ui.StatusKinds
import dev.ringlab.app.ui.StatusKind
import dev.ringlab.app.design.NoteKind
import dev.ringlab.app.design.components.NoteCard
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.TrustMark
import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.ConnectionGateCard
import dev.ringlab.app.screens.common.rememberModel
import dev.ringlab.app.ui.rings.HeroRow
import dev.ringlab.app.service.ReleaseTexts
import dev.ringlab.app.ui.rings.RingTexts
import dev.ringlab.app.ui.rings.RingsModel
import dev.ringlab.app.ui.rings.RingsView
import dev.ringlab.app.ui.rings.UsualProgress

/**
 * The Rings tab: the ring and what it gives at which grade, the other stored rings, "your usual" with the
 * calibration screens, then data, settings, the legend and the developer tools.
 */
@Composable
fun RingsScreen(c: RingController, nav: Nav, gate: ConnectionGate?, onBluetoothOff: () -> Unit) {
    // The calibration rows read c.health; it is built once here when no science pass has published it yet.
    LaunchedEffect(Unit) { if (!c.health.ready) c.refreshHealth() }
    // Rebuilt when the ring changes (a new ring's stored row) and when the connection comes or goes (a sync follows).
    val model by rememberModel(c, c.lastRing?.address, c.connected, c.syncing) { RingsModel.build(it) }
    val ring = c.lastRing
    val known = c.connected || c.connecting || ring != null

    RlScaffold(
        title = "Rings",
        // v0.10: the same sync button as on Home, top right (the same action as "Sync now": RingController.sync).
        actions = {
            // "synced today" from the Rings model (the same stored last sync as Home), so both buttons agree.
            SyncIconButton(
                SyncButtons.of(c.connected, c.syncing, c.busy, HomeTexts.syncGlyph(model?.syncedToday == true, c.syncing, c.homeNote), released = c.released),
                onClick = { c.sync() },
            )
        },
    ) {
        if (gate != null && !c.connected) ConnectionGateCard(gate)
        // A failure as an alert note, a risk as a warn note, else a plain line; the text is unchanged.
        if (c.ringStatus.isNotEmpty()) {
            when (StatusKinds.classify(c.ringStatus)) {
                StatusKind.ALERT -> NoteCard(NoteKind.ALERT, title = StatusKinds.title(c.ringStatus)) {
                    StatusKinds.displayBody(c.ringStatus).takeIf { it.isNotEmpty() }?.let { Secondary(it) }
                }
                StatusKind.WARN -> NoteCard(NoteKind.WARN, title = StatusKinds.title(c.ringStatus)) {
                    StatusKinds.displayBody(c.ringStatus).takeIf { it.isNotEmpty() }?.let { Secondary(it) }
                }
                else -> Secondary(c.ringStatus)
            }
        }

        // A failed connection is an alert note above the hero, not a line inside it.
        // v0.13: a failed pick sets both lines to the same words: said once.
        if (known && !c.connected && !c.released && StatusKinds.classify(c.homeStage) == StatusKind.ALERT && c.homeStage != c.ringStatus) {
            NoteCard(NoteKind.ALERT, title = StatusKinds.title(c.homeStage)) {
                StatusKinds.displayBody(c.homeStage).takeIf { it.isNotEmpty() }?.let { Secondary(it) }
                if (c.findHint) ShortWithWhy(HomeTexts.FIND_SHORT, RingController.FIND_HINT)
            }
        }
        if (known) {
            RingHero(
                c, model, connectAllowed = gate == null, onOpen = { nav.go(Dest.RingDetail) }, onBluetoothOff = onBluetoothOff,
                bluetoothOff = gate?.kind == ConnectionGate.Kind.BLUETOOTH_OFF, permission = gate?.kind == ConnectionGate.Kind.PERMISSION,
            )
        } else {
            // An empty state is a plain card.
            RlCard {
                ConnectionHeader(
                    ConnectionStatus.view(false, false, false, false, hasRing = false, batteryPercent = null, charging = false, lastSync = null, now = LocalDateTime.now()),
                    null,
                )
                // v0.9: the header already says "No ring yet" next to its ring and "+"; no second title.
                Secondary(RingsModel.NO_RING_BODY)
                PrimaryButton("Pick a ring", onClick = { nav.go(Dest.PickRing) })
            }
        }

        // Stored, not connected: a plain row (dashed means made up). The Data screen shows what each holds.
        for (other in model?.otherRings.orEmpty()) {
            LinkRow(other.title, other.sub, monoLine = other.address, onClick = {
                // The Data screen does the one read when it opens; here only the ring to show is set.
                c.dataDeviceId = other.id
                nav.go(Dest.Data)
            })
        }
        if (known) {
            LinkRow("Pick another ring", RingsModel.PICK_SUB, onClick = {
                c.pickAnotherRing()
                nav.go(Dest.PickRing)
            })
        }

        UsualCard(c, model?.usual, nav, hasRing = known)

        RlCard(spacing = 0.dp, padding = RowCardPadding) {
            // Without a ring there is no hero card to tap: the log of a failed connection stays reachable through this row.
            if (!known) NavRow(RingsModel.DETAIL_TITLE, RingsModel.DETAIL_SUB, onClick = { nav.go(Dest.RingDetail) }, divider = false)
            NavRow("Data and history", model?.dataSummary ?: RingsModel.DATA_FALLBACK, onClick = {
                // Opened from here the screen shows the current ring, also after another stored ring was looked at.
                c.dataDeviceId = null
                nav.go(Dest.Data)
            }, divider = !known)
            NavRow("Settings", RingsModel.SETTINGS_SUB, onClick = { nav.go(Dest.Settings) })
            NavRow(RingsModel.LEGEND_TITLE, RingsModel.LEGEND_SUB, onClick = { nav.go(Dest.TrustLegend) })
            NavRow("Developer", RingsModel.DEVELOPER_SUB, onClick = { nav.go(Dest.Developer) })
        }

        MonoMeta(RingTexts.version(c.appVersion), Modifier.fillMaxWidth().padding(top = 4.dp), color = Rl.colors.ink3)
    }
}

/** v0.10: ring gestures as a picture: a hand (on, accent) or a crossed hand (off, grey), read out in words. */
@Composable
private fun GesturesGlyph(on: Boolean) {
    Icon(
        if (on) RlIcons.GesturesOn else RlIcons.GesturesOff,
        contentDescription = if (on) RingTexts.GESTURES_ON else RingTexts.GESTURES_OFF,
        tint = if (on) Rl.colors.accent else Rl.colors.ink2, modifier = Modifier.size(22.dp),
    )
}

/** The hero: connection, last sync, the ring's name, its battery as the ring reported it, and the three grade rows. */
@Composable
private fun RingHero(
    c: RingController,
    model: RingsView?,
    connectAllowed: Boolean,
    onOpen: () -> Unit,
    onBluetoothOff: () -> Unit,
    bluetoothOff: Boolean = false,
    permission: Boolean = false,
) {
    val ring = c.lastRing
    val battery = c.battery?.takeIf { c.connected }
    val gesturesOn = c.gestureSettings.collectAsState().value.enabled
    // v0.9: the state at a glance: the ring badge (accent ring and a green dot when connected, a grey ring with a
    // slash when not) and one or two words. While not connected the stored data is "as of" the last sync.
    val view = ConnectionStatus.view(
        c.connected, c.connecting, gateBluetoothOff = bluetoothOff, gatePermission = permission, hasRing = true,
        batteryPercent = battery?.percent, charging = battery?.charging == true, lastSync = null, now = LocalDateTime.now(),
        released = c.released, // v0.12: the ring with a pause mark and "Released"
    )
    HeroCard(onClick = onOpen) {
        ConnectionHeader(
            view, c.ringName ?: ring?.label, Modifier.fillMaxWidth(),
            meta = if (c.syncing) "sync running" else if (view.connected) model?.synced ?: RingsModel.READING else model?.asOf ?: model?.synced ?: RingsModel.READING,
        )
        // v0.10: the ring model as a picture before its name.
        // With no battery line (not connected) the gestures glyph ends the name row, not a row of its own.
        val batteryLine = battery != null || c.connected
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(RlIcons.SmartRing, contentDescription = RingTexts.RING_PICTURE, tint = Rl.colors.ink2, modifier = Modifier.size(30.dp))
            Text(
                RingsModel.ringTitle(c.ringName.takeIf { c.connected || c.connecting }, ring?.label, c.ringAddress),
                style = RlType.displayName, color = Rl.colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (!batteryLine) {
                Spacer(Modifier.weight(1f))
                GesturesGlyph(gesturesOn)
            }
        }
        // v0.9: the battery only while connected and reported; no striped bar for "not known". v0.10: the battery and
        // the gestures as pictures (a battery glyph filled to its level, a hand on or crossed out).
        if (batteryLine) {
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (battery != null) {
                    BatteryGlyph(battery.percent, width = 30.dp)
                    MonoMeta(RingsModel.batteryText(battery.percent, battery.charging), color = Rl.colors.ink)
                } else {
                    MonoMeta(RingsModel.batteryText(null, false))
                }
                Spacer(Modifier.weight(1f))
                GesturesGlyph(gesturesOn)
            }
        }
        // v0.10: not connected: the no-ring-data picture (a greyed ring with a slash on the quiet pattern).
        // v0.12: a released ring is not "lost": no crossed-ring picture; the header's pause mark says it.
        if (!c.connected && !c.connecting && !c.released) NoRingBanner(HomeTexts.NO_RING_DATA_PICTURE, Modifier.padding(top = 10.dp), height = 80.dp)

        // v0.12: "Release ring" in the hero while the app holds or is getting the ring (a PC tool needs it).
        if (c.releaseOffered && c.connected) {
            OutlineButton(ReleaseTexts.RELEASE, onClick = { c.release() }, modifier = Modifier.padding(top = 10.dp))
        }

        if (!c.connected) {
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // A failure and its tip stand in the alert note above the hero; other stages stay here.
                val failed = StatusKinds.classify(c.homeStage) == StatusKind.ALERT
                if (c.rememberedNeverHere) {
                    // v0.13: on this phone's never list: no Connect (Settings has "Allow again").
                    Text(dev.ringlab.app.service.ChoiceTexts.notUsed(ring?.label ?: ""), style = RlType.secondary, color = Rl.colors.ink)
                } else if (c.released) {
                    // v0.12: released: the one line; Connect is the way back.
                    Text(ReleaseTexts.RELEASED_LINE, style = RlType.secondary, color = Rl.colors.ink)
                } else {
                    // v0.13: after a failed pick, Connect means the remembered ring: the line names it.
                    if (c.pickHeld && ring != null) Text(dev.ringlab.app.service.ChoiceTexts.notConnected(ring.label), style = RlType.secondary, color = Rl.colors.ink)
                    if (c.homeStage.isNotEmpty() && !failed) Secondary(HomeTexts.stageWords(c.homeStage))
                    // As on Home, a short tip; the full hint word for word behind "Why?".
                    if (c.findHint && !failed) ShortWithWhy(HomeTexts.FIND_SHORT, RingController.FIND_HINT)
                }
                when {
                    c.connecting -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlineButton("Cancel", onClick = { c.disconnect() })
                        OutlineButton(ReleaseTexts.RELEASE, onClick = { c.release() })
                    }
                    ring != null && connectAllowed && !c.rememberedNeverHere -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(
                            if (c.homeStage.isEmpty() || c.released || c.pickHeld) "Connect" else "Try again",
                            onClick = { if (c.bluetoothOn()) c.reconnect() else onBluetoothOff() },
                        )
                        // v0.12: the background connection waits for the ring: it can be released too.
                        if (c.releaseOffered) OutlineButton(ReleaseTexts.RELEASE, onClick = { c.release() })
                    }
                }
            }
        }

        Column(Modifier.padding(top = 10.dp)) {
            RlDivider()
            val rows = model?.heroRows
            if (rows == null) {
                Secondary(RingsModel.READING, Modifier.padding(top = 8.dp))
            } else {
                Column(Modifier.padding(top = 4.dp)) { for (row in rows) GradeRow(row) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Text(RingsModel.DETAIL_TITLE, style = RlType.chipSmall, color = Rl.colors.accentInk)
            Icon(RlIcons.ChevronRight, contentDescription = null, tint = Rl.colors.accentInk, modifier = Modifier.size(RlDimens.chevron))
        }
    }
}

/** A card of rows: the rows bring their own vertical padding (4 dp around them). */
private val RowCardPadding = PaddingValues(horizontal = RlDimens.cardPadH, vertical = 4.dp)

/** One "what this ring gives" row: the mark, the metrics, the grade words under them (sans, left). */
@Composable
private fun GradeRow(row: HeroRow) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TrustMark(row.mark, Modifier.padding(top = 4.dp))
        Column(Modifier.weight(1f)) {
            Text(row.title, style = RlType.secondary.copy(fontWeight = RlType.bodyStrong.fontWeight), color = Rl.colors.ink)
            Text(row.badge, style = RlType.secondary, color = Rl.colors.ink2)
        }
    }
}

/** "Your usual": how far the learning is, then the screens that calibrate and check the ring. */
@Composable
private fun UsualCard(c: RingController, usual: UsualProgress?, nav: Nav, hasRing: Boolean) {
    val ready = c.health.ready
    val cal = c.health.calibration
    RlCard(spacing = 0.dp, padding = RowCardPadding) {
        Column(Modifier.padding(top = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(usual?.title ?: "Your usual", style = RlType.bodyStrong, color = Rl.colors.ink)
                // With no ring there is nothing to read: words, no bar.
                val meta = if (!hasRing) RingsModel.NO_RING_TITLE else usual?.meta ?: RingsModel.READING
                if (meta.isNotEmpty()) MonoMeta(meta)
            }
            // Still reading: the segments stay empty; nothing is filled in.
            if (hasRing) LearningSegments(usual?.have ?: 0, usual?.need ?: RingsModel.usual(null).need)
            if (usual != null && hasRing) Secondary(usual.body)
        }
        NavRow(
            "Counted walks", RingsModel.walksSub(ready, cal), onClick = { nav.go(Dest.CountedWalk) },
            value = if (ready) RingsModel.walksValue(cal) else null,
        )
        NavRow("Reference readings", RingsModel.referencesSub(ready, cal), onClick = { nav.go(Dest.References) })
        NavRow("Profile and free days", RingsModel.profileSub(ready, cal), onClick = { nav.go(Dest.Profile) })
        NavRow("Reset your usual", RingsModel.RESET_SUB, onClick = { nav.go(Dest.ResetUsual) })
    }
}
