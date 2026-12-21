package dev.ringlab.app.science

import dev.ringlab.app.JdbcSqlExec
import dev.ringlab.app.data.SqlRingStore
import dev.ringlab.app.data.SqlScienceStore
import dev.ringlab.core.Sample
import dev.ringlab.core.SleepSession
import dev.ringlab.core.SleepStage
import dev.ringlab.core.science.Algo
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.TagNames
import kotlinx.datetime.LocalDateTime
import java.time.LocalDate
import org.junit.jupiter.api.Test
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The engine over the real SQL store (sqlite-jdbc), filled through the ordinary store interfaces as the sync does. */
class ScienceEngineSqlTest {

    private fun at(d: LocalDate, minuteOfDay: Int): LocalDateTime {
        val j = d.atStartOfDay().plusMinutes(minuteOfDay.toLong())
        return LocalDateTime(j.year, j.monthValue, j.dayOfMonth, j.hour, j.minute)
    }

    @Test
    fun `recompute and reads work over SqlScienceStore`() {
        val exec = JdbcSqlExec.appDatabase()
        try {
            val ring = SqlRingStore(exec)
            val science = SqlScienceStore(ring)
            val zone = ZoneOffset.UTC
            val today = LocalDate.of(2026, 12, 5)
            val engine = ScienceEngine(ring, ring, science) { "2026-12-05T12:00:00.000000Z" }
            val dev = ring.upsertDevice("AA", "R09", "R09", "RT09_V1", "fw")
            val samples = ArrayList<Sample>()
            val sleeps = ArrayList<SleepSession>()
            for (k in 20 downTo 1) {
                val c = today.minusDays(k.toLong())
                for (i in 0 until 288) {
                    val m = i * 5
                    val v = when {
                        m < 7 * 60 -> 52.0 + i % 5
                        m < 8 * 60 -> 66.0 + i % 3
                        m < 23 * 60 -> 68.0 + i % 5
                        else -> 52.0 + i % 5
                    }
                    samples += Sample("hr", at(c, m), 300, v)
                }
                for (h in 8..22) samples += Sample("steps", at(c, h * 60), 3600, if (h % 6 == 0) 500.0 else 10.0)
                for (m in -60 until 7 * 60 step 30) samples += Sample("skin_temp_c", at(c, m), 1800, if (m % 60 == 0) 36.4 else 36.5)
                samples += Sample("hrv", at(c, 120), 1800, 44.0)
                val s = at(c, -50)
                sleeps += SleepSession(s, at(c, 410), listOf(SleepStage("light", s, 220), SleepStage("awake", at(c, 170), 20), SleepStage("deep", at(c, 190), 220)))
            }
            ring.addSamples(dev, null, samples, zone)
            // A later write of 45 at 23:30, 20 minutes into the vendor session (the newest value wins).
            ring.addSamples(dev, null, listOf(Sample("hr", at(LocalDate.of(2026, 12, 2), -30), 300, 45.0)), zone)
            ring.addSleep(dev, null, sleeps, zone)

            val rep = engine.recompute(dev, today, zone, 0)
            assertEquals(20, rep.nights)
            val night = engine.night(dev, today.minusDays(3))
            assertTrue(night.hasData)
            assertEquals("23:10", night.window!!.detail["onset"])
            assertEquals(54.0, night.rhr!!.value)
            assertEquals(Grade.B, night.rhr!!.grade)
            assertEquals(Provenance.RING_REPORTED, night.rhr!!.provenance)
            assertEquals(MetricStatus.OK, night.temp!!.status)
            val flagged = science.samples(dev, "2026-12-01T23:30:00Z", "2026-12-01T23:31:00Z", setOf("hr")).single()
            assertEquals(Provenance.LIKELY_SUBSTITUTED.key, flagged.provenance)
            val algo = exec.query("SELECT prov_algo FROM samples WHERE metric = 'hr' AND start_utc = '2026-12-01T23:30:00Z'", emptyList()).single()[0]
            assertEquals(Algo.SCREEN, algo)
            val hrv = exec.query("SELECT provenance FROM samples WHERE metric = 'hrv' LIMIT 1", emptyList()).single()[0]
            assertEquals(Provenance.VENDOR_SYNTHETIC.key, hrv)
            assertEquals(0L, exec.query("SELECT COUNT(*) FROM nightly_metrics WHERE provenance = 'app_computed'", emptyList()).single()[0])
            assertEquals(Algo.FINGERPRINT, science.meta(ScienceEngine.META_ALGO))

            // A user action and a second, idempotent pass.
            engine.setTag(today.minusDays(2), TagNames.ALCOHOL, 1.0, null)
            val countBefore = exec.query("SELECT COUNT(*) FROM nightly_metrics", emptyList()).single()[0]
            engine.recompute(dev, today, zone, 16)
            assertEquals(countBefore, exec.query("SELECT COUNT(*) FROM nightly_metrics", emptyList()).single()[0])
            assertEquals(20 - 1, science.baseline(dev, Metrics.RHR, today.toString())!!.n, "20 nights before today, the alcohol night is out")
            assertEquals(9, engine.gates(dev).size)
        } finally {
            exec.conn.close()
        }
    }
}
