package dev.ringlab.app.sync

import dev.ringlab.core.Goals
import dev.ringlab.core.Profile
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime

/*
 * The pure planning side of the sync. No Android
 * classes, no I/O: every function here is a decision over times and counts, so
 * the scheduler and the sync engine share one tested definition.
 */

/** How much one sync fetches. */
enum class SyncMode { QUICK, REGULAR, FULL }

/** The day depth of a FULL sync and the most any sync asks for: days 0..15. */
const val FULL_DAY_DEPTH = 15

/** The newest successful REGULAR / FULL older than this is a "first sync" again. */
const val FULL_AFTER_DAYS = 7

/** The not-connected foreground rule: a new REGULAR only when the last sync is older than this. */
const val FOREGROUND_MIN_GAP_MIN = 30L

/** Keep-connected mode: REGULAR every this many hours. */
const val REGULAR_EVERY_HOURS = 3L

/** sync_state kinds. */
fun SyncMode.stateKind(): String = name.lowercase()

/**
 * What the user (or "Enable all") wants the ring to hold.
 * Null fields of [goals] / [profile] mean "never write that". A null
 * DesiredRingSettings means the user never chose anything: nothing is written.
 */
data class DesiredRingSettings(
    val hrEnabled: Boolean,
    val hrInterval: Int,
    val spo2: Boolean,
    val stress: Boolean,
    val hrv: Boolean,
    val temperature: Boolean,
    val goals: Goals? = null,
    val profile: Profile? = null,
)

/** Every wait of one sync, as parameters so the tests can run on virtual time. */
data class SyncTimeouts(
    val v1SingleMs: Long = 3_000,
    val v1MultiTotalMs: Long = 10_000,
    val v1MultiIdleMs: Long = 3_000,
    val de5bTotalMs: Long = 30_000,
    val de5bIdleMs: Long = 5_000,
    val de5bFirstMs: Long = 10_000,
    /** Pause before the one retry of a request (16-byte and DE5B). */
    val retryPauseMs: Long = 1_000,
)

/**
 * `dsl`: whole local days since the newer of the last successful REGULAR and FULL
 * sync (calendar days: yesterday evening -> today morning is 1). Null ("unbounded")
 * when neither exists. A last sync in the future (clock change) counts as 0.
 */
fun daysSinceLastSync(nowLocal: LocalDateTime, lastRegularOk: LocalDateTime?, lastFullOk: LocalDateTime?): Int? {
    val last = listOfNotNull(lastRegularOk, lastFullOk).maxOrNull() ?: return null
    return maxOf(0, last.date.daysUntil(nowLocal.date))
}

/**
 * The mode to run when [requested] is asked for: a REGULAR becomes FULL on the first
 * sync and when the last one is more than [FULL_AFTER_DAYS] days old. QUICK and FULL
 * are run as asked.
 */
fun resolveMode(requested: SyncMode, dsl: Int?): SyncMode =
    if (requested == SyncMode.REGULAR && (dsl == null || dsl > FULL_AFTER_DAYS)) SyncMode.FULL else requested

/** `D`, the day depth of the per-day types (activity, HR, stress, HRV): FULL 15, REGULAR clamp(dsl + 1, 1, 15), QUICK 1. */
fun dayDepth(mode: SyncMode, dsl: Int?): Int = when (mode) {
    SyncMode.FULL -> FULL_DAY_DEPTH
    SyncMode.QUICK -> 1
    SyncMode.REGULAR -> ((dsl ?: FULL_DAY_DEPTH) + 1).coerceIn(1, FULL_DAY_DEPTH)
}

/** The `days` byte of `27` (sleep + naps): FULL 0xff (everything), REGULAR min(6, dsl + 1), QUICK 1. */
fun sleepDays(mode: SyncMode, dsl: Int?): Int = when (mode) {
    SyncMode.FULL -> 0xFF
    SyncMode.QUICK -> 1
    SyncMode.REGULAR -> minOf(6, (dsl ?: 6) + 1)
}

/** The `days` byte of `25` (temperature; never 7 or 0xff): FULL 6, REGULAR min(6, dsl + 1), QUICK 1. */
fun temperatureDays(mode: SyncMode, dsl: Int?): Int = when (mode) {
    SyncMode.FULL -> 6
    SyncMode.QUICK -> 1
    SyncMode.REGULAR -> minOf(6, (dsl ?: 6) + 1)
}

/** The `11 d` days of one sync: FULL 0..15, REGULAR day 0, QUICK none. */
fun sleepRecordDays(mode: SyncMode): List<Int> = when (mode) {
    SyncMode.FULL -> (0..FULL_DAY_DEPTH).toList()
    SyncMode.REGULAR -> listOf(0)
    SyncMode.QUICK -> emptyList()
}

/**
 * What is lost at the next midnight when [dsl] days have passed without a sync.
 * Unbounded (null) puts everything at risk.
 */
fun dataAtRisk(dsl: Int?): List<String> {
    val d = dsl ?: Int.MAX_VALUE
    val out = mutableListOf<String>()
    if (d >= 2) out.add("SpO2")
    if (d >= 6) out.addAll(listOf("naps", "sleep", "temperature"))
    if (d >= 8) out.addAll(listOf("HR", "stress", "HRV", "activity"))
    return out
}

/**
 * The scheduler's answer: run [mode] at [atLocal] (equal to the `nowLocal` given when it
 * is due now), or nothing ([mode] null) with the reason.
 */
data class SyncDecision(val mode: SyncMode?, val atLocal: LocalDateTime?, val reason: String) {
    /** True when the sync should start right away. */
    fun dueAt(nowLocal: LocalDateTime): Boolean = mode != null && atLocal != null && atLocal <= nowLocal
}

private val GUARD_START = LocalTime(23, 58)
private val GUARD_END = LocalTime(0, 2)
private val GUARD_RESUME = LocalTime(0, 3)
private val FULL_FROM = LocalTime(6, 0)
private val EVENING_GUARD = LocalTime(21, 30)

/** True from 23:58 to 00:02 (exclusive): no sync starts then; the ring's day boundary is too close. */
fun inMidnightGuard(t: LocalDateTime): Boolean = t.time >= GUARD_START || t.time < GUARD_END

/** [t], or 00:03 after the guard when [t] falls inside 23:58 - 00:02. */
fun outOfMidnightGuard(t: LocalDateTime): LocalDateTime = when {
    t.time >= GUARD_START -> LocalDateTime(t.date.plus(1, DateTimeUnit.DAY), GUARD_RESUME)
    t.time < GUARD_END -> LocalDateTime(t.date, GUARD_RESUME)
    else -> t
}

private fun LocalDateTime.plusMinutes(minutes: Long): LocalDateTime =
    toJavaLocalDateTime().plusMinutes(minutes).toKotlinLocalDateTime()

/**
 * When the next sync runs. Pure; re-evaluated by the scheduler at every
 * alarm, push and screen-on, so a plan made hours ago is never trusted blindly.
 *
 * Keep-connected (service) mode:
 *  - FULL once a day, at the first opportunity from 06:00 (also whenever [resolveMode]
 *    says FULL: first sync, or the last one more than 7 days ago);
 *  - evening guard: from 21:30, a REGULAR when nothing succeeded today;
 *  - else REGULAR 3 h after the newest success.
 * Not-connected mode (the answer to "the app came to the foreground"):
 *  - REGULAR (or FULL by [resolveMode]) when the last success is more than 30 min old,
 *    else QUICK.
 * In both modes no sync starts from 23:58 to 00:02: it is moved to 00:03.
 */
fun nextSyncDecision(
    nowLocal: LocalDateTime,
    lastRegularOk: LocalDateTime?,
    lastFullOk: LocalDateTime?,
    keepConnected: Boolean,
): SyncDecision {
    val dsl = daysSinceLastSync(nowLocal, lastRegularOk, lastFullOk)
    val lastAny = listOfNotNull(lastRegularOk, lastFullOk).maxOrNull()

    fun at(mode: SyncMode, t: LocalDateTime, reason: String): SyncDecision {
        val moved = outOfMidnightGuard(t)
        return if (moved != t) {
            SyncDecision(mode, moved, "$reason; moved to 00:03 (no sync starts from 23:58 to 00:02)")
        } else {
            SyncDecision(mode, t, reason)
        }
    }

    if (!keepConnected) {
        val mode = when {
            lastAny == null -> SyncMode.FULL
            lastAny.plusMinutes(FOREGROUND_MIN_GAP_MIN) <= nowLocal -> resolveMode(SyncMode.REGULAR, dsl)
            else -> SyncMode.QUICK
        }
        val reason = when (mode) {
            SyncMode.FULL -> if (lastAny == null) "first sync" else "last sync is $dsl days old"
            SyncMode.REGULAR -> "foreground; last sync more than $FOREGROUND_MIN_GAP_MIN min ago"
            SyncMode.QUICK -> "foreground; last sync less than $FOREGROUND_MIN_GAP_MIN min ago"
        }
        return at(mode, nowLocal, reason)
    }

    if (resolveMode(SyncMode.REGULAR, dsl) == SyncMode.FULL) {
        return at(SyncMode.FULL, nowLocal, if (lastAny == null) "first sync" else "last sync is $dsl days old")
    }
    val fullDoneToday = lastFullOk != null && lastFullOk.date == nowLocal.date
    val fullAt = LocalDateTime(nowLocal.date, FULL_FROM)
    if (!fullDoneToday && nowLocal >= fullAt) return at(SyncMode.FULL, nowLocal, "daily full sync")
    val syncedToday = lastAny != null && lastAny.date == nowLocal.date
    if (!syncedToday && nowLocal.time >= EVENING_GUARD) {
        return at(SyncMode.REGULAR, nowLocal, "evening guard: no successful sync today")
    }
    val regularAt = lastAny!!.plusMinutes(REGULAR_EVERY_HOURS * 60)
    if (regularAt <= nowLocal) return at(SyncMode.REGULAR, nowLocal, "regular sync every $REGULAR_EVERY_HOURS h")

    // Nothing due now: the earliest planned moment.
    val candidates = mutableListOf(Triple(SyncMode.REGULAR, regularAt, "regular sync every $REGULAR_EVERY_HOURS h"))
    if (!fullDoneToday && nowLocal < fullAt) candidates.add(Triple(SyncMode.FULL, fullAt, "daily full sync"))
    val eveningAt = LocalDateTime(nowLocal.date, EVENING_GUARD)
    if (!syncedToday && nowLocal < eveningAt) {
        candidates.add(Triple(SyncMode.REGULAR, eveningAt, "evening guard: no successful sync today"))
    }
    // The next day's FULL at 06:00, for a plan that runs past midnight.
    val tomorrowFull = LocalDateTime(nowLocal.date.plus(1, DateTimeUnit.DAY), FULL_FROM)
    candidates.add(Triple(SyncMode.FULL, tomorrowFull, "daily full sync"))
    val next = candidates.minBy { it.second }
    return at(next.first, next.second, next.third)
}

/**
 * Not-connected mode: when the 20:00 reminder ("Open RingLab to sync ...") is due, or
 * null when a sync already succeeded today. The reminder is a notification, not a BLE
 * operation.
 */
fun reminderAt(nowLocal: LocalDateTime, lastOk: LocalDateTime?): LocalDateTime? {
    if (lastOk != null && lastOk.date == nowLocal.date) return null
    return LocalDateTime(nowLocal.date, LocalTime(20, 0))
}

/** The reminder's text. */
const val SYNC_REMINDER_TEXT = "Open RingLab to sync (SpO2 data older than 2 days is lost)"
