package dev.ringlab.app.screens.live

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.ringlab.app.R
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.MonoMeta
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlDivider
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.ShortWithWhyContent
import dev.ringlab.app.design.components.WhyText
import dev.ringlab.app.design.components.NoteCard
import dev.ringlab.app.design.NoteKind
import dev.ringlab.app.design.components.SwitchRow
import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.ConnectionGateCard
import dev.ringlab.app.sensors.MeasureSession
import dev.ringlab.app.sensors.MeasureState
import dev.ringlab.app.sensors.RawPhase
import dev.ringlab.app.sensors.RawState
import dev.ringlab.app.ui.VendorReadingText
import dev.ringlab.app.ui.live.LiveModel
import dev.ringlab.core.MeasureKind
import dev.ringlab.app.ui.rings.RingTexts
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.design.components.WhyWords
import dev.ringlab.app.design.RlIcons
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi

/**
 * The raw signal (Live → Raw signal): the raw stream with its live graphs, Mark and Share CSV, the capture check
 * and, collapsed, the vendor's on-demand readings (debug). Plain, but everything on it is real data. The shell stops
 * the stream when this screen is left (c.leaveSensors()); nothing else here stops it.
 */
/** RingController's line when a raw action meets another ring action (frozen text, matched by its start). */
private const val RING_BUSY_PREFIX = "The ring is busy"
private const val RING_BUSY_TITLE = "Ring busy"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RawSignalScreen(c: RingController, nav: Nav, gate: ConnectionGate?) {
    val raw by c.raw.state.collectAsState()
    val measure by c.measure.state.collectAsState()
    // After a session ends, the capture check of the stored raw sessions (a database read).
    LaunchedEffect(raw.running) { if (!raw.running) c.refreshCaptureCheck() }

    RlScaffold(title = "Raw signal", onBack = nav::back) {
        if (!c.connected) {
            if (gate != null) {
                ConnectionGateCard(gate)
            } else {
                // A plain card; dashed stays for filled-in values.
                RlCard {
                    Text(
                        // v0.12: released: the spot checks and the raw stream are off and say why.
                        // v0.13: the remembered ring is not used on this phone: say so, with no Connect.
                        if (c.rememberedNeverHere && !c.connecting) {
                            dev.ringlab.app.service.ChoiceTexts.notUsed(c.lastRing?.label ?: "")
                        } else {
                            dev.ringlab.app.service.RingRelease.blockedReason(c.released && !c.connecting)
                                ?: if (c.connecting) LiveModel.CONNECTING else LiveModel.NOT_CONNECTED
                        },
                        style = RlType.bodyStrong, color = Rl.colors.ink,
                    )
                    // The line says "Tap Connect": the button is here, as on Live.
                    if (c.released && !c.connecting && !c.rememberedNeverHere) {
                        PrimaryButton(dev.ringlab.app.service.ReleaseTexts.CONNECT, onClick = { c.reconnect() })
                    }
                }
            }
        }
        if (c.sensorsStatus.isNotEmpty()) {
            // A blocked action is a WARN note with a title; other lines stay a plain card.
            val status = c.sensorsStatus
            if (status.startsWith(RING_BUSY_PREFIX)) {
                NoteCard(NoteKind.WARN, title = RING_BUSY_TITLE) {
                    Text(HomeTexts.stageWordsInline(status), style = RlType.body, color = Rl.colors.ink)
                }
            } else {
                RlCard { Text(status, style = RlType.body, color = Rl.colors.ink) }
            }
        }
        StreamCard(c, raw)
        RlCard {
            if (raw.phase == RawPhase.IDLE) {
                Secondary("Tap Start to see the signals.")
            } else {
                RawGraphs(raw.graphs, raw.withHr)
            }
        }
        // The line itself starts with "Capture check:"; no title above it.
        RlCard {
            for (line in LiveModel.captureLines(c.captureLine)) Secondary(line)
        }
        RlCard {
            // The title does not repeat the button.
            Text("Sensors", style = RlType.titleCardSmall, color = Rl.colors.ink)
            Secondary("Stops every sensor the app can stop.")
            // Stops everything, then sends every stop the app knows (a1 05 x2, a1 02, 1e 02, 6a ..).
            Row { OutlineButton("Switch sensors off", { c.switchSensorsOff() }, enabled = c.connected && !c.busy) }
        }
        VendorReadingsCard(c, raw, measure)
    }
}

/** The raw stream: status, Start / Stop / Mark / Share CSV, the heart-rate experiment switch and the fixed notes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StreamCard(c: RingController, raw: RawState) {
    val context = LocalContext.current
    RlCard {
        Overline("Raw sensor stream")
        Text(raw.statusLine(), style = RlType.bodyStrong, color = Rl.colors.ink)
        // The buttons wrap; nothing is cut at a large font.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Start", { c.startRaw() }, enabled = c.connected && !c.busy && !raw.running)
            OutlineButton("Stop", { c.stopRaw() }, enabled = raw.running && !raw.stopping)
            OutlineButton(
                "Mark" + if (raw.graphs.marks.isEmpty()) "" else " (${raw.graphs.marks.size})",
                { c.markRaw() }, enabled = raw.phase == RawPhase.STREAMING && !raw.stopping,
            )
            OutlineButton(
                "Share CSV",
                {
                    c.shareRawCsvIntent()?.let {
                        try {
                            context.startActivity(Intent.createChooser(it, "Share CSV"))
                        } catch (e: Exception) {
                            c.sensorsStatus = "No app can receive the file."
                        }
                    }
                },
                enabled = raw.rows > 0,
            )
        }
        SwitchRow(
            "also run heart rate (experimental)",
            "Untested: the ring may not run heart rate and raw together.",
            c.sensorsWithHr, { c.sensorsWithHr = it }, enabled = !raw.running,
        )
        ShortWithWhy(LiveModel.RAW_LIMIT_SHORT, LiveModel.RAW_LIMIT_NOTE)
        if (raw.experiment.isNotEmpty()) Text(raw.experiment, style = RlType.bodyStrong, color = Rl.colors.ink)
        if (raw.running) {
            Secondary("Screen stays on. Stops after 10 min or when you leave.")
        }
        Secondary("Mark: draws a numbered line on every graph.")
    }
}

/**
 * The vendor's on-demand readings, collapsed. Behind the banner; every value small, grey and
 * struck through, without "~" (v0.9: "~" marks an estimate; VendorReadingText): these are the ring software's own
 * figures, never the app's.
 */
@Composable
private fun VendorReadingsCard(c: RingController, raw: RawState, measure: MeasureState) {
    var vendorOpen by rememberSaveable { mutableStateOf(false) }
    val colors = Rl.colors
    RlCard(padding = PaddingValues(horizontal = RlDimens.cardPadH, vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { vendorOpen = !vendorOpen }.heightIn(min = RlDimens.buttonMedium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // One name for the section (as on Data). "Show" / "Hide" in the Why look.
            Text(RingTexts.VENDOR_OPEN, style = RlType.bodyStrong, color = colors.ink, modifier = Modifier.weight(1f))
            if (measure.running != null) {
                MonoMeta("running")
            } else {
                Text(if (vendorOpen) WhyWords.HIDE else WhyWords.SHOW, style = RlType.secondary, color = colors.accentInk)
                Icon(
                    if (vendorOpen) RlIcons.ExpandLess else RlIcons.ExpandMore, contentDescription = null,
                    tint = colors.accentInk, modifier = Modifier.size(16.dp),
                )
            }
        }
        // A running reading keeps the card open: its Stop button is never hidden.
        if (!vendorOpen && measure.running == null) return@RlCard
        RlDivider()
        // The vendor note in short, vendor_banner word for word behind "Why?".
        NoteCard(NoteKind.ALERT, Modifier.padding(top = 6.dp)) {
            // v0.11: a ring on firmware 1.0 gets the 1.0 words (its values are not made up, and not validated).
            val v1 = c.firmware10
            ShortWithWhy(
                stringResource(if (v1) R.string.vendor_short_v1 else R.string.vendor_short),
                stringResource(if (v1) R.string.vendor_banner_v1 else R.string.vendor_banner), style = RlType.bodyStrong, color = colors.ink,
            )
        }
        // One merged line; cannot_spo2 and cannot_stress word for word behind "Why?".
        ShortWithWhyContent(stringResource(R.string.raw_cannot_short)) {
            WhyText(stringResource(if (c.firmware10) R.string.cannot_spo2_v1 else R.string.cannot_spo2))
            WhyText(stringResource(if (c.firmware10) R.string.cannot_stress_v1 else R.string.cannot_stress))
        }
        Secondary("One at a time, up to 1½ min (HRV 2½). Hold still. Stops the raw stream and live heart rate.")
        val grey = colors.ink3
        val kinds = MeasureKind.entries.filter { it != MeasureKind.TEMPERATURE || c.temperatureAvailable }
        for (kind in kinds) {
            val outcome = measure.outcomes[kind]
            val runningThis = measure.running == kind
            RlDivider()
            Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlineButton(
                        MeasureSession.LABELS.getValue(kind), { c.startMeasure(kind) },
                        enabled = c.connected && !c.busy && measure.running == null && !raw.stopping,
                    )
                    if (runningThis) OutlineButton("Stop", { c.stopMeasure() })
                    if (outcome != null && !outcome.running && outcome.final) {
                        // v0.9: a vendor value is greyed and struck through, like every greyed value; never "~".
                        VendorReadingText.value(outcome)?.let {
                            Text(it, style = RlType.secondary.copy(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough), color = grey)
                        }
                    }
                }
                if (outcome != null) for (line in VendorReadingText.lines(outcome)) Text(line, style = RlType.secondary, color = grey)
            }
        }
        RlDivider()
        if (c.connected && !c.temperatureAvailable) {
            Secondary("Temperature is not offered: this ring's hardware string does not identify an R09.")
        }
        Secondary(
            "Results are stored greyed under Data and history.",
            Modifier.padding(bottom = 10.dp),
        )
    }
}
