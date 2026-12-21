package dev.ringlab.app.ui.live

import dev.ringlab.app.data.HomeSummary
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.TrustModel
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.Provenance
import java.util.Locale
import kotlin.math.floor

/** One live heart-rate reading: the phone's clock (ms) when it arrived, and the value. */
data class LiveReading(val tMs: Long, val bpm: Int)

/**
 * The words and numbers of the Live tab and of the raw-signal screen. Pure: plain values in, plain values out;
 * the composables pass in what the live and raw sessions publish.
 */
object LiveModel {
    /** The live number is the ring's own estimate: grade B, never A. */
    val MARK: TrustMarkKind = TrustModel.markOf(Grade.B, Provenance.RING_REPORTED)
    val BADGE: String = TrustModel.badgeText(Grade.B, Provenance.RING_REPORTED)

    /**
     * The validation words the hero shows next to a value (v0.9: the same quiet chip as every card); null when no value is shown.
     * Pure, so a test pins what the screen draws (the test no longer checks only a constant).
     */
    fun heroValidation(value: String): String? = if (value != NO_VALUE) ScienceText.NOT_VALIDATED else null

    const val NO_VALUE = "--"
    const val WINDOW_S = 60

    /** Readings further apart than this many seconds are not joined: the stretch between them stays empty. */
    const val JOIN_S = 5

    /** Slots of the waveform: one per second of the window, plus the "now" edge. */
    const val SLOTS = WINDOW_S + 1

    const val OVERLINE = "Heart rate · live"
    const val WAVE_FROM = "60 s ago"
    const val WAVE_TO = "now"
    const val WAVE_EMPTY = "No reading in the last minute."

    const val NOT_CONNECTED = "Not connected. Connect on the Rings tab."

    /** With the Connect button right under it, the line does not repeat the instruction. */
    const val NOT_CONNECTED_SHORT = "Not connected."
    const val CONNECTING = "Connecting to the ring…"

    /** The link "Raw signal →" stands right under it. */
    const val RAW_OFF = "Raw stream off."
    /** The colour key of the three movement lines. */
    const val AXES_KEY = "Lines: axis 1, 2, 3, dark to light."
    const val RAW_LAST = "from the last raw stream; it is not running now"
    const val RATE_UNKNOWN = "rate not measured yet"
    const val NO_CAPTURE_CHECK = "No raw capture yet."
    const val HRV_LOCKED = "HRV stays locked."

    /**
     * With no capture stored, one line in the need/have form of every other lock, the same on
     * every state (no ring, or a ring with nothing captured). The need is GateFormat's own words.
     */
    val HRV_NO_CAPTURE = "HRV: locked. Needs ${dev.ringlab.app.ui.GateFormat.RAW_NEED}. So far: none."

    /** The controller's line when no raw session is stored (RingController.refreshCaptureCheck). */
    private const val NO_CAPTURE_VERDICT = "Capture check: no raw capture stored yet."

    /** The stream's limit in one line; [RAW_LIMIT_NOTE] stays behind "Why?". */
    const val RAW_LIMIT_SHORT = "1 sample per second, accelerometer only: shows tilt, not the shape of fast moves."

    /** Fixed text of the raw-signal screen: what this stream can and cannot show. */
    const val RAW_LIMIT_NOTE =
        "One sample per second — this is the ring firmware's limit. No gyroscope: this is a 3-axis " +
            "accelerometer. Fast moves like a flick are too short to show their shape; you will see tilt " +
            "and that a move happened."

    /** The big number: a value only while connected and real values are arriving; otherwise "--". */
    /** The words shown in place of the big dash while there is no value. */
    const val NO_READING = "No reading"

    fun heroValue(connected: Boolean, measuring: Boolean, bpm: Int?): String =
        if (connected && measuring && bpm != null) bpm.toString() else NO_VALUE

    /** The status line under the number: the session's own line while connected, else where the connection is. */
    fun statusLine(connected: Boolean, connecting: Boolean, sessionLine: String): String = when {
        connected -> sessionLine
        connecting -> CONNECTING
        else -> NOT_CONNECTED
    }

    /** Adds a reading and drops everything older than the window. Readings stay oldest first. */
    fun add(readings: List<LiveReading>, reading: LiveReading, windowS: Int = WINDOW_S): List<LiveReading> =
        trim(readings + reading, reading.tMs, windowS)

    fun trim(readings: List<LiveReading>, nowMs: Long, windowS: Int = WINDOW_S): List<LiveReading> =
        readings.filter { it.tMs <= nowMs && nowMs - it.tMs <= windowS * 1000L }

    /**
     * The last [windowS] seconds as one value per second, oldest first, "now" at the right. Two neighbouring
     * readings at most [JOIN_S] seconds apart are joined by the straight line a chart draws between two points (the
     * stream does not always send one value each second). A longer silence is NaN, so the line breaks there:
     * nothing is held, repeated or bridged across a gap.
     */
    fun wave(readings: List<LiveReading>, nowMs: Long, windowS: Int = WINDOW_S): List<Float> {
        val out = FloatArray(windowS + 1) { Float.NaN }
        var lastSlot = -1
        for (r in readings.sortedBy { it.tMs }) {
            val age = nowMs - r.tMs
            if (age < 0 || age > windowS * 1000L) continue
            val slot = windowS - (age / 1000L).toInt()
            if (lastSlot in 0 until slot && slot - lastSlot in 2..JOIN_S) {
                val from = out[lastSlot]
                for (i in lastSlot + 1 until slot) out[i] = from + (r.bpm - from) * (i - lastSlot) / (slot - lastSlot).toFloat()
            }
            // the newest reading of a second wins
            out[slot] = r.bpm.toFloat()
            lastSlot = slot
        }
        return out.toList()
    }

    /** True when the waveform would draw nothing at all. */
    fun waveEmpty(wave: List<Float>): Boolean = wave.none { !it.isNaN() }

    /** Lowest and highest reading of the window ("~62–71 bpm": ring numbers), null without a reading. */
    fun waveRange(readings: List<LiveReading>, nowMs: Long, windowS: Int = WINDOW_S): String? {
        val real = trim(readings, nowMs, windowS)
        if (real.isEmpty()) return null
        val lo = real.minOf { it.bpm }
        val hi = real.maxOf { it.bpm }
        return if (lo == hi) "~$lo bpm" else "~$lo–$hi bpm"
    }

    /** A fixed y-range for the heart-rate line: at least 10 bpm tall, so a steady pulse is not drawn as noise. */
    fun waveBounds(wave: List<Float>): Pair<Float, Float>? {
        val real = wave.filter { !it.isNaN() }
        if (real.isEmpty()) return null
        var lo = floor(real.min() / 5f) * 5f
        var hi = floor(real.max() / 5f) * 5f + 5f
        if (hi - lo < 10f) {
            lo -= 5f
            hi += 5f
        }
        return lo to hi
    }

    /** The measured rate of the permitted raw stream, per kind of packet (about one a second on stock firmware). */
    fun rateText(perSecond: Double?): String =
        if (perSecond == null) RATE_UNKNOWN else "about ${String.format(Locale.ROOT, "%.1f", perSecond)} per second"

    /** "still" while |g| is close to 1 (gravity alone), "moving" otherwise; "" without a sample. */
    fun movementWord(magnitudeG: Double?): String = when {
        magnitudeG == null -> ""
        magnitudeG in 0.85..1.15 -> "hand still"
        else -> "hand moving"
    }

    /** Raw values for a waveform: a zero sample (the first packet of a session) is not drawn. */
    fun opticalWave(values: List<Double>): List<Float> = values.map { if (it == 0.0) Float.NaN else it.toFloat() }

    /**
     * The capture-check card: the controller's verdict line as it is. Without one: there is no check yet, and HRV
     * stays locked. The words "HRV stays locked." are never added to a verdict that passed.
     */
    fun captureLines(captureLine: String): List<String> {
        val line = captureLine.trim()
        return if (line.isEmpty() || line.startsWith(NO_CAPTURE_VERDICT)) listOf(HRV_NO_CAPTURE) else listOf(line)
    }

    /** The recent-workouts line (the ring's workout average heart rate is a rough estimate); null without workouts. */
    fun workoutsLine(src: ScreenSources): String? =
        HomeSummary.workoutsLine(src.extra.recentWorkouts(src.deviceId, 3))?.let { dev.ringlab.app.ui.home.HomeTexts.estimateWords(it) }
}
