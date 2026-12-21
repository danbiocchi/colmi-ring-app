package dev.ringlab.core.science

data class RhrNight(val day: EpochDay, val rhr: Double, val eligible: Boolean, val excluded: Boolean,
    val annotation: String?)   // eligible = NightlyHr.flagEligible; excluded and annotation from Exclusions
data class NightFlagResult(val flag: NightFlag, val delta: Double?, val baselineNights: Int, val elevatedRun: Boolean, val annotation: String?,
    /** When [elevatedRun]: how many of the last 5 nights (tonight included) were above median + 2 robust SD. */
    val elevatedNights: Int? = null)

/**
 * NightSignal-style unusual-night rule on the nightly median RHR (algo [Algo.NIGHT_FLAG]).
 * Colours appear on a calendar only; no notification. A grade C night never gets a colour.
 */
object UnusualNightCalc {
    const val MIN_BASELINE_NIGHTS = 30
    const val YELLOW_DELTA = 3.0
    const val RED_DELTA = 4.0
    const val ELEVATED_SD = 2.0
    const val ELEVATED_LOOKBACK = 4
    const val ELEVATED_MIN_PREVIOUS = 2
    const val CORROBORATE_Z = 1.5

    private fun annotated(n: RhrNight): Boolean = Exclusions.isCarryOver(n.annotation)

    /** Median of eligible, non-excluded, non-annotated nights before [day] in the epoch, with their count. */
    private fun reference(history: Collection<RhrNight>, day: EpochDay, epochStart: EpochDay?): Pair<Double?, Int> {
        val vals = history.filter {
            it.day < day && (epochStart == null || it.day >= epochStart) && it.eligible && !it.excluded && !annotated(it) && !it.rhr.isNaN()
        }.map { it.rhr }
        return (if (vals.size >= MIN_BASELINE_NIGHTS) Stats.median(vals) else null) to vals.size
    }

    fun classify(history: List<RhrNight>, day: EpochDay, epochStart: EpochDay?): NightFlagResult {
        val byDay = history.associateBy { it.day }
        val tonight = byDay[day]
        val (m, count) = reference(history, day, epochStart)
        val annotation = tonight?.annotation
        if (m == null) return NightFlagResult(NightFlag.LEARNING, null, count, false, annotation)
        if (tonight == null || !tonight.eligible || tonight.rhr.isNaN()) {
            return NightFlagResult(NightFlag.NO_DATA, null, count, false, annotation)
        }
        val delta = tonight.rhr - m
        val highNights = elevatedCount(history, byDay, day, epochStart)
        val elevated = highNights != null && highNights >= ELEVATED_MIN_PREVIOUS + 1
        val elevatedNights = if (elevated) highNights else null
        if (annotated(tonight)) return NightFlagResult(NightFlag.ANNOTATED, delta, count, elevated, annotation, elevatedNights)
        val flag = when {
            delta < YELLOW_DELTA -> NightFlag.GREEN
            delta < RED_DELTA -> NightFlag.YELLOW
            previousAlsoHigh(history, byDay, day, epochStart) -> NightFlag.RED
            else -> NightFlag.YELLOW
        }
        return NightFlagResult(flag, delta, count, elevated, annotation, elevatedNights)
    }

    /** The previous calendar night was eligible, not annotated, and had its own delta >= 4 against its own reference. */
    private fun previousAlsoHigh(history: List<RhrNight>, byDay: Map<EpochDay, RhrNight>, day: EpochDay, epochStart: EpochDay?): Boolean {
        val prev = byDay[day - 1] ?: return false
        if (epochStart != null && prev.day < epochStart) return false
        if (!prev.eligible || annotated(prev) || prev.rhr.isNaN()) return false
        val pm = reference(history, prev.day, epochStart).first ?: return false
        return prev.rhr - pm >= RED_DELTA
    }

    /**
     * Nights of the last 5 (tonight and the 4 previous calendar nights) above baseline median + 2 robust SD (the
     * baseline as of tonight), or null when tonight is not above it or there is no baseline. A run is tonight plus at
     * least 2 of the 4 previous nights.
     */
    private fun elevatedCount(history: List<RhrNight>, byDay: Map<EpochDay, RhrNight>, day: EpochDay, epochStart: EpochDay?): Int? {
        val points = history.map { NightPoint(it.day, it.rhr, it.excluded || annotated(it)) }
        val b = BaselineCalc.compute(points, day, epochStart, BaselineCalc.floorFor(Metrics.RHR))
        val med = b.median ?: return null
        val sd = b.robustSd ?: return null
        val limit = med + ELEVATED_SD * sd
        fun high(d: EpochDay): Boolean = byDay[d]?.let { !it.rhr.isNaN() && it.rhr > limit && (epochStart == null || d >= epochStart) } == true
        if (!high(day)) return null
        return 1 + (1..ELEVATED_LOOKBACK).count { high(day - it) }
    }

    /** Names of signals moving the same way (listed as components; they never change the colour). */
    fun corroborating(zLnRmssd: Double?, zTemp: Double?, zBreathing: Double?): List<String> = buildList {
        if (zLnRmssd != null && zLnRmssd <= -CORROBORATE_Z) add(Metrics.LN_RMSSD)
        if (zTemp != null && zTemp >= CORROBORATE_Z) add(Metrics.TEMP)
        if (zBreathing != null && zBreathing >= CORROBORATE_Z) add(Metrics.BREATHING)
    }
}
