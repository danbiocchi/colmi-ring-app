@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.data.StoredSample
import dev.ringlab.app.data.UtcTime
import dev.ringlab.app.sync.BACKGROUND_NOTE
import dev.ringlab.app.sync.DesiredRingSettings
import dev.ringlab.app.sync.FetchKind
import dev.ringlab.app.sync.META_LAST_RESET_SUSPECTED
import dev.ringlab.app.sync.SyncMode
import dev.ringlab.app.sync.SyncReport
import dev.ringlab.app.sync.SyncTimeouts
import dev.ringlab.app.sync.runFetch
import dev.ringlab.app.sync.syncAll
import dev.ringlab.app.sync.syncRing
import dev.ringlab.core.Goals
import dev.ringlab.core.Profile
import dev.ringlab.core.Protocol
import dev.ringlab.core.SettingKind
import dev.ringlab.core.Workout
import dev.ringlab.core.decodeSleepFrames
import dev.ringlab.core.decodeTemperatureFrames
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.minus
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The sync against [BulkFakeRing]: the whole stack below the GATT
 * runs (RingConnection's matching rules, the sync order, the decoders, the store rules).
 * The strict golden replay of the first app versions is replaced by answers by shape
 * and by the tx order of each mode, pinned against the designed sync order.
 */
class SyncTest {
    private val zone: ZoneId = ZoneOffset.ofHours(-5)
    private val now = LocalDateTime(2026, 11, 30, 15, 31, 0)
    private val today = now.date

    private class Rig(
        val link: FakeLink,
        val ring: BulkFakeRing,
        val store: MemoryStore,
        val extra: RecordingExtraStore,
        val connection: RingConnection,
    )

    private suspend fun TestScope.rig(
        store: MemoryStore = MemoryStore(),
        extra: RecordingExtraStore = RecordingExtraStore(),
        configure: (FakeLink, BulkFakeRing) -> Unit = { _, _ -> },
    ): Rig {
        val link = FakeLink(backgroundScope)
        val ring = BulkFakeRing(link)
        configure(link, ring)
        val c = RingConnection(link, testTimeSource)
        val deviceId = store.upsertDevice(c.address, c.name, c.model, c.hardware, c.firmware)
        c.onRaw = { direction, char, data -> store.addRaw(deviceId, null, direction, char, data) }
        c.start()
        link.written.clear()
        return Rig(link, ring, store, extra, c)
    }

    private suspend fun TestScope.sync(
        r: Rig,
        mode: SyncMode,
        at: LocalDateTime = now,
        desired: DesiredRingSettings? = null,
        fast: Boolean = false,
        z: ZoneId = zone,
        leftForeground: () -> Boolean = { false },
    ): SyncReport = syncAll(
        r.connection, r.store, r.extra, at, z, mode, desired, useFastLink = fast,
        timeSource = testTimeSource, leftForeground = leftForeground,
    )

    /** sync_state as if the last REGULAR succeeded [daysAgo] days before [at]. */
    private fun seedLastRegular(extra: RecordingExtraStore, daysAgo: Int, at: LocalDateTime = now) {
        val then = LocalDateTime(at.date.minus(daysAgo, DateTimeUnit.DAY), at.time)
        extra.setSyncState(1, "regular", UtcTime.localToUtc(then, zone).first, null)
    }

    /** dis_fw as if the ring was identified before (so step I does not run). */
    private fun seedIdentified(extra: RecordingExtraStore) {
        extra.recordDeviceInfo(1, "2026-11-01T00:00:00Z", "dis_fw", "RT09CR2_3.00.03_260929", null)
    }

    private fun day(d: Int): LocalDate = today.minus(d, DateTimeUnit.DAY)

    private fun hr(d: Int, t: LocalDate = today) = Protocol.hrHistoryNoonRequest(t.minus(d, DateTimeUnit.DAY)).hex()
    private fun stress(d: Int) = Protocol.stressHistoryRequest(d).hex()
    private fun hrv(d: Int) = Protocol.hrvHistoryRequest(d).hex()
    private fun hourly(d: Int) = Protocol.hourlyActivityRequest(d).hex()
    private val setTime get() = Protocol.setTimeRequest(now).hex()
    private val today48 = Protocol.todayTotalsRequest().hex()
    private val identity = listOf(
        Protocol.firmwareVersionRequest(), Protocol.modelRequest(), Protocol.featuresRequest(),
        Protocol.identityRequest(1), Protocol.identityRequest(3),
    ).map { it.hex() }

    private fun perDay(days: IntRange, vararg kinds: (Int) -> String): List<String> =
        kinds.flatMap { k -> days.map { k(it) } }

    // ----------------------------------------------------------- tx order

    @Test
    fun regularSyncSendsExactlyTheSection42OrderForItsDayDepth() = runTest {
        val r = rig()
        seedLastRegular(r.extra, 1) // dsl = 1: D = 2, sleep / temperature 2 days
        val report = sync(r, SyncMode.REGULAR)
        val expected = listOf(setTime) + identity + BulkFakeRing.settingsReads() + listOf(
            today48,
            Protocol.spo2Request(0xFF).hex(),
            Protocol.sleepRequest(2, naps = true).hex(),
            Protocol.sleepRecordRequest(0).hex(),
            Protocol.temperatureRequest(2).hex(),
            Protocol.workoutListRequest(0).hex(),
        ) + perDay(0..2, ::hourly, ::hr, ::stress, ::hrv)
        assertEquals(expected, r.ring.sent)
        assertNull(report.aborted)
        assertEquals(SyncMode.REGULAR, report.mode)
        assertEquals(2, report.days)
        assertTrue(report.bulkOk)
        assertEquals(0xF4, report.payloadSize)
        assertNull(report.skippedDe5bReason)
        // sync_state moved on; the run is finished cleanly
        assertNotNull(r.extra.syncState(1, "regular"))
        assertNull(r.store.runs.single().note)
    }

    @Test
    fun aSecondRegularSyncSkipsTheIdentityStepAndAsksForNewerWorkoutsOnly() = runTest {
        val r = rig()
        seedLastRegular(r.extra, 0)
        seedIdentified(r.extra)
        r.extra.workouts[0x6b0e966cL] = RecordingExtraStore.StoredWorkout(workout(0x6b0e966cL), hrFetched = true)
        sync(r, SyncMode.REGULAR)
        val sent = r.ring.sent
        assertTrue(identity.none { it in sent })
        assertTrue(Protocol.workoutListRequest(0x6b0e966cL).hex() in sent)
        // dsl = 0: D = 1 (days 0 and 1 always), sleep / temperature 1 day
        assertTrue(Protocol.sleepRequest(1, naps = true).hex() in sent)
        assertEquals(perDay(0..1, ::hourly, ::hr, ::stress, ::hrv), sent.takeLast(8))
    }

    @Test
    fun quickSyncReadsSettingsTodaySleepOfOneDayAndDaysZeroAndOne() = runTest {
        val r = rig()
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.QUICK)
        val expected = listOf(setTime) + BulkFakeRing.settingsReads() + listOf(
            today48, Protocol.sleepRequest(1, naps = true).hex(),
        ) + perDay(0..1, ::hourly, ::hr, ::stress, ::hrv)
        assertEquals(expected, r.ring.sent)
        assertEquals(1, report.days)
        assertNotNull(r.extra.syncState(1, "quick"))
        assertNull(r.extra.syncState(1, "regular"))
    }

    @Test
    fun fullSyncAsksForEverythingTheRingKeepsWithTheFastLinkAroundIt() = runTest {
        val r = rig()
        val report = sync(r, SyncMode.FULL, fast = true)
        val expected = listOf(setTime, Protocol.linkSpeedRequest(true).hex()) + identity +
            BulkFakeRing.settingsReads() + listOf(
                today48,
                "bc2a0100ff00ff",
                "bc2702008180ff01",
            ) + (0..15).map { Protocol.sleepRecordRequest(it).hex() } + listOf(
                "bc2501003f4206",
                "bc410400002400000000",
            ) + perDay(0..15, ::hourly, ::hr, ::stress, ::hrv) + listOf(Protocol.linkSpeedRequest(false).hex())
        assertEquals(expected, r.ring.sent)
        assertTrue(report.fastLink)
        assertEquals(15, report.days)
        assertNotNull(r.extra.syncState(1, "full"))
    }

    @Test
    fun theFastLinkIsOnlyForFullSyncs() = runTest {
        val r = rig()
        seedLastRegular(r.extra, 1)
        sync(r, SyncMode.REGULAR, fast = true)
        assertTrue(r.ring.sent.none { it.startsWith("c3") })
    }

    @Test
    fun aDropDuringAFastFullSyncSendsNoC302AndKeepsSyncStateUntouched() = runTest {
        val r = rig { link, ring ->
            ring.v1[Protocol.OP_HRV_HISTORY] = { link.drop(); emptyList() }
        }
        val report = sync(r, SyncMode.FULL, fast = true)
        assertNotNull(report.aborted)
        assertEquals(Protocol.linkSpeedRequest(true).hex(), r.ring.sent[1])
        assertTrue(r.ring.sent.none { it == Protocol.linkSpeedRequest(false).hex() })
        assertNull(r.extra.syncState(1, "full"))
    }

    // ------------------------------------------------------------ MTU gate

    @Test
    fun aSmallPacketSizeSkipsEveryDe5bTypeAndFetchesActivityWith43() = runTest {
        val r = rig { _, ring -> ring.payloadSize = 0x14 }
        seedLastRegular(r.extra, 1)
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.REGULAR)
        assertTrue(r.ring.sentBulk.isEmpty())
        assertFalse(report.bulkOk)
        assertEquals(0x14, report.payloadSize)
        assertTrue(report.skippedDe5bReason!!.startsWith("DE5B skipped: payload size 0x14"), report.skippedDe5bReason)
        assertEquals((0..2).map { Protocol.activityHistoryRequest(it).hex() }, r.link.writesWithOpcode(Protocol.OP_ACTIVITY_HISTORY).map { it.hex() })
        for (type in listOf("spo2", "sleep", "sleep_raw", "temperature", "workouts")) {
            assertTrue(report.types.getValue(type).warnings.single().startsWith("not requested: DE5B skipped"), type)
        }
        assertTrue("NOTE: DE5B skipped" in report.format())
        // MTU unknown: no re-send of 01
        assertEquals(1, r.link.writesWithOpcode(Protocol.OP_SET_TIME).size)
    }

    @Test
    fun aLowPacketSizeAtAnMtuBelow256SendsTheClockOnceMore() = runTest {
        var setTimes = 0
        val r = rig { link, ring ->
            link.mtu = 247
            ring.payloadSize = 0x14
            ring.v1[Protocol.OP_SET_TIME] = { if (setTimes++ == 0) null else listOf(pkt("2f f4"), pkt("01 01 00 00 02 00 00 00 00 01 00 20 00 00 30")) }
        }
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.QUICK)
        assertEquals(2, r.link.writesWithOpcode(Protocol.OP_SET_TIME).size)
        assertTrue(report.bulkOk) // the second 2f was big enough
        assertTrue(Protocol.sleepRequest(1, naps = true).hex() in r.ring.sentBulk)
    }

    @Test
    fun anMtuOf256OrMoreIsNotHelpedByAResendAndTheReportSaysWhy() = runTest {
        val r = rig { link, ring ->
            link.mtu = 517
            ring.payloadSize = 0x14
        }
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.QUICK)
        assertEquals(1, r.link.writesWithOpcode(Protocol.OP_SET_TIME).size)
        assertFalse(report.bulkOk)
        assertTrue("MTU 517 >= 256: the ring truncates it" in report.skippedDe5bReason!!, report.skippedDe5bReason)
    }

    // --------------------------------------------------------- end markers

    @Test
    fun theNapFrameComesFirstAndThe27FrameEndsTheExchangeAtOnce() = runTest {
        val r = rig { _, ring ->
            ring.chunkSize = 20
            ring.bulk[Protocol.BIGDATA_TYPE_SLEEP] = {
                listOf(
                    big(Protocol.BIGDATA_TYPE_NAPS, hx("01 00 08 b4 00 f0 00 02 1e 00 0f 03 0f")),
                    big(Protocol.BIGDATA_TYPE_SLEEP, hx("01 00 08 37 00 d1 01 02 c8 03 d2")),
                )
            }
        }
        seedIdentified(r.extra)
        val begun = testScheduler.currentTime
        val report = sync(r, SyncMode.QUICK)
        assertEquals(1, r.ring.sentBulk.count { it.startsWith("bc27") })
        assertEquals(1, report.types.getValue("sleep").requested)
        assertEquals(1, report.types.getValue("sleep").answered)
        assertTrue(report.types.getValue("sleep").warnings.none { "end marker" in it || "no answer" in it })
        // no idle timeout was sat out for the sleep request (every other request answers at once too)
        assertTrue(testScheduler.currentTime - begun < 30_000, "${testScheduler.currentTime - begun} ms")
    }

    @Test
    fun aMissingEndMarkerIsRetriedThenTheLegacyFormThenOneDay() = runTest {
        val r = rig { _, ring ->
            // only the nap frame ever comes: no 27 frame, no end marker
            ring.bulk[Protocol.BIGDATA_TYPE_SLEEP] = { listOf(big(Protocol.BIGDATA_TYPE_NAPS, hx("00"))) }
        }
        seedLastRegular(r.extra, 2)
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.REGULAR)
        assertEquals(
            listOf(
                Protocol.sleepRequest(3, true), Protocol.sleepRequest(3, true),
                Protocol.sleepRequest(3, false), Protocol.sleepRequest(1, false),
            ).map { it.hex() },
            r.ring.sentBulk.filter { it.startsWith("bc27") },
        )
        val sleep = report.types.getValue("sleep")
        assertEquals(1, sleep.requested)
        assertEquals(0, sleep.answered)
        assertTrue(sleep.warnings.single().endsWith("(after 4 attempts)"), sleep.warnings.toString())
        assertNull(report.aborted)
    }

    @Test
    fun temperatureWithSevenFramesIsOneRequestEndingOnTheDayZeroFrame() = runTest {
        val r = rig { _, ring -> ring.chunkSize = 60 }
        val report = sync(r, SyncMode.FULL)
        val temp = report.types.getValue("temperature")
        assertEquals(listOf("bc2501003f4206"), r.ring.sentBulk.filter { it.startsWith("bc25") })
        assertEquals(1, temp.requested)
        assertEquals(1, temp.answered)
        assertTrue(temp.warnings.none { "end marker" in it }, temp.warnings.toString())
    }

    @Test
    fun aBadCrcIsRetriedOnceThenWithOneDayThenTheTypeIsSkipped() = runTest {
        val r = rig { _, ring ->
            ring.bulk[Protocol.BIGDATA_TYPE_TEMPERATURE] = { req ->
                val d = req[6].toInt()
                (d downTo 0).map { BulkFakeRing.badCrc(big(Protocol.BIGDATA_TYPE_TEMPERATURE, byteArrayOf(it.toByte(), 0x1e))) }
            }
        }
        seedLastRegular(r.extra, 3)
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.REGULAR)
        assertEquals(
            listOf(Protocol.temperatureRequest(4), Protocol.temperatureRequest(4), Protocol.temperatureRequest(1)).map { it.hex() },
            r.ring.sentBulk.filter { it.startsWith("bc25") },
        )
        val temp = report.types.getValue("temperature")
        assertTrue(temp.warnings.single().contains("CRC mismatch"), temp.warnings.toString())
        assertEquals(0, temp.samples)
        // the sync went on
        assertTrue(r.ring.sentBulk.any { it.startsWith("bc41") })
        assertNull(report.aborted)
    }

    @Test
    fun aStatusFrameSkipsTheTypeWithoutARetry() = runTest {
        val r = rig { _, ring -> ring.bulk[Protocol.BIGDATA_TYPE_SPO2] = { listOf(BulkFakeRing.status(Protocol.BIGDATA_TYPE_SPO2, 2)) } }
        seedLastRegular(r.extra, 1)
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.REGULAR)
        assertEquals(1, r.ring.sentBulk.count { it.startsWith("bc2a") })
        val spo2 = report.types.getValue("spo2")
        assertEquals(1, spo2.answered)
        assertEquals(listOf("2a ff: status 2 from the ring; the type is skipped"), spo2.warnings)
    }

    @Test
    fun hourlyNoRecordAnswersShapedLikeStatus1To3AreNotStatusAndLaterDaysAreStillAsked() = runTest {
        val r = rig() // the default 12 answer is the 1-byte [d] "no record" frame
        val report = sync(r, SyncMode.FULL)
        assertEquals((0..15).map { hourly(it) }, r.ring.sentBulk.filter { it.startsWith("bc12") })
        val activity = report.types.getValue("activity")
        assertEquals(16, activity.requested)
        assertEquals(16, activity.answered)
        assertEquals(emptyList(), activity.warnings)
    }

    @Test
    fun aRealStatusForAnHourlyRequestStopsThatType() = runTest {
        val r = rig { _, ring ->
            ring.bulk[Protocol.BIGDATA_TYPE_HOURLY] = { req ->
                if (req[6].toInt() == 2) listOf(BulkFakeRing.status(Protocol.BIGDATA_TYPE_HOURLY, 3)) else null
            }
        }
        sync(r, SyncMode.FULL)
        assertEquals((0..2).map { hourly(it) }, r.ring.sentBulk.filter { it.startsWith("bc12") })
    }

    @Test
    fun aWorkoutListStatusFrameEndsTheExchangeAtOnceAndAsksNoHr() = runTest {
        val r = rig { _, ring ->
            ring.bulk[Protocol.BIGDATA_TYPE_WORKOUTS_REQ] = { listOf(BulkFakeRing.status(Protocol.BIGDATA_TYPE_WORKOUTS_REQ, 2)) }
        }
        r.extra.workouts[0x6b0e966cL] = RecordingExtraStore.StoredWorkout(workout(0x6b0e966cL))
        seedLastRegular(r.extra, 0)
        seedIdentified(r.extra)
        val before = testScheduler.currentTime
        val report = sync(r, SyncMode.REGULAR)
        assertEquals(1, r.ring.sentBulk.count { it.startsWith("bc41") })
        assertTrue(r.ring.sentBulk.none { it.startsWith("bc43") })
        assertTrue("status 2" in report.types.getValue("workouts").warnings.single())
        assertTrue(testScheduler.currentTime - before < 20_000)
    }

    @Test
    fun aWorkoutHrHeaderWithZeroChunksIsCompleteAtOnceAndMarksTheWorkoutFetched() = runTest {
        val start = 0x6b0e966cL
        val r = rig { _, ring ->
            ring.bulk[Protocol.BIGDATA_TYPE_WORKOUT_HR_REQ] = {
                listOf(big(Protocol.BIGDATA_TYPE_WORKOUT_HR_HEAD, hx("00 00 00 01 01 11")))
            }
        }
        r.extra.workouts[start] = RecordingExtraStore.StoredWorkout(workout(start))
        seedLastRegular(r.extra, 0)
        seedIdentified(r.extra)
        sync(r, SyncMode.REGULAR)
        assertEquals(listOf(Protocol.workoutHrRequest(7, start).hex()), r.ring.sentBulk.filter { it.startsWith("bc43") })
        val w = r.extra.workouts.getValue(start)
        assertTrue(w.hrFetched)
        assertEquals(emptyList(), w.hr!!.bpm)
    }

    @Test
    fun aWorkoutTheRingDoesNotKnowIsMarkedSoItIsNotAskedForever() = runTest {
        val start = 0x6b0e966cL
        val r = rig() // default 43 answer: 44 status 1 (not found)
        r.extra.workouts[start] = RecordingExtraStore.StoredWorkout(workout(start))
        seedLastRegular(r.extra, 0)
        seedIdentified(r.extra)
        sync(r, SyncMode.REGULAR)
        sync(r, SyncMode.REGULAR)
        assertEquals(1, r.ring.sentBulk.count { it.startsWith("bc43") })
        assertTrue(r.extra.workouts.getValue(start).hrFetched)
    }

    // --------------------------------------------------- store and decode

    private fun goldenSamples(g: Golden, vararg kinds: String): Map<Triple<Long, String, String>, StoredSample> =
        g.requests.filter { it.kind in kinds }.flatMap { it.samples }.associate { s ->
            val (startUtc, offset) = UtcTime.localToUtc(s.start, g.zone)
            Triple(1L, s.metric, startUtc) to StoredSample(s.metric, startUtc, s.durationS, s.value, offset)
        }

    private suspend fun TestScope.goldenSync(name: String, bulk: Boolean): Pair<Golden, Rig> {
        val g = Golden(name)
        val r = rig { _, ring ->
            ring.useGolden(g)
            if (!bulk) ring.payloadSize = 0x14
        }
        // dsl so that D = the capture's day depth
        val then = LocalDateTime(g.now.date.minus(g.days - 1, DateTimeUnit.DAY), g.now.time)
        r.extra.setSyncState(1, "regular", UtcTime.localToUtc(then, g.zone).first, null)
        val report = syncAll(r.connection, r.store, r.extra, g.now, g.zone, SyncMode.REGULAR, null, timeSource = testTimeSource)
        assertNull(report.aborted, name)
        assertEquals(g.days, report.days, name)
        return g to r
    }

    @Test
    fun theOvernightCaptureStoresWhatThePythonToolStoredForTheSixteenByteTypesAndSpo2() = runTest {
        val (g, r) = goldenSync("overnight", bulk = true)
        val expected = goldenSamples(g, "hr", "stress", "hrv", "spo2")
        val got = r.store.samples.filterValues { it.metric in setOf("hr", "stress", "hrv", "spo2_min", "spo2_max") }
        assertEquals(expected, got)
        val byMetric = got.values.groupingBy { it.metric }.eachCount()
        assertEquals(175, byMetric["hr"])
        assertEquals(20, byMetric["stress"])
        assertEquals(13, byMetric["hrv"])
        assertEquals(16, byMetric["spo2_min"])
    }

    @Test
    fun withBigDataOffTheActivityComesFrom43AsBefore() = runTest {
        for (name in listOf("overnight", "worn-sync", "after-fw-sync")) {
            val (g, r) = goldenSync(name, bulk = false)
            val expected = goldenSamples(g, "activity", "hr", "stress", "hrv")
            assertEquals(expected, r.store.samples.toMap(), name)
        }
    }

    @Test
    fun theOvernightSleepAndTemperatureAreStoredWhenTheBulkDecodersAreIn() = runTest {
        // Needs the bulk decoders decodeSleepFrames / decodeTemperatureFrames (stubs return nothing until merged).
        val g = Golden("overnight")
        val sleepFrames = g.requests.first { it.kind == "sleep" }.rx.map { it.second }
        val tempFrames = g.requests.first { it.kind == "temperature" }.rx.map { it.second }
        assumeTrue(decodeSleepFrames(sleepFrames, g.today, mutableListOf()).isNotEmpty(), "WP1 bulk decoders not merged yet")
        assumeTrue(decodeTemperatureFrames(tempFrames, g.today, mutableListOf()).isNotEmpty(), "WP1 bulk decoders not merged yet")
        val (_, r) = goldenSync("overnight", bulk = true)
        assertEquals(1, r.store.sleeps.size)
        assertEquals(goldenSamples(g, "temperature"), r.store.samples.filterValues { it.metric == "skin_temp_c" })
        assertTrue(r.store.samples.values.any { it.metric == "skin_temp_est_c" })
    }

    @Test
    fun theSameLiveRecordInTheNapFrameAndThe27FrameIsStoredOnce() = runTest {
        val block = hx("01 00 08 37 00 d1 01 02 c8 03 d2")
        val probe = decodeSleepFrames(listOf(big(0x3E, block), big(0x27, block)), today, mutableListOf())
        assumeTrue(probe.isNotEmpty(), "WP1 bulk decoders not merged yet")
        val r = rig { _, ring ->
            ring.bulk[Protocol.BIGDATA_TYPE_SLEEP] = { listOf(big(Protocol.BIGDATA_TYPE_NAPS, block), big(Protocol.BIGDATA_TYPE_SLEEP, block)) }
        }
        seedIdentified(r.extra)
        sync(r, SyncMode.QUICK)
        assertEquals(1, r.store.sleeps.size)
    }

    @Test
    fun napsBeforeANoMainSleep27FrameAreStillStored() = runTest {
        val block = hx("01 00 08 37 00 d1 01 02 c8 03 d2")
        val probe = decodeSleepFrames(listOf(big(0x3E, block), BulkFakeRing.status(0x27, 0)), today, mutableListOf())
        assumeTrue(probe.isNotEmpty(), "the nap block decodes")
        val r = rig { _, ring ->
            ring.bulk[Protocol.BIGDATA_TYPE_SLEEP] = { listOf(big(Protocol.BIGDATA_TYPE_NAPS, block), BulkFakeRing.status(Protocol.BIGDATA_TYPE_SLEEP, 0)) }
        }
        seedIdentified(r.extra)
        sync(r, SyncMode.QUICK)
        assertEquals(1, r.store.sleeps.size)
    }

    @Test
    fun theCursorDoesNotAdvanceWhenTypesWereSkippedSoTheNextSyncAsksTheOlderDaysAgain() = runTest {
        val r = rig { _, ring -> ring.payloadSize = 0x14 } // big data off: every DE5B type waits
        seedLastRegular(r.extra, 1)
        seedIdentified(r.extra)
        val before = r.extra.syncState(1, "regular")
        val first = sync(r, SyncMode.REGULAR)
        assertNull(first.aborted)
        assertEquals(before, r.extra.syncState(1, "regular"))
        assertTrue(first.notes.any { it.startsWith("not every day was fetched") }, first.notes.toString())
        // Next sync with big data working: still 2 nights (dsl 1), not 1.
        r.ring.payloadSize = 0xF4
        r.link.written.clear()
        val second = sync(r, SyncMode.REGULAR)
        assertTrue(Protocol.sleepRequest(2, naps = true).hex() in r.ring.sentBulk, r.ring.sentBulk.toString())
        assertTrue(Protocol.temperatureRequest(2).hex() in r.ring.sentBulk)
        assertTrue(second.notes.none { it.startsWith("not every day was fetched") }, second.notes.toString())
        assertTrue(r.extra.syncState(1, "regular") != before)
    }

    @Test
    fun aSilentHistoryTypeHoldsTheCursor() = runTest {
        val r = rig { _, ring -> ring.silentV1.add(Protocol.OP_HRV_HISTORY) }
        seedLastRegular(r.extra, 1)
        seedIdentified(r.extra)
        val before = r.extra.syncState(1, "regular")
        sync(r, SyncMode.REGULAR)
        assertEquals(before, r.extra.syncState(1, "regular"))
    }

    @Test
    fun aRingOfAnotherFirmwareFamilyGetsNoneOfTheSpec05Commands() = runTest {
        val r = rig { link, _ -> link.hardware = "RT11CR_V1.0" }
        val report = sync(r, SyncMode.FULL, desired = desired, fast = true)
        assertNull(report.aborted)
        val ops = r.link.written.map { it.second[0].toInt() and 0xFF }.toSet()
        for (op in listOf(0x0a, 0x3b, 0x48, 0x93, 0x9e, 0x3c, 0xc3)) assertFalse(op in ops, "opcode ${"%02x".format(op)} was sent")
        assertTrue(r.link.written.none { it.second.hex().startsWith("2102") }, "goals write")
        for (bulk in listOf("bc5a", "bc11", "bc12", "bc41", "bc43")) {
            assertTrue(r.ring.sentBulk.none { it.startsWith(bulk) }, "$bulk was sent")
        }
        assertTrue(r.ring.sentBulk.none { it == Protocol.sleepRequest(0xFF, naps = true).hex() })
        assertTrue(Protocol.sleepRequest(0xFF, naps = false).hex() in r.ring.sentBulk, r.ring.sentBulk.toString())
        assertTrue(r.link.writesWithOpcode(Protocol.OP_ACTIVITY_HISTORY).isNotEmpty()) // activity from 43
    }

    @Test
    fun aSettingWhoseReadGotNoAnswerIsNotWrittenBlind() = runTest {
        val r = rig { _, ring -> ring.stressOn = true; ring.silentV1.add(SettingKind.HRV.opcode) }
        seedLastRegular(r.extra, 1)
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.REGULAR, desired = desired)
        assertFalse("hrv" in report.settingsWritten, report.settingsWritten.toString())
        assertTrue(r.link.written.none { it.second.hex().startsWith("3802") })
        assertTrue(report.types.getValue("settings").warnings.any { it == "hrv: not written: the read got no answer" })
        assertTrue("hr" in report.settingsWritten) // the others still follow the desired state
    }

    @Test
    fun hourlyActivityFallsBackTo43WhenTwelveFailsAndRemembersIt() = runTest {
        val r = rig { _, ring -> ring.silentBulk.add(Protocol.BIGDATA_TYPE_HOURLY) }
        seedLastRegular(r.extra, 1)
        seedIdentified(r.extra)
        sync(r, SyncMode.REGULAR)
        assertEquals((0..2).map { Protocol.activityHistoryRequest(it).hex() }, r.link.writesWithOpcode(Protocol.OP_ACTIVITY_HISTORY).map { it.hex() })
        assertEquals("43", r.extra.latestDeviceInfo(1, "activity_source"))
        r.link.written.clear()
        sync(r, SyncMode.REGULAR)
        assertTrue(r.ring.sentBulk.none { it.startsWith("bc12") }) // later syncs start with 43
    }

    @Test
    fun todayTotalsAndIdentityAreStoredInTheExtraStore() = runTest {
        val r = rig()
        sync(r, SyncMode.REGULAR)
        val totals = r.extra.totals.single()
        assertEquals("48", totals.source)
        assertEquals(1234, totals.totals.steps)
        assertEquals(56000, totals.totals.caloriesCal)
        assertEquals(today, totals.localDate)
        val kinds = r.extra.info.map { it.kind }.toSet()
        for (k in listOf("dis_hw", "dis_fw", "caps_01", "payload_2f", "model_9e", "features_3c")) assertTrue(k in kinds, "$k in $kinds")
        assertEquals("R09", r.extra.latestDeviceInfo(1, "model_9e"))
        assertEquals("244", r.extra.latestDeviceInfo(1, "payload_2f"))
        // every setting read was logged
        assertEquals(
            listOf("hr", "spo2", "stress", "hrv", "temperature", "goals", "profile", "tap_mode"),
            r.extra.settings.filter { it.action == "read" }.map { it.kind },
        )
    }

    @Test
    fun aQuickSyncLogsOnlySettingsThatChanged() = runTest {
        val r = rig()
        seedIdentified(r.extra)
        sync(r, SyncMode.QUICK)
        val first = r.extra.settings.size
        assertEquals(8, first)
        sync(r, SyncMode.QUICK)
        assertEquals(first, r.extra.settings.size)
        r.ring.tapMode = 10
        sync(r, SyncMode.QUICK)
        assertEquals(listOf("tap_mode"), r.extra.settings.drop(first).map { it.kind })
    }

    // ------------------------------------------------------------ settings

    private val desired = DesiredRingSettings(
        hrEnabled = true, hrInterval = 5, spo2 = false, stress = true, hrv = true, temperature = true,
        goals = Goals(8000, 400000, 5000, 0, 0, ""), profile = Profile(0, 0, 1, 40, 180, 80),
    )

    @Test
    fun desiredSettingsAreWrittenOnlyWhereTheyDifferAndReadBack() = runTest {
        val r = rig { _, ring -> ring.stressOn = true; ring.profile = Profile(0, 0, 0, 33, 170, 65) }
        seedLastRegular(r.extra, 1)
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.REGULAR, desired = desired)
        assertEquals(listOf("hr", "hrv", "temperature", "goals", "profile"), report.settingsWritten)
        val sent = r.ring.sent
        val writes = listOf(
            Protocol.settingWriteRequest(SettingKind.HR, true, 5),
            Protocol.settingReadRequest(SettingKind.HR),
            Protocol.settingWriteRequest(SettingKind.HRV, true),
            Protocol.settingReadRequest(SettingKind.HRV),
            Protocol.settingWriteRequest(SettingKind.TEMPERATURE, true),
            Protocol.settingReadRequest(SettingKind.TEMPERATURE),
            Protocol.goalsWriteRequest(Goals(8000, 400000, 5000, 120, 480, "")),
            Protocol.goalsReadRequest(),
            Protocol.profileWriteRequest(desired.profile!!),
            Protocol.profileReadRequest(),
        ).map { it.hex() }
        val start = 1 + BulkFakeRing.settingsReads().size
        assertEquals(writes, sent.subList(start, start + writes.size))
        assertEquals(today48, sent[start + writes.size])
        assertTrue(r.ring.hrOn && r.ring.hrInterval == 5 && r.ring.hrvOn && r.ring.temperatureOn)
        assertEquals(8000, r.ring.goals.steps)
        assertEquals(120, r.ring.goals.sportMinutes) // the firmware defaults for the minute goals
        assertEquals(40, r.ring.profile.age)
        assertFalse(report.ringResetSuspected)
        val actions = r.extra.settings.filter { it.kind == "hr" }.map { it.action }
        assertEquals(listOf("read", "write", "readback"), actions)
        assertEquals(emptyList(), report.types.getValue("settings").warnings)

        // a second sync writes nothing
        val before = r.ring.sent.size
        val again = sync(r, SyncMode.REGULAR, desired = desired)
        assertEquals(emptyList(), again.settingsWritten)
        assertTrue(r.ring.sent.drop(before).none { it.startsWith("1602") || it.startsWith("2102") || it.startsWith("0a02") })
    }

    @Test
    fun noDesiredStateWritesNothing() = runTest {
        val r = rig()
        seedLastRegular(r.extra, 1)
        val report = sync(r, SyncMode.REGULAR, desired = null)
        assertEquals(emptyList(), report.settingsWritten)
        assertTrue(r.link.written.none { (it.second[0].toInt() and 0xFF) in setOf(0x16, 0x2c, 0x36, 0x38, 0x3a, 0x21, 0x0a) && it.second[1].toInt() == 2 })
    }

    @Test
    fun aRingThatReadsLikeAFactoryResetIsReportedAndTheDesiredStateReapplied() = runTest {
        val r = rig() // the fake starts in the factory state
        seedLastRegular(r.extra, 1)
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.REGULAR, desired = desired)
        assertTrue(report.ringResetSuspected)
        assertNotNull(r.extra.meta(META_LAST_RESET_SUSPECTED))
        val note = r.extra.gestureEvents.single()
        assertEquals("system", note.kind)
        assertEquals("note:ring_reset_suspected", note.result)
        assertTrue(r.ring.hrOn)
        assertTrue("factory reset" in report.format())
    }

    @Test
    fun aQuickSyncNeverWritesSettings() = runTest {
        val r = rig()
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.QUICK, desired = desired)
        assertEquals(emptyList(), report.settingsWritten)
        assertFalse(r.ring.hrOn)
    }

    // ---------------------------------------------------------- midnight

    @Test
    fun aSyncThatRunsOverMidnightFetchesTodayAndYesterdayAgainUnderTheNewDate() = runTest {
        val late = LocalDateTime(2026, 11, 30, 23, 59, 58)
        val r = rig { _, ring -> ring.silentV1.add(Protocol.OP_FEATURES) } // a silent 3c costs 3 s + retry-free wait
        seedLastRegular(r.extra, 1, late)
        val report = sync(r, SyncMode.REGULAR, at = late)
        val next = LocalDate(2026, 12, 1)
        val sent = r.ring.sent
        // the day-relative requests after midnight were not sent in the first pass ...
        assertTrue(report.types.getValue("hrv").warnings.any { it.startsWith("the date changed during the sync") })
        // ... and the redo asked days 0 and 1 of the new date
        val redo = listOf(today48, Protocol.sleepRequest(1, naps = true).hex()) +
            listOf(hourly(0), hourly(1), hr(0, next), hr(1, next), stress(0), stress(1), hrv(0), hrv(1))
        assertEquals(redo, sent.takeLast(redo.size))
        assertTrue(report.notes.any { "the date changed during the sync (now 2026-12-01)" in it })
        assertNull(report.aborted)
    }

    // ------------------------------------------- notes about the whole run

    @Test
    fun aSyncInAnotherTimeZoneThanThePreviousOneSaysSo() = runTest {
        val store = MemoryStore()
        val first = sync(rig(store), SyncMode.QUICK, z = ZoneOffset.ofHours(-5))
        assertEquals(emptyList(), first.notes)
        val same = sync(rig(store), SyncMode.QUICK, z = ZoneOffset.ofHours(-5))
        assertEquals(emptyList(), same.notes)
        val moved = sync(rig(store), SyncMode.QUICK, z = ZoneOffset.ofHours(-8))
        assertEquals(1, moved.notes.size)
        assertTrue("UTC-05:00 then, UTC-08:00 for the same moment now" in moved.notes.single(), moved.notes.single())
        assertNull(moved.aborted)
        assertNull(store.runs.last().note)
    }

    @Test
    fun aSyncDuringWhichTheAppLeftTheForegroundIsMarkedAsPossiblyIncomplete() = runTest {
        val r = rig()
        var left = false
        r.ring.v1[Protocol.OP_STRESS_HISTORY] = { left = true; null }
        val report = sync(r, SyncMode.QUICK, leftForeground = { left })
        assertNull(report.aborted)
        assertTrue(report.notes.single().startsWith("the app was in the background during part of this sync"))
        assertEquals(BACKGROUND_NOTE, r.store.runs.single().note)
    }

    // ---------------------------------------------- the 16-byte retry rules

    @Test
    fun silenceGetsOneRetryThenTheTypeIsGivenUpAfterTwoSilentRequests() = runTest {
        val r = rig { _, ring -> ring.silentV1.add(Protocol.OP_HRV_HISTORY) }
        seedLastRegular(r.extra, 2) // D = 3: days 0..3
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.REGULAR)
        assertEquals(listOf(hrv(0), hrv(0), hrv(1)), r.link.writesWithOpcode(Protocol.OP_HRV_HISTORY).map { it.hex() })
        val t = report.types.getValue("hrv")
        assertEquals(2, t.requested)
        assertEquals(0, t.answered)
        assertEquals(
            listOf("${day(0)} (0 days ago): no answer", "${day(1)} (1 days ago): no answer", "2 requests in a row got no answer; skipped the other 2"),
            t.warnings,
        )
        assertNull(report.aborted)
    }

    @Test
    fun aRefusedRequestIsNeverSentAgainAndTheRestOfThatTypeIsNotAsked() = runTest {
        val r = rig { _, ring -> ring.v1[Protocol.OP_STRESS_HISTORY] = { listOf(pkt("b7 ee")) } }
        seedLastRegular(r.extra, 1)
        seedIdentified(r.extra)
        val report = sync(r, SyncMode.REGULAR)
        assertEquals(1, r.link.writesWithOpcode(Protocol.OP_STRESS_HISTORY).size)
        assertEquals(
            listOf("${day(0)} (0 days ago): refused by the ring (error reply); the other 2 requests were not sent"),
            report.types.getValue("stress").warnings,
        )
    }

    @Test
    fun aDisconnectCutsTheSyncShortAndKeepsWhatWasStored() = runTest {
        val g = Golden("overnight")
        val r = rig { link, ring ->
            ring.useGolden(g)
            ring.v1[Protocol.OP_STRESS_HISTORY] = {
                backgroundScope.launch { delay(50); link.drop() }
                emptyList()
            }
        }
        val begun = testScheduler.currentTime
        val report = syncAll(r.connection, r.store, r.extra, g.now, g.zone, SyncMode.REGULAR, null, timeSource = testTimeSource)
        assertTrue(report.aborted!!.startsWith("RingError: The ring disconnected. (during: stress: "), report.aborted)
        assertEquals("aborted: ${report.aborted}", r.store.runs.single().note)
        assertTrue(r.store.samples.values.any { it.metric == "hr" }) // stored before the drop
        assertNull(r.extra.syncState(1, "regular"))
        assertTrue(testScheduler.currentTime - begun < 120_000)
        assertTrue("SYNC ABORTED" in report.format())
    }

    @Test
    fun aPushDuringTheSyncIsNotTakenForAReply() = runTest {
        val r = rig { _, ring ->
            ring.v1[Protocol.OP_TODAY] = { listOf(pkt("73 0c 50 00"), pkt("73 12 00 04 d2 01 00 86 00 04 e8")) + listOf(pkt("48 00 00 0a 00 00 00 00 00 64 00 00 0a 00 01")) }
        }
        val pushes = mutableListOf<dev.ringlab.core.RingPush>()
        r.connection.onPush = { pushes.add(it) }
        seedIdentified(r.extra)
        sync(r, SyncMode.QUICK)
        assertEquals(10, r.extra.totals.single().totals.steps)
        // the 2f before the clock reply is a push too
        assertEquals(listOf("PacketSize", "Battery", "LiveActivity"), pushes.map { it.javaClass.simpleName })
    }

    // --------------------------------------------------------- the wrapper

    @Test
    fun theOldSyncRingEntryRunsARegularSyncWithItsDayDepthAndNoExtraStore() = runTest {
        val r = rig()
        val report = syncRing(r.connection, r.store, now, zone, days = 1, timeSource = testTimeSource)
        val expected = listOf(
            setTime, "bc2a0100ff00ff", Protocol.sleepRequest(1, naps = true).hex(), Protocol.temperatureRequest(1).hex(),
        ) + perDay(0..1, ::hourly, ::hr, ::stress, ::hrv)
        assertEquals(expected, r.ring.sent)
        assertEquals(SyncMode.REGULAR, report.mode)
        assertEquals(1, report.days)
        assertNull(report.aborted)
    }

    /** A sleep big-data frame with one night ending today (PhoneTestFixesTest's layout). */
    private fun sleepFrame(startMin: Int, endMin: Int, stages: List<Pair<Int, Int>>): ByteArray {
        var body = byteArrayOf((startMin and 0xFF).toByte(), (startMin shr 8).toByte(), (endMin and 0xFF).toByte(), (endMin shr 8).toByte())
        for ((stage, minutes) in stages) body += byteArrayOf(stage.toByte(), minutes.toByte())
        return big(0x27, byteArrayOf(1, 0, body.size.toByte()) + body)
    }

    /** The phone-test sleep rule through the wrapper: the 27 reply is matched by command, not by the old bytes. */
    private suspend fun TestScope.wrapperSyncWithSleep(frame: ByteArray): Pair<SyncReport, MemoryStore> {
        val g = Golden("empty-sync")
        val r = rig { _, ring -> ring.useGolden(g); ring.bulk[Protocol.BIGDATA_TYPE_SLEEP] = { listOf(frame) } }
        return syncRing(r.connection, r.store, g.now, g.zone, days = 0, timeSource = testTimeSource) to r.store
    }

    @Test
    fun theWrapperStillRefusesTheUnwornRingsNight() = runTest {
        val (report, store) = wrapperSyncWithSleep(sleepFrame(18 * 60, 15 * 60 + 59, listOf(2 to 17)))
        val sleep = report.types.getValue("sleep")
        assertEquals(1, sleep.requested)
        assertEquals(1, sleep.answered)
        assertEquals(0, sleep.samples)
        assertTrue(store.sleeps.isEmpty())
        assertEquals(2, sleep.warnings.size, sleep.warnings.toString())
        assertTrue("has stages adding up to 17 min, but start/end are 1319 min apart" in sleep.warnings[0], sleep.warnings[0])
        assertTrue("is not sleep" in sleep.warnings[1] && "NOT stored" in sleep.warnings[1], sleep.warnings[1])
    }

    @Test
    fun theWrapperStillStoresARealNight() = runTest {
        val (report, store) = wrapperSyncWithSleep(sleepFrame(55, 7 * 60 + 45, listOf(2 to 200, 3 to 110, 4 to 100)))
        assertEquals(1, report.types.getValue("sleep").samples)
        assertEquals(emptyList(), report.types.getValue("sleep").warnings)
        assertEquals(1, store.sleeps.size)
    }

    // ------------------------------------------------------------- fetches

    @Test
    fun pushDrivenFetchesSendOnlyTheirOwnRequests() = runTest {
        val r = rig()
        r.connection.setTimeAndCheckBulk(now) // what openRing did: the big-data gate is known
        suspend fun fetch(kind: FetchKind, at: LocalDateTime = now): List<String> {
            r.link.written.clear()
            val report = runFetch(r.connection, r.store, r.extra, kind, at, zone, timeSource = testTimeSource)
            assertNull(report.aborted)
            assertTrue(report.bulkOk)
            return r.ring.sent
        }
        assertEquals(listOf(hr(0)), fetch(FetchKind.HR_TODAY))
        assertEquals(listOf(hourly(0)), fetch(FetchKind.ACTIVITY_TODAY))
        assertEquals(listOf(hourly(0), Protocol.hourlyActivityRequest(1).hex()), fetch(FetchKind.ACTIVITY_TODAY, LocalDateTime(2026, 11, 30, 0, 5)))
        assertEquals(listOf(Protocol.spo2Request(0).hex()), fetch(FetchKind.SPO2_TODAY))
        r.extra.workouts[100L] = RecordingExtraStore.StoredWorkout(workout(100L), hrFetched = true)
        assertEquals(listOf(Protocol.workoutListRequest(100L).hex()), fetch(FetchKind.WORKOUTS))
        // fetches never advance the sync cursors
        assertTrue(r.extra.syncStates.isEmpty())
    }

    private fun workout(start: Long) = Workout(
        startRaw = start, sportType = 7, startLocal = Protocol.workoutLocalStart(start), durationS = 600,
        distanceM = 800, caloriesCal = 40000, avgSpeed = 1, maxSpeedCms = 200, hrAvg = 100, hrMin = 80, hrMax = 130,
        cadence = 100, steps = 1000, tlvHex = "",
    )

    @Test
    fun syncTimeoutsAreTheSpecDefaults() {
        val t = SyncTimeouts()
        assertEquals(listOf(3_000L, 10_000L, 3_000L, 30_000L, 5_000L, 10_000L), listOf(t.v1SingleMs, t.v1MultiTotalMs, t.v1MultiIdleMs, t.de5bTotalMs, t.de5bIdleMs, t.de5bFirstMs))
    }
}
