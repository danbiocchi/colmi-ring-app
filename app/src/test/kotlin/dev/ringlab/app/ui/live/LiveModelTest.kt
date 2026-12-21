package dev.ringlab.app.ui.live

import dev.ringlab.app.MemoryExtraStore
import dev.ringlab.app.ui.FakeScience
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.TrustMarkKind
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The live model: the live number is a ring estimate (B, never A), "--" without a value, the
 * 60-second line never bridges a silence, and the capture check is worded by the controller. Texts pass the claims lint.
 */
class LiveModelTest {
    private fun r(sAgo: Int, bpm: Int, now: Long = NOW) = LiveReading(now - sAgo * 1000L, bpm)

    @Test
    fun theLiveNumberIsARingEstimateNeverGradeA() {
        assertEquals("ring estimate", said(LiveModel.BADGE))
        assertEquals(TrustMarkKind.HALF, LiveModel.MARK)
        assertFalse(LiveModel.BADGE.startsWith("A"))
        assertFalse("raw signal" in LiveModel.BADGE)
    }

    @Test
    fun theFixedTextsPassTheLint() {
        listOf(
            LiveModel.OVERLINE, LiveModel.WAVE_FROM, LiveModel.WAVE_TO, LiveModel.WAVE_EMPTY, LiveModel.NOT_CONNECTED,
            LiveModel.CONNECTING, LiveModel.RAW_OFF, LiveModel.RAW_LAST, LiveModel.RATE_UNKNOWN, LiveModel.NO_CAPTURE_CHECK,
            LiveModel.HRV_LOCKED, LiveModel.RAW_LIMIT_NOTE,
        ).forEach { said(it) }
        assertEquals("--", LiveModel.NO_VALUE)
        assertEquals(61, LiveModel.SLOTS)
    }

    @Test
    fun aValueOnlyWhileConnectedAndMeasuring() {
        assertEquals("68", LiveModel.heroValue(connected = true, measuring = true, bpm = 68))
        assertEquals("--", LiveModel.heroValue(connected = false, measuring = true, bpm = 68))
        assertEquals("--", LiveModel.heroValue(connected = true, measuring = false, bpm = 68))
        assertEquals("--", LiveModel.heroValue(connected = true, measuring = true, bpm = null))
    }

    @Test
    fun theStatusLineIsTheSessionsOwnWhileConnected() {
        assertEquals("Live · real-time stream · last reading 1 s ago", LiveModel.statusLine(true, false, "Live · real-time stream · last reading 1 s ago"))
        assertEquals(LiveModel.CONNECTING, LiveModel.statusLine(false, true, "Live heart rate is off."))
        assertEquals(LiveModel.NOT_CONNECTED, LiveModel.statusLine(false, false, "Live heart rate is off."))
    }

    @Test
    fun readingsOlderThanTheWindowAreDropped() {
        var list = emptyList<LiveReading>()
        list = LiveModel.add(list, r(70, 60))
        list = LiveModel.add(list, r(30, 62))
        list = LiveModel.add(list, r(0, 64))
        assertEquals(listOf(62, 64), list.map { it.bpm })
        assertEquals(listOf(64), LiveModel.trim(list, NOW + 40_000).map { it.bpm })
        assertEquals(emptyList(), LiveModel.trim(list, NOW + 61_000))
        // exactly 60 s old is still inside the window
        assertEquals(1, LiveModel.trim(listOf(r(60, 70)), NOW).size)
    }

    @Test
    fun theWaveHasOneSlotPerSecondWithNowAtTheRight() {
        val wave = LiveModel.wave(listOf(r(60, 61), r(1, 70), r(0, 71)), NOW)
        assertEquals(LiveModel.SLOTS, wave.size)
        assertEquals(61f, wave.first())
        assertEquals(70f, wave[59])
        assertEquals(71f, wave.last())
        assertEquals(58, wave.count { it.isNaN() }, "every second without a reading stays empty")
        // the newest reading of a second wins
        assertEquals(75f, LiveModel.wave(listOf(LiveReading(NOW - 900, 74), LiveReading(NOW - 100, 75)), NOW).last())
        // readings outside the window or after "now" are not drawn
        assertTrue(LiveModel.waveEmpty(LiveModel.wave(listOf(r(61, 60), LiveReading(NOW + 5_000, 60)), NOW)))
    }

    @Test
    fun neighbouringReadingsAreJoinedButASilenceIsNeverBridged() {
        // 2 s apart (the stream's own cadence): the straight line between the two points
        val near = LiveModel.wave(listOf(r(4, 60), r(2, 64), r(0, 66)), NOW)
        assertEquals(listOf(60f, 62f, 64f, 65f, 66f), near.takeLast(5))
        // exactly JOIN_S apart is still joined
        val edge = LiveModel.wave(listOf(r(LiveModel.JOIN_S, 60), r(0, 70)), NOW)
        assertEquals(0, edge.takeLast(LiveModel.JOIN_S + 1).count { it.isNaN() })
        // one second more: a gap, nothing in between
        val gap = LiveModel.wave(listOf(r(LiveModel.JOIN_S + 1, 60), r(0, 70)), NOW)
        assertEquals(LiveModel.JOIN_S, gap.takeLast(LiveModel.JOIN_S + 2).count { it.isNaN() })
        assertEquals(60f, gap[LiveModel.WINDOW_S - LiveModel.JOIN_S - 1])
        assertEquals(70f, gap.last())
        // unsorted input gives the same line
        assertEquals(near, LiveModel.wave(listOf(r(0, 66), r(4, 60), r(2, 64)), NOW))
        // joined values never leave the range of the two readings
        assertTrue(near.filter { !it.isNaN() }.all { it in 60f..66f })
    }

    @Test
    fun emptyWaveRangeAndBounds() {
        val empty = LiveModel.wave(emptyList(), NOW)
        assertTrue(LiveModel.waveEmpty(empty))
        assertNull(LiveModel.waveRange(emptyList(), NOW))
        assertNull(LiveModel.waveBounds(empty))

        val list = listOf(r(3, 62), r(2, 71), r(1, 66))
        assertFalse(LiveModel.waveEmpty(LiveModel.wave(list, NOW)))
        assertEquals("~62–71 bpm", said(LiveModel.waveRange(list, NOW)!!))
        assertEquals("~66 bpm", LiveModel.waveRange(listOf(r(1, 66)), NOW))
        // a reading that left the window no longer counts
        assertEquals("~66 bpm", LiveModel.waveRange(listOf(r(90, 120), r(1, 66)), NOW))
        assertEquals(60f to 75f, LiveModel.waveBounds(LiveModel.wave(list, NOW)))
        // a steady pulse gets at least 10 bpm of height, so it is a flat line and not noise
        val flat = LiveModel.waveBounds(LiveModel.wave(listOf(r(1, 66), r(0, 67)), NOW))!!
        assertTrue(flat.second - flat.first >= 10f, "$flat")
        assertTrue(flat.first <= 66f && flat.second >= 67f)
    }

    @Test
    fun theRateIsTheMeasuredOneNeverTwentyFive() {
        assertEquals("about 1.0 per second", said(LiveModel.rateText(0.95)))
        assertEquals("about 0.9 per second", LiveModel.rateText(0.94))
        assertEquals("rate not measured yet", LiveModel.rateText(null))
    }

    @Test
    fun movementWord() {
        assertEquals("", LiveModel.movementWord(null))
        assertEquals("hand still", LiveModel.movementWord(1.0))
        assertEquals("hand still", LiveModel.movementWord(0.85))
        assertEquals("hand still", LiveModel.movementWord(1.15))
        assertEquals("hand moving", LiveModel.movementWord(1.4))
        assertEquals("hand moving", LiveModel.movementWord(0.3))
    }

    @Test
    fun zeroSamplesOfTheOpticalChannelAreNotDrawn() {
        val wave = LiveModel.opticalWave(listOf(0.0, 1200.0, 1210.0))
        assertTrue(wave[0].isNaN())
        assertEquals(listOf(1200f, 1210f), wave.drop(1))
        assertTrue(LiveModel.waveEmpty(LiveModel.opticalWave(listOf(0.0, 0.0))))
    }

    @Test
    fun theCaptureCheckIsWordedByTheControllerAndHrvStaysLocked() {
        assertEquals(
            // the lock in the need/have form, the same with or without a ring.
            listOf("HRV: locked. Needs 3 clean fast captures. So far: none."),
            LiveModel.captureLines("").map { said(it) },
        )
        assertEquals(LiveModel.captureLines(""), LiveModel.captureLines("  "))
        val failed = "Capture check: failed, about 1 sample per second. HRV stays locked."
        assertEquals(listOf(failed), LiveModel.captureLines(failed))
        // a verdict that passed is shown as it is: the model never adds "stays locked" to it, and never a run counter
        val passed = "Capture check: passed."
        assertEquals(listOf(passed), LiveModel.captureLines(passed))
        assertFalse(LiveModel.captureLines("").any { "runs" in it || "unlock" in it })
    }

    @Test
    fun noWorkoutsNoLine() {
        val store = MemoryExtraStore()
        val src = ScreenSources(FakeScience(nightOf = { error("not read") }), store, store, 1L, LocalDateTime.of(2026, 12, 11, 10, 0), ZoneId.of("UTC"), null, emptyList(), emptyList())
        assertNull(LiveModel.workoutsLine(src))
    }

    private companion object {
        const val NOW = 1_000_000L
    }
}
