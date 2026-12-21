@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.ble.RingError
import dev.ringlab.app.data.UtcTime
import dev.ringlab.app.live.LivePhase
import dev.ringlab.app.live.LiveSession
import dev.ringlab.app.sensors.Mark
import dev.ringlab.app.sensors.MeasureSession
import dev.ringlab.app.sensors.RawPhase
import dev.ringlab.app.sensors.RawRow
import dev.ringlab.app.sensors.RawSession
import dev.ringlab.app.sensors.RingActivities
import dev.ringlab.app.sensors.RingActivity
import dev.ringlab.core.MeasureKind
import dev.ringlab.core.Sample
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toKotlinLocalDateTime
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Sensors screen's logic against the fake ring: RawSession, MeasureSession
 * and RingActivities (the single owner of "what is the ring doing now").
 */
class SensorsSessionTest {
    private class Sensors(
        val live: LiveSession,
        val raw: RawSession,
        val measure: MeasureSession,
        val acts: RingActivities,
        val rawBatches: MutableList<List<RawRow>>,
        val stored: MutableList<Sample>,
    )

    private fun TestScope.sensors(rawMaxMs: Long = RawSession.AUTO_STOP_MS): Sensors {
        val base = java.time.LocalDateTime.of(2026, 12, 1, 12, 0, 0)
        val localNow = { base.plusSeconds(testScheduler.currentTime / 1000).toKotlinLocalDateTime() }
        val rawBatches = mutableListOf<List<RawRow>>()
        val stored = mutableListOf<Sample>()
        val live = LiveSession(backgroundScope, localNow, save = {}, timeSource = testTimeSource, method = "1e")
        val raw = RawSession(
            scope = backgroundScope,
            utcNow = { UtcTime.now(Instant.ofEpochMilli(1_796_000_000_000L + testScheduler.currentTime)) },
            save = { rawBatches.add(it) },
            timeSource = testTimeSource,
            maxMs = rawMaxMs,
        )
        val measure = MeasureSession(backgroundScope, localNow, save = { stored.addAll(it) }, timeSource = testTimeSource)
        return Sensors(live, raw, measure, RingActivities(backgroundScope, live, raw, measure), rawBatches, stored)
    }

    // ------------------------------------------------ the raw session

    @Test
    fun theRawSessionShowsCountsRatesAndGraphsAndStoresItsRowsInBatches() = runTest {
        val r = sensorRig()
        r.ring.rawExtra = true
        val s = sensors()
        assertEquals("Raw stream is off.", s.raw.state.value.statusLine())
        assertNull(s.raw.mark()) // nothing to mark yet
        assertNull(s.raw.csv())
        assertTrue(s.raw.start(r.connection, withHr = false))
        assertFalse(s.raw.start(r.connection, withHr = false)) // one at a time
        assertEquals(RawPhase.STARTING, s.raw.state.value.phase)
        assertEquals("Switching the raw stream on… waiting for the first packet", s.raw.state.value.statusLine())
        delay(25_500) // "on" goes out after 300 ms; then a tick every second: 25 ticks of four packets
        var now = s.raw.state.value
        assertEquals(RawPhase.STREAMING, now.phase)
        assertTrue(now.running)
        assertEquals(100, now.packets)
        assertEquals(mapOf("spo2" to 25, "ppg" to 25, "accel" to 25, "unknown" to 25), now.counts)
        assertEquals(1.0, now.rawRate!!, 1e-9) // 4 packets a second = ONE of each kind per second, and that is the rate shown
        assertEquals("Streaming · 24 s · 100 packets · 1.0 per second of each kind", now.statusLine())
        assertEquals(listOf(25, 25, 25), listOf(now.graphs.accel.size, now.graphs.ppg.size, now.graphs.spo2.size))
        assertEquals(0x2981.toDouble(), now.graphs.ppg.last().value)
        assertEquals(0x1203 / 8192.0, now.graphs.accel.last().g1, 1e-9) // the 16-bit decode, 8192 counts per g
        assertEquals(0x0102, now.graphs.unknownCounter)
        assertTrue(now.graphs.hr.isEmpty())
        assertEquals("", now.experiment)
        // a mark lands on the clock of the samples: the newest packet came at 25.0 s, 200 ms ago
        assertEquals(Mark(1, 25_200), s.raw.mark())
        assertEquals(listOf(Mark(1, 25_200)), s.raw.state.value.graphs.marks)
        // rows are stored in batches (every 10 s), not one by one
        assertEquals(listOf(36, 40), s.rawBatches.map { it.size })
        s.raw.stop("Stopped: the Sensors screen was left.")
        assertEquals(listOf("raw on", "raw stop", "raw stop", "raw off"), r.names) // the off sequence is out when stop() returns
        assertFalse(r.ring.rawStreaming)
        assertFalse(r.ring.sensorOn) // leaving the screen (a cancellation): the sensor is released
        assertFalse(s.raw.running)
        now = s.raw.state.value
        assertEquals(RawPhase.STOPPED, now.phase)
        assertEquals("Stopped: the Sensors screen was left.", now.statusLine())
        val rows = s.rawBatches.flatten()
        assertEquals(101, rows.size) // nothing was lost on the way out: 100 packets and the mark
        assertEquals(101, now.rows)
        assertEquals(listOf("spo2", "ppg", "accel", "unknown"), rows.take(4).map { it.kind })
        assertEquals("mark", rows.last().kind)
        assertEquals(1000L, rows.first().elapsedMs)
        assertTrue(rows.first().tUtc.startsWith("2026-11-") && rows.first().tUtc.endsWith("Z"))
        // the CSV of the session stays available after it ended
        val csv = assertNotNull(s.raw.csv()).split("\r\n")
        assertEquals(1 + 101 + 1, csv.size)
        assertTrue(csv[1].contains(",1.000,spo2,a1013039000500070009000000000020,12345,,,,5,7,9,"), csv[1])
        assertTrue(csv[101].endsWith(",25.200,mark,,,,,,,,,,,,,,,,,,,,,,,,,,,1"), csv[101])
        // a new session starts empty
        assertTrue(s.raw.start(r.connection, withHr = false))
        assertEquals(0, s.raw.state.value.packets)
        assertNull(s.raw.csv())
        s.raw.stop()
        s.raw.stop() // twice does nothing
        assertEquals(listOf("raw on", "raw stop", "raw stop", "raw off"), r.names) // stopped before its "on" went out: nothing more was sent
    }

    @Test
    fun theStopButtonSwitchesOffTwiceAndThenChecksThatTheRingWentQuiet() = runTest {
        var r = sensorRig()
        var s = sensors()
        s.raw.start(r.connection, withHr = false)
        delay(5_500)
        s.raw.requestStop()
        assertTrue(s.raw.state.value.stopping)
        assertEquals("Switching the raw stream off…", s.raw.state.value.statusLine())
        delay(3_000)
        assertEquals(RawPhase.STOPPED, s.raw.state.value.phase)
        assertEquals("Stopped.", s.raw.state.value.statusLine())
        assertFalse(s.raw.state.value.stopping)
        assertEquals(listOf("raw on", "raw stop", "raw stop", "raw off"), r.names)
        assertEquals(200L, r.writes[2].first - r.writes[1].first)
        assertFalse(r.ring.sensorOn) // the Stop button released the sensor
        assertEquals(15, s.rawBatches.flatten().size)
        assertNull(s.raw.mark()) // not while nothing streams

        // a ring that ignores every off: the off sequence is sent once more, then the user is told
        r = sensorRig()
        r.ring.rawIgnoresOff = true
        s = sensors()
        s.raw.start(r.connection, withHr = false)
        delay(5_500)
        s.raw.requestStop()
        delay(6_000)
        assertEquals(RawPhase.STOPPED, s.raw.state.value.phase)
        assertTrue("WARNING: raw packets kept arriving after the off packet" in s.raw.state.value.note, s.raw.state.value.note)
        assertTrue("put it on the charger" in s.raw.state.value.note, s.raw.state.value.note)
        assertFalse("disconnect" in s.raw.state.value.note, s.raw.state.value.note) // a disconnect does not end raw mode
        assertEquals(listOf("raw on") + SensorRig.OFF_NAMES + SensorRig.OFF_NAMES, r.names)
        assertEquals(15, s.raw.state.value.packets) // what came after the off is not counted or drawn
    }

    @Test
    fun theRawStreamStopsByItselfAfterTenMinutesWithANote() = runTest {
        val r = sensorRig()
        val s = sensors()
        assertEquals(600_000L, RawSession.AUTO_STOP_MS)
        s.raw.start(r.connection, withHr = false)
        delay(9 * 60_000L)
        assertTrue(s.raw.state.value.running)
        delay(60_000L + 5_000)
        val now = s.raw.state.value
        assertEquals(RawPhase.STOPPED, now.phase)
        assertEquals(RawSession.AUTO_STOP_TEXT, now.note)
        assertTrue(now.statusLine().startsWith("Stopped by itself after 10 minutes to save the ring's battery"))
        assertEquals(listOf("raw on", "raw stop", "raw stop", "raw off"), r.names)
        assertEquals(600_000L, r.writes[1].first - r.writes[0].first)
        assertFalse(r.ring.rawStreaming)
        assertFalse(r.ring.sensorOn) // the auto-stop released the sensor
        // 600 ticks of three packets; the last tick falls on the very millisecond of the limit
        assertTrue(now.packets in 1797..1800, "${now.packets}")
        assertEquals(now.packets, s.rawBatches.flatten().size) // every packet shown was stored
        assertTrue(s.rawBatches.size >= 55 && s.rawBatches.all { it.size <= 100 }, s.rawBatches.map { it.size }.toString())
        // the graphs kept the newest 120 of each
        assertEquals(listOf(120, 120, 120), listOf(now.graphs.accel.size, now.graphs.ppg.size, now.graphs.spo2.size))
        assertTrue(now.graphs.accel.last().tMs >= 599_000L)
    }

    @Test
    fun aRingThatSendsNothingOrRefusesOrDisconnectsEndsTheSessionWithAReason() = runTest {
        var r = sensorRig()
        r.ring.rawMode = "silent"
        var s = sensors()
        s.raw.start(r.connection, withHr = false)
        delay(10_200)
        assertEquals(RawPhase.STARTING, s.raw.state.value.phase) // the ring gets its 10 s
        delay(2_800) // the offs, and the same short listen as after any end
        assertEquals(RawPhase.ERROR, s.raw.state.value.phase)
        assertEquals(RawSession.NO_DATA_TEXT, s.raw.state.value.statusLine())
        assertEquals(listOf("raw on", "raw stop", "raw stop", "raw off"), r.names) // switched off again all the same
        assertEquals(10_000L, r.writes[1].first - r.writes[0].first)

        r = sensorRig()
        r.ring.rawMode = "refuse"
        s = sensors()
        s.raw.start(r.connection, withHr = false)
        delay(3_000)
        assertEquals(RawPhase.ERROR, s.raw.state.value.phase)
        assertEquals(RawSession.REFUSED_TEXT, s.raw.state.value.note)
        assertEquals(listOf("raw on", "raw stop", "raw stop", "raw off"), r.names)

        r = sensorRig()
        s = sensors()
        s.raw.start(r.connection, withHr = false)
        delay(4_500)
        r.link.drop()
        runCurrent()
        assertEquals(RawPhase.STOPPED, s.raw.state.value.phase)
        assertEquals(RawSession.DISCONNECTED_TEXT, s.raw.state.value.note)
        assertEquals(listOf("raw on"), r.names) // nobody to send the off to
        assertEquals(12, s.rawBatches.flatten().size) // what had arrived is kept
        assertFalse(s.raw.start(r.connection, withHr = false)) // not on a dead connection
    }

    @Test
    fun aWriteThatFailsEndsTheSessionWithItsMessage() = runTest {
        val r = sensorRig()
        r.link.failWrite = { it.hex() == SensorRig.ON }
        val s = sensors()
        s.raw.start(r.connection, withHr = false)
        delay(2_000)
        assertEquals(RawPhase.ERROR, s.raw.state.value.phase)
        assertEquals("Android refused to start the operation", s.raw.state.value.note)
        assertEquals(listOf("raw stop", "raw stop", "raw off"), r.names)
    }

    @Test
    fun theRateShownIsPerKindNotTheBurstOfFourTogether() = runTest {
        // the real ring: four packets within a millisecond, once a second. After the second
        // tick "all packets together" would read (8 - 1) / 1 s = 7 per second.
        val r = sensorRig()
        r.ring.rawExtra = true
        val s = sensors()
        s.raw.start(r.connection, withHr = false)
        delay(1_500)
        assertEquals(4, s.raw.state.value.packets)
        assertNull(s.raw.state.value.rawRate) // one packet of each kind: no rate yet
        delay(1_000)
        assertEquals(8, s.raw.state.value.packets)
        assertEquals(1.0, s.raw.state.value.rawRate!!, 1e-9)
        delay(3_000)
        assertEquals("Streaming · 4 s · 20 packets · 1.0 per second of each kind", s.raw.state.value.statusLine())
        s.raw.stop()
    }

    // ------------------------------------------------ the heart-rate experiment

    @Test
    fun theExperimentReportsBothStreamsWhileTheyRunAndAtTheEnd() = runTest {
        val r = sensorRig()
        val s = sensors()
        s.raw.start(r.connection, withHr = true)
        delay(10_600)
        var now = s.raw.state.value
        assertTrue(now.withHr)
        assertEquals(10, now.hrPackets)
        assertEquals(8, now.hrValid)
        assertEquals(30, now.packets)
        assertEquals(1.0, now.hrRate)
        assertEquals(
            "Experiment: heart rate 10 packets (1.00/s, 8 with a value) · raw 30 packets (1.00/s of each kind)",
            now.experiment,
        )
        assertEquals(67, now.graphs.bpm)
        assertEquals(8, now.graphs.hr.size) // only packets with a value are plotted
        s.raw.requestStop()
        delay(3_000)
        now = s.raw.state.value
        assertEquals(RawPhase.STOPPED, now.phase)
        assertEquals(
            "Experiment result: both streams ran together. heart rate 10 packets (1.00/s, 8 with a value) · raw 30 packets (1.00/s of each kind)",
            now.experiment,
        )
        // heart rate first, then raw; raw off twice, then heart rate
        assertEquals(listOf("1e start", "raw on", "raw stop", "raw stop", "raw off", "1e stop"), r.names)
        assertFalse(r.ring.rawStreaming || r.ring.slotBusy)
        // the heart-rate packets are in the session's rows and its CSV too
        assertEquals(10, s.rawBatches.flatten().count { it.kind == "hr" })
        assertTrue(assertNotNull(s.raw.csv()).contains(",hr,,,,,,,,,,,,,,,,,,,,,67,,,,,,"))
    }

    @Test
    fun theExperimentSaysWhenOneOfTheStreamsStops() = runTest {
        // heart rate runs for five packets, then the ring drops it while raw goes on
        var r = sensorRig()
        r.ring.hrLimit = 5
        var s = sensors()
        s.raw.start(r.connection, withHr = true)
        delay(8_400)
        assertFalse("STOPPED" in s.raw.state.value.experiment, s.raw.state.value.experiment)
        delay(4_000)
        var text = s.raw.state.value.experiment
        assertTrue(text.startsWith("Experiment: heart rate 5 packets (1.00/s, 3 with a value) · raw 36 packets"), text)
        assertTrue(text.endsWith(" · heart rate STOPPED 6 s ago"), text)
        assertTrue(s.raw.state.value.running) // raw goes on; the user decides
        s.raw.stop()
        assertEquals(listOf("1e start", "raw on", "raw stop", "raw stop", "raw off", "1e stop"), r.names)

        // the other way round: raw stops after three ticks, heart rate goes on
        r = sensorRig()
        r.ring.rawLimit = 3
        s = sensors()
        s.raw.start(r.connection, withHr = true)
        delay(12_400)
        text = s.raw.state.value.experiment
        assertTrue(text.startsWith("Experiment: heart rate 12 packets"), text)
        assertTrue(text.endsWith(" · raw STOPPED 8 s ago"), text)
        assertEquals("Streaming · 11 s · 9 packets · 1.0 per second of each kind · NOTHING for 8 s", s.raw.state.value.statusLine())
        s.raw.stop()
    }

    @Test
    fun theExperimentSaysWhenOneOfTheStreamsNeverCame() = runTest {
        // the ring refuses heart rate while raw is on
        var r = sensorRig()
        r.ring.hrMode = "refuse"
        var s = sensors()
        s.raw.start(r.connection, withHr = true)
        delay(6_400)
        assertTrue(s.raw.state.value.experiment.endsWith(" · no heart-rate packet yet"), s.raw.state.value.experiment)
        s.raw.requestStop()
        delay(3_000)
        assertEquals(
            "Experiment result: raw data arrived, heart rate did NOT while raw mode was on. " +
                "heart rate 0 packets (n/a, 0 with a value) · raw 18 packets (1.00/s of each kind)",
            s.raw.state.value.experiment,
        )
        assertEquals(listOf("1e start", "raw on", "raw stop", "raw stop", "raw off", "1e stop"), r.names)

        // heart rate runs, raw never starts: the 10 s rule ends the session
        r = sensorRig()
        r.ring.rawMode = "silent"
        s = sensors()
        s.raw.start(r.connection, withHr = true)
        delay(6_400)
        assertTrue(s.raw.state.value.experiment.endsWith(" · no raw packet yet"), s.raw.state.value.experiment)
        delay(7_000)
        assertEquals(RawPhase.ERROR, s.raw.state.value.phase)
        assertEquals(RawSession.NO_DATA_TEXT, s.raw.state.value.note)
        assertTrue(s.raw.state.value.experiment.startsWith("Experiment result: heart rate arrived, raw data did NOT. heart rate 10 packets"))
        assertEquals(listOf("1e start", "raw on", "raw stop", "raw stop", "raw off", "1e stop"), r.names)

        assertEquals("both streams ran together", RawSession.verdict(rawPackets = 9, hrPackets = 3))
        assertEquals("raw data arrived, heart rate did NOT while raw mode was on", RawSession.verdict(9, 0))
        assertEquals("heart rate arrived, raw data did NOT", RawSession.verdict(0, 3))
        assertEquals("neither stream delivered anything", RawSession.verdict(0, 0))
    }

    // ------------------------------------------------ on-demand readings

    @Test
    fun aMeasurementShowsItsProgressAndStoresTheConfirmedValue() = runTest {
        val r = sensorRig()
        val s = sensors()
        assertTrue(s.measure.start(r.connection, MeasureKind.SPO2))
        assertFalse(s.measure.start(r.connection, MeasureKind.STRESS)) // one at a time
        assertEquals(MeasureKind.SPO2, s.measure.state.value.running)
        delay(30_600)
        var outcome = s.measure.state.value.outcomes.getValue(MeasureKind.SPO2)
        assertTrue(outcome.running)
        assertEquals(listOf("still measuring… 30 s · 30 packets"), outcome.lines())
        assertEquals(30, outcome.zeroFrames)
        assertNull(outcome.valueText)
        delay(21_000) // the first value comes with packet 51
        outcome = s.measure.state.value.outcomes.getValue(MeasureKind.SPO2)
        assertEquals(listOf("still measuring… 51 s · 51 packets", "value so far: 97 % (not final)"), outcome.lines())
        assertTrue(s.stored.isEmpty())
        delay(3_000)
        assertNull(s.measure.state.value.running)
        assertFalse(s.measure.running)
        outcome = s.measure.state.value.outcomes.getValue(MeasureKind.SPO2)
        assertFalse(outcome.running)
        assertTrue(outcome.final && outcome.confirmed)
        assertEquals("value", outcome.ended)
        assertEquals("97 %", outcome.valueText)
        assertEquals(listOf("97 % · confirmed (held for 3 packets; 53 packets, 50 still-measuring, 53 s)"), outcome.lines())
        // stored like the Python tool: spo2_spot, 1 second, at the phone's local time of the value
        assertEquals(listOf(Sample("spo2_spot", LocalDateTime(2026, 12, 1, 12, 0, 56), 1, 97.0)), s.stored)
        assertEquals(listOf("spo2 start") + List(5) { "spo2 keep" } + "spo2 stop", r.names)
        assertEquals(
            mapOf(MeasureKind.SPO2 to "spo2_spot", MeasureKind.STRESS to "stress_spot", MeasureKind.HRV to "hrv_spot", MeasureKind.TEMPERATURE to "skin_temp_spot_c"),
            MeasureSession.METRICS,
        )
    }

    @Test
    fun hrvSendsOneValueThenSilenceAndTheBytes6To7AreShownWhenNonZero() = runTest {
        val r = sensorRig()
        r.ring.measureIbi = 812
        val s = sensors()
        s.measure.start(r.connection, MeasureKind.HRV)
        delay(125_000)
        val outcome = s.measure.state.value.outcomes.getValue(MeasureKind.HRV)
        assertEquals("single value", outcome.ended)
        assertTrue(outcome.final)
        assertFalse(outcome.confirmed)
        assertEquals("46 ms", outcome.valueText)
        assertEquals(
            listOf(
                "46 ms · not confirmed: the ring sent it once and then went quiet (115 packets, 114 still-measuring, 120 s). Stored as its result.",
                "possible beat interval (unverified): 812 ms (in 115 packets)",
            ),
            outcome.lines(),
        )
        assertEquals(listOf(Sample("hrv_spot", LocalDateTime(2026, 12, 1, 12, 1, 58), 1, 46.0)), s.stored)
        assertEquals("hrv stop", r.names.last())

        // bytes 6..7 zero in every packet: nothing is claimed
        val r2 = sensorRig()
        val s2 = sensors()
        s2.measure.start(r2.connection, MeasureKind.HRV)
        delay(125_000)
        val plain = s2.measure.state.value.outcomes.getValue(MeasureKind.HRV)
        assertNull(plain.ibiText)
        assertEquals(1, plain.lines().size)
        // and only HRV shows them
        val r3 = sensorRig()
        r3.ring.measureIbi = 700
        val s3 = sensors()
        s3.measure.start(r3.connection, MeasureKind.STRESS)
        delay(20_000)
        assertNull(s3.measure.state.value.outcomes.getValue(MeasureKind.STRESS).ibiText)
        // (the test's phone clock runs on through the three rings: 12:04:27 is when the last of its three values came)
        assertEquals(listOf(Sample("stress_spot", LocalDateTime(2026, 12, 1, 12, 4, 27), 1, 42.0)), s3.stored)
    }

    @Test
    fun aValueThatWasNotConfirmedIsShownAsSuchAndNotStored() = runTest {
        var r = sensorRig()
        r.ring.measureScript[MeasureKind.SPO2] = List(2_000) { listOf(0, 96, 97, 98)[it % 4] }
        var s = sensors()
        s.measure.start(r.connection, MeasureKind.SPO2)
        delay(95_000)
        var outcome = s.measure.state.value.outcomes.getValue(MeasureKind.SPO2)
        assertEquals("timeout", outcome.ended)
        assertFalse(outcome.final || outcome.confirmed)
        assertTrue(outcome.lines().single().contains(" · NOT CONFIRMED (timed out before it was held for 3 packets"), outcome.lines().toString())
        assertTrue(outcome.lines().single().endsWith("Not stored."))
        assertTrue(s.stored.isEmpty())
        assertEquals("spo2 stop", r.names.last())

        // no value at all
        r = sensorRig()
        r.ring.measureScript[MeasureKind.STRESS] = List(2_000) { 0 }
        s = sensors()
        s.measure.start(r.connection, MeasureKind.STRESS)
        delay(95_000)
        outcome = s.measure.state.value.outcomes.getValue(MeasureKind.STRESS)
        assertEquals(listOf("no value (timed out; 90 packets, 90 still-measuring, 90 s)"), outcome.lines())
        assertTrue(s.stored.isEmpty())

        // the ring's own error flag is shown while it measures
        r = sensorRig()
        r.ring.measureError = 1
        r.ring.measureScript[MeasureKind.HRV] = List(2_000) { 0 }
        s = sensors()
        s.measure.start(r.connection, MeasureKind.HRV)
        delay(5_600)
        assertEquals(listOf("still measuring… 5 s · 5 packets · worn incorrectly"), s.measure.state.value.outcomes.getValue(MeasureKind.HRV).lines())
        s.measure.stop("Stopped.")
        assertEquals(listOf("hrv start", "hrv stop"), r.names) // the stop packet is out when stop() returns
        outcome = s.measure.state.value.outcomes.getValue(MeasureKind.HRV)
        assertFalse(outcome.running)
        assertEquals(listOf("Stopped."), outcome.lines())
        assertNull(s.measure.state.value.running)
        assertTrue(s.stored.isEmpty())
    }

    @Test
    fun aMeasurementThatIsRefusedOrUnansweredOrLosesTheRingSaysSo() = runTest {
        var r = sensorRig()
        r.ring.measureMode = "refuse"
        var s = sensors()
        s.measure.start(r.connection, MeasureKind.SPO2)
        delay(2_000)
        assertEquals(listOf("refused by the ring (error reply)"), s.measure.state.value.outcomes.getValue(MeasureKind.SPO2).lines())
        assertEquals(listOf("spo2 start", "spo2 stop"), r.names)

        r = sensorRig()
        r.ring.measureMode = "silent"
        s = sensors()
        s.measure.start(r.connection, MeasureKind.SPO2)
        delay(21_000)
        assertEquals(listOf("no reply at all from the ring"), s.measure.state.value.outcomes.getValue(MeasureKind.SPO2).lines())

        r = sensorRig()
        s = sensors()
        s.measure.start(r.connection, MeasureKind.SPO2)
        delay(5_600)
        r.link.drop()
        runCurrent()
        val outcome = s.measure.state.value.outcomes.getValue(MeasureKind.SPO2)
        assertEquals("disconnected", outcome.ended)
        assertEquals(listOf("no value (the ring disconnected; 5 packets, 5 still-measuring, 5 s)"), outcome.lines())
        assertEquals(listOf("spo2 start"), r.names)
        assertFalse(s.measure.start(r.connection, MeasureKind.SPO2))
        assertTrue(s.stored.isEmpty())
    }

    @Test
    fun temperatureIsOnlySentToARingWhoseHardwareStringSaysR09() = runTest {
        assertTrue(MeasureSession.temperatureAllowed("RT09CR2_V3.0"))
        assertTrue(MeasureSession.temperatureAllowed("RT09_V3.1"))
        for (hardware in listOf("RT11CR_V1.0", "RT12_V1", "XYZ_V1", "", null)) assertFalse(MeasureSession.temperatureAllowed(hardware), "$hardware")

        // an R12, an unknown ring, and a ring that only LOOKS like an R09 by its advertised name
        for ((hardware, name) in listOf("RT11CR_V1.0" to "COLMI R12_E00A", "XYZ_V1" to null, null to "COLMI Ring 2", null to "R09_0605")) {
            val r = sensorRig()
            r.link.hardware = hardware
            r.link.name = name
            val s = sensors()
            s.acts.startLive(r.connection)
            delay(3_500)
            assertFalse(s.acts.startMeasure(r.connection, MeasureKind.TEMPERATURE), "$hardware / $name")
            delay(5_000)
            assertEquals(listOf("1e start"), r.names, "$hardware / $name") // nothing was sent, and nothing was stopped for it
            assertTrue(s.live.running)
            val outcome = s.measure.state.value.outcomes.getValue(MeasureKind.TEMPERATURE)
            assertEquals(listOf(MeasureSession.NOT_R09_TEXT), outcome.lines())
            assertTrue(r.hex.none { it.startsWith("690b") || it.startsWith("6a0b") })
            // the other three are offered to any ring
            assertTrue(s.acts.startMeasure(r.connection, MeasureKind.STRESS))
        }

        // an R09
        val r = sensorRig()
        assertEquals("RT09CR2_V3.0", r.link.hardware)
        val s = sensors()
        assertTrue(s.acts.startMeasure(r.connection, MeasureKind.TEMPERATURE))
        delay(10_000)
        assertEquals(listOf("temperature start", "temperature stop"), r.names)
        assertEquals("35.4 C", s.measure.state.value.outcomes.getValue(MeasureKind.TEMPERATURE).valueText)
        assertEquals(listOf("skin_temp_spot_c"), s.stored.map { it.metric })
        assertEquals(35.4, s.stored.single().value, 1e-9)
    }

    // ------------------------------------------------ one owner of "what is the ring doing now"

    @Test
    fun startingTheRawStreamStopsLiveHeartRateFirstAndLiveComesBackAfterwards() = runTest {
        val r = sensorRig()
        val s = sensors()
        assertEquals(RingActivity.IDLE, s.acts.current())
        assertTrue(s.acts.startLive(r.connection))
        assertFalse(s.acts.startLive(r.connection)) // already running
        delay(5_500)
        assertEquals(RingActivity.LIVE_HR, s.acts.current())
        assertEquals(RingActivity.LIVE_HR, s.acts.activity.value)
        assertTrue(s.acts.startRaw(r.connection, withHr = false))
        // when startRaw returns, live's stop packet has been written and raw's "on" has not
        assertEquals(listOf("1e start", "1e stop"), r.names)
        assertEquals(LivePhase.STOPPED, s.live.state.value.phase)
        assertEquals("Stopped for the raw stream.", s.live.state.value.statusLine())
        assertEquals(RingActivity.RAW, s.acts.current())
        assertFalse(s.acts.startLive(r.connection)) // not while raw runs
        delay(5_500)
        assertEquals(listOf("1e start", "1e stop", "raw on"), r.names)
        assertEquals(RingActivity.RAW, s.acts.activity.value)
        assertFalse(r.ring.slotBusy) // the ring really stopped measuring heart rate
        s.raw.requestStop()
        delay(3_500)
        // raw off (twice), the check, and only then live heart rate again
        assertEquals(listOf("1e start", "1e stop", "raw on", "raw stop", "raw stop", "raw off", "1e start"), r.names)
        assertEquals(RingActivity.LIVE_HR, s.acts.current())
        assertEquals(RingActivity.LIVE_HR, s.acts.activity.value)
        assertTrue(r.writes[6].first - r.writes[5].first >= 2_000) // after the 0.5 s + 1.5 s listen
        assertFalse(r.ring.sensorOn)
    }

    @Test
    fun liveDoesNotComeBackIfItWasNotRunningOrIsNoLongerAllowed() = runTest {
        // it was off before
        var r = sensorRig()
        var s = sensors()
        s.acts.startRaw(r.connection, withHr = false)
        delay(3_500)
        s.raw.requestStop()
        delay(5_000)
        assertEquals(listOf("raw on", "raw stop", "raw stop", "raw off"), r.names)
        assertEquals(RingActivity.IDLE, s.acts.current())
        assertEquals(RingActivity.IDLE, s.acts.activity.value)

        // the user pressed Stop on the home screen meanwhile (allowStart says no)
        r = sensorRig()
        s = sensors()
        s.acts.startLive(r.connection)
        delay(2_500)
        s.acts.startRaw(r.connection, withHr = false)
        delay(3_500)
        s.live.allowStart = { false }
        s.raw.requestStop()
        delay(5_000)
        assertEquals(listOf("1e start", "1e stop", "raw on", "raw stop", "raw stop", "raw off"), r.names)
        assertEquals(RingActivity.IDLE, s.acts.current())
    }

    @Test
    fun aMeasurementStopsTheRawStreamFirst() = runTest {
        val r = sensorRig()
        val s = sensors()
        s.acts.startLive(r.connection)
        delay(2_500)
        s.acts.startRaw(r.connection, withHr = false)
        delay(4_500)
        assertTrue(s.acts.startMeasure(r.connection, MeasureKind.STRESS))
        // both offs are written before the measurement's first packet
        assertEquals(listOf("1e start", "1e stop", "raw on", "raw stop", "raw stop", "raw off"), r.names)
        assertEquals(RawPhase.STOPPED, s.raw.state.value.phase)
        assertEquals("Stopped for a measurement.", s.raw.state.value.note)
        assertFalse(r.ring.sensorOn) // another activity starting released the sensor
        assertEquals(RingActivity.MEASURE, s.acts.current())
        assertFalse(s.acts.startLive(r.connection))
        delay(1_000)
        assertEquals(RingActivity.MEASURE, s.acts.activity.value)
        assertFalse(r.ring.rawStreaming)
        delay(10_000)
        // the measurement ended by itself (stress: 8 packets); live heart rate, pushed aside twice, is back
        assertEquals(
            listOf("1e start", "1e stop", "raw on", "raw stop", "raw stop", "raw off", "stress start", "stress stop", "1e start"),
            r.names,
        )
        assertEquals(RingActivity.LIVE_HR, s.acts.current())
        assertEquals(42.0, s.stored.single().value)
        // and the other way round: the raw stream stops a running measurement
        assertTrue(s.acts.startMeasure(r.connection, MeasureKind.SPO2))
        delay(5_500)
        assertTrue(s.acts.startRaw(r.connection, withHr = false))
        assertEquals(listOf("1e stop", "spo2 start", "spo2 stop"), r.names.drop(9))
        assertEquals(listOf("Stopped for the raw stream."), s.measure.state.value.outcomes.getValue(MeasureKind.SPO2).lines())
        delay(1_000)
        assertEquals("raw on", r.names.last())
        assertEquals(RingActivity.RAW, s.acts.current())
    }

    @Test
    fun aSyncStopsTheRawStreamFirstAndNothingStartsWhileItRuns() = runTest {
        val r = sensorRig()
        val s = sensors()
        s.acts.startLive(r.connection)
        delay(2_500)
        s.acts.startRaw(r.connection, withHr = false)
        delay(4_500)
        val percent = s.acts.exclusive(r.connection, "Paused for: Sync") {
            // the raw stream was switched off (twice) before the action's first packet
            assertEquals(listOf("1e start", "1e stop", "raw on", "raw stop", "raw stop", "raw off"), r.names)
            assertEquals(RingActivity.ACTION, s.acts.current())
            assertFalse(s.acts.startRaw(r.connection, withHr = false))
            assertFalse(s.acts.startMeasure(r.connection, MeasureKind.SPO2))
            assertFalse(s.acts.startLive(r.connection))
            val battery = r.connection.battery()
            delay(5_000) // a long action: still nothing else on the ring
            assertFalse(r.ring.rawStreaming || r.ring.slotBusy)
            battery?.percent
        }
        assertEquals(87, percent)
        assertEquals("Paused for: Sync", s.raw.state.value.note)
        delay(1_000)
        // afterwards live heart rate (the background activity) comes back; the raw stream does not
        assertEquals(listOf("1e start", "1e stop", "raw on", "raw stop", "raw stop", "raw off", "battery", "1e start"), r.names)
        assertEquals(RingActivity.LIVE_HR, s.acts.current())
    }

    @Test
    fun anActionThatFailsStillLetsGoOfTheRing() = runTest {
        val r = sensorRig()
        val s = sensors()
        s.acts.startLive(r.connection)
        delay(2_500)
        val e = runCatching { s.acts.exclusive(r.connection, "Paused") { error("sync failed") } }.exceptionOrNull()
        assertEquals("sync failed", e?.message)
        delay(1_000)
        assertEquals(listOf("1e start", "1e stop", "1e start"), r.names)
        assertTrue(s.acts.startRaw(r.connection, withHr = false)) // not stuck in ACTION
    }

    @Test
    fun theExperimentIsTheOneExceptionAndItStopsBoth() = runTest {
        val r = sensorRig()
        val s = sensors()
        var together = 0
        backgroundScope.launch {
            while (true) {
                delay(100)
                if (r.ring.rawStreaming && r.ring.slotBusy) together++
            }
        }
        s.acts.startLive(r.connection)
        delay(4_500)
        assertTrue(s.acts.startRaw(r.connection, withHr = true))
        // the home screen's live session is stopped like for anything else: the experiment runs its own 1e stream
        assertEquals(listOf("1e start", "1e stop"), r.names)
        assertFalse(s.live.running)
        assertEquals(RingActivity.RAW_WITH_HR, s.acts.current())
        assertEquals(0, together)
        delay(8_500)
        assertEquals(listOf("1e start", "1e stop", "1e start", "raw on"), r.names)
        assertEquals(RingActivity.RAW_WITH_HR, s.acts.activity.value)
        assertTrue(together > 50, "$together") // here, and only here, both run on the ring
        assertTrue(s.raw.state.value.experiment.startsWith("Experiment: heart rate 8 packets"), s.raw.state.value.experiment)
        s.acts.stopSensors(r.connection, "Stopped: the Sensors screen was left.")
        // raw off twice, then the experiment's heart rate; both are out when stopSensors returns
        assertEquals(listOf("raw stop", "raw stop", "raw off", "1e stop"), r.names.drop(4))
        assertFalse(r.ring.rawStreaming || r.ring.slotBusy)
        assertTrue(s.raw.state.value.experiment.startsWith("Experiment result: both streams ran together."))
        assertFalse(r.ring.sensorOn) // leaving the Sensors screen released the sensor
        delay(1_000)
        assertEquals("1e start", r.names.last()) // the home screen's live heart rate is back
        assertEquals(RingActivity.LIVE_HR, s.acts.current())
    }

    @Test
    fun withoutTheExperimentTheRingNeverDoesTwoThingsAtOnce() = runTest {
        val r = sensorRig()
        val s = sensors()
        var together = 0
        backgroundScope.launch {
            while (true) {
                delay(50)
                if (r.ring.rawStreaming && r.ring.slotBusy) together++
            }
        }
        s.acts.startLive(r.connection)
        delay(3_300)
        s.acts.startRaw(r.connection, withHr = false)
        delay(3_300)
        s.acts.startMeasure(r.connection, MeasureKind.SPO2)
        delay(3_300)
        s.acts.startRaw(r.connection, withHr = false)
        delay(3_300)
        s.acts.exclusive(r.connection, "Paused for: Sync") { r.connection.battery() }
        delay(3_300)
        s.acts.startMeasure(r.connection, MeasureKind.HRV)
        delay(3_300)
        s.acts.stopSensors(r.connection, "left")
        delay(3_300)
        s.acts.startRaw(r.connection, withHr = false)
        delay(3_300)
        s.acts.stopAll("gone")
        assertEquals(0, together)
        assertFalse(r.ring.rawStreaming || r.ring.slotBusy)
        // every start has its stop, and each stop comes before the next start
        assertEquals(
            listOf(
                "1e start", "1e stop",
                "raw on", "raw stop", "raw stop", "raw off",
                "spo2 start", "spo2 stop",
                "raw on", "raw stop", "raw stop", "raw off",
                "battery",
                "1e start", "1e stop",
                "hrv start", "hrv stop",
                "1e start", "1e stop",
                "raw on", "raw stop", "raw stop", "raw off",
            ),
            r.names,
        )
    }

    @Test
    fun leavingTheAppStopsEverythingAndNothingComesBackByItself() = runTest {
        val r = sensorRig()
        val s = sensors()
        s.acts.startLive(r.connection)
        delay(2_500)
        s.acts.startRaw(r.connection, withHr = true)
        delay(4_500)
        s.acts.stopAll("Stopped while the app was not on screen.")
        assertEquals(listOf("1e start", "1e stop", "1e start", "raw on", "raw stop", "raw stop", "raw off", "1e stop"), r.names)
        assertEquals("Stopped while the app was not on screen.", s.raw.state.value.note)
        assertFalse(r.ring.sensorOn)
        delay(30_000)
        assertEquals(8, r.names.size) // live heart rate was pushed aside, but the app is gone: it stays off
        assertEquals(RingActivity.IDLE, s.acts.current())
        assertEquals(RingActivity.IDLE, s.acts.activity.value)
        assertFalse(r.ring.rawStreaming || r.ring.slotBusy)

        // a measurement too
        s.acts.startMeasure(r.connection, MeasureKind.HRV)
        delay(4_500)
        s.acts.stopAll("Disconnected.")
        assertEquals(listOf("hrv start", "hrv stop"), r.names.drop(8))
        // the link is closed 300 ms after that stop packet, not at once
        r.connection.close()
        assertEquals(300L, r.link.closedAt.single() - r.writes.last().first)
    }

    @Test
    fun leavingTheSensorsScreenStopsRawAndAMeasurementAndBringsLiveBack() = runTest {
        val r = sensorRig()
        val s = sensors()
        s.acts.startLive(r.connection)
        delay(2_500)
        s.acts.startMeasure(r.connection, MeasureKind.HRV)
        delay(4_500)
        s.acts.stopSensors(r.connection, "Stopped: the Sensors screen was left.")
        assertEquals(listOf("1e start", "1e stop", "hrv start", "hrv stop"), r.names)
        assertEquals(listOf("Stopped: the Sensors screen was left."), s.measure.state.value.outcomes.getValue(MeasureKind.HRV).lines())
        delay(1_000)
        assertEquals("1e start", r.names.last())
        assertEquals(RingActivity.LIVE_HR, s.acts.current())
        s.acts.stopSensors(r.connection, "again") // nothing of the sensors runs: live is left alone
        delay(1_000)
        assertEquals(5, r.names.size)
        // the user's own Stop on the home screen: live stays off
        s.acts.stopLive("Stopped. Tap Resume to measure again.")
        delay(5_000)
        assertEquals(listOf("1e start", "1e stop", "hrv start", "hrv stop", "1e start", "1e stop"), r.names)
        assertEquals(RingActivity.IDLE, s.acts.current())
    }

    // ------------------------------------------------ a ring that keeps streaming is not free

    @Test
    fun aRingThatKeepsStreamingAfterTheOffGetsNothingElseStartedOnIt() = runTest {
        val r = sensorRig()
        r.ring.rawIgnoresOff = true
        val s = sensors()
        val told = mutableListOf<RingConnection>()
        s.acts.onRingNotFree = { told.add(it) }
        s.acts.startLive(r.connection)
        delay(2_500)
        assertTrue(s.acts.startRaw(r.connection, withHr = false))
        delay(5_500)
        assertTrue(s.acts.isFree(r.connection))
        s.raw.requestStop() // the Stop button: the off sequence, the check sees a1 packets, the sequence again, the check
        delay(6_000)
        assertTrue(s.raw.state.value.stillStreaming)
        assertTrue("WARNING: raw packets kept arriving after the off packet" in s.raw.state.value.note)
        assertFalse(s.acts.isFree(r.connection))
        assertEquals(listOf(r.connection), told) // the owner is told once: it closes the link
        // live heart rate was running before, and it does NOT come back on top of the stream
        assertEquals(listOf("1e start", "1e stop", "raw on") + SensorRig.OFF_NAMES + SensorRig.OFF_NAMES, r.names)
        assertFalse(s.acts.startLive(r.connection))
        assertFalse(s.acts.startMeasure(r.connection, MeasureKind.SPO2))
        assertFalse(s.acts.startRaw(r.connection, withHr = false))
        assertFalse(s.acts.startRaw(r.connection, withHr = true))
        val e = runCatching { s.acts.exclusive(r.connection, "Paused for: Sync") { r.connection.battery() } }.exceptionOrNull()
        assertTrue(e is RingError, "$e")
        assertEquals(RingActivities.NOT_FREE_TEXT, e.message)
        s.acts.stopSensors(r.connection, "left") // leaving the screen does not bring live back either
        delay(60_000)
        assertEquals(listOf("1e start", "1e stop", "raw on") + SensorRig.OFF_NAMES + SensorRig.OFF_NAMES, r.names) // nothing was sent since
        assertTrue(r.ring.rawStreaming && !r.ring.slotBusy) // the stream is alone on the ring
        assertEquals(RingActivity.IDLE, s.acts.current())
        assertEquals(1, told.size)
        // the link is closed; a new connection (after the user connects again) starts free
        r.connection.close()
        val again = sensorRig()
        assertTrue(s.acts.isFree(again.connection))
        assertTrue(s.acts.startLive(again.connection))
    }

    @Test
    fun rawPacketsThatArriveAfterAHandOverStopWhatWasStartedMeanwhile() = runTest {
        // Raw is switched off for a measurement without the check (a hand-over). The ring ignores
        // the off: its next packets arrive while the measurement runs. It is stopped, nothing else starts.
        val r = sensorRig()
        r.ring.rawIgnoresOff = true
        val s = sensors()
        val told = mutableListOf<RingConnection>()
        s.acts.onRingNotFree = { told.add(it) }
        s.acts.startLive(r.connection)
        delay(2_500)
        s.acts.startRaw(r.connection, withHr = false)
        delay(4_500)
        assertTrue(s.acts.startMeasure(r.connection, MeasureKind.SPO2))
        assertEquals(listOf("1e start", "1e stop", "raw on") + SensorRig.OFF_NAMES, r.names)
        delay(5_000)
        // the first stray packets: the off sequence once more; packets after that: the ring is not free
        assertEquals(
            listOf("1e start", "1e stop", "raw on") + SensorRig.OFF_NAMES + "spo2 start" + SensorRig.OFF_NAMES + "spo2 stop",
            r.names,
        )
        assertFalse(s.measure.running)
        assertEquals(listOf(RingActivities.NOT_FREE_TEXT), s.measure.state.value.outcomes.getValue(MeasureKind.SPO2).lines())
        assertFalse(s.acts.isFree(r.connection))
        assertEquals(listOf(r.connection), told)
        assertTrue(r.connection.strayRawPackets > 0)
        delay(60_000)
        assertEquals(11, r.names.size) // live heart rate, pushed aside twice, stays off
        assertFalse(r.ring.slotBusy)
        assertTrue(s.stored.isEmpty())
    }

    @Test
    fun rawPacketsOnTheirWayAtTheOffAreNotTakenForAStreamThatGoesOn() = runTest {
        val r = sensorRig()
        val s = sensors()
        val told = mutableListOf<RingConnection>()
        s.acts.onRingNotFree = { told.add(it) }
        s.acts.startLive(r.connection)
        delay(2_500)
        s.acts.startRaw(r.connection, withHr = false)
        delay(4_500)
        s.acts.stopSensors(r.connection, "Stopped: the Sensors screen was left.")
        assertEquals("raw off", r.names.last()) // the last of the off sequence
        delay(100)
        r.link.push(dev.ringlab.core.Protocol.CHAR_NOTIFY_V1, SensorRing.RAW_PPG) // 100 ms after the off: was on its way
        r.link.push(dev.ringlab.core.Protocol.CHAR_NOTIFY_V1, pkt("a1 ee")) // an error reply is not a sample
        delay(2_000)
        assertEquals(0, r.connection.strayRawPackets)
        assertTrue(told.isEmpty())
        assertTrue(s.acts.isFree(r.connection))
        assertEquals("1e start", r.names.last()) // live heart rate came back as usual
        assertEquals(RingActivity.LIVE_HR, s.acts.current())
        // ... but one that arrives seconds later means the ring did not stop: the off sequence goes out once more
        r.link.push(dev.ringlab.core.Protocol.CHAR_NOTIFY_V1, SensorRing.RAW_PPG)
        delay(1_000)
        assertEquals(1, r.connection.strayRawPackets)
        assertTrue(told.isEmpty()) // not given up yet, and no disconnect
        assertEquals(SensorRig.OFF_NAMES, r.names.filter { it.startsWith("raw ") }.takeLast(3))
        assertEquals(4, r.names.count { it == "raw stop" })
        assertTrue(s.acts.isFree(r.connection))
        assertEquals(RingActivity.LIVE_HR, s.acts.current())
        // still coming after that: the ring is not free, live is stopped
        r.link.push(dev.ringlab.core.Protocol.CHAR_NOTIFY_V1, SensorRing.RAW_PPG)
        delay(1_000)
        assertEquals(2, r.connection.strayRawPackets)
        assertEquals(listOf(r.connection), told)
        assertEquals("1e stop", r.names.last())
        assertTrue("charger" in RingActivities.NOT_FREE_TEXT && "disconnects to end" !in RingActivities.NOT_FREE_TEXT)
        assertEquals(RingActivities.NOT_FREE_TEXT, s.live.state.value.statusLine())
        delay(30_000)
        assertEquals("1e stop", r.names.last())
        assertEquals(RingActivity.IDLE, s.acts.current())
    }

    // ------------------------------------------------ "Switch sensors off"

    @Test
    fun switchSensorsOffStopsEverythingFirstThenSendsEveryStop() = runTest {
        var r = sensorRig()
        var s = sensors()
        s.acts.startLive(r.connection)
        delay(2_500)
        s.acts.startRaw(r.connection, withHr = false)
        delay(3_500)
        s.acts.switchSensorsOff(r.connection)
        // the raw session's own off sequence first, then every stop
        assertEquals(
            listOf("1e start", "1e stop", "raw on") + SensorRig.OFF_NAMES +
                SensorRig.OFF_NAMES + listOf("1e stop", "spo2 stop", "stress stop", "hrv stop") +
                (if (MeasureSession.temperatureAllowed(r.connection.hardware)) listOf("temperature stop") else emptyList()),
            r.names,
        )
        assertFalse(r.ring.sensorOn || r.ring.rawStreaming || r.ring.slotBusy)
        val sent = r.names.size
        delay(30_000)
        assertEquals(RingActivity.IDLE, s.acts.current()) // live heart rate does not come back by itself
        assertEquals(sent, r.names.size)

        // temperature stop only on an R09 (the fake link reports its hardware)
        r = sensorRig()
        s = sensors()
        s.acts.switchSensorsOff(r.connection)
        val temperature = MeasureSession.temperatureAllowed(r.connection.hardware)
        assertEquals(temperature, "temperature stop" in r.names)
        assertEquals(SensorRig.OFF_NAMES, r.names.take(3))
    }

    @Test
    fun switchSensorsOffWorksOnARingThatIsNotFree() = runTest {
        val r = sensorRig()
        r.ring.rawIgnoresOff = true
        val s = sensors()
        s.acts.startRaw(r.connection, withHr = false)
        delay(3_500)
        s.raw.requestStop()
        delay(6_000)
        assertFalse(s.acts.isFree(r.connection))
        r.ring.rawIgnoresOff = false // e.g. it was charging a moment
        s.acts.switchSensorsOff(r.connection)
        assertFalse(r.ring.sensorOn || r.ring.rawStreaming)
    }

    // ------------------------------------------------ hand-overs

    @Test
    fun leavingTheSensorsScreenDuringAHandOverStillStopsWhatWasJustRequested() = runTest {
        val r = sensorRig()
        val s = sensors()
        s.acts.startRaw(r.connection, withHr = false)
        delay(4_500)
        launch { s.acts.startMeasure(r.connection, MeasureKind.SPO2) } // tapped: raw is being switched off first
        delay(100)
        // in this window neither runs, so "is anything running?" is the wrong question to ask on leaving
        assertFalse(s.raw.running || s.measure.running)
        assertEquals(listOf("raw on", "raw stop"), r.names)
        launch { s.acts.stopSensors(r.connection, "Stopped: the Sensors screen was left.") } // RingController.leaveSensors
        delay(30_000)
        assertFalse(s.measure.running)
        assertFalse(r.ring.slotBusy || r.ring.rawStreaming)
        assertEquals(listOf("raw on") + SensorRig.OFF_NAMES, r.names.take(4))
        assertFalse(r.ring.sensorOn)
        // the measurement never got going; if its start was written, its stop followed
        assertTrue(r.names.drop(4) == emptyList<String>() || r.names.drop(4) == listOf("spo2 start", "spo2 stop"), r.names.toString())
        assertEquals(RingActivity.IDLE, s.acts.current())
    }

    @Test
    fun comingBackWhileTheStopPacketsGoOutBringsLiveHeartRateBack() = runTest {
        val r = sensorRig()
        val s = sensors()
        s.acts.startLive(r.connection)
        delay(2_500)
        s.acts.startRaw(r.connection, withHr = true)
        delay(4_500)
        // the app leaves the screen ...
        launch { s.acts.stopAll("Stopped while the app was not on screen.", resumeIfAsked = true) }
        delay(50)
        assertEquals("raw stop", r.names.last()) // the first of the off sequence; 1e 02 is still to come
        // ... and is back at once: RingController.onAppStarted asks for live heart rate
        assertFalse(s.acts.startLive(r.connection))
        delay(2_000)
        assertEquals(listOf("1e start", "1e stop", "1e start", "raw on", "raw stop", "raw stop", "raw off", "1e stop", "1e start"), r.names)
        assertEquals(RingActivity.LIVE_HR, s.acts.current())
        assertFalse(r.ring.rawStreaming)

        // a disconnect (no resumeIfAsked) keeps everything stopped whatever is asked meanwhile
        s.acts.startRaw(r.connection, withHr = false)
        delay(4_500)
        val before = r.names.size
        launch { s.acts.stopAll("Disconnected.") }
        delay(50)
        assertFalse(s.acts.startLive(r.connection))
        delay(30_000)
        assertEquals(listOf("raw stop", "raw stop", "raw off"), r.names.drop(before))
        assertEquals(RingActivity.IDLE, s.acts.current())
        // and so does a stop while the app stays away (nobody asked)
        s.acts.startLive(r.connection)
        delay(2_500)
        s.acts.stopAll("Stopped while the app was not on screen.", resumeIfAsked = true)
        delay(30_000)
        assertEquals("1e stop", r.names.last())
    }
}
