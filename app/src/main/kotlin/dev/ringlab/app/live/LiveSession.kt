package dev.ringlab.app.live

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.ble.RingError
import dev.ringlab.core.DataQuality
import dev.ringlab.core.FirmwareRules
import dev.ringlab.core.LiveHr
import dev.ringlab.core.Sample
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDateTime
import kotlin.time.TimeMark
import kotlin.time.TimeSource

enum class LivePhase {
    /** Never started. */
    IDLE,

    /** Started; no real value yet (the first one takes 10-20 s). */
    STARTING,

    /** Real values are arriving. */
    MEASURING,

    /** The ring answers but has no value: not on a finger, or worn incorrectly. */
    NO_SIGNAL,

    /** Stopped by itself after [LiveSession.AUTO_PAUSE_MS]; the user can resume. */
    PAUSED,

    /** Stopped on purpose (the user, another ring action, the app left the screen) or by a disconnect. */
    STOPPED,

    /** Could not run: neither method delivered data, or a write failed. */
    ERROR,
}

data class LiveState(
    val phase: LivePhase = LivePhase.IDLE,
    /** The newest real value; null when there is none (yet, or any more). */
    val bpm: Int? = null,
    /** "1e" (real-time stream) or "69" (measurement session); null before one was started. */
    val method: String? = null,
    /** Whole seconds since the newest real value; null before the first one. */
    val secondsSinceReading: Int? = null,
    /** Plain words for PAUSED / STOPPED / ERROR / NO_SIGNAL; "" otherwise. */
    val reason: String = "",
    /** Real values received since the last start. */
    val readings: Int = 0,
    /** Firmware 1.0, measurement session: rounds that ended with "no value" (status 03) since the last start. */
    val noValues: Int = 0,
) {
    val running: Boolean
        get() = phase == LivePhase.STARTING || phase == LivePhase.MEASURING || phase == LivePhase.NO_SIGNAL

    /** "real-time stream" / "measurement session": the method in plain words, "" before one was started. */
    val methodLabel: String
        get() = when (method) {
            "1e" -> "real-time stream"
            "69" -> "measurement session"
            else -> ""
        }

    /** The one status line under the big number. */
    fun statusLine(): String {
        val via = if (methodLabel.isEmpty()) "" else " · $methodLabel"
        return when (phase) {
            LivePhase.IDLE -> "Live heart rate is off."
            LivePhase.STARTING -> reason.ifEmpty { LiveSession.WAITING_TEXT }
            LivePhase.MEASURING -> "Live$via · last reading ${secondsSinceReading ?: 0} s ago"
            LivePhase.NO_SIGNAL -> LiveSession.NO_SIGNAL_TEXT + via +
                if (secondsSinceReading != null) " · last reading $secondsSinceReading s ago" else ""
            LivePhase.PAUSED, LivePhase.STOPPED, LivePhase.ERROR -> reason
        }
    }
}

/**
 * The live heart-rate display: runs [RingConnection.liveHeartRate] and turns
 * its packets into one [state] the screen shows, and into stored samples.
 * No Android classes; everything runs on the one thread of [scope].
 *
 * - Real values are stored as metric "hr_live", 1 second each, stamped with
 *   the phone's local time. They are handed to [save] in batches (every
 *   [flushEveryMs], or [flushAtCount] values, and when the session ends), not
 *   one by one.
 * - The ring's stop packet is always sent when a session ends while the ring
 *   is still connected (that is [RingConnection.liveHeartRate]'s rule);
 *   [stop] returns only after it was sent.
 * - After [maxMs] the session stops by itself (PAUSED) to save the ring's battery.
 * - [exclusive] is how every other ring action must run: live is stopped
 *   first (stop packet sent), started again afterwards if it was running.
 * - Frozen values: after each batch is saved, every value
 *   inside a run of at least [DataQuality.HR_LIVE_FROZEN_RUN] identical values is
 *   handed to [markFrozen] (the store marks it "may be estimated", reason
 *   "frozen during SpO2 mode"). Runs are followed across batches; they are
 *   marked AFTER saving because the store recomputes quality on every insert.
 */
class LiveSession(
    private val scope: CoroutineScope,
    private val localNow: () -> LocalDateTime,
    private val save: suspend (List<Sample>) -> Unit,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val maxMs: Long = AUTO_PAUSE_MS,
    private val flushEveryMs: Long = FLUSH_EVERY_MS,
    private val flushAtCount: Int = FLUSH_AT_COUNT,
    private val method: String = "auto",
    /** Sample starts of `hr_live` values that lie in a frozen run; already saved when this is called. */
    private val markFrozen: (suspend (List<LocalDateTime>) -> Unit)? = null,
) {
    companion object {
        const val LIVE_METRIC = "hr_live" // the Python tool's LIVE_METRIC
        const val AUTO_PAUSE_MS = 10 * 60_000L
        const val FLUSH_EVERY_MS = 10_000L
        const val FLUSH_AT_COUNT = 30
        const val FIRST_VALUE_WAIT_MS = 25_000L // STARTING becomes NO_SIGNAL after this long without a value
        const val VALUE_LOST_MS = 15_000L // MEASURING becomes NO_SIGNAL after this long without a value

        const val WAITING_TEXT = "Waiting for a reading… keep the ring on your finger"
        const val NO_SIGNAL_TEXT = "no signal — is the ring on your finger?"
        const val RESTARTING_TEXT = "The ring stopped sending — starting the measurement again…"
        const val PAUSED_TEXT = "Paused to save the ring's battery — tap to resume"
        const val DISCONNECTED_TEXT = "The ring disconnected."
        const val NO_DATA_TEXT =
            "The ring did not send any heart-rate data. Keep it on your finger and tap to try again."
        const val REFUSED_TEXT = "The ring refused live heart rate (error reply)."
        /** Firmware 1.0: a `69 01` round ended with status 03. Not an error: the ring could not measure this round. */
        const val NO_VALUE_TEXT = "No value this round: the ring could not measure. Starting again…"
    }

    private val mutableState = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> get() = mutableState

    /** Asked before every start; false keeps live off (the app is in the background, the user stopped it). */
    var allowStart: () -> Boolean = { true }

    /** Notes for the on-screen log. */
    var onEvent: ((String) -> Unit)? = null

    private var job: Job? = null
    private var stopReason = ""
    private val buffer = mutableListOf<Sample>()
    private var lastFlush: TimeMark? = null
    private var lastValue: TimeMark? = null
    private var begun: TimeMark? = null
    private var methodStarts = 0
    /** The ring of the running session runs firmware 1.0 (status 03 = "no value"). */
    private var firmware10 = false

    /** The saved values at the end of the last batch that may continue a frozen run (one session only). */
    private val runTail = mutableListOf<Sample>()

    val running: Boolean get() = job?.isActive == true

    /** Start live heart rate on [connection]. Does nothing if it is running, or [allowStart] says no. */
    fun start(connection: RingConnection): Boolean {
        if (running || connection.isDisconnected || !allowStart()) return false
        firmware10 = FirmwareRules.isV1(connection.firmware)
        stopReason = ""
        lastValue = null
        methodStarts = 0
        runTail.clear() // a run never spans two sessions
        begun = timeSource.markNow()
        lastFlush = timeSource.markNow()
        mutableState.value = LiveState(LivePhase.STARTING)
        job = scope.launch {
            val ticker = launch {
                while (true) {
                    delay(1000)
                    tick()
                }
            }
            try {
                val result = connection.liveHeartRate(
                    maxMs = maxMs,
                    method = method,
                    onMethod = ::onMethod,
                    onReading = ::onReading,
                )
                mutableState.value = when (result.ended) {
                    "completed" -> ended(LivePhase.PAUSED, PAUSED_TEXT)
                    "disconnected" -> ended(LivePhase.STOPPED, DISCONNECTED_TEXT)
                    "refused" -> ended(LivePhase.ERROR, REFUSED_TEXT)
                    else -> ended(LivePhase.ERROR, NO_DATA_TEXT)
                }
                onEvent?.invoke("live heart rate ended: ${result.ended} (tried ${result.tried.joinToString(", ")}; " +
                    "${result.valid} values in ${result.packets} packets)")
            } catch (e: CancellationException) {
                throw e // the end state is set below, once the stop packet is out and the values are saved
            } catch (e: RingError) {
                mutableState.value = ended(LivePhase.ERROR, e.message ?: "The ring did not respond.")
            } catch (e: Exception) {
                mutableState.value = ended(LivePhase.ERROR, "Live heart rate failed: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                ticker.cancel()
                withContext(NonCancellable) { flush() }
            }
        }.also { started ->
            // A stopped (cancelled) session, also one cancelled before it ran at all.
            // Only while it is still THE session: when start() was called again while this
            // one was still sending its stop packet, the state belongs to the new one.
            started.invokeOnCompletion { cause ->
                if (cause is CancellationException && job === started && mutableState.value.running) {
                    mutableState.value = ended(LivePhase.STOPPED, stopReason.ifEmpty { "Stopped." })
                }
            }
        }
        return true
    }

    private fun ended(phase: LivePhase, reason: String): LiveState =
        mutableState.value.copy(phase = phase, bpm = null, reason = reason, secondsSinceReading = sinceValue())

    /**
     * Stop the session and wait until the ring's stop packet was sent and the
     * last values were saved. Safe to call when nothing runs.
     */
    suspend fun stop(reason: String = "Stopped.") {
        val running = job ?: return
        if (running.isActive) stopReason = reason
        running.cancelAndJoin()
    }

    /**
     * Run another ring action with live heart rate out of the way: stop it
     * (the stop packet goes out first), run [block], start it again if it was
     * running and the ring is still there.
     */
    suspend fun <T> exclusive(connection: RingConnection, reason: String, block: suspend () -> T): T {
        val wasRunning = running
        stop(reason)
        try {
            return block()
        } finally {
            if (wasRunning) start(connection)
        }
    }

    private fun sinceValue(): Int? = lastValue?.elapsedNow()?.inWholeSeconds?.toInt()

    /**
     * A method was started: the first one, the fallback, or the same one again
     * because its stream had died. Each start gets its own wait for a first value.
     */
    private fun onMethod(name: String) {
        val now = mutableState.value
        val again = now.method == name && methodStarts > 0
        methodStarts++
        begun = timeSource.markNow()
        mutableState.value = now.copy(
            phase = LivePhase.STARTING, bpm = null, method = name,
            reason = if (again) RESTARTING_TEXT else "", secondsSinceReading = sinceValue(),
        )
    }

    private fun onReading(hr: LiveHr) {
        val now = mutableState.value
        // hr.valid: a plausible value (20..250, core LiveHr) without an error flag.
        if (hr.valid) {
            lastValue = timeSource.markNow()
            mutableState.value = now.copy(
                phase = LivePhase.MEASURING, bpm = hr.bpm, method = hr.method,
                secondsSinceReading = 0, reason = "", readings = now.readings + 1,
            )
            val sample = Sample(LIVE_METRIC, localNow(), 1, hr.bpm.toDouble())
            // one value per second: a second one in the same second replaces the first
            if (buffer.lastOrNull()?.start == sample.start) buffer[buffer.size - 1] = sample else buffer.add(sample)
        } else if (hr.error == 1) {
            // "worn incorrectly": the ring itself says it has no contact
            mutableState.value = now.copy(phase = LivePhase.NO_SIGNAL, bpm = null, method = hr.method, reason = NO_SIGNAL_TEXT)
        } else if (firmware10 && hr.method == "69" && hr.error == FirmwareRules.STATUS_NO_VALUE) {
            // Firmware 1.0: "no value" (status 03), counted; the connection starts the session again at once.
            mutableState.value = now.copy(bpm = null, method = hr.method, reason = NO_VALUE_TEXT, noValues = now.noValues + 1)
        }
        // bpm 0 / a temporary error: still measuring; tick() decides when that has lasted too long
    }

    private suspend fun tick() {
        val now = mutableState.value
        if (!now.running) return
        val since = lastValue?.elapsedNow()?.inWholeMilliseconds
        val waited = begun?.elapsedNow()?.inWholeMilliseconds ?: 0
        val lost = when (now.phase) {
            LivePhase.STARTING -> waited >= FIRST_VALUE_WAIT_MS
            LivePhase.MEASURING -> since != null && since >= VALUE_LOST_MS
            else -> false
        }
        mutableState.value = if (lost) {
            now.copy(phase = LivePhase.NO_SIGNAL, bpm = null, reason = NO_SIGNAL_TEXT, secondsSinceReading = sinceValue())
        } else {
            now.copy(secondsSinceReading = sinceValue())
        }
        val flushed = lastFlush?.elapsedNow()?.inWholeMilliseconds ?: 0
        if (buffer.size >= flushAtCount || (buffer.isNotEmpty() && flushed >= flushEveryMs)) flush()
    }

    /** Hand the collected values to [save] as one batch. A failing save must not stop the session. */
    private suspend fun flush() {
        lastFlush = timeSource.markNow()
        if (buffer.isEmpty()) return
        val batch = buffer.toList()
        buffer.clear()
        try {
            // Not cancellable: a stop that arrives during the save must not lose the batch.
            withContext(NonCancellable) { save(batch) }
        } catch (e: Exception) {
            onEvent?.invoke("could not store ${batch.size} live readings: ${e.javaClass.simpleName}: ${e.message}")
            runTail.clear()
            return
        }
        markFrozenRuns(batch)
    }

    /** Hand the starts of the values in a frozen run to [markFrozen]; keep the tail that may continue one. */
    private suspend fun markFrozenRuns(batch: List<Sample>) {
        val mark = markFrozen ?: return
        val values = runTail + batch
        val flagged = DataQuality.flagRuns(values.map { it.value }, DataQuality.HR_LIVE_FROZEN_RUN)
        // Only the trailing run of identical values can be continued by the next batch;
        // at most one run's worth of it is needed to recognise the continuation.
        val last = values.last().value
        var from = values.size
        while (from > 0 && values[from - 1].value == last) from--
        val tail = values.subList(maxOf(from, values.size - DataQuality.HR_LIVE_FROZEN_RUN), values.size).toList()
        runTail.clear()
        runTail.addAll(tail)
        if (flagged.isEmpty()) return
        try {
            withContext(NonCancellable) { mark(flagged.sorted().map { values[it].start }) }
        } catch (e: Exception) {
            onEvent?.invoke("could not mark frozen live readings: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}
