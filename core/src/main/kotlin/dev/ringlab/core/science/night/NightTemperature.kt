package dev.ringlab.core.science.night

import dev.ringlab.core.Temperature
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.LocalMin
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.Stats
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * What a stored temperature reading is: REMAPPED = the vendor's remapped value (old
 * firmware: the skin value is its inverse, [Temperature.skinEstimate]); RAW = firmware 1.0, the skin value itself;
 * UNKNOWN = taken while the firmware changed, either. The two quantities are never mixed in one night or baseline.
 */
enum class TempKind { REMAPPED, RAW, UNKNOWN }

/** One stored temperature slot. [usable] = the slot's provenance is usable (not the 36.0/36.1 fallback or the clamp). */
data class TempSlot(val t: LocalMin, val reported: Double, val usable: Boolean, val kind: TempKind = TempKind.REMAPPED)

data class NightlyTemp(val status: MetricStatus, val trimmedMean: Double?, val upperQuartileMean: Double?, val n: Int,
    val inWindowSlots: Int, val fallbackShare: Double, val iqr: Double?, val reason: String?, val fitHint: Boolean,
    val oneBucket: Boolean,
    /** Firmware 1.0: made from RAW skin readings (another quantity than the inverse remap; its own baseline). */
    val raw: Boolean = false) {
    /** Always `ring_reported_unverified`. */
    val provenance: Provenance get() = NightProvenance.PROVENANCE
    /** Grade C and no messages until the `temperature_validated` gate passes on its result; then B (the engine decides). */
    fun grade(temperatureValidated: Boolean): Grade = if (temperatureValidated) Grade.B else Grade.C
}

/**
 * Nightly finger temperature, R09 only (algo `nt1`). The engine runs this only when
 * `Protocol.ringModelFromHardware(hardware) == "R09"`; for any other ring nothing is written or shown.
 */
object NightTemperatureCalc {
    const val BAND_FLOOR_C = 0.4
    const val TRIM_START_MIN = 60
    const val TRIM_END_MIN = 30
    const val MIN_SLOTS = 8
    const val MAX_FALLBACK_SHARE = 0.25
    const val MAX_JUMP_C = 1.0
    const val SKIN_FLOOR_C = 25.0
    const val TRIM_SHARE = 0.2

    const val REASON_NO_WINDOW = "no sleep window"
    const val REASON_NO_SLOTS = "no temperature readings in the sleep window"
    const val REASON_FIT = "many temperature readings failed: check the ring's fit"
    /** Firmware 1.0: readings of two firmware rules (or of an unknown one) in the sleep window. */
    const val REASON_FW_CHANGED = "the ring's firmware changed during this night: its temperature readings are not comparable"

    fun compute(window: SleepWindow?, slots: List<TempSlot>): NightlyTemp {
        if (window == null) return empty(MetricStatus.NO_DATA, 0, 0.0, REASON_NO_WINDOW)
        val inWindow = slots
            .filter { it.t >= window.onset + TRIM_START_MIN && it.t <= window.wake - TRIM_END_MIN }
            .sortedBy { it.t }
        if (inWindow.isEmpty()) return empty(MetricStatus.NO_DATA, 0, 0.0, REASON_NO_SLOTS)
        val kinds = inWindow.map { it.kind }.toSet()
        if (TempKind.UNKNOWN in kinds || kinds.size > 1) {
            return NightlyTemp(MetricStatus.INSUFFICIENT, null, null, 0, inWindow.size, 0.0, null, REASON_FW_CHANGED, false, false)
        }
        val raw = kinds.single() == TempKind.RAW

        // Validity filter, in order.
        val fallback = inWindow.count { !it.usable }
        val fallbackShare = fallback.toDouble() / inWindow.size
        val plausible = inWindow.filter { it.usable }
            .mapNotNull { s -> skinOf(s.reported, raw)?.takeIf { it >= SKIN_FLOOR_C }?.let { s to it } }
        val valid = plausible.filterIndexed { i, (_, est) ->
            val neighbours = listOfNotNull(plausible.getOrNull(i - 1)?.second, plausible.getOrNull(i + 1)?.second)
            neighbours.isEmpty() || neighbours.any { abs(it - est) <= MAX_JUMP_C }
        }
        val n = valid.size
        val fitHint = fallbackShare > MAX_FALLBACK_SHARE
        val ok = n >= MIN_SLOTS && !fitHint
        // One 0.8 C reported step: a property of the vendor remap only (1.0 reports raw tenths).
        val oneBucket = !raw && n > 0 && valid.map { (s, _) -> (s.reported * 10).roundToLong() }.distinct().size == 1
        if (!ok) {
            val reason = if (fitHint) REASON_FIT else "only $n valid temperature readings in the sleep window (need $MIN_SLOTS)"
            return NightlyTemp(MetricStatus.INSUFFICIENT, null, null, n, inWindow.size, fallbackShare, null, reason, fitHint, oneBucket, raw)
        }
        val est = valid.map { it.second }
        val p25 = Stats.percentile(est, 0.25)!!
        val p75 = Stats.percentile(est, 0.75)!!
        val uq = Stats.mean(est.filter { it >= p75 })
        return NightlyTemp(MetricStatus.OK, Stats.trimmedMean(est, TRIM_SHARE), uq, n, inWindow.size, fallbackShare,
            p75 - p25, null, false, oneBucket, raw)
    }

    /** The skin value of a reading: itself on firmware 1.0 (raw), else the inverse of the vendor remap. */
    private fun skinOf(reported: Double, raw: Boolean): Double? = if (raw) reported else Temperature.skinEstimate(reported)

    private fun empty(status: MetricStatus, slots: Int, share: Double, reason: String) =
        NightlyTemp(status, null, null, 0, slots, share, null, reason, false, false)

    /**
     * Half-width of the band shown with a deviation. [validatedHalfWidth] = limits half-width of a passed logger
     * comparison, else null. Before a pass: max(0.4, TE); after: max(validatedHalfWidth, TE).
     */
    fun displayBand(te: Double?, validatedHalfWidth: Double?): Double {
        val t = te?.takeIf { !it.isNaN() } ?: 0.0
        return if (validatedHalfWidth != null) maxOf(validatedHalfWidth, t) else maxOf(BAND_FLOOR_C, t)
    }
}

object TempRemap {
    /** Delegates to the existing [dev.ringlab.core.Temperature.skinEstimate] (Quality.kt). */
    fun skinEstimate(reported: Double): Double? = Temperature.skinEstimate(reported)

    /** 0.4 below a reported 37.0 (one reported step is about 0.8 C of skin change), 0.05 at or above. */
    fun bucketHalfWidth(reported: Double): Double = if ((reported * 10).roundToLong() < 370L) 0.4 else 0.05
}
