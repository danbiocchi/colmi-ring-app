package dev.ringlab.app.data

import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.ui.NightShown
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.core.science.Stats
import dev.ringlab.core.science.night.SleepWindowFinder
import dev.ringlab.core.science.night.Wear
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** What the home screen shows from the database (no Bluetooth needed). Plain text, ready to display. */
data class HomeData(
    /** "Last stored: 62 bpm, 14 min ago" */
    val lastStored: String = "Last stored: nothing yet",
    /** "Today: 52-115 bpm, median 70 (104 readings; 13 greyed: may be filled in by the ring's software)": usable values only. */
    val today: String = "Today: no readings yet",
    /** "Live today (ring estimate): 58-74 bpm, avg 63 (412 readings)", usable readings only; "" when there are none. */
    val liveToday: String = "",
    /** "Last night: 00:55 -> 07:45, asleep 6 h 47 min" */
    val sleep: String = "Last night: no sleep stored",
    /** "Naps today: 1 (ring record, not checked)"; "" when there are none. Naps never count as last night's sleep. */
    val naps: String = "",
    /** The stored 5-minute readings of the last [HomeSummary.RECENT_HOURS] hours, newest first: "14:05   62  ######". */
    val recent: List<String> = emptyList(),
    /** "Resting heart rate last night: 54 bpm (ring estimate, 61 of 82 readings) · learning your usual: 6 of 14 nights"; "" without the engine. */
    val restingHr: String = "",
    /** "~ may be filled in by the ring's software" when a row of [recent] is greyed; else "". */
    val recentLegend: String = "",
)

/** Builds [HomeData]. No Android classes. */
object HomeSummary {
    const val RECENT_HOURS = 3L
    const val LIVE_METRIC = "hr_live"
    private const val HISTORY_METRIC = "hr"
    private const val BAR_FROM_BPM = 30 // a bar starts here ...
    private const val BAR_BPM_PER_BLOCK = 5 // ... and grows one block per this many bpm
    private const val BAR_MAX_BLOCKS = 24

    /** "just now", "14 min ago", "2 h 05 min ago", "3 days ago". */
    fun age(minutes: Long): String = when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 48 * 60 -> "${minutes / 60} h ${"%02d".format(Locale.ROOT, minutes % 60)} min ago"
        else -> "${minutes / (24 * 60)} days ago"
    }

    /** A text bar for one reading: one block per 5 bpm above 30, at least one. */
    fun bar(bpm: Int): String =
        "█".repeat(((bpm - BAR_FROM_BPM) / BAR_BPM_PER_BLOCK).coerceIn(1, BAR_MAX_BLOCKS))

    /**
     * [now] is the phone's LOCAL wall-clock time, [zone] its time zone.
     * [deviceId] null (no ring stored yet) gives the empty texts.
     * [science]: the engine for the "Last night" and resting heart rate lines. Every
     * call on it touches the database, so [build] runs off the main thread (as RingController does).
     * Without it the sleep line is the stored ring record as before. Values the ring's software may have
     * filled in never enter the today line; they are counted as greyed.
     */
    fun build(reader: RingStoreReader, deviceId: Long?, now: LocalDateTime, zone: ZoneId, science: ScienceFacade? = null): HomeData {
        if (deviceId == null) return HomeData()
        val nowUtc = LocalDateTime.ofInstant(now.atZone(zone).toInstant(), ZoneOffset.UTC)

        // -- the newest stored reading, 5-minute history or live: the newest usable one (hard rule 4) --
        val latest = listOf(HISTORY_METRIC, LIVE_METRIC)
            .flatMap { reader.latestSamples(deviceId, it, LATEST_LOOK) }
            .sortedByDescending { UtcTime.parse(it.startUtc) }
        val newest = latest.firstOrNull()
        val newestUsable = latest.firstOrNull { !greyed(it) }
        fun ageOf(s: StoredSample) = age(Duration.between(UtcTime.parse(s.startUtc), nowUtc).toMinutes())
        val lastStored = when {
            newest == null -> "Last stored: nothing yet"
            newestUsable == null -> "Last stored: no usable reading (newest ${ageOf(newest)}: may be filled in by the ring's software)"
            else -> "Last stored: ${Summaries.num(newestUsable.value)} bpm, ${ageOf(newestUsable)}" +
                (if (newestUsable.metric == LIVE_METRIC) " (live)" else "") +
                if (newest !== newestUsable) " (a newer reading ${ageOf(newest)} is greyed: may be filled in by the ring's software)" else ""
        }

        // -- today --
        val day = Summaries.daily(reader, deviceId, now.toLocalDate(), now)
        val (wlo, whi) = Summaries.window(now.toLocalDate())
        val todayRows = reader.samplesBetween(deviceId, wlo, whi)
            .filter { UtcTime.toLocal(it.startUtc, it.localOffsetMin).toLocalDate() == now.toLocalDate() }
        val todayHr = todayRows.filter { it.metric in HR_METRICS }
        val usable = todayHr.filter { !greyed(it) }.map { it.value }
        val today = ScienceText.dayHr(
            "Today", usable.size, todayHr.size - usable.size, usable.minOrNull(), usable.maxOrNull(), Stats.median(usable),
        )
        // Live readings: usable only (frozen runs and implausible values are greyed and counted, never averaged).
        val liveRows = todayRows.filter { it.metric == LIVE_METRIC }
        val liveUsable = liveRows.filter { !greyed(it) }.map { it.value }
        val liveGreyed = liveRows.size - liveUsable.size
        val liveToday = when {
            liveRows.isEmpty() -> ""
            liveUsable.isEmpty() -> "Live today: no usable readings ($liveGreyed greyed: may be filled in by the ring's software)"
            else -> "Live today (ring estimate): ${Summaries.num(liveUsable.min())}-${Summaries.num(liveUsable.max())} bpm, " +
                "avg ${Summaries.num(liveUsable.average())} (${liveRows.size} readings" +
                (if (liveGreyed > 0) "; $liveGreyed greyed: may be filled in by the ring's software" else "") + ")"
        }

        // -- last night: the sleep that ended today --
        val night = day.sleep
        var restingHr = ""
        var engineFailed = false
        val report = science?.let {
            try {
                it.night(deviceId, now.toLocalDate()).let { n -> NightShown.of(n) }
            } catch (e: Exception) {
                engineFailed = true
                null
            } catch (e: NotImplementedError) {
                engineFailed = true
                null
            }
        }
        fun hm(t: LocalDateTime) = "%02d:%02d".format(Locale.ROOT, t.hour, t.minute)
        val sleep = if (report != null) {
            val window = ScienceText.sleepWindow(report.window)
            val rhr = report.rhr
            // A night without its own baseline takes the usual's night count from the RHR baseline as of that night.
            // A night synced before it ended shows its values so far with no comparison.
            // No nightly row yet (not worked out): no resting-HR line next to "not worked out yet".
            restingHr = if (report.window == null && !report.hasData) ""
            else if (ScienceText.provisional(rhr)) "Resting heart rate last night: " + ScienceText.restingHr(rhr)
            else "Resting heart rate last night: " + ScienceText.restingHr(rhr) + " · " +
                ScienceText.usualWords(dev.ringlab.core.science.Metrics.RHR, rhr?.baseline, ScienceText.usualNights(report.flagDetail)) +
                " · " + ScienceText.badge(rhr?.validation).trimEnd('.')
            if (report.window == null) {
                // No nightly row stored yet: not worked out, which is not a night without data.
                ScienceText.NOT_WORKED_OUT
            } else if (!report.hasData || window == null) {
                "Last night: no data"
            } else if (ScienceText.provisional(report.window)) {
                "Last night: $window"
            } else {
                val asleep = ScienceText.asleep(report.asleep, report.window, report.gapsText)
                "Last night: $window" + if (asleep == null) "" else ", $asleep ○"
            }
        } else if (night == null) {
            "Last night: no sleep stored"
        } else if (engineFailed) {
            // The engine failed: never fall back to minute-exact vendor times with a stage-based asleep total.
            "Last night: in bed about ${hm(night.start)}-${hm(night.end)} (±${SleepWindowFinder.UNC_VENDOR_ONLY} min; ring's record, not checked)"
        } else {
            "Last night: ${hm(night.start)} -> ${hm(night.end)}, asleep ${night.minutesAsleep / 60} h " +
                "${"%02d".format(Locale.ROOT, night.minutesAsleep % 60)} min"
        }

        // -- the last three hours of stored 5-minute readings, newest first --
        val lo = UtcTime.format(nowUtc.minusHours(RECENT_HOURS).withNano(0))
        val hi = UtcTime.format(nowUtc.plusSeconds(1).withNano(0))
        val stored = reader.samplesBetween(deviceId, lo, hi)
            .filter { it.metric == HISTORY_METRIC }
            .sortedByDescending { it.startUtc }
        // The interval of the ring's automatic readings, from the last day of them (a gap is 3 intervals, at least 30 min).
        val dayLo = UtcTime.format(nowUtc.minusHours(24).withNano(0))
        val interval = Wear.inferIntervalMin(
            reader.samplesBetween(deviceId, dayLo, hi).filter { it.metric == HISTORY_METRIC }.map { localMin(it) },
        )
        val recent = mutableListOf<String>()
        var anyGreyed = false
        for ((i, it) in stored.withIndex()) {
            if (i > 0) {
                val newer = stored[i - 1]
                if (localMin(newer) - localMin(it) > Wear.gapThreshold(interval)) {
                    recent += "— no readings ${hhmm(localMin(it) + interval)}-${hhmm(localMin(newer))} —"
                }
            }
            val local = UtcTime.toLocal(it.startUtc, it.localOffsetMin)
            val bpm = Math.round(it.value).toInt()
            // "~" marks a reading the ring's software may have filled in
            val grey = greyed(it)
            if (grey) anyGreyed = true
            recent += "%02d:%02d  %3d  %s".format(Locale.ROOT, local.hour, local.minute, bpm, bar(bpm)) + if (grey) " ~" else ""
        }
        // The vendor's nap record, labelled; no minutes (they come from the ring's stage totals).
        val naps = if (day.napCount == 0) "" else "Naps today: ${day.napCount} (ring record, not checked)"
        return HomeData(
            lastStored, today, liveToday, sleep, naps, recent, restingHr,
            if (anyGreyed) ScienceText.GREYED_LEGEND else "",
        )
    }

    private val HR_METRICS = setOf("hr", "heart_rate")

    /**
     * Greyed: the stored tag says the value may be filled in by the ring's software. The stored tag decides when there
     * is one (the contextual screen may have kept an in-band value); only a row without one (written by the Python
     * tool) falls back to the old quality flag as well.
     */
    fun greyed(s: StoredSample): Boolean =
        if (s.provenance != null) !s.tag.provenance.usable else !s.tag.provenance.usable || s.quality == MAY_BE_ESTIMATED

    /** Rows read to find the newest usable reading. */
    private const val LATEST_LOOK = 60

    /** Home line of the ring's own step total for today: steps only, labelled; never its distance, kcal or active minutes. */
    fun ringStepsLine(steps: Int?): String? = steps?.let { "Steps so far on the ring: ${ScienceText.count(it)} (ring estimate)" }

    /** Home line of recent workouts; the ring's workout average heart rate is grade C. */
    fun workoutsLine(workouts: List<StoredWorkout>): String? {
        if (workouts.isEmpty()) return null
        return "Recent workouts: " + workouts.joinToString("; ") { w ->
            val start = UtcTime.toLocal(w.startUtc, w.localOffsetMin)
            "type ${w.sportType} ${start.toString().replace('T', ' ').take(16)}" +
                (w.durationS?.let { ", ${it / 60} min" } ?: "") + (w.hrAvg?.let { ", avg $it bpm ○ rough estimate" } ?: "")
        }
    }

    /** Local wall-clock minutes since 1970 (the row's own offset). */
    private fun localMin(s: StoredSample): Long =
        UtcTime.toLocal(s.startUtc, s.localOffsetMin).toEpochSecond(ZoneOffset.UTC) / 60

    private fun hhmm(localMin: Long): String = ScienceText.clock(localMin)
}
