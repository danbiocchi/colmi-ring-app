package dev.ringlab.app.gesture.actions

import dev.ringlab.app.gesture.ActionContext
import dev.ringlab.app.gesture.ActionResult
import dev.ringlab.app.gesture.GestureAction
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.gesture.RingTransport
import dev.ringlab.app.gesture.engine.ActionIds
import dev.ringlab.app.gesture.engine.RecommendsRequirements
import dev.ringlab.app.gesture.engine.TapModes

/**
 * "Take photo (RingLab camera)": RingCameraActivity takes the picture if it is
 * resumed; otherwise it is launched from the accessibility service (allowed
 * from the background while that service is bound) and shoots once the
 * preview runs. Without the service a notification "Open camera" is posted.
 * On a locked or dark screen with the activity not resumed: `skipped:locked`.
 */
class CameraRingLabAction(private val platform: GesturePlatform) : GestureAction, RecommendsRequirements {
    override val id: String = ActionIds.CAMERA_RINGLAB
    override val label: String = "Take photo (RingLab camera)"
    override val requirements: Set<Requirement> = setOf(Requirement.CAMERA_PERMISSION)
    override val recommended: Set<Requirement> = setOf(Requirement.ACCESSIBILITY)

    override fun transport(foregroundPkg: String?, appEventMode: Int): RingTransport = RingTransport.AppEvents(appEventMode)

    override suspend fun execute(ctx: ActionContext): ActionResult = platform.shootRingLab(ctx)
}

/**
 * "Take photo (my camera app)": the phone does nothing; the ring itself sends
 * HID Volume Down (tap mode 5) while a camera app is in front. Needs the
 * one-time bond ("Pair once"); the accessibility service is recommended
 * because it tells us which app is in front.
 *
 * In mode 5 the ring sends no push, so when execute() runs at all the ring
 * was in app mode: either no camera app was in front, or the ring's input
 * device was absent.
 */
class CameraPhoneAction(private val platform: GesturePlatform) : GestureAction, RecommendsRequirements {
    override val id: String = ActionIds.CAMERA_PHONE
    override val label: String = "Take photo (my camera app)"
    override val requirements: Set<Requirement> = setOf(Requirement.BOND_HID)
    override val recommended: Set<Requirement> = setOf(Requirement.ACCESSIBILITY)

    override fun transport(foregroundPkg: String?, appEventMode: Int): RingTransport =
        if (foregroundPkg != null && foregroundPkg in platform.cameraPackages()) {
            RingTransport.Hid(TapModes.HID_VOLUME_DOWN)
        } else {
            RingTransport.AppEvents(appEventMode)
        }

    override suspend fun execute(ctx: ActionContext): ActionResult {
        val pkg = ctx.foregroundPkg
        return if (pkg != null && pkg in platform.cameraPackages()) {
            ActionResult.Skipped("hid_absent")
        } else {
            ActionResult.Skipped("not_camera_app")
        }
    }
}
