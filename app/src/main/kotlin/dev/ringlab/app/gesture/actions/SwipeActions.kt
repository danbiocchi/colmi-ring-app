package dev.ringlab.app.gesture.actions

import dev.ringlab.app.gesture.ActionContext
import dev.ringlab.app.gesture.ActionResult
import dev.ringlab.app.gesture.GestureAction
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.gesture.RingTransport
import dev.ringlab.app.gesture.engine.ActionIds
import dev.ringlab.app.gesture.engine.GestureStrokes
import dev.ringlab.app.gesture.engine.Stroke

/**
 * A swipe on the screen through the accessibility service's dispatchGesture.
 * Needs the service and an unlocked, lit screen; the
 * engine skips it as `skipped:locked` otherwise, and the action checks again.
 */
class SwipeAction(
    override val id: String,
    override val label: String,
    val stroke: Stroke,
    private val platform: GesturePlatform,
) : GestureAction {
    companion object {
        fun feedNext(p: GesturePlatform) = SwipeAction(ActionIds.FEED_NEXT, "Next video / scroll feed", GestureStrokes.FEED_NEXT, p)
        fun feedPrevious(p: GesturePlatform) =
            SwipeAction(ActionIds.FEED_PREVIOUS, "Previous video", GestureStrokes.FEED_PREVIOUS, p)
        fun pageNext(p: GesturePlatform) = SwipeAction(ActionIds.PAGE_NEXT, "Turn page", GestureStrokes.PAGE_NEXT, p)
    }

    override val requirements: Set<Requirement> = setOf(Requirement.ACCESSIBILITY, Requirement.SCREEN_ON_UNLOCKED)

    override fun transport(foregroundPkg: String?, appEventMode: Int): RingTransport = RingTransport.AppEvents(appEventMode)

    override suspend fun execute(ctx: ActionContext): ActionResult {
        if (!ctx.screenOnUnlocked) return ActionResult.Skipped("locked")
        return platform.swipe(stroke)
    }
}
