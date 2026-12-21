package dev.ringlab.app.gesture.engine

import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.app.gesture.ActionContext
import dev.ringlab.app.gesture.ActionRegistry
import dev.ringlab.app.gesture.ActionResult
import dev.ringlab.app.gesture.Engine
import dev.ringlab.app.gesture.GestureEvent
import dev.ringlab.app.gesture.GestureEventSink
import dev.ringlab.app.gesture.GestureKind
import dev.ringlab.app.gesture.GestureRing
import dev.ringlab.app.gesture.GestureSettings
import dev.ringlab.app.gesture.GestureSettingsStore
import dev.ringlab.app.gesture.PhoneState
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.gesture.RingIdleGate
import dev.ringlab.app.gesture.ShakeResult
import dev.ringlab.core.RingPush
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the Gestures screen shows. */
data class GestureUiState(
    /** OFF, NEEDS_SETUP, WAIT_LINK, VERIFY, ARMED, PAUSED. */
    val phase: String,
    /** The tap mode the ring was last verified to be in; null = unknown. */
    val armedMode: Int?,
    /** Engine clock (ms) of the last tap/shake push; drives the "Tap received" flash. */
    val lastEventAtMs: Long?,
    val eventCount: Int,
    val lastLatencyMs: Long?,
    val faults: Set<String>,
    /** Checklist items that are missing now (only the ones relevant to the current settings). */
    val unmet: Set<Requirement>,
)

/** Phase names of [GestureUiState.phase]. */
object GesturePhase {
    const val OFF = "OFF"
    const val NEEDS_SETUP = "NEEDS_SETUP"
    const val WAIT_LINK = "WAIT_LINK"
    const val VERIFY = "VERIFY"
    const val ARMED = "ARMED"
    const val PAUSED = "PAUSED"
}

/** Fault chips of [GestureUiState.faults]. They never stop the engine. */
object GestureFaults {
    const val A11Y_OFF = "A11Y_OFF"
    const val NO_NOTIFICATION_PERMISSION = "NO_NOTIFICATION_PERMISSION"
    const val NO_CAMERA_PERMISSION = "NO_CAMERA_PERMISSION"
    const val BOND_LOST = "BOND_LOST"
    const val HID_ABSENT = "HID_ABSENT"
    const val HID_MOUSE_MAP = "HID_MOUSE_MAP"
    const val CHARGING = "CHARGING"
    const val FAULT_RING = "FAULT_RING"

    /** RING_ONLY with an action the ring cannot do natively: the ring is left at mode 0. */
    const val RING_ONLY_UNSUPPORTED = "RING_ONLY_UNSUPPORTED"

    /** The ring answered the shake write with something other than `02 00`. */
    const val SHAKE_REFUSED = "SHAKE_REFUSED"

    /** The DIS hardware string is not an RT09CR2: v1 does not arm other rings. */
    const val UNSUPPORTED_RING = "UNSUPPORTED_RING"
}

/**
 * The gesture engine. Pure Kotlin: it talks to the
 * ring, the phone and the store only through the ports of GesturePorts.kt, so
 * the whole state machine runs on the JVM with fakes and virtual time.
 *
 * Threading: [scope] must be single-threaded (Dispatchers.Main.immediate in the
 * app, the test scheduler in tests). Ring writes are serialised by a mutex.
 *
 * Re-arm rules, in short:
 * - every (re)connect runs VERIFY: read the mode (reboot detection), then a
 *   forced re-arm (write 0, then the wanted mode D), each write verified by its
 *   echo with 2 retries; failures give FAULT_RING and a retry every
 *   [FAULT_RETRY_MS];
 * - screen-on re-arms when the last forced one is >= [SCREEN_ON_REARM_MS] old;
 * - a forced re-arm every [HOURLY_REARM_MS] (silent FIFO-watchdog loss). The
 *   due check runs on every push, on screen-on and on a timer, because timers
 *   stall in deep sleep;
 * - a foreground-app change only writes D' (no forced 0);
 * - automatic (background) writes wait for [RingIdleGate.idleOrLive]; the user's
 *   own changes, "Re-arm now", disable and the connect-time VERIFY do not.
 */
class GestureEngine(
    private val scope: CoroutineScope,
    private val ring: GestureRing,
    private val registry: ActionRegistry,
    private val settingsStore: GestureSettingsStore,
    private val phone: PhoneState,
    private val sink: GestureEventSink,
    private val idle: RingIdleGate,
    /** ms; SystemClock.elapsedRealtime in the app (it counts deep sleep). */
    private val clock: () -> Long,
    /** UTC timestamp text for gesture_events.t_utc. */
    private val wallUtc: () -> String,
    /** Local minute of the day (quiet hours). */
    private val minuteOfDay: () -> Int = { java.time.LocalTime.now().let { it.hour * 60 + it.minute } },
    private val timerPeriodMs: Long = TIMER_PERIOD_MS,
) {
    companion object {
        const val SCREEN_ON_REARM_MS = 10 * 60_000L
        const val HOURLY_REARM_MS = 60 * 60_000L
        const val FAULT_RETRY_MS = 2 * 60_000L
        const val TIMER_PERIOD_MS = 60_000L

        /** One try plus 2 retries per write. */
        const val WRITE_TRIES = 3
        const val EVENT_LOG_SIZE = 100

        /**
         * Hardware strings v1 talks to: only RT09CR2*. A
         * null or blank string (the DIS read failed) is NOT supported: no read,
         * no write, no shake goes to a ring whose firmware family is unknown.
         */
        fun hardwareSupported(hw: String?): Boolean = hw != null && hw.trim().startsWith("RT09CR2")

        fun resultText(r: ActionResult): String = when (r) {
            ActionResult.Ok -> "ok"
            is ActionResult.Skipped -> "skipped:${r.why}"
            is ActionResult.Failed -> "failed:${r.why}"
        }
    }

    private val resolver = Resolver(registry)
    private val recognizer = Recognizer()
    private val walking = WalkingFilter()
    private val rateLimiter = RateLimiter()
    private val ringLock = Mutex()

    private val settingsFlow = MutableStateFlow(settingsStore.load())

    /** The current settings (the store is written on every change). */
    val settings: StateFlow<GestureSettings> = settingsFlow.asStateFlow()

    private val uiFlow = MutableStateFlow(
        GestureUiState(GesturePhase.OFF, null, null, 0, null, emptySet(), emptySet()),
    )
    val state: StateFlow<GestureUiState> = uiFlow.asStateFlow()

    private val eventLog = MutableStateFlow<List<GestureEventRow>>(emptyList())

    /** The last [EVENT_LOG_SIZE] rows this engine recorded, newest first (also in gesture_events). */
    val recentEvents: StateFlow<List<GestureEventRow>> = eventLog.asStateFlow()

    /** Called when VERIFY reads mode 0 where a non-zero mode was armed (the ring probably restarted). */
    var onModeLost: (() -> Unit)? = null

    // ---- engine state (single-threaded) ----
    private var job: Job? = null
    private var engineScope: CoroutineScope? = null
    private var linkUp = false
    private var verifiedThisLink = false
    private var verifying = false
    private var armedMode: Int? = null
    private var lastForcedAt: Long? = null
    private var lastAttemptAt: Long? = null
    private var shakeOnRing = false
    private var shakeRetryPending = false
    private var charging = false
    private var lastQuiet: Boolean? = null
    private var hidAbsent = false
    private var ringFault = false
    private var shakeRefused = false
    private var ringOnlyUnsupported = false
    private var unsupportedRing = false

    // background (automatic) work, gated by the idle gate
    private var screenOnPending = false
    private var quietEndedPending = false
    private var bgRunning = false
    private var kickQueued = false
    private var flushJob: Job? = null

    private var eventCount = 0
    private var lastEventAt: Long? = null
    private var lastLatency: Long? = null

    // ------------------------------------------------------------------ lifecycle

    /** Collects linkReady / pushes / phone flows. Idempotent. */
    fun start() {
        if (job != null) return
        val j = SupervisorJob(scope.coroutineContext[Job])
        val es = CoroutineScope(scope.coroutineContext + j)
        job = j
        engineScope = es
        lastQuiet = quietNow()
        es.launch { ring.linkReady.collect { onLink(it) } }
        es.launch { ring.pushes.collect { onPush(it) } }
        es.launch { phone.foregroundPkg.collect { onForeground() } }
        es.launch { phone.unmetRequirements.collect { onUnmetChanged() } }
        es.launch { phone.screenOnEvents.collect { onScreenOn() } }
        es.launch { phone.screenOffEvents.collect { onScreenOff() } }
        es.launch { idle.idleOrLive.collect { if (it && kickQueued) kick() } }
        es.launch {
            while (true) {
                delay(timerPeriodMs)
                periodicCheck()
            }
        }
        refresh()
    }

    /** Stops collecting. The ring keeps its mode (use update(enabled = false) to disarm). */
    fun stop() {
        job?.cancel()
        job = null
        engineScope = null
        flushJob = null
        bgRunning = false
        kickQueued = false
        verifying = false
        recognizer.reset()
    }

    // ------------------------------------------------------------------ public API

    /** Persists [newSettings] and reconciles the ring mode at once (a user change). */
    fun update(newSettings: GestureSettings) {
        val old = settingsFlow.value
        // lastArmedMode / userDisarmed belong to the engine: a stale copy from the UI must not overwrite them.
        val s = newSettings.copy(lastArmedMode = old.lastArmedMode, userDisarmed = old.userDisarmed, shakeOnRing = old.shakeOnRing)
        if (s == old) return
        settingsFlow.value = s
        settingsStore.save(s)
        sink.settingsChanged(GestureSettingsCodec.encode(s))
        recognizer.reset()
        val es = engineScope
        if (es == null) {
            refresh()
            return
        }
        val j = es.launch {
            when {
                old.enabled && !s.enabled -> ringLock.withLock { disarm(shakeWasWanted = old.shakeEnabled) }
                !old.enabled && s.enabled -> {
                    persist { it.copy(userDisarmed = false) }
                    if (readyToArm()) ringLock.withLock { verify("enable") }
                }
                s.enabled -> ringLock.withLock { userReconcile(old, s) }
            }
            refresh()
        }
        if (old.enabled && !s.enabled) disarmJob = j
        refresh()
    }

    private var disarmJob: Job? = null

    /**
     * Waits until a pending disable has written its mode-0 / shake-off and no gesture
     * write holds the ring. The controller calls this before it closes the link after
     * the service stopped, so [Pause gestures] from the notification is delivered.
     */
    suspend fun awaitDisarmed() {
        disarmJob?.join()
        ringLock.withLock { }
    }

    /** "Re-arm now": a forced re-arm (0, then D), even while an activity runs. */
    fun rearmNow() {
        val es = engineScope ?: return
        es.launch {
            if (!settingsFlow.value.enabled || !linkUp) return@launch
            ringLock.withLock {
                if (!verifiedThisLink) verify("user") else forcedArm("user")
            }
        }
    }

    /** Runs [actionId] once without the ring (the "Test action" button). Recorded as a system row. */
    suspend fun testAction(actionId: String): ActionResult {
        val action = registry.byId(actionId) ?: return ActionResult.Failed("unknown_action").also {
            record("system", null, null, actionId, "failed:unknown_action", null)
        }
        val start = clock()
        val pkg = phone.foregroundPkg.value
        val screen = phone.screenOnUnlocked
        val result = if (Requirement.SCREEN_ON_UNLOCKED in action.requirements && !screen) {
            ActionResult.Skipped("locked")
        } else {
            safeExecute(action, ActionContext(GestureEvent(GestureKind.TAP, "", start), pkg, screen))
        }
        record("system", null, null, actionId, resultText(result), clock() - start, pkg = pkg)
        return result
    }

    // ------------------------------------------------------------------ flows

    private fun onLink(ready: Boolean) {
        if (ready == linkUp) return
        linkUp = ready
        verifiedThisLink = false
        recognizer.reset()
        flushJob?.cancel()
        // The hardware gate is computed once per link (DIS is read before linkReady).
        unsupportedRing = ready && !ringSupported()
        if (!ready) {
            refresh()
            return
        }
        val es = engineScope ?: return
        val s = settingsFlow.value
        when {
            readyToArm() -> es.launch { ringLock.withLock { verify("connect") } }
            !s.enabled && ringSupported() && (s.lastArmedMode != TapModes.OFF || s.shakeOnRing) ->
                // Disabled while the ring was away: take the mode off now (battery).
                es.launch { ringLock.withLock { cleanupDisarm() } }
        }
        refresh()
    }

    private fun onUnmetChanged() {
        refresh()
        if (readyToArm() && !verifiedThisLink && !verifying) {
            engineScope?.launch { ringLock.withLock { if (readyToArm() && !verifiedThisLink) verify("setup_done") } }
        }
    }

    private fun onForeground() {
        refresh()
        if (canBackground()) kick()
    }

    private fun onScreenOn() {
        screenOnPending = true
        periodicCheck()
        if (canBackground()) kick()
    }

    /** Screen off / locked: a HID transport (camera.phone) goes back to app mode. */
    private fun onScreenOff() {
        refresh()
        if (canBackground() && backgroundDue()) kick()
    }

    private fun onPush(p: RingPush) {
        val now = clock()
        when (p) {
            is RingPush.GestureTap -> onTap(p, now)
            is RingPush.Shake -> onShakePush(p, now)
            is RingPush.GestureOther ->
                record("other", p.hex, null, null, "note:subtype_${p.subtype.toString(16)}_arg_${p.arg}", null)
            is RingPush.LiveActivity -> walking.onSteps(p.steps, now)
            is RingPush.Battery -> {
                val was = charging
                charging = p.charging
                if (was != charging) refresh()
            }
            else -> Unit
        }
        periodicCheck()
    }

    // ------------------------------------------------------------------ gestures

    private fun countEvent(now: Long) {
        eventCount++
        lastEventAt = now
        refresh()
    }

    private fun onTap(p: RingPush.GestureTap, now: Long) {
        countEvent(now)
        val s = settingsFlow.value
        val skip = gateSkip(s, now)
        if (skip != null) {
            record("tap", p.hex, "single", null, "skipped:$skip", null)
            return
        }
        if (s.engine == Engine.RING_ONLY) {
            // The ring sends the key itself; a push here is only logged.
            record("tap", p.hex, "single", null, "skipped:ring_only", null)
            return
        }
        val pkg = phone.foregroundPkg.value
        val events = recognizer.onTap(now, p.hex, resolver.doubleBound(s, pkg))
        events.forEach { handle(it) }
        scheduleFlush()
    }

    private fun onShakePush(p: RingPush.Shake, now: Long) {
        countEvent(now)
        val s = settingsFlow.value
        if (!s.shakeEnabled) {
            record("shake", p.hex, "shake", null, "skipped:shake_off", null)
            return
        }
        val skip = gateSkip(s, now)
        if (skip != null) {
            record("shake", p.hex, "shake", null, "skipped:$skip", null)
            return
        }
        handle(recognizer.onShake(now, p.hex))
    }

    /** Reasons to drop a raw event before recognition, or null. */
    private fun gateSkip(s: GestureSettings, now: Long): String? = when {
        !s.enabled -> "off"
        QuietHoursRule.isQuiet(s.quietHours, minuteOfDay()) -> "quiet"
        s.onlyWhenScreenOn && !phone.screenOnUnlocked -> "screen_off"
        s.ignoreWhileWalking && walking.walking(now) -> "walking"
        else -> null
    }

    private fun scheduleFlush() {
        flushJob?.cancel()
        val deadline = recognizer.pendingDeadline() ?: return
        flushJob = engineScope?.launch {
            delay((deadline - clock()).coerceAtLeast(0))
            recognizer.flush(clock()).forEach { handle(it) }
        }
    }

    private fun handle(event: GestureEvent) {
        val s = settingsFlow.value
        val pkg = phone.foregroundPkg.value
        val kind = if (event.kind == GestureKind.SHAKE) "shake" else "tap"
        val gesture = when (event.kind) {
            GestureKind.TAP -> "single"
            GestureKind.DOUBLE_TAP -> "double"
            GestureKind.SHAKE -> "shake"
        }
        val action = resolver.action(s, event.kind, pkg)
        if (action == null) {
            record(kind, event.rawHex, gesture, null, "skipped:unbound", null, pkg = pkg)
            return
        }
        val now = clock()
        if (!rateLimiter.allowed(now)) {
            record(kind, event.rawHex, gesture, action.id, "skipped:rate_limit", null, pkg = pkg)
            return
        }
        val screen = phone.screenOnUnlocked
        if (Requirement.SCREEN_ON_UNLOCKED in action.requirements && !screen) {
            record(kind, event.rawHex, gesture, action.id, "skipped:locked", null, pkg = pkg)
            return
        }
        if (event.kind != GestureKind.SHAKE && resolver.transport(s, pkg, phone.hidInputPresent).hidAbsent) {
            // camera.phone in a camera app but no ring input device: the ring stayed in app mode.
            record(kind, event.rawHex, gesture, action.id, "skipped:hid_absent", null, pkg = pkg)
            return
        }
        rateLimiter.took(now)
        val es = engineScope ?: return
        es.launch {
            val result = safeExecute(action, ActionContext(event, pkg, screen))
            val latency = clock() - event.receivedAtMs
            lastLatency = latency
            record(kind, event.rawHex, gesture, action.id, resultText(result), latency, pkg = pkg)
            refresh()
        }
    }

    private suspend fun safeExecute(action: dev.ringlab.app.gesture.GestureAction, ctx: ActionContext): ActionResult =
        try {
            action.execute(ctx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ActionResult.Failed(e.javaClass.simpleName)
        }

    // ------------------------------------------------------------------ ring writes

    private fun target(): TransportDecision {
        val s = settingsFlow.value
        if (!ringSupported()) return TransportDecision(TapModes.OFF, null)
        if (quietNow()) return TransportDecision(TapModes.OFF, null)
        val d = resolver.transport(s, phone.foregroundPkg.value, phone.hidInputPresent)
        // HID Vol- only while the phone is in use: a locked phone in the pocket must not get
        // Volume Down keys from every knock (the keyguard is ignored by the foreground tracker,
        // so the camera package would otherwise stay "in front"). "Always mode 5" and RING_ONLY
        // are explicit user choices and stay as they are.
        if (s.engine == Engine.APP && !s.cameraPhoneAlwaysHid && d.transport is dev.ringlab.app.gesture.RingTransport.Hid &&
            !phone.screenOnUnlocked
        ) {
            val app = TapModes.appEventMode(s.appEventMode)
            return TransportDecision(app, dev.ringlab.app.gesture.RingTransport.AppEvents(app))
        }
        return d
    }

    private suspend fun writeVerified(mode: Int): Boolean {
        if (mode !in TapModes.ALLOWED) return false // never reaches the ring; the adapter refuses it again
        repeat(WRITE_TRIES) {
            if (!linkUp) return false
            if (ring.writeTapMode(mode)) return true
        }
        return false
    }

    /** VERIFY (connect, enable, setup done): read, reboot check, forced re-arm, shake. Caller holds the lock. */
    private suspend fun verify(reason: String) {
        if (!readyToArm()) return
        verifying = true
        refresh()
        try {
            val s = settingsFlow.value
            val read = ring.readTapMode()
            if (!linkUp) return
            if (read != null) {
                if (read.mode == TapModes.OFF && s.lastArmedMode != TapModes.OFF && !s.userDisarmed) {
                    record("system", read.rawHex, null, null, "note:mode_lost", null)
                    onModeLost?.invoke()
                }
                armedMode = read.mode
            }
            forcedArm(reason)
            if (linkUp) verifiedThisLink = true
            if (settingsFlow.value.shakeEnabled) applyShake(true)
        } finally {
            verifying = false
            refresh()
        }
    }

    /** Write 0, then D (D = 0 writes only 0). Caller holds the lock. */
    private suspend fun forcedArm(reason: String) {
        val now = clock()
        lastAttemptAt = now
        if (!ringSupported()) {
            unsupportedRing = true
            refresh()
            return
        }
        val d = target()
        hidAbsent = d.hidAbsent
        ringOnlyUnsupported = d.unsupported
        var ok = writeVerified(TapModes.OFF)
        if (ok) armedMode = TapModes.OFF
        if (ok && d.mode != TapModes.OFF) {
            ok = writeVerified(d.mode)
            if (ok) armedMode = d.mode
        }
        if (!linkUp) return // a lost link is not a ring fault; the next connect verifies again
        if (ok) {
            ringFault = false
            lastForcedAt = now
            persist { it.copy(lastArmedMode = d.mode) }
            record("system", null, null, null, "note:armed_${TapModes.label(d.mode)}_$reason", null)
        } else {
            ringFault = true
            armedMode = null
            record("system", null, null, null, "failed:no_echo_$reason", null)
        }
        refresh()
    }

    /** A transport switch: write D' only (no forced 0). Caller holds the lock. */
    private suspend fun switchTo(d: TransportDecision) {
        if (!ringSupported()) return
        hidAbsent = d.hidAbsent
        ringOnlyUnsupported = d.unsupported
        if (d.mode == armedMode) return
        if (writeVerified(d.mode)) {
            armedMode = d.mode
            ringFault = false
            persist { it.copy(lastArmedMode = d.mode) }
        } else if (linkUp) {
            ringFault = true
            armedMode = null
            lastAttemptAt = clock()
            record("system", null, null, null, "failed:no_echo_switch", null)
        }
        refresh()
    }

    private suspend fun applyShake(on: Boolean) {
        if (!ringSupported()) return
        when (ring.setShake(on)) {
            ShakeResult.OK -> {
                shakeOnRing = on
                persist { it.copy(shakeOnRing = on) }
                shakeRetryPending = false
                shakeRefused = false
                if (on) charging = false // the ring only ignores 02 04 while charging
            }
            ShakeResult.NO_REPLY -> {
                if (!linkUp) return
                // No reply = the ring is on the charger; retried on Battery(charging = false).
                charging = true
                shakeRetryPending = on
            }
            ShakeResult.REFUSED -> {
                shakeRefused = true
                shakeRetryPending = false
            }
        }
        refresh()
    }

    /** Disable: mode 0, shake off. Caller holds the lock. */
    private suspend fun disarm(shakeWasWanted: Boolean) {
        recognizer.reset()
        persist { it.copy(userDisarmed = true) }
        if (linkUp && ringSupported()) {
            if (writeVerified(TapModes.OFF)) {
                armedMode = TapModes.OFF
                persist { it.copy(lastArmedMode = TapModes.OFF) }
            }
            if (shakeWasWanted || shakeOnRing || settingsFlow.value.shakeOnRing) applyShake(false)
        }
        shakeRetryPending = false
        verifiedThisLink = false
        ringFault = false
        hidAbsent = false
        ringOnlyUnsupported = false
        refresh()
    }

    private suspend fun cleanupDisarm() {
        if (settingsFlow.value.enabled || !linkUp || !ringSupported()) return
        if (settingsFlow.value.lastArmedMode != TapModes.OFF && writeVerified(TapModes.OFF)) {
            armedMode = TapModes.OFF
            persist { it.copy(lastArmedMode = TapModes.OFF) }
        }
        // Shake was left on while the ring was away (persisted): turn it off.
        if (linkUp && settingsFlow.value.shakeOnRing) applyShake(false)
    }

    /** A user change while enabled: re-arm as needed, shake on/off. Caller holds the lock. */
    private suspend fun userReconcile(old: GestureSettings, s: GestureSettings) {
        if (!linkUp) return
        if (!readyToArm()) return
        if (!verifiedThisLink) {
            verify("user")
            return
        }
        val modeModelChanged = old.engine != s.engine || old.appEventMode != s.appEventMode
        if (modeModelChanged || ringFault) forcedArm("user") else switchTo(target())
        if (s.shakeEnabled && !old.shakeEnabled) applyShake(true)
        if (!s.shakeEnabled && old.shakeEnabled) applyShake(false)
        lastQuiet = quietNow()
    }

    // ------------------------------------------------------------------ background work

    private fun quietNow(): Boolean = QuietHoursRule.isQuiet(settingsFlow.value.quietHours, minuteOfDay())

    /** Time-based conditions; runs on every push, on screen-on and on the timer (timers stall in deep sleep). */
    private fun periodicCheck() {
        val q = quietNow()
        val was = lastQuiet
        lastQuiet = q
        if (was != null && was && !q) quietEndedPending = true
        if (was != q) refresh()
        if (canBackground() && backgroundDue()) kick()
    }

    private fun canBackground(): Boolean =
        settingsFlow.value.enabled && linkUp && ringSupported() && verifiedThisLink && !verifying && hardRequirementsMet()

    private fun forcedDue(now: Long): Boolean {
        val last = lastForcedAt
        if (quietEndedPending) return true
        if (ringFault) return now - (lastAttemptAt ?: Long.MIN_VALUE / 2) >= FAULT_RETRY_MS
        if (quietNow()) return false // the ring is meant to be at mode 0; nothing to keep alive
        if (last == null) return true
        if (armedMode != null && armedMode != TapModes.OFF && now - last >= HOURLY_REARM_MS) return true
        if (screenOnPending && now - last >= SCREEN_ON_REARM_MS) return true
        return false
    }

    private fun backgroundDue(): Boolean {
        val now = clock()
        if (forcedDue(now)) return true
        val a = armedMode
        if (a != null && !ringFault && target().mode != a) return true
        if (shakeRetryPending && !charging && settingsFlow.value.shakeEnabled) return true
        return false
    }

    /** Runs the background reconcile now, or as soon as the idle gate opens. */
    private fun kick() {
        val es = engineScope ?: return
        if (!idle.idleOrLive.value || bgRunning) {
            kickQueued = true
            return
        }
        kickQueued = false
        bgRunning = true
        es.launch {
            try {
                do {
                    kickQueued = false
                    ringLock.withLock { backgroundReconcile() }
                } while (kickQueued && idle.idleOrLive.value)
            } finally {
                bgRunning = false
            }
        }
    }

    private suspend fun backgroundReconcile() {
        if (!canBackground() || !idle.idleOrLive.value) {
            if (!idle.idleOrLive.value) kickQueued = true
            return
        }
        val now = clock()
        val forced = forcedDue(now)
        val reason = when {
            quietEndedPending -> "quiet_end"
            ringFault -> "retry"
            screenOnPending && lastForcedAt?.let { now - it >= SCREEN_ON_REARM_MS } != false -> "screen_on"
            else -> "hourly"
        }
        screenOnPending = false
        quietEndedPending = false
        if (forced) {
            forcedArm(reason)
        } else {
            val a = armedMode
            if (a != null) {
                val d = target()
                if (d.mode != a) switchTo(d) else {
                    hidAbsent = d.hidAbsent
                    refresh()
                }
            }
        }
        if (shakeRetryPending && !charging && settingsFlow.value.shakeEnabled) applyShake(true)
    }

    // ------------------------------------------------------------------ helpers

    private fun hardRequirementsMet(): Boolean =
        resolver.hardRequirements(settingsFlow.value).none { it in phone.unmetRequirements.value }

    private fun readyToArm(): Boolean = settingsFlow.value.enabled && linkUp && ringSupported() && hardRequirementsMet()

    private fun ringSupported(): Boolean = hardwareSupported(ring.hardware)

    private fun persist(change: (GestureSettings) -> GestureSettings) {
        val s = change(settingsFlow.value)
        if (s == settingsFlow.value) return
        settingsFlow.value = s
        settingsStore.save(s)
    }

    private fun record(
        kind: String,
        rawHex: String?,
        gesture: String?,
        actionId: String?,
        result: String,
        latencyMs: Long?,
        pkg: String? = phone.foregroundPkg.value,
    ) {
        val row = GestureEventRow(
            deviceId = null,
            tUtc = wallUtc(),
            kind = kind,
            rawHex = rawHex,
            gesture = gesture,
            foregroundPkg = pkg,
            actionId = actionId,
            transport = TapModes.label(armedMode),
            result = result,
            latencyMs = latencyMs,
        )
        try {
            sink.record(row)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Logging must never break a gesture.
        }
        eventLog.value = (listOf(row) + eventLog.value).take(EVENT_LOG_SIZE)
    }

    private fun refresh() {
        val s = settingsFlow.value
        val unmetNow = phone.unmetRequirements.value
        val relevant = resolver.relevantRequirements(s)
        val unmet = if (s.enabled) relevant.filter { it in unmetNow }.toSet() else emptySet()
        val quiet = quietNow()
        val phase = when {
            !s.enabled -> GesturePhase.OFF
            !hardRequirementsMet() -> GesturePhase.NEEDS_SETUP
            !linkUp -> GesturePhase.WAIT_LINK
            unsupportedRing -> GesturePhase.PAUSED
            verifying || !verifiedThisLink -> GesturePhase.VERIFY
            quiet -> GesturePhase.PAUSED
            armedMode != null && !ringFault -> GesturePhase.ARMED
            else -> GesturePhase.VERIFY
        }
        val faults = mutableSetOf<String>()
        if (s.enabled) {
            if (Requirement.ACCESSIBILITY in unmet) faults += GestureFaults.A11Y_OFF
            if (Requirement.NOTIFICATIONS in unmet) faults += GestureFaults.NO_NOTIFICATION_PERMISSION
            if (Requirement.CAMERA_PERMISSION in unmet) faults += GestureFaults.NO_CAMERA_PERMISSION
            if (Requirement.BOND_HID in unmet) faults += GestureFaults.BOND_LOST
            if (hidAbsent) faults += GestureFaults.HID_ABSENT
            if (charging) faults += GestureFaults.CHARGING
            if (ringFault) faults += GestureFaults.FAULT_RING
            if (shakeRefused) faults += GestureFaults.SHAKE_REFUSED
            if (ringOnlyUnsupported) faults += GestureFaults.RING_ONLY_UNSUPPORTED
            if (unsupportedRing) faults += GestureFaults.UNSUPPORTED_RING
        }
        uiFlow.value = GestureUiState(
            phase = phase,
            armedMode = armedMode,
            lastEventAtMs = lastEventAt,
            eventCount = eventCount,
            lastLatencyMs = lastLatency,
            faults = faults,
            unmet = unmet,
        )
    }
}
