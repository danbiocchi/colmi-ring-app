package dev.ringlab.app

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.data.BaseSqlExec
import dev.ringlab.app.data.SqlExec
import dev.ringlab.app.data.SqlRingStore
import dev.ringlab.app.data.StoreQueue
import dev.ringlab.app.data.UtcTime
import dev.ringlab.app.data.storeCall
import dev.ringlab.app.sync.DesiredRingSettings
import dev.ringlab.app.sync.FetchKind
import dev.ringlab.app.sync.PushHandler
import dev.ringlab.app.sync.SportSession
import dev.ringlab.app.sync.SyncMode
import dev.ringlab.app.sync.SyncReport
import dev.ringlab.app.sync.SyncTimeouts
import dev.ringlab.app.sync.runFetch
import dev.ringlab.app.sync.syncAll
import dev.ringlab.core.Protocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDateTime
import org.junit.jupiter.api.AfterEach
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TestTimeSource

/**
 * v0.9 ANR fix: a sync or fetch runs its ring conversation on the main thread, but its store
 * calls go to another dispatcher, so the main thread never waits on the store lock (which the
 * science pass may hold for seconds). Real threads and real time here, no virtual time:
 * "fake-main" is a single thread that plays the main thread, and the fake ring answers on it.
 */
class StoreOffMainTest {
    private val zone: ZoneId = ZoneOffset.ofHours(-5)
    private val now = LocalDateTime(2026, 11, 30, 15, 31, 0)
    private val fixedUtc = "2026-11-30T20:31:00.000Z"
    private val timeouts = SyncTimeouts(
        v1SingleMs = 1_000, v1MultiTotalMs = 3_000, v1MultiIdleMs = 500,
        de5bTotalMs = 3_000, de5bIdleMs = 500, de5bFirstMs = 1_000, retryPauseMs = 10,
    )

    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, MAIN) }
    private val main = mainExecutor.asCoroutineDispatcher()
    private val scopes = mutableListOf<CoroutineScope>()
    private val opened = mutableListOf<JdbcSqlExec>()

    @AfterEach
    fun tearDown() {
        scopes.forEach { it.cancel() }
        main.close()
        opened.forEach { it.conn.close() }
    }

    /** Records the thread of every statement (in debug mode the name gets " @coroutine#n" appended). */
    private class ThreadLogExec(private val inner: SqlExec) : BaseSqlExec() {
        val threads: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun exec(sql: String, args: List<Any?>) {
            threads.add(Thread.currentThread().name)
            inner.exec(sql, args)
        }

        override fun query(sql: String, args: List<Any?>): List<List<Any?>> {
            threads.add(Thread.currentThread().name)
            return inner.query(sql, args)
        }
    }

    private class Rig(
        val db: JdbcSqlExec,
        val log: ThreadLogExec,
        val store: SqlRingStore,
        val ring: BulkFakeRing,
        val connection: RingConnection,
        val scope: CoroutineScope,
    )

    /** A store like the app's (raw packets buffered on IO, fixed clock) and a fake ring whose replies arrive on fake-main. */
    private fun rig(): Rig {
        val db = JdbcSqlExec.appDatabase().also { opened.add(it) }
        val log = ThreadLogExec(db)
        val rawScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes.add(it) }
        val store = SqlRingStore(log, rawScope, clock = { fixedUtc })
        val scope = CoroutineScope(SupervisorJob() + main).also { scopes.add(it) }
        return runBlocking(main) {
            val link = FakeLink(scope)
            val ring = BulkFakeRing(link)
            val c = RingConnection(link, settleDelayMs = 0, handshakeTimeoutMs = 100, drainQuietMs = 20)
            val id = store.upsertDevice(c.address, c.name, c.model, c.hardware, c.firmware)
            c.onRaw = { direction, char, data -> store.addRaw(id, null, direction, char, data) }
            c.start()
            Rig(db, log, store, ring, c, scope)
        }
    }

    /** Holds the store lock on another thread (like a long science pass) until the returned latch is counted down. */
    private fun holdStoreLock(store: SqlRingStore): CountDownLatch {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        Thread {
            store.exclusive {
                held.countDown()
                release.await()
            }
        }.start()
        assertTrue(held.await(5, TimeUnit.SECONDS))
        return release
    }

    /** True when a task posted to fake-main now runs within [ms]. */
    private fun mainRunsWithin(ms: Long): Boolean {
        val ran = CountDownLatch(1)
        mainExecutor.execute { ran.countDown() }
        return ran.await(ms, TimeUnit.MILLISECONDS)
    }

    private fun fetchWhileLocked(storeContext: CoroutineContext): Triple<Rig, Boolean, SyncReport> {
        val r = rig()
        r.log.threads.clear()
        val release = holdStoreLock(r.store)
        val fetch = r.scope.async {
            runFetch(r.connection, r.store, r.store, FetchKind.HR_TODAY, now, zone, timeouts, storeContext = storeContext)
        }
        // Queued after the fetch, so it runs only once the fetch has reached its first store call.
        val mainFree = mainRunsWithin(if (storeContext == EmptyCoroutineContext) 300 else 5_000)
        assertFalse(fetch.isCompleted, "the fetch must still wait for the store lock")
        release.countDown()
        val report = runBlocking { withTimeout(30_000) { fetch.await() } }
        return Triple(r, mainFree, report)
    }

    @Test
    fun aFetchWaitingOnTheStoreLockLeavesTheMainThreadFree() {
        val (r, mainFree, report) = fetchWhileLocked(Dispatchers.IO)
        assertTrue(mainFree, "fake-main was blocked while the store lock was held")
        assertNull(report.aborted)
        assertEquals(1, report.types.getValue("hr").answered)
        assertTrue(r.log.threads.none { it.startsWith(MAIN) }, "a store call ran on fake-main")
    }

    @Test
    fun theOldInlineStoreCallsBlockedTheMainThread() {
        // What v0.8 did (the ANR): the store call runs on the caller's thread and waits there.
        val (r, mainFree, report) = fetchWhileLocked(EmptyCoroutineContext)
        assertFalse(mainFree)
        assertNull(report.aborted)
        assertTrue(r.log.threads.any { it.startsWith(MAIN) })
    }

    private fun dump(db: SqlExec): Map<String, List<List<Any?>>> {
        val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").map { it[0] as String }
        return tables.associateWith { t -> db.query("SELECT * FROM $t ORDER BY rowid").map { row -> row.map { if (it is ByteArray) it.toList() else it } } }
    }

    private fun regularSync(storeContext: CoroutineContext): Pair<Rig, SyncReport> {
        val r = rig()
        r.ring.stressOn = true
        // A synthetic night (the block of SyncTest), so sleep rows are written too.
        val block = hx("01 00 08 37 00 d1 01 02 c8 03 d2")
        r.ring.bulk[Protocol.BIGDATA_TYPE_SLEEP] = {
            listOf(big(Protocol.BIGDATA_TYPE_NAPS, block), big(Protocol.BIGDATA_TYPE_SLEEP, block))
        }
        // The last REGULAR a day ago: D = 2. Seeded before the sync, the same in both runs.
        r.store.setSyncState(1, "regular", UtcTime.localToUtc(LocalDateTime(2026, 11, 29, 15, 31, 0), zone).first, null)
        r.log.threads.clear()
        val desired = DesiredRingSettings(hrEnabled = true, hrInterval = 5, spo2 = false, stress = false, hrv = true, temperature = true)
        val report = runBlocking(main) {
            withTimeout(120_000) {
                syncAll(
                    r.connection, r.store, r.store, now, zone, SyncMode.REGULAR, desired,
                    timeouts = timeouts, timeSource = TestTimeSource(), storeContext = storeContext,
                )
            }
        }
        r.store.flushRaw()
        return r to report
    }

    @Test
    fun aSyncWithItsStoreCallsOffMainWritesExactlyTheSameRows() {
        val (old, oldReport) = regularSync(EmptyCoroutineContext)
        val (new, newReport) = regularSync(Dispatchers.IO)
        assertNull(newReport.aborted)
        assertEquals(oldReport.format(), newReport.format())
        assertTrue(old.log.threads.any { it.startsWith(MAIN) }) // the check below can see fake-main
        assertTrue(new.log.threads.none { it.startsWith(MAIN) }, "a store call of the sync ran on fake-main")
        val before = dump(old.db)
        val after = dump(new.db)
        for (t in listOf("sync_runs", "raw_packets", "sleep_sessions", "today_totals", "device_info", "settings_log")) {
            assertTrue(after.getValue(t).isNotEmpty(), "nothing in $t")
        }
        assertEquals(before, after)
    }

    @Test
    fun aStoreCallFinishesAndReturnsItsResultEvenWhenTheCallerIsCancelled() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        var after = "not reached"
        val scope = CoroutineScope(SupervisorJob() + main).also { scopes.add(it) }
        val job = scope.launch {
            val v = storeCall(Dispatchers.IO) {
                started.countDown()
                finish.await()
                "written"
            }
            after = v // a plain call would get here too: no cancellation point was added
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        job.cancel()
        finish.countDown()
        runBlocking { withTimeout(5_000) { job.join() } }
        assertEquals("written", after)
    }

    // ---- v0.9: pushes and workout ticks write through the store queue

    private fun push(hex: String) = Protocol.parsePush(pkt(hex))!!

    /**
     * A workout open on the ring, then the pushes of the ANR window (2f after 01, battery, stored
     * values, live totals, two 78 ticks of which one repeats a second) and a disconnect flush, all on
     * fake-main while another thread holds the store lock. Returns the tables and whether fake-main
     * finished its part while the lock was still held.
     */
    private fun pushesWhileLocked(offMain: Boolean): Triple<Rig, Boolean, Map<String, List<List<Any?>>>> {
        val r = rig()
        r.ring.v1[0x77] = { listOf(pkt("77 06 07 6c 96 0e 6b")) } // 77 06: a walk runs on the ring
        val queue = if (offMain) StoreQueue(Dispatchers.IO.limitedParallelism(1), r.scope) else StoreQueue.Inline
        val sport = SportSession(r.store, 1, queue) { fixedUtc }
        runBlocking(main) { withTimeout(10_000) { sport.reattach(r.connection, 7) } }
        assertTrue(sport.active)
        val handler = PushHandler(r.store, r.store, { 1L }, { zone }, { now }, r.scope, { }, queue = queue)
        handler.sport = sport
        r.log.threads.clear()
        val release = holdStoreLock(r.store)
        val done = CountDownLatch(1)
        mainExecutor.execute {
            handler.onPush(push("2f f4"))
            handler.onPush(push("73 0c 5c 01"))
            handler.onPush(push("73 2c 2d"))
            handler.onPush(push("73 27 a8"))
            handler.onPush(push("73 12 00 00 0a 00 00 64 00 00 05"))
            handler.onPush(push("78 07 01 00 05 50 00 00 10 00 00 08 00 03 e8"))
            handler.onPush(push("78 07 01 00 05 50 00 00 10 00 00 08 00 03 e8"))
            handler.flush() // disconnect: pending live totals, the open workout row ends
            done.countDown()
        }
        val mainFree = done.await(if (offMain) 5_000 else 300, TimeUnit.MILLISECONDS)
        release.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS))
        runBlocking { withTimeout(10_000) { queue.call { } } } // one queue: every posted write is done
        assertEquals(0, handler.errors, handler.lastError)
        assertEquals(1, sport.ticks)
        assertEquals(1, sport.duplicates)
        r.store.flushRaw()
        return Triple(r, mainFree, dump(r.db))
    }

    @Test
    fun pushesAndTicksWaitingOnTheStoreLockLeaveTheMainThreadFreeAndWriteTheSameRows() {
        val (old, oldFree, before) = pushesWhileLocked(offMain = false)
        val (new, newFree, after) = pushesWhileLocked(offMain = true)
        assertFalse(oldFree, "the old inline writes did not wait on fake-main") // the check below can see it
        assertTrue(old.log.threads.any { it.startsWith(MAIN) })
        assertTrue(newFree, "fake-main was blocked by a push while the store lock was held")
        assertTrue(new.log.threads.none { it.startsWith(MAIN) }, "a push wrote on fake-main")
        for (t in listOf("device_info", "device_status", "samples", "today_totals", "sport_sessions", "sport_ticks")) {
            assertTrue(after.getValue(t).isNotEmpty(), "nothing in $t")
        }
        assertTrue("link_lost" in after.getValue("sport_sessions").single(), "the open workout row was not ended")
        assertEquals(before, after)
    }

    // ---- v0.9: RingController makes the new
    // session the push target BEFORE start / reattach, so the 78s and a disconnect that come while
    // its row waits for the store lock reach it through PushHandler (the only route in the app).

    private val tick78 = "78 07 01 00 05 50 00 00 10 00 00 08 00 03 e8"

    private fun <T> onMain(block: () -> T): T = mainExecutor.submit<T> { block() }.get(5, TimeUnit.SECONDS)

    /**
     * A reattach (77 06: a walk runs) with the session as the push target first, as RingController
     * does. Queued: while another thread holds the store lock and the row waits for it, fake-main
     * gets a 78 through PushHandler and, when [lose] is set, the disconnect flush onGone makes.
     * Inline (the v0.8 order): the row is written at once, then the same 78 and disconnect.
     * The clock counts, so an end row written at the wrong time would show. Returns the tables.
     */
    private fun workoutRowWhileLocked(offMain: Boolean, lose: Boolean): Map<String, List<List<Any?>>> {
        val r = rig()
        r.ring.v1[0x77] = { listOf(pkt("77 06 07 6c 96 0e 6b")) }
        val queue = if (offMain) StoreQueue(Dispatchers.IO.limitedParallelism(1), r.scope) else StoreQueue.Inline
        val clock = java.util.concurrent.atomic.AtomicInteger()
        val sport = SportSession(r.store, 1, queue) { "2026-11-30T20:31:%02d.000Z".format(clock.incrementAndGet()) }
        val handler = PushHandler(r.store, r.store, { 1L }, { zone }, { now }, r.scope, { }, queue = queue)
        handler.sport = sport // RingController.withEarlyPushTarget: before the row is written
        if (!offMain) {
            runBlocking(main) { withTimeout(10_000) { sport.reattach(r.connection, 7) } }
            onMain {
                handler.onPush(push(tick78))
                if (lose) handler.flush()
            }
        } else {
            val release = holdStoreLock(r.store)
            val attach = r.scope.async { sport.reattach(r.connection, 7) }
            // 77 06 is answered on fake-main, then the row waits for the lock.
            val deadline = System.currentTimeMillis() + 5_000
            while (!onMain { sport.opening }) {
                assertTrue(System.currentTimeMillis() < deadline, "the row never started waiting")
                Thread.sleep(10)
            }
            val heldAtLoss = onMain {
                handler.onPush(push(tick78))
                if (lose) handler.flush()
                sport.opening
            }
            assertTrue(heldAtLoss, "the row was written while the lock was held")
            assertFalse(attach.isCompleted)
            release.countDown()
            runBlocking { withTimeout(10_000) { attach.await() } }
        }
        runBlocking { withTimeout(10_000) { queue.call { } } } // one queue: every posted write is done
        assertEquals(0, handler.errors, handler.lastError)
        assertEquals(1, sport.ticks)
        assertEquals(!lose, onMain { sport.active })
        r.store.flushRaw()
        return dump(r.db)
    }

    @Test
    fun aTickThatArrivesThroughThePushHandlerWhileTheWorkoutRowIsWrittenIsStoredRightAfterIt() {
        val before = workoutRowWhileLocked(offMain = false, lose = false)
        val after = workoutRowWhileLocked(offMain = true, lose = false)
        assertEquals(1, after.getValue("sport_ticks").size)
        assertTrue(after.getValue("sport_sessions").single().none { it == "link_lost" })
        assertEquals(before, after)
    }

    @Test
    fun aDisconnectWhileTheWorkoutRowIsWrittenEndsItWithLinkLostAtTheTimeOfTheLoss() {
        val before = workoutRowWhileLocked(offMain = false, lose = true)
        val after = workoutRowWhileLocked(offMain = true, lose = true)
        val row = after.getValue("sport_sessions").single()
        assertTrue("link_lost" in row, "the row was not ended")
        // Clock: 01 = the row's start, 02 = the loss. 03 would mean the end was stamped after the wait.
        assertTrue("2026-11-30T20:31:02.000Z" in row, "the end is not the time of the loss: $row")
        assertEquals(1, after.getValue("sport_ticks").size)
        assertEquals(before, after)
    }

    @Test
    fun aSessionThatIsOnlyThePushTargetIgnoresTicksAndLinkLossUntilItsRowIsOpen() {
        val queue = StoreQueue.Inline
        val db = JdbcSqlExec.appDatabase().also { opened.add(it) }
        val store = SqlRingStore(db, CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes.add(it) }, clock = { fixedUtc })
        val sport = SportSession(store, 1, queue) { fixedUtc }
        val handler = PushHandler(store, store, { 1L }, { zone }, { now }, CoroutineScope(SupervisorJob()).also { scopes.add(it) }, { }, queue = queue)
        handler.sport = sport
        assertFalse(sport.opening)
        handler.onPush(push(tick78)) // during the 77 01 / 77 06 wait, before open(): ignored, as before
        handler.flush()
        assertFalse(sport.active)
        assertEquals(0, sport.ticks)
        assertTrue(db.query("SELECT * FROM sport_sessions").isEmpty())
        assertTrue(db.query("SELECT * FROM sport_ticks").isEmpty())
    }

    private companion object {
        const val MAIN = "fake-main"
    }
}
