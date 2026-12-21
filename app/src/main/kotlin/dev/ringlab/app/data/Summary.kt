package dev.ringlab.app.data

import dev.ringlab.core.sleepProblem
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/*
 * Daily summary: a port of Store.daily_summary() in store.py and
 * format_summary() / format_coverage() in cli.py. No Android classes.
 */

private val HR_METRICS = listOf("hr", "heart_rate")

/** Live readings (one a second while the app shows them). Not part of the daily heart-rate figures. */
private val HR_LIVE_METRICS = listOf("hr_live")
private val STEPS_METRICS = listOf("steps")
private val CALORIES_METRICS = listOf("calories")
private val DISTANCE_METRICS = listOf("distance_m", "distance")
private val SPO2_MIN_METRICS = listOf("spo2_min", "spo2")
private val SPO2_MAX_METRICS = listOf("spo2_max", "spo2")
private val HRV_METRICS = listOf("hrv")
private val STRESS_METRICS = listOf("stress")
private val TEMP_METRICS = listOf("skin_temp_c", "temperature", "skin_temp", "temp")

/** Resting HR = lowest mean over any 30-minute window holding at least 3 HR samples. */
private val RESTING_WINDOW: Duration = Duration.ofMinutes(30)
private const val RESTING_MIN_SAMPLES = 3
private const val AWAKE_STAGE = "awake"
private const val GAP_STAGE = "gap"
private const val NAP_KIND = "nap"

/** The quality that marks a value the firmware may have invented. */
const val MAY_BE_ESTIMATED = "may_be_estimated"

data class SleepSummary(
    val start: LocalDateTime,
    val end: LocalDateTime,
    val minutesTotal: Int,
    val minutesAsleep: Int,
    val minutesByStage: Map<String, Int>,
    val sessions: Int,
)

/** One local calendar day of one ring. Null wherever there is no data. */
data class DailySummary(
    val date: LocalDate,
    val hrMin: Double?,
    val hrMax: Double?,
    val hrAvg: Double?,
    val hrCount: Int,
    val restingHr: Double?,
    val steps: Double?,
    val calories: Double?,
    val distanceM: Double?,
    val spo2Min: Double?,
    val spo2Max: Double?,
    val hrvAvg: Double?,
    val stressAvg: Double?,
    val skinTempMin: Double?,
    val skinTempMax: Double?,
    val sleep: SleepSummary?,
    /** Live readings ("hr_live"): kept apart from the 5-minute history above, as in the Python tool. */
    val liveCount: Int = 0,
    val liveMin: Double? = null,
    val liveMax: Double? = null,
    val liveAvg: Double? = null,
    /** Naps (kind "nap") that ended on this date: kept out of [sleep], shown as their own total. */
    val napCount: Int = 0,
    val napMinutes: Int = 0,
    /** metric -> how many of the day's values of it are flagged may_be_estimated. They are counted above, but marked. */
    val mayBeEstimated: Map<String, Int> = emptyMap(),
) {
    /** How many of the HR readings counted in [hrCount] may be firmware estimates. */
    val hrMayBeEstimated: Int get() = HR_METRICS.sumOf { mayBeEstimated[it] ?: 0 }

    /** True if the day holds at least one value of any kind. */
    val hasData: Boolean
        get() = hrCount > 0 || liveCount > 0 || sleep != null ||
            napCount > 0 ||
            listOf(steps, calories, distanceM, spo2Min, spo2Max, hrvAvg, stressAvg, skinTempMin, skinTempMax).any { it != null }
}

object Summaries {
    /** The UTC window that holds every sample of [day] whatever the offset (offsets are within +-14 h). */
    fun window(day: LocalDate): Pair<String, String> {
        val midnight = day.atStartOfDay()
        return UtcTime.format(midnight.minusDays(1)) to UtcTime.format(midnight.plusDays(2))
    }

    /** [now] (local): see [daily] below. */
    fun daily(reader: RingStoreReader, deviceId: Long, day: LocalDate, now: LocalDateTime? = null): DailySummary {
        val (lo, hi) = window(day)
        return daily(day, reader.samplesBetween(deviceId, lo, hi), reader.sleepEndingBetween(deviceId, lo, hi), now)
    }

    /**
     * The last [days] days up to [today], NEWEST FIRST, without the days that
     * hold no value at all (a ring that was not worn, or not synced, that day).
     */
    fun recentDays(reader: RingStoreReader, deviceId: Long, today: LocalDate, days: Int, now: LocalDateTime? = null): List<DailySummary> =
        (0 until days).map { daily(reader, deviceId, today.minusDays(it.toLong()), now) }.filter { it.hasData }

    /**
     * steps / calories / distance are sums of the day's buckets. Sleep is the
     * sleep that ENDED on this date (last night's sleep belongs to the morning);
     * minutesTotal counts every stage including awake. A stored session that
     * fails the SLEEP SANITY RULE (core History.kt) is not shown as sleep;
     * [now] (local) is only used for that rule's "ends in the future" check.
     */
    fun daily(day: LocalDate, samples: List<StoredSample>, sleeps: List<StoredSleep>, now: LocalDateTime? = null): DailySummary {
        val byMetric = mutableMapOf<String, MutableList<Pair<LocalDateTime, Double>>>()
        val flagged = sortedMapOf<String, Int>()
        for (s in samples.sortedBy { it.startUtc }) {
            val local = UtcTime.toLocal(s.startUtc, s.localOffsetMin)
            if (local.toLocalDate() != day) continue
            byMetric.getOrPut(s.metric) { mutableListOf() }.add(local to s.value)
            if (s.quality == MAY_BE_ESTIMATED) flagged[s.metric] = (flagged[s.metric] ?: 0) + 1
        }
        val naps = napsOn(day, sleeps, now)

        fun values(names: List<String>): List<Double> = names.flatMap { n -> byMetric[n].orEmpty().map { it.second } }
        fun agg(names: List<String>, fn: (List<Double>) -> Double): Double? = values(names).takeIf { it.isNotEmpty() }?.let(fn)
        val mean: (List<Double>) -> Double = { it.sum() / it.size }

        val hr = HR_METRICS.flatMap { byMetric[it].orEmpty() }.sortedWith(compareBy({ it.first }, { it.second }))
        return DailySummary(
            date = day,
            hrMin = agg(HR_METRICS) { it.min() },
            hrMax = agg(HR_METRICS) { it.max() },
            hrAvg = agg(HR_METRICS, mean),
            hrCount = hr.size,
            restingHr = restingHr(hr),
            steps = agg(STEPS_METRICS) { it.sum() },
            calories = agg(CALORIES_METRICS) { it.sum() },
            distanceM = agg(DISTANCE_METRICS) { it.sum() },
            spo2Min = agg(SPO2_MIN_METRICS) { it.min() },
            spo2Max = agg(SPO2_MAX_METRICS) { it.max() },
            hrvAvg = agg(HRV_METRICS, mean),
            stressAvg = agg(STRESS_METRICS, mean),
            skinTempMin = agg(TEMP_METRICS) { it.min() },
            skinTempMax = agg(TEMP_METRICS) { it.max() },
            sleep = sleepOn(day, sleeps, now),
            liveCount = values(HR_LIVE_METRICS).size,
            liveMin = agg(HR_LIVE_METRICS) { it.min() },
            liveMax = agg(HR_LIVE_METRICS) { it.max() },
            liveAvg = agg(HR_LIVE_METRICS, mean),
            napCount = naps.size,
            napMinutes = naps.sum(),
            mayBeEstimated = flagged,
        )
    }

    /**
     * Minutes of each nap that ended on [day]. The ring merges a day's naps into one record
     * with "gap" stages between them (firmware doc 03 sections 4.4, 6.2): each run of stages
     * between gaps is one nap, counted without gap and awake minutes. A record without stages
     * counts its UTC span (so a clock change counts right).
     */
    private fun napsOn(day: LocalDate, sleeps: List<StoredSleep>, now: LocalDateTime?): List<Int> = sleeps
        .filter { it.kind == NAP_KIND && UtcTime.toLocal(it.endUtc, it.endOffsetMin).toLocalDate() == day }
        .filter { now == null || !UtcTime.toLocal(it.endUtc, it.endOffsetMin).isAfter(now) }
        .flatMap { nap ->
            if (nap.stages.isEmpty()) {
                listOf(Duration.between(UtcTime.parse(nap.startUtc), UtcTime.parse(nap.endUtc)).toMinutes().toInt())
            } else {
                val segments = mutableListOf(0)
                for (st in nap.stages) {
                    when (st.stage) {
                        GAP_STAGE -> if (segments.last() != 0) segments.add(0)
                        AWAKE_STAGE -> Unit
                        else -> segments[segments.size - 1] = segments.last() + st.minutes
                    }
                }
                segments
            }
        }
        .filter { it > 0 }

    /** Why a stored session is not sleep (SLEEP SANITY RULE in core History.kt), or null. */
    fun storedSleepProblem(s: StoredSleep, now: LocalDateTime?): String? {
        val end = UtcTime.toLocal(s.endUtc, s.endOffsetMin)
        // The span is taken in UTC: a night across a clock change is as long as it really was.
        val span = Duration.between(UtcTime.parse(s.startUtc), UtcTime.parse(s.endUtc)).toMinutes()
        return sleepProblem(span, s.stages.sumOf { it.minutes.toLong() }, now != null && end.isAfter(now))
    }

    private fun sleepOn(day: LocalDate, sleeps: List<StoredSleep>, now: LocalDateTime?): SleepSummary? {
        val starts = mutableListOf<LocalDateTime>()
        val ends = mutableListOf<LocalDateTime>()
        val byStage = mutableMapOf<String, Int>()
        for (s in sleeps) {
            if (s.kind == NAP_KIND) continue // naps are their own total, not "last night"
            // The start and the end each have their own offset: a night can span a clock change.
            val endLocal = UtcTime.toLocal(s.endUtc, s.endOffsetMin)
            if (endLocal.toLocalDate() != day) continue
            if (storedSleepProblem(s, now) != null) continue // garbage from an unworn ring, stored by an older version
            starts.add(UtcTime.toLocal(s.startUtc, s.localOffsetMin))
            ends.add(endLocal)
            for (st in s.stages) byStage[st.stage] = (byStage[st.stage] ?: 0) + st.minutes
        }
        if (starts.isEmpty()) return null
        val total = byStage.values.sum()
        val notAsleep = (byStage[AWAKE_STAGE] ?: 0) + (byStage[GAP_STAGE] ?: 0)
        return SleepSummary(starts.min(), ends.max(), total, total - notAsleep, byStage, starts.size)
    }

    /** Lowest mean over a 30-minute window (both ends included) of time-sorted (start, bpm) pairs. */
    private fun restingHr(hr: List<Pair<LocalDateTime, Double>>): Double? {
        var best: Double? = null
        for (i in hr.indices) {
            val t0 = hr[i].first
            val window = mutableListOf<Double>()
            for (j in i until hr.size) {
                if (Duration.between(t0, hr[j].first) > RESTING_WINDOW) break
                window.add(hr[j].second)
            }
            if (window.size >= RESTING_MIN_SAMPLES) {
                val m = window.sum() / window.size
                if (best == null || m < best) best = m
            }
        }
        return best
    }

    /** Python's f"{value:.{digits}f}": round half to even on the exact binary value; "-" for none. */
    fun num(value: Double?, digits: Int = 0): String =
        if (value == null) "-" else BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).toPlainString()

    private fun hm(t: LocalDateTime): String = "%02d:%02d".format(Locale.ROOT, t.hour, t.minute)

    /** A few lines for one day: the same text the Python tool's `summary` prints. */
    fun format(s: DailySummary): String {
        val lines = mutableListOf(s.date.toString())
        lines.add(
            if (s.hrCount > 0) {
                "  Heart rate: ${num(s.hrMin)}-${num(s.hrMax)} bpm, avg ${num(s.hrAvg)}, " +
                    "resting ${num(s.restingHr)} (${s.hrCount} readings" +
                    (if (s.hrMayBeEstimated > 0) ", ${s.hrMayBeEstimated} may be estimated" else "") + ")"
            } else "  Heart rate: no data"
        )
        lines.add(
            if (s.steps == null && s.calories == null && s.distanceM == null) "  Activity:   no data"
            else {
                val km = if (s.distanceM == null) "-" else num(s.distanceM / 1000, 2)
                "  Activity:   ${num(s.steps)} steps, $km km, ${num(s.calories)} kcal"
            }
        )
        lines.add(if (s.spo2Min == null) "  SpO2:       no data" else "  SpO2:       ${num(s.spo2Min)}-${num(s.spo2Max)} %")
        lines.add(if (s.hrvAvg == null) "  HRV:        no data" else "  HRV:        avg ${num(s.hrvAvg)} ms")
        lines.add(if (s.stressAvg == null) "  Stress:     no data" else "  Stress:     avg ${num(s.stressAvg)}")
        lines.add(
            if (s.skinTempMin == null) "  Skin temp:  no data"
            else "  Skin temp:  ${num(s.skinTempMin, 1)}-${num(s.skinTempMax, 1)} C"
        )
        val sleep = s.sleep
        if (s.liveCount > 0) {
            lines.add("  Live HR:    ${num(s.liveMin)}-${num(s.liveMax)} bpm, avg ${num(s.liveAvg)} (${s.liveCount} readings)")
        }
        if (sleep == null) {
            lines.add("  Sleep:      no data")
        } else {
            val asleep = sleep.minutesAsleep
            val stages = sleep.minutesByStage.toSortedMap().entries.joinToString(", ") { "${it.key} ${it.value}" }
            lines.add(
                "  Sleep:      ${hm(sleep.start)} -> ${hm(sleep.end)}, " +
                    "asleep ${asleep / 60} h ${"%02d".format(Locale.ROOT, asleep % 60)} min" +
                    if (stages.isNotEmpty()) " (minutes: $stages)" else ""
            )
        }
        if (s.napCount > 0) {
            lines.add("  Naps:       ${s.napCount}, ${s.napMinutes / 60} h ${"%02d".format(Locale.ROOT, s.napMinutes % 60)} min")
        }
        return lines.joinToString("\n")
    }

    fun formatCoverage(coverage: List<Coverage>): String {
        if (coverage.isEmpty()) return "Stored data: none"
        val lines = mutableListOf("Stored data (times in UTC):")
        for (c in coverage) lines.add("  %-12s %6d rows  %s .. %s".format(Locale.ROOT, c.name, c.count, c.first, c.last))
        return lines.joinToString("\n")
    }
}
