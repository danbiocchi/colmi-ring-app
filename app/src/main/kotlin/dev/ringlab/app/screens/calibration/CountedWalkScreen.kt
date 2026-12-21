package dev.ringlab.app.screens.calibration

import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.design.components.TextLink
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.CardRow
import dev.ringlab.app.design.components.FilterChips
import dev.ringlab.app.design.components.GradeBadge
import dev.ringlab.app.design.components.HeroCard
import dev.ringlab.app.design.components.MonoMeta
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.QuietCard
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.RlTextField
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.TrustMark
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.rememberModel
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.WalkCheck
import dev.ringlab.app.ui.calibration.SessionWalk
import dev.ringlab.app.ui.calibration.WalkCalibration
import dev.ringlab.app.ui.calibration.WalkDraft
import dev.ringlab.app.ui.calibration.WalkDraftHolder
import dev.ringlab.app.ui.calibration.WalkModel
import dev.ringlab.app.ui.calibration.WalkRow
import dev.ringlab.app.ui.calibration.WalkRowState
import dev.ringlab.app.ui.calibration.WalkStep
import java.time.LocalDate

/**
 * The counted walks: 200 counted steps at three paces. Start and Stop take the ring's
 * live step total (at most 5 s old) from what the ring pushes by itself; nothing is sent to the ring. The totals are
 * never typed and stay hidden from Start until the walk is saved.
 */
@Composable
fun CountedWalkScreen(c: RingController, nav: Nav) {
    val cal by rememberModel(c, c.healthNote) { WalkModel.build(it) }

    // The walk in progress (WalkDraft): it survives a rotation (saved state) and leaving the screen (WalkDraftHolder),
    // because a walk takes 200 steps with the phone in a hand or a pocket. The ring totals taken at Start and Stop
    // are only filled by the two presses; they are never typed and never shown while the walk runs.
    var draft by rememberSaveable(stateSaver = WalkDraftSaver) { mutableStateOf(WalkDraftHolder.current) }
    fun update(next: WalkDraft) {
        draft = next
        WalkDraftHolder.current = next
    }
    val pace = draft.picked ?: WalkModel.nextPace(cal?.walksByPace)
    val trueSteps = draft.trueSteps
    val before = draft.before
    val after = draft.after
    val session = draft.session

    val step = WalkModel.step(startTaken = before != null, stopTaken = after != null)
    val t = WalkModel.trueSteps(trueSteps)
    // Ages of the two totals (null = no live reading) and the dates of the presses.
    val startDay = draft.startDay
    val stopDay = draft.stopDay
    val beforeAge = draft.beforeAge
    val afterAge = draft.afterAge
    val walkRefusal = WalkCheck.refuse(startDay, stopDay, LocalDate.now(), beforeAge, afterAge)

    val start = {
        c.readTodaySteps { tap ->
            update(
                WalkDraftHolder.current.copy(
                    startDay = tap.day, stopDay = null, note = WalkModel.startLine(tap),
                    before = tap.steps, beforeAge = tap.ageS.takeIf { tap.steps != null },
                    after = null, afterAge = null,
                ),
            )
        }
    }
    val stop = {
        c.readTodaySteps { tap ->
            update(
                WalkDraftHolder.current.copy(
                    stopDay = tap.day, note = WalkModel.stopLine(tap),
                    after = tap.steps, afterAge = tap.ageS.takeIf { tap.steps != null },
                ),
            )
        }
    }
    val save = {
        val b = before; val a = after
        if (t != null && b != null && a != null) {
            c.addCountedWalk(pace, t, b, a, beforeAge, afterAge, startDay, stopDay)
            update(draft.copy(session = session + (pace to SessionWalk(t, a - b)), acted = true, note = "", picked = null).cleared())
        }
    }
    val walkNote = draft.note
    val acted = draft.acted

    RlScaffold(title = "Counted walk", onBack = nav::back) {
        // 10 dp between the parts, a little more above the main button.
        HeroCard(spacing = 10.dp) {
            Overline(WalkModel.overline(cal?.walksByPace, pace))
            Text(WalkModel.TITLE, style = RlType.displayTask, color = Rl.colors.ink)
            // Numbered steps; the 5-second rule behind "Why?".
            ScienceText.WALK_STEPS.forEachIndexed { i, step ->
                Text("${i + 1}. $step", style = RlType.body, color = Rl.colors.ink)
            }
            ShortWithWhy("", ScienceText.WALK_WHY)
            FilterChips(
                options = WalkModel.PACES.map { WalkModel.paceLabel(it) },
                selected = WalkModel.PACES.indexOf(pace),
                onSelect = { update(draft.copy(picked = WalkModel.PACES[it])) },
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    // A plain outline; dashed is kept for made-up or filled-in values.
                    .border(RlDimens.border, Rl.colors.line, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(RlIcons.VisibilityOff, contentDescription = null, tint = Rl.colors.ink2, modifier = Modifier.size(18.dp))
                Text(WalkModel.HIDDEN_NOTE, style = RlType.secondarySmall, color = Rl.colors.ink2, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(4.dp))
            when (step) {
                WalkStep.READY -> PrimaryButton("Start", start, Modifier.fillMaxWidth(), height = RlDimens.buttonLarge)
                WalkStep.WALKING -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlineButton("Start again", start, Modifier.weight(1f), height = RlDimens.buttonLarge)
                    PrimaryButton("Stop", stop, Modifier.weight(1f), height = RlDimens.buttonLarge)
                }
                WalkStep.STOPPED -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlineButton("Start again", start, Modifier.weight(1f), height = RlDimens.buttonLarge)
                    PrimaryButton(
                        "Save walk", save, Modifier.weight(1f),
                        enabled = WalkModel.canSave(step, t, before, after, walkRefusal), height = RlDimens.buttonLarge,
                    )
                }
            }
            if (walkNote.isNotEmpty()) Text(walkNote, style = RlType.secondarySmall, color = Rl.colors.ink2)
            WalkModel.refusalShown(step, stopPressed = stopDay != null, refusal = walkRefusal)?.let {
                Text(it, style = RlType.secondarySmall, color = Rl.colors.ink)
            }
        }

        RlCard {
            RlTextField(
                value = trueSteps, onValueChange = { update(draft.copy(trueSteps = it)) }, label = "true steps (counted)",
                error = WalkModel.trueStepsError(trueSteps), keyboardType = KeyboardType.Number,
            )
            // Words in sans.
            for (line in WalkModel.totalLines(step)) Secondary(line)
        }

        if (acted && c.healthNote.isNotEmpty()) {
            QuietCard {
                Overline("Result")
                Text(c.healthNote, style = RlType.body, color = Rl.colors.ink)
            }
        }

        WalkTable(WalkModel.rows(cal, pace, step, session), cal, session)
        StepsCard(cal)
        // The one link to the legend.
        TextLink(HomeTexts.LEGEND_LINK, onClick = { nav.go(Dest.TrustLegend) })
    }
}

@Composable
private fun WalkTable(rows: List<WalkRow>, cal: WalkCalibration?, session: Map<String, SessionWalk>) {
    val c = Rl.colors
    // Every pace cell is as wide as the widest one (at least 58 dp), so the columns line up at any font.
    val measurer = rememberTextMeasurer()
    val labels = rows.map { it.label } + (if (cal?.allPaces != null) listOf(ALL_LABEL) else emptyList())
    val widest = labels.maxOfOrNull { measurer.measure(it, RlType.secondary).size.width } ?: 0
    val header = measurer.measure(PACE_HEAD.uppercase(), RlType.monoLabel).size.width
    val paceColumn = maxOf(PACE_COLUMN, with(LocalDensity.current) { maxOf(widest, header).toDp() })
    // The factor column is as wide as its header or its widest value, whichever is wider, so the
    // header and the values line up and the middle header keeps the rest of the row.
    val ratios = rows.map { it.ratio } + listOfNotNull(cal?.allPaces)
    val factorWidest = ratios.maxOfOrNull { measurer.measure(it, RlType.monoMeta).size.width } ?: 0
    val factorHead = measurer.measure(RING_FACTOR.uppercase(), RlType.monoLabel).size.width
    val factorColumn = with(LocalDensity.current) { maxOf(factorWidest, factorHead).toDp() }
    RlCard(spacing = 0.dp) {
        // The header names each column. A header cell wraps to a second line when the
        // font is large, instead of being cut or running into the next one.
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HeadCell(PACE_HEAD, Modifier.width(paceColumn))
            HeadCell(COUNT_HEAD, Modifier.weight(1f))
            HeadCell(RING_FACTOR, Modifier.width(factorColumn))
        }
        for (row in rows) {
            CardRow {
                // The pace is a word (sans); its column grows with the font.
                Text(row.label, style = RlType.secondary, color = c.ink2, modifier = Modifier.width(paceColumn))
                Text(
                    row.text, style = RlType.bodyStrong, modifier = Modifier.weight(1f),
                    color = if (row.state == WalkRowState.NOT_STARTED) c.ink3 else c.ink,
                )
                MonoMeta(row.ratio, Modifier.width(factorColumn))
            }
            // A walk of this visit that the engine does not count says why, in the engine's words.
            if (row.state == WalkRowState.SAVED_NOW) {
                session[row.pace]?.let { WalkModel.sessionReason(row.pace, it) }?.let {
                    Secondary(it.replaceFirstChar { ch -> ch.uppercase() }, Modifier.padding(bottom = 8.dp))
                }
            }
        }
        val all = cal?.allPaces
        if (all != null) {
            CardRow {
                Text(ALL_LABEL, style = RlType.secondary, color = c.ink2, modifier = Modifier.width(paceColumn))
                Text("three paces, accepted walks", style = RlType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
                MonoMeta(all, Modifier.width(factorColumn))
            }
        }
        if (cal == null) {
            CardRow { Secondary(WalkModel.NOT_READ, Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun StepsCard(cal: WalkCalibration?) {
    val c = Rl.colors
    RlCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TrustMark(cal?.mark ?: TrustMarkKind.HOLLOW)
            Text(WalkModel.cardTitle(cal), style = RlType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
            if (cal != null) GradeBadge(cal.mark, cal.badge)
        }
        if (cal != null) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Secondary(cal.sentence)
                for (note in cal.notes) Secondary(note)
            }
        } else {
            Secondary(WalkModel.THIS_RING_ONLY)
        }
    }
}

/** A header cell of the walk table: the overline look (mono, upper case), but it may wrap to two lines. */
@Composable
private fun HeadCell(text: String, modifier: Modifier) {
    Text(text.uppercase(), modifier = modifier, style = RlType.monoLabel, color = Rl.colors.ink2, maxLines = 2)
}

private val PACE_COLUMN = 58.dp
private const val PACE_HEAD = "Pace"
private const val COUNT_HEAD = "Your count · ring"
private const val ALL_LABEL = "All"
/** The ring's factor column, said in words ("Ring ×" was hard to read). */
private const val RING_FACTOR = "Ring factor"

private val WalkDraftSaver = Saver<WalkDraft, String>(save = { it.encode() }, restore = { WalkDraft.decode(it) })
