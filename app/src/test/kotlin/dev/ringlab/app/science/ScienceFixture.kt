package dev.ringlab.app.science

import dev.ringlab.app.MemoryExtraStore
import dev.ringlab.app.data.MemoryScienceStore
import dev.ringlab.core.SleepSession
import dev.ringlab.core.SleepStage
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.datetime.LocalDateTime as KLocalDateTime

/**
 * Synthetic ring history for the engine tests. The local clock is UTC + [offsetMin]; rows are stored as the store
 * does it (UTC text plus the local offset).
 *
 * One calendar day c holds (local times):
 * - `hr` every 5 minutes: night values 52..56 (median 54, plus the night's shift) from 23:00 of c-1 to 06:59 of c,
 *   66..68 from 07:00 to 07:59, daytime values 68..72 (median 70) from 08:00 to 22:59 (no exact consecutive repeats);
 * - hourly `steps`: 500 at 08:00, 12:00 and 18:00 (moving), 10 in the other daytime hours, none at night;
 * - a vendor main session 23:10 of c-1 to 06:50 of c (stages add up to the span);
 * - on an R09 (when asked), `skin_temp_c` every 30 minutes in the night, alternating 36.4 and 36.5.
 * Nothing after "now". Today is 2026-12-05, now is 12:00 local.
 */
class ScienceFixture(
    val today: LocalDate = LocalDate.of(2026, 12, 5),
    hardware: String = "RT09_V1.0",
    val offsetMin: Int = 0,
    val science: MemoryScienceStore = MemoryScienceStore(MemoryExtraStore()),
) {
    val extra: MemoryExtraStore = science.extra
    val zone: ZoneId = ZoneOffset.ofTotalSeconds(offsetMin * 60)
    val nowLocal: LocalDateTime = today.atTime(12, 0)
    var clock: String = utcText(nowLocal)
    val device: Long = extra.upsertDevice("AA:BB", "R09", "R09", hardware, "fw1")
    val engine = ScienceEngine(extra, extra, science) { clock }

    fun utcText(local: LocalDateTime): String = SECONDS.format(local.minusMinutes(offsetMin.toLong()))

    fun local(d: LocalDate, minuteOfDay: Int): LocalDateTime = d.atStartOfDay().plusMinutes(minuteOfDay.toLong())

    /** UTC text of local minute [minuteOfDay] of [d] (may be negative or past 1440). */
    fun utc(d: LocalDate, minuteOfDay: Int): String = utcText(local(d, minuteOfDay))

    private fun beforeNow(d: LocalDate, minuteOfDay: Int): Boolean = !local(d, minuteOfDay).isAfter(nowLocal)

    fun nightValue(i: Int, shift: Double = 0.0): Double = 52.0 + (i % 5) + shift

    fun plant(metric: String, d: LocalDate, minuteOfDay: Int, value: Double, durationS: Int = 300, device: Long = this.device) =
        science.plant(device, metric, utc(d, minuteOfDay), value, offsetMin = offsetMin, durationS = durationS)

    fun plantDay(c: LocalDate, nightShift: Double = 0.0, nextShift: Double = 0.0, vendor: Boolean = true, device: Long = this.device) {
        for (k in 0 until 288) {
            val m = k * 5
            if (!beforeNow(c, m)) break
            val v = when {
                m < 7 * 60 -> nightValue(k, nightShift)
                m < 8 * 60 -> 66.0 + (k % 3)
                m < 23 * 60 -> 68.0 + (k % 5)
                else -> nightValue(k, nextShift)
            }
            plant("hr", c, m, v, device = device)
        }
        for (h in 8..22) {
            if (!beforeNow(c, h * 60)) break
            plant("steps", c, h * 60, if (h == 8 || h == 12 || h == 18) 500.0 else 10.0, durationS = 3600, device = device)
        }
        if (vendor && beforeNow(c, 6 * 60 + 50)) plantVendor(c, device = device)
    }

    /**
     * Replace the night ending on [wake] (23:00 the evening before to 06:59) with values shifted by [shift], keeping
     * every [every]-th sample only.
     */
    fun replaceNight(wake: LocalDate, shift: Double, every: Int = 1) {
        removeSamples("hr", utc(wake, -60), utc(wake, 7 * 60))
        for (m in -60 until 7 * 60 step 5) {
            val k = Math.floorMod(m, 1440) / 5
            if (k % every != 0) continue
            plant("hr", wake, m, nightValue(k, shift))
        }
    }

    private fun k(dt: LocalDateTime) = KLocalDateTime(dt.year, dt.monthValue, dt.dayOfMonth, dt.hour, dt.minute, dt.second)

    /** Vendor main session ending on [wake] (from 23:10 the evening before to 06:50 by default). */
    fun plantVendor(wake: LocalDate, startMin: Int = -50, endMin: Int = 6 * 60 + 50, device: Long = this.device) {
        val span = endMin - startMin
        val awake = 20
        val light = (span - awake) / 2
        val deep = span - awake - light
        val stages = listOf(
            SleepStage("light", k(local(wake, startMin)), light),
            SleepStage("awake", k(local(wake, startMin + light)), awake),
            SleepStage("deep", k(local(wake, startMin + light + awake)), deep),
        )
        extra.addSleep(device, null, listOf(SleepSession(k(local(wake, startMin)), k(local(wake, endMin)), stages, "main")), zone)
    }

    fun removeVendor(wake: LocalDate) {
        extra.sleepRows.removeAll { it.wakeDate == wake.toString() }
    }

    /** R09 night temperature for the night ending on [wake]: every 30 minutes, 23:00 .. 06:30. */
    fun plantTemp(wake: LocalDate, a: Double = 36.4, b: Double = 36.5, device: Long = this.device) {
        var i = 0
        for (m in -60 until 7 * 60 step 30) {
            plant("skin_temp_c", wake, m, if (i % 2 == 0) a else b, durationS = 1800, device = device)
            i++
        }
    }

    /** [days] consecutive days ending today (shifts by wake date from [shiftOf]). */
    fun history(days: Int, temp: Boolean = false, device: Long = this.device, shiftOf: (LocalDate) -> Double = { 0.0 }) {
        for (k in days - 1 downTo 0) {
            val c = today.minusDays(k.toLong())
            plantDay(c, nightShift = shiftOf(c), nextShift = shiftOf(c.plusDays(1)), device = device)
            if (temp) plantTemp(c, device = device)
        }
    }

    fun recompute(days: Int = 0, device: Long = this.device) = engine.recompute(device, today, zone, days)

    fun nightly(metric: String, day: LocalDate, device: Long = this.device) = science.nightlyRows[Triple(device, day.toString(), metric)]

    fun detail(metric: String, day: LocalDate) = FlatJson.decode(nightly(metric, day)?.detailJson)

    fun baseline(metric: String, day: LocalDate, device: Long = this.device) = science.baselineRows[Triple(device, metric, day.toString())]

    fun tagOf(metric: String, d: LocalDate, minuteOfDay: Int) =
        science.samples(device, utc(d, minuteOfDay), utc(d, minuteOfDay + 1), setOf(metric)).single().tag

    fun removeSamples(metric: String, fromUtc: String, toUtc: String) {
        extra.base.samples.keys.removeAll { it.second == metric && it.third >= fromUtc && it.third < toUtc }
    }

    companion object {
        private val SECONDS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
    }
}
