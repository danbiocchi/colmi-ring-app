package dev.ringlab.app.sensors

import dev.ringlab.app.ble.RawResult
import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.ble.RingError
import dev.ringlab.app.ble.packetRate
import dev.ringlab.core.LiveHr
import dev.ringlab.core.Protocol
import dev.ringlab.core.RawSample
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.TimeMark
import kotlin.time.TimeSource

enum class RawPhase {
    /** Never started. */
    IDLE,

    /** "On" was sent; no a1 packet has arrived yet. */
    STARTING,

    /** a1 packets are arriving. */
    STREAMING,

    /** Ended: by the user, by the 10-minute limit, by another ring action, by a disconnect. */
    STOPPED,

    /** Could not run: the ring sent nothing, refused, or a write failed. */
    ERROR,
}

data class RawState(
    val phase: RawPhase = RawPhase.IDLE,
    /** The "also run heart rate (experimental)" switch of this session. */
    val withHr: Boolean = false,
    /** Whole seconds since the stream was switched on. */
    val elapsedS: Int = 0,
    /** a1 packets of all kinds, and per kind. */
    val packets: Int = 0,
    val counts: Map<String, Int> = emptyMap(),
    /**
     * Observed packets per second OF EACH KIND (the mean of the kinds' own rates):
     * about 0.95 on stock firmware. Not all kinds together: the ring sends its
     * four packets in one burst a second, which would read far too high.
     * Null until a kind has two packets.
     */
    val rawRate: Double? = null,
    /** HR experiment: 1e packets, how many carried a value, and packets per second. */
    val hrPackets: Int = 0,
    val hrValid: Int = 0,
    val hrRate: Double? = null,
    /** Whole seconds since the newest a1 / 1e packet; null before the first. */
    val rawSilentS: Int? = null,
    val hrSilentS: Int? = null,
    /** Stop was pressed: the off packets are going out and the ring is checked for silence. */
    val stopping: Boolean = false,
    /**
     * The session ended and a1 packets KEPT ARRIVING after the off packets: the
     * ring is not free. Nothing else may be started on this connection.
     */
    val stillStreaming: Boolean = false,
    /** Why it ended, in plain words; "" while it runs. */
    val note: String = "",
    /** What the HR experiment showed; "" without the experiment. */
    val experiment: String = "",
    /** Rows of this session held for the CSV export (packets, heart-rate packets, marks). */
    val rows: Int = 0,
    val graphs: GraphSnapshot = GraphSnapshot(),
) {
    val running: Boolean get() = phase == RawPhase.STARTING || phase == RawPhase.STREAMING

    /** The one status line of the raw stream. */
    fun statusLine(): String = when {
        phase == RawPhase.IDLE -> "Raw stream is off."
        running && stopping -> "Switching the raw stream off…"
        phase == RawPhase.STARTING -> "Switching the raw stream on… waiting for the first packet"
        phase == RawPhase.STREAMING -> "Streaming · $elapsedS s · $packets packets" +
            (rawRate?.let { " · ${Protocol.fixed(it, 1)} per second of each kind" } ?: "") +
            if ((rawSilentS ?: 0) >= RawSession.SILENT_S) " · NOTHING for $rawSilentS s" else ""
        else -> note
    }
}

/**
 * The raw sensor stream as the Sensors screen sees it: runs
 * [RingConnection.rawStream] and turns its packets into one [state] (status,
 * counts, the graphs), into the rows of the CSV export and into stored rows.
 * No Android classes; everything runs on the one thread of [scope].
 *
 * - The ring's off sequence (a1 05, a1 05, a1 02) is always sent when a session ends
 *   while the ring is still connected (that is [RingConnection.rawStream]'s
 *   rule); [stop] returns only after it was sent. With the heart-rate
 *   experiment on, 1e 02 follows.
 * - After [maxMs] (10 minutes) the stream stops by itself, with a note, to
 *   save the ring's battery.
 * - Rows are handed to [save] in batches (every [flushEveryMs], or
 *   [flushAtCount] rows, and when the session ends), not one by one.
 * - The rows of the newest session stay available for [csv] after it ended,
 *   until the next session starts.
 */
class RawSession(
    private val scope: CoroutineScope,
    /** UTC now as ISO text with milliseconds. */
    private val utcNow: () -> String,
    private val save: suspend (List<RawRow>) -> Unit,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val maxMs: Long = AUTO_STOP_MS,
    private val flushEveryMs: Long = FLUSH_EVERY_MS,
    private val flushAtCount: Int = FLUSH_AT_COUNT,
    private val offCheckMs: Long = RingConnection.RAW_OFF_CHECK_MS,
) {
    companion object {
        const val AUTO_STOP_MS = 10 * 60_000L
        const val FLUSH_EVERY_MS = 10_000L
        const val FLUSH_AT_COUNT = 100
        const val SILENT_S = 5 // packets were arriving, then none for this long: say so
        const val ROWS_KEPT = 20_000 // far more than 10 minutes at 5 rows a second

        const val AUTO_STOP_TEXT =
            "Stopped by itself after 10 minutes to save the ring's battery. Press Start to run it again."
        const val NO_DATA_TEXT = "The ring sent no raw packet in 10 s after raw-on. The stream was switched off again."
        const val REFUSED_TEXT = "The ring answered raw-on with an error reply. It does not do raw mode."
        const val DISCONNECTED_TEXT = "The ring disconnected."
        const val STILL_STREAMING_TEXT =
            " WARNING: raw packets kept arriving after the off packet (the off sequence was sent twice). " +
                "The app starts nothing else on the ring. If the ring's lights stay on, " +
                "put it on the charger for a few seconds, then connect again."

        /** What the experiment showed, from the packets of both streams (cli.py format_raw_summary). */
        fun verdict(rawPackets: Int, hrPackets: Int): String = when {
            hrPackets > 0 && rawPackets > 0 -> "both streams ran together"
            rawPackets > 0 -> "raw data arrived, heart rate did NOT while raw mode was on"
            hrPackets > 0 -> "heart rate arrived, raw data did NOT"
            else -> "neither stream delivered anything"
        }

        private fun perSecond(rate: Double?): String = if (rate == null) "n/a" else "${Protocol.fixed(rate, 2)}/s"
    }

    private val mutableState = MutableStateFlow(RawState())
    val state: StateFlow<RawState> get() = mutableState

    /** Notes for the on-screen log. */
    var onEvent: ((String) -> Unit)? = null

    private var job: Job? = null
    private var stopReason = ""
    private var stopSignal: CompletableDeferred<Unit>? = null
    private val graphs = SensorGraphs()
    private val rows = ArrayList<RawRow>()
    private val unsaved = ArrayList<RawRow>()
    private var began: TimeMark? = null
    private var lastFlush: TimeMark? = null
    private var lastRaw: TimeMark? = null
    private var lastHr: TimeMark? = null
    private var lastRawMs = 0L
    private var firstHrMs = 0L
    private var lastHrMs = 0L
    private val kindFirstMs = HashMap<String, Long>()
    private val kindLastMs = HashMap<String, Long>()

    val running: Boolean get() = job?.isActive == true

    /** The job of the running (or last) session; the owner of the ring's activities watches it end. */
    val currentJob: Job? get() = job

    /**
     * Switch the raw stream on. [withHr] = the experiment: start the 1e heart-rate
     * stream first, then raw. Does nothing if a session is running or the ring is gone.
     * Only [dev.ringlab.app.sensors.RingActivities] calls this: it stops whatever else
     * the ring is doing first.
     */
    fun start(connection: RingConnection, withHr: Boolean): Boolean {
        if (running || connection.isDisconnected) return false
        stopReason = ""
        graphs.clear()
        rows.clear()
        unsaved.clear()
        kindFirstMs.clear()
        kindLastMs.clear()
        lastRaw = null
        lastHr = null
        began = timeSource.markNow()
        lastFlush = timeSource.markNow()
        val signal = CompletableDeferred<Unit>()
        stopSignal = signal
        mutableState.value = RawState(RawPhase.STARTING, withHr = withHr)
        job = scope.launch {
            val ticker = launch {
                while (true) {
                    delay(1000)
                    tick()
                }
            }
            try {
                val result = connection.rawStream(
                    maxMs = maxMs,
                    withHr = withHr,
                    offCheckMs = offCheckMs,
                    stop = signal,
                    onStarted = { began = timeSource.markNow() },
                    onHr = { hr, at -> onHr(hr, at) },
                    onSample = { sample, at -> onSample(sample, at) },
                )
                finish(result)
            } catch (e: CancellationException) {
                throw e // the end state is set below, once the off packets are out and the rows are saved
            } catch (e: RingError) {
                mutableState.value = ended(RawPhase.ERROR, e.message ?: "The ring did not respond.")
            } catch (e: Exception) {
                mutableState.value = ended(RawPhase.ERROR, "The raw stream failed: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                ticker.cancel()
                withContext(NonCancellable) { flush() }
            }
        }.also { started ->
            started.invokeOnCompletion { cause ->
                if (cause is CancellationException && job === started && mutableState.value.running) {
                    mutableState.value = ended(RawPhase.STOPPED, stopReason.ifEmpty { "Stopped." })
                }
            }
        }
        return true
    }

    private fun finish(result: RawResult) {
        val still = if (result.stillStreaming == true) STILL_STREAMING_TEXT else ""
        // set together with the end state: the owner of the ring's activities reads it when the job ends
        mutableState.value = mutableState.value.copy(stillStreaming = result.stillStreaming == true)
        mutableState.value = when (result.ended) {
            "completed" -> ended(RawPhase.STOPPED, AUTO_STOP_TEXT + still)
            "stopped" -> ended(RawPhase.STOPPED, stopReason.ifEmpty { "Stopped." } + still)
            "disconnected" -> ended(RawPhase.STOPPED, DISCONNECTED_TEXT)
            "refused" -> ended(RawPhase.ERROR, REFUSED_TEXT)
            else -> ended(RawPhase.ERROR, NO_DATA_TEXT)
        }
        onEvent?.invoke(
            "raw stream ended: ${result.ended}; ${result.packets} packets ${result.counts}" +
                (if (result.withHr) "; heart rate ${result.hrPackets} packets (${result.hrValid} with a value)" else "") +
                when (result.stillStreaming) {
                    true -> "; packets kept arriving after the off sequence"
                    false -> "; the stream stopped after the off sequence"
                    null -> ""
                }
        )
    }

    private fun ended(phase: RawPhase, note: String): RawState {
        val now = mutableState.value
        return now.copy(phase = phase, stopping = false, note = note, experiment = experimentText(now, ended = true), graphs = graphs.snapshot())
    }

    /**
     * The Stop button: end the stream in an orderly way. The off packets go out
     * (twice), then the ring is listened to briefly to see whether it really
     * stopped. Returns at once; [state] shows the end.
     */
    fun requestStop(reason: String = "Stopped.") {
        if (!running) return
        stopReason = reason
        mutableState.value = mutableState.value.copy(stopping = true)
        stopSignal?.complete(Unit)
    }

    /**
     * Stop the session NOW and wait until the ring's off packets were sent and the
     * rows were saved (no check afterwards). Safe to call when nothing runs. This
     * is how another ring activity, leaving the screen and a disconnect end it.
     */
    suspend fun stop(reason: String = "Stopped.") {
        val running = job ?: return
        if (running.isActive) stopReason = reason
        running.cancelAndJoin()
    }

    /** The Mark button: a numbered marker at this moment, on every graph and in the CSV. Null while nothing streams. */
    fun mark(): Mark? {
        if (!mutableState.value.running) return null
        // on the clock of the samples: the newest packet's time plus the time since it arrived
        val at = lastRaw?.let { lastRawMs + it.elapsedNow().inWholeMilliseconds }
            ?: began?.elapsedNow()?.inWholeMilliseconds ?: return null
        val mark = graphs.mark(at)
        keep(RawRow.ofMark(mark, utcNow()))
        publish()
        return mark
    }

    /** The newest session as CSV text (see [RawCsv]); null if it holds no rows. */
    fun csv(): String? = if (rows.isEmpty()) null else RawCsv.build(rows)

    private fun keep(row: RawRow) {
        if (rows.size < ROWS_KEPT) rows.add(row)
        unsaved.add(row)
    }

    private fun onSample(sample: RawSample, atMs: Long) {
        lastRawMs = atMs
        if (sample.kind !in kindFirstMs) kindFirstMs[sample.kind] = atMs
        kindLastMs[sample.kind] = atMs
        lastRaw = timeSource.markNow()
        graphs.onRaw(sample, atMs)
        keep(RawRow.of(sample, utcNow(), atMs))
        val now = mutableState.value
        val counts = now.counts + (sample.kind to ((now.counts[sample.kind] ?: 0) + 1))
        mutableState.value = now.copy(
            phase = RawPhase.STREAMING,
            packets = now.packets + 1,
            counts = counts,
            rawRate = ratePerKind(counts),
            rawSilentS = 0,
            rows = rows.size,
            graphs = graphs.snapshot(),
        )
        publishExperiment()
    }

    /** The mean of the kinds' own packet rates (as raw_rates in the Python tool: one rate per kind). */
    private fun ratePerKind(counts: Map<String, Int>): Double? {
        val rates = counts.mapNotNull { (kind, n) -> packetRate(n, kindFirstMs[kind] ?: 0, kindLastMs[kind] ?: 0) }
        return if (rates.isEmpty()) null else rates.average()
    }

    private fun onHr(hr: LiveHr, atMs: Long) {
        if (mutableState.value.hrPackets == 0) firstHrMs = atMs
        lastHrMs = atMs
        lastHr = timeSource.markNow()
        graphs.onHr(hr, atMs)
        // the packet itself is in raw_packets; here: 1e <bpm>
        keep(RawRow.ofHr(hr, "", utcNow(), atMs))
        val now = mutableState.value
        val hrPackets = now.hrPackets + 1
        mutableState.value = now.copy(
            hrPackets = hrPackets,
            hrValid = now.hrValid + if (hr.valid) 1 else 0,
            hrRate = packetRate(hrPackets, firstHrMs, lastHrMs),
            hrSilentS = 0,
            rows = rows.size,
            graphs = graphs.snapshot(),
        )
        publishExperiment()
    }

    private fun publish() {
        mutableState.value = mutableState.value.copy(rows = rows.size, graphs = graphs.snapshot())
    }

    private fun publishExperiment() {
        val now = mutableState.value
        if (now.withHr) mutableState.value = now.copy(experiment = experimentText(now, ended = false))
    }

    /**
     * What happened with both streams, in plain words: packets and packets per
     * second of each, and whether one of them stopped (or never came).
     */
    private fun experimentText(s: RawState, ended: Boolean): String {
        if (!s.withHr) return ""
        val counts = "heart rate ${s.hrPackets} packets (${perSecond(s.hrRate)}, ${s.hrValid} with a value) · " +
            "raw ${s.packets} packets (${perSecond(s.rawRate)} of each kind)"
        if (ended) return "Experiment result: ${verdict(s.packets, s.hrPackets)}. $counts"
        val stopped = buildList {
            if (s.hrPackets > 0 && (s.hrSilentS ?: 0) >= SILENT_S) add("heart rate STOPPED ${s.hrSilentS} s ago")
            if (s.packets > 0 && (s.rawSilentS ?: 0) >= SILENT_S) add("raw STOPPED ${s.rawSilentS} s ago")
            if (s.hrPackets == 0 && s.elapsedS >= SILENT_S) add("no heart-rate packet yet")
            if (s.packets == 0 && s.elapsedS >= SILENT_S) add("no raw packet yet")
        }
        return "Experiment: $counts" + if (stopped.isEmpty()) "" else " · " + stopped.joinToString(" · ")
    }

    private suspend fun tick() {
        val now = mutableState.value
        if (!now.running) return
        val ticked = now.copy(
            elapsedS = (began?.elapsedNow()?.inWholeSeconds ?: 0).toInt(),
            rawSilentS = lastRaw?.elapsedNow()?.inWholeSeconds?.toInt(),
            hrSilentS = lastHr?.elapsedNow()?.inWholeSeconds?.toInt(),
        )
        mutableState.value = ticked.copy(experiment = experimentText(ticked, ended = false))
        val flushed = lastFlush?.elapsedNow()?.inWholeMilliseconds ?: 0
        if (unsaved.size >= flushAtCount || (unsaved.isNotEmpty() && flushed >= flushEveryMs)) flush()
    }

    /** Hand the collected rows to [save] as one batch. A failing save must not stop the session. */
    private suspend fun flush() {
        lastFlush = timeSource.markNow()
        if (unsaved.isEmpty()) return
        val batch = unsaved.toList()
        unsaved.clear()
        try {
            // Not cancellable: a stop that arrives during the save must not lose the batch.
            withContext(NonCancellable) { save(batch) }
        } catch (e: Exception) {
            onEvent?.invoke("could not store ${batch.size} raw rows: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}
