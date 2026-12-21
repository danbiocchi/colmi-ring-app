package dev.ringlab.app.gesture

import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.core.RingPush
import dev.ringlab.core.TapModeState
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * Gesture ports (frozen contracts).
 *
 * The gesture engine depends only on these. The app provides the Android
 * PhoneState and the ring, idle-gate and event-sink adapters. Tests use fakes.
 */

/** Adapter over RingController/RingConnection. */
interface GestureRing {
    /** True after handshake + 01. */
    val linkReady: StateFlow<Boolean>

    /** Every parsed push, main thread. */
    val pushes: SharedFlow<RingPush>
    val hardware: String?

    /** Null = no reply. */
    suspend fun readTapMode(): TapModeState?

    /** True = echo seen. */
    suspend fun writeTapMode(mode: Int): Boolean
    suspend fun setShake(on: Boolean): ShakeResult

    /** Sends 04 02 0a 47 42; unused in v1. */
    suspend fun sendPhoneMode(): Boolean
}

enum class ShakeResult { OK, NO_REPLY, REFUSED }

enum class GestureKind { TAP, DOUBLE_TAP, SHAKE }

enum class Requirement {
    BLUETOOTH,
    NOTIFICATIONS,
    BATTERY_UNRESTRICTED,
    SERVICE,
    ACCESSIBILITY,
    SCREEN_ON_UNLOCKED,
    CAMERA_PERMISSION,
    BOND_HID,
}

sealed interface RingTransport {
    data class AppEvents(val mode: Int) : RingTransport
    data class Hid(val mode: Int) : RingTransport
}

sealed interface ActionResult {
    data object Ok : ActionResult
    data class Skipped(val why: String) : ActionResult
    data class Failed(val why: String) : ActionResult
}

data class GestureEvent(val kind: GestureKind, val rawHex: String, val receivedAtMs: Long)

data class ActionContext(val event: GestureEvent, val foregroundPkg: String?, val screenOnUnlocked: Boolean)

interface GestureAction {
    /** Stable registry id; stored in settings. */
    val id: String
    val label: String
    val requirements: Set<Requirement>

    /** Transport the ring must use while this action is bound and [foregroundPkg] is in front. */
    fun transport(foregroundPkg: String?, appEventMode: Int): RingTransport
    suspend fun execute(ctx: ActionContext): ActionResult
}

interface ActionRegistry {
    fun all(): List<GestureAction>
    fun byId(id: String): GestureAction?
}

/** [packages] null = any foreground app. */
data class GestureBinding(val gesture: GestureKind, val actionId: String, val packages: Set<String>? = null)

/** Local start/end minutes of the day. */
data class QuietHours(val startMinute: Int, val endMinute: Int)

enum class Engine { APP, RING_ONLY }

/** Stored by SharedPrefsGestureSettingsStore. */
data class GestureSettings(
    val enabled: Boolean = false,
    val engine: Engine = Engine.APP,
    /** 10 or 7. */
    val appEventMode: Int = 10,
    val bindings: List<GestureBinding> = listOf(GestureBinding(GestureKind.TAP, "media.next")),
    val shakeEnabled: Boolean = false,
    val ignoreWhileWalking: Boolean = true,
    val onlyWhenScreenOn: Boolean = false,
    /** Local start/end minutes. */
    val quietHours: QuietHours? = null,
    /** camera.phone without accessibility. */
    val cameraPhoneAlwaysHid: Boolean = false,
    val lastArmedMode: Int = 0,
    val userDisarmed: Boolean = true,
    /** (fix) Engine-owned: shake (02 04) was last switched ON on the ring, so a disable while away sends 02 06. */
    val shakeOnRing: Boolean = false,
)

interface GestureSettingsStore {
    fun load(): GestureSettings
    fun save(s: GestureSettings)
}

interface GestureEventSink {
    /** Writes one gesture_events row. */
    fun record(row: GestureEventRow)

    /** Settings JSON after every change -> settings_log kind app_gestures. */
    fun settingsChanged(json: String)
}

/** Android impl in the app, fake in tests. */
interface PhoneState {
    /** Filtered and debounced. */
    val foregroundPkg: StateFlow<String?>
    val screenOnUnlocked: Boolean
    val unmetRequirements: StateFlow<Set<Requirement>>
    val screenOnEvents: SharedFlow<Unit>

    /** (fix) Screen off / keyguard shown. Default: never (fakes that do not care). */
    val screenOffEvents: SharedFlow<Unit> get() = kotlinx.coroutines.flow.MutableSharedFlow()

    /** The ring's HID InputDevice is present now (camera.phone). */
    val hidInputPresent: Boolean
}

/** What the engine needs from RingActivities without depending on it: background re-arms wait for this. */
interface RingIdleGate {
    /** True when RingActivities is IDLE or LIVE_HR. */
    val idleOrLive: StateFlow<Boolean>
}
