package dev.ringlab.app.service

import dev.ringlab.app.sync.SyncDecision
import dev.ringlab.app.sync.SyncMode
import dev.ringlab.app.sync.nextSyncDecision
import dev.ringlab.app.sync.reminderAt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import java.time.Duration

/** The newest successful syncs, as local times; null = none. */
data class LastSyncs(val regular: LocalDateTime?, val full: LocalDateTime?, val quick: LocalDateTime? = null) {
    /** The newest success of any mode (the 20:00 reminder and the foreground rule look at it). */
    val any: LocalDateTime? get() = listOfNotNull(regular, full, quick).maxOrNull()
}

/** The wake-up alarms (AlarmManager in the app; a recorder in tests). Null cancels. */
interface SyncAlarms {
    fun setSyncAlarm(atLocal: LocalDateTime?)
    fun setReminder(atLocal: LocalDateTime?)
}

/**
 * The sync timers, wired to the pure [nextSyncDecision]:
 *
 * Keep-connected mode: [evaluate] asks for the decision. When it is due and [canSyncNow]
 * says yes, [runSync] starts it (the controller calls [evaluate] again when the sync ends).
 * Otherwise an inexact `setAndAllowWhileIdle` alarm is set for the planned moment (or a
 * retry in [BUSY_RETRY_MIN] min when the ring is busy or away), plus a coroutine timer as a
 * shortcut while the phone is awake. Both only call [evaluate] again: the decision is made
 * against the real time when they fire, never trusted from hours ago (the 23:58-00:02
 * rule). [evaluate] is also called on every push, on screen-on and on (re)connect.
 *
 * Not-connected mode: no sync alarm; the 20:00 reminder is set while no sync succeeded
 * today. The foreground sync itself is [foregroundDecision].
 *
 * v0.12 "Release ring": while [released] says yes, nothing is planned at all: [evaluate] cancels the sync alarm,
 * the timer and the reminder and runs nothing; [foregroundDecision] is null. The user's Connect ends it.
 *
 * v0.14 (the sync-run storm, [SyncBackoff]): the controller reports the end of every sync with [syncEnded]. After a
 * sync that did not succeed, [evaluate] starts no sync until the pause [SyncBackoff.pauseAfter] has passed on
 * [elapsedMs] (a monotonic clock); it arms the timer and the alarm for the end of the pause instead. Before, a
 * sync that failed at once (a dead Bluetooth stack) was started again at once by its own "sync end" evaluate.
 */
class SyncScheduler(
    private val scope: CoroutineScope,
    private val nowLocal: () -> LocalDateTime,
    private val lastSyncs: suspend () -> LastSyncs,
    private val keepConnected: () -> Boolean,
    private val canSyncNow: () -> Boolean,
    private val runSync: (SyncMode, String) -> Unit,
    private val alarms: SyncAlarms,
    private val released: () -> Boolean = { false },
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val failurePausesMs: List<Long> = SyncBackoff.PAUSES_MS,
) {
    companion object {
        /** A due sync that cannot run now (ring away or busy) is looked at again after this long. */
        const val BUSY_RETRY_MIN = 15L
    }

    private var timer: Job? = null

    /** Syncs in a row that did not succeed (v0.14), and the [elapsedMs] moment before which none starts by itself. */
    var failuresInARow: Int = 0
        private set
    private var notBeforeMs: Long? = null

    /**
     * v0.14: the controller calls this when a sync ends, before it calls [evaluate] ("sync end"). [ok]: the sync
     * finished (not aborted, not failed, not cancelled) and stored its sync time ([SyncBackoff.syncSucceeded], v0.14).
     * A failure starts (or lengthens) the pause; a success ends it.
     */
    fun syncEnded(ok: Boolean) {
        if (ok) {
            failuresInARow = 0
            notBeforeMs = null
        } else {
            failuresInARow++
            notBeforeMs = elapsedMs() + SyncBackoff.pauseAfter(failuresInARow, failurePausesMs)
        }
    }

    /** Milliseconds left of the pause after a failed sync; 0 when none. */
    fun pauseLeftMs(): Long = notBeforeMs?.let { (it - elapsedMs()).coerceAtLeast(0L) } ?: 0L

    /** The last decision, for the screens and the log. */
    var last: SyncDecision? = null
        private set

    /** Re-evaluate now ([trigger] is only for the log line in [last]). */
    suspend fun evaluate(trigger: String = ""): SyncDecision? {
        timer?.cancel()
        timer = null
        if (released()) return whileReleased()
        val now = nowLocal()
        val syncs = lastSyncs()
        // v0.12: Release may have come while lastSyncs() read the store: ask again before arming anything.
        if (released()) return whileReleased()
        if (!keepConnected()) {
            alarms.setSyncAlarm(null)
            val r = reminderAt(now, syncs.any)
            alarms.setReminder(r?.takeIf { it > now })
            last = null
            return null
        }
        alarms.setReminder(null)
        val d = nextSyncDecision(now, syncs.regular, syncs.full, keepConnected = true)
        last = if (trigger.isEmpty()) d else d.copy(reason = "${d.reason} (checked on $trigger)")
        val mode = d.mode ?: run {
            alarms.setSyncAlarm(null)
            return d
        }
        if (d.dueAt(now)) {
            val pause = pauseLeftMs()
            if (pause > 0) {
                // v0.14: the last sync failed or did not finish; not again before the pause is over (the storm fix).
                last = last?.let { it.copy(reason = "${it.reason}; the last sync did not finish, next try in ${(pause + 999) / 1000} s") }
                arm(plusMillis(now, pause), now)
                return d
            }
            if (canSyncNow()) {
                alarms.setSyncAlarm(null)
                runSync(mode, d.reason)
                return d
            }
            arm(plusMinutes(now, BUSY_RETRY_MIN), now)
            return d
        }
        arm(d.atLocal!!, now)
        return d
    }

    /** Released: no sync, no wake-up alarm, no reminder to sync (the user freed the ring on purpose). */
    private fun whileReleased(): SyncDecision? {
        alarms.setSyncAlarm(null)
        alarms.setReminder(null)
        last = null
        return null
    }

    /** Not-connected mode: what to run when the app comes to the foreground; null = nothing (last one < 30 min ago). */
    suspend fun foregroundDecision(): SyncDecision? {
        if (released()) return null
        val syncs = lastSyncs()
        if (released()) return null // released while the store was read
        val d = nextSyncDecision(nowLocal(), syncs.regular, syncs.full, keepConnected = false)
        // QUICK means "the last one was less than 30 min ago": the foreground rule runs nothing then.
        val recentQuick = syncs.quick != null && Duration.between(
            syncs.quick.toJavaLocalDateTime(), nowLocal().toJavaLocalDateTime(),
        ).toMinutes() < 30
        if (d.mode == SyncMode.QUICK || d.mode == null || recentQuick) return null
        return d
    }

    fun cancel() {
        timer?.cancel()
        timer = null
        alarms.setSyncAlarm(null)
    }

    private fun arm(at: LocalDateTime, now: LocalDateTime) {
        alarms.setSyncAlarm(at)
        val ms = Duration.between(now.toJavaLocalDateTime(), at.toJavaLocalDateTime()).toMillis().coerceAtLeast(1_000)
        timer = scope.launch {
            delay(ms)
            timer = null // evaluate() cancels the current timer: not this coroutine itself
            evaluate("timer")
        }
    }

    private fun plusMillis(t: LocalDateTime, ms: Long): LocalDateTime =
        t.toJavaLocalDateTime().plusNanos(((ms + 999) / 1000) * 1_000_000_000L).toKotlinLocalDateTime()

    private fun plusMinutes(t: LocalDateTime, minutes: Long): LocalDateTime =
        t.toJavaLocalDateTime().plusMinutes(minutes).toKotlinLocalDateTime()
}
