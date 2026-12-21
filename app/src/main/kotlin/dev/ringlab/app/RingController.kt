package dev.ringlab.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.core.content.edit
import dev.ringlab.app.ble.AndroidRingLink
import dev.ringlab.app.ble.HeldLinkCallbacks
import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.ble.RingError
import dev.ringlab.app.data.HomeData
import dev.ringlab.app.data.HomeSummary
import dev.ringlab.app.data.RunPrune
import dev.ringlab.app.data.SqliteStore
import dev.ringlab.app.data.StoredDevice
import dev.ringlab.app.data.Summaries
import dev.ringlab.app.data.UtcTime
import dev.ringlab.app.data.StoreQueue
import dev.ringlab.app.debug.ProbeReads
import dev.ringlab.app.science.ScienceEngine
import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.science.UserProfile
import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.HealthView
import dev.ringlab.app.ui.LiveSteps
import dev.ringlab.app.ui.ReferenceInput
import dev.ringlab.app.ui.StepTap
import dev.ringlab.app.ui.WalkCheck
import dev.ringlab.app.ui.ScienceSummary
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.gesture.GestureKind
import dev.ringlab.app.gesture.GestureSettings
import dev.ringlab.app.gesture.actions.defaultActionRegistry
import dev.ringlab.app.gesture.android.AndroidPhoneState
import dev.ringlab.app.gesture.android.HidPairResult
import dev.ringlab.app.gesture.android.HidPairing
import dev.ringlab.app.gesture.android.SharedPrefsGestureSettingsStore
import dev.ringlab.app.gesture.engine.GestureEngine
import dev.ringlab.app.gesture.engine.GesturePhase
import dev.ringlab.app.live.LiveSession
import dev.ringlab.app.service.AndroidSyncAlarms
import dev.ringlab.app.service.GestureEventSinkImpl
import dev.ringlab.app.service.GestureRingAdapter
import dev.ringlab.app.service.IdleGateAdapter
import dev.ringlab.app.service.LastSyncs
import dev.ringlab.app.service.ReconnectLoop
import dev.ringlab.app.service.ReleaseTexts
import dev.ringlab.app.service.ReleasedRings
import dev.ringlab.app.service.RingRelease
import dev.ringlab.app.service.SharedPrefsReleaseFlags
import dev.ringlab.app.service.ChoiceTexts
import dev.ringlab.app.service.RingChoice
import dev.ringlab.app.service.RingChoices
import dev.ringlab.app.service.SharedPrefsRingChoices
import dev.ringlab.app.service.endRingConnection
import dev.ringlab.app.service.RingNotifications
import dev.ringlab.app.service.RingService
import dev.ringlab.app.service.ServicePolicy
import dev.ringlab.app.service.closeIfBluetoothStackDead
import dev.ringlab.app.service.SyncBackoff
import dev.ringlab.app.service.SyncScheduler
import dev.ringlab.app.settings.AppSettings
import dev.ringlab.app.sync.DesiredRingSettings
import dev.ringlab.app.sync.FetchKind
import dev.ringlab.app.sync.PushHandler
import dev.ringlab.app.sync.SYNC_REMINDER_TEXT
import dev.ringlab.app.sync.SportSession
import dev.ringlab.app.sync.SyncMode
import dev.ringlab.app.sync.dataAtRisk
import dev.ringlab.app.sync.daysSinceLastSync
import dev.ringlab.app.sync.reminderAt
import dev.ringlab.app.sync.resolveMode
import dev.ringlab.app.sync.runFetch
import dev.ringlab.app.sync.stateKind
import dev.ringlab.app.sync.syncAll
import dev.ringlab.app.sync.utcTextToLocal
import dev.ringlab.app.sensors.MeasureSession
import dev.ringlab.app.sensors.RawSession
import dev.ringlab.app.sensors.RingActivities
import dev.ringlab.app.sensors.RingActivity
import dev.ringlab.core.BatteryInfo
import dev.ringlab.core.Capabilities
import dev.ringlab.core.DataQuality
import dev.ringlab.core.DeviceStatus
import dev.ringlab.core.Goals
import dev.ringlab.core.METRICS
import dev.ringlab.core.MeasureKind
import dev.ringlab.core.Protocol
import dev.ringlab.core.Quality
import dev.ringlab.core.QualityFlag
import dev.ringlab.core.RingPush
import dev.ringlab.core.SettingKind
import dev.ringlab.core.SettingState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class FoundRing(val address: String, val name: String?, val rssi: Int, val model: String?, val device: BluetoothDevice)

/** The ring the app connected to last; remembered across app starts. */
data class SavedRing(val address: String, val name: String?) {
    val label: String get() = name ?: address
}

/**
 * Everything behind the screens: scanning, the one connection, live heart
 * rate, the actions, the database. Lives as long as the process (not the
 * Activity), so a screen rotation does not drop the ring. All of it runs on
 * the main thread.
 *
 * ONE THING AT A TIME on the ring: live heart rate, the raw sensor stream, an
 * on-demand measurement and a sync (or another action) never run together.
 * [activities] is the single owner of that: every start goes through it, and
 * it stops what is running (stop packet first) before the next thing starts.
 * The one exception is the labelled experiment "raw stream + heart rate".
 *
 * Status texts belong to the screen that produced them: [ringStatus] (scan,
 * connect, ring actions), [dataStatus] (database), [homeNote] (home screen),
 * [sensorsStatus] (sensors screen).
 * The screens clear theirs when the user navigates away.
 *
 * MissingPermission is suppressed: the UI calls scan/connect only after the
 * runtime permissions were granted, and SecurityException is still caught.
 */
@SuppressLint("MissingPermission")
class RingController private constructor(private val appContext: Context) {
    companion object {
        const val SCAN_MS = 12_000L
        const val LOG_LINES_KEPT = 2000
        const val RAW_ROWS_SHOWN = 500
        const val SUMMARY_DAYS = 7
        const val ENABLE_ALL_HR_INTERVAL = 5 // minutes; the Python tool's default for --enable-all

        // Reconnecting to the remembered ring when the app opens.
        const val DIRECT_CONNECT_MS = 8_000L // connectGatt by address, no scan
        const val RECONNECT_SCAN_MS = 17_000L // then a scan for that address
        const val FIND_HINT_MS = DIRECT_CONNECT_MS + RECONNECT_SCAN_MS // ~25 s: show the practical hint
        const val RECONNECT_ROUNDS = 4 // direct + scan, this many times, then wait for "Try again"

        /** Connect step 7: after linkReady, wait at most this long for the gesture engine to verify / arm. */
        const val GESTURE_ARM_WAIT_MS = 6_000L

        /** The sync / fetch wake lock. */
        const val WAKE_LOCK_TAG = "ringlab:sync"
        const val WAKE_LOCK_MS = 10 * 60_000L

        /** A push re-evaluates the sync plan at most this often (it costs a small database read). */
        const val PUSH_EVALUATE_EVERY_MS = 60_000L

        /** v0.14 one-time prune (RunPrune): starts this long after the store opened (after the first Home refresh). */
        const val PRUNE_START_DELAY_MS = 20_000L

        /** While a sync or a ring action runs, the prune waits this long before it looks again, at most [PRUNE_WAITS] times. */
        const val PRUNE_IDLE_WAIT_MS = 30_000L
        const val PRUNE_WAITS = 240

        const val FIND_HINT =
            "The ring only advertises while no other phone or app (QRing, Gadgetbridge, the PC tool) is " +
                "connected to it. It may also be asleep: touch it to its charger for a moment to wake it."

        private const val PREFS = "ringlab"
        private const val PREF_ADDRESS = "last_ring_address"
        private const val PREF_NAME = "last_ring_name"

        private val SETTING_LABELS = mapOf(
            SettingKind.HR to "Heart rate",
            SettingKind.SPO2 to "SpO2",
            SettingKind.STRESS to "Stress",
            SettingKind.HRV to "HRV",
            SettingKind.TEMPERATURE to "Temperature",
        )

        /**
         * v0.11: true when the stored ring [id] (the one a screen shows, e.g. the Data tab's choice) last
         * reported firmware 1.0. Its own stored string, never the connected ring's DIS string.
         */
        fun storedFirmware10(devices: List<StoredDevice>, id: Long?): Boolean =
            id != null && dev.ringlab.core.FirmwareRules.isV1(devices.firstOrNull { it.id == id }?.firmware)

        /** The raw-sample tabs of the Data screen: the history metrics, the live readings, the on-demand readings. */
        val DATA_METRICS: List<String> = (
            METRICS + LiveSession.LIVE_METRIC + MeasureSession.METRICS.values +
                listOf("active_min", "movement", "skin_temp_est_c")
            ).distinct()

        /** The automatic reconnect only ever opens the remembered ring itself: same address, nothing else. */
        fun isRememberedRing(candidateAddress: String, remembered: SavedRing): Boolean =
            candidateAddress.equals(remembered.address, ignoreCase = true)

        @SuppressLint("StaticFieldLeak") // holds the application context only
        @Volatile
        private var instance: RingController? = null

        fun get(context: Context): RingController =
            instance ?: synchronized(this) {
                instance ?: RingController(context.applicationContext).also { instance = it }
            }
    }

    val store = SqliteStore(appContext)

    /**
     * The science engine. Construction touches no database. Every call on it
     * reads or writes the database, so it is only ever called inside withContext(Dispatchers.IO) below,
     * never from composition or the main thread. It sends nothing to the ring.
     */
    val science: ScienceFacade = ScienceEngine(store, store, store.science) { UtcTime.now() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * v0.9 ANR fix: every store call of the ring conversation (sync, fetch, connect,
     * pushes, workout ticks) runs on this one serial IO queue, in the order the main thread makes
     * them, so the main thread never waits on the store lock that a science pass may hold.
     */
    private val storeQueue = StoreQueue(Dispatchers.IO.limitedParallelism(1), scope) { e ->
        scope.launch { addLog("-- could not store a ring push: ${e.message ?: e.javaClass.simpleName}") }
    }
    private val clock: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT)
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- state the screens read ----

    /** Scan / connect / ring actions. Shown on the Ring screen only. */
    var ringStatus by mutableStateOf("")

    /** Database export. Shown on the Data screen only. */
    var dataStatus by mutableStateOf("")

    /** Sensors screen: why something could not be started, the CSV export. */
    var sensorsStatus by mutableStateOf("")

    /** The "also run heart rate (experimental)" switch of the Sensors screen. */
    var sensorsWithHr by mutableStateOf(false)

    /** Sync progress and result, for the home screen. */
    var homeNote by mutableStateOf("")

    /** Where the automatic reconnect is: "Looking for <ring name>…", "Connecting…". */
    var homeStage by mutableStateOf("")

    /** True once the ring was not found for ~25 s: the home screen shows [FIND_HINT]. */
    var findHint by mutableStateOf(false)

    /** Counts up whenever the home screen should be shown (a ring was just connected by hand). */
    var homeRequests by mutableIntStateOf(0)

    /** Counts the times the app came to the screen; the UI re-checks permissions and Bluetooth then. */
    var appStarts by mutableIntStateOf(0)
        private set

    var lastRing by mutableStateOf(loadLastRing())
        private set

    /** v0.12: the released flags (SharedPreferences, like the remembered ring): read once here, written on change. */
    private val releasedStore: ReleasedRings = ReleasedRings(SharedPrefsReleaseFlags(appContext)) { releasedRings = it }
    private var releasedRings: Set<String> by mutableStateOf(releasedStore.flags)

    /**
     * v0.12 "Release ring": the remembered ring is released. The app then never reaches it by itself (no auto-connect,
     * reconnect loop, service, sync timer, alarm, push fetch, boot start) until the user taps Connect. Survives
     * process death and reboot (the flag is stored). See service/RingRelease.kt.
     */
    val released: Boolean get() = RingRelease.isReleased(releasedRings, lastRing?.address) || rememberedNeverHere

    /**
     * v0.13: this install's "never connect" list (SharedPreferences "ringlab", key never_connect_rings), read once
     * here at start and written on change. A ring on it is never opened by any path; the remembered ring on it counts as
     * released ([released]), so every v0.12 gate keeps it away too.
     */
    private val choices: RingChoices = RingChoices(SharedPrefsRingChoices(appContext)) { never, hold ->
        neverRings = never
        pickHold = hold
    }
    var neverRings: Set<String> by mutableStateOf(choices.never)
        private set

    /** v0.13: the remembered ring's address while it is held after a failed pick (stored), else null. */
    private var pickHold: String? by mutableStateOf(choices.hold)

    /** v0.13: the remembered ring is on this phone's never list. */
    val rememberedNeverHere: Boolean get() = RingChoice.isNever(neverRings, lastRing?.address)

    /**
     * v0.13: a pick failed (or was cancelled) and the user has not acted since: the old remembered ring stays
     * remembered but no automatic path reaches it until Connect or a new pick. Survives a process restart.
     */
    val pickHeld: Boolean get() = RingChoice.isHeld(pickHold, lastRing?.address) && !picking

    /**
     * A pick is under way. Its hold is stored when it starts (so a process killed mid-pick still holds the
     * old ring), but while it runs the screens and the service do not treat the old ring as held.
     */
    private var picking by mutableStateOf(false)

    /** v0.13: is [address] on this phone's never list? (Pick ring greys it.) */
    fun isNeverHere(address: String?): Boolean = RingChoice.isNever(neverRings, address)

    /** True while the keep-connected loop waits for the ring inside Android's background connect. */
    var waitingInBackground by mutableStateOf(false)
        private set

    /**
     * The Release button is shown whenever a ring is known and not released (also while idle, e.g. "Could
     * not find" because the PC tool holds the ring, or in a retry pause of the background loop).
     */
    val releaseOffered: Boolean
        get() = RingRelease.offerRelease(
            released || RingRelease.isReleased(releasedRings, ringAddress),
            ringKnown = lastRing != null || ringAddress != null, connected, connecting,
        )
    var home by mutableStateOf(HomeData())
        private set

    var scanning by mutableStateOf(false)
    val found = mutableStateMapOf<String, FoundRing>()
    var connecting by mutableStateOf(false)
    var connected by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var syncing by mutableStateOf(false)
    var ringName by mutableStateOf<String?>(null)
    var ringAddress by mutableStateOf<String?>(null)
    var ringModel by mutableStateOf<String?>(null)
    var hardware by mutableStateOf<String?>(null)
    var firmware by mutableStateOf<String?>(null)
    var battery by mutableStateOf<BatteryInfo?>(null)
    var capabilities by mutableStateOf<Capabilities?>(null)
    var settingsText by mutableStateOf("")
    var syncText by mutableStateOf("")

    /** "Probe new reads" output (Ring screen, developer section). */
    var probeText by mutableStateOf("")

    /** The test workout of the probe section. */
    var sportText by mutableStateOf("")

    /** Extra home-screen lines: battery millivolts, today's totals, workouts, data at risk. */
    var homeExtra by mutableStateOf<List<String>>(emptyList())
        private set

    /** Why the background service is not running although it is wanted (shown on the Ring and Gestures screens). */
    var serviceNote by mutableStateOf("")

    /** The app's own settings. */
    val settings = AppSettings(appContext)
    var stayConnected by mutableStateOf(settings.stayConnected)
        private set
    var fastLinkForFullSync by mutableStateOf(settings.useFastLinkForFullSync)
        private set
    var desiredSettings by mutableStateOf(settings.desiredFor(lastRing?.address))
        private set
    val log = mutableStateListOf<String>()

    /** The packets "Switch on all measurements" is about to send, waiting for the user's yes. */
    var pendingPlan by mutableStateOf<List<Pair<String, ByteArray>>?>(null)
    var pendingPlanNote by mutableStateOf("")

    // Data screen
    var devices by mutableStateOf<List<StoredDevice>>(emptyList())
    var dataDeviceId by mutableStateOf<Long?>(null)
    var summaryText by mutableStateOf("")
    /** The stored-data coverage lines of the Data tab, shown outside the vendor section. */
    var coverageText by mutableStateOf("")
    var dataMetric by mutableStateOf(METRICS.first())
    var rawRows by mutableStateOf<List<String>>(emptyList())

    private var connection: RingConnection? = null
    private var deviceId: Long? = null
    private var scanJob: Job? = null
    private var connectJob: Job? = null
    private var leftForegroundDuringSync = false

    /**
     * The Activity is visible. Live heart rate only runs while it is. False until
     * MainActivity.onStart: the controller may also be created by RingService or an alarm.
     */
    private var foreground = false

    /** The user wants live heart rate (true until they press Stop). */
    private var liveWanted = true

    /**
     * The user ended the connection on purpose (Disconnect, Cancel, Pick another
     * ring): the app does not reconnect by itself until they connect again.
     */
    private var userDisconnected = false

    /** v0.12: may the app reach the remembered ring by itself? Not after Cancel (in memory) nor while it is released (stored). */
    private fun mayReachByItself(): Boolean = RingChoice.mayReachByItself(released, userDisconnected, pickHeld)

    /** v0.12: store a changed set of released rings (apply(), off the main thread's disk path, like rememberRing). */
    private fun setReleased(next: Set<String>) {
        releasedStore.update(next)
    }

    /** RingService runs: keep the link (autoConnect reconnects, sync timers). */
    private var persistent = false
    private var lastPushEvaluate = 0L
    private val fetchJobs = HashMap<FetchKind, Job>()
    private var sport: SportSession? = null

    /** (fix) A workout may still run on the ring (link lost during it, or START/query unanswered). */
    private var workoutMayRun = false
    private var lastSportType = 7
    private var homeJob: Job? = null
    private var homeStale = false

    /** "0.4": shown on screen so two builds can be told apart. */
    @Suppress("DEPRECATION") // getPackageInfo(String, Int): the replacement needs API 33
    val appVersion: String = try {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    /** Live heart rate. Its [LiveSession.state] is what the home screen shows. */
    val live = LiveSession(
        scope = scope,
        localNow = ::nowLocal,
        save = { samples ->
            val id = deviceId
            if (id != null) {
                // Off the main thread: one transaction per batch.
                withContext(Dispatchers.IO) { store.addSamples(id, null, samples, ZoneId.systemDefault()) }
                refreshHome()
            }
        },
        markFrozen = { starts ->
            // After saving, values in a run of >= 30 identical ones.
            val id = deviceId
            if (id != null) {
                withContext(Dispatchers.IO) {
                    store.markQuality(
                        id, LiveSession.LIVE_METRIC, starts, ZoneId.systemDefault(),
                        QualityFlag(Quality.MAY_BE_ESTIMATED, DataQuality.REASON_FROZEN),
                    )
                }
            }
        },
    ).also {
        it.allowStart = { foreground && liveWanted && connected && !released }
        it.onEvent = { text -> addLog("-- $text") }
    }

    /** The raw sensor stream of the Sensors screen. Rows are stored in batches, off the main thread. */
    val raw = RawSession(
        scope = scope,
        utcNow = { UtcTime.now() },
        save = { rows ->
            val id = deviceId
            if (id != null) withContext(Dispatchers.IO) { store.addRawSamples(id, rows) }
        },
    ).also { it.onEvent = { text -> addLog("-- $text") } }

    /** The on-demand readings of the Sensors screen. A final value is stored as a 1-second sample. */
    val measure = MeasureSession(
        scope = scope,
        localNow = ::nowLocal,
        save = { samples ->
            val id = deviceId
            if (id != null) {
                withContext(Dispatchers.IO) { store.addSamples(id, null, samples, ZoneId.systemDefault()) }
                refreshHome()
            }
        },
    ).also { it.onEvent = { text -> addLog("-- $text") } }

    /** THE owner of "what is the ring doing now": live heart rate, raw stream, measurement, sync / action. */
    val activities = RingActivities(scope, live, raw, measure).also { it.onRingNotFree = ::onRingNotFree }

    // ---- link state for the service and the gesture engine
    private val linkFlow = MutableStateFlow(false)

    /** True while a ring link is up (after the handshake); the service notification follows it. */
    val linkUp: StateFlow<Boolean> = linkFlow.asStateFlow()

    // ---- gestures. Process-wide, so the Gestures screen works with the service off.
    val gestureRing = GestureRingAdapter({ connection }, activities, log = { addLog("-- $it") })
    val phoneState = AndroidPhoneState(
        appContext, scope, RingService.running,
        ringAddress = { lastRing?.address },
        ringName = { ringName ?: lastRing?.name },
    )
    val gestureRegistry = defaultActionRegistry(appContext)
    val gestureStore = SharedPrefsGestureSettingsStore(appContext)
    private val gestureSink = GestureEventSinkImpl(
        store, { deviceId }, { UtcTime.now() },
        io = { block -> scope.launch(Dispatchers.IO) { block() } },
        onError = { text -> scope.launch { addLog("-- $text") } },
    )
    val gestures = GestureEngine(
        scope, gestureRing, gestureRegistry, gestureStore, phoneState, gestureSink,
        IdleGateAdapter(scope, activities.activity),
        clock = { SystemClock.elapsedRealtime() },
        wallUtc = { UtcTime.now() },
    )
    val gestureSettings: StateFlow<GestureSettings> get() = gestures.settings

    // ---- pushes and the sync timers
    private val pushHandler = PushHandler(
        store, store, { deviceId }, { ZoneId.systemDefault() }, ::nowLocal, scope, requestFetch = ::requestFetch,
        queue = storeQueue,
    )
    private val scheduler = SyncScheduler(
        scope, ::nowLocal, ::readLastSyncs,
        keepConnected = { persistent },
        canSyncNow = { connected && !busy && !connecting && !released && IdleGateAdapter.idleOrLive(activities.current()) },
        runSync = { mode, why -> startSync(mode, "scheduled: $why") },
        alarms = AndroidSyncAlarms(appContext),
        // v0.12: released = no sync timer, no alarm, no reminder, no foreground sync.
        released = { released },
        // v0.14: the pause after a failed sync runs on the monotonic clock (SyncBackoff, the storm fix).
        elapsedMs = { SystemClock.elapsedRealtime() },
    )
    private val reconnectLoop = ReconnectLoop(
        scope,
        attempt = ::persistentAttempt,
        awaitGone = { linkFlow.first { !it } },
        log = { addLog("-- $it") },
    )

    /** Temperature (69 0b) is offered only for a ring whose hardware string identifies an R09. */
    val temperatureAvailable: Boolean get() = connected && MeasureSession.temperatureAllowed(hardware)

    /**
     * Firmware 1.0 (v0.11): the ring the screens show runs a custom firmware 1.0 build (the connected ring's DIS string,
     * else the stored string of the remembered ring). Picks the 1.0 wording of the fixed notes; never changes data.
     */
    val firmware10: Boolean
        get() = dev.ringlab.core.FirmwareRules.isV1(
            firmware ?: (deviceId ?: dataDeviceId)?.let { id -> devices.firstOrNull { it.id == id }?.firmware },
        )

    /** The ring the Data tab shows ([dataDeviceId]) runs firmware 1.0: its vendor card's wording (not the connected ring's). */
    val dataFirmware10: Boolean get() = storedFirmware10(devices, dataDeviceId)

    init {
        RingNotifications.ensureChannels(appContext)
        pushHandler.spo2Fetch = desiredSettings?.spo2 == true
        scope.launch {
            // The first open runs the migrations; never on the main thread.
            var opened = false
            try {
                store.open()
                opened = true
            } catch (e: Exception) {
                addLog("-- could not open the database: ${e.message}")
            }
            // v0.14: the one-time prune of the empty failed sync runs, off the main thread, never during a sync.
            if (opened) scope.launch { oneTimePrune() }
            refreshHome()
            recomputeScience(stale = true)
        }
        gestures.onModeLost = { addLog("-- the ring lost its tap mode (it probably restarted)") }
        gestures.start()
        scope.launch {
            gestures.settings.map { it.enabled }.distinctUntilChanged().collect { updateService() }
        }
        scope.launch {
            phoneState.screenOnEvents.collect {
                if (persistent) {
                    scheduler.evaluate("screen on")
                    // A retry pause that stalled in deep sleep must not block the reconnect.
                    if (!connected && !connecting && mayReachByItself()) reconnectLoop.retryNowIfWaiting()
                }
            }
        }
    }

    /**
     * v0.14: the one-time prune of the empty failed sync runs left by earlier sync storms, then VACUUM
     * (RunPrune). Every store call goes through the serial store queue (never on the main thread),
     * one batch per call; it waits while a sync, a ring action or a connect is under way. Done once (app_meta key
     * RunPrune.META_KEY); if anything fails, the failed batch is rolled back and the rest runs at the next start.
     */
    private suspend fun oneTimePrune() {
        delay(PRUNE_START_DELAY_MS)
        try {
            val sql = storeQueue.call { store.ringSql() }
            val file = storeQueue.call { store.databaseFile() }
            fun bytes() = file.length() + File(file.path + "-wal").length() + File(file.path + "-journal").length()
            var waits = 0
            val outcome = RunPrune.runOnce(
                store = sql,
                queue = storeQueue,
                nowUtc = { UtcTime.now() },
                mayRun = { !syncing && !busy && !connecting },
                waitForIdle = {
                    delay(PRUNE_IDLE_WAIT_MS)
                    ++waits <= PRUNE_WAITS
                },
                diskFreeBytes = { file.parentFile?.usableSpace ?: 0L },
                fileBytes = ::bytes,
                log = { addLog("-- $it") },
            )
            if (outcome.state != "already_done") addLog("-- one-time prune: ${outcome.state}, ${outcome.runs} runs removed")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("-- one-time prune failed (tried again at the next start): ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------ Bluetooth

    private fun adapter(): BluetoothAdapter? =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun bluetoothOn(): Boolean = adapter()?.isEnabled == true

    private fun addLog(text: String) {
        log.add("${LocalDateTime.now().format(clock)} $text")
        if (log.size > LOG_LINES_KEPT) log.removeRange(0, log.size - LOG_LINES_KEPT)
    }

    private fun loadLastRing(): SavedRing? =
        prefs.getString(PREF_ADDRESS, null)?.let { SavedRing(it, prefs.getString(PREF_NAME, null)) }

    private fun rememberRing(address: String, name: String?) {
        prefs.edit {
            putString(PREF_ADDRESS, address)
            putString(PREF_NAME, name)
        }
        // The old ring may have been held (its service stopped): the stored hold, also during a pick.
        val wasReleased = released || RingChoice.isHeld(pickHold, lastRing?.address)
        lastRing = SavedRing(address, name)
        // v0.13: a successful connect is the user's own choice: no ring is held any more.
        choices.setHold(null)
        // v0.12: the other rings are no longer the remembered one: their released flags go (they never block this ring).
        setReleased(RingRelease.remembered(releasedRings, address))
        // The old remembered ring was released (the service was stopped for it); the new one is not, so
        // the keep-connected service comes back now if it is wanted, not only on the next app open.
        if (wasReleased && !released) updateService()
    }

    // ----------------------------------------------------------------- scan

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val ring = foundRing(result)
            found[ring.address] = ring
        }

        override fun onScanFailed(errorCode: Int) {
            // Stops the timer too; otherwise it replaces this message with "No ring found" 12 s later.
            stopScan()
            ringStatus = "Scan failed (Android error $errorCode). Wait half a minute and try again."
        }
    }

    private fun foundRing(result: ScanResult): FoundRing {
        val name = result.scanRecord?.deviceName ?: try {
            result.device.name
        } catch (e: SecurityException) {
            null
        }
        return FoundRing(result.device.address, name, result.rssi, dev.ringlab.app.ble.RingNames.modelFromName(name), result.device)
    }

    /** Scan for [SCAN_MS]. No service filter: the rings do not advertise their service. */
    fun startScan() {
        if (scanning || connecting) return
        if (!bluetoothOn()) {
            ringStatus = "Bluetooth is off. Turn Bluetooth on and try again."
            return
        }
        val scanner = adapter()?.bluetoothLeScanner
        if (scanner == null) {
            ringStatus = "This phone has no Bluetooth LE scanner."
            return
        }
        found.clear()
        try {
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner.startScan(null, settings, scanCallback)
        } catch (e: SecurityException) {
            ringStatus = "Android did not allow scanning (permission missing)."
            return
        }
        scanning = true
        ringStatus = "Scanning ..."
        scanJob = scope.launch {
            delay(SCAN_MS)
            stopScan()
            ringStatus = if (found.values.any { it.model != null }) {
                "Scan finished."
            } else {
                "No ring found. It only advertises when awake (put it on the charger) and when no other phone holds it."
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        if (!scanning) return
        scanning = false
        try {
            adapter()?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            addLog("stopScan failed: ${e.message}")
        }
    }

    /**
     * Scan until [ring] is seen or [timeoutMs] passes. Returns it, or null. The
     * scan is stopped on every way out.
     *
     * Matched by ADDRESS ONLY. Not by name: an R09 advertises the generic name
     * "COLMI Ring 2", so a name match would connect to (and set the clock of)
     * somebody else's ring. A ring the user never picked is never opened by itself.
     */
    private suspend fun scanFor(ring: SavedRing, timeoutMs: Long): FoundRing? {
        val scanner = adapter()?.bluetoothLeScanner ?: return null
        val seen = CompletableDeferred<FoundRing?>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val candidate = foundRing(result)
                if (isRememberedRing(candidate.address, ring)) seen.complete(candidate)
            }

            override fun onScanFailed(errorCode: Int) {
                addLog("-- scan for ${ring.label} failed (Android error $errorCode)")
                seen.complete(null)
            }
        }
        try {
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner.startScan(null, settings, callback)
        } catch (e: SecurityException) {
            addLog("-- Android did not allow scanning (permission missing)")
            return null
        }
        try {
            return withTimeoutOrNull(timeoutMs) { seen.await() }
        } finally {
            try {
                scanner.stopScan(callback)
            } catch (e: Exception) {
                addLog("stopScan failed: ${e.message}")
            }
        }
    }

    // -------------------------------------------------------------- connect

    /** Forget what the screens show about the previous connection. */
    private fun resetRingState(name: String?, address: String, model: String?) {
        log.clear()
        settingsText = ""
        syncText = ""
        homeNote = ""
        sensorsStatus = ""
        battery = null
        capabilities = null
        ringName = name
        ringAddress = address
        ringModel = model
        loadDesiredFor(address)
        hardware = null
        firmware = null
    }

    /** Desired settings are per ring: load this ring's (none = nothing is written to it). */
    private fun loadDesiredFor(address: String?) {
        desiredSettings = settings.desiredFor(address)
        pushHandler.spo2Fetch = desiredSettings?.spo2 == true
    }

    /**
     * Open [device], introduce ourselves, read clock reply and battery, start
     * live heart rate. True when connected. On failure the link is closed and
     * the reason is returned through [failure]; nothing is thrown except
     * cancellation.
     */
    private suspend fun openRing(
        device: BluetoothDevice,
        name: String?,
        connectTimeoutMs: Long,
        autoConnect: Boolean = false,
        failure: (String) -> Unit,
    ): Boolean {
        // v0.12, the last gate: a released ring is never opened. Connect and Pick ring clear its flag first.
        if (!RingRelease.mayOpen(RingRelease.isReleased(releasedRings, device.address))) {
            failure(ReleaseTexts.STATUS)
            return false
        }
        // v0.13: nor a ring on this phone's never list, nor the remembered ring while it is held after a failed
        // pick. Connect and Pick ring clear the hold first; only "Allow again" takes a ring off the never list.
        RingChoice.refusal(neverRings, pickHold, device.address, name ?: device.address)?.let {
            failure(it)
            return false
        }
        var conn: RingConnection? = null
        try {
            val link = AndroidRingLink.open(
                appContext, device, name, connectTimeoutMs,
                onConnected = {
                    connecting = true // persistent mode: the background wait is over, the setup starts
                    homeStage = "Connecting…"
                    ringStatus = "Connecting ..."
                },
                autoConnect = autoConnect,
            ) { addLog("-- $it") }
            val c = RingConnection(link)
            conn = c
            // Notifications are on already. While the main thread is free during the store call
            // below, the link's callbacks are held here, then handed to c in arrival order right
            // before the connection starts (v0.9: without this they found no listener and were lost).
            val held = HeldLinkCallbacks()
            link.listener = held
            // On IO, so connecting never waits on the store lock on the main thread (v0.9 ANR fix).
            val address = c.address
            val name0 = c.name
            val model0 = c.model
            val hardware0 = c.hardware
            val firmware0 = c.firmware
            val id = storeQueue.call { store.upsertDevice(address, name0, model0, hardware0, firmware0) }
            deviceId = id
            c.onEvent = { addLog("-- $it") }
            c.onRaw = { direction, char, data -> store.addRaw(id, null, direction, char, data) }
            c.onTraffic = ::onTraffic
            c.onGone = ::onGone
            c.onPush = ::onPush
            ringName = c.name
            hardware = c.hardware
            firmware = c.firmware
            ringModel = c.model
            held.handOver(link, c)
            // Connect steps 1-4: MTU, notifications, settle 2 s, 04 02.
            c.start()
            // Before the clock and live heart rate: a1 05 once, so a ring left in raw
            // mode by an older app version or a crash releases its sensor. Never throws.
            c.rawCleanup()
            // rawCleanup catches every exception, a cancellation too (Cancel or Release ring while a1 05
            // was in flight). Stop here, before the clock (01) and the rest go out, and never go on for a released ring.
            currentCoroutineContext().ensureActive()
            if (RingRelease.isReleased(releasedRings, address)) throw CancellationException(ReleaseTexts.STATUS)
            if (RingChoice.isNever(neverRings, address)) throw CancellationException(ChoiceTexts.notUsed(name ?: address))
            connection = c
            // busy: the buttons stay off until the two requests below are done. Otherwise
            // a Sync pressed now would wait behind them and then write the clock time it
            // read when it was pressed, up to 10 s old.
            busy = true
            connected = true
            linkFlow.value = true
            rememberRing(c.address, c.name)
            gestureSink.deviceKnown(id)
            ringStatus = "Connected. Reading clock reply and battery ..."
            // Step 5: 01 set time; the ring's 2f before the reply opens or closes the big-data gate.
            // Like the Python tool's `info`: setting the clock is how the capabilities are read.
            capabilities = c.setTimeAndCheckBulk(nowLocal())
            // Step 7: gestures arm before anything else, so taps work during a sync.
            gestureRing.setLinkReady(true)
            withTimeoutOrNull(GESTURE_ARM_WAIT_MS) {
                gestures.state.first { it.phase != GesturePhase.WAIT_LINK && it.phase != GesturePhase.VERIFY }
            }
            // Step 8: the ring's state into device_status (03, a0).
            recordConnectStatus(c, id)
            if (workoutMayRun) reattachWorkout(c, id)
            ringStatus = "Connected."
            homeStage = ""
            findHint = false
            refreshHome()
            startLive()
            afterConnect()
            return true
        } catch (e: CancellationException) {
            withContext(NonCancellable) { conn?.close() }
            // After Release ring the words say so (release() set them before this cancel landed).
            ringStatus = if (RingRelease.isReleased(releasedRings, device.address)) ReleaseTexts.status(workoutMayRun) else "Connecting was cancelled."
            if (RingChoice.isNever(neverRings, device.address)) ringStatus = ChoiceTexts.notUsed(name ?: device.address) // v0.13
            throw e
        } catch (e: RingError) {
            // AndroidRingLink.open and RingConnection.start have closed the link already, but a
            // refused or failed write in setTime / battery has not: close it here (twice is safe),
            // so no open link is left behind without an owner.
            addLog("-- ${e.message}")
            withContext(NonCancellable) { conn?.close() }
            failure(e.message ?: "Could not connect.")
        } catch (e: Exception) {
            val text = "Could not connect: ${e.message ?: e.javaClass.simpleName}"
            addLog("-- $text")
            withContext(NonCancellable) { conn?.close() }
            failure(text)
        }
        return false
    }

    /** Connect step 8: 03 (battery) and a0 (millivolts) into device_status. */
    private suspend fun recordConnectStatus(c: RingConnection, id: Long) {
        val t = UtcTime.now()
        c.battery()?.let { b ->
            battery = b
            storeSafely("battery status") {
                store.addDeviceStatus(id, null, t, "03", DeviceStatus(b.percent, b.charging, null, null, null, null, null, null, ""))
            }
        }
        // a0 is known only from the RT09CR2 firmware analysis: other rings are not asked.
        if (Protocol.isVerifiedFirmwareFamily(c.hardware)) {
            c.hwStatus()?.let { s -> storeSafely("hardware status") { store.addDeviceStatus(id, null, t, "a0", s) } }
        }
    }

    private suspend fun storeSafely(what: String, block: () -> Unit) {
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("-- could not store the $what: ${e.message}")
        }
    }

    /** After a successful connect: the persistent sync plan, or the foreground sync. */
    private fun afterConnect() {
        scope.launch {
            if (persistent) {
                scheduler.evaluate("connect")
            } else {
                foregroundSync()
            }
        }
    }

    /** Not-connected mode: REGULAR / FULL when the app comes to the screen and the last sync is over 30 min old. */
    private suspend fun foregroundSync() {
        if (!foreground || !connected || released) return
        val d = try {
            scheduler.foregroundDecision()
        } catch (e: Exception) {
            null
        } ?: return
        val mode = d.mode ?: return
        // Inside the 23:58-00:02 guard the decision moves the start to 00:03.
        val at = d.atLocal
        if (at != null) {
            val waitMs = java.time.Duration.between(LocalDateTime.now(), java.time.LocalDateTime.parse(at.toString())).toMillis()
            if (waitMs > 0) {
                addLog("-- sync waits until $at (${d.reason})")
                delay(waitMs)
                if (!foreground || !connected) return
            }
        }
        if (connected && !busy && !connecting) startSync(mode, "app opened: ${d.reason}")
    }

    /**
     * Connect to a ring picked on the scan screen.
     *
     * v0.13: if the picked ring does not connect (failed or cancelled), the app says so ("Could not connect to
     * <name>" and the reason) and stays disconnected: the old remembered ring stays remembered but is held, so no
     * automatic path (app open, reconnect loop, service, Bluetooth on, screen on) reaches it until the user taps Connect
     * or picks again. A ring on this phone's never list is not connected.
     */
    fun connect(ring: FoundRing) {
        if (connecting || connected) return
        val label = ring.name ?: ring.address
        if (RingChoice.isNever(neverRings, ring.address)) {
            ringStatus = ChoiceTexts.notUsed(label)
            return
        }
        stopScan()
        reconnectLoop.stop() // the background wait for the old ring ends; it restarts for this one
        connecting = true
        userDisconnected = false
        // v0.13: picking is the user acting: a hold from an earlier failed pick ends (it is set again if this fails).
        // But the old remembered ring is held from the start, in the file: if the process dies during the
        // pick (the finally below never runs), the next start must not connect the old ring by itself.
        picking = true
        choices.setHold(RingChoice.holdDuringPick(ring.address, lastRing?.address))
        // v0.12: picking a ring is the user's Connect for it: its released flag goes (another ring's flag stays
        // until this one is remembered).
        val wasReleased = RingRelease.isReleased(releasedRings, ring.address)
        setReleased(RingRelease.clearedByUser(releasedRings, ring.address))
        liveWanted = true
        resetRingState(ring.name, ring.address, ring.model)
        ringStatus = "Connecting to $label ..."
        homeStage = "Connecting…"
        connectJob = scope.launch {
            var ok = false
            var failure = ""
            var cancelled = false
            try {
                // The name from this scan (FoundRing.name: the scan record's name, else Android's device name).
                ok = openRing(ring.device, ring.name, AndroidRingLink.CONNECT_TIMEOUT_MS) { failure = it }
                if (ok) homeRequests++ // "open the app and see my heart rate": the home screen is where it shows
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } finally {
                connecting = false
                busy = false
                if (!ok) {
                    // v0.13: no silent fallback. The remembered ring (if any) is held until the user acts.
                    choices.setHold(RingChoice.holdAfterPick(ok, lastRing?.address))
                    val releasedNow = RingRelease.isReleased(releasedRings, ring.address)
                    val words = if (cancelled || releasedNow) "" else ChoiceTexts.couldNotConnect(label, ring.address, failure)
                    if (words.isNotEmpty()) ringStatus = words
                    homeStage = if (releasedNow) ReleaseTexts.STATUS else words
                    showRemembered()
                }
                picking = false
                if (persistent && mayReachByItself()) reconnectLoop.start() // the newly picked ring is the one kept
                // Held now: the keep-connected service stops (it would only say "waiting for it").
                if (!ok) updateService()
            }
        }
        if (wasReleased) updateService() // the keep-connected service comes back if it is wanted
    }

    /**
     * v0.13: after a pick that did not connect, the screens show the remembered ring again (its name, address and
     * desired settings), not the ring that failed. Nothing is connected or sent.
     */
    private fun showRemembered() {
        val r = lastRing
        ringName = r?.name
        ringAddress = r?.address
        ringModel = dev.ringlab.app.ble.RingNames.modelFromName(r?.name)
        loadDesiredFor(r?.address)
        // A pick that failed after the link was up left the failed ring's row, hardware and firmware here.
        // Forget them, as at app start: refreshHome and the sync plan then find the remembered ring's row by address.
        deviceId = null
        hardware = null
        firmware = null
        battery = null
        capabilities = null
        refreshHome()
    }

    /** v0.13: Android's cached name of [device] (null without the permission). */
    private fun deviceName(device: BluetoothDevice): String? = try {
        device.name
    } catch (e: SecurityException) {
        null
    }

    /**
     * Called by the UI every time the app comes to the screen with permissions
     * granted and Bluetooth on: connect to the remembered ring. Every time, not
     * once per process: Android keeps the process for hours, and the link may
     * have been lost meanwhile. Does nothing while connected or connecting, or
     * after the user disconnected on purpose.
     */
    fun autoConnect() {
        // v0.12: also not while the remembered ring is released (stored; survives a process restart).
        if (!mayReachByItself() || connected || connecting) return
        reconnect(byUser = false)
    }

    /**
     * Connect to the remembered ring: first directly by its address (works
     * without a scan while the ring is advertising), then by scanning for its
     * address. Repeats a few times; after [FIND_HINT_MS] without
     * success the home screen shows [FIND_HINT].
     */
    fun reconnect(byUser: Boolean = true) {
        val ring = lastRing ?: return
        if (connecting || connected) return
        // v0.13: a remembered ring on this phone's never list is not connected, not even by Connect.
        if (RingChoice.isNever(neverRings, ring.address)) {
            if (byUser) {
                ringStatus = ChoiceTexts.notUsed(ring.label)
                homeStage = ChoiceTexts.notUsed(ring.label)
            }
            return
        }
        var wasReleased = false
        if (byUser) {
            userDisconnected = false // "Try again"
            // Held means the service was stopped too: Connect brings it back, as after Release ring.
            wasReleased = released || pickHeld
            choices.setHold(null) // v0.13: Connect is the user acting: the hold after a failed pick ends
            // v0.12: Connect is the one way back from "Release ring": the flag goes, then it connects as before.
            setReleased(RingRelease.clearedByUser(releasedRings, ring.address))
        } else if (!mayReachByItself()) {
            return
        }
        if (wasReleased) updateService() // the keep-connected service comes back if it is wanted
        if (!bluetoothOn()) {
            homeStage = "Bluetooth is off."
            return
        }
        stopScan()
        reconnectLoop.stop() // a manual round replaces the background wait; it comes back afterwards
        connecting = true
        findHint = false
        liveWanted = true
        resetRingState(ring.name, ring.address, dev.ringlab.app.ble.RingNames.modelFromName(ring.name))
        homeStage = "Looking for ${ring.label}…"
        connectJob = scope.launch {
            val hint = launch {
                delay(FIND_HINT_MS)
                findHint = true
            }
            var lastFailure = ""
            var ok = false
            var cancelled = false
            try {
                for (round in 1..RECONNECT_ROUNDS) {
                    homeStage = "Looking for ${ring.label}…"
                    val direct = try {
                        adapter()?.getRemoteDevice(ring.address)
                    } catch (e: IllegalArgumentException) {
                        null
                    }
                    if (direct != null) {
                        addLog("-- round $round: connecting to ${ring.address} directly")
                        // v0.13: Android's current name of the ring, else the saved one.
                        ok = openRing(direct, RingChoice.freshName(null, deviceName(direct), ring.name), DIRECT_CONNECT_MS) { lastFailure = it }
                        if (ok) break
                    }
                    homeStage = "Looking for ${ring.label}…"
                    addLog("-- round $round: scanning for ${ring.label}")
                    val seen = scanFor(ring, RECONNECT_SCAN_MS)
                    if (seen != null && isRememberedRing(seen.address, ring)) {
                        homeStage = "Connecting…"
                        // v0.13: the name this scan saw (FoundRing.name: scan record, else Android's), else the saved one.
                        ok = openRing(seen.device, RingChoice.freshName(seen.name, null, ring.name), AndroidRingLink.CONNECT_TIMEOUT_MS) { lastFailure = it }
                        if (ok) break
                    }
                    if (!bluetoothOn()) {
                        lastFailure = "Bluetooth is off."
                        break
                    }
                }
            } catch (e: CancellationException) {
                cancelled = true // the user went to pick another ring: say nothing
                throw e
            } finally {
                hint.cancel()
                connecting = false
                busy = false
                if (cancelled) homeStage = if (released) ReleaseTexts.STATUS else ""
                if (!ok && !cancelled) {
                    findHint = true
                    homeStage = "Could not find ${ring.label}." + if (lastFailure.isNotEmpty()) " ($lastFailure)" else ""
                }
                if (persistent && mayReachByItself()) reconnectLoop.start()
            }
        }
    }

    // ------------------------------------------------------- persistent mode

    /** The connected-devices list first (the ring may be connected at OS level already), else by address. */
    private fun ringDevice(address: String): BluetoothDevice? {
        try {
            val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            manager?.getConnectedDevices(BluetoothProfile.GATT)
                ?.firstOrNull { it.address.equals(address, ignoreCase = true) }
                ?.let { return it }
        } catch (_: Exception) {
            // no permission or no adapter: fall through
        }
        return try {
            adapter()?.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * One persistent-mode attempt: connectGatt(autoConnect = true) to
     * the remembered ring, by address, no scan. With the ring away it simply waits inside
     * Android's background connect. True once connected.
     */
    private suspend fun persistentAttempt(): Boolean {
        if (connected) return true
        if (connecting || !mayReachByItself()) return false
        val ring = lastRing ?: return false
        if (!bluetoothOn()) return false
        val device = ringDevice(ring.address) ?: return false
        liveWanted = true
        homeStage = "Waiting for ${ring.label} in the background…"
        var ok = false
        try {
            waitingInBackground = true
            // v0.13: Android's current name of the ring, else the saved one.
            ok = openRing(device, RingChoice.freshName(null, deviceName(device), ring.name), AndroidRingLink.CONNECT_TIMEOUT_MS, autoConnect = true) { addLog("-- $it") }
        } finally {
            waitingInBackground = false
            connecting = false
            busy = false
        }
        return ok
    }

    /**
     * (fix) Bluetooth off/on while persistent: Android drops a pending autoConnect connect
     * without a callback when Bluetooth goes off, and nothing would re-issue it. So the loop
     * stops on OFF (which closes the pending GATT) and starts over on ON with the backoff reset.
     */
    private val btStateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: android.content.Intent?) {
            if (intent?.action != android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1)) {
                android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF, android.bluetooth.BluetoothAdapter.STATE_OFF -> {
                    if (!persistent) return
                    addLog("-- Bluetooth off: background reconnect paused")
                    reconnectLoop.stop()
                    if (!connected) homeStage = "Bluetooth is off"
                }
                android.bluetooth.BluetoothAdapter.STATE_ON -> {
                    if (!persistent || lastRing == null || !mayReachByItself()) return
                    addLog("-- Bluetooth on: reconnecting in the background")
                    reconnectLoop.restart()
                }
            }
        }
    }
    private var btReceiverRegistered = false

    private fun registerBtStateReceiver() {
        if (btReceiverRegistered) return
        try {
            // A system broadcast sent by the Bluetooth process: it must be EXPORTED to arrive.
            androidx.core.content.ContextCompat.registerReceiver(
                appContext, btStateReceiver,
                android.content.IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED),
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
            )
            btReceiverRegistered = true
        } catch (e: Exception) {
            addLog("-- could not watch the Bluetooth state: ${e.message}")
        }
    }

    private fun unregisterBtStateReceiver() {
        if (!btReceiverRegistered) return
        btReceiverRegistered = false
        try {
            appContext.unregisterReceiver(btStateReceiver)
        } catch (_: Exception) {
        }
    }

    /** RingService started: keep the ring connected and run the sync timers. */
    fun onServiceStarted() {
        persistent = true
        registerBtStateReceiver()
        serviceNote = ""
        if (lastRing != null && mayReachByItself()) reconnectLoop.start()
        scope.launch { scheduler.evaluate("service start") }
        // v0.12: a sticky restart of the service while the ring is released: it is not wanted, so it stops again.
        // Also while it is held after a failed pick.
        if (released || pickHeld) updateService()
    }

    /** RingService stopped: back to "connected only while the app is open". */
    fun onServiceStopped() {
        persistent = false
        unregisterBtStateReceiver()
        reconnectLoop.stop()
        scope.launch {
            scheduler.evaluate("service stop") // cancels the sync alarm, sets the reminder
            if (!foreground) {
                // Let a pending gesture disable (mode 0, shake off) reach the ring first.
                kotlinx.coroutines.withTimeoutOrNull(10_000L) { gestures.awaitDisarmed() }
                activities.stopAll("Background connection ended.")
                val c = connection
                if (c != null && !busy) c.close()
            }
        }
    }

    /**
     * Start or stop RingService to match keepConnected = gestures.enabled || stayConnected.
     * Starting happens only while the app is on screen (a background start is not allowed);
     * stopping works from anywhere (e.g. [Pause gestures] in the notification).
     */
    fun updateService() {
        val gesturesOn = gestures.settings.value.enabled
        // v0.12: not while the remembered ring is released: the service would only wait for it. v0.13:
        // nor while it is held after a failed pick (its loop never starts; the notification would say "waiting for it").
        val want = RingChoice.serviceWanted(gesturesOn, stayConnected, released, pickHeld)
        if (!want) {
            // Wanted but off: say why it does not run (Gestures and Settings show this note). v0.13: the
            // never list says so, not "released"; a held ring says "Tap Connect or pick a ring".
            serviceNote = RingChoice.serviceNote(
                RingRelease.serviceWanted(gesturesOn, stayConnected, released = false), released, rememberedNeverHere, pickHeld,
            )
            if (RingService.running.value) RingService.stop(appContext)
            return
        }
        if (RingService.running.value || !foreground) return
        serviceNote = when (RingService.start(appContext, gesturesOn, stayConnected)) {
            ServicePolicy.Start.MISSING_BLUETOOTH_PERMISSION ->
                "Background connection is off: grant the \"Nearby devices\" permission first."
            else -> ""
        }
    }

    fun setStayConnectedOption(value: Boolean) {
        settings.stayConnected = value
        stayConnected = value
        updateService()
    }

    fun setFastLinkOption(value: Boolean) {
        settings.useFastLinkForFullSync = value
        fastLinkForFullSync = value
    }

    /** The service notification's [Pause gestures]. */
    fun pauseGestures() {
        gestures.update(gestures.settings.value.copy(enabled = false))
    }

    /** The service notification's [Re-arm]. */
    fun rearmGestures() {
        gestures.rearmNow()
    }

    /** The label of the action a plain tap does now ("Next song"), or null. */
    private fun tapActionLabel(): String? {
        val id = gestures.settings.value.bindings.firstOrNull { it.gesture == GestureKind.TAP && it.packages == null }?.actionId
            ?: return null
        return gestureRegistry.byId(id)?.label
    }

    fun serviceNotificationText(): String =
        ServicePolicy.notificationText(gestures.settings.value.enabled, linkFlow.value, tapActionLabel())

    /** The keep-connected sync alarm fired (SyncAlarmReceiver). */
    fun onSyncAlarm() {
        scope.launch { scheduler.evaluate("alarm") }
    }

    /** The 20:00 reminder alarm fired (ReminderReceiver): post it when nothing synced today. Calls [done] at the end. */
    fun onReminderAlarm(done: () -> Unit) {
        scope.launch {
            try {
                val now = nowLocal()
                val syncs = readLastSyncs()
                val today = now.date.toString()
                if (!persistent && !released && reminderAt(now, syncs.any) != null && settings.reminderShownDay != today) {
                    settings.reminderShownDay = today
                    RingNotifications.postSimple(
                        appContext, RingNotifications.ID_REMINDER, RingNotifications.CHANNEL_REMINDERS,
                        "RingLab", SYNC_REMINDER_TEXT,
                    )
                }
                scheduler.evaluate("reminder")
            } catch (e: Exception) {
                addLog("-- reminder: ${e.message}")
            } finally {
                done()
            }
        }
    }

    /** The newest successful syncs of the current (or remembered) ring, from sync_state. */
    private suspend fun readLastSyncs(): LastSyncs = withContext(Dispatchers.IO) {
        val zone = ZoneId.systemDefault()
        val id = deviceId ?: lastRing?.address?.let { a -> store.devices().firstOrNull { it.address.equals(a, ignoreCase = true) }?.id }
            ?: return@withContext LastSyncs(null, null)
        fun last(mode: SyncMode) = store.syncState(id, mode.stateKind())?.let { utcTextToLocal(it.lastOkUtc, zone) }
        LastSyncs(last(SyncMode.REGULAR), last(SyncMode.FULL), last(SyncMode.QUICK))
    }

    /** Stop looking for / drop the current ring, so the scan screen can pick another one. */
    fun pickAnotherRing() {
        homeStage = ""
        findHint = false
        disconnect()
    }

    /**
     * v0.13 "Never use on this phone" (Pick ring, after a confirm). The ring goes on this install's never list
     * (stored). If it is the ring connected or being connected, that ends exactly as Disconnect ends it (nothing new is
     * sent). If it is the remembered ring, it now counts as released: the background loop stops, the keep-connected
     * service stops and the sync alarms are cancelled. Any other ring that is connected stays connected.
     */
    fun neverUseHere(address: String, name: String?) {
        val label = name?.takeIf { it.isNotBlank() } ?: address
        val k = RingChoice.key(address)
        choices.setNever(RingChoice.neverUse(neverRings, address))
        val isRemembered = lastRing?.address?.let(RingChoice::key) == k
        val endsLink = (connected || connecting) && ringAddress?.let(RingChoice::key) == k
        if (endsLink) {
            endConnection(ChoiceTexts.notUsed(label))
        } else if (isRemembered) {
            reconnectLoop.stop() // a background wait for it ends (the loop's attempt is cancelled)
            ringStatus = ChoiceTexts.notUsed(label)
            homeStage = ChoiceTexts.notUsed(label)
        }
        if (isRemembered) {
            updateService()
            scope.launch { scheduler.evaluate("not used on this phone") }
        }
    }

    /**
     * v0.13 "Allow again" (Settings, after a confirm): the ring leaves the never list. Nothing connects now: the user
     * picks it or taps Connect, as after Cancel.
     */
    fun allowAgainHere(address: String) {
        val wasRemembered = rememberedNeverHere && lastRing?.address?.let(RingChoice::key) == RingChoice.key(address)
        choices.setNever(RingChoice.allowAgain(neverRings, address))
        if (wasRemembered) {
            userDisconnected = true
            if (homeStage.startsWith(ChoiceTexts.notUsed(lastRing?.label ?: address))) homeStage = ""
            updateService()
        }
    }

    private fun nowLocal(): kotlinx.datetime.LocalDateTime = LocalDateTime.now().withNano(0).toKotlinLocalDateTime()

    /** RingService.onDestroy: the buffered raw packets are written off the main thread (v0.9). */
    fun flushRawOffMain() {
        scope.launch(Dispatchers.IO) {
            try {
                store.flushRaw()
            } catch (_: Exception) {
            }
        }
    }

    private fun onGone() {
        connected = false
        connection = null
        syncing = false
        busy = false
        pendingPlan = null
        linkFlow.value = false
        gestureRing.setLinkReady(false)
        // Pending live totals, an open workout row, buffered raw packets.
        try {
            pushHandler.flush()
        } catch (e: Exception) {
            addLog("-- could not store the pending pushes: ${e.message}")
        }
        // The ring keeps a running workout across a disconnect: remember it, ask 77 06 on reconnect.
        // `opening`: its row is still being written; SportSession ends it with link_lost right after.
        if (sport?.active == true || sport?.mayRun == true || sport?.opening == true) workoutMayRun = true
        sport = null
        pushHandler.sport = null
        scope.launch(Dispatchers.IO) {
            try {
                store.flushRaw()
            } catch (_: Exception) {
            }
        }
        if (!connecting) {
            ringStatus = "The ring is disconnected."
            homeStage = "The ring is disconnected."
        }
    }

    /** The Cancel buttons and "Pick another ring". Also ends a connect or reconnect that is under way. */
    fun disconnect() = endConnection("Disconnected.")

    /**
     * v0.12 "Release ring" (Ring details, Rings, Home). The flag is stored first (the ring that is connected or being
     * connected, and the remembered ring), then everything ends through the same code as Disconnect: the reconnect loop
     * stops, a connect under way is cancelled, whatever runs gets its stop packet and the link closes. A running sync
     * (or another action) is cut at once (see endRingConnection): its run is finished with an "aborted"
     * note and onGone writes the pending pushes. Nothing new is sent. With no link (e.g. "Could not find")
     * only the flag is stored. The keep-connected service stops (it would only wait for the ring) and the sync alarms
     * and the reminder are cancelled. Only Connect (or picking a ring) ends it.
     */
    fun release() {
        setReleased(RingRelease.release(releasedRings, ringAddress, lastRing?.address))
        findHint = false
        // A test workout the ring keeps running is said, with the way to end it.
        val words = ReleaseTexts.status(
            workoutMayRun || sport?.active == true || sport?.mayRun == true || sport?.opening == true,
        )
        endConnection(words, ReleaseTexts.STATUS)
        if (connection == null) {
            ringStatus = words
            homeStage = ReleaseTexts.STATUS
        }
        updateService()
        scope.launch { scheduler.evaluate("released") } // cancels the sync alarm, the timer and the reminder
    }

    /**
     * What Disconnect has always done (and Release does): see [endRingConnection]. [words]: the status afterwards;
     * [stage]: the short line on Home and Rings.
     */
    private fun endConnection(words: String, stage: String = words) {
        userDisconnected = true
        reconnectLoop.stop()
        val pending = connectJob
        if (pending?.isActive == true) {
            // Still connecting, possibly in the last step with the link already up (clock
            // reply, battery). Cancel the whole job: openRing closes the link, and the
            // reconnect loop ends instead of taking this for a failed round and trying again.
            pending.cancel()
            return
        }
        val c = connection ?: return
        ringStatus = "Disconnecting ..."
        scope.launch {
            // The ring gets its stop / off packet before the link goes; close() then
            // waits ~300 ms after it, so the packet is not dropped with the link.
            endRingConnection(activities, c, words)
            ringStatus = words
            homeStage = stage
        }
    }

    /**
     * The ring kept sending raw packets after the off sequence (a1 05, a1 05, a1 02),
     * which was sent twice. Everything else on it was stopped already; nothing more is
     * started. The link is closed so nothing else runs on top of it, and the app does
     * not reconnect by itself: live heart rate would start on a ring that may still
     * stream. (Disconnecting does NOT end raw mode on the ring; the charger does.)
     */
    private fun onRingNotFree(c: RingConnection) {
        userDisconnected = true
        reconnectLoop.stop()
        addLog("-- raw packets kept arriving after the off sequence was sent twice: nothing else is started; disconnecting")
        scope.launch {
            c.close() // waits ~300 ms after the last stop packet
            ringStatus = RingActivities.NOT_FREE_TEXT
            homeStage = "Disconnected: the ring kept sending raw data after it was switched off. " +
                "If its lights stay on, put it on the charger for a few seconds."
            sensorsStatus = RingActivities.NOT_FREE_TEXT
        }
    }

    private fun onTraffic(direction: String, char: String, data: ByteArray) {
        val hex = Protocol.toHex(data)
        val v1 = char == Protocol.CHAR_NOTIFY_V1 || char == Protocol.CHAR_WRITE_V1
        val what = when {
            direction == "tx" && v1 -> describeTx(data)
            direction == "tx" -> "big-data request type 0x${hex.substring(2, 4)}"
            v1 -> Protocol.describe(data)
            else -> Protocol.bigDataHeader(data)?.let {
                "big data type 0x${it.type.toString(16).padStart(2, '0')}, ${it.length} bytes"
            } ?: "big data, ${data.size} more bytes"
        }
        addLog("$direction ${if (v1) "v1" else "v2"} $hex  $what")
        if (direction == "rx" && v1 && data.size == Protocol.PACKET_LEN && Protocol.verifyPacket(data)) {
            when (data[0].toInt() and 0xFF) {
                Protocol.OP_BATTERY -> battery = Protocol.parseBattery(data)
                Protocol.OP_NOTIFICATION -> {
                    val note = Protocol.parseNotification(data)
                    if (note.kind == "battery") {
                        battery = BatteryInfo(note.fields["percent"] as Int, note.fields["charging"] as Boolean)
                    }
                }
            }
        }
    }

    /** Every parsed push (RingConnection.onPush, main thread): storage, the gesture engine, the battery line. */
    private fun onPush(p: RingPush) {
        if (p is RingPush.Battery) battery = BatteryInfo(p.percent, p.charging)
        // Counted walks: keep the newest live step total in memory. Read-only, nothing is sent.
        if (p is RingPush.LiveActivity) liveSteps.onReading(p.steps, SystemClock.elapsedRealtime(), LocalDate.now())
        try {
            pushHandler.onPush(p)
        } catch (e: Exception) {
            addLog("-- push not stored: ${e.message}")
        }
        gestureRing.onPush(p)
        // Every push re-evaluates the sync plan (timers stall in deep sleep).
        if (persistent) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastPushEvaluate >= PUSH_EVALUATE_EVERY_MS) {
                lastPushEvaluate = now
                scope.launch { scheduler.evaluate("push") }
            }
        }
    }

    /**
     * A push-driven fetch (sections 4.7-4.8; PushHandler debounces it): it waits until the
     * ring is IDLE (never during live heart rate, raw, a measurement or a sync), then runs
     * as a QUICK sub-step through [RingActivities.exclusive].
     */
    private fun requestFetch(kind: FetchKind) {
        if (fetchJobs[kind]?.isActive == true || released) return
        fetchJobs[kind] = scope.launch {
            while (true) {
                if (!connected || released) return@launch
                activities.activity.first { it == RingActivity.IDLE }
                if (!connected || released) return@launch
                if (!busy && !connecting) break
                delay(2_000)
            }
            val c = connection ?: return@launch
            busy = true
            try {
                withWakeLock {
                    activities.exclusive(c, "Paused for: data fetch", cuttable = true) {
                        // Store calls on IO: the main thread must not wait on the store lock (v0.9 ANR fix).
                        runFetch(c, store, store, kind, nowLocal(), ZoneId.systemDefault(), storeContext = storeQueue.context)
                    }
                }
                addLog("-- fetched after a ring notice: $kind")
                // The stored rows get their science pass (it refreshes Home, Health and a visible Data tab).
                recomputeScience()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                addLog("-- fetch $kind failed: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                busy = false
            }
        }
    }

    /** A PARTIAL_WAKE_LOCK (10 min at most) so reply timeouts fire on time in Doze. */
    private suspend fun <T> withWakeLock(block: suspend () -> T): T {
        val lock = try {
            appContext.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                ?.apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_MS)
                }
        } catch (_: Exception) {
            null
        }
        try {
            return block()
        } finally {
            try {
                if (lock?.isHeld == true) lock.release()
            } catch (_: Exception) {
            }
        }
    }

    /** Name of a command WE send (Protocol.describe() only knows replies). */
    private fun describeTx(packet: ByteArray): String = when (packet[0].toInt() and 0xFF) {
        Protocol.OP_SET_TIME -> "set time"
        Protocol.OP_BATTERY -> "battery request"
        Protocol.OP_PHONE_NAME -> "phone name (introduction)"
        Protocol.OP_FIND_DEVICE -> "find device (flash LED)"
        Protocol.OP_HR_HISTORY -> "heart-rate history request"
        Protocol.OP_GOALS -> "goals read"
        Protocol.OP_STRESS_HISTORY -> "stress history request"
        Protocol.OP_HRV_HISTORY -> "HRV history request, ${packet[1]} days ago"
        Protocol.OP_ACTIVITY_HISTORY -> "activity history request, ${packet[1]} days ago"
        Protocol.OP_HR_SETTING, Protocol.OP_SPO2_SETTING, Protocol.OP_STRESS_SETTING, Protocol.OP_HRV_SETTING ->
            if (packet[1].toInt() == 0x02) "setting WRITE" else "setting read"
        Protocol.OP_TEMPERATURE_SETTING -> if (packet[2].toInt() == 0x02) "setting WRITE" else "setting read"
        Protocol.OP_LIVE_HR -> when (packet[1].toInt()) {
            0x01 -> "live heart rate START"
            0x02 -> "live heart rate STOP"
            else -> "live heart rate keep-alive"
        }
        Protocol.OP_MEASURE -> measureName(packet) + if (packet[2].toInt() == 0x01) " START" else " keep-alive"
        Protocol.OP_MEASURE_STOP -> measureName(packet) + " STOP"
        Protocol.OP_RAW -> when (packet[1].toInt()) {
            0x04 -> "raw sensor stream ON"
            0x05 -> "raw sensor STOP (a1 05)"
            else -> "raw sensor stream OFF (a1 02)"
        }
        else -> "command"
    }

    private fun measureName(packet: ByteArray): String = when (packet[1].toInt() and 0xFF) {
        Protocol.MEASURE_TYPE_HR -> "heart-rate measurement"
        MeasureKind.SPO2.type -> "SpO2 measurement"
        MeasureKind.STRESS.type -> "stress measurement"
        MeasureKind.HRV.type -> "HRV measurement"
        MeasureKind.TEMPERATURE.type -> "temperature measurement"
        else -> "measurement"
    }

    // ----------------------------------------------------- live heart rate

    private fun startLive() {
        val c = connection ?: return
        activities.startLive(c)
    }

    /** The Stop button: live stays off until Resume. */
    fun stopLive() {
        liveWanted = false
        scope.launch { activities.stopLive("Stopped. Tap Resume to measure again.") }
    }

    /** The Resume button, and a tap on the "paused" line. */
    fun resumeLive() {
        liveWanted = true
        if (!busy) startLive()
    }

    /**
     * The Activity is no longer visible (Home, another app, a call, the screen
     * switched off). There is no foreground service, so Android may pause the
     * process: live heart rate, the raw stream and a measurement are stopped now (the ring gets its stop packet,
     * so it does not keep measuring for nobody), and a sync running now is
     * marked as possibly incomplete. Called from MainActivity.onStop.
     */
    fun onAppStopped() {
        foreground = false
        // Live heart rate, the raw stream and a measurement: each gets its stop / off packet.
        // If the app comes back while the stop packets are going out, live heart rate starts after them.
        scope.launch { activities.stopAll("Stopped while the app was not on screen.", resumeIfAsked = true) }
        if (!syncing || leftForegroundDuringSync) return
        leftForegroundDuringSync = true
        addLog("-- the app left the foreground during a sync")
    }

    /** The Activity is visible again. Called from MainActivity.onStart. */
    fun onAppStarted() {
        foreground = true
        appStarts++
        refreshHome()
        phoneState.refresh()
        updateService()
        if (connected && !busy) startLive() // only starts if the user did not press Stop
        if (connected && !persistent) scope.launch { foregroundSync() }
    }

    // -------------------------------------------------------------- sensors

    /** Start on the Sensors screen: the raw stream, with the heart-rate experiment if its switch is on. */
    fun startRaw() {
        val c = connection
        if (c == null || !connected) {
            sensorsStatus = RingRelease.blockedReason(released) ?: "Not connected to a ring."
            return
        }
        if (busy) {
            sensorsStatus = "The ring is busy (${ringStatus.ifEmpty { "another action" }}). Try again when it is done."
            return
        }
        sensorsStatus = ""
        val withHr = sensorsWithHr
        scope.launch {
            if (!activities.startRaw(c, withHr)) {
                sensorsStatus = if (activities.isFree(c)) "The raw stream could not be started." else RingActivities.NOT_FREE_TEXT
            }
        }
    }

    /** Stop on the Sensors screen: the off sequence, then a short check that the ring went quiet. */
    fun stopRaw() = raw.requestStop("Stopped.")

    /** The Mark button. */
    fun markRaw() {
        raw.mark()
    }

    /** One on-demand reading. Whatever else runs (the raw stream, live heart rate) is stopped first. */
    fun startMeasure(kind: MeasureKind) {
        val c = connection
        if (c == null || !connected) {
            sensorsStatus = RingRelease.blockedReason(released) ?: "Not connected to a ring."
            return
        }
        if (busy) {
            sensorsStatus = "The ring is busy (${ringStatus.ifEmpty { "another action" }}). Try again when it is done."
            return
        }
        sensorsStatus = ""
        scope.launch {
            if (!activities.startMeasure(c, kind) && !activities.isFree(c)) sensorsStatus = RingActivities.NOT_FREE_TEXT
        }
    }

    fun stopMeasure() {
        val c = connection
        scope.launch { activities.stopSensors(c, "Stopped.") }
    }

    /**
     * The Sensors screen was left: the raw stream and a measurement are stopped
     * (off / stop packet sent), like live heart rate when the app leaves the screen.
     */
    fun leaveSensors() {
        sensorsStatus = ""
        // Always, also when nothing runs right now: a Start pressed a moment ago may still be
        // waiting for the previous activity's stop packets. This queues behind it and stops
        // what it started. A no-op when nothing of the sensors runs.
        val c = connection
        scope.launch { activities.stopSensors(c, "Stopped: the Raw signal screen was left.") }
    }

    /**
     * "Switch sensors off" on the Sensors screen: everything is stopped first, then
     * every stop this app knows is sent (a1 05 twice, a1 02, 1e 02, 6a 03 / 08 / 0a,
     * 6a 0b on an R09). Live heart rate stays off until Resume.
     */
    fun switchSensorsOff() {
        val c = connection
        if (c == null || !connected) {
            sensorsStatus = RingRelease.blockedReason(released) ?: "Not connected to a ring."
            return
        }
        if (busy) {
            sensorsStatus = "The ring is busy (${ringStatus.ifEmpty { "another action" }}). Try again when it is done."
            return
        }
        busy = true
        sensorsStatus = "Switching the sensors off ..."
        liveWanted = false
        scope.launch {
            try {
                activities.switchSensorsOff(c)
                sensorsStatus = if (c.isDisconnected) "The ring disconnected." else
                    "Sensors switched off (raw stop a1 05 twice, a1 02, heart-rate and measurement stops). " +
                        "Live heart rate stays off until you tap Resume."
            } finally {
                busy = false
            }
        }
    }

    /** Write the current raw session as CSV to the cache and return a share intent, or null with [sensorsStatus] set. */
    fun shareRawCsvIntent(): Intent? = try {
        val csv = raw.csv()
        if (csv == null) {
            sensorsStatus = "Nothing to share yet: start the raw stream first."
            null
        } else {
            val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT))
            val dir = File(appContext.cacheDir, "share")
            dir.mkdirs()
            dir.listFiles()?.forEach { it.delete() }
            val file = File(dir, "ringlab-raw-$stamp.csv")
            file.writeText(csv, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.files", file)
            sensorsStatus = "CSV written: ${raw.state.value.rows} rows."
            Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    } catch (e: Exception) {
        sensorsStatus = "Could not write the CSV: ${e.message}"
        null
    }

    // -------------------------------------------------------------- actions

    /**
     * Run one ring action; the buttons are disabled meanwhile. Whatever the ring
     * is doing (live heart rate, the raw stream, a measurement) is stopped first
     * (its stop packet goes out before the action's first packet); live heart
     * rate is started again afterwards.
     */
    private fun action(label: String, cutOnRelease: Boolean = false, block: suspend (RingConnection) -> Unit) {
        // v0.12: nothing starts on a released ring (its link may still be closing), and nothing reconnects.
        if (released) {
            ringStatus = ReleaseTexts.ACTIONS_OFF
            return
        }
        val c = connection ?: return
        if (busy) return
        busy = true
        ringStatus = label
        scope.launch {
            try {
                // cutOnRelease: a read (sync, settings, probe) that Release ring may cut.
                activities.exclusive(c, "Paused for: $label", cuttable = cutOnRelease) { block(c) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RingError) {
                ringStatus = e.message ?: "The ring did not respond."
            } catch (e: Exception) {
                ringStatus = "Error: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    fun flashLed() = action("Flashing the LED ...") {
        it.find()
        ringStatus = "Flash command sent."
    }

    fun readSettings() = action("Reading settings ...", cutOnRelease = true) {
        readSettingsInto(it, "")
        ringStatus = "Settings read."
    }

    private suspend fun readSettingsInto(c: RingConnection, header: String) {
        val lines = mutableListOf<String>()
        if (header.isNotEmpty()) lines.add(header)
        for (kind in SettingKind.entries) {
            val state = c.readSetting(kind)
            lines.add(formatSetting(kind, state))
            val id = deviceId
            if (state != null && id != null) {
                storeQueue.call { store.logSetting(id, kind.key, state.enabled, state.intervalMinutes, state.rawHex) }
            }
            settingsText = lines.joinToString("\n")
        }
        lines.add(formatGoals(c.readGoals()))
        settingsText = lines.joinToString("\n")
    }

    // Short lines (the raw bytes on a line of their own), so nothing runs off the screen.
    private fun formatSetting(kind: SettingKind, state: SettingState?): String {
        val label = (SETTING_LABELS.getValue(kind) + ":").padEnd(13)
        if (state == null) return "${label}no answer"
        var text = if (state.enabled) "on" else "off"
        if (state.intervalMinutes != null) text += ", every ${state.intervalMinutes} min"
        if (state.action != "read") text += "\n    [reply was a ${state.action} acknowledgement, not a read answer]"
        return "$label$text\n    raw ${state.rawHex}"
    }

    private fun formatGoals(goals: Goals?): String =
        if (goals == null) "Goals:       no answer"
        else "Goals:       ${goals.steps} steps, ${goals.calories} calories,\n" +
            "             ${goals.distanceM} m, ${goals.sportMinutes} min sport, ${goals.sleepMinutes} min sleep\n" +
            "    raw ${goals.rawHex}"

    /** "Sync now": REGULAR (FULL on the first sync or after more than 7 days). */
    fun sync(): Unit = startSync(null, "manual")

    /** "Full sync": 15 days of everything. */
    fun fullSync(): Unit = startSync(SyncMode.FULL, "manual")

    /**
     * One sync through [syncAll] under a wake lock. [requested] null =
     * REGULAR resolved by the 7-day rule. The desired settings are written only when the
     * user chose them (null writes nothing). A suspected ring reset re-arms the gestures.
     */
    private fun startSync(requested: SyncMode?, why: String): Unit = action("Sync starting ...", cutOnRelease = true) { c ->
        syncing = true
        leftForegroundDuringSync = false
        homeNote = "Sync starting ..."
        var ok = false // v0.14: what the scheduler's pause after a failed sync is told (SyncBackoff)
        try {
            val now = nowLocal()
            val mode = requested ?: readLastSyncs().let { last ->
                resolveMode(SyncMode.REGULAR, daysSinceLastSync(now, last.regular, last.full))
            }
            addLog("-- sync ${mode.name} ($why)")
            // c3 01 only for a FULL sync on a connection not held for gestures or the background.
            val fast = mode == SyncMode.FULL && fastLinkForFullSync && !persistent && !gestures.settings.value.enabled
            val report = withWakeLock {
                syncAll(
                    c, store, store, now, ZoneId.systemDefault(), mode, settings.desiredFor(c.address),
                    useFastLink = fast,
                    progress = {
                        ringStatus = "Sync: $it"
                        homeNote = "Sync: $it"
                    },
                    onReport = { r -> syncText = "Sync running (run ${r.runId}, ${r.mode.name}) ..." },
                    leftForeground = { leftForegroundDuringSync && !persistent },
                    // Store calls on IO: the main thread must not wait on the store lock (v0.9 ANR fix).
                    storeContext = storeQueue.context,
                )
            }
            // v0.14: a sync that did not store its sync time is still due: not a success for the scheduler.
            ok = SyncBackoff.syncSucceeded(report)
            report.capabilities?.let { capabilities = it }
            // v0.14 (the storm): the Bluetooth stack is gone, so this link can never work again, yet it never reports a
            // disconnect. Close it (nothing is sent to the ring), so the reconnect loop's backoff takes over.
            if (closeIfBluetoothStackDead(c, report.aborted)) {
                addLog("-- Android's Bluetooth stopped working (DeadObjectException): this link was closed")
            }
            if (report.ringResetSuspected) {
                addLog("-- the ring looks reset to factory settings: re-arming the gestures")
                gestures.rearmNow()
            }
            syncText = report.format()
            ringStatus = when {
                report.aborted != null -> "Sync was cut short."
                leftForegroundDuringSync ->
                    "Sync finished (${report.totalSamples} samples), but the app was in the background for part of it. Run it again."
                else -> "Sync finished: ${report.totalSamples} samples."
            }
            homeNote = ringStatus
        } catch (e: Exception) {
            homeNote = if (e is CancellationException) "" else "Sync failed: ${e.message ?: e.javaClass.simpleName}"
            throw e
        } finally {
            syncing = false
            // v0.14: before "sync end" asks again, so a sync that failed at once is not started again at once.
            scheduler.syncEnded(ok)
            refreshHome()
            recomputeScience()
            if (persistent) scope.launch { scheduler.evaluate("sync end") }
        }
    }

    /** Step 1 of "Switch on all measurements": show exactly what would be sent. Sends nothing. */
    fun prepareEnableAll() {
        val c = connection ?: return
        if (busy) return
        val temperature = capabilities?.supportsTemperature == true || c.model == "R09"
        val plan = mutableListOf(
            "Heart rate on, every $ENABLE_ALL_HR_INTERVAL min" to
                Protocol.settingWriteRequest(SettingKind.HR, true, ENABLE_ALL_HR_INTERVAL),
        )
        for (kind in listOf(SettingKind.SPO2, SettingKind.STRESS, SettingKind.HRV)) {
            plan.add("${SETTING_LABELS.getValue(kind)} on" to Protocol.settingWriteRequest(kind, true))
        }
        if (temperature) plan.add("Temperature on" to Protocol.settingWriteRequest(SettingKind.TEMPERATURE, true))
        pendingPlanNote = if (temperature) "" else "Temperature: SKIPPED, nothing is sent for it. This ring reports no temperature sensor."
        pendingPlan = plan
    }

    fun cancelEnableAll() {
        pendingPlan = null
    }

    /** Step 2: the user said yes. Sends exactly the packets that were shown, then reads back. */
    fun confirmEnableAll() {
        val plan = pendingPlan ?: return
        pendingPlan = null
        // No packet in the plan for temperature = it was skipped (see prepareEnableAll).
        val temperatureSkipped = plan.none { (it.second[0].toInt() and 0xFF) == Protocol.OP_TEMPERATURE_SETTING }
        // "Enable all" also sets the desired state, so later syncs keep it (and repair a reset ring).
        val keep = desiredSettings
        val desired = DesiredRingSettings(
            hrEnabled = true, hrInterval = ENABLE_ALL_HR_INTERVAL, spo2 = true, stress = true, hrv = true,
            temperature = !temperatureSkipped, goals = keep?.goals, profile = keep?.profile,
        )
        val address = connection?.address ?: return
        action("Writing settings ...") { c ->
            // Persisted only now that the writes really start, and only for THIS ring.
            settings.setDesired(address, desired)
            desiredSettings = desired
            pushHandler.spo2Fetch = true
            val results = mutableListOf("Wrote settings:")
            for ((label, packet) in plan) {
                val reply = c.request(packet, packet[0].toInt() and 0xFF)
                results.add(
                    "  $label:\n    " + when {
                        reply == null -> "no answer"
                        Protocol.isErrorReply(reply) -> "REFUSED by the ring (${Protocol.toHex(reply)})"
                        else -> "acknowledged (${Protocol.toHex(reply)})"
                    }
                )
                settingsText = results.joinToString("\n")
                delay(300)
            }
            if (temperatureSkipped) {
                results.add("  Temperature:\n    SKIPPED, not written: this ring reports no temperature sensor")
            }
            results.add("Reading back:")
            readSettingsInto(c, results.joinToString("\n"))
            ringStatus = "Settings written and read back." +
                if (temperatureSkipped) " Temperature was skipped: this ring has no temperature sensor." else ""
        }
    }

    /** Forget the desired ring settings: syncs write nothing to the ring any more. */
    fun clearDesiredSettings() {
        settings.setDesired(ringAddress ?: lastRing?.address, null)
        desiredSettings = null
        pushHandler.spo2Fetch = false
    }

    // ------------------------------------------------------------ developer

    /** "Probe new reads": each new read once; the packets go to raw_packets. */
    fun probeNewReads() = action("Probing new reads ...", cutOnRelease = true) { c ->
        probeText = ""
        if (!Protocol.isVerifiedFirmwareFamily(c.hardware)) {
            probeText = "Not requested: firmware family not verified (hardware ${c.hardware ?: "unknown"}); only RT09CR2 is."
            ringStatus = "Probe not run."
            return@action
        }
        ProbeReads(c, store, deviceId, nowLocal(), { UtcTime.now() }) { probeText = it }.run()
        ringStatus = "Probe finished."
    }

    /** "Start test workout (walk)": 77 01 07, only on this explicit tap. */
    fun startTestWorkout() = action("Starting a test workout (walk) ...") { c ->
        val id = deviceId ?: return@action
        if (!Protocol.isVerifiedFirmwareFamily(c.hardware)) {
            sportText = "Not started: firmware family not verified (only RT09CR2 is)."
            return@action
        }
        if (sport?.active == true) {
            sportText = "A workout is already running."
            return@action
        }
        val previous = sport
        val s = SportSession(store, id, storeQueue) { UtcTime.now() }
        lastSportType = 7
        val r = withEarlyPushTarget(s, previous) { s.start(c, 7) }
        sportText = when {
            r.started -> "Workout running (walk). Walk for 2 minutes, then tap \"Stop and save\"."
            r.reply.refusedCharging -> "Refused: the ring is charging."
            s.mayRun -> "The ring did not answer; a workout may be running. Tap \"Stop and save\" to be sure."
            !r.reply.answered -> "The ring did not answer."
            else -> "The ring did not start a workout (${r.reply.rawHex})."
        }
        if (connection !== c) {
            // onGone ran meanwhile (it sets connection to null): it has ended the row, set workoutMayRun and the status.
            afterLinkLostDuring(s)
            return@action
        }
        workoutMayRun = s.mayRun
        if (!(r.started || s.mayRun)) restorePushTarget(s, previous)
        ringStatus = sportText
    }

    /**
     * v0.9: [s] is the push target (and the session onGone sees) before its row is
     * written, as it was in v0.8 when the main thread was blocked for that write. A `78` or a link
     * loss while SportSession waits on the store queue then reaches [s] (held, ended after the row)
     * instead of nobody. Before the row is open, [s] ignores a `78` as [previous] (never active
     * here) did. If [block] throws, [previous] is the target again.
     */
    private suspend fun <T> withEarlyPushTarget(s: SportSession, previous: SportSession?, block: suspend () -> T): T {
        sport = s
        pushHandler.sport = s
        try {
            return block()
        } catch (e: Throwable) {
            restorePushTarget(s, previous)
            throw e
        }
    }

    /** [s] did not start or attach: [previous] is the target again (unless onGone has cleared it meanwhile). */
    private fun restorePushTarget(s: SportSession, previous: SportSession?) {
        if (sport === s) {
            sport = previous
            pushHandler.sport = previous
        }
    }

    /**
     * The link of [s] was lost while it started or re-attached. onGone has run: it cleared `sport`,
     * set the status and, when the row was being written, workoutMayRun (s then ends the row with
     * link_lost right after writing it). [s] is not attached to the dead link.
     */
    private fun afterLinkLostDuring(s: SportSession) {
        if (s.active) {
            // Not expected (a loss while the row is written is recorded in s), but never left open.
            s.onLinkLost()
            workoutMayRun = true
        }
        if (s.mayRun) workoutMayRun = true
        if (sport === s) {
            sport = null
            pushHandler.sport = null
        }
    }

    /** After a reconnect while a workout may still run: 77 06, and re-attach a running one. */
    private suspend fun reattachWorkout(c: RingConnection, id: Long) {
        if (!dev.ringlab.core.Protocol.isVerifiedFirmwareFamily(c.hardware)) return
        try {
            val previous = sport
            val s = SportSession(store, id, storeQueue) { UtcTime.now() }
            val q = withEarlyPushTarget(s, previous) { s.reattach(c, lastSportType) }
            if (connection !== c) {
                afterLinkLostDuring(s)
                return
            }
            workoutMayRun = s.mayRun
            if (!s.active) restorePushTarget(s, previous)
            if (s.active) {
                sportText = "A workout is still running on the ring. Tap \"Stop and save\" to end it."
                addLog("-- $sportText")
            } else if (q.answered) {
                sportText = "No workout is running on the ring."
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addLog("-- workout query failed: ${e.message}")
        }
    }

    /** "Stop and save": 77 04. */
    fun stopTestWorkout() = action("Stopping the workout ...") { c ->
        // Always sends 77 04 (harmless when nothing runs: the ring answers 77 00), so a
        // workout left running after a lost link or a lost START reply can still be ended.
        val id = deviceId ?: return@action
        val s = sport ?: SportSession(store, id, storeQueue) { UtcTime.now() }
        val r = s.stop(c)
        sportText = when {
            !r.answered -> "The ring did not answer the stop."
            !r.sessionExists && r.rawHex?.startsWith("7700") == true ->
                "No workout was running on the ring."
            else -> "Workout stopped and saved on the ring (${s.ticks} status ticks stored). The next sync fetches it."
        }
        if (r.answered) workoutMayRun = false
        if (!s.active) {
            sport = null
            pushHandler.sport = null
        }
        ringStatus = sportText
    }

    /** The result of the last "Pair once" (Gestures screen). */
    var pairText by mutableStateOf("")

    /**
     * "Pair once": bond the ring as an input device for the
     * stock-camera shutter. Runs through [action], so no other ring request is sent while the
     * system "Pair?" dialog is open (bonding fails if the ring disconnects).
     */
    fun pairHid() {
        if (!connected) {
            pairText = "Connect the ring first."
            return
        }
        if (busy) {
            pairText = "The ring is busy. Try again when it is done."
            return
        }
        pairText = "Pairing: confirm the \"Pair?\" dialog of the phone ..."
        action("Pairing the ring as an input device ...") { c ->
            pairText = when (val r = HidPairing(appContext).pair(c.address, c.name)) {
                is HidPairResult.Ready ->
                    "Paired" + (if (r.alreadyBonded) " (it already was)" else "") + "; the phone sees it as ${r.map.name.lowercase()}. " +
                        "The ring is now connected at system level; the PC tool cannot reach it while phone Bluetooth is on."
                HidPairResult.HidAbsent ->
                    "Paired, but no input device appeared: enable \"Input device\" for the ring in the phone's Bluetooth settings."
                is HidPairResult.Failed -> "Pairing failed: ${r.why}"
            }
            phoneState.refresh()
            ringStatus = pairText
        }
    }

    // ----------------------------------------------------------------- data

    /**
     * Re-read what the home screen shows from the database. No Bluetooth. The
     * read runs OFF the main thread (it grows with the stored live readings)
     * and [home] is set when it is done. One read at a time: a call during a
     * read makes it run once more afterwards.
     */
    fun refreshHome() {
        if (homeJob?.isActive == true) {
            homeStale = true
            return
        }
        homeJob = scope.launch {
            do {
                homeStale = false
                val address = connection?.address ?: lastRing?.address
                val known = deviceId
                try {
                    val (built, extraLines) = withContext(Dispatchers.IO) {
                        val id = known ?: store.devices().firstOrNull { it.address.equals(address, ignoreCase = true) }?.id
                        HomeSummary.build(store, id, LocalDateTime.now(), ZoneId.systemDefault(), science) to homeExtraLines(id)
                    }
                    home = built
                    homeExtra = extraLines
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    addLog("-- could not read the database for the home screen: ${e.message}")
                }
            } while (homeStale)
        }
    }

    /** Battery millivolts, today's totals, recent workouts, data at risk (data coverage). Off the main thread. */
    private fun homeExtraLines(id: Long?): List<String> {
        if (id == null) return emptyList()
        val zone = ZoneId.systemDefault()
        val out = mutableListOf<String>()
        fun local(utc: String): String = utcTextToLocal(utc, zone)?.let { "%02d:%02d".format(it.hour, it.minute) } ?: "?"
        store.latestDeviceStatus(id, "a0")?.let { s ->
            out += "Ring battery: ${s.percent ?: "-"}%, ${s.millivolts ?: "-"} mV (read ${local(s.tUtc)})"
        }
        // The ring's distance, calories and active minutes are vendor values (Data tab, debug section).
        store.latestTodayTotals(id)?.let { t ->
            if (t.localDate == LocalDate.now().toString()) HomeSummary.ringStepsLine(t.steps)?.let { out += it }
        }
        HomeSummary.workoutsLine(store.recentWorkouts(id, 3))?.let { out += it }
        fun last(mode: SyncMode) = store.syncState(id, mode.stateKind())?.let { utcTextToLocal(it.lastOkUtc, zone) }
        val dsl = daysSinceLastSync(nowLocal(), last(SyncMode.REGULAR), last(SyncMode.FULL))
        val risk = dataAtRisk(dsl)
        if (risk.isNotEmpty()) out += "Data at risk at the next midnight: ${risk.joinToString(", ")}. Sync soon."
        return out
    }

    /** True while the Data tab is on screen (set by the screen); a science pass refreshes the tab only then. */
    var dataTabVisible = false

    private var dataJob: Job? = null
    private var dataStale = false

    /** What one Data tab read publishes. */
    private class DataRead(
        val devices: List<StoredDevice>, val id: Long?, val summary: String, val coverage: String, val rows: List<String>,
    )

    /**
     * Re-read the Data tab. The reads run OFF the main thread (they cover every metric incl. the live readings) and
     * the state is published on the main thread. One read at a time: a call during a read runs it once more after.
     */
    fun refreshData() {
        if (dataJob?.isActive == true) {
            dataStale = true
            return
        }
        dataJob = scope.launch {
            do {
                dataStale = false
                val wantedId = dataDeviceId
                val knownId = deviceId
                val metric = dataMetric
                try {
                    val read = withContext(Dispatchers.IO) { readDataTab(wantedId, knownId, metric) }
                    devices = read.devices
                    dataDeviceId = read.id
                    summaryText = read.summary
                    coverageText = read.coverage
                    rawRows = read.rows
                    if (read.id == null) {
                        dataScienceText = "The database holds no rings yet. Connect to a ring and press Sync."
                    } else {
                        refreshDataScience(read.id)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val text = "Could not read the database: ${e.message}"
                    summaryText = text
                    dataScienceText = text
                }
            } while (dataStale)
        }
    }

    /** The Data tab reads. Runs on Dispatchers.IO. */
    private fun readDataTab(wantedId: Long?, knownId: Long?, metric: String): DataRead {
        val all = store.devices()
        val id = wantedId?.takeIf { wanted -> all.any { it.id == wanted } }
            ?: knownId?.takeIf { wanted -> all.any { it.id == wanted } }
            ?: all.lastOrNull()?.id
        if (id == null) {
            return DataRead(all, null, "The database holds no rings yet. Connect to a ring and press Sync.", "", emptyList())
        }
        // Only days that hold at least one value, newest first.
        val days = Summaries.recentDays(store, id, LocalDate.now(), SUMMARY_DAYS, LocalDateTime.now()).map { Summaries.format(it) }
        val shown = days.ifEmpty { listOf("No data stored for the last $SUMMARY_DAYS days.") }
        val rows = store.latestSamples(id, metric, RAW_ROWS_SHOWN).map {
            val local = UtcTime.toLocal(it.startUtc, it.localOffsetMin)
            val tag = it.tag
            // Provenance word and grade; grade X rows start with "~" and are drawn grey.
            (if (tag.grade == dev.ringlab.core.science.Grade.X) "~ " else "") +
                "${local.toString().replace('T', ' ')}  ${it.value}  (${it.durationS} s)  " +
                "${ScienceText.provenanceWord(tag.provenance)}  ${tag.grade.key}" +
                (ScienceText.firmwareNote(tag)?.let { "  ($it)" } ?: "")
        }
        return DataRead(all, id, shown.joinToString("\n"), Summaries.formatCoverage(store.coverage(id)), rows)
    }

    fun selectDataDevice(id: Long) {
        dataDeviceId = id
        refreshData()
    }

    fun selectMetric(metric: String) {
        dataMetric = metric
        refreshData()
    }

    /** Copy the database to the cache and return a share intent for the copy, or null with [dataStatus] set. */
    fun shareDatabaseIntent(): Intent? = try {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT))
        val dir = File(appContext.cacheDir, "share")
        dir.listFiles()?.forEach { it.delete() }
        val copy = File(dir, "ringlab-$stamp.sqlite")
        store.exportTo(copy)
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.files", copy)
        Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, copy.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } catch (e: Exception) {
        dataStatus = "Could not export the database: ${e.message}"
        null
    }

    // ------------------------------------------------------------ science

    /** The Health tab, built off the main thread by [refreshHealth]. */
    var health by mutableStateOf(HealthView())

    /**
     * v0.7: raised each time the stored science data may have changed (after a science pass, after a user action,
     * after a sync: all of them end in [refreshHealth]). The v0.7 screen models are read again when it rises. UI state only.
     */
    var storedEpoch by mutableStateOf(0)
        private set

    /** The result of the newest user action on the Health tab ("Walk accepted: ..."). */
    var healthNote by mutableStateOf("")

    /** The per-day science text of the Data tab, built off the main thread. */
    var dataScienceText by mutableStateOf("")

    /** Sensors tab: the capture check of the stored raw sessions. */
    var captureLine by mutableStateOf("")

    private val scienceLock = Mutex()
    private var healthJob: Job? = null
    private var healthStale = false

    /** The device the science screens show: the connected one, else the remembered ring's stored row. Runs on IO. */
    private fun scienceDeviceId(): Long? {
        val address = connection?.address ?: lastRing?.address
        return deviceId ?: store.devices().firstOrNull { it.address.equals(address, ignoreCase = true) }?.id
            ?: store.devices().lastOrNull()?.id
    }

    /** Runs a science read or write on Dispatchers.IO, one at a time. NotImplementedError counts as a failure, not a crash. */
    private suspend fun <T> scienceIo(block: (Long) -> T): T? = withContext(Dispatchers.IO) {
        scienceLock.withLock {
            val id = scienceDeviceId() ?: return@withLock null
            block(id)
        }
    }

    /**
     * After the store opens ([stale]: only when the algorithm fingerprint changed) and after every finished
     * sync: recompute the derived tables, then refresh the screens. A failure is logged and never breaks a sync.
     */
    private fun recomputeScience(stale: Boolean = false) {
        scope.launch {
            try {
                val staleFailures = scienceIo { id ->
                    // Every stored ring whose full-history pass has not finished on this algorithm gets one first (a
                    // no-op when its per-device fingerprint is current), so a failed first pass is retried and a
                    // second ring is never left on an old algorithm. A failing full pass never blocks the
                    // 16-day pass after a sync.
                    val failures = store.devices().mapNotNull { d ->
                        try {
                            science.recomputeIfStale(d.id, LocalDate.now(), ZoneId.systemDefault())
                            null
                        } catch (e: Exception) {
                            "ring ${d.id}: ${e.message ?: e.javaClass.simpleName}"
                        }
                    }
                    if (!stale) science.recompute(id, LocalDate.now(), ZoneId.systemDefault())
                    failures
                }
                staleFailures?.forEach { addLog("-- full science pass failed, retried next time: $it") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                addLog("-- science pass failed: ${e.message ?: e.javaClass.simpleName}")
            }
            refreshHome()
            if (dataTabVisible) refreshData()
            refreshHealth()
        }
    }

    /** The Health tab's Refresh button: a science pass over the last 16 days, then every screen is rebuilt. */
    fun recomputeAndRefreshHealth() = recomputeScience()

    /** Builds the Health view models on Dispatchers.IO and publishes them. One build at a time. */
    fun refreshHealth() {
        if (healthJob?.isActive == true) {
            healthStale = true
            return
        }
        healthJob = scope.launch {
            do {
                healthStale = false
                try {
                    val built = scienceIo { id ->
                        HealthModel.build(science, id, LocalDate.now(), todayTotalLine(id), todaySteps(id),
                            // Data honesty card: the engine's 14-day share of not-usable values per metric.
                            try { science.fallbackShares(id) } catch (e: Exception) { null })
                    }
                    health = built ?: HealthView(ready = true, lastNight = listOf("No ring stored yet. Connect to a ring and press Sync."))
                    storedEpoch++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (e is VirtualMachineError) throw e
                    addLog("-- could not build the Health tab: ${e.message ?: e.javaClass.simpleName}")
                }
            } while (healthStale)
        }
    }

    /** The newest stored today-total of the ring with its age. Runs on IO. */
    private fun todayTotalLine(id: Long): String {
        val t = store.latestTodayTotals(id) ?: return "No step total from the ring stored yet: connect and sync."
        if (t.localDate != LocalDate.now().toString() || t.steps == null) return "No step total from the ring stored for today yet."
        val minutes = try {
            java.time.Duration.between(UtcTime.parse(t.tUtc), UtcTime.parse(UtcTime.now())).toMinutes()
        } catch (e: Exception) {
            null
        }
        return "Ring step total today: ${ScienceText.count(t.steps)}" + (minutes?.let { " (stored ${HomeSummary.age(it)})" } ?: "")
    }

    /** The newest live step total the ring pushed, in memory only. */
    private val liveSteps = LiveSteps()

    /**
     * Counted walks: the ring's step total at the moment Start or Stop is pressed, from the newest live push held in
     * memory. Only a reading at most 5 s old while the ring is connected is handed over; otherwise the tap carries no
     * steps and a line saying why (typed totals are refused). Nothing is read from the ring.
     */
    fun readTodaySteps(then: (StepTap) -> Unit) {
        then(liveSteps.read(connected, SystemClock.elapsedRealtime(), LocalDate.now()))
    }

    private fun todaySteps(id: Long): Int? =
        store.latestTodayTotals(id)?.takeIf { it.localDate == LocalDate.now().toString() }?.steps

    private fun refreshDataScience(id: Long) {
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    scienceLock.withLock {
                        val today = LocalDate.now()
                        val hasTemp = science.hasTemperature(id)
                        val cal = science.stepCalibration(id)
                        (0 until SUMMARY_DAYS).map { back ->
                            val day = today.minusDays(back.toLong())
                            ScienceSummary.format(science.day(id, day), science.night(id, day), hasTemp, cal)
                        }.joinToString("\n")
                    }
                }
                dataScienceText = text
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                dataScienceText = "Not available yet: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    /** Sensors tab, after a raw session ended: the capture check of the stored raw sessions (reads only). */
    fun refreshCaptureCheck() {
        scope.launch {
            try {
                val check = scienceIo { id -> science.captureCheck(id) } ?: return@launch
                captureLine = "Capture check: ${check.verdict.trimEnd('.')}." + if (check.passed) "" else " HRV stays locked."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                captureLine = ""
            }
        }
    }

    /** One user action: run it on IO, show its result line, rebuild the Health tab. Nothing is sent to the ring. */
    private fun ownerAction(block: (Long) -> String) {
        scope.launch {
            healthNote = try {
                scienceIo(block) ?: "No ring stored yet."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                "Could not save: ${e.message ?: e.javaClass.simpleName}"
            }
            refreshHealth()
            // Home's resting heart rate line and the Data tab's science text follow the user's change.
            refreshHome()
            if (dataTabVisible) refreshData()
        }
    }

    /** The tags of [day] read on IO (for nights older than the Health view holds), handed to [then] on the main thread. */
    fun loadTags(day: LocalDate, then: (List<Pair<String, Double?>>) -> Unit) {
        scope.launch {
            val tags = try {
                scienceIo { science.tagsOn(day) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                null
            }
            then(tags ?: emptyList())
        }
    }

    /**
     * v0.7 screens: builds a read-only screen model on Dispatchers.IO (one science read at a time) and hands it over on the
     * main thread. Reads only; nothing is sent to the ring.
     */
    fun <T> readModel(build: (ScreenSources) -> T, then: (T?, failed: Boolean) -> Unit) {
        scope.launch {
            var failed = false
            then(
                try {
                    scienceIo { id ->
                        val zone = ZoneId.systemDefault()
                        fun last(mode: SyncMode) = store.syncState(id, mode.stateKind())?.let { utcTextToLocal(it.lastOkUtc, zone) }
                        val regular = last(SyncMode.REGULAR)
                        val full = last(SyncMode.FULL)
                        build(
                            ScreenSources(
                                science, store, store, id, LocalDateTime.now(), zone,
                                listOfNotNull(regular, full).maxOrNull()?.toJavaLocalDateTime(),
                                dataAtRisk(daysSinceLastSync(nowLocal(), regular, full)), store.devices(),
                            ),
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (e is VirtualMachineError) throw e
                    addLog("-- could not read the stored data for a screen: ${e.message ?: e.javaClass.simpleName}")
                    failed = true
                    null
                },
                failed,
            )
        }
    }

    fun setTag(day: LocalDate, tag: String, value: Double?, note: String?) = ownerAction {
        science.setTag(day, tag, value, note)
        "Tag saved: ${ScienceText.tagLabel(tag)} on $day."
    }

    fun removeTag(day: LocalDate, tag: String) = ownerAction {
        science.removeTag(day, tag)
        "Tag removed: ${ScienceText.tagLabel(tag)} on $day."
    }

    /**
     * [beforeAgeS]/[afterAgeS]: ages of the ring totals taken at Start/Stop (null = no live reading: refused); [startDay]/[stopDay]:
     * local dates of the presses. A walk across midnight or with a total older than 5 s is refused here.
     */
    fun addCountedWalk(
        pace: String, trueSteps: Int, ringBefore: Int, ringAfter: Int,
        beforeAgeS: Long? = null, afterAgeS: Long? = null, startDay: LocalDate? = null, stopDay: LocalDate? = null,
    ) = ownerAction { id ->
        WalkCheck.refuse(startDay, stopDay, LocalDate.now(), beforeAgeS, afterAgeS)?.let { return@ownerAction "Walk not saved: $it" }
        val r = science.addCountedWalk(id, pace, trueSteps, ringBefore, ringAfter, beforeAgeS, afterAgeS)
        (if (r.accepted) "Walk accepted" + (r.ratio?.let { ": ring counted ${String.format(Locale.ROOT, "%.2f", it)} × your steps" } ?: "")
        else "Walk not accepted: ${r.reason ?: "check the numbers"}") + ". " + ScienceText.stepCalibration(r.calibration)
    }

    /** [valueText] as typed: clock times as HH:MM, a plausible range per metric, the context that pairs. */
    fun addReference(sourceDevice: String, sourceKind: String, metric: String, day: LocalDate, context: String, valueText: String) =
        ownerAction {
            val (value, why) = ReferenceInput.check(metric, valueText)
            if (value == null) return@ownerAction "Entry not saved: ${why ?: "check the value"}"
            val added = science.addReference(sourceDevice, sourceKind, metric, day, ReferenceInput.context(metric, context), value)
            if (added) "Entry saved for $sourceDevice." else "Entry updated for $sourceDevice."
        }

    fun importReferenceCsv(text: String) = ownerAction {
        val r = science.importReferenceCsv(text)
        "Imported: ${r.added} new, ${r.updated} updated, ${r.rejected.size} rejected" +
            (if (r.rejected.isEmpty()) "." else ": " + r.rejected.take(5).joinToString("; "))
    }

    fun removeReference(id: Long) = ownerAction {
        science.removeReference(id)
        "Entry removed."
    }

    fun setProfile(profile: UserProfile) = ownerAction {
        science.setProfile(profile)
        "Profile saved on this phone (not sent to the ring)."
    }

    fun setFreeWeekdays(isoWeekdays: Set<Int>) = ownerAction {
        // The engine re-evaluates the social jetlag gate of every stored ring with derived rows.
        science.setFreeWeekdays(isoWeekdays)
        "Free days saved."
    }

    /**
     * Learn the usual again from the night still to come: tomorrow's wake date, or today's when pressed
     * after midnight but before the morning while no night window is stored yet for today.
     */
    fun resetBaseline(now: java.time.LocalDateTime, reason: String) = ownerAction { id ->
        val last = science.night(id, now.toLocalDate())
        science.resetBaseline(id, HealthModel.resetStartDay(now, last.hasData && last.window != null), reason)
        ScienceText.RESET_NOTE
    }

    fun setExperimental(feature: String, on: Boolean) = ownerAction {
        science.setExperimental(feature, on)
        "Saved. It has no effect while the 25 Hz capture is locked."
    }
}
