@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.ble.RingError
import dev.ringlab.app.gesture.ShakeResult
import dev.ringlab.core.HrDayCollector
import dev.ringlab.core.HrvDayCollector
import dev.ringlab.core.RingPush
import dev.ringlab.core.SportCommand
import dev.ringlab.core.Protocol
import dev.ringlab.core.SettingKind
import dev.ringlab.core.UnsafeOpcodeException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RingConnectionTest {
    private val v1 = Protocol.CHAR_NOTIFY_V1
    private val v2 = Protocol.CHAR_NOTIFY_V2
    private val today = LocalDate(2026, 12, 1)

    private val batteryReply = pkt("03 57 00")
    private val batteryPush = pkt("73 0c 57 00")
    private val packetSize = pkt("2f f4")
    private val hrvNoData = pkt("39 ff")

    private fun TestScope.connection(link: FakeLink) = RingConnection(link, testTimeSource)

    private suspend fun TestScope.started(link: FakeLink): RingConnection {
        val c = connection(link)
        c.start()
        link.written.clear()
        return c
    }

    // -- start --

    @Test
    fun startWaitsTwoSecondsThenSendsThePhoneNameFirst() = runTest {
        val link = FakeLink(backgroundScope)
        val writeTimes = mutableListOf<Long>()
        link.beforeWrite = { _, _ -> writeTimes.add(testScheduler.currentTime) }
        connection(link).start()
        assertEquals(1, link.written.size)
        assertEquals(Protocol.CHAR_WRITE_V1, link.written[0].first)
        assertEquals("04020a47420000000000000000000099", link.written[0].second.hex())
        assertEquals(listOf(2000L), writeTimes)
        assertEquals(0, link.closed)
    }

    @Test
    fun aRingWithoutTheCommandCharacteristicIsRefusedAndReleased() = runTest {
        val link = FakeLink(backgroundScope).apply { hasCommandWrite = false }
        val c = connection(link)
        val error = assertFailsWith<RingError> { c.start() }
        assertTrue("does not send commands on the big-data characteristic" in error.message!!)
        assertTrue(link.written.isEmpty())
        assertEquals(1, link.closed)
        assertTrue(c.isDisconnected)

        val neither = FakeLink(backgroundScope).apply { hasCommandWrite = false; hasBigDataWrite = false }
        assertTrue("no ring command characteristic" in assertFailsWith<RingError> { connection(neither).start() }.message!!)
        assertEquals(1, neither.closed)
    }

    @Test
    fun bigDataNeedsBothTheWriteCharacteristicAndItsNotifications() = runTest {
        val link = FakeLink(backgroundScope).apply { notifyChars.remove(Protocol.CHAR_NOTIFY_V2) }
        val c = started(link)
        assertFalse(c.hasBigData)
        assertFailsWith<RingError> { c.bigDataFrames(Protocol.BIGDATA_SLEEP, Protocol.BIGDATA_TYPE_SLEEP) }
        assertTrue(link.written.isEmpty())
    }

    // -- the write guard --

    @Test
    fun nothingThatIsNotOnTheAllowlistReachesTheLink() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val bricker = ByteArray(16).also { it[0] = 0x7f; it[15] = 0x7f } // valid checksum, forbidden opcode
        assertFailsWith<UnsafeOpcodeException> { c.request(bricker, 0x7f) }
        val reset = pkt("ff 66 66")
        assertFailsWith<UnsafeOpcodeException> { c.collect(reset, 0xff, HrvDayCollector(0, today)) }
        val badChecksum = Protocol.batteryRequest().also { it[15] = 0 }
        assertFailsWith<IllegalArgumentException> { c.request(badChecksum, Protocol.OP_BATTERY) }
        assertFailsWith<IllegalArgumentException> { c.request(ByteArray(7), 0x03) }
        // a 16-byte command is not a big-data request, and the other way round
        assertFailsWith<UnsafeOpcodeException> { c.bigDataFrames(Protocol.batteryRequest(), 0x27) }
        assertFailsWith<IllegalArgumentException> { c.request(Protocol.BIGDATA_SLEEP, 0xbc) }
        val almost = Protocol.BIGDATA_SLEEP.also { it[1] = 0x3e }
        assertFailsWith<UnsafeOpcodeException> { c.bigDataFrames(almost, 0x3e) }
        assertTrue(link.written.isEmpty())

        // ... and the permitted ones go to their own characteristic only
        c.request(Protocol.settingReadRequest(SettingKind.HR), Protocol.OP_HR_SETTING, timeoutMs = 10)
        c.bigDataFrames(Protocol.BIGDATA_SLEEP, Protocol.BIGDATA_TYPE_SLEEP, timeoutMs = 10)
        assertEquals(listOf(Protocol.CHAR_WRITE_V1, Protocol.CHAR_WRITE_V2), link.written.map { it.first })
    }

    // -- request --

    @Test
    fun unsolicitedPacketsNeverSatisfyAWait() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        link.onWrite = { _, _ -> listOf(v1 to batteryPush, v1 to packetSize) }
        val begun = testScheduler.currentTime
        assertNull(c.request(Protocol.batteryRequest(), Protocol.OP_BATTERY))
        assertEquals(5000L, testScheduler.currentTime - begun) // the full timeout
        assertEquals(listOf(batteryPush.hex(), packetSize.hex()), c.unsolicited.map { it.hex() })

        link.onWrite = { _, _ -> listOf(v1 to batteryPush, v1 to packetSize, v1 to batteryReply) }
        val reply = assertNotNull(c.battery())
        assertEquals(87, reply.percent)
        assertEquals(4, c.unsolicited.size)
    }

    @Test
    fun anErrorReplyAnswersItsRequest() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        link.onWrite = { _, _ -> listOf(v1 to pkt("83 ee")) }
        val reply = assertNotNull(c.request(Protocol.batteryRequest(), Protocol.OP_BATTERY))
        assertTrue(Protocol.isErrorReply(reply))
        assertNull(c.battery())
    }

    @Test
    fun aDisconnectEndsARequestAtOnce() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        var gone = 0
        c.onGone = { gone++ }
        val begun = testScheduler.currentTime
        launch { delay(100); link.drop() }
        val error = assertFailsWith<RingError> { c.request(Protocol.batteryRequest(), Protocol.OP_BATTERY) }
        assertEquals("The ring disconnected.", error.message)
        assertEquals(100L, testScheduler.currentTime - begun)
        assertEquals(1, gone)
        // and nothing is written to a ring that is gone
        assertFailsWith<RingError> { c.request(Protocol.batteryRequest(), Protocol.OP_BATTERY) }
        assertEquals(1, link.written.size)
    }

    // -- collect --

    @Test
    fun collectFeedsOnlyMatchingPacketsAndStopsWhenTheCollectorIsDone() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        link.onWrite = { _, _ -> listOf(v1 to batteryPush, v1 to hrvNoData, v1 to hrvNoData) }
        val collector = HrvDayCollector(0, today)
        val packet = Protocol.hrvHistoryRequest(0)
        assertTrue(c.collect(packet, Protocol.OP_HRV_HISTORY, collector))
        assertEquals(1, c.lastCollectPackets)
        assertFalse(c.lastCollectRefused)
        assertTrue(collector.empty)
        assertEquals(listOf(batteryPush.hex()), c.unsolicited.map { it.hex() })
    }

    @Test
    fun stalePacketsOfThePreviousRequestAreNotFedToTheNextOne() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val begun = testScheduler.currentTime
        val stale = pkt("39 01 00 31 00 2f")
        // The previous reply is still trickling in when the next request is made.
        backgroundScope.launch {
            repeat(3) {
                delay(200)
                link.push(v1, stale)
            }
        }
        var writtenAt = -1L
        link.beforeWrite = { _, _ -> writtenAt = testScheduler.currentTime - begun }
        link.onWrite = { _, _ -> listOf(v1 to hrvNoData) }
        val collector = HrvDayCollector(1, today)
        assertTrue(c.collect(Protocol.hrvHistoryRequest(1), Protocol.OP_HRV_HISTORY, collector))
        assertTrue(writtenAt >= 900, "the request went out at $writtenAt ms, before the line was quiet")
        assertEquals(1, c.lastCollectPackets)
        assertTrue(collector.empty)
        assertTrue(collector.samples().isEmpty())
        assertEquals(3, c.unsolicited.size)
    }

    @Test
    fun collectGivesUpAfterTheIdleTimeoutAndReportsSilence() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val begun = testScheduler.currentTime
        val collector = HrvDayCollector(0, today)
        assertFalse(c.collect(Protocol.hrvHistoryRequest(0), Protocol.OP_HRV_HISTORY, collector))
        assertEquals(0, c.lastCollectPackets)
        assertFalse(c.lastCollectRefused)
        assertEquals(300L + 8000L, testScheduler.currentTime - begun) // quiet period + idle timeout
    }

    @Test
    fun anErrorReplyEndsCollectAsRefused() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        link.onWrite = { _, _ -> listOf(v1 to pkt("b9 ee")) }
        val collector = HrvDayCollector(0, today)
        assertFalse(c.collect(Protocol.hrvHistoryRequest(0), Protocol.OP_HRV_HISTORY, collector))
        assertTrue(c.lastCollectRefused)
        assertEquals(0, c.lastCollectPackets)
    }

    @Test
    fun aDisconnectEndsCollectAtOnce() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val begun = testScheduler.currentTime
        launch { delay(1000); link.drop() }
        assertFailsWith<RingError> { c.collect(Protocol.hrvHistoryRequest(0), Protocol.OP_HRV_HISTORY, HrvDayCollector(0, today)) }
        assertEquals(1000L, testScheduler.currentTime - begun)
    }

    // -- big data --

    @Test
    fun bigDataFramesAreJoinedFromFragmentsAndFilteredByType() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val sleep = big(Protocol.BIGDATA_TYPE_SLEEP, ByteArray(50) { it.toByte() })
        val other = big(Protocol.BIGDATA_TYPE_SPO2, ByteArray(3))
        link.onWrite = { _, _ ->
            listOf(
                v2 to other, // a frame nobody asked for
                v1 to batteryPush,
                v2 to sleep.copyOfRange(0, 20),
                v2 to sleep.copyOfRange(20, 40),
                v2 to sleep.copyOfRange(40, sleep.size),
            )
        }
        val frames = c.bigDataFrames(Protocol.BIGDATA_SLEEP, Protocol.BIGDATA_TYPE_SLEEP)
        assertEquals(1, frames.size)
        assertContentEquals(sleep, frames[0])
        assertTrue(Protocol.bigDataCrcOk(frames[0]))
        assertEquals(listOf(other.hex(), batteryPush.hex()), c.unsolicited.map { it.hex() })
    }

    @Test
    fun fewerFramesThanAskedForIsNotAnError() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val frame = big(Protocol.BIGDATA_TYPE_TEMPERATURE, ByteArray(4))
        link.onWrite = { _, _ -> listOf(v2 to frame, v2 to frame) }
        val begun = testScheduler.currentTime
        val frames = c.bigDataFrames(Protocol.BIGDATA_TEMPERATURE, Protocol.BIGDATA_TYPE_TEMPERATURE, count = 3)
        assertEquals(2, frames.size)
        assertEquals(300L + 10L + 5000L, testScheduler.currentTime - begun) // quiet + two replies + idle timeout
    }

    @Test
    fun aSilentBigDataRequestReturnsNothingAfterTheFirstTimeout() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val begun = testScheduler.currentTime
        val frames = c.bigDataFrames(Protocol.BIGDATA_SPO2, Protocol.BIGDATA_TYPE_SPO2, firstTimeoutMs = 10_000)
        assertTrue(frames.isEmpty())
        assertEquals(300L + 10_000L, testScheduler.currentTime - begun)
    }

    @Test
    fun aDisconnectEndsABigDataWaitAtOnce() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val waiting = async { runCatching { c.bigDataFrames(Protocol.BIGDATA_SPO2, Protocol.BIGDATA_TYPE_SPO2) } }
        delay(2000)
        link.drop()
        assertTrue(waiting.await().exceptionOrNull() is RingError)
    }

    // -- pushes, exact reply rules, the big-data gate and exchanges --

    @Test
    fun aPushIsHandedToOnPushAndNeverFedToACollector() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val pushes = mutableListOf<RingPush>()
        c.onPush = { pushes.add(it) }
        val day = LocalDate(2026, 12, 1)
        link.onWrite = { _, _ -> listOf(v1 to pkt("39 ff"), v1 to batteryPush, v1 to pkt("73 01"), v1 to hrvNoData) }
        // the HRV collector is done at the first 39 ff; the pushes in between never reach it
        val collector = HrvDayCollector(0, day)
        c.collect(Protocol.hrvHistoryRequest(0), Protocol.OP_HRV_HISTORY, collector, 10_000, 3_000)
        assertEquals(1, c.lastCollectPackets)
        delay(100)
        assertEquals(listOf("Battery", "Stored"), pushes.map { it.javaClass.simpleName })
        assertTrue(c.unsolicited.any { it.contentEquals(batteryPush) })
    }

    @Test
    fun aPushBetweenTheReplyPacketsOfACollectIsNotCounted() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        var pushes = 0
        c.onPush = { pushes++ }
        val day = LocalDate(2026, 12, 1)
        link.onWrite = { _, _ -> listOf(v1 to pkt("15 ff"), v1 to pkt("73 0c 57 00"), v1 to pkt("73 12 00 00 01")) }
        val collector = HrDayCollector(day)
        c.collect(Protocol.hrHistoryNoonRequest(day), Protocol.OP_HR_HISTORY, collector, 10_000, 3_000)
        delay(100)
        assertEquals(1, c.lastCollectPackets)
        assertEquals(2, pushes)
    }

    @Test
    fun theShakePushNeverAnswersAPendingShakeRequest() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        link.onWrite = { _, _ -> listOf(v1 to pkt("02 02")) } // a shake push, no 02 00
        assertEquals(ShakeResult.NO_REPLY, c.setShake(true))
        link.onWrite = { _, _ -> listOf(v1 to pkt("02 02"), v1 to pkt("02 00")) }
        assertEquals(ShakeResult.OK, c.setShake(false))
        link.onWrite = { _, _ -> listOf(v1 to pkt("82 ee")) }
        assertEquals(ShakeResult.REFUSED, c.setShake(true))
        assertEquals(listOf("0204", "0206", "0204"), link.writesWithOpcode(Protocol.OP_SHAKE).map { it.hex().take(4) })
    }

    @Test
    fun aStaleTapModeReadReplyDoesNotSatisfyAPendingWrite() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        // the late answer to an earlier read, then nothing
        link.onWrite = { _, _ -> listOf(v1 to pkt("3b 01 01 0a 01")) }
        assertFalse(c.writeTapMode(10))
        // an echo of another mode does not count either
        link.onWrite = { _, _ -> listOf(v1 to pkt("3b 02 01 05")) }
        assertFalse(c.writeTapMode(10))
        // the right echo does
        link.onWrite = { _, _ -> listOf(v1 to pkt("3b 01 01 00 01"), v1 to pkt("3b 02 01 0a")) }
        assertTrue(c.writeTapMode(10))
        // and a read takes only a read reply
        link.onWrite = { _, _ -> listOf(v1 to pkt("3b 02 01 0a"), v1 to pkt("3b 01 01 0a 01")) }
        val state = assertNotNull(c.readTapMode())
        assertEquals(10, state.mode)
        assertEquals(1, state.sensitivity)
        assertEquals("3b02010a000000000000000000000048", link.writesWithOpcode(Protocol.OP_GESTURE)[0].hex())
    }

    @Test
    fun aSportStartAnsweredOnlyByStatusPushesWasRefusedWhileCharging() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        link.onWrite = { _, _ -> listOf(v1 to pkt("78 07 01 00 01 50 00 00 10 00 00 08 00 03 e8")) }
        val refused = c.sport(SportCommand.START, 7)
        assertFalse(refused.answered)
        assertTrue(refused.refusedCharging)
        link.onWrite = { _, _ -> listOf(v1 to pkt("77 00")) }
        val none = c.sport(SportCommand.QUERY)
        assertTrue(none.answered)
        assertFalse(none.sessionExists)
        link.onWrite = { _, _ -> listOf(v1 to pkt("77 02"), v1 to pkt("77 01 07 6c 96 0e 6b")) }
        val started = c.sport(SportCommand.START, 7)
        assertTrue(started.sessionExists)
        assertEquals(0x6b0e966cL, started.startRaw)
    }

    @Test
    fun theTwoFBeforeTheClockReplySetsThePacketSizeAndTheBigDataGate() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        assertNull(c.payloadSize)
        assertFalse(c.bulkOk)
        link.onWrite = { _, _ -> listOf(v1 to packetSize, v1 to pkt("01 01 00 00 02")) }
        assertNotNull(c.setTimeAndCheckBulk(kotlinx.datetime.LocalDateTime(2026, 12, 1, 10, 0)))
        assertEquals(0xF4, c.payloadSize)
        assertTrue(c.bulkOk)
        assertNull(c.bulkProblem)
        assertEquals(1, link.writesWithOpcode(Protocol.OP_SET_TIME).size)
    }

    @Test
    fun aSmallPacketSizeIsCheckedOnceMoreOnlyBelowMtu256() = runTest {
        for ((mtu, writes) in listOf(247 to 2, 255 to 2, 256 to 1, 517 to 1, 100 to 1)) {
            val link = FakeLink(backgroundScope).apply { this.mtu = mtu }
            val c = started(link)
            link.onWrite = { _, _ -> listOf(v1 to pkt("2f 14"), v1 to pkt("01 01 00 00 02")) }
            c.setTimeAndCheckBulk(kotlinx.datetime.LocalDateTime(2026, 12, 1, 10, 0), resendPauseMs = 500)
            assertEquals(writes, link.writesWithOpcode(Protocol.OP_SET_TIME).size, "MTU $mtu")
            assertFalse(c.bulkOk, "MTU $mtu")
            if (mtu >= 256) assertTrue("MTU $mtu >= 256" in c.bulkProblem!!, c.bulkProblem)
        }
    }

    @Test
    fun noBigDataCharacteristicMeansNoBulkWhateverThePacketSize() = runTest {
        val link = FakeLink(backgroundScope).apply { hasBigDataWrite = false }
        val c = started(link)
        link.onWrite = { _, _ -> listOf(v1 to packetSize, v1 to pkt("01 01")) }
        c.setTimeAndCheckBulk(kotlinx.datetime.LocalDateTime(2026, 12, 1, 10, 0))
        assertFalse(c.bulkOk)
        assertEquals("this ring has no big-data characteristic", c.bulkProblem)
    }

    @Test
    fun anExchangeEndsOnItsEndMarkerAndTakesEveryAcceptedType() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val nap = big(Protocol.BIGDATA_TYPE_NAPS, ByteArray(30) { 1 })
        val main = big(Protocol.BIGDATA_TYPE_SLEEP, ByteArray(40) { 2 })
        val stray = big(Protocol.BIGDATA_TYPE_SPO2, ByteArray(3))
        // fragments of 20 bytes, like a real ring at its chunk size
        link.onWrite = { _, _ -> (nap + stray + main).toList().chunked(20).map { v2 to it.toByteArray() } }
        val begun = testScheduler.currentTime
        val frames = c.bigDataExchange(
            Protocol.sleepRequest(0xFF, naps = true), setOf(Protocol.BIGDATA_TYPE_NAPS, Protocol.BIGDATA_TYPE_SLEEP),
            isLast = { it[1].toInt() == Protocol.BIGDATA_TYPE_SLEEP },
        )
        assertEquals(listOf(nap.hex(), main.hex()), frames.map { it.hex() })
        assertTrue(c.lastExchangeComplete)
        assertTrue(testScheduler.currentTime - begun < 1_000, "no idle timeout after the end marker")
        assertTrue(c.unsolicited.any { it.contentEquals(stray) })
    }

    @Test
    fun aStatusFrameOfTheRequestCommandAlwaysEndsTheExchange() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val status = big(Protocol.BIGDATA_TYPE_WORKOUTS_REQ, byteArrayOf(2))
        link.onWrite = { _, _ -> listOf(v2 to status) }
        val begun = testScheduler.currentTime
        val frames = c.bigDataExchange(
            Protocol.workoutListRequest(0), setOf(Protocol.BIGDATA_TYPE_WORKOUTS),
            isLast = { it[1].toInt() == Protocol.BIGDATA_TYPE_WORKOUTS },
        )
        assertEquals(listOf(status.hex()), frames.map { it.hex() })
        assertTrue(c.lastExchangeComplete)
        assertTrue(testScheduler.currentTime - begun < 1_000)
        assertTrue(dev.ringlab.app.ble.isBigDataStatus(status, Protocol.BIGDATA_TYPE_WORKOUTS_REQ))
        assertFalse(dev.ringlab.app.ble.isBigDataStatus(BulkFakeRing.badCrc(status), Protocol.BIGDATA_TYPE_WORKOUTS_REQ))
    }

    @Test
    fun aHeaderLookalikeOfAnUnexpectedTypeInsideALongFrameDoesNotRestartIt() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        // a 12 payload whose second 20-byte fragment starts with bytes that read as a "bc 2a" header
        val payload = ByteArray(289)
        payload[14] = 0xBC.toByte()
        payload[15] = 0x2A
        payload[16] = 0x05
        val fixed = big(Protocol.BIGDATA_TYPE_HOURLY, payload)
        link.onWrite = { _, _ -> fixed.toList().chunked(20).map { v2 to it.toByteArray() } }
        val frames = c.bigDataExchange(Protocol.hourlyActivityRequest(0), setOf(Protocol.BIGDATA_TYPE_HOURLY), isLast = { true })
        assertEquals(1, frames.size)
        assertEquals(fixed.hex(), frames[0].hex())
    }

    @Test
    fun aMissingEndMarkerEndsAfterTheIdleTimeoutAsIncomplete() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        link.onWrite = { _, _ -> listOf(v2 to big(Protocol.BIGDATA_TYPE_NAPS, byteArrayOf(0))) }
        val frames = c.bigDataExchange(
            Protocol.sleepRequest(1, naps = true), setOf(Protocol.BIGDATA_TYPE_NAPS, Protocol.BIGDATA_TYPE_SLEEP),
            isLast = { it[1].toInt() == Protocol.BIGDATA_TYPE_SLEEP }, idleTimeoutMs = 5_000,
        )
        assertEquals(1, frames.size)
        assertFalse(c.lastExchangeComplete)
    }

    @Test
    fun theNewBigDataShapesStillPassTheTransportAllowListAndOthersDoNot() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        assertFailsWith<UnsafeOpcodeException> {
            c.bigDataExchange(hx("bc250100fe8207"), setOf(0x25), isLast = { true }) // 25 07
        }
        assertFailsWith<UnsafeOpcodeException> {
            c.bigDataExchange(hx("bc5a0100be8302"), setOf(0x5A), isLast = { true }) // 5a 02 (identity write)
        }
        assertTrue(link.written.isEmpty())
    }

    @Test
    fun theLinkSpeedCommandHasNoReplyAndIsFollowedByAShortPause() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        val begun = testScheduler.currentTime
        c.linkSpeed(true)
        c.linkSpeed(false)
        assertEquals(400L, testScheduler.currentTime - begun)
        assertEquals(listOf("c30100000000000000000000000000c4", "c30200000000000000000000000000c5"), link.written.map { it.second.hex() })
    }

    @Test
    fun theNewSingleRepliesAreParsed() = runTest {
        val link = FakeLink(backgroundScope)
        val c = started(link)
        link.onWrite = { _, d ->
            when (d[0].toInt() and 0xFF) {
                0xA0 -> listOf(v1 to pkt("a0 01 02 03 5c 0f a0 11 22 33"))
                0x48 -> listOf(v1 to pkt("48 00 04 d2 00 00 00 01 00 86 00 04 e8 00 2a"))
                0x0A -> listOf(v1 to pkt("0a 01 00 00 01 28 b4 50"))
                0x9E -> listOf(v1 to pkt("9e 52 30 39"))
                else -> emptyList()
            }
        }
        assertEquals(0x0FA0, c.hwStatus()?.millivolts)
        val totals = assertNotNull(c.todayTotals())
        assertEquals(1234, totals.steps)
        assertEquals(42, totals.activeMinutes)
        assertEquals(40, c.readProfile()?.age)
        assertEquals("R09", c.modelString())
    }
}
