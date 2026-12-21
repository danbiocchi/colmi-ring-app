package dev.ringlab.app.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import dev.ringlab.app.RingController
import androidx.compose.ui.platform.LocalDensity
import dev.ringlab.app.design.components.LabelValueRows
import dev.ringlab.app.design.components.ProgressLine
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.ShortWithWhyContent
import dev.ringlab.app.design.components.WhyText
import dev.ringlab.app.design.components.WhyToggle
import dev.ringlab.app.design.components.WhyWords
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.StatusKind
import dev.ringlab.app.ui.StatusKinds
import dev.ringlab.app.design.NoteKind
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.GradeBadge
import dev.ringlab.app.design.components.HeroCard
import dev.ringlab.app.design.components.LearningSegments
import dev.ringlab.app.design.components.MetricCard
import dev.ringlab.app.design.components.MonoBlock
import dev.ringlab.app.design.components.NoteCard
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.QuietCard
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlDivider
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.SleepWindowBar
import dev.ringlab.app.design.components.SmallPill
import dev.ringlab.app.design.components.ConnectionPill
import dev.ringlab.app.design.components.ConnectionHeader
import dev.ringlab.app.service.ReleaseTexts
import dev.ringlab.app.service.ChoiceTexts
import dev.ringlab.app.service.RingRelease
import dev.ringlab.app.design.components.IconOverline
import dev.ringlab.app.design.components.NoRingBanner
import dev.ringlab.app.design.components.SyncIconButton
import dev.ringlab.app.ui.home.SyncButtons
import dev.ringlab.app.ui.ConnectionStatus
import dev.ringlab.app.design.components.TagChip
import dev.ringlab.app.design.components.TextLink
import dev.ringlab.app.design.components.TrustMark
import dev.ringlab.app.design.components.UsualBar
import dev.ringlab.app.design.components.ValidationBadge
import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.ConnectionGateCard
import dev.ringlab.app.screens.common.rememberModelRead
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.Estimate
import dev.ringlab.app.ui.TrustModel
import dev.ringlab.app.ui.home.GreyedCard
import dev.ringlab.app.ui.home.HomeCards
import dev.ringlab.app.ui.home.HomeModel
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.ui.home.LastNight
import dev.ringlab.app.ui.home.Learning
import dev.ringlab.app.ui.home.RestingHrCard
import dev.ringlab.app.ui.home.StepsCard
import dev.ringlab.app.ui.home.SyncCard
import dev.ringlab.app.ui.home.UnusualNote
import dev.ringlab.core.science.Metrics
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Home: last night leads; then the resting heart rate, steps, the sync state and, only when the app may
 * say so, an unusual-for-you note. One screen: the cards present depend on what is stored and on the connection.
 * Every card is drawn from [HomeCards] (stored data) and [HomeTexts] (connection words); nothing is a sample value.
 */
@Composable
fun HomeScreen(c: RingController, nav: Nav, gate: ConnectionGate?) {
    val gesturesOn = c.gestureSettings.collectAsState().value.enabled
    // The "14 min ago" texts age while the screen is open; a changed Home read also rebuilds the cards.
    // Every 5 minutes the cards are read again too (today's steps and greyed count follow the live readings); they do
    // not follow every live flush, which comes about every 10 s.
    var slowTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        var rounds = 0
        while (true) {
            c.refreshHome()
            delay(30_000)
            if (++rounds % 10 == 0) slowTick++
        }
    }
    val state by rememberModelRead(c, slowTick, c.lastRing?.address) { HomeCards.build(it) }
    val read = state.value
    val ring = c.lastRing
    // No ring was ever stored: the day-1 cards. A ring is known but nothing is read yet: say so, show no card.
    val model: HomeModel? = read ?: if (ring == null && !c.connected) HomeCards.noRing(LocalDateTime.now()) else null
    val battery = c.battery
    val hasRing = ring != null || c.connected

    RlScaffold(
        title = model?.date ?: HomeCards.dateText(LocalDate.now()),
        // The date keeps its width; the pill takes what is left and cuts its own text.
        titleFills = false,
        actions = {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                val ringName = c.ringName ?: ring?.label
                // v0.9: one glanceable indicator: the ring badge (accent ring and green dot when connected; a grey
                // ring with a slash when not), the name or one or two words, and the battery while connected.
                val view = ConnectionStatus.view(
                    c.connected, c.connecting,
                    gateBluetoothOff = gate?.kind == ConnectionGate.Kind.BLUETOOTH_OFF,
                    gatePermission = gate?.kind == ConnectionGate.Kind.PERMISSION,
                    hasRing = hasRing, batteryPercent = battery?.percent, charging = battery?.charging == true,
                    lastSync = null, now = LocalDateTime.now(),
                    // v0.12: a released ring shows the ring with a pause mark and "Released".
                    released = c.released,
                )
                ConnectionPill(
                    view,
                    // Without the ring name when the row is tight (large font); the Rings tab names the ring.
                    HomeTexts.pillLabel(view, ringName, large = LocalDensity.current.fontScale > 1.15f),
                    ringName,
                    onClick = { nav.go(Dest.Rings) },
                )
            }
            // v0.10: the sync button, top right: the same action as v0.9's "Sync now" (RingController.sync), its icon
            // shows the state (idle, turning, synced, failed, off without a ring).
            SyncIconButton(
                SyncButtons.of(c.connected, c.syncing, c.busy, HomeTexts.syncGlyph(model?.sync, c.syncing, c.homeNote), released = c.released),
                onClick = { c.sync() },
            )
        },
    ) {
        val heroSync = model != null && HomeTexts.syncIsHero(model.sync, c.connected, c.syncing)
        val controls = HomeTexts.controlsPlace(c.connected, gate != null, heroSync)
        // v0.12: released: its card stands right at the top (the state at a glance) and replaces the connection card.
        val releasedCard = HomeTexts.releasedCard(c.released, c.connected, c.connecting, gate != null)

        // The answer first, right under the title, in headline.
        model?.quietLine?.let { Text(it, style = RlType.headline, color = Rl.colors.ink) }
        // With a known ring the gate card shows the no-ring-data picture too (no data comes in).
        if (gate != null && !c.connected) ConnectionGateCard(gate, showRing = hasRing)
        if (releasedCard) ReleasedBlock(c)
        if (model != null && heroSync) {
            // No hero: the sync state leads as a quiet card; a failure is an alert note and
            // the midnight risk a warn note. The one hero of the screen stays the night or the learning card.
            SyncQuiet(c, model.sync)
            if (controls == HomeTexts.ControlsPlace.HERO && !releasedCard) ConnectionBlock(c, nav, hasRing, large = true)
            model.sync.riskLine?.let { RiskNote(it) }
        }
        // A running sync: its stage line stands inside the progress card, said once.
        if (!(c.syncing && StatusKinds.classify(c.homeNote) == StatusKind.PROGRESS)) HomeStatus(c.homeNote)
        if (c.syncing) {
            val stage = if (StatusKinds.classify(c.homeNote) == StatusKind.PROGRESS) HomeTexts.stageWords(c.homeNote) else ""
            SyncProgress(stage, HomeTexts.syncRunningLine(c.stayConnected || gesturesOn))
        }

        if (model == null) {
            if (state.failed) {
                // A failed read is said as one, not shown as a read that never ends.
                NoteCard(NoteKind.ALERT, title = HomeTexts.READ_FAILED) {
                    Text(HomeTexts.READ_FAILED_HINT, style = RlType.secondary, color = Rl.colors.ink2)
                }
            } else {
                QuietCard { Text(HomeTexts.READING, style = RlType.body, color = Rl.colors.ink2) }
            }
            // The last sync time never depends on the cards (the sync itself is the header button, always there).
            if (c.connected) SyncQuiet(c, null)
        } else {
            model.unusual?.let { UnusualCard(it, nav, model.today) }
            LastNightCard(model.lastNight, onClick = { nav.go(Dest.DayDetail(model.today)) })
            if (model.learning != null && model.learningStandalone) LearningHero(model.learning)

            val inCard = model.learning?.takeIf { !model.learningStandalone }
            // One card per row, full width: the values are never cut and the chips have room.
            RestingHr(model.restingHr, inCard, onClick = { nav.go(Dest.MetricTrend(Metrics.RHR)) })
            Steps(model.steps, onClick = { nav.go(Dest.MetricTrend(Metrics.STEPS)) }, onWalks = { nav.go(Dest.CountedWalk) })
            model.greyed?.let { Greyed(it) }

            if (!heroSync) {
                SyncQuiet(c, model.sync)
                model.sync.riskLine?.let { RiskNote(it) }
            }
        }
        // Not connected and something was synced today: the way to connect stands below the cards, so last night leads.
        if (controls == HomeTexts.ControlsPlace.BELOW_CARDS && !releasedCard) ConnectionBlock(c, nav, hasRing, large = false)
        // Without the cards (the read failed or runs), Today's readings shows last night, resting HR and steps.
        TodayReadings(c, cardsShown = model != null)
        TextLink(HomeTexts.LEGEND_LINK, onClick = { nav.go(Dest.TrustLegend) })
    }
}

// ---------------------------------------------------------------- status

/** The controller's status line in its frame: a failure as an alert note, a risk as a warn note, else a plain line. */
@Composable
private fun HomeStatus(text: String) {
    if (text.isBlank()) return
    when (StatusKinds.classify(text)) {
        StatusKind.ALERT -> NoteCard(NoteKind.ALERT, title = StatusKinds.title(text)) {
            StatusKinds.displayBody(text).takeIf { it.isNotEmpty() }?.let { Text(it, style = RlType.secondary, color = Rl.colors.ink2) }
        }
        StatusKind.WARN -> NoteCard(NoteKind.WARN, title = StatusKinds.title(text)) {
            StatusKinds.displayBody(text).takeIf { it.isNotEmpty() }?.let { Text(it, style = RlType.secondary, color = Rl.colors.ink2) }
        }
        StatusKind.PROGRESS, StatusKind.QUIET -> Secondary(HomeTexts.stageWords(text))
    }
}

/**
 * A running sync: one quiet card with a still bar and the lines that matter. The sync row below already says
 * "Sync running…", so this card has no title of its own: the stage, the bar, the one hint.
 */
@Composable
private fun SyncProgress(stage: String, line: String) {
    QuietCard {
        Text(stage.ifBlank { HomeTexts.SYNC_RUNNING }, style = RlType.bodyStrong, color = Rl.colors.ink)
        ProgressLine(null)
        Text(line, style = RlType.secondary, color = Rl.colors.ink2)
    }
}

/** Data on the ring is at risk at midnight. The list of what is at risk stays behind "Which data?". */
@Composable
private fun RiskNote(riskLine: String) {
    NoteCard(NoteKind.WARN, title = HomeCards.RISK_TITLE) {
        ShortWithWhy(HomeCards.RISK_BODY, riskLine, label = HomeCards.RISK_WHY, style = RlType.body, color = Rl.colors.ink)
    }
}

// ---------------------------------------------------------------- connection and sync

/**
 * Shown only while the ring is not connected: the stage line, the practical hint and the one action that helps
 * (Connect / Try again, Cancel while connecting, Pick a ring when none is stored). "Sync now" is not here: it needs
 * a connected ring and stands in the sync card then. A failure ("Could not find R09_TEST.") is an alert note with its
 * title, the tip and the retry button; anything else is a plain card.
 */
@Composable
private fun ConnectionBlock(c: RingController, nav: Nav, hasRing: Boolean, large: Boolean) {
    // While connecting the pill already says so; the stage line would repeat it.
    val stage = if (c.connecting) null else HomeTexts.stageLine(c.connected, c.homeStage, hasRing)
    // v0.10: one large, clear picture of the state: a greyed ring with a no-connection slash on the no-data pattern.
    // It says "no ring data is coming in"; the words next to it say what the app knows (not connected, not found).
    val banner = hasRing && !c.connecting && !c.connected
    if (stage != null && StatusKinds.classify(stage) == StatusKind.ALERT) {
        NoteCard(NoteKind.ALERT, title = StatusKinds.title(stage)) {
            if (banner) NoRingBanner(HomeTexts.NO_RING_DATA_PICTURE)
            StatusKinds.displayBody(stage).takeIf { it.isNotEmpty() }?.let { Text(it, style = RlType.secondary, color = Rl.colors.ink2) }
            ConnectionControls(c, nav, large, showTip = true)
        }
    } else {
        RlCard {
            if (banner) NoRingBanner(HomeTexts.NO_RING_DATA_PICTURE)
            stage?.let { Text(it, style = RlType.body, color = Rl.colors.ink) }
            ConnectionControls(c, nav, large, showTip = true)
        }
    }
}

/**
 * v0.12 "Release ring": the ring is released. The badge with its pause mark and "Released", the one line that says what
 * it means, what it does not do behind a tap, and Connect (the only way back; it clears the flag and connects as before).
 */
@Composable
private fun ReleasedBlock(c: RingController) {
    RlCard {
        ConnectionHeader(
            ConnectionStatus.view(
                false, false, false, false, hasRing = true, batteryPercent = null, charging = false, lastSync = null,
                now = LocalDateTime.now(), released = true,
            ),
            c.lastRing?.label,
        )
        val unmet by c.phoneState.unmetRequirements.collectAsState()
        if (c.rememberedNeverHere) {
            // v0.13 A3: the remembered ring is on this phone's never list: no Connect; Settings has "Allow again".
            Text(ChoiceTexts.notUsed(c.lastRing?.label ?: ""), style = RlType.body, color = Rl.colors.ink)
        } else {
            Text(ReleaseTexts.RELEASED_LINE, style = RlType.body, color = Rl.colors.ink)
            // A ring paired as an input device is still connected by the phone itself: said here too.
            ShortWithWhy("", ReleaseTexts.limits(RingRelease.pairedAsInput(unmet)), label = ReleaseTexts.LIMITS_LABEL)
            PrimaryButton(ReleaseTexts.CONNECT, onClick = { c.reconnect() }, modifier = Modifier.fillMaxWidth(), height = RlDimens.buttonLarge)
        }
    }
}

@Composable
private fun ConnectionControls(c: RingController, nav: Nav, large: Boolean, showTip: Boolean) {
    val height = if (large) RlDimens.buttonLarge else RlDimens.buttonSmall
    // A short tip; the full hint stays word for word behind "Why?".
    if (showTip && c.findHint && !c.connected) ShortWithWhy(HomeTexts.FIND_SHORT, RingController.FIND_HINT)
    when {
        c.connected -> Unit
        // The card holds only this button while connecting, so the label says what it stops.
        c.connecting -> {
            OutlineButton(HomeTexts.CANCEL_CONNECTING, onClick = { c.disconnect() }, modifier = Modifier.fillMaxWidth(), height = height)
            // v0.12: Cancel stops this try; Release keeps the app away until Connect (a PC tool needs the ring).
            OutlineButton(ReleaseTexts.RELEASE, onClick = { c.release() }, modifier = Modifier.fillMaxWidth(), height = height)
        }
        c.lastRing != null -> {
            // v0.13 A1: after a failed pick Connect means the remembered ring: the line above it names that ring.
            if (c.pickHeld) Text(ChoiceTexts.notConnected(c.lastRing?.label ?: ""), style = RlType.body, color = Rl.colors.ink)
            PrimaryButton(
                HomeTexts.connectLabel(c.homeStage, held = c.pickHeld), onClick = { c.reconnect() }, modifier = Modifier.fillMaxWidth(), height = height,
            )
            if (c.pickHeld) OutlineButton(HomeTexts.PICK_RING, onClick = { nav.go(Dest.PickRing) }, modifier = Modifier.fillMaxWidth(), height = height)
            // v0.12: also when not connected ("Could not find" while the PC tool holds the ring).
            if (c.releaseOffered) OutlineButton(ReleaseTexts.RELEASE, onClick = { c.release() }, modifier = Modifier.fillMaxWidth(), height = height)
        }
        else -> PrimaryButton("Pick a ring", onClick = { nav.go(Dest.PickRing) }, modifier = Modifier.fillMaxWidth(), height = height)
    }
}

@Composable
private fun SyncQuiet(c: RingController, sync: SyncCard?) {
    QuietCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // The state as a glyph and colour (check / accent arrows / alert sign / grey arrows), words as label.
            val glyph = HomeTexts.syncGlyph(sync, c.syncing, c.homeNote)
            val (icon, tint) = when (glyph) {
                HomeTexts.SyncGlyph.SYNCED -> RlIcons.CheckCircle to Rl.colors.accentInk
                // Not the button's sync arrows (this row cannot be tapped): data coming in, a clock.
                HomeTexts.SyncGlyph.SYNCING -> RlIcons.SyncRunning to Rl.colors.accentInk
                HomeTexts.SyncGlyph.FAILED -> RlIcons.SyncProblem to Rl.colors.alert
                HomeTexts.SyncGlyph.STALE -> RlIcons.LastSync to Rl.colors.ink2
            }
            Icon(icon, contentDescription = glyph.words, tint = tint, modifier = Modifier.size(RlDimens.navIcon))
            // v0.10: the time of the last sync stays here; the sync action moved to the button at the top right.
            Text(HomeTexts.syncTitle(sync, c.syncing), style = RlType.bodyStrong, color = Rl.colors.ink, modifier = Modifier.weight(1f))
        }
    }
}

// ---------------------------------------------------------------- last night

@Composable
private fun LastNightCard(night: LastNight, onClick: () -> Unit) {
    when (night) {
        is LastNight.Empty -> {
            // An empty state is a plain card; dashed stays for made-up or filled-in values.
            RlCard(onClick = if (night.kind == LastNight.Empty.Kind.NO_NIGHT) null else onClick) {
                IconOverline(RlIcons.Sleep, "Last night", HomeTexts.SLEEP_ICON)
                Text(night.title, style = RlType.headline, color = Rl.colors.ink)
                // With no night there is nothing to draw; a gap night keeps its no-data bar (crossed rings).
                if (night.showBar && night.kind != LastNight.Empty.Kind.NO_NIGHT) SleepWindowBar(inBed = null, gaps = night.gaps, small = true)
                Text(night.body, style = RlType.secondary, color = Rl.colors.ink2)
                for (line in night.gapLines) Text(line, style = RlType.secondary, color = Rl.colors.ink2)
                if (night.gapLines.isNotEmpty()) ShortWithWhy("", ScienceText.GAP_WHY, label = ScienceText.GAP_WHY_LABEL)
            }
        }
        is LastNight.Window -> HeroCard(onClick = onClick) {
            val c = Rl.colors
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // The duration line says "in bed"; the overline does not repeat it.
                // v0.10: the moon before the words: this card is the night.
                IconOverline(RlIcons.Sleep, if (night.soFar) "Last night · so far" else "Last night", HomeTexts.SLEEP_ICON, tint = c.sleep)
                // v0.9: one compact notation. "~" before the clock says "estimate from the ring"; the mark after it its
                // grade. At a large font the clock wraps between the times, never cut.
                FlowRow(
                    Modifier.semantics(mergeDescendants = true) { night.badge?.let { stateDescription = it } },
                    verticalArrangement = Arrangement.spacedBy(2.dp), itemVerticalAlignment = Alignment.Bottom,
                ) {
                    // A greyed window gets no "~"; it is struck through and grey instead.
                    val greyedWindow = night.mark == TrustMarkKind.DASHED
                    val clockStyle = if (greyedWindow) RlType.displayClock.copy(textDecoration = TextDecoration.LineThrough) else RlType.displayClock
                    val clockInk = if (greyedWindow) c.ink3 else c.ink
                    Text("${Estimate.tildeFor(night.mark)}${night.onset}–", style = clockStyle, color = clockInk, maxLines = 1, softWrap = false)
                    Text(night.wake, style = clockStyle, color = clockInk, maxLines = 1, softWrap = false)
                    TrustMark(night.mark, Modifier.padding(start = 8.dp, bottom = 10.dp))
                }
                // The duration and the spread on one line: "~8 h 54 in bed · ±30 min".
                val durationLine = listOf(night.inBed.takeIf { !night.soFar }.orEmpty(), night.windowNote).filter { it.isNotEmpty() }
                if (durationLine.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.Bottom) {
                        if (night.inBed.isNotEmpty() && !night.soFar) Text(night.inBed, style = RlType.titleCard, color = c.ink)
                        if (night.windowNote.isNotEmpty()) Text(night.windowNote, style = RlType.secondary, color = c.ink2)
                    }
                }
                SleepWindowBar(inBed = night.stretch, gaps = night.gaps)
                // A gap is shown as a gap and named; the app does not know its cause (the causes are behind "Why?").
                for (line in night.gapLines) Text(line, style = RlType.secondary, color = c.ink2)
                // v0.14.1: a window from stillness alone says that its edges may be further off than its "±".
                night.stillOnly?.let { Text(it, style = RlType.secondary, color = c.ink2) }
                if (night.asleepLine != null) {
                    RlDivider()
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        val greyedAsleep = night.asleepMark == TrustMarkKind.DASHED
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                night.asleepLine.replaceFirstChar { it.uppercase() },
                                style = RlType.titleCard.copy(textDecoration = if (greyedAsleep) TextDecoration.LineThrough else TextDecoration.None),
                                color = if (greyedAsleep) c.ink2 else c.ink,
                            )
                            TrustMark(night.asleepMark)
                        }
                        // Only a greyed value keeps its words as a chip; an estimate has "~" and its mark.
                        night.asleepBadge?.let { GradeBadge(night.asleepMark, it) }
                    }
                }
                // v0.9, weak data shows less: where the edges come from, where they disagree and the gap causes are
                // said once, behind one "Why?"; the face keeps the one best estimate with "~" and "±".
                val why = night.why + if (night.gapLines.isNotEmpty()) listOf(ScienceText.GAP_WHY) else emptyList()
                if (why.isNotEmpty()) ShortWithWhyContent("") { for (line in why) WhyText(line) }
                // One validation mark per card: said once at the foot when both rows say the same.
                val marks = listOfNotNull(
                    night.validation?.let { it to night.validated },
                    night.asleepValidation?.let { it to night.asleepValidated },
                ).distinct()
                for ((text, validated) in marks) ValidationBadge(text, validated)
            }
        }
    }
}

/** Nothing learned yet. The progress leads until the first night is in. */
@Composable
private fun LearningHero(learning: Learning) {
    HeroCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LearningHeader(learning)
            Text(learning.body, style = RlType.secondary, color = Rl.colors.ink2)
        }
    }
}

@Composable
private fun LearningHeader(learning: Learning) {
    Text(learning.title, style = RlType.titleCardSmall, color = Rl.colors.ink)
    LearningSegments(learning.have, learning.need)
    Text(TrustModel.progressWords(learning.have, learning.need), style = RlType.secondary, color = Rl.colors.ink2)
}

// ---------------------------------------------------------------- metric cards

@Composable
private fun RestingHr(card: RestingHrCard, learning: Learning?, onClick: () -> Unit) {
    MetricCard(
        // v0.10: a heart and "Resting" instead of "Resting HR".
        overline = HomeTexts.RHR_FACE, icon = RlIcons.Heart, iconLabel = HomeTexts.RHR_ICON,
        value = if (card.value == HomeCards.NO_VALUE) HomeCards.NO_VALUE_TEXT else card.value,
        unit = card.unit, mark = card.mark, lines = card.lines,
        onClick = onClick, grade = card.grade, empty = card.value == HomeCards.NO_VALUE,
        bar = if (card.usualMedian != null && card.usualSpread != null && card.barValue != null) {
            { UsualBar(median = card.usualMedian, spread = card.usualSpread, low = card.barValue, mark = card.mark) }
        } else null,
        badge = if (card.badge != null || learning != null) {
            {
                if (learning != null) {
                    LearningHeader(learning)
                    Text(learning.body, style = RlType.secondary, color = Rl.colors.ink2)
                }
                card.badge?.let { ValidationBadge(it, card.validated) }
            }
        } else null,
    )
}

@Composable
private fun Steps(card: StepsCard, onClick: () -> Unit, onWalks: () -> Unit) {
    MetricCard(
        // v0.10: the footprints say "Steps".
        overline = HomeTexts.stepsFace(card.overline), icon = RlIcons.Steps, iconLabel = card.overline,
        value = if (card.value == HomeCards.NO_VALUE) HomeCards.NO_VALUE_TEXT else card.value,
        unit = null, mark = card.mark, lines = card.lines,
        onClick = onClick, footer = card.asOf, grade = card.grade, empty = card.value == HomeCards.NO_VALUE,
        badge = if (card.badge != null || card.walkLink != null) {
            {
                card.walkLink?.let { link -> TextLink(link, onClick = onWalks) }
                card.badge?.let { ValidationBadge(it, card.validated) }
            }
        } else null,
    )
}

/** Today's greyed heart-rate readings as a count ("8 of 233"), with the dashed mark. No value is shown. */
@Composable
private fun Greyed(card: GreyedCard) {
    RlCard {
        // v0.10: a heart and "Today" instead of "HR today".
        IconOverline(RlIcons.Heart, HomeTexts.GREYED_FACE, HomeTexts.GREYED_ICON)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(card.title, style = RlType.metricDense, color = Rl.colors.ink)
            TrustMark(TrustMarkKind.DASHED)
        }
        // v0.9: "not in trends" on the face; what greyed means is behind "Why?" (and in the legend).
        if (card.why != null) ShortWithWhy(card.text, card.why) else Text(card.text, style = RlType.secondary, color = Rl.colors.ink2)
    }
}

// ---------------------------------------------------------------- unusual for you

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnusualCard(note: UnusualNote, nav: Nav, today: LocalDate) {
    val c = Rl.colors
    NoteCard(NoteKind.WARN) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(RlIcons.ChangeHistory, contentDescription = null, tint = c.ink, modifier = Modifier.size(18.dp))
            Overline(note.overline, color = c.ink)
        }
        Text(note.headline, style = RlType.headline, color = c.ink)
        if (note.numbersOnFace) Text(note.numbers, style = RlType.secondary, color = c.ink)
        note.nightly?.let { Text(it, style = RlType.secondary, color = c.ink) }
        // The rule in short; the fixed text stays word for word behind "Why?". The possible reasons
        // (never ranked, never one cause as fact) open with it; the tags stand as chips below, and Day detail shows the
        // reasons in full. "Most have ordinary causes." alone on the face (the headline already says
        // "above your usual"); the 7-night average opens first under "Why?" (UnusualNote.why).
        ShortWithWhyContent(note.short, color = c.ink) {
            for (line in note.why()) WhyText(line)
        }
        // The explainer's "not validated" goes behind Why?, so a short visible mark stays on the card.
        ValidationBadge(note.validation, validated = false)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // The tags of the last 3 days, as stored; they are edited on the day's own screen.
            for (tag in note.tags) TagChip(tag, on = true, onToggle = { nav.go(Dest.DayDetail(today)) }, small = true)
            SmallPill("+ Add tag", onClick = { nav.go(Dest.DayDetail(today)) })
        }
        TextLink("Day detail →", onClick = { nav.go(Dest.DayDetail(today)) }, color = c.ink)
    }
}

// ---------------------------------------------------------------- today's readings (the v0.6 Home lines)

@Composable
private fun TodayReadings(c: RingController, cardsShown: Boolean) {
    val home = c.home
    val colors = Rl.colors
    val lines = HomeTexts.todayLines(home, c.homeExtra, cardsShown)
    // With nothing stored there is nothing to open; the block shows its one line only.
    val anything = HomeTexts.hasStored(home, lines)
    // Without the cards above, the block opens by itself.
    var open by rememberSaveable(cardsShown) { mutableStateOf(!cardsShown) }
    RlCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(HomeTexts.TODAY_TITLE, style = RlType.bodyStrong, color = colors.ink)
                Text(HomeTexts.lastStoredLine(home.lastStored), style = RlType.secondary, color = colors.ink2)
            }
            if (anything) WhyToggle(if (open) WhyWords.HIDE else WhyWords.SHOW, open, onToggle = { open = !open })
        }
        if (open && anything) {
            RlDivider()
            // Label and value rows in the sans face; only the 5-minute rows stay mono (machine text).
            LabelValueRows(lines)
            // "(ring's record)" after the naps; that the app has not checked it stays one tap away.
            if (HomeTexts.hasNaps(lines)) ShortWithWhy("", HomeTexts.NAPS_WHY)
            RlDivider()
            Overline(HomeTexts.RECENT_TITLE)
            if (home.recent.isEmpty()) Text(HomeTexts.RECENT_NONE, style = RlType.secondary, color = colors.ink2)
            else MonoBlock(home.recent.joinToString("\n") { HomeTexts.recentRow(it) })
            if (home.recentLegend.isNotEmpty()) Text(home.recentLegend, style = RlType.secondary, color = colors.ink2)
        }
    }
}
