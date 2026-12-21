package dev.ringlab.app.shots

import android.content.Context
import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.app.data.SqliteStore
import dev.ringlab.app.data.UtcTime
import dev.ringlab.app.science.ScienceEngine
import dev.ringlab.app.science.UserProfile
import dev.ringlab.app.sync.SyncMode
import dev.ringlab.app.sync.stateKind
import dev.ringlab.core.DeviceStatus
import dev.ringlab.core.Sample
import dev.ringlab.core.SleepSession
import dev.ringlab.core.SleepStage
import dev.ringlab.core.TodayTotals
import dev.ringlab.core.Workout
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.TagNames
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.datetime.LocalDateTime as KLocalDateTime

/**
 * SYNTHETIC ring history for the screenshot harness. Nothing here comes from a real ring, a dump or the data folder:
 * every value is generated from a fixed seed, relative to today, so the screens show realistic nights, heart rates,
 * steps and tags, plus the values the honesty rules must mark (fallback-band heart rates, failed temperature
 * readings, the vendor's synthetic stress/HRV/SpO2 values, the synthetic sleep-stage split, gap nights).
 *
 * The ring is a made-up R09: the address [ADDRESS] is not a real device, the name is [NAME].
 */
object SyntheticWorld {
    const val ADDRESS = "AA:BB:CC:DD:E0:01"
    const val NAME = "R09_TEST"
    const val HARDWARE = "RT09_V1.0"
    const val FIRMWARE = "RT09_1.00.00_SYNTH"

    /** A second stored ring that is not connected (Rings: "other rings"). Also made up. */
    const val OTHER_ADDRESS = "AA:BB:CC:DD:E0:02"
    const val OTHER_NAME = "R12_TEST"

    /** Days of history planted (ending today). */
    const val DAYS = 48

    /** Nights (by wake date, days back from today) where the ring was not worn: no data at all. */
    val GAP_NIGHTS = setOf(9, 10)

    /** A night where the ring came off at 02:00 (partial night). */
    const val PARTIAL_NIGHT = 4

    /** Last night (0) is above the usual: higher heart rate and warmer, and tagged. */
    const val HIGH_NIGHT = 0

    /** What was planted, for INDEX.md. */
    val DESCRIPTION: List<String> = listOf(
        "One made-up R09 ring ($NAME, address $ADDRESS, hardware $HARDWARE) and a second stored ring ($OTHER_NAME, no data).",
        "$DAYS days of history ending today, generated from a fixed random seed (no real data).",
        "Heart rate every 5 minutes: nights about 52-58 bpm, days about 64-88 bpm; last night about 7 bpm higher than usual.",
        "Two daytime heart rates in the firmware fallback bands (45 and 98 bpm) each day, so 'may be estimated' marks show.",
        "Hourly steps in the daytime (more on weekends), today's ring step total, a battery status, one walk workout.",
        "Vendor sleep sessions every night with a light/awake/deep/rem split (the split is the ring's synthetic split).",
        "Night skin temperature every 30 minutes (R09), a few 36.0 values (what the ring stores when a reading fails).",
        "The vendor's stress, HRV and SpO2 min/max values every few hours (all graded as vendor-synthetic or estimates).",
        "Gap nights ${GAP_NIGHTS.sorted().joinToString(" and ")} days back (ring not worn); a partial night $PARTIAL_NIGHT days back (ring off at 02:00).",
        "Tags: late meal and alcohol on last night, hard training, late caffeine, illness, hot room and felt stress on older nights.",
        "One counted walk (500 counted steps), two reference readings from a made-up chest strap, a profile (born 1985, 178 cm, 74 kg).",
        "Last regular and full sync 2 hours ago; three gesture events in the gesture log.",
    )

    private fun k(d: LocalDateTime) = KLocalDateTime(d.year, d.monthValue, d.dayOfMonth, d.hour, d.minute, d.second)

    /** Seeds the app database of [context] with the history above. Runs before the controller is created. */
    /**
     * World E: the nights (days back) whose heart rate runs about 8 bpm above the usual, so the engine
     * itself colours them (yellow, then red on the second night in a row) and Home shows the unusual-for-you card.
     */
    val HIGH_RUN = setOf(0, 1)

    fun seed(
        context: Context, now: LocalDateTime = LocalDateTime.now(), zone: ZoneId = ZoneId.systemDefault(),
        highNights: Set<Int> = setOf(HIGH_NIGHT), highShift: Double = 7.0,
        /**
         * World E: the waking hour (07:00-08:00) is clearly above every night, so each still window ends at waking and
         * the engine grades the nights B; the unusual-for-you card needs every night of its 7-night window at A or B.
         */
        shiftMorning: Boolean = false,
    ) {
        val store = SqliteStore(context)
        runBlocking { store.open() }
        // The other ring first: with no live connection the Data screen shows the newest stored ring, which is then ours.
        store.upsertDevice(OTHER_ADDRESS, OTHER_NAME, "R12", "RT12_V1.0", "RT12_1.00.00_SYNTH")
        val id = store.upsertDevice(ADDRESS, NAME, "R09", HARDWARE, FIRMWARE)
        val today = now.toLocalDate()
        val rnd = Random(20261214)
        val run = store.startSync(id, zone.rules.getOffset(Instant.now()).totalSeconds / 60)

        val samples = ArrayList<Sample>()
        val sleeps = ArrayList<SleepSession>()
        for (back in DAYS - 1 downTo 0) {
            val day = today.minusDays(back.toLong())
            val weekend = day.dayOfWeek.value >= 6
            val gapNight = back in GAP_NIGHTS
            val gapTomorrowNight = (back - 1) in GAP_NIGHTS
            val nightShift = if (back in highNights) highShift else (rnd.nextDouble() - 0.5) * 2.0
            for (m in 0 until 24 * 60 step 5) {
                val t = day.atStartOfDay().plusMinutes(m.toLong())
                if (t.isAfter(now)) break
                val night = m < 7 * 60
                val evening = m >= 23 * 60
                if (night && gapNight) continue
                if (evening && gapTomorrowNight) continue
                if (night && back == PARTIAL_NIGHT && m >= 2 * 60) continue
                val v = when {
                    // The firmware fallback bands: "may be estimated" (never shown as a plain measurement).
                    m == 10 * 60 -> 45.0
                    m == 15 * 60 -> 98.0
                    night -> 52.0 + rnd.nextInt(0, 7) + nightShift
                    evening -> 56.0 + rnd.nextInt(0, 5)
                    m < 8 * 60 -> 62.0 + rnd.nextInt(0, 6) + (if (shiftMorning) highShift + 6.0 else 0.0)
                    else -> 66.0 + rnd.nextInt(0, 18)
                }
                samples += Sample("hr", k(t), 300, v.roundToInt().toDouble())
            }
            // Hourly steps in the daytime.
            for (h in 8..22) {
                val t = day.atTime(h, 0)
                if (t.isAfter(now)) break
                val base = if (weekend) 700 else 420
                val walk = if (h == 8 || h == 12 || h == 18) 900 else 0
                samples += Sample("steps", k(t), 3600, (base + walk + rnd.nextInt(0, 300)).toDouble())
            }
            // Vendor stress / HRV every 3 hours in the daytime, SpO2 min/max at night (all vendor-synthetic or estimates).
            for (h in listOf(9, 12, 15, 18, 21)) {
                val t = day.atTime(h, 30)
                if (t.isAfter(now)) break
                samples += Sample("stress", k(t), 1800, (25 + rnd.nextInt(0, 40)).toDouble())
                samples += Sample("hrv", k(t), 1800, (35 + rnd.nextInt(0, 30)).toDouble())
            }
            if (!gapNight && !(back == 0 && now.hour < 7)) {
                for (h in listOf(1, 3, 5)) {
                    if (back == PARTIAL_NIGHT && h > 1) continue
                    samples += Sample("spo2_min", k(day.atTime(h, 0)), 3600, (92 + rnd.nextInt(0, 4)).toDouble())
                    samples += Sample("spo2_max", k(day.atTime(h, 0)), 3600, (97 + rnd.nextInt(0, 3)).toDouble())
                }
            }
            // R09 night skin temperature every 30 minutes, 23:00 of the evening before to 06:30.
            if (!gapNight) {
                val warm = if (back in highNights) 0.6 else 0.0
                var i = 0
                for (m in -60 until 7 * 60 step 30) {
                    if (back == PARTIAL_NIGHT && m >= 2 * 60) break
                    val t = day.atStartOfDay().plusMinutes(m.toLong())
                    if (t.isAfter(now)) break
                    // Every 7th value the ring's "failed reading" fallback 36.0.
                    val v = if (i % 7 == 3) 36.0 else 33.9 + warm + (rnd.nextInt(0, 6) / 10.0)
                    samples += Sample("skin_temp_c", k(t), 1800, v)
                    i++
                }
            }
            // The vendor's night session with its stage split.
            if (!gapNight && !(back == 0 && now.hour < 7)) {
                val start = day.atStartOfDay().minusMinutes(50L + rnd.nextInt(0, 40))
                val end = if (back == PARTIAL_NIGHT) day.atTime(1, 55) else day.atTime(6, 30 + rnd.nextInt(0, 25))
                val span = java.time.Duration.between(start, end).toMinutes().toInt()
                val stages = ArrayList<SleepStage>()
                var at = start
                val pattern = listOf("light" to 0.3, "deep" to 0.15, "light" to 0.2, "rem" to 0.12, "awake" to 0.03, "light" to 0.1, "rem" to 0.1)
                var used = 0
                for ((i, p) in pattern.withIndex()) {
                    val minutes = if (i == pattern.lastIndex) span - used else (span * p.second).roundToInt()
                    if (minutes <= 0) continue
                    stages += SleepStage(p.first, k(at), minutes)
                    at = at.plusMinutes(minutes.toLong())
                    used += minutes
                }
                sleeps += SleepSession(k(start), k(end), stages, "main")
            }
        }
        store.addSamples(id, run, samples, zone)
        store.addSleep(id, run, sleeps, zone)
        store.finishSync(run, "synthetic history for the screenshot harness")

        val nowUtc = UtcTime.now()
        val twoHoursAgo = UtcTime.format(LocalDateTime.ofInstant(Instant.now().minusSeconds(2 * 3600), java.time.ZoneOffset.UTC))
        store.addDeviceStatus(id, null, nowUtc, "a0", DeviceStatus(72, false, 3987, null, null, null, null, null, "synthetic"))
        val todaySteps = samples.filter { it.metric == "steps" && it.start.date.toString() == today.toString() }.sumOf { it.value }.toInt()
        store.addTodayTotals(
            id, nowUtc, kotlinx.datetime.LocalDate(today.year, today.monthValue, today.dayOfMonth), "48",
            TodayTotals(todaySteps, 151_000, 3_400, 38, "synthetic"),
        )
        store.addWorkouts(
            id, null,
            listOf(
                Workout(
                    startRaw = 1_000_001L, sportType = 7, startLocal = k(today.minusDays(1).atTime(18, 5)), durationS = 1_860,
                    distanceM = 2_900, caloriesCal = 160_000, avgSpeed = null, maxSpeedCms = null, hrAvg = 104, hrMin = 82,
                    hrMax = 121, cadence = null, steps = 3_850, tlvHex = "synthetic",
                ),
            ),
            zone,
        )
        store.setSyncState(id, SyncMode.REGULAR.stateKind(), twoHoursAgo, null)
        store.setSyncState(id, SyncMode.FULL.stateKind(), twoHoursAgo, null)
        for ((i, g) in listOf("double_tap" to "media.play_pause", "swipe_up" to "scroll.next", "long_press" to "camera.ringlab").withIndex()) {
            store.addGestureEvent(
                GestureEventRow(
                    deviceId = id, tUtc = UtcTime.format(LocalDateTime.ofInstant(Instant.now().minusSeconds(600L * (i + 1)), java.time.ZoneOffset.UTC)),
                    kind = "tap", rawHex = null, gesture = g.first, foregroundPkg = "com.example.reader", actionId = g.second,
                    transport = "gatt", result = "ok", latencyMs = 140L + 20 * i,
                ),
            )
        }

        // The science pass and the user's own entries, as the app makes them.
        val engine = ScienceEngine(store, store, store.science) { UtcTime.now() }
        engine.setProfile(UserProfile(sexMale = true, birthYear = 1985, heightCm = 178, weightKg = 74.0))
        engine.setTag(today, TagNames.LATE_MEAL, null, null)
        engine.setTag(today, TagNames.ALCOHOL, 2.0, "two glasses")
        engine.setTag(today.minusDays(2), TagNames.HARD_TRAINING, null, null)
        engine.setTag(today.minusDays(3), TagNames.CAFFEINE_LATE, null, null)
        engine.setTag(today.minusDays(6), TagNames.FELT_STRESS, null, null)
        engine.setTag(today.minusDays(13), TagNames.ILLNESS, null, "cold")
        engine.setTag(today.minusDays(14), TagNames.ILLNESS, null, "cold")
        engine.setTag(today.minusDays(20), TagNames.HOT_ROOM, null, null)
        engine.setTag(today.minusDays(27), TagNames.ALCOHOL, 1.0, null)
        engine.addReference("Strap X (made up)", "chest_strap", Metrics.RHR, today.minusDays(1), "night", 55.0)
        engine.addReference("Strap X (made up)", "chest_strap", Metrics.RHR, today.minusDays(2), "night", 54.0)
        engine.recompute(id, today, zone, DAYS)
        engine.addCountedWalk(id, "normal", 500, 4_210, 4_722, 1, 1)
        engine.recompute(id, today, zone, DAYS)
        store.close()
    }

    /** Only the device row of the made-up ring: a ring that is known but has nothing stored yet. */
    fun seedDeviceOnly(context: Context) {
        val store = SqliteStore(context)
        runBlocking { store.open() }
        store.upsertDevice(ADDRESS, NAME, "R09", HARDWARE, FIRMWARE)
        store.close()
    }

    /** The remembered ring of the controller (its prefs file "ringlab"), set before the controller is created. */
    fun rememberRing(context: Context) {
        context.getSharedPreferences("ringlab", Context.MODE_PRIVATE).edit()
            .putString("last_ring_address", ADDRESS)
            .putString("last_ring_name", NAME)
            .commit()
    }

    /** v0.12: the remembered ring is released ("Release ring"), stored as the controller stores it. */
    fun releaseRing(context: Context) {
        context.getSharedPreferences(dev.ringlab.app.service.RingRelease.PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(dev.ringlab.app.service.RingRelease.PREF_RELEASED, setOf(dev.ringlab.app.service.RingRelease.key(ADDRESS)))
            .commit()
    }

    /**
     * v0.13: the "ringlab" prefs file written as raw XML, the way an install can be seeded over adb run-as: the
     * remembered ring, the never-connect list (the second made-up ring) and a hold after a failed pick. Written before
     * anything opens the file, so the controller's SharedPreferences read it from disk.
     */
    fun seedRingChoicesXml(context: Context) {
        val file = java.io.File(context.dataDir, "shared_prefs/ringlab.xml")
        file.parentFile?.mkdirs()
        file.writeText(
            """
            <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <map>
                <string name="last_ring_address">$ADDRESS</string>
                <string name="last_ring_name">$NAME</string>
                <set name="never_connect_rings">
                    <string>${OTHER_ADDRESS.lowercase()}</string>
                </set>
                <string name="pick_failed_hold">$ADDRESS</string>
            </map>
            """.trimIndent(),
        )
    }

    /** The first run counts as done (an install that already has a ring). */
    fun onboardingDone(context: Context) {
        dev.ringlab.app.screens.onboarding.OnboardingPrefs.setDone(context)
    }
}
