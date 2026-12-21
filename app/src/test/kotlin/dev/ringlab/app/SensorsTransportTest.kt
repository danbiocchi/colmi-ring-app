@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.SensorRig.Companion.BATTERY
import dev.ringlab.app.SensorRig.Companion.KEEP_1E
import dev.ringlab.app.SensorRig.Companion.OFF
import dev.ringlab.app.SensorRig.Companion.OFF_SEQ
import dev.ringlab.app.SensorRig.Companion.STOP
import dev.ringlab.app.SensorRig.Companion.ON
import dev.ringlab.app.SensorRig.Companion.START_1E
import dev.ringlab.app.SensorRig.Companion.STOP_1E
import dev.ringlab.app.ble.MeasureSample
import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.ble.RingError
import dev.ringlab.app.ble.packetRate
import dev.ringlab.core.LiveHr
import dev.ringlab.core.MeasureKind
import dev.ringlab.core.Protocol
import dev.ringlab.core.RawSample
import dev.ringlab.core.StressCollector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * RingConnection.rawStream() and RingConnection.measure() against the fake ring:
 * a port of the "ble" part of tools/ringlab/tests/test_raw.py.
 */
class SensorsTransportTest {
    private fun assertOnlyPermitted(r: SensorRig) {
        assertTrue(r.link.written.all { it.first == Protocol.CHAR_WRITE_V1 && Protocol.isPermittedV1(it.second) })
        for (sub in listOf("a1 01", "a1 03")) assertFalse(pkt(sub).hex() in r.hex) // notification subtypes, never sent
        // a1 05 is sent only as the exact stop (nothing after the 05), never as the ring's a1 05 frame
        assertTrue(r.hex.filter { it.startsWith("a105") }.all { it == STOP })
        assertFalse(SensorRing.RAW_EXTRA.hex() in r.hex)
    }

    private fun start(kind: MeasureKind) = Protocol.measureStart(kind).hex()
    private fun keep(kind: MeasureKind) = Protocol.measureContinue(kind).hex()
    private fun stop(kind: MeasureKind) = Protocol.measureStop(kind).hex()

    // ------------------------------------------------ the raw stream

    @Test
    fun rawStreamOnSamplesOffTwice() = runTest {
        val r = sensorRig()
        val seen = mutableListOf<Pair<RawSample, Long>>()
        var startedAfter = -1
        val result = r.connection.rawStream(maxMs = 6_500, offCheckMs = 0, onStarted = { startedAfter = r.hex.size }) { sample, at -> seen.add(sample to at) }
        assertEquals("completed", result.ended)
        assertFalse(result.shortForm)
        assertTrue(result.errorReplies.isEmpty())
        assertEquals(18, seen.size)
        assertEquals(18, result.packets)
        assertEquals(mapOf("spo2" to 6, "ppg" to 6, "accel" to 6), result.counts)
        assertEquals(listOf("spo2", "ppg", "accel"), seen.take(3).map { it.first.kind })
        assertEquals(Protocol.parseRaw(SensorRing.RAW_ACCEL), seen[2].first)
        assertEquals(0x2981, seen[1].first.int("raw"))
        assertEquals(listOf(1000L, 2000L, 3000L, 4000L, 5000L, 6000L), seen.filter { it.first.kind == "accel" }.map { it.second })
        // one packet of each kind per second: that is all the firmware sends
        for (kind in listOf("spo2", "ppg", "accel")) assertEquals(1.0, result.rate(kind))
        assertEquals(3.4, result.rawRate!!, 1e-9) // 18 packets in 5 s
        assertEquals(listOf(ON, STOP, STOP, OFF), r.hex) // a1 05 twice, then a1 02 once ...
        assertEquals(200L, r.writes[2].first - r.writes[1].first) // ... 200 ms apart
        assertEquals(200L, r.writes[3].first - r.writes[2].first)
        assertEquals(6_500L, r.writes[1].first - r.writes[0].first)
        assertEquals(1, startedAfter) // onStarted: right after the "on" was written
        assertEquals(listOf("raw on", "raw stop", "raw stop", "raw off"), r.ring.log)
        assertFalse(r.ring.rawStreaming)
        assertFalse(r.ring.sensorOn) // a1 05 released the sensor: its LEDs are off
        assertNull(result.stillStreaming) // not checked
        assertEquals(0, result.hrPackets)
        assertOnlyPermitted(r)
    }

    @Test
    fun packetRateIsComputedFromArrivalTimes() {
        assertEquals(1.0, packetRate(4, 10_000, 13_000)) // one a second
        assertEquals(2.0, packetRate(3, 0, 1_000))
        assertNull(packetRate(0, 0, 0))
        assertNull(packetRate(1, 5_000, 5_000))
        assertNull(packetRate(2, 5_000, 5_000))
    }

    @Test
    fun rawStreamShortForm() = runTest {
        val r = sensorRig()
        val result = r.connection.rawStream(maxMs = 2_500, shortForm = true, offCheckMs = 0)
        assertTrue(result.shortForm)
        assertEquals(6, result.packets)
        assertEquals(listOf("raw on-short", "raw stop", "raw stop", "raw off"), r.names)
        assertEquals(listOf("raw on-short", "raw stop", "raw stop", "raw off"), r.ring.log)
    }

    @Test
    fun rawStreamReportsUnknownSubtypes() = runTest {
        val r = sensorRig()
        r.ring.rawExtra = true
        val subs = mutableSetOf<Int?>()
        val result = r.connection.rawStream(maxMs = 3_500, offCheckMs = 0) { sample, _ -> if (sample.kind == "unknown") subs.add(sample.int("sub")) }
        assertEquals(mapOf("spo2" to 3, "ppg" to 3, "accel" to 3, "unknown" to 3), result.counts)
        assertEquals(setOf<Int?>(0x05), subs)
        assertFalse(SensorRing.RAW_EXTRA.hex() in r.hex) // seen, never sent
        assertTrue(r.hex.filter { it.startsWith("a105") }.all { it == STOP }) // only the bare a1 05 stop goes out
    }

    @Test
    fun everyRawPacketReachesTheStorageMirror() = runTest {
        val r = sensorRig()
        val mirrored = mutableListOf<String>()
        r.connection.onRaw = { direction, _, data -> mirrored.add("$direction ${data.hex()}") }
        r.connection.rawStream(maxMs = 2_500, offCheckMs = 0)
        assertEquals(listOf("tx $ON", "tx $STOP", "tx $STOP", "tx $OFF"), mirrored.filter { it.startsWith("tx") })
        val frames = listOf(SensorRing.RAW_SPO2, SensorRing.RAW_PPG, SensorRing.RAW_ACCEL).map { "rx ${it.hex()}" }
        assertEquals(frames + frames, mirrored.filter { it.startsWith("rx a1") })
    }

    @Test
    fun rawOffIsSentTwiceWhenTheCallbackThrows() = runTest {
        val r = sensorRig()
        val e = assertFailsWith<IllegalStateException> {
            r.connection.rawStream(maxMs = 60_000) { _, _ -> error("display failed") }
        }
        assertEquals("display failed", e.message)
        assertEquals(listOf(ON) + OFF_SEQ, r.hex)
        assertFalse(r.ring.rawStreaming)
        assertFalse(r.ring.sensorOn)
        assertOnlyPermitted(r)
    }

    @Test
    fun rawOffIsSentTwiceWhenTheSessionIsCancelled() = runTest {
        val r = sensorRig()
        var seen = 0
        val job = launch { r.connection.rawStream(maxMs = 600_000) { _, _ -> seen++ } }
        delay(3_800)
        job.cancelAndJoin() // what Stop for another activity, leaving the screen and a disconnect do
        assertEquals(9, seen)
        assertEquals(listOf(ON) + OFF_SEQ, r.hex) // the whole off sequence is out when the cancel has finished
        assertFalse(r.ring.rawStreaming)
        assertFalse(r.ring.sensorOn)
        // the connection is usable again: the lock was released
        assertEquals(87, r.connection.battery()?.percent)
        assertEquals(listOf(ON) + OFF_SEQ + BATTERY, r.hex)
    }

    @Test
    fun aRawOffThatCouldNotBeWrittenIsTriedOnceMore() = runTest {
        val r = sensorRig()
        var failures = 0
        r.link.failWrite = { it.hex() == STOP && failures++ < 1 }
        val result = r.connection.rawStream(maxMs = 2_500, offCheckMs = 0)
        assertEquals("completed", result.ended)
        assertEquals(listOf(STOP), r.link.failed)
        assertEquals(listOf(ON) + OFF_SEQ, r.hex) // first stop: failed, retried; the rest: written
        assertEquals(200L, r.writes[1].first - r.writes[0].first - 2_500) // the retry came 200 ms after the failed write
        assertFalse(r.ring.rawStreaming)
    }

    @Test
    fun aRawOffIsNotRetriedForEver() = runTest {
        val r = sensorRig()
        r.link.failWrite = { it.hex() in OFF_SEQ }
        val result = r.connection.rawStream(maxMs = 2_500, offCheckMs = 0)
        assertEquals("completed", result.ended) // never throws
        assertEquals(listOf(STOP, STOP, STOP, STOP, OFF) + OFF, r.link.failed) // three packets, each tried twice
        assertEquals(listOf(ON), r.hex)
    }

    @Test
    fun rawOffIsSentWhenTheOnWriteFails() = runTest {
        val r = sensorRig()
        r.link.failWrite = { it.hex() == ON }
        val e = assertFailsWith<RingError> { r.connection.rawStream(maxMs = 5_000, offCheckMs = 0) }
        assertTrue("refused to start" in e.message.orEmpty())
        assertEquals(OFF_SEQ, r.hex) // the on may have reached the ring all the same
    }

    @Test
    fun rawStreamDisconnectEndsEarlyAndSendsNothingMore() = runTest {
        val r = sensorRig()
        launch {
            delay(3_500)
            r.link.drop()
        }
        val began = testScheduler.currentTime
        val result = r.connection.rawStream(maxMs = 600_000)
        assertTrue(testScheduler.currentTime - began < 5_000)
        assertEquals("disconnected", result.ended)
        assertEquals(9, result.packets)
        assertNull(result.stillStreaming)
        assertEquals(listOf(ON), r.hex) // nobody to send the off to
    }

    @Test
    fun rawStreamNoDataAfterTenSecondsAndRefused() = runTest {
        var r = sensorRig()
        r.ring.rawMode = "silent"
        var result = r.connection.rawStream(maxMs = 600_000, offCheckMs = 0)
        assertEquals("no data", result.ended)
        assertEquals(0, result.packets)
        assertTrue(result.counts.isEmpty())
        assertNull(result.rawRate)
        assertEquals(listOf(ON, STOP, STOP, OFF), r.hex)
        assertEquals(10_000L, r.writes[1].first - r.writes[0].first) // the 10 s rule
        assertEquals(10_000L, RingConnection.RAW_FIRST_TIMEOUT_MS)

        r = sensorRig()
        r.ring.rawMode = "refuse" // answers a1 ee
        result = r.connection.rawStream(maxMs = 600_000, offCheckMs = 0)
        assertEquals("refused", result.ended)
        assertEquals(0, result.packets)
        assertEquals(listOf(pkt("a1 ee").hex()), result.errorReplies)
        assertEquals(listOf(ON, STOP, STOP, OFF), r.hex)
    }

    @Test
    fun rawStreamNoticesARingThatIgnoresTheOff() = runTest {
        var r = sensorRig()
        r.ring.rawIgnoresOff = true
        var result = r.connection.rawStream(maxMs = 2_500)
        assertEquals(true, result.stillStreaming)
        assertEquals("completed", result.ended)
        // the off sequence, and because packets kept coming, the whole sequence once more (not a disconnect)
        assertEquals(listOf(ON) + OFF_SEQ + OFF_SEQ, r.hex)
        assertEquals(6, result.packets) // nothing after the off is counted

        // a ring that ignores the first off sequence: the second one stops it
        r = sensorRig()
        r.ring.rawOffsIgnored = 3
        result = r.connection.rawStream(maxMs = 2_500)
        assertEquals(false, result.stillStreaming)
        assertEquals(listOf(ON) + OFF_SEQ + OFF_SEQ, r.hex)
        assertFalse(r.ring.rawStreaming)
        assertFalse(r.ring.sensorOn)

        r = sensorRig()
        var seen = 0
        result = r.connection.rawStream(maxMs = 2_500) { _, _ -> seen++ }
        assertEquals(false, result.stillStreaming)
        assertEquals(6, seen)
        assertEquals(listOf(ON) + OFF_SEQ, r.hex) // went quiet: sent once
        assertEquals(1_500L, RingConnection.RAW_OFF_CHECK_MS)
    }

    @Test
    fun aStopSignalEndsTheStreamInAnOrderlyWayAndTheCheckStillRuns() = runTest {
        val r = sensorRig()
        val stop = CompletableDeferred<Unit>()
        launch {
            delay(4_800)
            stop.complete(Unit)
        }
        val result = r.connection.rawStream(maxMs = 600_000, stop = stop)
        assertEquals("stopped", result.ended)
        assertEquals(12, result.packets)
        assertEquals(false, result.stillStreaming) // unlike after a cancellation, the ring was listened to
        assertEquals(listOf(ON) + OFF_SEQ, r.hex)
        assertFalse(r.ring.sensorOn)
        assertEquals(4_500L, r.writes[1].first - r.writes[0].first) // at once, not at the next packet
    }

    @Test
    fun aRefusalA1FfEndsTheStreamLikeA1Ee() = runTest {
        val r = sensorRig()
        r.ring.rawMode = "silent"
        r.ring.other = { _, _ -> emptyList() }
        backgroundScope.launch {
            delay(1_000)
            r.link.push(Protocol.CHAR_NOTIFY_V1, pkt("a1 ff")) // RT09CR2: charging, or an unknown sub-command
        }
        val samples = mutableListOf<RawSample>()
        val result = r.connection.rawStream(maxMs = 600_000) { sample, _ -> samples.add(sample) }
        assertEquals("refused", result.ended)
        assertEquals(listOf(pkt("a1 ff").hex()), result.errorReplies)
        assertTrue(samples.isEmpty()) // not a sample
        assertEquals(0, result.packets)
        assertEquals(false, result.stillStreaming)
        assertEquals(listOf(ON) + OFF_SEQ, r.hex)
        // outside a session neither a1 ee nor a1 ff counts as a stray raw packet
        r.link.push(Protocol.CHAR_NOTIFY_V1, pkt("a1 ff"))
        r.link.push(Protocol.CHAR_NOTIFY_V1, pkt("a1 ee"))
        delay(1_000)
        r.link.push(Protocol.CHAR_NOTIFY_V1, pkt("a1 ff"))
        assertEquals(0, r.connection.strayRawPackets)
    }

    @Test
    fun regressionTheOldA102OnlyOffLeftTheSensorOn() = runTest {
        // What the app did before 0.4: a1 04 04 on, a1 02 twice off. The packets stop, so the
        // silence check passes, but the firmware keeps the sensor (and its LEDs) on.
        val r = sensorRig()
        assertEquals(SensorRing.RAW_SPO2.hex(), r.connection.request(Protocol.rawOn(), Protocol.OP_RAW, 2_000)?.hex())
        assertTrue(r.ring.sensorOn)
        r.connection.request(Protocol.rawOff(), Protocol.OP_RAW, 200)
        r.connection.request(Protocol.rawOff(), Protocol.OP_RAW, 200)
        delay(3_000)
        assertFalse(r.ring.rawStreaming) // silent ...
        assertTrue(r.ring.sensorOn) // ... but the sensor is still on: the bug
        // the off sequence of 0.4 releases it
        r.connection.rawOffAgain()
        assertFalse(r.ring.sensorOn)
        assertEquals(OFF_SEQ, r.hex.takeLast(3))
        assertEquals(400L, r.writes.last().first - r.writes[r.writes.size - 3].first)
    }

    @Test
    fun theConnectCleanupSendsOneA105AndNeverThrows() = runTest {
        // a ring left in raw mode by an older app version: one a1 05 right after connecting releases it
        var r = sensorRig()
        r.connection.request(Protocol.rawOn(), Protocol.OP_RAW, 2_000)
        r.connection.request(Protocol.rawOff(), Protocol.OP_RAW, 200)
        delay(2_000)
        assertTrue(r.ring.sensorOn)
        val before = r.hex.size
        r.connection.rawCleanup()
        assertEquals(listOf(STOP), r.hex.drop(before))
        assertFalse(r.ring.sensorOn)
        // harmless on a ring that is not in raw mode, and a failed write does not throw
        r = sensorRig()
        r.link.failWrite = { true }
        r.connection.rawCleanup()
        assertEquals(listOf(STOP), r.link.failed) // tried once, no retry, no exception
        r = sensorRig()
        r.link.drop()
        r.connection.rawCleanup() // not connected: nothing, no exception
        assertTrue(r.hex.isEmpty())
    }

    @Test
    fun sensorsOffSendsEveryStopInOrder() = runTest {
        var r = sensorRig()
        r.connection.request(Protocol.rawOn(), Protocol.OP_RAW, 2_000)
        r.connection.sensorsOff(temperature = false)
        assertEquals(
            listOf("raw on", "raw stop", "raw stop", "raw off", "1e stop", "spo2 stop", "stress stop", "hrv stop"),
            r.names,
        )
        assertFalse(r.ring.sensorOn || r.ring.rawStreaming)
        assertTrue(r.writes.zipWithNext().drop(1).all { (a, b) -> b.first - a.first == 200L })
        assertOnlyPermitted(r)
        r = sensorRig()
        r.connection.sensorsOff(temperature = true)
        assertEquals(
            listOf("raw stop", "raw stop", "raw off", "1e stop", "spo2 stop", "stress stop", "hrv stop", "temperature stop"),
            r.names,
        )
    }

    @Test
    fun rawPacketsOutsideASessionAreJustUnsolicited() = runTest {
        val r = sensorRig()
        r.link.push(Protocol.CHAR_NOTIFY_V1, SensorRing.RAW_ACCEL)
        assertTrue(r.connection.unsolicited.any { it.contentEquals(SensorRing.RAW_ACCEL) })
        assertTrue(r.hex.isEmpty())
    }

    @Test
    fun rawStreamBadArgumentsSendNothing() = runTest {
        val r = sensorRig()
        for (maxMs in listOf(0L, -1L)) assertFailsWith<IllegalArgumentException> { r.connection.rawStream(maxMs = maxMs) }
        assertTrue(r.hex.isEmpty())
    }

    // ------------------------------------------------ raw + live heart rate (the experiment)

    @Test
    fun withHrRunsBothAndStopsBoth() = runTest {
        val r = sensorRig()
        val beats = mutableListOf<Pair<LiveHr, Long>>()
        var raw = 0
        val result = r.connection.rawStream(maxMs = 8_500, withHr = true, offCheckMs = 0, onHr = { hr, at -> beats.add(hr to at) }) { _, _ -> raw++ }
        assertEquals("completed", result.ended)
        assertTrue(result.withHr)
        assertEquals(mapOf("spo2" to 8, "ppg" to 8, "accel" to 8), result.counts)
        assertEquals(24, raw)
        assertEquals(8, result.hrPackets)
        assertEquals(6, result.hrValid) // the first two were "not locked yet"
        assertEquals((0 until 8).map { LiveHr("1e", r.ring.hrBpm(it), null) }, beats.map { it.first })
        assertEquals(1.0, result.hrRate)
        // heart rate is started first, then raw; raw is switched off (twice) first, then heart rate
        assertEquals(listOf(START_1E, ON, STOP, STOP, OFF, STOP_1E), r.hex)
        assertEquals(listOf("1e start", "raw on", "raw stop", "raw stop", "raw off", "1e stop"), r.ring.log)
        assertFalse(r.ring.rawStreaming)
        assertFalse(r.ring.slotBusy)
        assertOnlyPermitted(r)
    }

    @Test
    fun withHrSendsTheKeepAliveEveryTwentySeconds() = runTest {
        val r = sensorRig()
        val result = r.connection.rawStream(maxMs = 100_500, withHr = true, offCheckMs = 0)
        // without the keep-alive the heart-rate stream would have stopped after 60 packets
        assertEquals(100, result.hrPackets)
        assertEquals(300, result.packets)
        assertEquals(listOf(START_1E, ON) + List(5) { KEEP_1E } + listOf(STOP, STOP, OFF, STOP_1E), r.hex)
        val began = r.writes.first().first
        assertEquals(listOf(20L, 40L, 60L, 80L, 100L), r.writes.filter { it.second == KEEP_1E }.map { (it.first - began) / 1000 })
        assertOnlyPermitted(r)
    }

    @Test
    fun withHrReportsWhenHeartRateDoesNotRun() = runTest {
        val r = sensorRig()
        r.ring.hrMode = "refuse"
        val result = r.connection.rawStream(maxMs = 3_500, withHr = true, offCheckMs = 0)
        assertEquals(0, result.hrPackets)
        assertNull(result.hrRate)
        assertEquals(9, result.packets)
        assertEquals(listOf(pkt("9e ee").hex()), result.hrErrorReplies)
        assertEquals(listOf(START_1E, ON, STOP, STOP, OFF, STOP_1E), r.hex)
    }

    @Test
    fun withHrReportsWhenRawDoesNotRun() = runTest {
        val r = sensorRig()
        r.ring.rawMode = "silent"
        val result = r.connection.rawStream(maxMs = 60_000, withHr = true, offCheckMs = 0)
        assertEquals("no data", result.ended) // heart-rate packets are not raw data: the 10 s rule still holds
        assertEquals(0, result.packets)
        assertEquals(10, result.hrPackets) // one a second for those 10 s
        assertEquals(listOf(START_1E, ON, STOP, STOP, OFF, STOP_1E), r.hex)
    }

    @Test
    fun withHrStopsBothWhenTheCallbackThrowsAndWhenCancelled() = runTest {
        var r = sensorRig()
        assertFailsWith<IllegalStateException> {
            r.connection.rawStream(maxMs = 60_000, withHr = true) { _, _ -> error("display failed") }
        }
        assertEquals(listOf(START_1E, ON, STOP, STOP, OFF, STOP_1E), r.hex)
        assertFalse(r.ring.rawStreaming || r.ring.slotBusy)

        r = sensorRig()
        val job = launch { r.connection.rawStream(maxMs = 600_000, withHr = true) }
        delay(5_000)
        job.cancelAndJoin()
        assertEquals(listOf(START_1E, ON, STOP, STOP, OFF, STOP_1E), r.hex)
        assertFalse(r.ring.rawStreaming || r.ring.slotBusy)
    }

    @Test
    fun withoutTheFlagHeartRateIsNeverStartedAndItsPacketsAreNotTaken() = runTest {
        val r = sensorRig()
        var hr = 0
        val pushes = backgroundScope.launch {
            while (true) {
                delay(700)
                r.link.push(Protocol.CHAR_NOTIFY_V1, pkt("1e 48")) // a stray heart-rate packet
            }
        }
        val result = r.connection.rawStream(maxMs = 2_500, offCheckMs = 0, onHr = { _, _ -> hr++ })
        pushes.cancel()
        assertEquals(0, hr)
        assertEquals(0, result.hrPackets)
        assertEquals(6, result.packets)
        assertTrue(r.hex.none { it.startsWith("1e") || it.startsWith("69") || it.startsWith("6a") })
    }

    // ------------------------------------------------ measurements

    @Test
    fun spo2SendsFiftyZeroFramesThenAValueHeldForThreePackets() = runTest {
        val r = sensorRig()
        val seen = mutableListOf<MeasureSample>()
        val result = r.connection.measure(MeasureKind.SPO2) { seen.add(it) }
        assertEquals(MeasureKind.SPO2, result.kind)
        assertEquals("value", result.ended)
        assertTrue(result.confirmed && result.final)
        assertEquals(97.0 to 97, result.value to result.raw)
        assertEquals(List(50) { 0 } + List(3) { 97 }, seen.map { it.measure.value }) // it stops at the third
        assertEquals(50, result.zeroFrames)
        assertEquals(seen, result.samples)
        assertEquals(51_000L, result.firstValueMs)
        assertTrue(result.ibiValues.isEmpty())
        assertTrue(seen.all { it.measure.tailHex == "00".repeat(11) })
        assertEquals(start(MeasureKind.SPO2), r.hex.first())
        assertEquals(stop(MeasureKind.SPO2), r.hex.last())
        assertEquals(setOf(keep(MeasureKind.SPO2)), r.hex.drop(1).dropLast(1).toSet())
        assertEquals(5, r.hex.count { it == keep(MeasureKind.SPO2) }) // at 10, 20, 30, 40 and 50 s
        assertEquals(listOf("spo2 start", "spo2 stop"), r.ring.log)
        assertFalse(r.ring.slotBusy)
        assertEquals(53_000L, r.writes.last().first - r.writes.first().first)
        assertOnlyPermitted(r)
    }

    @Test
    fun stressAndTemperature() = runTest {
        var r = sensorRig()
        var result = r.connection.measure(MeasureKind.STRESS)
        assertEquals("value", result.ended)
        assertEquals(42.0 to 42, result.value to result.raw)
        assertEquals(8, result.samples.size)
        assertEquals(listOf("stress start", "stress stop"), r.names)

        r = sensorRig()
        result = r.connection.measure(MeasureKind.TEMPERATURE)
        assertEquals("value", result.ended)
        assertEquals(154, result.raw)
        assertEquals(35.4, result.value!!, 1e-9)
        assertEquals(listOf(0, 0, 0, 154, 154, 154), result.samples.map { it.measure.value })
        assertEquals(listOf("temperature start", "temperature stop"), r.names)
        assertOnlyPermitted(r)
    }

    @Test
    fun hrvLongZeroRunThenOneValueThenSilence() = runTest {
        // What an R09 was seen to do: 114 zero frames, ONE value, then nothing.
        val r = sensorRig()
        val result = r.connection.measure(MeasureKind.HRV)
        assertEquals(List(114) { 0 } + listOf(46), result.samples.map { it.measure.value })
        assertEquals("single value", result.ended)
        assertTrue(result.final)
        assertFalse(result.confirmed)
        assertEquals(46.0 to 46, result.value to result.raw)
        assertEquals(114, result.zeroFrames)
        assertEquals(start(MeasureKind.HRV), r.hex.first())
        assertEquals(stop(MeasureKind.HRV), r.hex.last())
        // the ring stops after 60 packets without a continue: the keep-alive is what got it to 115
        assertEquals(11, r.hex.count { it == keep(MeasureKind.HRV) })
        assertEquals(setOf(keep(MeasureKind.HRV)), r.hex.drop(1).dropLast(1).toSet())
        // the value came at 115 s; 5 s of silence later it is taken as the result
        assertEquals(120_000L, r.writes.last().first - r.writes.first().first)
        assertOnlyPermitted(r)
    }

    @Test
    fun noKeepAliveFollowsASingleValueWhateverItsPosition() = runTest {
        // HRV on an R09: zeros, ONE value, silence. A continue sent after that value could restart the
        // measurement, so none is: not by packet count (the value as the 10th packet since the last
        // keep-alive) and not by the timer.
        for (zeros in listOf(9, 19, 114, 116, 118, 119)) {
            val r = sensorRig()
            r.ring.measureScript[MeasureKind.HRV] = List(zeros) { 0 } + listOf(46)
            val trace = mutableListOf<String>()
            r.connection.onRaw = { direction, _, data -> trace.add("$direction ${data.hex()}") }
            val result = r.connection.measure(MeasureKind.HRV)
            assertEquals("single value", result.ended, "zeros=$zeros")
            assertTrue(result.final)
            assertEquals(46, result.raw)
            val afterValue = trace.drop(trace.lastIndexOf("rx " + pkt("69 0a 00 2e").hex()) + 1)
            assertEquals(listOf("tx " + stop(MeasureKind.HRV)), afterValue, "zeros=$zeros")
            assertEquals(zeros / 10, r.hex.count { it == keep(MeasureKind.HRV) }, "zeros=$zeros")
            assertOnlyPermitted(r)
        }
    }

    @Test
    fun theKeepAliveTimerIsOffDuringTheSilenceAfterAValue() = runTest {
        val r = sensorRig()
        r.ring.measureScript[MeasureKind.HRV] = listOf(0, 0, 46)
        // a keep-alive every 2 s, and 9 s of silence allowed after a value: the timer must stay quiet in them
        val result = r.connection.measure(MeasureKind.HRV, keepaliveMs = 2_000, keepalivePackets = 1000, settleMs = 9_000)
        assertEquals("single value", result.ended)
        assertEquals(46, result.raw)
        assertEquals(listOf("hrv start", "hrv keep", "hrv stop"), r.names) // one at 2 s (before the value), none after it
        assertEquals(12_000L, r.writes.last().first - r.writes.first().first)
    }

    @Test
    fun aKeepAliveDueOnAValueGoesOutOnePacketLaterWhenTheRingKeepsSending() = runTest {
        // Values that never settle must not starve the ring of keep-alives.
        val r = sensorRig()
        r.ring.slotBudget = 15 // stops by itself after 15 packets without a continue
        r.ring.measureScript[MeasureKind.SPO2] = List(500) { if (it % 2 == 0) 96 else 97 }
        val trace = mutableListOf<String>()
        r.connection.onRaw = { direction, _, data -> trace.add("$direction ${data.hex()}") }
        val result = r.connection.measure(MeasureKind.SPO2, timeoutMs = 40_500, keepaliveMs = 600_000)
        assertEquals("timeout", result.ended)
        assertFalse(result.final)
        assertEquals(40, result.samples.size) // far more than the 15 the ring sends without a continue
        val firstKeep = trace.indexOf("tx " + keep(MeasureKind.SPO2))
        assertEquals(11, trace.take(firstKeep).count { it.startsWith("rx 69") }) // due at the 10th (a value), sent after the 11th
        assertEquals(stop(MeasureKind.SPO2), r.hex.last())
    }

    @Test
    fun hrvBytes6And7AreKept() = runTest {
        val r = sensorRig()
        r.ring.measureIbi = 812
        r.ring.measureScript[MeasureKind.HRV] = listOf(0, 0, 46, 46, 46)
        val result = r.connection.measure(MeasureKind.HRV)
        assertEquals("value", result.ended)
        assertEquals(List(5) { 812 }, result.ibiValues)
        assertTrue(result.samples.all { it.measure.ibiMs == 812 && it.measure.tailHex == "00002c03" + "00".repeat(7) })
    }

    @Test
    fun measurementTimeout() = runTest {
        val r = sensorRig()
        r.ring.measureScript[MeasureKind.SPO2] = List(10_000) { 0 } // never finds a value
        val result = r.connection.measure(MeasureKind.SPO2)
        assertEquals("timeout", result.ended)
        assertNull(result.value)
        assertNull(result.raw)
        assertFalse(result.final || result.confirmed)
        assertNull(result.firstValueMs)
        assertEquals(90, result.samples.size)
        assertEquals(90, result.zeroFrames)
        assertEquals(start(MeasureKind.SPO2), r.hex.first())
        assertEquals(stop(MeasureKind.SPO2), r.hex.last())
        assertEquals(90_000L, r.writes.last().first - r.writes.first().first) // the default: 90 s
        assertFalse(r.ring.slotBusy)
    }

    @Test
    fun aValueThatNeverSettlesIsReturnedUnconfirmedAtTheTimeout() = runTest {
        val r = sensorRig()
        r.ring.measureScript[MeasureKind.SPO2] = List(2_000) { listOf(0, 96, 97, 98)[it % 4] }
        val result = r.connection.measure(MeasureKind.SPO2, timeoutMs = 30_500)
        assertEquals("timeout", result.ended)
        assertTrue(result.value in listOf(96.0, 97.0, 98.0))
        assertFalse(result.confirmed || result.final)
        assertEquals(stop(MeasureKind.SPO2), r.hex.last())
    }

    @Test
    fun aZeroBetweenTwoValuesRestartsTheCount() = runTest {
        val r = sensorRig()
        r.ring.measureScript[MeasureKind.STRESS] = listOf(0, 40, 40, 0, 40, 40, 40, 40)
        val result = r.connection.measure(MeasureKind.STRESS)
        assertEquals("value", result.ended)
        assertEquals(listOf(0, 40, 40, 0, 40, 40, 40), result.samples.map { it.measure.value })
    }

    @Test
    fun implausibleAndFlaggedValuesAreNotResults() = runTest {
        var r = sensorRig()
        r.ring.measureScript[MeasureKind.SPO2] = listOf(0, 3, 3, 3, 3, 255, 255, 255) // not oxygen saturations
        var result = r.connection.measure(MeasureKind.SPO2, timeoutMs = 30_000)
        assertNull(result.value)
        assertEquals("timeout", result.ended)
        assertEquals(8, result.samples.size)

        r = sensorRig()
        r.ring.measureError = 1 // worn incorrectly
        r.ring.measureScript[MeasureKind.HRV] = List(6) { 46 }
        result = r.connection.measure(MeasureKind.HRV, timeoutMs = 30_000)
        assertNull(result.value)
        assertEquals(6, result.samples.size)
        assertEquals(0, result.zeroFrames)
    }

    @Test
    fun measurementNoDataAndRefused() = runTest {
        var r = sensorRig()
        r.ring.measureMode = "silent"
        var result = r.connection.measure(MeasureKind.HRV)
        assertEquals("no data", result.ended)
        assertTrue(result.samples.isEmpty())
        assertNull(result.value)
        // the ring is kept alive while it is asked (10 s), given up on after 20 s without any reply
        assertEquals(listOf("hrv start", "hrv keep", "hrv stop"), r.names)
        assertEquals(20_000L, r.writes.last().first - r.writes.first().first)

        r = sensorRig()
        r.ring.measureMode = "refuse"
        result = r.connection.measure(MeasureKind.TEMPERATURE)
        assertEquals("refused", result.ended)
        assertEquals(listOf(pkt("e9 ee").hex()), result.errorReplies)
        assertEquals(listOf("temperature start", "temperature stop"), r.names)
    }

    @Test
    fun measurementStopIsSentWhenTheCallbackThrows() = runTest {
        for (kind in MeasureKind.entries) {
            val r = sensorRig()
            val e = assertFailsWith<IllegalStateException> { r.connection.measure(kind) { error("display failed") } }
            assertEquals("display failed", e.message)
            assertEquals(listOf(start(kind), stop(kind)), r.hex)
            assertEquals(listOf("${kind.key} start", "${kind.key} stop"), r.ring.log)
            assertFalse(r.ring.slotBusy)
            assertOnlyPermitted(r)
        }
    }

    @Test
    fun measurementStopIsRetriedOnce() = runTest {
        for ((times, expectedFailures, stopWritten) in listOf(Triple(1, 1, true), Triple(99, 2, false))) {
            val r = sensorRig()
            var failures = 0
            r.link.failWrite = { it.hex() == stop(MeasureKind.STRESS) && failures++ < times }
            assertEquals("value", r.connection.measure(MeasureKind.STRESS).ended)
            assertEquals(expectedFailures, r.link.failed.size)
            assertEquals(stopWritten, r.hex.last() == stop(MeasureKind.STRESS))
        }
    }

    @Test
    fun measurementStopIsSentWhenCancelledAndWhenAKeepAliveFails() = runTest {
        var r = sensorRig()
        r.ring.measureScript[MeasureKind.HRV] = List(10_000) { 0 }
        val job = launch { r.connection.measure(MeasureKind.HRV) }
        delay(15_500)
        job.cancelAndJoin()
        assertEquals(87, r.connection.battery()?.percent)
        assertEquals(listOf("hrv start", "hrv keep", "hrv stop", "battery"), r.names)

        r = sensorRig()
        r.link.failWrite = { it.hex() == keep(MeasureKind.SPO2) }
        val e = assertFailsWith<RingError> { r.connection.measure(MeasureKind.SPO2) }
        assertTrue("refused to start" in e.message.orEmpty())
        assertEquals(listOf("spo2 start", "spo2 stop"), r.names)
    }

    @Test
    fun measurementDisconnect() = runTest {
        val r = sensorRig()
        r.ring.measureScript[MeasureKind.SPO2] = List(10_000) { 0 }
        launch {
            delay(5_500)
            r.link.drop()
        }
        val result = r.connection.measure(MeasureKind.SPO2)
        assertEquals("disconnected", result.ended)
        assertEquals(5, result.samples.size)
        assertNull(result.value)
        assertEquals(listOf("spo2 start"), r.names) // nobody to send the stop to
    }

    @Test
    fun measurementBadArgumentsSendNothing() = runTest {
        val r = sensorRig()
        for (timeout in listOf(0L, -5L)) {
            assertFailsWith<IllegalArgumentException> { r.connection.measure(MeasureKind.SPO2, timeoutMs = timeout) }
        }
        assertTrue(r.hex.isEmpty())
    }

    @Test
    fun defaultTimings() {
        assertEquals(
            mapOf(MeasureKind.SPO2 to 90_000L, MeasureKind.STRESS to 90_000L, MeasureKind.HRV to 150_000L, MeasureKind.TEMPERATURE to 90_000L),
            MeasureKind.entries.associateWith { RingConnection.measureTimeoutMs(it) },
        )
        assertEquals(3, RingConnection.MEASURE_HOLD)
        assertEquals(10_000L, RingConnection.MEASURE_KEEPALIVE_MS)
        assertEquals(10, RingConnection.MEASURE_KEEPALIVE_PACKETS)
        assertEquals(20_000L, RingConnection.MEASURE_FIRST_TIMEOUT_MS)
        assertEquals(5_000L, RingConnection.MEASURE_SETTLE_MS)
        assertEquals(200L, RingConnection.RAW_OFF_GAP_MS)
        assertEquals(200L, RingConnection.STOP_RETRY_PAUSE_MS)
        assertEquals(300L, RingConnection.STOP_FLUSH_PAUSE_MS)
    }

    // ------------------------------------------------ one thing at a time (the request lock)

    @Test
    fun nothingElseRunsWhileTheRawStreamIsOn() = runTest {
        // A measurement, live heart rate and a battery request started during a raw stream all wait
        // until both off packets are out, and then run one after the other.
        val r = sensorRig()
        val stream = async { r.connection.rawStream(maxMs = 4_500, offCheckMs = 0) }
        delay(1_000)
        val measurement = async { r.connection.measure(MeasureKind.STRESS) }
        delay(1)
        val live = async { r.connection.liveHeartRate(maxMs = 3_500, method = "1e") }
        delay(1)
        val battery = async { r.connection.battery() }
        assertEquals(mapOf("spo2" to 4, "ppg" to 4, "accel" to 4), stream.await().counts)
        assertEquals(42.0, measurement.await().value)
        assertEquals("1e", live.await().method)
        assertEquals(87, battery.await()?.percent)
        assertEquals(
            listOf("raw on", "raw stop", "raw stop", "raw off", "stress start", "stress stop", "1e start", "1e stop", "battery"),
            r.names,
        )
    }

    @Test
    fun aRawStreamWaitsForARunningMeasurementAndForLiveHeartRate() = runTest {
        val r = sensorRig()
        val measurement = async { r.connection.measure(MeasureKind.TEMPERATURE) }
        delay(1)
        val stream = async { r.connection.rawStream(maxMs = 2_500, offCheckMs = 0) }
        delay(1)
        val live = async { r.connection.liveHeartRate(maxMs = 2_500, method = "1e") }
        delay(1)
        val second = async { r.connection.rawStream(maxMs = 2_500, offCheckMs = 0) }
        assertEquals(35.4, measurement.await().value!!, 1e-9)
        assertEquals(6, stream.await().packets)
        assertEquals(2, live.await().packets)
        assertEquals(6, second.await().packets)
        assertEquals(0, stream.await().hrPackets + second.await().hrPackets) // no heart-rate packet leaked into a raw session
        assertEquals(
            listOf(
                "temperature start", "temperature stop",
                "raw on", "raw stop", "raw stop", "raw off",
                "1e start", "1e stop",
                "raw on", "raw stop", "raw stop", "raw off",
            ),
            r.names,
        )
    }

    @Test
    fun aHistoryRequestWaitsForTheRawStream() = runTest {
        val r = sensorRig()
        r.ring.other = { _, data ->
            if ((data[0].toInt() and 0xFF) == Protocol.OP_STRESS_HISTORY) listOf(Protocol.CHAR_NOTIFY_V1 to pkt("37 ff")) else emptyList()
        }
        val stream = async { r.connection.rawStream(maxMs = 2_500, offCheckMs = 0) }
        delay(500)
        val collector = StressCollector(LocalDate(2026, 12, 1))
        val done = r.connection.collect(Protocol.stressHistoryRequest(), Protocol.OP_STRESS_HISTORY, collector)
        assertTrue(done)
        assertEquals("completed", stream.await().ended)
        assertEquals(listOf(ON, STOP, STOP, OFF, Protocol.stressHistoryRequest().hex()), r.hex)
    }

    // ------------------------------------------------ the stop packet and closing the link

    @Test
    fun closeWaits300MsAfterAStopPacketSoItIsNotDroppedWithTheLink() = runTest {
        // a measurement stop (6a ..)
        var r = sensorRig()
        r.ring.measureScript[MeasureKind.STRESS] = listOf(42, 42, 42)
        assertEquals("value", r.connection.measure(MeasureKind.STRESS).ended)
        r.connection.close()
        assertEquals(300L, r.link.closedAt.single() - r.writes.last().first)

        // raw off (a1 02) after a cancellation, where nothing else follows
        r = sensorRig()
        var job = launch { r.connection.rawStream(maxMs = 600_000) }
        delay(3_000)
        job.cancelAndJoin()
        r.connection.close()
        assertEquals(OFF, r.hex.last())
        assertEquals(300L, r.link.closedAt.single() - r.writes.last().first)

        // 1e 02 of the experiment, and of live heart rate
        r = sensorRig()
        job = launch { r.connection.rawStream(maxMs = 600_000, withHr = true) }
        delay(3_000)
        job.cancelAndJoin()
        r.connection.close()
        assertEquals(STOP_1E, r.hex.last())
        assertEquals(300L, r.link.closedAt.single() - r.writes.last().first)

        r = sensorRig()
        r.connection.liveHeartRate(maxMs = 2_500, method = "1e")
        delay(100) // part of the 300 ms has passed already
        r.connection.close()
        assertEquals(STOP_1E, r.hex.last())
        assertEquals(300L, r.link.closedAt.single() - r.writes.last().first)
    }

    @Test
    fun closeDoesNotWaitWithoutARecentStopOrAfterTheLinkDropped() = runTest {
        var r = sensorRig()
        assertEquals(87, r.connection.battery()?.percent) // no stop packet was written
        var before = testScheduler.currentTime
        r.connection.close()
        assertEquals(before, r.link.closedAt.single())

        // a stop written long ago
        r = sensorRig()
        r.connection.measure(MeasureKind.STRESS)
        delay(5_000)
        before = testScheduler.currentTime
        r.connection.close()
        assertEquals(before, r.link.closedAt.single())

        // the ring went away during a measurement: there is nothing to wait for
        r = sensorRig()
        r.ring.measureScript[MeasureKind.HRV] = List(10_000) { 0 }
        launch {
            delay(2_500)
            r.link.drop()
        }
        assertEquals("disconnected", r.connection.measure(MeasureKind.HRV).ended)
        before = testScheduler.currentTime
        r.connection.close()
        assertEquals(before, r.link.closedAt.single())
    }
}
