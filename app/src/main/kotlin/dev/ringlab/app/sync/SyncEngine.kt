package dev.ringlab.app.sync

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.data.FirmwareEras
import dev.ringlab.app.data.FirmwareHistoryReader
import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.app.data.RingExtraStore
import dev.ringlab.app.data.RingStore
import dev.ringlab.app.data.UpsertStats
import dev.ringlab.app.data.UtcTime
import dev.ringlab.app.data.storeCall
import dev.ringlab.core.ActivityDayCollector
import dev.ringlab.core.Capabilities
import dev.ringlab.core.FirmwareRules
import dev.ringlab.core.FirmwareTimeline
import dev.ringlab.core.FwEra
import dev.ringlab.core.Goals
import dev.ringlab.core.HistoryCollector
import dev.ringlab.core.HrDayCollector
import dev.ringlab.core.HrvDayCollector
import dev.ringlab.core.Profile
import dev.ringlab.core.Protocol
import dev.ringlab.core.SettingKind
import dev.ringlab.core.SettingState
import dev.ringlab.core.SleepRecord
import dev.ringlab.core.StressDayCollector
import dev.ringlab.core.TapModeState
import dev.ringlab.core.WorkoutHr
import dev.ringlab.core.WorkoutHrAssembler
import dev.ringlab.core.decodeHourly
import dev.ringlab.core.decodeIdentity
import dev.ringlab.core.decodeSleepFrames
import dev.ringlab.core.decodeSleepRecord
import dev.ringlab.core.decodeSpo2
import dev.ringlab.core.decodeTemperatureFrames
import dev.ringlab.core.decodeWorkouts
import dev.ringlab.core.plausibleSleep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.minus
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/*
 * History sync. No Android classes.
 *
 * Strictly ONE request at a time (RingConnection's request lock), in this order:
 * identify -> time -> settings -> shortest retention first, so
 * an interrupted sync has already taken the data that expires soonest:
 *
 *   01 set time (+ the 2f big-data gate) [c3 01]
 *   I  identity 93, 9e, 3c, bc5a01, bc5a03          first sync / DIS firmware changed
 *   1  settings read 16, 2c, 36, 38, 3a, 21, 0a, 3b  logged to settings_log
 *   2  settings write (desired != read), read-back
 *   3  48 today totals
 *   4  bc2a SpO2 (3 days)
 *   5  bc27 sleep + naps
 *   6  bc11 raw sleep records
 *   7  bc25 temperature
 *   8  bc41 workouts, bc43 workout HR
 *   9  bc12 hourly activity (43 when big data is off)
 *   10 15 HR, 11 37 stress, 12 39 HRV                days 0..D
 *   13 midnight check: redo today / yesterday when the date changed
 *   14 [c3 02], sync_state, finishSync
 *
 * A request the ring does not answer is recorded as "no answer" and the sync moves
 * on: one retry per request, only when nothing arrived; two silent requests in a
 * row skip the rest of that type. A REFUSED request (error reply) is never sent
 * again and the rest of its type is skipped. Big-data (DE5B) requests are only sent
 * when RingConnection.bulkOk; a CRC mismatch or a missing end marker gives one
 * retry after a pause (27 / 25: then once more with days = 1), a status frame skips
 * the type, and "no record" answers are not retries.
 *
 * Stress, HRV, SpO2, sleep, temperature, raw sleep and hourly activity are dated
 * "N days ago" by the ring's own clock: if the local date changes while the sync
 * runs, those not sent yet are skipped, and step 13 fetches today and yesterday
 * again under the new date.
 *
 * Two things are only REPORTED (SyncReport.notes), not acted on: a time zone other
 * than the one of this ring's previous sync, and the app leaving the foreground.
 */

const val MAX_ACTIVITY_DAYS_AGO = Protocol.MAX_HISTORY_DAYS // 15
const val MAX_HRV_DAYS_AGO = Protocol.MAX_HISTORY_DAYS // 15
const val SILENT_REQUESTS_BEFORE_SKIP = 2
const val BIGDATA_FIRST_TIMEOUT_MS = 10_000L
const val WARNINGS_SHOWN_PER_TYPE = 12
const val DEFAULT_SYNC_DAYS = 2
const val BACKGROUND_NOTE = "possibly incomplete: the app left the foreground during the sync"

/** At most this many workouts get their HR series fetched in one sync. */
const val WORKOUT_HR_PER_SYNC = 10

/** The frames one DE5B reply may have at most (27 with naps: 2; 25: 7). */
const val DE5B_MAX_FRAMES = 8

/** Report rows, in sync order. Each name fits the 11-character table column. */
val DATA_TYPES: List<String> = listOf(
    "identity", "settings", "today", "spo2", "sleep", "sleep_raw", "temperature", "workouts",
    "activity", "hr", "stress", "hrv",
)

/** The types fetched over DE5B (skipped as a whole when big data is off). */
private val DE5B_TYPES = setOf("spo2", "sleep", "sleep_raw", "temperature", "workouts")

/**
 * The history types whose days the incremental cursor covers. The
 * cursor (sync_state) advances only when none of them was skipped or left unanswered, so
 * the next sync asks the same days again instead of leaving a permanent gap. sleep_raw,
 * workouts and identity are supplementary (own cursors or duplicates) and do not hold it.
 */
private val CURSOR_TYPES = setOf("spo2", "sleep", "temperature", "activity", "hr", "stress", "hrv")

/** device_info key: `12 d` did not work on this ring, hourly activity comes from `43 d`. */
const val INFO_ACTIVITY_SOURCE = "activity_source"

/** Seconds before local midnight in which no relative-day request is sent. */
private const val MIDNIGHT_GUARD_S = 5L

private const val DATE_CHANGED =
    "the date changed during the sync, so the ring now counts its days from a new day 0; " +
        "%s not requested (fetched again under the new date)"

/** app_meta key written when a ring reset is suspected. */
const val META_LAST_RESET_SUSPECTED = "last_reset_suspected"

/** app_meta key prefix of the last logged value of each setting (QUICK logs only changes). */
const val META_SETTING_PREFIX = "settings_last:"

class TypeReport(val name: String) {
    var requested = 0 // requests sent (retries not counted)
    var answered = 0 // requests the ring answered: data, "no data", a status, or a refusal
    var samples = 0 // decoded samples (sleep: sessions; workouts: workouts + HR series)
    var new = 0
    var changed = 0
    var unchanged = 0
    val warnings: MutableList<String> = mutableListOf()
}

private const val TABLE_ROW = "%-11s %3s %3s %5s %4s %4s %4s %4s"
const val TABLE_WIDTH = 45

class SyncReport(
    val address: String,
    val name: String?,
    val model: String?,
    val hardware: String?,
    val firmware: String?,
    val deviceId: Long,
    val runId: Long,
    val today: LocalDate,
    /** `D`: the day depth of the per-day types. */
    val days: Int,
    val mode: SyncMode = SyncMode.REGULAR,
) {
    var capabilities: Capabilities? = null
    val types: Map<String, TypeReport> = DATA_TYPES.associateWith { TypeReport(it) }

    /** Why the sync was cut short; null for a complete run. */
    var aborted: String? = null

    /**
     * v0.14: this sync stored its sync time (sync_state moved). False after an abort, but also after a run
     * that ended normally with a history type incomplete ("no answer", big data skipped, the date changed) or in the
     * background: the same sync is then still due, so the scheduler must not count it as a success
     * (service/SyncBackoff.syncSucceeded).
     */
    var syncTimeAdvanced: Boolean = false

    /** Big-data requests could be sent. */
    var bulkOk: Boolean = false

    /** The ring's `2f n`, if it sent one. */
    var payloadSize: Int? = null

    /** Why every DE5B type was skipped ("DE5B skipped: ..."); null when big data was on. */
    var skippedDe5bReason: String? = null

    /** The settings read like a factory reset while the desired state differs. */
    var ringResetSuspected: Boolean = false

    /** `c3 01` was sent for this sync. */
    var fastLink: Boolean = false

    /** The settings written ("hr", "goals", ...). */
    val settingsWritten: MutableList<String> = mutableListOf()

    /** Things about the whole run the user should know (time zone changed, app was in the background). */
    val notes: MutableList<String> = mutableListOf()

    val totalSamples: Int get() = types.values.sumOf { it.samples }

    /**
     * Compact table, then the warnings. Short lines on purpose: the table is
     * [TABLE_WIDTH] characters wide so it fits a phone screen without being cut
     * off; the long texts (warnings, notes) are wrapped by the screen.
     */
    fun format(): String {
        val lines = mutableListOf(
            "Sync of ${name ?: address}",
            "Address:  $address",
            "Model:    ${model ?: "?"}",
            "Hardware: ${hardware ?: "?"}",
            "Firmware: ${firmware ?: "?"}",
            "Mode:     ${mode.name.lowercase()}" + if (fastLink) " (fast link)" else "",
            "Day 0 = $today, $days days back.",
            if (capabilities != null) "Set-time was answered." else "Set-time was NOT answered.",
            "Big data: " + (if (bulkOk) "on" else "off") + (payloadSize?.let { " (2f ${h2(it)})" } ?: ""),
            "ASK = requests sent, ANS = answered, CHG = changed",
            TABLE_ROW.format(Locale.ROOT, "DATA", "ASK", "ANS", "SMPL", "NEW", "CHG", "SAME", "WARN"),
        )
        for (t in types.values) {
            lines.add(
                TABLE_ROW.format(
                    Locale.ROOT, t.name, t.requested, t.answered, t.samples, t.new, t.changed, t.unchanged, t.warnings.size,
                )
            )
        }
        for (t in types.values) {
            if (t.warnings.isEmpty()) continue
            lines.add("Warnings, ${t.name}:")
            for (text in t.warnings.take(WARNINGS_SHOWN_PER_TYPE)) lines.add("  - $text")
            if (t.warnings.size > WARNINGS_SHOWN_PER_TYPE) {
                lines.add("  ... and ${t.warnings.size - WARNINGS_SHOWN_PER_TYPE} more")
            }
        }
        skippedDe5bReason?.let { lines.add("NOTE: $it") }
        if (ringResetSuspected) {
            lines.add("NOTE: the ring's settings read like a factory reset; the chosen settings were written again.")
        }
        if (settingsWritten.isNotEmpty()) lines.add("Settings written: ${settingsWritten.joinToString(", ")}")
        for (text in notes) lines.add("NOTE: $text")
        aborted?.let {
            lines.add("SYNC ABORTED: $it. The table shows what was stored before that; run sync again for the rest.")
        }
        return lines.joinToString("\n")
    }
}

private fun utcOffsetText(minutes: Int): String {
    val abs = kotlin.math.abs(minutes)
    return "UTC%s%02d:%02d".format(Locale.ROOT, if (minutes < 0) "-" else "+", abs / 60, abs % 60)
}

/**
 * A note if [zone] is not the time zone the previous sync of this device ran
 * in, else null. Compared at the moment of the previous sync, so a summer /
 * winter clock change inside one zone is not reported.
 */
internal fun zoneChangeNote(store: RingStore, deviceId: Long, runId: Long, zone: ZoneId): String? {
    val previous = store.previousSync(deviceId, runId) ?: return null
    val then = previous.tzOffsetMin ?: return null
    val expected = try {
        zone.rules.getOffset(UtcTime.parse(previous.startedUtc).toInstant(ZoneOffset.UTC)).totalSeconds / 60
    } catch (e: Exception) { // an unreadable timestamp in the database must not stop a sync
        return null
    }
    if (expected == then) return null
    return "the phone's time zone is not the one of this ring's previous sync (${utcOffsetText(then)} then, " +
        "${utcOffsetText(expected)} for the same moment now). The days the ring still holds from before the " +
        "change are stored a second time under other times, so the daily totals of those days (steps, " +
        "calories, distance, reading counts) can come out doubled."
}

/** A stored UTC text as local wall-clock time in [zone]; null when unreadable. */
internal fun utcTextToLocal(text: String, zone: ZoneId): LocalDateTime? = try {
    UtcTime.parse(text).atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime().toKotlinLocalDateTime()
} catch (e: Exception) {
    null
}

/**
 * `dsl` (days since the last sync) from the stored sync_state rows: whole local days since
 * the newer of the last successful REGULAR and FULL. Null when there is none.
 */
fun daysSinceLastSync(extra: RingExtraStore?, deviceId: Long, nowLocal: LocalDateTime, zone: ZoneId): Int? {
    if (extra == null) return null
    fun last(mode: SyncMode) = extra.syncState(deviceId, mode.stateKind())?.let { utcTextToLocal(it.lastOkUtc, zone) }
    return daysSinceLastSync(nowLocal, last(SyncMode.REGULAR), last(SyncMode.FULL))
}

/** The factory state a ring reports after a reset. */
private object FactoryState {
    const val HR_INTERVAL = 30
    fun goals(g: Goals) = g.steps == 5000 && g.calories == 300000 && g.distanceM == 3000
    fun profile(p: Profile) = p.timeFormat == 0 && p.units == 0 && p.sex == 0 && p.age == 30 &&
        p.heightCm == 170 && p.weightKg == 65
}

private fun settingJson(s: SettingState): String =
    "{\"enabled\":${s.enabled},\"interval\":${s.intervalMinutes ?: "null"}}"

private fun desiredSettingJson(enabled: Boolean, interval: Int?): String =
    "{\"enabled\":$enabled,\"interval\":${interval ?: "null"}}"

private fun goalsJson(g: Goals): String =
    "{\"steps\":${g.steps},\"calories\":${g.calories},\"distance_m\":${g.distanceM}," +
        "\"sport_min\":${g.sportMinutes},\"sleep_min\":${g.sleepMinutes}}"

private fun profileJson(p: Profile): String =
    "{\"time_format\":${p.timeFormat},\"units\":${p.units},\"sex\":${p.sex},\"age\":${p.age}," +
        "\"height_cm\":${p.heightCm},\"weight_kg\":${p.weightKg}}"

private fun tapJson(t: TapModeState): String = "{\"mode\":${t.mode},\"sensitivity\":${t.sensitivity}}"

/** The fields of a profile that the ring stores (rawHex differs between a read and a desired value). */
private fun Profile.sameAs(o: Profile): Boolean =
    timeFormat == o.timeFormat && units == o.units && sex == o.sex && age == o.age && heightCm == o.heightCm &&
        weightKg == o.weightKg

/** Goals to write: the minute goals cannot be read back; missing ones get the firmware defaults. */
internal fun goalsToWrite(g: Goals): Goals = g.copy(
    sportMinutes = if (g.sportMinutes > 0) g.sportMinutes else Protocol.GOAL_SPORT_MINUTES_DEFAULT,
    sleepMinutes = if (g.sleepMinutes > 0) g.sleepMinutes else Protocol.GOAL_SLEEP_MINUTES_DEFAULT,
)

/** One attempt at a 16-byte history request: the packet and a fresh collector for its reply. */
private class Attempt(val packet: ByteArray, val make: () -> HistoryCollector)

/** One attempt at a DE5B request. [makeIsLast] gives a fresh end-marker rule per attempt. */
private class BigAttempt(
    val request: ByteArray,
    val accept: Set<Int>,
    val makeIsLast: () -> (ByteArray) -> Boolean,
)

/** How one DE5B request ended. */
private enum class BigEnd { DATA, NO_RECORD, STATUS, FAILED }

private class BigOutcome(val end: BigEnd, val frames: List<ByteArray>, val status: Int? = null, val why: String? = null)

private fun frameType(f: ByteArray): Int = if (f.size >= 2) f[1].toInt() and 0xFF else -1

private fun h2(v: Int): String = (v and 0xFF).toString(16).padStart(2, '0')

/**
 * Sync stored history from a started [RingConnection] into the store.
 *
 * [extra]: the extra tables (device info, settings log, workouts, sync_state, ...); null
 * leaves out everything that only they can hold (identity, raw sleep records, workouts,
 * settings log). [desired]: the settings the ring should hold; null writes nothing.
 * [useFastLink]: send `c3 01` for a FULL sync (the caller has checked that the connection
 * is not held for gestures or live data and that the user's flag is on).
 * [now]: LOCAL wall-clock time, also written to the ring clock. [zone]: converts local
 * times to UTC. The mode is run as given; [resolveMode] / [nextSyncDecision] choose it.
 *
 * Returns the report. If the sync is cut short (the ring disconnects, a write fails) the
 * report's [SyncReport.aborted] says why and the run is stamped "aborted: ..."; what was
 * stored before is kept and sync_state is not advanced. Only coroutine cancellation is
 * re-thrown (after the same bookkeeping).
 *
 * [leftForeground]: asked once at the end; true if the app was in the background at any
 * time during the sync. The report then gets a note and the run is stamped [BACKGROUND_NOTE].
 *
 * [storeContext]: where each store call runs (the app: Dispatchers.IO, so the main thread is
 * never blocked on the store lock). The ring conversation stays on the caller's thread.
 */
suspend fun syncAll(
    session: RingConnection,
    store: RingStore,
    extra: RingExtraStore?,
    now: LocalDateTime,
    zone: ZoneId,
    mode: SyncMode,
    desired: DesiredRingSettings?,
    useFastLink: Boolean = false,
    progress: ((String) -> Unit)? = null,
    timeouts: SyncTimeouts = SyncTimeouts(),
    timeSource: TimeSource = TimeSource.Monotonic,
    onReport: ((SyncReport) -> Unit)? = null,
    leftForeground: () -> Boolean = { false },
    storeContext: CoroutineContext = EmptyCoroutineContext,
): SyncReport = SyncRun(
    session, store, extra, now, zone, mode, desired, useFastLink, progress, timeouts, timeSource, onReport,
    leftForeground, daysOverride = null, todayOverride = null, storeContext = storeContext,
).run()

/**
 * The sync of the first app versions, kept for RingController until it switches to
 * [syncAll]: a REGULAR sync with D = [days], no extra store, no desired settings.
 * The timeouts keep their old meaning ([timeoutMs] / [idleTimeoutMs] for every multi-packet
 * reply, [bigDataFirstTimeoutMs] for the first big-data frame).
 */
suspend fun syncRing(
    session: RingConnection,
    store: RingStore,
    now: LocalDateTime,
    zone: ZoneId,
    days: Int = DEFAULT_SYNC_DAYS,
    today: LocalDate = now.date,
    progress: ((String) -> Unit)? = null,
    timeoutMs: Long = 30_000,
    idleTimeoutMs: Long = 8_000,
    retryPauseMs: Long = 1_000,
    bigDataFirstTimeoutMs: Long = BIGDATA_FIRST_TIMEOUT_MS,
    timeSource: TimeSource = TimeSource.Monotonic,
    onReport: ((SyncReport) -> Unit)? = null,
    leftForeground: () -> Boolean = { false },
): SyncReport {
    require(days in 0..MAX_ACTIVITY_DAYS_AGO) { "days must be 0..$MAX_ACTIVITY_DAYS_AGO, got $days" }
    val timeouts = SyncTimeouts(
        v1MultiTotalMs = timeoutMs,
        v1MultiIdleMs = idleTimeoutMs,
        de5bTotalMs = timeoutMs,
        de5bFirstMs = minOf(bigDataFirstTimeoutMs, timeoutMs),
        retryPauseMs = retryPauseMs,
    )
    return SyncRun(
        session, store, null, now, zone, SyncMode.REGULAR, null, false, progress, timeouts, timeSource, onReport,
        leftForeground, daysOverride = days, todayOverride = today,
    ).run()
}

/** What a push-driven fetch asks for. */
enum class FetchKind { HR_TODAY, ACTIVITY_TODAY, SPO2_TODAY, WORKOUTS }

/**
 * One push-driven fetch: a QUICK sub-step under its own
 * sync run, so its packets carry a run id. The caller runs it through
 * `activities.exclusive`, only when the ring is idle.
 *  - HR_TODAY: `15` today (local noon);
 *  - ACTIVITY_TODAY: `12 00` (also `12 01` from 00:00 to 00:10), `43` when big data is off;
 *  - SPO2_TODAY: `2a 00`;
 *  - WORKOUTS: `41 since newest`, then `43` for each workout without HR.
 * [storeContext]: as for [syncAll].
 */
suspend fun runFetch(
    session: RingConnection,
    store: RingStore,
    extra: RingExtraStore,
    kind: FetchKind,
    now: LocalDateTime,
    zone: ZoneId,
    timeouts: SyncTimeouts = SyncTimeouts(),
    timeSource: TimeSource = TimeSource.Monotonic,
    storeContext: CoroutineContext = EmptyCoroutineContext,
): SyncReport = SyncRun(
    session, store, extra, now, zone, SyncMode.QUICK, null, false, null, timeouts, timeSource, null, { false },
    daysOverride = null, todayOverride = null, fetch = kind, storeContext = storeContext,
).run()

/** One sync run: the state shared by its steps. */
private class SyncRun(
    val session: RingConnection,
    val store: RingStore,
    val extra: RingExtraStore?,
    val now: LocalDateTime,
    val zone: ZoneId,
    val mode: SyncMode,
    val desired: DesiredRingSettings?,
    val useFastLink: Boolean,
    val progress: ((String) -> Unit)?,
    val timeouts: SyncTimeouts,
    val timeSource: TimeSource,
    val onReport: ((SyncReport) -> Unit)?,
    val leftForeground: () -> Boolean,
    val daysOverride: Int?,
    val todayOverride: LocalDate?,
    val fetch: FetchKind? = null,
    val storeContext: CoroutineContext = EmptyCoroutineContext,
) {
    private lateinit var started: TimeMark
    private var stage = "start"
    lateinit var report: SyncReport
    private var deviceId = 0L
    private var runId = 0L
    private var dsl: Int? = null

    /** Day 0 and the "now" the decoders use; moved by the midnight redo (step 13). */
    private var today: LocalDate = todayOverride ?: now.date
    private var nowRef: LocalDateTime = now

    /** The local date the current pass started on. */
    private var passDate: LocalDate = now.date

    /** Cursor types that were skipped or not (fully) answered in this run. */
    private val incompleteTypes = mutableSetOf<String>()

    /**
     * Firmware 1.0 (v0.11): which firmware wrote each stored time, for the decoders. Read once after the identity
     * basics; ALL_OLD (the old decoders, unchanged) for a ring that never showed 1.0.
     */
    private var fwTimeline: FirmwareTimeline = FirmwareTimeline.ALL_OLD

    /** The era of a local slot time; null when every time is OLD (the decoders then run exactly as before). */
    private val eraAt: ((LocalDateTime) -> FwEra)?
        get() = fwTimeline.takeIf { it.anyNew }?.let { tl -> { local -> FirmwareEras.eraOfLocal(tl, local, zone) } }

    private val v1At: ((LocalDateTime) -> Boolean)?
        get() = eraAt?.let { era -> { local -> era(local) == FwEra.V1 } }

    /** Commands known only from the RT09CR2 analysis go only to that family. */
    private val verifiedFamily: Boolean get() = Protocol.isVerifiedFirmwareFamily(session.hardware)

    /** One store call, run on [storeContext] (see [storeCall]). The ring is never touched inside it. */
    private suspend fun <T> db(block: () -> T): T = storeCall(storeContext, block)

    private fun incomplete(name: String) {
        incompleteTypes += name
    }

    private fun say(text: String) {
        stage = text
        progress?.invoke(text)
    }

    /** Local wall-clock time now: the start time plus what has elapsed. */
    private fun localNow(): LocalDateTime =
        now.toJavaLocalDateTime().plusNanos(started.elapsedNow().inWholeNanoseconds).toKotlinLocalDateTime()

    /** True once the local date is no longer the one this pass started on. */
    private fun dateChanged(): Boolean = localNow().date != passDate

    private fun tUtc(): String = UtcTime.localToUtc(localNow(), zone).first

    private fun type(name: String): TypeReport = report.types.getValue(name)

    private fun dayOf(daysAgo: Int): LocalDate = today.minus(daysAgo, DateTimeUnit.DAY)
    private fun dayLabel(daysAgo: Int): String = "${dayOf(daysAgo)} ($daysAgo days ago)"

    private fun stored(tr: TypeReport, stats: UpsertStats, count: Int) {
        tr.samples += count
        tr.new += stats.new
        tr.changed += stats.changed
        tr.unchanged += stats.unchanged
        if (stats.collided > 0) {
            tr.warnings.add(
                "${stats.collided} samples fall on the same UTC time as another one (clock-change hour); " +
                    "the first was kept"
            )
        }
    }

    suspend fun run(): SyncReport {
        started = timeSource.markNow()
        val address = session.address
        val name = session.name
        val model = session.model
        val hardware = session.hardware
        val firmware = session.firmware
        deviceId = db { store.upsertDevice(address, name, model, hardware, firmware) }
        dsl = if (daysOverride != null) maxOf(0, daysOverride - 1) else db { daysSinceLastSync(extra, deviceId, now, zone) }
        val depth = daysOverride ?: dayDepth(mode, dsl)
        val offsetMin = zone.rules.getOffset(now.toJavaLocalDateTime()).totalSeconds / 60
        runId = db { store.startSync(deviceId, offsetMin) }
        report = SyncReport(
            session.address, session.name, session.model, session.hardware, session.firmware,
            deviceId, runId, today, depth, mode,
        )
        db { zoneChangeNote(store, deviceId, runId, zone) }?.let { report.notes.add(it) }
        onReport?.invoke(report)

        val previousHook = session.onRaw
        session.onRaw = { direction, char, data -> store.addRaw(deviceId, runId, direction, char, data) }
        var note: String? = null
        var fastSent = false
        try {
            // A push-driven fetch reuses the big-data gate of the connection; it sets the
            // clock only when no `2f` has been seen yet on this link.
            if (fetch == null || session.payloadSize == null) {
                say("setting the ring clock")
                report.capabilities = session.setTimeAndCheckBulk(now)
            }
            report.bulkOk = session.bulkOk
            report.payloadSize = session.payloadSize
            if (!session.bulkOk) report.skippedDe5bReason = "DE5B skipped: ${session.bulkProblem ?: "unknown reason"}"
            recordIdentityBasics()
            readFirmwareTimeline()

            if (fetch != null) {
                runFetchSteps(fetch)
            } else {
                if (mode == SyncMode.FULL && useFastLink && verifiedFamily) {
                    // Set first: if the settle wait is cancelled after c3 01 left, c3 02 still follows.
                    fastSent = true
                    report.fastLink = true
                    session.linkSpeed(true)
                }
                mainPass(depth)
                midnightRedo()
            }
            applyFirmwareRules()
        } catch (e: Exception) {
            val detail = e.message.orEmpty()
            val kind = e.javaClass.simpleName
            report.aborted = kind + (if (detail.isNotEmpty()) ": $detail" else "") + " (during: $stage)"
            note = "aborted: ${report.aborted}"
            if (e is CancellationException) {
                finish(previousHook, note, fastSent)
                throw e
            }
        }
        finish(previousHook, note, fastSent)
        return report
    }

    private suspend fun finish(previousHook: ((String, String, ByteArray) -> Unit)?, noteIn: String?, fastSent: Boolean) {
        var note = noteIn
        if (fastSent && !session.isDisconnected) {
            withContext(NonCancellable) {
                try {
                    session.linkSpeed(false)
                } catch (e: Exception) {
                    report.notes.add("could not send c3 02 (normal link speed): ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
        session.onRaw = previousHook
        if (leftForeground()) {
            report.notes.add(
                "the app was in the background during part of this sync. Android may have paused it, so " +
                    "\"no answer\" lines and skipped days above may be wrong. Run sync again and keep the app open."
            )
            if (note == null) note = BACKGROUND_NOTE
        }
        val missing = incompleteTypes.filter { it in CURSOR_TYPES }.sorted()
        if (report.aborted == null && fetch == null && missing.isNotEmpty()) {
            report.notes.add(
                "not every day was fetched (${missing.joinToString(", ")}); the sync time was not advanced, " +
                    "so the next sync asks the same days again"
            )
        }
        if (report.aborted == null && fetch == null && missing.isEmpty() && !leftForeground()) {
            try {
                db { extra?.setSyncState(deviceId, mode.stateKind(), UtcTime.localToUtc(now, zone).first, null) }
                report.syncTimeAdvanced = extra != null
            } catch (e: Exception) {
                report.notes.add("could not store the sync time: ${e.message ?: e.javaClass.simpleName}")
            }
        }
        val finalNote = note
        db { store.finishSync(runId, finalNote) }
    }

    // -------------------------------------------------------------- the passes

    private suspend fun mainPass(depth: Int) {
        if (mode != SyncMode.QUICK) identityStep()
        val reads = if (extra != null || desired != null) settingsRead() else null
        if (mode != SyncMode.QUICK && reads != null) settingsWrite(reads)
        todayStep()
        if (mode != SyncMode.QUICK) spo2Step(0xFF)
        sleepStep(sleepDays(mode, dsl))
        if (extra != null) sleepRecordStep(sleepRecordDays(mode))
        if (mode != SyncMode.QUICK) temperatureStep(temperatureDays(mode, dsl))
        if (mode != SyncMode.QUICK && extra != null) {
            workoutsStep(if (mode == SyncMode.FULL) 0L else db { extra.newestWorkoutStartRaw(deviceId) } ?: 0L)
        }
        activityStep(0..depth)
        hrStep(0..depth)
        stressStep(0..depth)
        hrvStep(0..depth)
    }

    /** Step 13: the local date changed during the sync. Fetch today and yesterday again under the new date. */
    private suspend fun midnightRedo() {
        val current = localNow()
        if (current.date == passDate) return
        report.notes.add(
            "the date changed during the sync (now ${current.date}); today and yesterday were fetched again"
        )
        today = current.date
        nowRef = current
        passDate = current.date
        todayStep()
        sleepStep(1)
        activityStep(0..1)
        hrStep(0..1)
        stressStep(0..1)
        hrvStep(0..1)
    }

    private suspend fun runFetchSteps(kind: FetchKind) {
        when (kind) {
            FetchKind.HR_TODAY -> hrStep(0..0)
            FetchKind.ACTIVITY_TODAY -> {
                val t = localNow().time
                val early = t.hour == 0 && t.minute < 10
                activityStep(if (early) 0..1 else 0..0)
            }
            FetchKind.SPO2_TODAY -> spo2Step(0)
            FetchKind.WORKOUTS -> workoutsStep(db { extra?.newestWorkoutStartRaw(deviceId) } ?: 0L)
        }
    }

    // --------------------------------------------------------------- identity

    /** dis_hw / dis_fw / caps_01 / payload_2f: no ring traffic, change-only rows. */
    private suspend fun recordIdentityBasics() {
        val x = extra ?: return
        val t = tUtc()
        // Read on this thread: the connection's state is not touched from the store's thread.
        val hardware = session.hardware
        val caps = report.capabilities
        val payload = session.payloadSize
        val fw = session.firmware
        try {
            db {
                // Firmware 1.0 boundary (v0.11): the DIS string this run read, in the run's own row. Only a
                // run with it proves which firmware ran at its start; a run without it (DIS read failed) proves nothing.
                fw?.let { x.recordRunFirmware(deviceId, runId, it) }
                hardware?.let { x.recordDeviceInfo(deviceId, t, "dis_hw", it, null) }
                // Firmware 1.0 boundary (v0.11): the DIS string at the start of every sync of a ring that runs, or once
                // ran, 1.0. Change-only; an old ring's database gets no such row.
                if (fw != null && (FirmwareRules.isV1(fw) || x.latestDeviceInfo(deviceId, FirmwareEras.KIND_FW_SEEN) != null)) {
                    x.recordDeviceInfo(deviceId, t, FirmwareEras.KIND_FW_SEEN, fw, null)
                }
                caps?.let { x.recordDeviceInfo(deviceId, t, "caps_01", it.rawHex, it.rawHex) }
                payload?.let { x.recordDeviceInfo(deviceId, t, "payload_2f", it.toString(), null) }
            }
        } catch (e: Exception) {
            type("identity").warnings.add("could not store device info: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * The firmware timeline of this ring (firmware 1.0 rules by sample time). With no extra store, only this sync's
     * own DIS string is known: then a 1.0 ring's older history counts as UNKNOWN.
     */
    private suspend fun readFirmwareTimeline() {
        val fw = session.firmware
        val t = tUtc()
        try {
            val x = extra
            fwTimeline = if (x != null) {
                db { FirmwareEras.timeline(x, deviceId, fw, t) }
            } else {
                FirmwareEras.timeline(object : FirmwareHistoryReader {}, deviceId, fw, t)
            }
        } catch (e: Exception) {
            report.notes.add("could not read the firmware history: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** After the steps: stored rows of 1.0 times (also those an older app version stored) get the 1.0 rules. */
    private suspend fun applyFirmwareRules() {
        val x = extra ?: return
        if (!fwTimeline.anyNew) return
        try {
            val n = db { x.applyFirmwareRules(deviceId) }
            if (n > 0) report.notes.add("firmware 1.0 rules applied to $n stored rows")
        } catch (e: Exception) {
            report.notes.add("could not apply the firmware 1.0 rules: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Step I: only on the first sync of this ring or when the DIS firmware string changed. */
    private suspend fun identityStep() {
        val x = extra ?: return
        val tr = type("identity")
        if (!verifiedFamily) {
            tr.warnings.add("not requested: firmware family not verified (hardware ${session.hardware ?: "unknown"})")
            return
        }
        val previousFw = db { x.latestDeviceInfo(deviceId, "dis_fw") }
        val fw = session.firmware
        if (previousFw != null && previousFw == fw) return
        // dis_fw is written only once every part of the step was answered (below), so a
        // part that failed is asked again at the next sync on this firmware.
        var allAnswered = true

        say("identity: firmware version")
        tr.requested++
        val version = session.firmwareVersion(timeouts.v1MultiTotalMs, timeouts.v1MultiIdleMs)
        if (version != null) {
            tr.answered++
            db { x.recordDeviceInfo(deviceId, tUtc(), "fw_93", version, null) }
        } else {
            tr.warnings.add("93 (firmware version): no answer")
            allAnswered = false
        }

        say("identity: model")
        tr.requested++
        val model = session.modelString(timeouts.v1SingleMs)
        if (model != null) {
            tr.answered++
            db { x.recordDeviceInfo(deviceId, tUtc(), "model_9e", model, null) }
        } else {
            tr.warnings.add("9e (model): no answer")
            allAnswered = false
        }

        say("identity: features")
        tr.requested++
        val features = session.features(timeouts.v1SingleMs)
        if (features != null) {
            tr.answered++
            val hex = Protocol.toHex(features)
            db { x.recordDeviceInfo(deviceId, tUtc(), "features_3c", hex, hex) }
        } else {
            tr.warnings.add("3c (features): no answer")
            allAnswered = false
        }

        if (!session.bulkOk) {
            tr.warnings.add("5a (identity strings) not requested: ${report.skippedDe5bReason}")
            return
        }
        for (sub in listOf(0x01, 0x03)) {
            val req = Protocol.identityRequest(sub)
            val out = bigRequest(tr, "5a ${h2(sub)}", listOf(single(req, Protocol.BIGDATA_TYPE_IDENTITY)), day = null)
            if (out.end == BigEnd.FAILED) allAnswered = false
            if (out.end != BigEnd.DATA) continue
            val frame = out.frames.last()
            val fields = decodeIdentity(frame, tr.warnings)
            val value = fields.toSortedMap().entries.joinToString(";") { "${it.key}=${it.value}" }
            db { x.recordDeviceInfo(deviceId, tUtc(), "ident_5a${h2(sub)}", value, Protocol.toHex(frame)) }
            tr.samples += fields.size
        }
        if (allAnswered && fw != null) db { x.recordDeviceInfo(deviceId, tUtc(), "dis_fw", fw, null) }
    }

    // --------------------------------------------------------------- settings

    private class Reads(
        val settings: Map<SettingKind, SettingState?>,
        val goals: Goals?,
        val profile: Profile?,
        val tap: TapModeState?,
        val temperatureCapable: Boolean,
    )

    private val temperatureCapable: Boolean
        get() = report.capabilities?.supportsTemperature == true || session.model == "R09"

    /** Log one settings_log row; in QUICK mode only when the value differs from the last one logged. */
    private suspend fun logSetting(kind: String, action: String, json: String, rawHex: String?) {
        val x = extra ?: return
        try {
            val key = META_SETTING_PREFIX + kind
            db {
                if (!(action == "read" && mode == SyncMode.QUICK && x.meta(key) == json)) {
                    x.logSettingSnapshot(deviceId, tUtc(), kind, action, json, rawHex)
                    if (action != "write") x.setMeta(key, json)
                }
            }
        } catch (e: Exception) {
            type("settings").warnings.add("could not log $kind: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Step 1: read every setting; each read is logged. */
    private suspend fun settingsRead(): Reads {
        val tr = type("settings")
        val kinds = mutableListOf(SettingKind.HR, SettingKind.SPO2, SettingKind.STRESS, SettingKind.HRV)
        val capable = temperatureCapable
        if (capable) kinds.add(SettingKind.TEMPERATURE)
        val settings = LinkedHashMap<SettingKind, SettingState?>()
        for (kind in kinds) {
            say("settings: read ${kind.key}")
            tr.requested++
            val s = session.readSetting(kind, timeouts.v1SingleMs)
            settings[kind] = s
            if (s == null) {
                tr.warnings.add("${kind.key}: no answer to the read")
            } else {
                tr.answered++
                logSetting(kind.key, "read", settingJson(s), s.rawHex)
            }
        }
        say("settings: read goals")
        tr.requested++
        val goals = session.readGoals(timeouts.v1SingleMs)
        if (goals == null) tr.warnings.add("goals: no answer to the read") else {
            tr.answered++
            logSetting("goals", "read", goalsJson(goals), goals.rawHex)
        }
        var profile: Profile? = null
        var tap: TapModeState? = null
        if (!verifiedFamily) {
            tr.warnings.add("profile / tap mode: not requested: firmware family not verified")
        } else {
            say("settings: read profile")
            tr.requested++
            profile = session.readProfile(timeouts.v1SingleMs)
            if (profile == null) tr.warnings.add("profile: no answer to the read") else {
                tr.answered++
                logSetting("profile", "read", profileJson(profile), profile.rawHex)
            }
            say("settings: read tap mode")
            tr.requested++
            tap = session.readTapMode(timeouts.v1SingleMs)
            if (tap == null) tr.warnings.add("tap mode: no answer to the read") else {
                tr.answered++
                logSetting("tap_mode", "read", tapJson(tap), tap.rawHex)
            }
        }
        return Reads(settings, goals, profile, tap, capable)
    }

    /** True when the desired monitor state of [kind] differs from what was read. */
    private fun settingDiffers(kind: SettingKind, read: SettingState?, d: DesiredRingSettings): Boolean {
        val (on, interval) = desiredOf(kind, d)
        if (read == null) return true
        if (read.enabled != on) return true
        return kind == SettingKind.HR && on && read.intervalMinutes != interval
    }

    private fun desiredOf(kind: SettingKind, d: DesiredRingSettings): Pair<Boolean, Int?> = when (kind) {
        SettingKind.HR -> d.hrEnabled to d.hrInterval
        SettingKind.SPO2 -> d.spo2 to null
        SettingKind.STRESS -> d.stress to null
        SettingKind.HRV -> d.hrv to null
        SettingKind.TEMPERATURE -> d.temperature to null
    }

    /** Step 2: write what differs from the desired state, then read it back. */
    private suspend fun settingsWrite(reads: Reads) {
        val d = desired ?: return
        val tr = type("settings")

        // Step 2: write only when desired != read. A read that got no
        // answer is not "different": nothing is written blind (a reset still writes, below).
        val unread = reads.settings.keys.filter { reads.settings[it] == null }
        val differing = reads.settings.keys.filter { reads.settings[it] != null && settingDiffers(it, reads.settings[it], d) }
        val goalsWanted = if (!verifiedFamily) null else d.goals?.let { g ->
            val r = reads.goals ?: return@let null
            if (r.steps != g.steps || r.calories != g.calories || r.distanceM != g.distanceM) goalsToWrite(g) else null
        }
        val profileWanted = if (!verifiedFamily) null else d.profile?.let { p ->
            val r = reads.profile ?: return@let null
            if (r.sameAs(p)) null else p
        }
        if (differing.isEmpty() && goalsWanted == null && profileWanted == null) {
            unread.forEach { tr.warnings.add("${it.key}: not written: the read got no answer") }
            return
        }

        // Reset detection: everything reads like the factory state while the desired state differs.
        val monitorsOff = reads.settings.isNotEmpty() && reads.settings.values.all { it != null && !it.enabled }
        val hr = reads.settings[SettingKind.HR]
        val looksReset = monitorsOff && hr?.intervalMinutes == FactoryState.HR_INTERVAL &&
            reads.goals?.let { FactoryState.goals(it) } == true && reads.profile?.let { FactoryState.profile(it) } == true
        val toWrite = if (looksReset) reads.settings.keys.filter { settingDiffers(it, reads.settings[it], d) } else {
            unread.forEach { tr.warnings.add("${it.key}: not written: the read got no answer") }
            differing
        }
        if (looksReset) {
            report.ringResetSuspected = true
            val t = tUtc()
            extra?.let { x ->
                try {
                    db {
                        x.setMeta(META_LAST_RESET_SUSPECTED, t)
                        x.addGestureEvent(
                            GestureEventRow(
                                deviceId = deviceId, tUtc = t, kind = "system", rawHex = null, gesture = null,
                                foregroundPkg = null, actionId = null, transport = null,
                                result = "note:ring_reset_suspected", latencyMs = null,
                            )
                        )
                    }
                } catch (e: Exception) {
                    tr.warnings.add("could not record the suspected reset: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }

        for (kind in toWrite) {
            val (on, interval) = desiredOf(kind, d)
            say("settings: write ${kind.key}")
            tr.requested++
            val ok = try {
                session.writeSetting(kind, on, if (kind == SettingKind.HR) interval else null, timeouts.v1SingleMs)
            } catch (e: IllegalArgumentException) { // a desired value the allow-list refuses
                tr.warnings.add("${kind.key}: not written (${e.message})")
                continue
            }
            logSetting(kind.key, "write", desiredSettingJson(on, if (kind == SettingKind.HR) interval else null), null)
            if (!ok) {
                tr.warnings.add("${kind.key}: the write was not acknowledged")
                continue
            }
            tr.answered++
            report.settingsWritten.add(kind.key)
            val back = session.readSetting(kind, timeouts.v1SingleMs)
            if (back == null) tr.warnings.add("${kind.key}: no answer to the read-back") else {
                logSetting(kind.key, "readback", settingJson(back), back.rawHex)
                if (settingDiffers(kind, back, d)) tr.warnings.add("${kind.key}: the read-back differs from what was written")
            }
        }

        if (goalsWanted != null) {
            say("settings: write goals")
            tr.requested++
            val ok = try {
                session.writeGoals(goalsWanted, timeouts.v1SingleMs)
            } catch (e: IllegalArgumentException) {
                tr.warnings.add("goals: not written (${e.message})")
                null
            }
            if (ok != null) {
                logSetting("goals", "write", goalsJson(goalsWanted), null)
                if (!ok) tr.warnings.add("goals: the write was not acknowledged") else {
                    tr.answered++
                    report.settingsWritten.add("goals")
                    session.readGoals(timeouts.v1SingleMs)?.let { logSetting("goals", "readback", goalsJson(it), it.rawHex) }
                        ?: tr.warnings.add("goals: no answer to the read-back")
                }
            }
        }

        if (profileWanted != null) {
            say("settings: write profile")
            tr.requested++
            val ok = try {
                session.writeProfile(profileWanted, timeouts.v1SingleMs)
            } catch (e: IllegalArgumentException) {
                tr.warnings.add("profile: not written (${e.message})")
                null
            }
            if (ok != null) {
                logSetting("profile", "write", profileJson(profileWanted), null)
                if (!ok) tr.warnings.add("profile: the write was not acknowledged") else {
                    tr.answered++
                    report.settingsWritten.add("profile")
                    session.readProfile(timeouts.v1SingleMs)?.let { logSetting("profile", "readback", profileJson(it), it.rawHex) }
                        ?: tr.warnings.add("profile: no answer to the read-back")
                }
            }
        }
    }

    // ------------------------------------------------------------------ today

    /** Step 3: `48` today totals (only with the extra store: nowhere else to keep them). */
    private suspend fun todayStep() {
        if (extra == null) return
        val tr = type("today")
        if (!verifiedFamily) {
            tr.warnings.add("48 (today totals) not requested: firmware family not verified")
            return
        }
        say("today: totals")
        tr.requested++
        val totals = session.todayTotals(timeouts.v1SingleMs)
        if (totals == null) {
            tr.warnings.add("48 (today totals): no answer")
            return
        }
        tr.answered++
        tr.samples++
        val x = extra ?: return
        try {
            db { x.addTodayTotals(deviceId, tUtc(), localNow().date, "48", totals) }
            tr.new++
        } catch (e: Exception) {
            tr.warnings.add("could not store today totals: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // --------------------------------------------------------------- big data

    /** False (with a warning) when big data is off: the type waits for a later sync. */
    private fun bulkGate(tr: TypeReport): Boolean {
        if (session.bulkOk) return true
        tr.warnings.add("not requested: ${report.skippedDe5bReason ?: "DE5B skipped"}")
        incomplete(tr.name)
        return false
    }

    /** False (with a warning) when the date changed during this pass: "days ago" would mean another day. */
    private suspend fun relativeGate(tr: TypeReport, what: String): Boolean {
        awaitPastMidnightGuard()
        if (!dateChanged()) return true
        tr.warnings.add(DATE_CHANGED.format(Locale.ROOT, what))
        incomplete(tr.name)
        return false
    }

    /**
     * A relative-day request sent in the last seconds before midnight may be answered under
     * the ring's new day 0 and stored one day off. Inside [MIDNIGHT_GUARD_S] wait until just
     * after midnight: the date then reads as changed, the gate skips, and the midnight redo
     * fetches today and yesterday under the new date.
     */
    private suspend fun awaitPastMidnightGuard() {
        val t = localNow().time
        val toMidnight = 86_400L - t.toSecondOfDay()
        if (toMidnight in 1..MIDNIGHT_GUARD_S) delay(toMidnight * 1000L + 1_000L)
    }

    private fun single(request: ByteArray, type: Int): BigAttempt =
        BigAttempt(request, setOf(type)) { { true } }

    /**
     * One DE5B exchange, classified. A status-shaped frame (`bc <cmd> 01 00 <crc> <b>`)
     * for the request command is "no record" when b == 0 or b == [day] (the `12 d` /
     * `27 [00]` answers), else a status (1..3 = refused).
     */
    private suspend fun exchangeOnce(a: BigAttempt, day: Int?): BigOutcome {
        val command = frameType(a.request)
        val frames = session.bigDataExchange(
            a.request, a.accept, a.makeIsLast(), DE5B_MAX_FRAMES,
            timeouts.de5bTotalMs, timeouts.de5bIdleMs, timeouts.de5bFirstMs,
        )
        if (frames.isEmpty()) return BigOutcome(BigEnd.FAILED, frames, why = "no answer")
        val last = frames.last()
        if (dev.ringlab.app.ble.isBigDataStatus(last, command)) {
            val b = last[Protocol.BIGDATA_HEADER_LEN].toInt() and 0xFF
            return if (b == 0 || b == day) BigOutcome(BigEnd.NO_RECORD, frames, b) else BigOutcome(BigEnd.STATUS, frames, b)
        }
        val bad = frames.count { !Protocol.bigDataCrcOk(it) }
        if (bad > 0) return BigOutcome(BigEnd.FAILED, frames, why = "CRC mismatch in $bad of ${frames.size} frames")
        if (!session.lastExchangeComplete) {
            return BigOutcome(BigEnd.FAILED, frames, why = "no end marker after ${frames.size} frames")
        }
        return BigOutcome(BigEnd.DATA, frames)
    }

    /**
     * One DE5B request with its retry plan: [plan][0] first; after a failure (nothing, a
     * CRC mismatch or no end marker) the next entry after [SyncTimeouts.retryPauseMs].
     * A status frame or "no record" ends it. Counts one request in [tr].
     */
    private suspend fun bigRequest(tr: TypeReport, label: String, plan: List<BigAttempt>, day: Int?): BigOutcome {
        say("${tr.name}: $label")
        tr.requested++
        var out = BigOutcome(BigEnd.FAILED, emptyList(), why = "not sent")
        for ((i, a) in plan.withIndex()) {
            if (i > 0) {
                delay(timeouts.retryPauseMs)
                say("${tr.name}: $label (retry $i: ${Protocol.toHex(a.request)})")
            }
            out = exchangeOnce(a, day)
            if (out.end != BigEnd.FAILED) {
                // A fallback with a smaller request (no naps, days = 1) does not cover every day asked.
                if (out.end == BigEnd.DATA && !a.request.contentEquals(plan[0].request)) incomplete(tr.name)
                break
            }
        }
        if (out.end == BigEnd.FAILED) incomplete(tr.name)
        when (out.end) {
            BigEnd.DATA, BigEnd.NO_RECORD -> tr.answered++
            BigEnd.STATUS -> {
                tr.answered++
                tr.warnings.add("$label: status ${out.status} from the ring; the type is skipped")
            }
            BigEnd.FAILED -> tr.warnings.add("$label: ${out.why}" + if (plan.size > 1) " (after ${plan.size} attempts)" else "")
        }
        return out
    }

    /** Step 4: `2a` SpO2 ([days]: 0xff = 3 days, 0 = today). */
    private suspend fun spo2Step(days: Int) {
        val tr = type("spo2")
        if (!bulkGate(tr) || !relativeGate(tr, "this data")) return
        val req = Protocol.spo2Request(days)
        val a = single(req, Protocol.BIGDATA_TYPE_SPO2)
        val out = bigRequest(tr, "2a ${h2(days)}", listOf(a, a), day = null)
        if (out.end != BigEnd.DATA) return
        for (frame in out.frames) {
            val samples = decodeSpo2(frame, today, tr.warnings, nowRef)
            stored(tr, db { store.addSamples(deviceId, runId, samples, zone) }, samples.size)
        }
    }

    /**
     * Step 5: `27` sleep with naps ([days]; 0xff = 7 nights). Plan: with naps twice, then
     * the legacy form without naps, then without naps and days = 1.
     */
    private suspend fun sleepStep(days: Int) {
        val tr = type("sleep")
        if (!bulkGate(tr) || !relativeGate(tr, "this data")) return
        val endsOn27: () -> (ByteArray) -> Boolean = { { frameType(it) == Protocol.BIGDATA_TYPE_SLEEP } }
        val withNaps = BigAttempt(
            Protocol.sleepRequest(days, naps = true),
            setOf(Protocol.BIGDATA_TYPE_NAPS, Protocol.BIGDATA_TYPE_SLEEP), endsOn27,
        )
        val legacy = BigAttempt(Protocol.sleepRequest(days, naps = false), setOf(Protocol.BIGDATA_TYPE_SLEEP), endsOn27)
        // The naps form (27 .. 01) is known only from the RT09CR2 analysis.
        val plan = if (verifiedFamily) mutableListOf(withNaps, withNaps, legacy) else mutableListOf(legacy, legacy)
        if (days != 1) plan.add(BigAttempt(Protocol.sleepRequest(1, naps = false), setOf(Protocol.BIGDATA_TYPE_SLEEP), endsOn27))
        val out = bigRequest(tr, "27 ${h2(days)} (sleep${if (verifiedFamily) " + naps" else ""})", plan, day = null)
        // "No main sleep" ([00] 27 frame, status-shaped) can still follow a 3e naps frame: keep the naps.
        if (out.end != BigEnd.DATA && out.end != BigEnd.NO_RECORD) return
        val frames = if (out.end == BigEnd.NO_RECORD) {
            out.frames.filter { frameType(it) == Protocol.BIGDATA_TYPE_NAPS && Protocol.bigDataCrcOk(it) }
        } else {
            out.frames
        }
        if (frames.isEmpty()) return
        // The SLEEP SANITY RULE (core History.kt): a "night" from an unworn ring is not stored.
        val sessions = plausibleSleep(decodeSleepFrames(frames, today, tr.warnings, v1At), nowRef, tr.warnings)
        stored(tr, db { store.addSleep(deviceId, runId, sessions, zone) }, sessions.size)
    }

    /** Step 6: `11 d` raw sleep records, into the extra store. */
    private suspend fun sleepRecordStep(days: List<Int>) {
        if (days.isEmpty()) return
        val x = extra ?: return
        val tr = type("sleep_raw")
        if (!verifiedFamily) {
            tr.warnings.add("11 (sleep records) not requested: firmware family not verified")
            return
        }
        if (!bulkGate(tr)) return
        val records = mutableListOf<SleepRecord>()
        var failedInARow = 0
        for ((position, d) in days.withIndex()) {
            val left = days.size - position
            if (failedInARow >= SILENT_REQUESTS_BEFORE_SKIP) {
                tr.warnings.add("$failedInARow requests in a row got no usable answer; skipped the other $left")
                break
            }
            if (!relativeGate(tr, "$left requests")) break
            val a = single(Protocol.sleepRecordRequest(d), Protocol.BIGDATA_TYPE_SLEEP_RECORD)
            val out = bigRequest(tr, "11 ${h2(d)} ${dayLabel(d)}", listOf(a, a), day = null)
            when (out.end) {
                BigEnd.FAILED -> {
                    failedInARow++
                    continue
                }
                BigEnd.STATUS -> {
                    if (left > 1) tr.warnings.add("the other ${left - 1} requests were not sent")
                    break
                }
                BigEnd.NO_RECORD -> failedInARow = 0
                BigEnd.DATA -> {
                    failedInARow = 0
                    decodeSleepRecord(out.frames.last(), today, tr.warnings, v1At)?.let { r ->
                        // The SLEEP SANITY RULE applies here too (as on the 27 path).
                        val sessionOk = r.session?.let { plausibleSleep(listOf(it), nowRef, tr.warnings).isNotEmpty() } ?: true
                        if (sessionOk) records.add(r) else tr.warnings.add("11 ${h2(d)}: record not stored (implausible session)")
                    }
                }
            }
        }
        if (records.isEmpty()) return
        try {
            stored(tr, db { x.addSleepRecords(deviceId, runId, records, zone) }, records.size)
        } catch (e: Exception) {
            tr.warnings.add("could not store sleep records: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Step 7: `25` temperature ([days] 0..6); the last frame is the day-0 one. Retry once, then days = 1. */
    private suspend fun temperatureStep(days: Int) {
        val tr = type("temperature")
        if (!temperatureCapable) {
            tr.warnings.add("not requested: the ring does not report a temperature sensor")
            return
        }
        if (!bulkGate(tr) || !relativeGate(tr, "this data")) return
        val endsOnDay0: () -> (ByteArray) -> Boolean = {
            { f -> frameType(f) == Protocol.BIGDATA_TYPE_TEMPERATURE && f.size > Protocol.BIGDATA_HEADER_LEN && f[Protocol.BIGDATA_HEADER_LEN].toInt() == 0 }
        }
        val first = BigAttempt(Protocol.temperatureRequest(days), setOf(Protocol.BIGDATA_TYPE_TEMPERATURE), endsOnDay0)
        val plan = mutableListOf(first, first)
        if (days != 1) plan.add(BigAttempt(Protocol.temperatureRequest(1), setOf(Protocol.BIGDATA_TYPE_TEMPERATURE), endsOnDay0))
        val out = bigRequest(tr, "25 ${h2(days)}", plan, day = null)
        if (out.end != BigEnd.DATA) return
        val samples = decodeTemperatureFrames(out.frames, today, tr.warnings, nowRef, eraAt)
        stored(tr, db { store.addSamples(deviceId, runId, samples, zone) }, samples.size)
    }

    /** Step 8: `41 since`, then `43` for each workout whose HR series is not stored yet. */
    private suspend fun workoutsStep(since: Long) {
        val x = extra ?: return
        val tr = type("workouts")
        if (!verifiedFamily) {
            tr.warnings.add("41 (workouts) not requested: firmware family not verified")
            return
        }
        if (!bulkGate(tr)) return
        val a = BigAttempt(Protocol.workoutListRequest(since), setOf(Protocol.BIGDATA_TYPE_WORKOUTS)) {
            { frameType(it) == Protocol.BIGDATA_TYPE_WORKOUTS }
        }
        val out = bigRequest(tr, "41 since $since", listOf(a, a), day = null)
        if (out.end == BigEnd.DATA) {
            val workouts = out.frames.filter { frameType(it) == Protocol.BIGDATA_TYPE_WORKOUTS }
                .flatMap { decodeWorkouts(it, tr.warnings) }
            if (workouts.isNotEmpty()) {
                try {
                    stored(tr, db { x.addWorkouts(deviceId, runId, workouts, zone) }, workouts.size)
                } catch (e: Exception) {
                    tr.warnings.add("could not store workouts: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        } else if (out.end == BigEnd.STATUS) {
            return
        }

        val missing = try {
            db { x.workoutsWithoutHr(deviceId) }
        } catch (e: Exception) {
            tr.warnings.add("could not list workouts without HR: ${e.message ?: e.javaClass.simpleName}")
            return
        }
        for ((sportType, startRaw) in missing.take(WORKOUT_HR_PER_SYNC)) {
            if (sportType !in 1..238) {
                tr.warnings.add("workout $startRaw: sport type $sportType cannot be asked for its HR")
                continue
            }
            var assembler: WorkoutHrAssembler? = null
            val hrAttempt = BigAttempt(
                Protocol.workoutHrRequest(sportType, startRaw),
                setOf(Protocol.BIGDATA_TYPE_WORKOUT_HR_HEAD, Protocol.BIGDATA_TYPE_WORKOUT_HR_CHUNK),
            ) {
                val asm = WorkoutHrAssembler(sportType, startRaw)
                assembler = asm
                val rule: (ByteArray) -> Boolean = { f -> asm.feed(f) }
                rule
            }
            val hrOut = bigRequest(tr, "43 ${h2(sportType)} $startRaw", listOf(hrAttempt, hrAttempt), day = null)
            val asm = assembler
            asm?.warnings?.forEach { tr.warnings.add("43 $startRaw: $it") }
            val definitive = hrOut.end == BigEnd.STATUS || hrOut.end == BigEnd.NO_RECORD ||
                (hrOut.end == BigEnd.DATA && asm?.result == null)
            val hr = when {
                hrOut.end == BigEnd.DATA && asm?.result != null -> asm.result!!
                // Not found / invalid type / refused: store an empty series so it is not asked again.
                definitive -> WorkoutHr(startRaw, sportType, 0, emptyList())
                else -> continue // no answer: asked again next sync
            }
            try {
                val rows = db { x.addWorkoutHr(deviceId, hr, zone) }
                tr.samples++
                tr.new += if (rows > 0) 1 else 0
            } catch (e: Exception) {
                tr.warnings.add("could not store the HR of workout $startRaw: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** Step 9: `12 d` hourly activity; `43 d` (the 16-byte form) when big data is off. */
    private suspend fun activityStep(days: IntRange) {
        val tr = type("activity")
        val known43 = try {
            db { extra?.latestDeviceInfo(deviceId, INFO_ACTIVITY_SOURCE) } == "43"
        } catch (_: Exception) {
            false
        }
        if (!session.bulkOk || !verifiedFamily || known43) {
            activityBy43(days.toList())
            return
        }
        var failedInARow = 0
        val list = days.toList()
        for ((position, d) in list.withIndex()) {
            val left = list.size - position
            if (failedInARow >= SILENT_REQUESTS_BEFORE_SKIP) {
                tr.warnings.add("$failedInARow requests in a row got no usable answer; skipped the other $left")
                break
            }
            if (!relativeGate(tr, "$left requests")) break
            val a = single(Protocol.hourlyActivityRequest(d), Protocol.BIGDATA_TYPE_HOURLY)
            // "No record for that day" is a 1-byte payload equal to d, sent as a status frame.
            val out = bigRequest(tr, "12 ${h2(d)} ${dayLabel(d)}", listOf(a, a), day = d)
            when (out.end) {
                BigEnd.FAILED, BigEnd.STATUS -> {
                    // `12` is confirmed code but not seen on the air: use the proven `43 d` for
                    // this day and the rest, and remember it so later syncs start with `43`.
                    tr.warnings.add("12 did not work; the remaining $left days come from 43")
                    incompleteTypes -= tr.name
                    try {
                        db { extra?.recordDeviceInfo(deviceId, tUtc(), INFO_ACTIVITY_SOURCE, "43", null) }
                    } catch (_: Exception) {
                    }
                    activityBy43(list.drop(position))
                    return
                }
                BigEnd.NO_RECORD -> failedInARow = 0
                BigEnd.DATA -> {
                    failedInARow = 0
                    val samples = decodeHourly(out.frames.last(), today, nowRef, tr.warnings)
                    stored(tr, db { store.addSamples(deviceId, runId, samples, zone) }, samples.size)
                }
            }
        }
    }

    /** `43 d` (the 16-byte form): hourly activity when `12` is not used. */
    private suspend fun activityBy43(days: List<Int>) {
        collectDays(
            "activity",
            days.map { d ->
                val attempt = Attempt(Protocol.activityHistoryRequest(d)) { ActivityDayCollector(d, today, nowRef) }
                dayLabel(d) to listOf(attempt, attempt)
            },
            relativeDays = false, // 43 packets carry their own date
        )
    }

    // ------------------------------------------------------- 16-byte history

    /** Step 10: `15` at local noon of each day. */
    private suspend fun hrStep(days: IntRange) {
        collectDays(
            "hr",
            days.map { d ->
                val day = dayOf(d)
                val attempt = Attempt(Protocol.hrHistoryNoonRequest(day)) { HrDayCollector(day, nowRef) }
                dayLabel(d) to listOf(attempt, attempt)
            },
            relativeDays = false, // the request carries an absolute date
        )
    }

    /** Step 11: `37 d`. */
    private suspend fun stressStep(days: IntRange) {
        collectDays(
            "stress",
            days.map { d ->
                val attempt = Attempt(Protocol.stressHistoryRequest(d)) { StressDayCollector(d, today, nowRef) }
                dayLabel(d) to listOf(attempt, attempt)
            },
            relativeDays = true,
        )
    }

    /** Step 12: `39 d`. */
    private suspend fun hrvStep(days: IntRange) {
        collectDays(
            "hrv",
            days.filter { it <= MAX_HRV_DAYS_AGO }.map { d ->
                val attempt = Attempt(Protocol.hrvHistoryRequest(d)) { HrvDayCollector(d, today, nowRef) }
                dayLabel(d) to listOf(attempt, attempt)
            },
            relativeDays = true,
        )
    }

    /**
     * 16-byte history requests, one collector per request. [requests]: per day, a label and
     * the attempts; the second attempt, if any, is the single retry. [relativeDays]: the ring
     * dates the reply by "days ago" (see [dateChanged]).
     */
    private suspend fun collectDays(
        name: String,
        requests: List<Pair<String, List<Attempt>>>,
        relativeDays: Boolean,
        dropWarning: (String) -> Boolean = { false },
    ) {
        val tr = type(name)
        var silentInARow = 0
        var mayRetry = true
        for ((position, entry) in requests.withIndex()) {
            val (label, attempts) = entry
            val left = requests.size - position
            if (silentInARow >= SILENT_REQUESTS_BEFORE_SKIP) {
                tr.warnings.add("$silentInARow requests in a row got no answer; skipped the other $left")
                incomplete(name)
                break
            }
            if (relativeDays) awaitPastMidnightGuard()
            if (relativeDays && dateChanged()) {
                tr.warnings.add(DATE_CHANGED.format(Locale.ROOT, "$left requests"))
                incomplete(name)
                break
            }
            say("$name: $label")
            tr.requested++
            var collector: HistoryCollector? = null
            var refused = false
            var sent: ByteArray? = null
            for ((attempt, a) in attempts.withIndex()) {
                if (attempt > 0) {
                    // never send again what the ring just refused
                    if (!mayRetry || (refused && a.packet.contentEquals(sent))) break
                    mayRetry = false
                    delay(timeouts.retryPauseMs)
                    say("$name: $label (one retry)")
                }
                collector = a.make()
                sent = a.packet
                session.collect(a.packet, a.packet[0].toInt() and 0xFF, collector, timeouts.v1MultiTotalMs, timeouts.v1MultiIdleMs)
                refused = session.lastCollectRefused
                if (session.lastCollectPackets > 0) break
            }
            if (session.lastCollectPackets == 0) {
                if (refused) {
                    tr.answered++
                    var text = "$label: refused by the ring (error reply)"
                    if (left > 1) text += "; the other ${left - 1} requests were not sent"
                    tr.warnings.add(text)
                    break
                }
                silentInARow++
                mayRetry = false
                incomplete(name)
                tr.warnings.add("$label: no answer")
                continue
            }
            silentInARow = 0
            mayRetry = true
            tr.answered++
            val c = collector!!
            if (!c.done) {
                tr.warnings.add("$label: reply stopped early after ${session.lastCollectPackets} packets")
            }
            val samples = c.samples()
            c.warnings.filterNot(dropWarning).forEach { tr.warnings.add("$label: $it") }
            stored(tr, db { store.addSamples(deviceId, runId, samples, zone) }, samples.size)
        }
    }
}

/** Every DE5B type name of the report (the types skipped as a whole when big data is off). */
val DE5B_TYPE_NAMES: Set<String> get() = DE5B_TYPES
