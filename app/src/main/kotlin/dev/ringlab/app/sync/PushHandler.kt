package dev.ringlab.app.sync

import dev.ringlab.app.data.RingExtraStore
import dev.ringlab.app.data.RingStore
import dev.ringlab.app.data.StoreQueue
import dev.ringlab.app.data.UtcTime
import dev.ringlab.core.DeviceStatus
import dev.ringlab.core.RingPush
import dev.ringlab.core.Sample
import dev.ringlab.core.StoredKind
import dev.ringlab.app.data.FirmwareEras
import dev.ringlab.core.FirmwareRules
import dev.ringlab.core.Temperature
import dev.ringlab.core.TodayTotals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import java.time.ZoneId
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/*
 * The storage and refetch side of the ring's pushes.
 * RingConnection.onPush hands every parsed push here (main thread). No Android classes.
 *
 *   Battery          device_status (source 730c)
 *   LiveActivity     today_totals (source 7312), at most 1 row per 60 s: the last value
 *                    of the window wins; flushed on disconnect
 *   Stored(HR / ACTIVITY / WORKOUT / SPO2)   a fetch request, debounced 90 s per kind
 *                    and at most one per 5 min per kind; SPO2 only with [spo2Fetch]
 *   StoredValue      sample at the 30-minute slot of now, 1800 s (skin_temp_c also
 *                    gives skin_temp_est_c)
 *   PacketSize       device_info payload_2f (change-only)
 *   Sport            sport_ticks through [sport]
 *   Gesture pushes   nothing here: they go to the gesture engine
 *
 * Storage errors are caught and counted in [errors]: a push must never take the
 * connection down.
 *
 * v0.9: the writes go to [queue] (in the app one serial queue on IO), so a push
 * never waits on the store lock on the main thread. The device id, the time stamp and the
 * zone are taken here, at push time, so the rows and their order stay the same.
 */

/** Debounce of a push-driven fetch. */
const val PUSH_FETCH_DEBOUNCE_MS = 90_000L

/** At most one push-driven fetch per kind in this long. */
const val PUSH_FETCH_MIN_GAP_MS = 5 * 60_000L

/** `73 12` live totals: at most one today_totals row per this long. */
const val LIVE_TOTALS_EVERY_MS = 60_000L

/** The slot of a `73 27 / 2b / 2c` stored value. */
const val STORED_VALUE_SLOT_S = 1800

class PushHandler(
    private val store: RingStore,
    private val extra: RingExtraStore,
    private val deviceId: () -> Long?,
    private val zone: () -> ZoneId,
    private val now: () -> LocalDateTime,
    private val scope: CoroutineScope,
    private val requestFetch: (FetchKind) -> Unit,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val queue: StoreQueue = StoreQueue.Inline,
) {
    /** The workout started from the app, if any: `78` pushes go to it. */
    var sport: SportSession? = null

    /** Ask for `2a 00` after a `73 03` push. Off by default. */
    var spo2Fetch: Boolean = false

    /** Pushes that could not be stored (the store threw). Written on the store queue. */
    @Volatile
    var errors: Int = 0
        private set

    /** The last storage error, for the log. */
    @Volatile
    var lastError: String? = null
        private set

    private val errorLock = Any()

    private class PendingTotals(val totals: TodayTotals, val tUtc: String, val localDate: LocalDate, val deviceId: Long)

    private var pendingTotals: PendingTotals? = null
    private var totalsJob: Job? = null

    private val fetchJobs = HashMap<FetchKind, Job>()
    private val lastFetch = HashMap<FetchKind, TimeMark>()

    fun onPush(p: RingPush) {
        when (p) {
            is RingPush.Battery -> storeSafely("battery") { id, t ->
                extra.addDeviceStatus(
                    id, null, t, "730c",
                    DeviceStatus(p.percent, p.charging, null, null, null, null, null, null, p.hex),
                )
            }
            is RingPush.LiveActivity -> liveTotals(p)
            is RingPush.Stored -> when (p.what) {
                StoredKind.HR -> scheduleFetch(FetchKind.HR_TODAY)
                StoredKind.ACTIVITY -> scheduleFetch(FetchKind.ACTIVITY_TODAY)
                StoredKind.WORKOUT -> scheduleFetch(FetchKind.WORKOUTS)
                StoredKind.SPO2 -> if (spo2Fetch) scheduleFetch(FetchKind.SPO2_TODAY)
            }
            is RingPush.StoredValue -> storedValue(p)
            is RingPush.PacketSize -> storeSafely("packet size") { id, t ->
                extra.recordDeviceInfo(id, t, "payload_2f", p.n.toString(), p.hex)
            }
            is RingPush.Sport -> try {
                sport?.onStatus(p.status)
            } catch (e: Exception) {
                failed("sport status", e)
            }
            is RingPush.GestureTap, is RingPush.Shake, is RingPush.GestureOther, is RingPush.Unknown -> Unit
        }
    }

    /** On disconnect: write the pending live totals now, end an open workout row. */
    fun flush() {
        totalsJob?.cancel()
        totalsJob = null
        writePendingTotals()
        try {
            sport?.onLinkLost()
        } catch (e: Exception) {
            failed("sport session", e)
        }
    }

    // -------------------------------------------------------------- storage

    private fun utcNow(): String = UtcTime.localToUtc(now(), zone()).first

    private fun failed(what: String, e: Exception) {
        synchronized(errorLock) {
            errors++
            lastError = "$what: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    /** One write on [queue]; its errors are counted. Everything it needs is taken before. */
    private fun storeLater(what: String, write: () -> Unit) {
        queue.post {
            try {
                write()
            } catch (e: Exception) {
                failed(what, e)
            }
        }
    }

    /** Device id and time now are taken here, at push time; [block] runs on [queue]. */
    private fun storeSafely(what: String, block: (Long, String) -> Unit) {
        val id = deviceId() ?: return
        val t = try {
            utcNow()
        } catch (e: Exception) {
            failed(what, e)
            return
        }
        storeLater(what) { block(id, t) }
    }

    private fun liveTotals(p: RingPush.LiveActivity) {
        val id = deviceId() ?: return
        val local = now()
        val totals = TodayTotals(p.steps, p.caloriesCal, p.distanceM, null, p.hex)
        pendingTotals = PendingTotals(totals, UtcTime.localToUtc(local, zone()).first, local.date, id)
        if (totalsJob?.isActive == true) return
        totalsJob = scope.launch {
            delay(LIVE_TOTALS_EVERY_MS)
            totalsJob = null
            writePendingTotals()
        }
    }

    private fun writePendingTotals() {
        val pending = pendingTotals ?: return
        pendingTotals = null
        storeLater("live totals") {
            extra.addTodayTotals(pending.deviceId, pending.tUtc, pending.localDate, "7312", pending.totals)
        }
    }

    /** `73 27 / 2b / 2c V`: one sample at the 30-minute slot of now, today. */
    private fun storedValue(p: RingPush.StoredValue) {
        val id = deviceId() ?: return
        val local = now()
        val minute = local.hour * 60 + local.minute
        val slot = minute / 30 * 30
        val start = LocalDateTime(local.date, LocalTime(slot / 60, slot % 60))
        val samples = mutableListOf<Sample>()
        if (p.metric == "skin_temp_c") {
            if (p.raw == 0) return // 0 = no reading
            val reported = (p.raw + 200) / 10.0 // raw / 10 + 20, as the 25 decoder
            samples.add(Sample("skin_temp_c", start, STORED_VALUE_SLOT_S, reported))
            val z = zone()
            storeLater("stored value ${p.metric}") {
                // Firmware 1.0 (v0.11): the estimate follows the rule of the slot's time, as the 25 decoder does.
                val timeline = FirmwareEras.timeline(extra, id)
                val estimate = if (!timeline.anyNew) Temperature.skinEstimate(reported)
                else FirmwareRules.skinEstimate(reported, FirmwareEras.eraOfLocal(timeline, start, z))
                estimate?.let { samples.add(Sample("skin_temp_est_c", start, STORED_VALUE_SLOT_S, it)) }
                store.addSamples(id, null, samples, z)
            }
            return
        } else {
            if (p.raw == 0) return
            samples.add(Sample(p.metric, start, STORED_VALUE_SLOT_S, p.raw.toDouble()))
        }
        val z = zone()
        storeLater("stored value ${p.metric}") { store.addSamples(id, null, samples, z) }
    }

    // --------------------------------------------------------------- fetches

    /**
     * The first push of a kind starts a [PUSH_FETCH_DEBOUNCE_MS] window; pushes inside it
     * are absorbed. When it closes, the fetch is requested, unless one of that kind was
     * requested less than [PUSH_FETCH_MIN_GAP_MS] ago: then it is requested when that gap
     * has passed.
     */
    private fun scheduleFetch(kind: FetchKind) {
        if (fetchJobs[kind]?.isActive == true) return
        fetchJobs[kind] = scope.launch {
            delay(PUSH_FETCH_DEBOUNCE_MS)
            val last = lastFetch[kind]
            if (last != null) {
                val wait = PUSH_FETCH_MIN_GAP_MS - last.elapsedNow().inWholeMilliseconds
                if (wait > 0) delay(wait)
            }
            lastFetch[kind] = timeSource.markNow()
            fetchJobs.remove(kind)
            try {
                requestFetch(kind)
            } catch (e: Exception) {
                failed("fetch request $kind", e)
            }
        }
    }

    /** True while a fetch of [kind] is waiting in its debounce window. */
    fun fetchPending(kind: FetchKind): Boolean = fetchJobs[kind]?.isActive == true
}
