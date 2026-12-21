package dev.ringlab.app.sensors

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.ble.RingError
import dev.ringlab.app.live.LiveSession
import dev.ringlab.core.MeasureKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the ring is doing now. Exactly one of these at any time. */
enum class RingActivity {
    /** Nothing that streams or measures. */
    IDLE,

    /** Live heart rate (the home screen's number). */
    LIVE_HR,

    /** The raw sensor stream, without or with the heart-rate experiment. */
    RAW,
    RAW_WITH_HR,

    /** One on-demand measurement (SpO2, stress, HRV, temperature). */
    MEASURE,

    /** A sync or another request / reply action (settings, find, battery). */
    ACTION,
}

/**
 * THE SINGLE OWNER OF "WHAT IS THE RING DOING NOW".
 *
 * Live heart rate, the raw stream, an on-demand measurement and a sync (or any
 * other ring action) are mutually exclusive. Every start goes through here:
 * whatever else is running is stopped FIRST, and its stop packet is on its way
 * before the new activity's first packet (each session's stop() returns only
 * after the stop / off packet was written). Nothing else starts a session.
 *
 * The ONE exception is deliberate and explicit: [startRaw] with withHr = true
 * runs the 1e heart-rate stream and the raw stream together inside ONE
 * RingConnection.rawStream() call (the experiment of the Sensors screen). The
 * LiveSession of the home screen is stopped for it like for anything else.
 *
 * Live heart rate is the background activity: when a raw stream, a measurement
 * or an action ends and nothing else was asked for, it is started again if it
 * was running before (and LiveSession.allowStart still says yes).
 *
 * A RING THAT KEEPS STREAMING IS NOT FREE. The off sequence (a1 05, a1 05,
 * a1 02) is sent once more first: by RingConnection.rawStream() when the check
 * after an orderly stop saw a1 packets, and from here when they arrive later
 * while no raw session is on. If they STILL keep arriving after that, nothing
 * else is started on that connection any more: no live heart rate, no
 * measurement, no sync, no second raw stream. Whatever was started meanwhile is
 * stopped with its stop packet, and [onRingNotFree] is called so the owner can
 * end the connection. (A disconnect does NOT end raw mode on the ring; only
 * a1 05, a reboot or the charger do.) A new connection starts free again.
 *
 * No Android classes; everything runs on the one thread of [scope].
 */
class RingActivities(
    private val scope: CoroutineScope,
    val live: LiveSession,
    val raw: RawSession,
    val measure: MeasureSession,
) {
    companion object {
        const val NOT_FREE_TEXT =
            "The ring kept sending raw packets after it was switched off (twice). Nothing else is started on it. " +
                "If the ring's lights stay on, put it on the charger for a few seconds, then connect again."
    }

    private val switching = Mutex() // one transition at a time
    private var actionRunning = false
    private var resumeLive = false // live heart rate was pushed aside and wants to come back
    private var watched: Job? = null
    private var askedLive: RingConnection? = null // startLive() was called while a transition held the lock
    private var notFree: RingConnection? = null // this connection's ring kept streaming raw data after the off
    private var offResent: RingConnection? = null // the off sequence was sent once more for stray packets on this connection
    private var resending = false // ... and is still going out

    /**
     * Called once per connection when its ring turned out not to be free (see the
     * class text), after everything else on it was stopped. The owner closes the link.
     */
    var onRingNotFree: ((RingConnection) -> Unit)? = null

    /** False once raw packets kept arriving on [connection] after the off packets. */
    fun isFree(connection: RingConnection): Boolean = notFree !== connection

    private val mutableActivity = MutableStateFlow(RingActivity.IDLE)

    /** What the ring is doing now, for the screens. Follows the sessions' own states. */
    val activity: StateFlow<RingActivity> get() = mutableActivity

    private val mutableCuttableRuns = MutableStateFlow(false)

    /**
     * v0.12: true while [exclusive] runs a block started with `cuttable = true`: a sync, a data fetch or
     * another read that may take long. Everything else was stopped before the block started (its stop packet went
     * out), and the block only reads, so no stop is due while this is true: Release ring (and Disconnect) close the
     * link then instead of waiting for the block to end (see endRingConnection). Short writes (gesture tap mode,
     * settings, the test workout's start and stop, pairing) are not cuttable: they are waited for, as before.
     */
    val cuttableRuns: StateFlow<Boolean> get() = mutableCuttableRuns

    init {
        // A session also ends by itself (the 10-minute limits, a result, a disconnect).
        scope.launch { live.state.collect { publish() } }
        scope.launch { raw.state.collect { publish() } }
        scope.launch { measure.state.collect { publish() } }
    }

    /** What the ring is doing right now, read from the sessions themselves. This is what the rules use. */
    fun current(): RingActivity = when {
        actionRunning -> RingActivity.ACTION
        raw.running -> if (raw.state.value.withHr) RingActivity.RAW_WITH_HR else RingActivity.RAW
        measure.running -> RingActivity.MEASURE
        live.running -> RingActivity.LIVE_HR
        else -> RingActivity.IDLE
    }

    private fun publish() {
        mutableActivity.value = when {
            actionRunning -> RingActivity.ACTION
            raw.state.value.running -> if (raw.state.value.withHr) RingActivity.RAW_WITH_HR else RingActivity.RAW
            measure.state.value.running != null -> RingActivity.MEASURE
            live.state.value.running -> RingActivity.LIVE_HR
            else -> RingActivity.IDLE
        }
    }

    /** Stop whatever streams or measures; each stop packet is written before this returns. */
    private suspend fun stopEverything(reason: String) {
        if (live.running) resumeLive = true
        raw.stop(reason)
        measure.stop(reason)
        live.stop(reason)
        publish()
    }

    /** When [job] (a raw stream or a measurement) ends by itself: bring live heart rate back. */
    private fun watch(job: Job?, connection: RingConnection) {
        watched = job
        job?.invokeOnCompletion {
            // read at once, not after the lock: the off check of an orderly stop saw a1 packets
            if (job === raw.currentJob && raw.state.value.stillStreaming) {
                ringNotFree(connection)
                return@invokeOnCompletion
            }
            scope.launch {
                switching.withLock {
                    if (watched === job) watched = null
                    backToLive(connection)
                }
            }
        }
    }

    /**
     * The ring behind [connection] is still sending raw packets although the stream
     * was switched off. From this moment nothing is started on it; what runs is
     * stopped (stop packet first), then the owner is told.
     */
    private fun ringNotFree(connection: RingConnection) {
        if (notFree === connection || connection.isDisconnected) return
        notFree = connection
        resumeLive = false
        scope.launch {
            switching.withLock {
                stopEverything(NOT_FREE_TEXT)
                resumeLive = false
                publish()
            }
            onRingNotFree?.invoke(connection)
        }
    }

    /**
     * An a1 packet arrived although no raw session is on (and not just after an
     * off). The first time on a connection the off sequence is sent once more;
     * a packet that arrives after that (and after its settle time) means the ring
     * is not free.
     */
    private fun strayRaw(connection: RingConnection) {
        if (notFree === connection || connection.isDisconnected) return
        if (raw.state.value.stillStreaming) {
            // the session's own check already sent the off sequence twice
            ringNotFree(connection)
            return
        }
        if (offResent !== connection) {
            offResent = connection
            resending = true
            scope.launch {
                try {
                    connection.rawOffAgain()
                } finally {
                    resending = false
                }
            }
            return
        }
        if (resending) return
        ringNotFree(connection)
    }

    private fun backToLive(connection: RingConnection) {
        if (notFree === connection) resumeLive = false
        if (current() == RingActivity.IDLE && resumeLive && !connection.isDisconnected) {
            resumeLive = false
            live.start(connection) // asks LiveSession.allowStart itself
        }
        publish()
    }

    /** Live heart rate. False (and nothing changes) while a raw stream, a measurement or an action runs. */
    fun startLive(connection: RingConnection): Boolean {
        if (notFree === connection) return false
        if (switching.isLocked) {
            resumeLive = true // a transition is under way: it brings live back when it is done, if the ring is free
            askedLive = connection // ... also when that transition is stopAll(resumeIfAsked = true)
            return false
        }
        if (current() != RingActivity.IDLE) {
            if (current() != RingActivity.LIVE_HR) resumeLive = true
            return false
        }
        resumeLive = false
        val started = live.start(connection)
        publish()
        return started
    }

    /** The user's Stop on the home screen: live heart rate ends and does not come back by itself. */
    suspend fun stopLive(reason: String) {
        switching.withLock {
            resumeLive = false
            live.stop(reason)
            publish()
        }
    }

    /**
     * Switch the raw stream on, after stopping whatever else is running.
     * [withHr] is the experiment: heart rate (1e) first, then raw, in one call.
     * False if an action (a sync) is running, or the stream could not be started.
     */
    suspend fun startRaw(connection: RingConnection, withHr: Boolean, reason: String = "Stopped for the raw stream."): Boolean {
        if (actionRunning || notFree === connection) return false
        // from now on an a1 packet outside a raw session means: the ring did not stop
        connection.onStrayRaw = { strayRaw(connection) }
        return switching.withLock {
            if (actionRunning || notFree === connection) return@withLock false
            stopEverything(reason)
            val started = raw.start(connection, withHr)
            if (started) watch(raw.currentJob, connection) else backToLive(connection)
            publish()
            started
        }
    }

    /**
     * Start one on-demand measurement, after stopping whatever else is running.
     * False if an action (a sync) is running, or it was not started (temperature
     * on a ring that is not an R09: nothing is stopped and nothing is sent).
     */
    suspend fun startMeasure(connection: RingConnection, kind: MeasureKind, reason: String = "Stopped for a measurement."): Boolean {
        if (actionRunning || notFree === connection) return false
        if (kind == MeasureKind.TEMPERATURE && !MeasureSession.temperatureAllowed(connection.hardware)) {
            return measure.start(connection, kind) // refuses, and says why in its state
        }
        return switching.withLock {
            if (actionRunning || notFree === connection) return@withLock false
            stopEverything(reason)
            val started = measure.start(connection, kind)
            if (started) watch(measure.currentJob, connection) else backToLive(connection)
            publish()
            started
        }
    }

    /**
     * End the raw stream and any measurement (the Sensors screen was left, or its
     * Stop for a measurement was pressed). Live heart rate comes back afterwards.
     */
    suspend fun stopSensors(connection: RingConnection?, reason: String) {
        switching.withLock {
            raw.stop(reason)
            measure.stop(reason)
            if (connection != null) backToLive(connection) else publish()
        }
    }

    /**
     * Stop everything and keep it stopped (the app left the screen, the user
     * disconnects). Every stop packet is written before this returns.
     *
     * [resumeIfAsked] (the app left the screen): if [startLive] is called while the
     * stop packets are still going out (the app came back at once), live heart
     * rate is started when they are out, instead of that request being lost.
     */
    suspend fun stopAll(reason: String, resumeIfAsked: Boolean = false) {
        switching.withLock {
            askedLive = null
            stopEverything(reason)
            resumeLive = false
            val asked = askedLive
            askedLive = null
            if (resumeIfAsked && asked != null) {
                resumeLive = true
                backToLive(asked) // asks LiveSession.allowStart, as every start does
            }
            publish()
        }
    }

    /**
     * The Sensors screen's "Switch sensors off": stop everything (stop packets
     * first), then send every stop this app knows (RingConnection.sensorsOff:
     * a1 05 twice, a1 02, 1e 02, 6a 03 / 08 / 0a, and 6a 0b only on an R09).
     * Live heart rate is not started again by itself afterwards. Runs also on a
     * ring that is not free: that is when it is needed most.
     */
    suspend fun switchSensorsOff(connection: RingConnection, reason: String = "Stopped: sensors switched off.") {
        switching.withLock {
            stopEverything(reason)
            resumeLive = false
            actionRunning = true
            publish()
            try {
                if (!connection.isDisconnected) {
                    connection.sensorsOff(MeasureSession.temperatureAllowed(connection.hardware))
                }
            } finally {
                actionRunning = false
                publish()
            }
        }
    }

    /**
     * Run a sync or another ring action with everything else out of the way:
     * stop what is running (stop packets first), run [block], then start live
     * heart rate again if it was running. [cuttable]: see [cuttableRuns].
     */
    suspend fun <T> exclusive(connection: RingConnection, reason: String, cuttable: Boolean = false, block: suspend () -> T): T =
        switching.withLock {
            if (notFree === connection) throw RingError(NOT_FREE_TEXT)
            stopEverything(reason)
            actionRunning = true
            publish()
            mutableCuttableRuns.value = cuttable
            try {
                block()
            } finally {
                mutableCuttableRuns.value = false
                actionRunning = false
                backToLive(connection)
            }
        }
}
