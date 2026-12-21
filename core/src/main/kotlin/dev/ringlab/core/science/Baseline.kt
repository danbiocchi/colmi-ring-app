package dev.ringlab.core.science

import kotlinx.datetime.LocalDate
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Personal baseline (algo [Algo.BASELINE]): rolling median and 1.4826 x MAD over
 * the most recent valid nights, shown from 14 nights, established from 28.
 */
object BaselineCalc {
    const val MIN_NIGHTS = 14
    const val ESTABLISHED_NIGHTS = 28
    const val MAX_NIGHTS = 60
    const val LOOKBACK_DAYS = 90
    const val TE_MIN_PAIRS = 10

    /**
     * history: OK nights (invalid nights are simply absent), excluded ones flagged. The night [asOf] itself is never
     * in its own baseline. [floorSd] is the last-resort spread when the MAD is 0 ([floorFor]).
     */
    fun compute(history: List<NightPoint>, asOf: EpochDay, epochStart: EpochDay?, floorSd: Double): Baseline {
        val inEpoch = history.filter { it.day < asOf && (epochStart == null || it.day >= epochStart) && !it.excluded && !it.value.isNaN() }
        val eligible = inEpoch.filter { it.day >= asOf - LOOKBACK_DAYS }
            .sortedByDescending { it.day }
            .distinctBy { it.day }
            .take(MAX_NIGHTS)
        val n = eligible.size
        if (n < MIN_NIGHTS) return Baseline(BaselineState.NONE, n, null, null, false, null)
        val values = eligible.map { it.value }
        val median = Stats.median(values)!!
        val mad = Stats.mad(values)!!
        var madFloor = false
        val robustSd = if (mad > 0.0) Stats.MAD_TO_SD * mad else {
            madFloor = true
            val longRun = Stats.robustSd(inEpoch.distinctBy { it.day }.map { it.value }) ?: 0.0
            if (longRun > 0.0) longRun else floorSd
        }
        val te = typicalError(eligible) ?: robustSd
        val state = if (n >= ESTABLISHED_NIGHTS) BaselineState.ESTABLISHED else BaselineState.PROVISIONAL
        return Baseline(state, n, median, robustSd, madFloor, te)
    }

    /**
     * SD of differences between nights on consecutive calendar days / sqrt(2); null under [TE_MIN_PAIRS] pairs.
     * A computed 0 (identical neighbours) is treated as unknown, so the caller falls back to the robust SD [D].
     */
    internal fun typicalError(eligible: List<NightPoint>): Double? {
        val byDay = eligible.associate { it.day to it.value }
        val diffs = byDay.keys.sorted().mapNotNull { d -> byDay[d + 1]?.let { it - byDay.getValue(d) } }
        if (diffs.size < TE_MIN_PAIRS) return null
        val te = Stats.sd(diffs)!! / sqrt(2.0)
        return if (te > 0.0) te else null
    }

    /** (value - median) / robustSd; null without a shown baseline. */
    fun z(value: Double, b: Baseline): Double? {
        if (b.state == BaselineState.NONE) return null
        val m = b.median ?: return null
        val sd = b.robustSd ?: return null
        if (sd <= 0.0) return null
        return (value - m) / sd
    }

    /** Smallest meaningful change and last-resort spread per metric. */
    fun floorFor(metric: String): Double = when (metric) {
        Metrics.RHR -> 1.0
        Metrics.LN_RMSSD -> 0.05
        Metrics.TEMP -> 0.1
        Metrics.BREATHING -> 0.3
        in Metrics.SLEEP -> 15.0
        Metrics.STEPS -> 250.0
        Metrics.ENERGY -> 50.0
        else -> 0.0
    }
}

/** Nights kept out of every baseline. */
object Exclusions {
    const val VACCINATION_NIGHTS = 4; const val VACCINATION_NIGHTS_DOSE2 = 6
    const val ILLNESS_MAX_NIGHTS = 7; const val ILLNESS_SETTLED_NIGHTS = 2; const val ILLNESS_NO_BASELINE_NIGHTS = 3

    /** True when an exclusion reason comes from an illness or vaccination tag (own night or carry-over): such nights are ANNOTATED. */
    fun isCarryOver(reason: String?): Boolean =
        reason != null && TagNames.CARRY_OVER.any { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(reason) }

    private fun iso(day: EpochDay): String = LocalDate.fromEpochDays(day.toInt()).toString()

    /**
     * Wake dates kept out of every baseline, with the reason shown to the user ("tagged alcohol", "after illness tag of 2026-12-03").
     * tags: wake date -> tag -> value. rhr: wake date -> nightly median RHR of OK nights.
     * baselineAt(day, excludedSoFar): the RHR baseline as of that day given the exclusions decided so far (the engine supplies it).
     *
     * Illness carry-over: the nights after an illness tag stay excluded until [ILLNESS_SETTLED_NIGHTS] consecutive nights have an
     * RHR within median +/- 1 robust SD of the baseline as of the tagged day; the settled nights themselves are not excluded.
     * At most [ILLNESS_MAX_NIGHTS] nights after the last illness tag. A night without a value is not settled. Without a shown
     * baseline: the [ILLNESS_NO_BASELINE_NIGHTS] following nights.
     */
    fun days(
        tags: Map<EpochDay, Map<String, Double?>>, rhr: Map<EpochDay, Double>,
        baselineAt: (EpochDay, Set<EpochDay>) -> Baseline?,
    ): Map<EpochDay, String> {
        val out = LinkedHashMap<EpochDay, String>()
        // Own nights first: a tagged night is excluded whatever happens around it.
        for (day in tags.keys.sorted()) {
            val excluding = tags.getValue(day).keys.filter { it in TagNames.EXCLUDE_FROM_BASELINE }
            if (excluding.isEmpty()) continue
            val ordered = excluding.sortedWith(compareBy({ it !in TagNames.CARRY_OVER }, { TagNames.ALL.indexOf(it) }))
            out[day] = "tagged " + ordered.joinToString(", ")
        }
        val illnessDays = tags.filter { TagNames.ILLNESS in it.value }.keys.sorted()
        for (day in tags.keys.sorted()) {
            val dayTags = tags.getValue(day)
            if (TagNames.VACCINATION in dayTags) {
                val dose = dayTags[TagNames.VACCINATION]
                val total = if (dose != null && dose >= 2.0) VACCINATION_NIGHTS_DOSE2 else VACCINATION_NIGHTS
                for (k in 1 until total) out.putIfAbsent(day + k, "after vaccination tag of ${iso(day)}")
            }
            if (TagNames.ILLNESS in dayTags) {
                val next = illnessDays.firstOrNull { it > day }
                val reason = "after illness tag of ${iso(day)}"
                val b = baselineAt(day, out.keys.toSet())
                val m = b?.median
                val sd = b?.robustSd
                if (b == null || b.state == BaselineState.NONE || m == null || sd == null) {
                    for (k in 1..ILLNESS_NO_BASELINE_NIGHTS) {
                        if (next != null && day + k >= next) break
                        out.putIfAbsent(day + k, reason)
                    }
                    continue
                }
                var settledRun = 0
                val pending = ArrayList<EpochDay>()
                for (k in 1..ILLNESS_MAX_NIGHTS) {
                    val d = day + k
                    if (next != null && d >= next) break   // the later illness tag takes over
                    val v = rhr[d]
                    val settled = v != null && abs(v - m) <= sd
                    if (settled) {
                        settledRun++
                        if (settledRun >= ILLNESS_SETTLED_NIGHTS) { pending.subList(pending.size - (settledRun - 1), pending.size).clear(); break }
                        pending.add(d)
                    } else {
                        settledRun = 0
                        pending.add(d)
                    }
                }
                for (d in pending) out.putIfAbsent(d, reason)
            }
        }
        return out.toSortedMap()
    }
}
