package dev.ringlab.app.gesture.actions

import android.content.Context
import dev.ringlab.app.gesture.ActionContext
import dev.ringlab.app.gesture.ActionRegistry
import dev.ringlab.app.gesture.ActionResult
import dev.ringlab.app.gesture.GestureAction
import dev.ringlab.app.gesture.android.AndroidGesturePlatform
import dev.ringlab.app.gesture.engine.Stroke

/**
 * What the v1 actions need from the phone. The Android implementation is
 * [AndroidGesturePlatform]; tests use a fake, so the registry (ids, order,
 * requirements, transports) is checked on the JVM.
 */
interface GesturePlatform {
    /** Sends a media key DOWN + UP through AudioManager. False when it could not be sent. */
    fun mediaKey(keyCode: Int): Boolean

    /** Performs a swipe through the accessibility service (Skipped("a11y_off") while it is unbound). */
    suspend fun swipe(stroke: Stroke): ActionResult

    /** Packages that answer the still-image camera intents (cached; refreshed now and then). */
    fun cameraPackages(): Set<String>

    /** Takes a picture with RingCameraActivity, launching it when allowed. */
    suspend fun shootRingLab(ctx: ActionContext): ActionResult
}

/**
 * The action registry. Ids must be unique; the order is
 * the order of the picker. New actions are one more class plus one
 * [register] call; the engine needs no change.
 */
class DefaultActionRegistry(initial: List<GestureAction> = emptyList()) : ActionRegistry {
    private val actions = LinkedHashMap<String, GestureAction>()

    init {
        initial.forEach { register(it) }
    }

    fun register(action: GestureAction): DefaultActionRegistry {
        require(action.id.isNotBlank()) { "action id is blank" }
        require(action.id !in actions) { "duplicate action id ${action.id}" }
        actions[action.id] = action
        return this
    }

    override fun all(): List<GestureAction> = actions.values.toList()

    override fun byId(id: String): GestureAction? = actions[id]
}

/** The v1 actions, in picker order. */
fun defaultActions(platform: GesturePlatform): List<GestureAction> = listOf(
    MediaKeyAction.next(platform),
    MediaKeyAction.previous(platform),
    MediaKeyAction.playPause(platform),
    SwipeAction.feedNext(platform),
    SwipeAction.feedPrevious(platform),
    SwipeAction.pageNext(platform),
    CameraRingLabAction(platform),
    CameraPhoneAction(platform),
)

/** The registry the app uses (public API). */
fun defaultActionRegistry(context: Context): ActionRegistry =
    DefaultActionRegistry(defaultActions(AndroidGesturePlatform.get(context)))
