package dev.ringlab.app.sensors

import dev.ringlab.app.ble.MeasureResult
import dev.ringlab.app.ble.MeasureSample
import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.ble.RingError
import dev.ringlab.core.FirmwareRules
import dev.ringlab.core.MeasureKind
import dev.ringlab.core.Protocol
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

/** How one on-demand measurement went; what the screen shows under its button. */
data class MeasureOutcome(
    val kind: MeasureKind,
    /** False once it has ended. */
    val running: Boolean,
    val elapsedS: Int = 0,
    val packets: Int = 0,
    /** Replies that said "still measuring". */
    val zeroFrames: Int = 0,
    /** The newest plausible value as the ring's byte; null if there was none (yet). */
    val raw: Int? = null,
    /** True: the same value was held for three packets in a row. */
    val confirmed: Boolean = false,
    /** True: a result the ring settled on (held, or one value and then silence). Only such a value is stored. */
    val final: Boolean = false,
    /** RingConnection.measure's ended: "value", "single value", "timeout", "no data", "refused", "disconnected"; "" while running. */
    val ended: String = "",
    /** Bytes 6..7 as u16 LE where non-zero: the newest, the smallest and largest, and in how many packets. */
    val ibiLast: Int? = null,
    val ibiMin: Int? = null,
    val ibiMax: Int? = null,
    val ibiPackets: Int = 0,
    /** The ring's own error flag of the newest reply: "" / "worn incorrectly" / "temporary error". */
    val errorText: String = "",
    /** Set when it could not run at all (not an R09, a write failed), or was stopped. */
    val note: String = "",
    /** The ring runs firmware 1.0 (its values are not made up; status 03 = "no value"). */
    val firmware10: Boolean = false,
) {
    /** "97 %", "46 ms", "35.4 C", "42"; null without a value. */
    val valueText: String? get() = raw?.let { Protocol.formatMeasureValue(kind, it) }

    /** "possible beat interval (unverified): 812 ms" for HRV when bytes 6..7 were ever non-zero; else null. */
    val ibiText: String?
        get() {
            if (kind != MeasureKind.HRV || ibiPackets == 0 || ibiLast == null) return null
            val range = if (ibiMin != ibiMax) " ($ibiMin..$ibiMax ms in $ibiPackets packets)" else " (in $ibiPackets packets)"
            // Firmware 1.0: bytes 6..7 are 60000 / heart rate, not a beat interval.
            if (firmware10) return "interval derived from heart rate (60000 / HR), not a beat interval: $ibiLast ms$range"
            return "possible beat interval (unverified): $ibiLast ms$range"
        }

    /** The lines under the button. */
    fun lines(): List<String> {
        val out = mutableListOf<String>()
        if (running) {
            out.add("still measuring… $elapsedS s · $packets packets" + if (errorText.isNotEmpty()) " · $errorText" else "")
            if (valueText != null) out.add("value so far: $valueText (not final)")
        } else {
            val detail = "$packets packets, $zeroFrames still-measuring, $elapsedS s"
            out.add(
                when {
                    note.isNotEmpty() -> note
                    ended == "value" -> "$valueText · confirmed (held for ${RingConnection.MEASURE_HOLD} packets; $detail)"
                    ended == "single value" ->
                        "$valueText · not confirmed: the ring sent it once and then went quiet ($detail). Stored as its result."
                    ended == "refused" -> "refused by the ring (error reply)"
                    ended == "no data" -> "no reply at all from the ring"
                    ended == "no value" -> "no value: the ring could not measure this time ($detail)"
                    valueText != null -> {
                        val why = if (ended == "disconnected") "the ring disconnected" else "timed out"
                        "$valueText · NOT CONFIRMED ($why before it was held for ${RingConnection.MEASURE_HOLD} packets; $detail). Not stored."
                    }
                    ended == "disconnected" -> "no value (the ring disconnected; $detail)"
                    else -> "no value (timed out; $detail)"
                }
            )
        }
        ibiText?.let { out.add(it) }
        return out
    }
}

data class MeasureState(
    /** The measurement that is running now; null if none. */
    val running: MeasureKind? = null,
    /** The newest run of each kind (running or ended). */
    val outcomes: Map<MeasureKind, MeasureOutcome> = emptyMap(),
    /** Firmware 1.0: runs per kind that ended with "no value" (status 03), since the app started. */
    val noValues: Map<MeasureKind, Int> = emptyMap(),
)

/**
 * The on-demand readings (SpO2, stress, HRV, temperature) as the Sensors
 * screen sees them: runs [RingConnection.measure], one at a time, and turns
 * its replies into [state] and the final value into a stored sample.
 * No Android classes; everything runs on the one thread of [scope].
 *
 * - The ring's stop packet (6a <type> 00 00) is always sent when a measurement
 *   ends while the ring is still connected (that is [RingConnection.measure]'s
 *   rule); [stop] returns only after it was sent.
 * - TEMPERATURE is only ever sent to a ring whose HARDWARE STRING identifies
 *   an R09 ([temperatureAllowed]). The advertised name is not enough.
 * - A final value (held for three packets, or one value and then silence) is
 *   stored as metric spo2_spot / stress_spot / hrv_spot / skin_temp_spot_c,
 *   1 second, at the local time the value was last seen. A value that was not
 *   final is shown as NOT CONFIRMED and not stored. (The Python tool's rule.)
 */
class MeasureSession(
    private val scope: CoroutineScope,
    private val localNow: () -> LocalDateTime,
    private val save: suspend (List<Sample>) -> Unit,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    /** Test hook: the time allowed per kind. */
    private val timeoutMs: (MeasureKind) -> Long = { RingConnection.measureTimeoutMs(it) },
    private val settleMs: Long = RingConnection.MEASURE_SETTLE_MS,
) {
    companion object {
        /** cli.py MEASURE_METRICS: stored spot measurements, kept apart from the ring's own history. */
        val METRICS: Map<MeasureKind, String> = mapOf(
            MeasureKind.SPO2 to "spo2_spot",
            MeasureKind.STRESS to "stress_spot",
            MeasureKind.HRV to "hrv_spot",
            MeasureKind.TEMPERATURE to "skin_temp_spot_c",
        )

        val LABELS: Map<MeasureKind, String> = mapOf(
            MeasureKind.SPO2 to "SpO2",
            MeasureKind.STRESS to "Stress",
            MeasureKind.HRV to "HRV",
            MeasureKind.TEMPERATURE to "Temperature",
        )

        const val NOT_R09_TEXT =
            "Not sent: the temperature measurement (69 0b) is only known on the R09, and this ring's " +
                "hardware string does not identify it as one."

        /** Temperature (69 0b) only for a ring whose hardware string identifies an R09. */
        fun temperatureAllowed(hardware: String?): Boolean = Protocol.ringModelFromHardware(hardware) == "R09"
    }

    private val mutableState = MutableStateFlow(MeasureState())
    val state: StateFlow<MeasureState> get() = mutableState

    /** Notes for the on-screen log. */
    var onEvent: ((String) -> Unit)? = null

    private var job: Job? = null
    private var stopReason = ""
    private var began: TimeMark? = null
    private var valueSeenAt: LocalDateTime? = null
    /** The ring of the running measurement runs firmware 1.0. */
    private var firmware10 = false

    val running: Boolean get() = job?.isActive == true

    /** The job of the running (or last) measurement; the owner of the ring's activities watches it end. */
    val currentJob: Job? get() = job

    private fun put(outcome: MeasureOutcome, running: Boolean) {
        val now = mutableState.value
        mutableState.value = now.copy(
            running = if (running) outcome.kind else null,
            outcomes = now.outcomes + (outcome.kind to outcome),
        )
    }

    private fun current(kind: MeasureKind): MeasureOutcome = mutableState.value.outcomes[kind] ?: MeasureOutcome(kind, false)

    /**
     * Start one measurement. Does nothing if one is running or the ring is gone.
     * A temperature measurement for a ring that is not an R09 is refused here:
     * nothing is sent. Only [RingActivities] calls this: it stops whatever else
     * the ring is doing first.
     */
    fun start(connection: RingConnection, kind: MeasureKind): Boolean {
        if (running || connection.isDisconnected) return false
        if (kind == MeasureKind.TEMPERATURE && !temperatureAllowed(connection.hardware)) {
            put(MeasureOutcome(kind, running = false, note = NOT_R09_TEXT), running = false)
            onEvent?.invoke("temperature measurement not sent: hardware '${connection.hardware ?: "not readable"}' is not an R09")
            return false
        }
        stopReason = ""
        valueSeenAt = null
        firmware10 = FirmwareRules.isV1(connection.firmware)
        began = timeSource.markNow()
        put(MeasureOutcome(kind, running = true, firmware10 = firmware10), running = true)
        job = scope.launch {
            val ticker = launch {
                while (true) {
                    delay(1000)
                    val now = current(kind)
                    if (now.running) put(now.copy(elapsedS = elapsedS()), running = true)
                }
            }
            try {
                val result = connection.measure(kind, timeoutMs = timeoutMs(kind), settleMs = settleMs, onPacket = ::onPacket)
                finish(result)
            } catch (e: CancellationException) {
                throw e // the end state is set below, once the stop packet is out
            } catch (e: RingError) {
                put(current(kind).copy(running = false, elapsedS = elapsedS(), note = e.message ?: "The ring did not respond."), running = false)
            } catch (e: Exception) {
                put(
                    current(kind).copy(running = false, elapsedS = elapsedS(), note = "The measurement failed: ${e.message ?: e.javaClass.simpleName}"),
                    running = false,
                )
            } finally {
                ticker.cancel()
            }
        }.also { started ->
            started.invokeOnCompletion { cause ->
                if (cause is CancellationException && job === started && current(kind).running) {
                    put(current(kind).copy(running = false, elapsedS = elapsedS(), note = stopReason.ifEmpty { "Stopped." }), running = false)
                }
            }
        }
        return true
    }

    private fun elapsedS(): Int = (began?.elapsedNow()?.inWholeSeconds ?: 0).toInt()

    private fun onPacket(sample: MeasureSample) {
        val m = sample.measure
        val now = current(m.kind)
        if (m.plausible) valueSeenAt = localNow()
        val ibi = m.ibiMs.takeIf { it != 0 }
        put(
            now.copy(
                elapsedS = elapsedS(),
                packets = now.packets + 1,
                zeroFrames = now.zeroFrames + if (m.value == 0 && m.error == 0) 1 else 0,
                raw = if (m.plausible) m.value else now.raw,
                ibiLast = ibi ?: now.ibiLast,
                ibiMin = if (ibi == null) now.ibiMin else minOf(ibi, now.ibiMin ?: ibi),
                ibiMax = if (ibi == null) now.ibiMax else maxOf(ibi, now.ibiMax ?: ibi),
                ibiPackets = now.ibiPackets + if (ibi == null) 0 else 1,
                errorText = FirmwareRules.liveStatusText(m.error, firmware10) ?: Protocol.liveHrErrorText(m.error),
            ),
            running = true,
        )
    }

    private suspend fun finish(result: MeasureResult) {
        val kind = result.kind
        val ibi = result.ibiValues
        put(
            current(kind).copy(
                running = false,
                elapsedS = elapsedS(),
                packets = result.samples.size,
                zeroFrames = result.zeroFrames,
                raw = result.raw,
                confirmed = result.confirmed,
                final = result.final,
                ended = result.ended,
                ibiLast = ibi.lastOrNull(),
                ibiMin = ibi.minOrNull(),
                ibiMax = ibi.maxOrNull(),
                ibiPackets = ibi.size,
                errorText = "",
            ),
            running = false,
        )
        if (result.ended == "no value") {
            val counts = mutableState.value.noValues
            mutableState.value = mutableState.value.copy(noValues = counts + (kind to (counts[kind] ?: 0) + 1))
        }
        onEvent?.invoke(
            "measure ${kind.key} ended: ${result.ended}; value ${result.raw ?: "none"}" +
                (if (result.confirmed) " (confirmed)" else "") + "; ${result.samples.size} packets"
        )
        val value = result.value
        if (result.final && value != null) {
            val sample = Sample(METRICS.getValue(kind), valueSeenAt ?: localNow(), 1, value)
            try {
                withContext(NonCancellable) { save(listOf(sample)) }
            } catch (e: Exception) {
                onEvent?.invoke("could not store the ${kind.key} reading: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    /**
     * Stop the running measurement and wait until the ring's stop packet was
     * sent. Safe to call when nothing runs.
     */
    suspend fun stop(reason: String = "Stopped.") {
        val running = job ?: return
        if (running.isActive) stopReason = reason
        running.cancelAndJoin()
    }
}
