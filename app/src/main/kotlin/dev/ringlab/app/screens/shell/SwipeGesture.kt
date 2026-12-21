package dev.ringlab.app.screens.shell

import android.animation.ValueAnimator
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange

/**
 * The touch side of the tab swipe ([TabSwipe], [SwipeRules]).
 *
 * v0.13.1: a swipe that starts on something tappable still changes the tab, so the swipe decides
 * FIRST. Each move is looked at in the initial pass, before the screen's own scroll and the card under the finger see
 * it. A move that is more sideways than up or down ([SwipeRules.axis]) claims the touch at once and is consumed, so the
 * up-and-down scroll never starts and the card is not tapped. v0.13 looked only after the children, and Home's scroll
 * took any drag that drifted a touch slop (about 8 dp) vertically first: a natural, slightly arced thumb swipe was lost.
 * - Up-and-down drags are left to the screen: once a touch goes up or down past the slop it is the scroll's.
 * - A child that already took the touch (it consumed a move before this claimed it) keeps it: checked after the
 *   children, in the final pass of the same move.
 * - A touch that starts inside the system gesture insets ([edgeLeft], [edgeRight], px) is Android's back gesture.
 * - Two fingers: left alone.
 *
 * [onDrag] gets the horizontal travel (px) while the finger is down; [onEnd] the travel and the speed (px/s) at release;
 * [onCancel] runs when a claimed touch is lost (a second finger, the system took it).
 */
fun Modifier.tabSwipe(
    enabled: () -> Boolean,
    edgeLeft: () -> Float,
    edgeRight: () -> Float,
    onDrag: (dx: Float) -> Unit,
    onEnd: (dx: Float, vx: Float) -> Unit,
    onCancel: () -> Unit,
): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!enabled()) return@awaitEachGesture
        if (!SwipeRules.startsInside(down.position.x, size.width.toFloat(), edgeLeft(), edgeRight())) return@awaitEachGesture
        val slop = viewConfiguration.touchSlop
        val tracker = VelocityTracker()
        tracker.addPointerInputChange(down)
        var dx = 0f
        var dy = 0f
        var mine = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change == null || event.changes.count { it.pressed } > 1) {
                if (mine) onCancel()
                return@awaitEachGesture
            }
            // A child (or the system) that already took this touch keeps it.
            if (!mine && change.isConsumed) return@awaitEachGesture
            dx += change.position.x - change.previousPosition.x
            dy += change.position.y - change.previousPosition.y
            tracker.addPointerInputChange(change)
            if (!change.pressed) {
                if (mine) {
                    change.consume()
                    onEnd(dx, tracker.calculateVelocity().x)
                }
                return@awaitEachGesture
            }
            if (!mine) {
                when (SwipeRules.axis(dx, dy, slop)) {
                    SwipeAxis.HORIZONTAL -> mine = true
                    SwipeAxis.OTHER -> return@awaitEachGesture
                    null -> {}
                }
            }
            if (mine) {
                change.consume()
                onDrag(dx)
            } else {
                // Not decided yet: see whether a child took this move (a scroll past its slop). If so, it keeps the touch.
                val after = awaitPointerEvent(PointerEventPass.Final)
                val same = after.changes.firstOrNull { it.id == down.id }
                if (same == null || same.isConsumed) return@awaitEachGesture
                if (!same.pressed) return@awaitEachGesture
            }
        }
    }
}

/** Reduce motion: the phone's animator scale is 0 ("Remove animations"). Read at each swipe, so a change applies at once. */
fun animationsOff(): Boolean = !ValueAnimator.areAnimatorsEnabled()
