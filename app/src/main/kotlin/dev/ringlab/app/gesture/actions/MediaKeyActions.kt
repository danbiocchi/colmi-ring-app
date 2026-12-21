package dev.ringlab.app.gesture.actions

import android.view.KeyEvent
import dev.ringlab.app.gesture.ActionContext
import dev.ringlab.app.gesture.ActionResult
import dev.ringlab.app.gesture.GestureAction
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.gesture.RingTransport
import dev.ringlab.app.gesture.engine.ActionIds

/**
 * A media key through `AudioManager.dispatchMediaKeyEvent` (DOWN + UP). No
 * permission, works with the screen off and locked; it goes to the active
 * media session (the player that played last).
 */
class MediaKeyAction(
    override val id: String,
    override val label: String,
    val keyCode: Int,
    private val platform: GesturePlatform,
) : GestureAction {
    companion object {
        fun next(p: GesturePlatform) = MediaKeyAction(ActionIds.MEDIA_NEXT, "Skip to next song", KeyEvent.KEYCODE_MEDIA_NEXT, p)
        fun previous(p: GesturePlatform) =
            MediaKeyAction(ActionIds.MEDIA_PREVIOUS, "Previous song", KeyEvent.KEYCODE_MEDIA_PREVIOUS, p)
        fun playPause(p: GesturePlatform) =
            MediaKeyAction(ActionIds.MEDIA_PLAY_PAUSE, "Play / pause", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, p)
    }

    override val requirements: Set<Requirement> = setOf(Requirement.SERVICE)

    override fun transport(foregroundPkg: String?, appEventMode: Int): RingTransport = RingTransport.AppEvents(appEventMode)

    override suspend fun execute(ctx: ActionContext): ActionResult =
        if (platform.mediaKey(keyCode)) ActionResult.Ok else ActionResult.Failed("media_key")
}
