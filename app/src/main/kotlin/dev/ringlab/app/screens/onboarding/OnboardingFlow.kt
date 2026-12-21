package dev.ringlab.app.screens.onboarding

import dev.ringlab.app.ui.rings.RingTexts
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.NoDataBox
import dev.ringlab.app.design.components.HeroCard
import dev.ringlab.app.design.components.LinkRow
import dev.ringlab.app.design.components.MonoBlock
import dev.ringlab.app.design.components.MonoMeta
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.Why
import dev.ringlab.app.design.components.RlDivider
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.SwitchRow
import dev.ringlab.app.design.components.TextLink
import dev.ringlab.app.design.components.TrustLegendCard
import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.screens.common.ConnectionGateCard
import dev.ringlab.app.screens.common.rememberModel
import androidx.activity.compose.BackHandler
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.SegmentBar
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.ui.home.OnboardingDays
import dev.ringlab.app.ui.home.OnboardingModel

/** "Onboarding finished", kept in a UI-only preferences file (nothing the ring or the science reads). */
object OnboardingPrefs {
    private const val FILE = "ringlab_ui"
    private const val KEY_DONE = "onboarding_done"

    fun done(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_DONE, false)

    fun setDone(context: Context) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_DONE, true).apply()
    }
}

/**
 * First run: step 1 permission, Bluetooth and pick a ring; step 2 the first sync, day by day; step 3 the
 * legend of the marks, then Start. The shell shows it only when no ring is remembered and it was never finished.
 * Every ring contact here is one the user starts (Scan, tap a ring, Sync now); the flow starts none by itself.
 */
@Composable
fun OnboardingFlow(c: RingController, gate: ConnectionGate?, onDone: () -> Unit) {
    val context = LocalContext.current
    var reached by rememberSaveable { mutableIntStateOf(1) }
    // A ring that connected once has been picked: a later drop of the link does not send the user back to step 1.
    LaunchedEffect(c.connected) { if (c.connected && reached < 2) reached = 2 }
    val step = OnboardingModel.step(reached, c.connected)
    val finish = {
        OnboardingPrefs.setDone(context)
        onDone()
    }
    // The system back gesture goes one step back; it leaves the app only from the first step.
    BackHandler(enabled = step > 1) { OnboardingModel.backFrom(step, c.connected)?.let { reached = it } }
    // The header is part of the content (a mono overline, then the 28 sp title); there is no screen title row.
    RlScaffold(title = "") {
        Overline(OnboardingModel.stepLabel(step))
        when (step) {
            1 -> PickRingStep(c, gate, onSkip = { reached = 3 })
            2 -> FirstSyncStep(c, onContinue = { reached = 3 })
            else -> LegendStep(onStart = finish)
        }
    }
}

@Composable
private fun StepTitle(text: String) {
    Text(text, style = RlType.titleOnboarding, color = Rl.colors.ink)
}

// ---------------------------------------------------------------- step 1: permission, Bluetooth, pick a ring

@Composable
private fun PickRingStep(c: RingController, gate: ConnectionGate?, onSkip: () -> Unit) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    var note by rememberSaveable { mutableStateOf("") }
    val colors = Rl.colors
    StepTitle(OnboardingModel.TITLE_RING)
    if (gate != null) {
        ConnectionGateCard(gate)
    } else {
        // A scan failure is an alert note, as on Pick a ring.
        dev.ringlab.app.screens.rings.RingStatusNote(c.ringStatus)
        RlCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    if (c.scanning) RingTexts.SCANNING else "Scan",
                    onClick = {
                        if (c.bluetoothOn()) {
                            note = ""
                            c.startScan()
                        } else {
                            note = OnboardingModel.SCAN_BLUETOOTH_OFF
                        }
                    },
                    enabled = !c.scanning && !c.connecting,
                )
                if (c.connecting) OutlineButton("Cancel", onClick = { c.disconnect() })
            }
            if (c.connecting) Text("Connecting…", style = RlType.body, color = colors.ink)
            if (note.isNotEmpty()) Text(note, style = RlType.body, color = colors.ink)
            // The switch, then the notes, in the same order as Pick a ring.
            SwitchRow(OnboardingModel.ALL_DEVICES, null, showAll, { showAll = it })
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) Secondary(OnboardingModel.SCAN_LOCATION)
            Secondary(OnboardingModel.SCAN_HINT)
        }
        val rings = c.found.values
            .filter { showAll || it.model != null }
            .sortedWith(compareBy({ -it.rssi }, { it.address }))
        if (rings.isEmpty() && !c.scanning) {
            // An empty list is a plain card.
            RlCard { Text(OnboardingModel.SCAN_EMPTY, style = RlType.body, color = colors.ink2) }
        }
        for (ring in rings) {
            // v0.13: a ring on this phone's never list is greyed and cannot be tapped.
            val never = c.isNeverHere(ring.address)
            LinkRow(
                title = ring.name ?: "(no name)",
                sub = if (never) dev.ringlab.app.service.ChoiceTexts.NOT_USED else OnboardingModel.ringLine(ring.rssi, ring.model),
                onClick = { c.connect(ring) },
                icon = RlIcons.FoundRing, monoLine = ring.address, enabled = !never,
            )
        }
    }
    TextLink("Skip for now →", onClick = onSkip)
}

// ---------------------------------------------------------------- step 2: the first sync

@Composable
private fun FirstSyncStep(c: RingController, onContinue: () -> Unit) {
    val gesturesOn = c.gestureSettings.collectAsState().value.enabled
    val background = c.stayConnected || gesturesOn
    // Rebuilt when a sync ends (c.syncing) as well as when the Home read changes.
    val days by rememberModel(c, c.syncing, c.home) { OnboardingModel.build(it) }
    val colors = Rl.colors
    StepTitle(OnboardingModel.TITLE_SYNC)
    Text(OnboardingModel.SYNC_INTRO, style = RlType.body, color = colors.ink2)
    HeroCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (c.syncing) {
                // One title on the step ("First sync"); the hero names the stage in
                // plain words, sans. The sync reports what it is doing, not a percentage per day.
                val line = c.homeNote.ifEmpty { c.syncText.lineSequence().firstOrNull().orEmpty() }
                Text(HomeTexts.stageWords(line).ifBlank { HomeTexts.SYNC_RUNNING }, style = RlType.headline, color = Rl.colors.ink)
                Text(HomeTexts.syncRunningLine(background), style = RlType.secondarySmall, color = Rl.colors.ink2)
            }
            DayList(days)
        }
    }
    if (!c.syncing) {
        if (c.homeNote.isNotEmpty()) Secondary(c.homeNote)
        if (!c.connected) Secondary(OnboardingModel.SYNC_NOT_CONNECTED)
    }
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(RlIcons.Info, contentDescription = null, tint = colors.ink2, modifier = Modifier.size(18.dp))
        Text(OnboardingModel.GAPS_INFO, style = RlType.secondarySmall, color = colors.ink2, modifier = Modifier.weight(1f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!c.syncing) {
            PrimaryButton("Sync now", onClick = { c.sync() }, enabled = c.connected && !c.busy, height = RlDimens.buttonLarge, icon = RlIcons.Sync)
        }
        OutlineButton(OnboardingModel.continueLabel(c.syncing, background), onClick = onContinue, height = RlDimens.buttonLarge)
    }
    // The first-sync report, word for word, behind "Details"; the day list and Continue stay visible.
    if (!c.syncing && c.syncText.isNotEmpty()) {
        // The toggle stands on its own, not alone in an empty card.
        Why(label = OnboardingModel.DETAILS) { MonoBlock(c.syncText) }
    }
}

/** The big count and one row per day: stored, or no data (the no-data pattern, crossed rings). Never a share or a guess. */
@Composable
private fun DayList(days: OnboardingDays?) {
    val colors = Rl.colors
    if (days == null) {
        Text(OnboardingModel.NOT_READ, style = RlType.body, color = colors.ink2)
        return
    }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(days.stored.toString(), style = RlType.displayClock, color = colors.ink)
        Text(days.caption, style = RlType.body, color = colors.ink2, modifier = Modifier.weight(1f))
    }
    // The count again as a bar: days that hold data out of the days looked at. A real count, no guess.
    if (days.days.isNotEmpty()) SegmentBar(days.stored / days.days.size.toFloat(), color = colors.accent)
    Column {
        for (day in days.days) {
            RlDivider()
            Row(Modifier.fillMaxWidth().heightIn(min = 34.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(day.label, style = RlType.body, color = colors.ink, modifier = Modifier.weight(1f))
                if (day.stored) {
                    Icon(RlIcons.Check, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                } else {
                    NoDataBox(Modifier.size(width = 28.dp, height = 12.dp))
                }
                Box(Modifier.width(8.dp))
                // A word, in sans; the column grows with the font.
                Text(day.text, style = RlType.secondary, color = colors.ink2, modifier = Modifier.widthIn(min = 58.dp))
            }
        }
    }
}

// ---------------------------------------------------------------- step 3: the legend

@Composable
private fun LegendStep(onStart: () -> Unit) {
    StepTitle(OnboardingModel.TITLE_LEGEND)
    TrustLegendCard(rows = dev.ringlab.app.ui.TrustModel.FIRST_RUN_LEGEND)
    LearnsYourUsualHero(detail = false)
    PrimaryButton("Start", onClick = onStart, modifier = Modifier.fillMaxWidth(), height = RlDimens.buttonLarge)
}
