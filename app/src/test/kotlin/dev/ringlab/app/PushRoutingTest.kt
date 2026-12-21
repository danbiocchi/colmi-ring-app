@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.sync.FetchKind
import dev.ringlab.app.sync.LIVE_TOTALS_EVERY_MS
import dev.ringlab.app.sync.PUSH_FETCH_DEBOUNCE_MS
import dev.ringlab.app.sync.PUSH_FETCH_MIN_GAP_MS
import dev.ringlab.app.sync.PushHandler
import dev.ringlab.app.sync.SportSession
import dev.ringlab.core.Protocol
import dev.ringlab.core.RingPush
import dev.ringlab.core.SportStatus
import dev.ringlab.core.StoredKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.datetime.LocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pushes from the ring into storage and fetch requests, on virtual time. */
class PushRoutingTest {
    private val zone = ZoneOffset.ofHours(-5)
    private val start = LocalDateTime(2026, 12, 1, 10, 7, 30)

    private class Rig(
        val handler: PushHandler,
        val store: MemoryStore,
        val extra: RecordingExtraStore,
        val fetches: MutableList<Pair<FetchKind, Long>>,
    )

    private fun TestScope.rig(deviceId: Long? = 1): Rig {
        val store = MemoryStore()
        store.upsertDevice("AA:BB:CC:DD:E0:07", "COLMI Ring 2", "R09", null, null)
        val extra = RecordingExtraStore()
        val fetches = mutableListOf<Pair<FetchKind, Long>>()
        val handler = PushHandler(
            store, extra, { deviceId }, { zone },
            now = { localAt(testScheduler.currentTime) },
            scope = backgroundScope,
            requestFetch = { fetches.add(it to testScheduler.currentTime) },
            timeSource = testTimeSource,
        )
        return Rig(handler, store, extra, fetches)
    }

    private fun localAt(ms: Long): LocalDateTime =
        java.time.LocalDateTime.of(2026, 12, 1, 10, 7, 30).plusNanos(ms * 1_000_000).let {
            LocalDateTime(it.year, it.monthValue, it.dayOfMonth, it.hour, it.minute, it.second)
        }

    private fun push(hex: String): RingPush = Protocol.parsePush(pkt(hex))!!

    @Test
    fun aBatteryPushIsAStatusRow() = runTest {
        val r = rig()
        r.handler.onPush(push("73 0c 5c 01"))
        val row = r.extra.statuses.single()
        assertEquals("730c", row.source)
        assertEquals(92, row.status.percent)
        assertEquals(true, row.status.charging)
        assertNull(row.status.millivolts)
        assertEquals("2026-12-01T15:07:30Z", row.tUtc)
    }

    @Test
    fun liveTotalsAreThrottledToOneRowPerMinuteAndTheLastValueWins() = runTest {
        val r = rig()
        r.handler.onPush(push("73 12 00 00 0a 00 00 64 00 00 05"))
        delay(20_000)
        r.handler.onPush(push("73 12 00 00 14 00 00 c8 00 00 0a"))
        delay(20_000)
        assertTrue(r.extra.totals.isEmpty())
        delay(LIVE_TOTALS_EVERY_MS - 40_000 + 1)
        val first = r.extra.totals.single()
        assertEquals("7312", first.source)
        assertEquals(20, first.totals.steps)
        assertEquals(200, first.totals.caloriesCal)
        // a new window starts with the next push
        r.handler.onPush(push("73 12 00 00 1e 00 01 2c 00 00 0f"))
        delay(LIVE_TOTALS_EVERY_MS + 1)
        assertEquals(listOf(20, 30), r.extra.totals.map { it.totals.steps })
    }

    @Test
    fun aDisconnectFlushesThePendingLiveTotalsAtOnce() = runTest {
        val r = rig()
        r.handler.onPush(push("73 12 00 00 0a 00 00 64 00 00 05"))
        delay(5_000)
        r.handler.flush()
        assertEquals(10, r.extra.totals.single().totals.steps)
        delay(LIVE_TOTALS_EVERY_MS * 2)
        assertEquals(1, r.extra.totals.size) // the cancelled window wrote nothing more
    }

    @Test
    fun storedPushesAskForAFetchAfterTheDebounceWindow() = runTest {
        val r = rig()
        r.handler.onPush(push("73 01"))
        delay(30_000)
        r.handler.onPush(push("73 01")) // absorbed by the open window
        assertTrue(r.handler.fetchPending(FetchKind.HR_TODAY))
        delay(PUSH_FETCH_DEBOUNCE_MS)
        assertEquals(listOf(FetchKind.HR_TODAY to PUSH_FETCH_DEBOUNCE_MS), r.fetches)
        assertFalse(r.handler.fetchPending(FetchKind.HR_TODAY))
    }

    @Test
    fun neverMoreThanOneFetchPerKindInFiveMinutes() = runTest {
        val r = rig()
        r.handler.onPush(push("73 04"))
        delay(PUSH_FETCH_DEBOUNCE_MS + 1)
        r.handler.onPush(push("73 04"))
        delay(PUSH_FETCH_MIN_GAP_MS * 2)
        assertEquals(
            listOf(FetchKind.ACTIVITY_TODAY to PUSH_FETCH_DEBOUNCE_MS, FetchKind.ACTIVITY_TODAY to PUSH_FETCH_DEBOUNCE_MS + PUSH_FETCH_MIN_GAP_MS),
            r.fetches,
        )
    }

    @Test
    fun eachKindHasItsOwnWindowAndSpo2FetchesAreOffByDefault() = runTest {
        val r = rig()
        r.handler.onPush(push("73 01"))
        r.handler.onPush(push("73 04"))
        r.handler.onPush(push("73 07"))
        r.handler.onPush(push("73 03"))
        delay(PUSH_FETCH_DEBOUNCE_MS + 1)
        assertEquals(setOf(FetchKind.HR_TODAY, FetchKind.ACTIVITY_TODAY, FetchKind.WORKOUTS), r.fetches.map { it.first }.toSet())
        r.handler.spo2Fetch = true
        r.handler.onPush(push("73 03"))
        delay(PUSH_FETCH_DEBOUNCE_MS + 1)
        assertEquals(FetchKind.SPO2_TODAY, r.fetches.last().first)
    }

    @Test
    fun storedValuesLandInTheirHalfHourSlot() = runTest {
        val r = rig()
        r.handler.onPush(push("73 2c 2d")) // stress 45 at 10:07 -> the 10:00 slot
        r.handler.onPush(push("73 2b 28")) // hrv 40
        r.handler.onPush(push("73 27 a8")) // 168 -> 36.8 reported
        val byMetric = r.store.samples.values.associateBy { it.metric }
        assertEquals(setOf("stress", "hrv", "skin_temp_c", "skin_temp_est_c"), byMetric.keys)
        for (s in byMetric.values) {
            assertEquals("2026-12-01T15:00:00Z", s.startUtc)
            assertEquals(1800, s.durationS)
        }
        assertEquals(45.0, byMetric.getValue("stress").value)
        assertEquals(40.0, byMetric.getValue("hrv").value)
        assertEquals(36.8, byMetric.getValue("skin_temp_c").value)
        assertEquals(34.75, byMetric.getValue("skin_temp_est_c").value, 0.001)
    }

    @Test
    fun aPacketSizePushIsDeviceInfoOnlyWhenItChanges() = runTest {
        val r = rig()
        r.handler.onPush(push("2f f4"))
        r.handler.onPush(push("2f f4"))
        r.handler.onPush(push("2f 14"))
        assertEquals(listOf("244", "20"), r.extra.info.filter { it.kind == "payload_2f" }.map { it.value })
    }

    @Test
    fun gesturePushesAreNotStoredHere() = runTest {
        val r = rig()
        for (hex in listOf("73 30 01", "73 29", "02 02", "73 2a 01", "73 28 01")) r.handler.onPush(push(hex))
        delay(PUSH_FETCH_DEBOUNCE_MS * 2)
        assertTrue(r.store.samples.isEmpty())
        assertTrue(r.extra.statuses.isEmpty() && r.extra.totals.isEmpty() && r.extra.info.isEmpty())
        assertTrue(r.fetches.isEmpty())
    }

    @Test
    fun withoutADeviceNothingIsStored() = runTest {
        val r = rig(deviceId = null)
        r.handler.onPush(push("73 0c 5c 01"))
        r.handler.onPush(push("73 2c 2d"))
        r.handler.onPush(push("73 12 00 00 0a 00 00 64 00 00 05"))
        r.handler.flush()
        assertTrue(r.extra.statuses.isEmpty() && r.store.samples.isEmpty() && r.extra.totals.isEmpty())
    }

    @Test
    fun aStoreFailureIsCountedAndNeverThrown() = runTest {
        val store = MemoryStore()
        val broken = object : dev.ringlab.app.data.RingExtraStore by RecordingExtraStore() {
            override fun addDeviceStatus(deviceId: Long, runId: Long?, tUtc: String, source: String, status: dev.ringlab.core.DeviceStatus) =
                throw IllegalStateException("disk full")
        }
        val handler = PushHandler(store, broken, { 1L }, { zone }, { start }, backgroundScope, { }, testTimeSource)
        handler.onPush(push("73 0c 5c 01"))
        assertEquals(1, handler.errors)
        assertTrue(handler.lastError!!.contains("disk full"))
    }

    @Test
    fun sportStatusPushesGoToTheOpenWorkout() = runTest {
        val r = rig()
        val sport = SportSession(r.extra, 1) { "2026-12-01T15:07:30Z" }
        r.handler.sport = sport
        // no open session: ignored
        r.handler.onPush(push("78 07 01 00 05 50 00 00 10 00 00 08 00 03 e8"))
        assertTrue(r.extra.ticks.isEmpty())
    }

    @Test
    fun theConnectionHandsEveryPushToTheHandlerEndToEnd() = runTest {
        val r = rig()
        val link = FakeLink(backgroundScope)
        val c = RingConnection(link, testTimeSource)
        c.onPush = r.handler::onPush
        c.start()
        link.push(Protocol.CHAR_NOTIFY_V1, pkt("73 0c 50 00"))
        link.push(Protocol.CHAR_NOTIFY_V1, pkt("2f f4"))
        // a corrupt "battery" frame is Unknown: nothing stored
        val corrupt = pkt("73 0c 10 00").also { it[15] = (it[15] + 1).toByte() }
        link.push(Protocol.CHAR_NOTIFY_V1, corrupt)
        assertEquals(listOf(80), r.extra.statuses.map { it.status.percent })
        assertEquals(0xF4, c.payloadSize)
    }
}
