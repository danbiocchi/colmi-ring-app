package dev.ringlab.app.screens.live

import dev.ringlab.app.ui.home.HomeTexts
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.TrustMark
import dev.ringlab.app.ui.Estimate
import dev.ringlab.app.design.components.NoDataBox
import dev.ringlab.app.design.components.HeroCard
import dev.ringlab.app.design.components.MonoMeta
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.PulseDot
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlDivider
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.TextLink
import dev.ringlab.app.design.components.Waveform
import dev.ringlab.app.live.LivePhase
import dev.ringlab.app.live.LiveState
import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.ConnectionGateCard
import dev.ringlab.app.screens.common.rememberModel
import dev.ringlab.app.sensors.GraphMath
import dev.ringlab.app.sensors.RawState
import dev.ringlab.app.ui.live.LiveModel
import dev.ringlab.app.ui.live.LiveReading
import dev.ringlab.app.design.components.ValidationBadge
import dev.ringlab.app.ui.ScienceText
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.delay
import dev.ringlab.app.service.ChoiceTexts

/**
 * The Live tab: the live heart rate as the ring estimates it (grade B, never A), the readings of the last
 * 60 seconds, a summary of the raw signal with the way to its screen, the capture check and the recent workouts.
 * Nothing here starts a stream by itself; Stop live and Resume live are the controller's own actions.
 */
@Composable
fun LiveScreen(c: RingController, nav: Nav, gate: ConnectionGate?) {
    val liveState by c.live.state.collectAsState()
    val raw by c.raw.state.collectAsState()
    val workouts by rememberModel(c) { LiveModel.workoutsLine(it) }
    // The capture check of the stored raw sessions (a database read on the controller's IO section).
    LaunchedEffect(Unit) { c.refreshCaptureCheck() }

    RlScaffold(title = "Live") {
        if (gate != null && !c.connected) ConnectionGateCard(gate)
        LiveHero(c, liveState)
        RawSummaryCard(raw) { nav.go(Dest.RawSignal) }
        CaptureCheckCard(c.captureLine)
        workouts?.let { line ->
            // The frozen line already names the workouts; no repeated overline.
            RlCard { Secondary(line) }
        }
        // The one link to the legend.
        TextLink(HomeTexts.LEGEND_LINK, onClick = { nav.go(Dest.TrustLegend) })
    }
}

@Composable
private fun LiveHero(c: RingController, liveState: LiveState) {
    val measuring = liveState.phase == LivePhase.MEASURING
    val showsValue = c.connected && measuring && liveState.bpm != null

    // The readings of the last 60 s, kept while this screen is shown. One entry per real value the session reports.
    var readings by remember { mutableStateOf(emptyList<LiveReading>()) }
    var nowMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(liveState.readings, showsValue) {
        val bpm = liveState.bpm
        if (showsValue && bpm != null && liveState.readings > 0) {
            val at = SystemClock.elapsedRealtime() - (liveState.secondsSinceReading ?: 0) * 1000L
            if (readings.lastOrNull()?.tMs != at) readings = LiveModel.add(readings, LiveReading(at, bpm))
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            nowMs = SystemClock.elapsedRealtime()
            readings = LiveModel.trim(readings, nowMs)
        }
    }
    val wave = LiveModel.wave(readings, nowMs)

    HeroCard {
        val colors = Rl.colors
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PulseDot(active = showsValue)
            Overline(LiveModel.OVERLINE)
        }
        val value = LiveModel.heroValue(c.connected, measuring, liveState.bpm)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Bottom) {
            if (value == LiveModel.NO_VALUE) {
                // Words instead of the big dash; the grade chip waits for a value (the overline dot stays).
                Text(LiveModel.NO_READING, style = RlType.titleScreen, color = colors.ink2)
            } else {
                // v0.9: "~72 bpm" and the half mark: an estimate from the ring, without a chip of words.
                Text(Estimate.mark(value, LiveModel.MARK), style = RlType.displayLive, color = colors.ink, modifier = Modifier.alignByBaseline())
                Spacer(Modifier.width(8.dp))
                Text("bpm", style = RlType.titleCardSmall, color = colors.ink2, modifier = Modifier.alignByBaseline())
                Spacer(Modifier.width(8.dp))
                TrustMark(LiveModel.MARK, Modifier.padding(bottom = 10.dp))
            }
        }
        // A shown value carries the one validation mark of the card.
        LiveModel.heroValidation(value)?.let { ValidationBadge(it, validated = false, Modifier.padding(top = 4.dp)) }
        // The last 60 s. Seconds without a reading stay empty; with none at all the box is the flat no-data box.
        Box(Modifier.fillMaxWidth().padding(top = 12.dp).height(72.dp)) {
            if (LiveModel.waveEmpty(wave)) {
                NoDataBox(Modifier.fillMaxSize())
            } else {
                val bounds = LiveModel.waveBounds(wave)
                Waveform(wave, Modifier.fillMaxSize(), color = colors.accent, strokeWidth = 2.5.dp, min = bounds?.first, max = bounds?.second)
            }
        }
        // The axis row holds the two ends and, when there are readings, their range
        // in the middle (one line, centred). With none, the no-data box and the "No reading" title already say so.
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(LiveModel.WAVE_FROM, style = RlType.monoAxis, color = colors.ink2, maxLines = 1)
            Text(
                LiveModel.waveRange(readings, nowMs).orEmpty(), style = RlType.monoAxis, color = colors.ink2,
                textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
            )
            Text(LiveModel.WAVE_TO, style = RlType.monoAxis, color = colors.ink2, maxLines = 1)
        }
        RlDivider(Modifier.padding(vertical = 12.dp))
        Text(
            // With the Connect button under it, the line does not repeat the instruction.
            LiveModel.statusLine(c.connected, c.connecting, liveState.statusLine())
                .let { if (!c.connected && !c.connecting && c.lastRing != null) LiveModel.NOT_CONNECTED_SHORT else it }
                // v0.12: released: live is off and says why; Connect below is the way back.
                .let { dev.ringlab.app.service.RingRelease.blockedReason(c.released && !c.connected && !c.connecting) ?: it }
                // v0.13: the remembered ring is not used on this phone: say so; Connect would only refuse.
                .let { if (c.rememberedNeverHere && !c.connected && !c.connecting) ChoiceTexts.notUsed(c.lastRing?.label ?: "") else it },
            style = RlType.secondary, color = colors.ink,
        )
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                c.connected && liveState.running -> OutlineButton("Stop live", { c.stopLive() })
                // "Start live" when live never ran in this session; same action.
                c.connected -> PrimaryButton(
                    if (liveState.phase == LivePhase.IDLE) "Start live" else "Resume live", { c.resumeLive() }, enabled = !c.busy,
                )
                c.connecting -> OutlineButton("Cancel", { c.disconnect() })
                c.lastRing != null && !c.rememberedNeverHere -> PrimaryButton("Connect", { c.reconnect() })
            }
        }
    }
}

/** The raw signal in short: the optical channel and the movement of the newest raw stream, and the way to its screen. */
@Composable
private fun RawSummaryCard(raw: RawState, onOpen: () -> Unit) {
    val colors = Rl.colors
    val g = raw.graphs
    val optical = LiveModel.opticalWave(g.ppg.map { it.value })
    val hasData = g.accel.isNotEmpty() || optical.any { !it.isNaN() }
    RlCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Overline("Raw signal", Modifier.weight(1f))
            // While streaming the status line below gives the rate; the meta stays for a stopped stream.
            if (hasData && !raw.running) MonoMeta(LiveModel.rateText(raw.rawRate))
        }
        if (!hasData) {
            Secondary(LiveModel.RAW_OFF)
        } else {
            if (LiveModel.waveEmpty(optical)) NoDataBox(Modifier.fillMaxWidth().height(64.dp))
            else Waveform(optical, Modifier.fillMaxWidth().height(64.dp), color = colors.ink, strokeWidth = 1.5.dp)
            RlDivider(Modifier.padding(vertical = 4.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // A short overline; the key of the three lines is the line under the graph.
                Overline("Movement", Modifier.weight(1f))
                MonoMeta(LiveModel.movementWord(g.accel.lastOrNull()?.magnitude))
            }
            val limit = GraphMath.ACCEL_AXIS_G.toFloat()
            Box(Modifier.fillMaxWidth().height(64.dp)) {
                if (g.accel.size < 2) {
                    NoDataBox(Modifier.fillMaxSize())
                } else {
                    Waveform(g.accel.map { it.g1.toFloat() }, Modifier.fillMaxSize(), color = colors.ink, strokeWidth = 1.2.dp, min = -limit, max = limit)
                    Waveform(g.accel.map { it.g2.toFloat() }, Modifier.fillMaxSize(), color = colors.ink2, strokeWidth = 1.2.dp, min = -limit, max = limit)
                    Waveform(g.accel.map { it.g3.toFloat() }, Modifier.fillMaxSize(), color = colors.ink3, strokeWidth = 1.2.dp, min = -limit, max = limit)
                }
            }
            Secondary(LiveModel.AXES_KEY)
            Secondary(if (raw.running) raw.statusLine() else LiveModel.RAW_LAST)
        }
        TextLink("Raw signal →", onOpen)
    }
}

/** The capture check: the verdict as the controller words it. No run counter and no button. */
@Composable
private fun CaptureCheckCard(captureLine: String) {
    // The line itself starts with "Capture check:"; no title above it.
    RlCard {
        for (line in LiveModel.captureLines(captureLine)) Secondary(line)
    }
}
