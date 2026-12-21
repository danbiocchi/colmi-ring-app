@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.data.SqlRingStore
import dev.ringlab.app.data.UtcTime
import dev.ringlab.app.service.LastSyncs
import dev.ringlab.app.service.SyncAlarms
import dev.ringlab.app.service.SyncBackoff
import dev.ringlab.app.service.SyncScheduler
import dev.ringlab.app.service.closeIfBluetoothStackDead
import dev.ringlab.app.sync.SyncMode
import dev.ringlab.app.sync.SyncReport
import dev.ringlab.app.sync.stateKind
import dev.ringlab.app.sync.syncAll
import dev.ringlab.app.sync.utcTextToLocal
import dev.ringlab.core.Protocol
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import org.junit.jupiter.api.AfterEach
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * v0.14, a sync-run storm (about 20 sync runs per second for ten hours, each one row in
 * sync_runs plus its `01` packet). Android's Bluetooth stack had died: every GATT write threw DeadObjectException at
 * once, but the link never reported a disconnect. The real sync (syncAll) and the real SyncScheduler, wired as
 * RingController wires them (keep-connected mode: the end of a sync asks the scheduler again, "sync end"), on a fake
 * link whose every write throws the way the dead stack did, on virtual time. Synthetic data only.
 */
class SyncStormTest {
    private val opened = mutableListOf<JdbcSqlExec>()

    @AfterEach
    fun closeAll() = opened.forEach { it.conn.close() }

    private val start: LocalDateTime = LocalDateTime.parse("2026-12-15T18:00")

    private class NoAlarms : SyncAlarms {
        override fun setSyncAlarm(atLocal: LocalDateTime?) {}
        override fun setReminder(atLocal: LocalDateTime?) {}
    }

    private class Rig(val exec: JdbcSqlExec, val link: FakeLink, val scheduler: SyncScheduler) {
        fun runs(): Long = (exec.query("SELECT count(*) FROM sync_runs").first()[0] as Number).toLong()
        fun notes(): List<String?> = exec.query("SELECT note FROM sync_runs ORDER BY id").map { it[0] as String? }
        fun txPerRun(): List<Long> =
            exec.query("SELECT count(p.id) FROM sync_runs r LEFT JOIN raw_packets p ON p.sync_run_id = r.id GROUP BY r.id").map { (it[0] as Number).toLong() }
    }

    /**
     * [pauses]: the scheduler's pauses after a failed sync (the fix); all zero = the old behaviour. [cap]: no more syncs
     * are started after this many (only so the old behaviour's endless loop ends). [deadStack]: every write throws the
     * way the dead Bluetooth stack did; false = a working link, shaped by [ring]. [okOf]: what the scheduler is told at
     * the end of a sync (RingController.startSync uses SyncBackoff.syncSucceeded). The last successful syncs are read
     * from the store's sync_state, as RingController.readLastSyncs does (seeded: a regular sync is due at the start).
     */
    private suspend fun TestScope.rig(
        pauses: List<Long> = SyncBackoff.PAUSES_MS,
        cap: Int = 100_000,
        deadStack: Boolean = true,
        ring: (BulkFakeRing) -> Unit = {},
        okOf: (SyncReport) -> Boolean = SyncBackoff::syncSucceeded,
    ): Rig {
        val nowLocal = { start.toJavaLocalDateTime().plusNanos(testScheduler.currentTime * 1_000_000).withNano(0).toKotlinLocalDateTime() }
        val exec = JdbcSqlExec.appDatabase().also { opened += it }
        val store = SqlRingStore(exec, clock = { UtcTime.format(nowLocal().toJavaLocalDateTime()) })
        val link = FakeLink(backgroundScope)
        ring(BulkFakeRing(link))
        val c = RingConnection(link, testTimeSource)
        c.start()
        val deviceId = store.upsertDevice(c.address, c.name, c.model, c.hardware, c.firmware)
        // the last successful syncs: a regular one is due (a failed run never moves these)
        store.setSyncState(deviceId, SyncMode.REGULAR.stateKind(), "2026-12-15T12:00:00Z", null)
        store.setSyncState(deviceId, SyncMode.FULL.stateKind(), "2026-12-15T06:30:00Z", null)
        if (deadStack) {
            // Android's Bluetooth process dies: from now on every write throws at once, and no disconnect is ever reported.
            link.failError = { RuntimeException("android.os.DeadObjectException") }
            link.failWrite = { true }
        }
        var busy = false
        var started = 0
        lateinit var scheduler: SyncScheduler
        scheduler = SyncScheduler(
            backgroundScope,
            nowLocal = nowLocal,
            lastSyncs = {
                fun last(mode: SyncMode) = store.syncState(deviceId, mode.stateKind())?.let { utcTextToLocal(it.lastOkUtc, ZoneOffset.UTC) }
                LastSyncs(last(SyncMode.REGULAR), last(SyncMode.FULL), last(SyncMode.QUICK))
            },
            keepConnected = { true },
            canSyncNow = { !c.isDisconnected && !busy }, // as RingController: connected && !busy && ...
            runSync = { mode, _ ->
                if (started < cap) {
                    started++
                    busy = true
                    backgroundScope.launch {
                        var ok = false
                        try {
                            val r = syncAll(c, store, store, nowLocal(), ZoneOffset.UTC, mode, null, timeSource = testTimeSource)
                            ok = okOf(r)
                        } finally {
                            busy = false
                            scheduler.syncEnded(ok) // RingController.startSync's finally, then "sync end"
                            backgroundScope.launch { scheduler.evaluate("sync end") }
                        }
                    }
                }
            },
            alarms = NoAlarms(),
            elapsedMs = { testScheduler.currentTime },
            failurePausesMs = pauses,
        )
        return Rig(exec, link, scheduler)
    }

    @Test
    fun theOldWiringRestartsAFailedSyncAtOnce() = runTest {
        // Without a pause after a failed sync (the code before v0.14), 500 runs are made in under a virtual minute:
        // this is the storm (the cap only ends the loop).
        val r = rig(pauses = listOf(0L), cap = 500, okOf = { it.aborted == null })
        r.scheduler.evaluate("connect")
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(500L, r.runs())
        val note = r.notes().first()!!
        assertTrue("aborted: RingError: Error talking to" in note && "android.os.DeadObjectException" in note, note)
        assertTrue(r.txPerRun().all { it == 1L }, "each storm run holds exactly its one sent packet, as in the owner's database")
    }

    @Test
    fun aDeadBluetoothStackMakesAtMostAFewSyncRunsPerHour() = runTest {
        val r = rig()
        r.scheduler.evaluate("connect")
        advanceTimeBy(60_000 - 1)
        runCurrent()
        assertEquals(1L, r.runs(), "one run in the first minute")
        advanceTimeBy(60 * 60_000L - 60_000 + 1)
        runCurrent()
        // pauses 1, 5, 15, 15, 15 min: runs at 0, 1, 6, 21, 36, 51 min
        assertEquals(6L, r.runs())
        assertTrue(r.notes().all { it != null && "DeadObjectException" in it })
        assertEquals(6, r.scheduler.failuresInARow)
        // ten hours, the length of one storm night: about 4 an hour instead of about 72,000
        advanceTimeBy(9 * 60 * 60_000L)
        runCurrent()
        assertTrue(r.runs() <= 6 + 9 * 4, "runs in 10 h: ${r.runs()}")
    }

    @Test
    fun aSuccessfulSyncEndsThePause() = runTest {
        var t = 0L
        val s = SyncScheduler(
            backgroundScope, { start }, { LastSyncs(null, null) }, { true }, { true }, { _, _ -> }, NoAlarms(),
            elapsedMs = { t },
        )
        s.syncEnded(false)
        assertEquals(60_000L, s.pauseLeftMs())
        s.syncEnded(false)
        assertEquals(5 * 60_000L, s.pauseLeftMs())
        t += 60_000
        assertEquals(4 * 60_000L, s.pauseLeftMs())
        repeat(5) { s.syncEnded(false) }
        assertEquals(15 * 60_000L, s.pauseLeftMs(), "the last pause repeats")
        s.syncEnded(true)
        assertEquals(0L, s.pauseLeftMs())
        assertEquals(0, s.failuresInARow)
    }

    @Test
    fun aDeadStackClosesTheLinkSoTheReconnectBackoffTakesOver() = runTest {
        val link = FakeLink(backgroundScope)
        BulkFakeRing(link)
        val c = RingConnection(link, testTimeSource)
        c.start()
        assertFalse(closeIfBluetoothStackDead(c, "RingError: The ring disconnected. (during: hr)"))
        assertFalse(closeIfBluetoothStackDead(c, null))
        assertEquals(0, link.closed)
        val text = "RingError: Error talking to AA:BB:CC:00:00:09: android.os.DeadObjectException (during: setting the ring clock)"
        assertTrue(SyncBackoff.isDeadBluetoothStack(text))
        assertTrue(closeIfBluetoothStackDead(c, text))
        assertEquals(1, link.closed)
        assertTrue(c.isDisconnected)
        assertFalse(closeIfBluetoothStackDead(c, text), "closed once")
    }

    /**
     * A sync that is not cut short but leaves a history type incomplete (here the ring never answers the
     * HRV history) does not store its sync time, so the same sync stays due. Told "success" (the v0.14 first cut:
     * ok = aborted == null), its own "sync end" evaluate started it again at once: one whole sync, one sync_runs row and
     * a ring conversation after another. Told "not succeeded" (SyncBackoff.syncSucceeded), the pause holds it.
     */
    @Test
    fun aSyncThatLeavesATypeIncompleteIsNotStartedAgainAtOnce() = runTest {
        val silentHrv: (BulkFakeRing) -> Unit = { it.silentV1.add(Protocol.OP_HRV_HISTORY) }
        // the loop, with the old rule
        val old = rig(deadStack = false, ring = silentHrv, cap = 50, okOf = { it.aborted == null })
        old.scheduler.evaluate("connect")
        var seconds = 0
        while (old.runs() < 50 && seconds < 3600) {
            advanceTimeBy(10_000)
            runCurrent()
            seconds += 10
        }
        assertEquals(50L, old.runs(), "the old rule restarts the incomplete sync at once, again and again")
        println("incomplete sync, old rule: 50 runs (the cap) within $seconds s of virtual time")
        assertTrue(old.notes().all { it == null || !it.startsWith("aborted") }, "none of them was aborted: ${old.notes().take(3)}")
    }

    @Test
    fun withTheFixAnIncompleteSyncRunsAtMostAFewTimesAnHour() = runTest {
        val r = rig(deadStack = false, ring = { it.silentV1.add(Protocol.OP_HRV_HISTORY) })
        r.scheduler.evaluate("connect")
        advanceTimeBy(60 * 60_000L)
        runCurrent()
        // pauses 1, 5, 15, 15, 15 min after each sync (plus each sync's own time): at most 6 in the first hour
        println("incomplete sync with the fix: ${r.runs()} runs in the first hour")
        assertTrue(r.runs() in 2L..6L, "runs in the first hour: ${r.runs()}")
        advanceTimeBy(9 * 60 * 60_000L)
        runCurrent()
        println("incomplete sync with the fix: ${r.runs()} runs in 10 h")
        assertTrue(r.runs() <= 6 + 9 * 4, "runs in 10 h: ${r.runs()}")
        assertTrue(r.scheduler.failuresInARow >= 2)
    }

    @Test
    fun aCompleteSyncCountsAsASuccessAndIsNotRepeated() = runTest {
        // the control: the same rig with a ring that answers everything makes one sync, which stores its sync time
        val r = rig(deadStack = false)
        r.scheduler.evaluate("connect")
        advanceTimeBy(60 * 60_000L)
        runCurrent()
        assertEquals(1L, r.runs(), "notes: ${r.notes()}")
        assertEquals(0, r.scheduler.failuresInARow)
        assertEquals(0L, r.scheduler.pauseLeftMs())
    }

    @Test
    fun theSuccessRuleNeedsTheSyncTimeStored() {
        val report = SyncReport("AA:BB:CC:DD:E0:07", null, null, null, null, 1, 1, kotlinx.datetime.LocalDate(2026, 12, 15), 1)
        assertFalse(SyncBackoff.syncSucceeded(report), "ended, but the sync time was not stored")
        report.syncTimeAdvanced = true
        assertTrue(SyncBackoff.syncSucceeded(report))
        report.aborted = "RingError: The ring disconnected. (during: hr)"
        assertFalse(SyncBackoff.syncSucceeded(report))
    }

    @Test
    fun aDeadSystemExceptionAlsoCountsAsADeadStack() {
        // RemoteException.rethrowFromSystemServer() reports the dead binder as DeadSystemException
        assertTrue(SyncBackoff.isDeadBluetoothStack("RuntimeException: android.os.DeadSystemException (during: setting the ring clock)"))
        assertTrue(SyncBackoff.isDeadBluetoothStack("RingError: Error talking to AA:BB:CC:00:00:09: android.os.DeadObjectException (during: hr)"))
        assertFalse(SyncBackoff.isDeadBluetoothStack("RingError: The ring disconnected. (during: hr)"))
        assertFalse(SyncBackoff.isDeadBluetoothStack(null))
    }
}
