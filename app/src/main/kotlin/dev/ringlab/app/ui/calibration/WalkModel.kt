package dev.ringlab.app.ui.calibration

import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.StepTap
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.TrustModel
import dev.ringlab.app.ui.WalkCheck
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.night.CountedWalk
import dev.ringlab.core.science.night.StepsCalc
import java.util.Locale

/**
 * The counted walk screen as plain values. Pure: no Android class, no clock. The
 * only read is [WalkModel.build], which runs inside the controller's science section. The rule is the app's: 200
 * counted steps at three paces, Start and Stop take the ring's live total, the engine decides what is accepted.
 */

/** Where the user is in one walk. */
enum class WalkStep { READY, WALKING, STOPPED }

enum class WalkRowState { ACCEPTED, SAVED_NOW, WALKING, NOT_STARTED }

/** One line of the table "You · ring": the pace, what is known about it, and what the ring counted per step of yours. */
data class WalkRow(val pace: String, val label: String, val text: String, val ratio: String, val state: WalkRowState)

/** A walk saved during this visit: the two counts as they were handed to the engine. */
data class SessionWalk(val trueSteps: Int, val ringSteps: Int)

/** What is stored about the counted walks of this ring. */
data class WalkCalibration(
    val walksByPace: Map<String, Int>,
    val calibrated: Boolean,
    val pacesAgree: Boolean,
    /** "×1.04 (1.02-1.06)" once all three paces have an accepted walk. */
    val allPaces: String?,
    /** The calibration sentence of ScienceText. */
    val sentence: String,
    /** "not calibrated", "calibrated", or "calibrated, paces disagree". */
    val status: String,
    val mark: TrustMarkKind,
    val badge: String,
    val notes: List<String>,
) {
    fun allText(): List<String> = listOfNotNull(allPaces, sentence, status, badge) + notes
}

object WalkModel {
    val PACES: List<String> = StepsCalc.PACES
    const val DEFAULT_TRUE_STEPS = 200
    const val TITLE = "Walk 200 steps"
    const val HIDDEN_NOTE = "The ring's count stays hidden."
    const val CARD_TITLE = "Steps"

    /** The card title from the state: "Steps: not calibrated", "Steps: calibrated", "Steps: calibrated, paces disagree". */
    fun cardTitle(cal: WalkCalibration?): String = if (cal == null) CARD_TITLE else "$CARD_TITLE: ${cal.status}"
    const val THIS_RING_ONLY = "Calibration applies to this ring only."
    /** While the stored walks are read, say so (as Profile does); never "nothing stored". */
    const val PER_PACE_NEED = "Needs one accepted walk per pace."
    const val NOT_READ = "Reading…"
    const val DASH = "–"
    const val STATUS_NOT_CALIBRATED = "not calibrated"
    const val STATUS_CALIBRATED = "calibrated"
    const val COUNT_SAVED_HIDDEN = "taken, hidden until the walk is saved"

    /** Runs on Dispatchers.IO inside the controller's science section (rememberModel). */
    fun build(src: ScreenSources): WalkCalibration = of(src.science.stepCalibration(src.deviceId))

    fun of(c: StepCalibrationView): WalkCalibration {
        val agreed = c.calibrated && c.pacesAgree
        // The same rule as the steps_calibrated gate: grade B only with all three paces and agreement within ±3%.
        val grade = if (agreed) Grade.B else Grade.C
        return WalkCalibration(
            walksByPace = PACES.associateWith { c.walksByPace[it] ?: 0 },
            calibrated = c.calibrated,
            pacesAgree = c.pacesAgree,
            allPaces = if (c.calibrated && c.ratio != null) {
                ratio(c.ratio) + (if (c.ratioLow != null && c.ratioHigh != null) " (${num(c.ratioLow)}-${num(c.ratioHigh)})" else "")
            } else {
                null
            },
            // Uncalibrated, the walks done per pace; calibrated, the ratio sentence.
            // The table above already gives the walks per pace; the sentence says only what is needed.
            sentence = if (!c.calibrated || c.ratio == null) PER_PACE_NEED else ScienceText.stepCalibration(c),
            status = when {
                !c.calibrated -> STATUS_NOT_CALIBRATED
                c.pacesAgree -> STATUS_CALIBRATED
                else -> StepsCalc.REASON_PACES_DISAGREE
            },
            mark = TrustModel.markOf(grade, Provenance.RING_REPORTED),
            badge = TrustModel.badgeText(grade, Provenance.RING_REPORTED),
            notes = listOfNotNull(
                if (c.calibrated) "Daily steps are ${ScienceText.STEPS_HAND_NOTE}." else null,
                THIS_RING_ONLY,
            ),
        )
    }

    private fun num(x: Double): String = String.format(Locale.ROOT, "%.2f", x)

    /** "×1.04": what the ring counted for each step of yours. */
    fun ratio(x: Double): String = "×${num(x)}"

    fun paceLabel(pace: String): String = pace.replaceFirstChar { it.titlecase(Locale.ROOT) }

    /** READY until Start took a live total; WALKING until Stop took one; then STOPPED until the walk is saved. */
    fun step(startTaken: Boolean, stopTaken: Boolean): WalkStep = when {
        !startTaken -> WalkStep.READY
        !stopTaken -> WalkStep.WALKING
        else -> WalkStep.STOPPED
    }

    /** The pace the screen opens with: the first one without an accepted walk, else normal. */
    fun nextPace(walksByPace: Map<String, Int>?): String =
        PACES.firstOrNull { (walksByPace?.get(it) ?: 0) == 0 }?.takeIf { walksByPace != null } ?: StepsCalc.PACE_NORMAL

    /** "Walk 2 of 3 · normal"; an extra walk at a pace that already has an accepted one says so. */
    fun overline(walksByPace: Map<String, Int>?, pace: String): String {
        val done = PACES.count { (walksByPace?.get(it) ?: 0) > 0 }
        val has = (walksByPace?.get(pace) ?: 0) > 0
        // 4 words at most; the pace is the chip picked under the steps.
        return if (has) "Extra walk · $pace"
        else "Walk ${minOf(done + 1, PACES.size)} of ${PACES.size}"
    }

    /**
     * The hidden-count rule (display only): from the Start press until the walk is saved no ring total and no
     * difference of totals is shown, so the count cannot steer the user's own counting or the typed number.
     */
    fun countHidden(step: WalkStep): Boolean = step != WalkStep.READY

    /** The line under the buttons after a Start press: the refusal as the controller words it, else a line without the total. */
    fun startLine(tap: StepTap): String =
        if (tap.steps == null) tap.note
        else "Start taken: the ring's step total arrived ${tap.ageS ?: 0} s ago. It stays hidden until the walk is saved. Count from 1."

    fun stopLine(tap: StepTap): String =
        if (tap.steps == null) tap.note
        else "Stop taken: the ring's step total arrived ${tap.ageS ?: 0} s ago. Check the steps you counted, then save the walk."

    /** The counted steps as typed; null when not a whole number. */
    fun trueSteps(text: String): Int? = text.trim().toIntOrNull()

    fun trueStepsError(text: String): String? =
        if (trueSteps(text) == null) "Type the steps you counted as a whole number, for example 200." else null

    /** Saving needs both live totals, a typed count and no refusal of [WalkCheck.refuse]. */
    fun canSave(step: WalkStep, trueSteps: Int?, before: Int?, after: Int?, refusal: String?): Boolean =
        step == WalkStep.STOPPED && trueSteps != null && before != null && after != null && refusal == null

    /**
     * The refusal to show. Before both presses "press Start and Stop" is not news, so only a walk across midnight
     * is said early; once Stop was pressed every refusal is shown.
     */
    fun refusalShown(step: WalkStep, stopPressed: Boolean, refusal: String?): String? = when {
        refusal == null -> null
        refusal == WalkCheck.CROSSES_MIDNIGHT -> refusal
        step == WalkStep.STOPPED || stopPressed -> refusal
        else -> null
    }

    /** The lines of the totals under the form: never a number while the count is hidden. */
    fun totalLines(step: WalkStep): List<String> = when (step) {
        WalkStep.READY -> listOf("Ring at Start: –", "Ring at Stop: –")
        WalkStep.WALKING -> listOf("Ring total at Start: $COUNT_SAVED_HIDDEN", "Ring at Stop: –")
        WalkStep.STOPPED -> listOf("Ring total at Start: $COUNT_SAVED_HIDDEN", "Ring total at Stop: $COUNT_SAVED_HIDDEN")
    }

    /**
     * The table, one row per pace. The walk in progress never shows a count. A walk saved during this visit shows
     * "you · ring" and the ratio by the engine's own rule (StepsCalc), or that it does not count. Walks stored
     * earlier show how many were accepted; their own ratios are not kept per pace for the screen, so the column
     * stays empty and the "All paces" value carries the ratio.
     */
    fun rows(cal: WalkCalibration?, pace: String, step: WalkStep, session: Map<String, SessionWalk>): List<WalkRow> = PACES.map { p ->
        val n = cal?.walksByPace?.get(p) ?: 0
        val saved = session[p]
        when {
            p == pace && step == WalkStep.WALKING -> WalkRow(p, paceLabel(p), "walking now", DASH, WalkRowState.WALKING)
            p == pace && step == WalkStep.STOPPED -> WalkRow(p, paceLabel(p), "stopped, not saved yet", DASH, WalkRowState.WALKING)
            saved != null -> {
                val walk = CountedWalk(p, saved.trueSteps, saved.ringSteps)
                val r = StepsCalc.walkRatio(walk)
                WalkRow(
                    p, paceLabel(p), "${ScienceText.count(saved.trueSteps)} · ${ScienceText.count(saved.ringSteps)}",
                    if (r != null) ratio(r) else "not counted", WalkRowState.SAVED_NOW,
                )
            }
            n > 0 -> WalkRow(p, paceLabel(p), if (n == 1) "1 accepted walk" else "$n accepted walks", DASH, WalkRowState.ACCEPTED)
            else -> WalkRow(p, paceLabel(p), "not started", DASH, WalkRowState.NOT_STARTED)
        }
    }

    /** Why a walk saved during this visit does not count, in the engine's words; null when it does. */
    fun sessionReason(pace: String, saved: SessionWalk): String? =
        StepsCalc.rejectReason(CountedWalk(pace, saved.trueSteps, saved.ringSteps))
}
