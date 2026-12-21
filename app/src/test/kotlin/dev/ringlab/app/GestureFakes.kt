package dev.ringlab.app

import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.app.gesture.ActionContext
import dev.ringlab.app.gesture.ActionRegistry
import dev.ringlab.app.gesture.ActionResult
import dev.ringlab.app.gesture.GestureAction
import dev.ringlab.app.gesture.GestureEventSink
import dev.ringlab.app.gesture.GestureRing
import dev.ringlab.app.gesture.GestureSettings
import dev.ringlab.app.gesture.GestureSettingsStore
import dev.ringlab.app.gesture.PhoneState
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.gesture.RingIdleGate
import dev.ringlab.app.gesture.RingTransport
import dev.ringlab.app.gesture.ShakeResult
import dev.ringlab.app.gesture.actions.DefaultActionRegistry
import dev.ringlab.app.gesture.actions.GesturePlatform
import dev.ringlab.app.gesture.actions.defaultActions
import dev.ringlab.app.gesture.engine.ActionIds
import dev.ringlab.app.gesture.engine.RecommendsRequirements
import dev.ringlab.app.gesture.engine.Stroke
import dev.ringlab.app.gesture.engine.TapModes
import dev.ringlab.core.Protocol
import dev.ringlab.core.RingPush
import dev.ringlab.core.TapModeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * A ring for the gesture engine. Records every request as text ("r", "w0", "w10",
 * "shake+", "shake-") and keeps the tap mode like the firmware does: kept across a
 * disconnect, lost on [reboot]. The allow-list is checked here too: a write of a
 * mode the protocol refuses fails the test.
 */
class FakeGestureRing(override var hardware: String? = "RT09CR2") : GestureRing {
    override val linkReady = MutableStateFlow(false)
    override val pushes = MutableSharedFlow<RingPush>(extraBufferCapacity = 64)

    val tx = mutableListOf<String>()
    var mode = 0
    var echo = true
    var reads = true
    val shakeResults = ArrayDeque<ShakeResult>()

    override suspend fun readTapMode(): TapModeState? {
        tx += "r"
        return if (reads) TapModeState(mode, 1, "3b0101" + "%02x".format(mode)) else null
    }

    override suspend fun writeTapMode(mode: Int): Boolean {
        tx += "w$mode"
        // The real builder refuses anything off the allow-list; so must the engine.
        Protocol.tapModeWriteRequest(mode)
        if (!echo) return false
        this.mode = mode
        return true
    }

    override suspend fun setShake(on: Boolean): ShakeResult {
        tx += if (on) "shake+" else "shake-"
        return shakeResults.removeFirstOrNull() ?: ShakeResult.OK
    }

    override suspend fun sendPhoneMode(): Boolean {
        tx += "phone"
        return true
    }

    fun reboot() {
        mode = 0
    }

    fun writes(): List<String> = tx.filter { it.startsWith("w") }
}

class FakePhoneState(
    fg: String? = null,
    unmet: Set<Requirement> = emptySet(),
) : PhoneState {
    override val foregroundPkg = MutableStateFlow(fg)
    override var screenOnUnlocked: Boolean = true
    override val unmetRequirements = MutableStateFlow(unmet)
    override val screenOnEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val screenOffEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override var hidInputPresent: Boolean = true
}

class FakeIdleGate(idle: Boolean = true) : RingIdleGate {
    override val idleOrLive = MutableStateFlow(idle)
}

class FakeSettingsStore(var stored: GestureSettings = GestureSettings()) : GestureSettingsStore {
    var saves = 0
    override fun load(): GestureSettings = stored
    override fun save(s: GestureSettings) {
        saves++
        stored = s
    }
}

class FakeSink : GestureEventSink {
    val rows = mutableListOf<GestureEventRow>()
    val settingsJson = mutableListOf<String>()
    override fun record(row: GestureEventRow) {
        rows += row
    }

    override fun settingsChanged(json: String) {
        settingsJson += json
    }

    fun results(): List<String> = rows.map { it.result }
}

/** A configurable action. [runs] counts executions. */
class FakeAction(
    override val id: String,
    override val requirements: Set<Requirement> = emptySet(),
    private val transportFn: (String?, Int) -> RingTransport = { _, m -> RingTransport.AppEvents(m) },
    var result: ActionResult = ActionResult.Ok,
    override val label: String = id,
) : GestureAction {
    var runs = 0
    var delayMs = 0L
    val contexts = mutableListOf<ActionContext>()
    override fun transport(foregroundPkg: String?, appEventMode: Int): RingTransport = transportFn(foregroundPkg, appEventMode)
    override suspend fun execute(ctx: ActionContext): ActionResult {
        runs++
        contexts += ctx
        if (delayMs > 0) delay(delayMs)
        return result
    }
}

const val CAMERA_PKG = "com.example.camera"

/** The v1 action set with fake behaviour, ids as in the app. */
fun fakeRegistry(): Pair<ActionRegistry, Map<String, FakeAction>> {
    val actions = listOf(
        FakeAction(ActionIds.MEDIA_NEXT, setOf(Requirement.SERVICE)),
        FakeAction(ActionIds.MEDIA_PREVIOUS, setOf(Requirement.SERVICE)),
        FakeAction(ActionIds.MEDIA_PLAY_PAUSE, setOf(Requirement.SERVICE)),
        FakeAction(ActionIds.FEED_NEXT, setOf(Requirement.ACCESSIBILITY, Requirement.SCREEN_ON_UNLOCKED)),
        FakeAction(ActionIds.PAGE_NEXT, setOf(Requirement.ACCESSIBILITY, Requirement.SCREEN_ON_UNLOCKED)),
        FakeAction(ActionIds.CAMERA_RINGLAB, setOf(Requirement.CAMERA_PERMISSION)),
        FakeAction(
            ActionIds.CAMERA_PHONE,
            setOf(Requirement.BOND_HID),
            transportFn = { pkg, m -> if (pkg == CAMERA_PKG) RingTransport.Hid(TapModes.HID_VOLUME_DOWN) else RingTransport.AppEvents(m) },
            result = ActionResult.Skipped("not_camera_app"),
        ),
    )
    return DefaultActionRegistry(actions) to actions.associateBy { it.id }
}

/** A GesturePlatform that touches no Android API (for the real v1 action classes). */
class FakePlatform(var cameras: Set<String> = setOf(CAMERA_PKG)) : GesturePlatform {
    val keys = mutableListOf<Int>()
    val strokes = mutableListOf<Stroke>()
    override fun mediaKey(keyCode: Int): Boolean {
        keys += keyCode
        return true
    }

    override suspend fun swipe(stroke: Stroke): ActionResult {
        strokes += stroke
        return ActionResult.Ok
    }

    override fun cameraPackages(): Set<String> = cameras
    override suspend fun shootRingLab(ctx: ActionContext): ActionResult = ActionResult.Ok
}

fun realRegistry(platform: GesturePlatform = FakePlatform()): ActionRegistry = DefaultActionRegistry(defaultActions(platform))

@Suppress("unused")
fun recommended(a: GestureAction): Set<Requirement> = (a as? RecommendsRequirements)?.recommended ?: emptySet()

/** Push frames built with the real checksum. */
object GesturePushes {
    private fun packet(vararg head: Int): ByteArray {
        val p = ByteArray(16)
        head.forEachIndexed { i, b -> p[i] = b.toByte() }
        var sum = 0
        for (i in 0 until 15) sum += p[i].toInt() and 0xFF
        p[15] = (sum and 0xFF).toByte()
        return p
    }

    val TAP10: ByteArray get() = packet(0x73, 0x30, 0x01)
    val TAP7: ByteArray get() = packet(0x73, 0x29)
    val SHAKE: ByteArray get() = packet(0x02, 0x02)
    fun battery(percent: Int, charging: Boolean) = packet(0x73, 0x0c, percent, if (charging) 1 else 0)
    fun live(steps: Int) = packet(0x73, 0x12, (steps shr 16) and 0xFF, (steps shr 8) and 0xFF, steps and 0xFF)
    val STORED_HR: ByteArray get() = packet(0x73, 0x01)

    fun push(bytes: ByteArray): RingPush = requireNotNull(Protocol.parsePush(bytes)) { "not a push" }
}
