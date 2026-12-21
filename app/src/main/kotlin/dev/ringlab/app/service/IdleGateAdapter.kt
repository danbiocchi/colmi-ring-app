package dev.ringlab.app.service

import dev.ringlab.app.gesture.RingIdleGate
import dev.ringlab.app.sensors.RingActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * [RingIdleGate] over [dev.ringlab.app.sensors.RingActivities.activity]:
 * automatic gesture writes may run while the ring is idle or only shows live heart rate
 * (which RingActivities.exclusive pauses around the write), never during a sync, a raw
 * stream or a measurement.
 */
class IdleGateAdapter(scope: CoroutineScope, activity: StateFlow<RingActivity>) : RingIdleGate {
    companion object {
        fun idleOrLive(a: RingActivity): Boolean = a == RingActivity.IDLE || a == RingActivity.LIVE_HR
    }

    override val idleOrLive: StateFlow<Boolean> =
        activity.map { idleOrLive(it) }.stateIn(scope, SharingStarted.Eagerly, idleOrLive(activity.value))
}
