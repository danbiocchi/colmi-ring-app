package dev.ringlab.app.sync

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.ble.SportReply
import dev.ringlab.app.data.RingExtraStore
import dev.ringlab.app.data.StoreQueue
import dev.ringlab.core.SportCommand
import dev.ringlab.core.SportStatus

/*
 * A workout started from the app: `77 01 T`
 * starts it on the ring, the ring then pushes `78` status about every second (and an
 * extra one every 10 s), `77 04` stops and saves it. Each `78` becomes one
 * sport_ticks row, deduped on elapsed_s.
 *
 * Only from an explicit user action ("Start test workout" / "Stop and save" on the
 * probe screen). `77 05` does not exist here (the allow-list refuses it).
 * No Android classes; the store does the persistence.
 *
 * v0.9: the store calls go to [StoreQueue] (in the app one serial queue on IO), so
 * the main thread never waits on the store lock. Start / reattach / stop wait for their call;
 * a `78` tick and an end row are posted. Time stamps are taken when the event happens.
 */

/** The `78` state byte of a workout the ring ended by itself (auto-stop, St = 3). */
const val SPORT_STATE_AUTO_STOP = 3

/** What [SportSession.start] did. */
data class SportStart(
    /** The sport_sessions row, or null when nothing was stored (no device, no reply). */
    val sessionId: Long?,
    val reply: SportReply,
) {
    val started: Boolean get() = reply.answered && reply.sessionExists && !reply.refusedCharging
}

class SportSession(
    private val extra: RingExtraStore,
    private val deviceId: Long,
    /** Where the store calls run. Default: right here, on the caller's thread. */
    private val queue: StoreQueue = StoreQueue.Inline,
    /** UTC text of now ("2026-12-01T10:00:00Z"). */
    private val nowUtc: () -> String,
) {
    /** The open sport_sessions row; null when no workout runs. */
    var sessionId: Long? = null
        private set

    /** The sport type of the open session. */
    var sportType: Int? = null
        private set

    /** The last status that arrived for the open session. */
    var last: SportStatus? = null
        private set

    /** Ticks stored / duplicates dropped for the open session. Counted on the store queue. */
    @Volatile
    var ticks: Int = 0
        private set

    @Volatile
    var duplicates: Int = 0
        private set

    /** `78` pushes that arrive while the row of a new session is being written; stored right after it. */
    private var held: MutableList<SportStatus>? = null

    /** The UTC time of a link loss while the row of a new session is being written; ends it right after the held ticks. */
    private var lostWhileOpening: String? = null

    val active: Boolean get() = sessionId != null

    /**
     * True while the row of a new session is being written (the ring said a workout runs). The
     * caller makes this session the push target before [start] / [reattach], so a `78` or a link
     * loss in that time reaches it (v0.9).
     */
    val opening: Boolean get() = held != null

    /**
     * True when the ring may be running a workout we cannot see: the START got no `77`
     * reply and the `77 06` query got none either. "Stop and save" is the way out.
     */
    var mayRun: Boolean = false
        private set

    /**
     * `77 01 <type>` (type 04, 07 or 08). When the START gets no `77` reply, `77 06` asks
     * whether a workout runs: the START reply may have been lost while the ring did start
     * (it then pushes `78` every second, which looks exactly like the charging refusal).
     * - query says a workout runs: the session is opened (attached) as if the reply had come;
     * - query answers `77 00` and `78` pushes came: refused because the ring is charging; the
     *   row is stored and closed at once with end reason `refused_charging`;
     * - query unanswered too: nothing is stored and [mayRun] is set.
     */
    suspend fun start(connection: RingConnection, type: Int): SportStart {
        check(!active) { "a workout is already running (session $sessionId)" }
        mayRun = false
        val reply = connection.sport(SportCommand.START, type)
        if (!reply.answered) {
            val q = connection.sport(SportCommand.QUERY)
            if (q.answered && q.sessionExists) {
                val attached = reply.copy(answered = true, sessionExists = true, startRaw = q.startRaw, refusedCharging = false)
                return SportStart(open(type, q.startRaw), attached)
            }
            if (q.answered && reply.refusedCharging) {
                val tStart = nowUtc()
                val tEnd = nowUtc()
                val id = queue.call {
                    extra.startSportSession(deviceId, type, tStart, null).also { extra.finishSportSession(it, tEnd, "refused_charging") }
                }
                return SportStart(id, reply)
            }
            if (!q.answered) mayRun = true
            return SportStart(null, reply.copy(refusedCharging = false))
        }
        if (!reply.sessionExists) return SportStart(null, reply)
        return SportStart(open(type, reply.startRaw), reply)
    }

    /**
     * After a reconnect when a workout may still run on the ring (the link was lost during
     * it, or [mayRun]): `77 06`; a running workout gets a new open row ([type] as last
     * started) so its `78` ticks are stored again and "Stop and save" can end it.
     * Returns the reply (answered && sessionExists = attached).
     */
    suspend fun reattach(connection: RingConnection, type: Int): SportReply {
        check(!active) { "a workout is already open (session $sessionId)" }
        val q = connection.sport(SportCommand.QUERY)
        mayRun = !q.answered
        if (q.answered && q.sessionExists) open(type, q.startRaw)
        return q
    }

    private suspend fun open(type: Int, startRaw: Long?): Long {
        val t = nowUtc()
        val waiting = mutableListOf<SportStatus>()
        held = waiting
        lostWhileOpening = null
        val id = try {
            queue.call { extra.startSportSession(deviceId, type, t, startRaw) }
        } finally {
            held = null
        }
        sessionId = id
        sportType = type
        last = null
        ticks = 0
        duplicates = 0
        // Before the fix the main thread was blocked here, and these waited in its queue.
        for (status in waiting) onStatus(status)
        // So did a disconnect: the row ends with link_lost at the time it happened, after the held ticks.
        lostWhileOpening?.let { lostAt ->
            lostWhileOpening = null
            if (active) end("link_lost", lostAt)
        }
        return id
    }

    /**
     * `77 04`: stop and save on the ring; the open session ends with `user_stop`. Sent
     * also when no session is open here (a workout may run after a lost link or a lost
     * START reply); with nothing running the ring answers `77 00`, which is harmless.
     */
    suspend fun stop(connection: RingConnection): SportReply {
        val reply = connection.sport(SportCommand.STOP)
        if (reply.answered) {
            mayRun = false
            val id = sessionId
            if (id != null) {
                val t = nowUtc()
                // Closed here first, so a `78` that arrives meanwhile is not stored after the end row.
                sessionId = null
                sportType = null
                // Waits for the end row, and with it for every tick posted before it (one queue).
                queue.call { extra.finishSportSession(id, t, "user_stop") }
            }
        }
        return reply
    }

    /** `77 06`: is a workout running on the ring? */
    suspend fun query(connection: RingConnection): SportReply = connection.sport(SportCommand.QUERY)

    /**
     * One `78` status push. Stored as a tick of the open session (a second status with the
     * same elapsed_s is a duplicate and dropped). State [SPORT_STATE_AUTO_STOP] means the
     * ring ended the workout itself: the session ends with `auto_stop`. A status while no
     * session is open is ignored (it stays in raw_packets). The tick is posted to the store
     * queue; [ticks] / [duplicates] count it once it is written.
     */
    fun onStatus(status: SportStatus) {
        held?.let {
            it.add(status)
            return
        }
        val id = sessionId ?: return
        if (sportType != null && status.sportType != sportType) {
            // Another workout than ours (started on the ring itself): not ours to store.
            return
        }
        queue.post {
            if (extra.addSportTick(id, status)) ticks++ else duplicates++
        }
        last = status
        if (status.state == SPORT_STATE_AUTO_STOP) end("auto_stop")
    }

    /** The link was lost while a workout runs on the ring: close the row (the ring keeps recording). */
    fun onLinkLost() {
        if (held != null) {
            // The row is still being written: it is ended right after it (see open).
            if (lostWhileOpening == null) lostWhileOpening = nowUtc()
            return
        }
        if (active) end("link_lost")
    }

    private fun end(reason: String, t: String = nowUtc()) {
        val id = sessionId ?: return
        queue.post { extra.finishSportSession(id, t, reason) }
        sessionId = null
        sportType = null
    }
}
