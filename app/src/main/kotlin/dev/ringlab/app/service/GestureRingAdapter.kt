package dev.ringlab.app.service

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.gesture.GestureRing
import dev.ringlab.app.gesture.ShakeResult
import dev.ringlab.app.sensors.RingActivities
import dev.ringlab.core.Protocol
import dev.ringlab.core.RingPush
import dev.ringlab.core.TapModeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [GestureRing] over the controller's one [RingConnection].
 *
 * Every ring write runs through [RingActivities.exclusive]: live heart rate (or whatever
 * streams) is stopped first, with its stop packet, and started again afterwards. Each
 * call is ONE attempt with a 1 s reply timeout; the engine owns the retries. The reply
 * rules are RingConnection's: a tap-mode write counts only on the echo `3b 02 01 <mode>`,
 * a read only on `3b 01 01 ..`.
 *
 * The controller sets [setLinkReady] after the handshake and `01`
 * and forwards every parsed push to [onPush]. No Android classes.
 */
class GestureRingAdapter(
    private val connection: () -> RingConnection?,
    private val activities: RingActivities,
    private val timeoutMs: Long = RingConnection.GESTURE_REPLY_TIMEOUT_MS,
    private val log: (String) -> Unit = {},
) : GestureRing {
    private val ready = MutableStateFlow(false)
    override val linkReady: StateFlow<Boolean> = ready.asStateFlow()

    private val pushFlow = MutableSharedFlow<RingPush>(extraBufferCapacity = 64)
    override val pushes: SharedFlow<RingPush> = pushFlow.asSharedFlow()

    override val hardware: String? get() = connection()?.hardware

    fun setLinkReady(value: Boolean) {
        ready.value = value
    }

    /** Every parsed push, on the main thread (RingConnection.onPush). */
    fun onPush(p: RingPush) {
        pushFlow.tryEmit(p)
    }

    private suspend fun <T> onRing(label: String, fallback: T, block: suspend (RingConnection) -> T): T {
        val c = connection() ?: return fallback
        if (c.isDisconnected || !ready.value) return fallback
        // Second hardware gate, independent of engine state:
        // nothing gesture-related ever reaches a ring that is not an RT09CR2.
        if (!dev.ringlab.app.gesture.engine.GestureEngine.hardwareSupported(c.hardware)) {
            log("gesture $label not sent: ring hardware ${c.hardware ?: "unknown"} is not supported")
            return fallback
        }
        return try {
            activities.exclusive(c, "Paused for: $label") { block(c) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("gesture $label failed: ${e.message ?: e.javaClass.simpleName}")
            fallback
        }
    }

    override suspend fun readTapMode(): TapModeState? = onRing("tap mode read", null) { it.readTapMode(timeoutMs) }

    override suspend fun writeTapMode(mode: Int): Boolean = onRing("tap mode write", false) { it.writeTapMode(mode, timeoutMs) }

    override suspend fun setShake(on: Boolean): ShakeResult = onRing("shake setting", ShakeResult.NO_REPLY) { it.setShake(on, timeoutMs) }

    /** `04 02 0a 47 42` (unused in v1). The ring may not answer it; true = it answered. */
    override suspend fun sendPhoneMode(): Boolean = onRing("phone mode", false) {
        it.request(Protocol.phoneNameRequest(), Protocol.OP_PHONE_NAME, timeoutMs) != null
    }
}
