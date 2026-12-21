package dev.ringlab.app.ui

import dev.ringlab.app.science.ReferenceCsv
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.TagNames
import java.time.LocalDate
import java.util.Locale

/**
 * Pure checks behind the Health tab's input forms. No Android classes, no store, no clock:
 * the controller and the screen pass the time in. Every sentence here goes through the claims lint in tests.
 */

/** One step total the ring pushed (`73 12`, read-only): steps, receive time on the monotonic clock, the local date then. */
data class StepReading(val steps: Int, val atMs: Long, val day: LocalDate)

/**
 * The result of a Start or Stop press: [steps] only when the reading is fresh, its age in seconds, the local date of the
 * press and the line the form shows.
 */
data class StepTap(val steps: Int?, val ageS: Long?, val day: LocalDate, val note: String)

/**
 * Counted walks: the newest live step total the ring pushed, kept in memory by
 * the controller's push tap. Nothing is sent to the ring. A press takes the total only while the ring is connected and
 * the reading is at most [maxAgeMs] old; the stored, throttled today-total is never used for a walk.
 */
class LiveSteps(private val maxAgeMs: Long = MAX_AGE_MS) {
    @Volatile
    private var newest: StepReading? = null

    fun onReading(steps: Int, atMs: Long, day: LocalDate) {
        newest = StepReading(steps, atMs, day)
    }

    fun clear() {
        newest = null
    }

    fun read(connected: Boolean, nowMs: Long, today: LocalDate): StepTap {
        if (!connected) return StepTap(null, null, today, NOT_CONNECTED)
        val r = newest ?: return StepTap(null, null, today, NONE_YET)
        val ageMs = nowMs - r.atMs
        val ageS = maxOf(0L, ageMs) / 1000
        if (r.day != today || ageMs < 0 || ageMs > maxAgeMs) return StepTap(null, ageS, today, stale(ageS))
        return StepTap(r.steps, ageS, today, "Ring step total: ${ScienceText.count(r.steps)} (received $ageS s ago)")
    }

    companion object {
        const val MAX_AGE_MS = 5_000L
        const val MAX_AGE_S = MAX_AGE_MS / 1000
        const val NOT_CONNECTED = "The ring is not connected, so there is no fresh step total: connect, take a few steps, " +
            "then press again."
        const val NONE_YET = "No step total from the ring received yet: take a few steps so the ring sends one, " +
            "then press again."

        fun stale(ageS: Long): String =
            "No fresh step total from the ring (the newest is $ageS s old): take a few steps, wait for the next reading, " +
                "then press again."
    }
}

/** Save checks of a counted walk that the engine cannot see (the ring's total starts again at local midnight). */
object WalkCheck {
    const val CROSSES_MIDNIGHT = "This walk crosses midnight: the ring's step total starts again at midnight. Start a new walk."
    /** Only live totals at most 5 s old count; a typed total has no freshness evidence. */
    const val NEEDS_LIVE_TOTALS = "Tap Start and Stop while the ring is connected: only a ring total received in the last " +
        "5 seconds is used for a walk, never a typed or stored one."

    /**
     * Null when the walk may be saved. [startDay]/[stopDay]: local dates of the Start and Stop presses (null when not
     * pressed); [beforeAgeS]/[afterAgeS]: ages of the ring totals (null = no live reading: refused).
     */
    fun refuse(startDay: LocalDate?, stopDay: LocalDate?, today: LocalDate, beforeAgeS: Long?, afterAgeS: Long?): String? {
        val days = listOfNotNull(startDay, stopDay)
        if (days.any { it != today } || days.distinct().size > 1) return CROSSES_MIDNIGHT
        if (beforeAgeS == null || afterAgeS == null) return NEEDS_LIVE_TOTALS
        if ((beforeAgeS ?: 0) > LiveSteps.MAX_AGE_S || (afterAgeS ?: 0) > LiveSteps.MAX_AGE_S) {
            return "A ring total is older than ${LiveSteps.MAX_AGE_S} s: press Start or Stop again for a fresh one."
        }
        return null
    }
}

/** Tag values: the shared value field is checked per tag before saving. */
object TagInput {
    val WITH_VALUE: Set<String> = setOf(TagNames.ALCOHOL, TagNames.VACCINATION, TagNames.FELT_STRESS)

    /** The value to save for [tag] from [text], or a reason why the tap is refused. A blank field saves no value. */
    fun check(tag: String, text: String): Pair<Double?, String?> {
        if (tag !in WITH_VALUE) return null to null
        val t = text.trim()
        if (t.isEmpty()) return null to null
        val v = t.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
            ?: return null to "'$t' is not a number."
        return when (tag) {
            TagNames.ALCOHOL -> if (v < 0 || v > 30) null to "Drinks: type 0 to 30." else v to null
            TagNames.VACCINATION -> if (v != 1.0 && v != 2.0) null to "Vaccination dose: type 1 or 2." else v to null
            TagNames.FELT_STRESS -> if (v != Math.rint(v) || v < 1 || v > 5) null to "Felt stress: type a whole number from 1 to 5." else v to null
            else -> v to null
        }
    }
}

/**
 * The typed reference form: metric list, unit, example, plausible range and the contexts that pair. The
 * value is converted here (clock times as HH:MM) and handed to the engine as a plain number of the stored metric
 * (`rmssd_ms` is passed as given; the engine stores it as ln).
 */
object ReferenceInput {
    const val RMSSD_MS = "rmssd_ms"

    data class Spec(val unit: String, val example: String, val min: Double, val max: Double, val contexts: List<String>, val clock: Boolean = false)

    private val NIGHT = listOf("night")

    // The ranges come from the one table the CSV import and the engine use too.
    private fun lo(m: String): Double = ReferenceCsv.RANGES.getValue(m).start
    private fun hi(m: String): Double = ReferenceCsv.RANGES.getValue(m).endInclusive

    val SPECS: Map<String, Spec> = linkedMapOf(
        Metrics.RHR to Spec("bpm", "resting heart rate as 54", lo(Metrics.RHR), hi(Metrics.RHR), NIGHT),
        Metrics.STEPS to Spec("steps", "steps of the whole day as 8400", lo(Metrics.STEPS), hi(Metrics.STEPS), listOf("day")),
        Metrics.SLEEP_ONSET to Spec("clock time", "bedtime as 23:30", lo(Metrics.SLEEP_ONSET), hi(Metrics.SLEEP_ONSET), NIGHT, clock = true),
        Metrics.SLEEP_WAKE to Spec("clock time", "wake time as 07:15", lo(Metrics.SLEEP_WAKE), hi(Metrics.SLEEP_WAKE), NIGHT, clock = true),
        Metrics.SLEEP_TIB to Spec("min", "time in bed as 450 (minutes)", lo(Metrics.SLEEP_TIB), hi(Metrics.SLEEP_TIB), NIGHT),
        Metrics.LN_RMSSD to Spec("ln ms", "ln of RMSSD as 3.6", lo(Metrics.LN_RMSSD), hi(Metrics.LN_RMSSD), listOf("morning")),
        RMSSD_MS to Spec("ms", "RMSSD as 42", lo(RMSSD_MS), hi(RMSSD_MS), listOf("morning")),
        Metrics.TEMP to Spec("°C", "finger temperature as 34.5", lo(Metrics.TEMP), hi(Metrics.TEMP), NIGHT),
    )

    fun metrics(hasTemperature: Boolean): List<String> = SPECS.keys.filter { hasTemperature || it != Metrics.TEMP }

    /** "bpm, like 54" (the context stands on its own line under the field). */
    fun hint(metric: String): String {
        val s = SPECS[metric] ?: return ""
        val minutes = if (s.clock) " (or minutes from midnight of the wake date, negative for the evening)" else ""
        return "${s.unit}$minutes, like ${s.example.substringAfterLast(" as ")}"
    }

    /** The context the form uses for [metric]: the only one that pairs, or [wanted] when it is allowed. */
    fun context(metric: String, wanted: String): String {
        val allowed = SPECS[metric]?.contexts ?: return wanted
        return if (wanted in allowed) wanted else allowed.first()
    }

    /** The number to save for [metric] from [text], or why it is refused. */
    fun check(metric: String, text: String): Pair<Double?, String?> {
        val s = SPECS[metric] ?: return null to "Unknown metric $metric."
        val t = text.trim()
        if (t.isEmpty()) return null to "Type a value. ${hint(metric)}"
        val v: Double = if (s.clock) {
            when {
                ':' in t -> (if (metric == Metrics.SLEEP_WAKE) ReferenceCsv.wakeMinutes(t) else ReferenceCsv.clockMinutes(t))
                    ?: return null to (
                        if (metric == Metrics.SLEEP_WAKE && ReferenceCsv.clockMinutes(t) != null) "Wake time $t is after 14:00: wake times are on the wake date."
                        else "Type the time as HH:MM, for example 23:30."
                        )
                '.' in t || ',' in t -> return null to "Type the time as HH:MM (23:30), not $t."
                else -> t.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null to "Type the time as HH:MM, for example 23:30."
            }
        } else {
            t.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null to "'$t' is not a number. ${hint(metric)}"
        }
        if (v < s.min || v > s.max) return null to "Out of range: ${range(metric, s)}."
        return v to null
    }

    private fun num(x: Double): String = if (x == Math.rint(x)) x.toLong().toString() else String.format(Locale.ROOT, "%.1f", x)

    private fun range(metric: String, s: Spec): String =
        if (s.clock) "minutes from -720 to 840 (12:00 the evening before to 14:00)" else "${label(metric)} takes ${num(s.min)} to ${num(s.max)} ${s.unit}"

    private fun label(metric: String): String = if (metric == RMSSD_MS) "RMSSD" else ScienceText.label(metric)

    /** The CSV field label and its two-line example. */
    const val CSV_LABEL = "Paste CSV like this (context column optional):"
    const val CSV_EXAMPLE = "date,metric,value,device,kind\n2026-12-01,rhr_night,55,Polar H10,chest_strap"
}
