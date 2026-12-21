package dev.ringlab.app.science

import dev.ringlab.app.data.StoredSample
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Performance target: 60 days plus 200,000 hr_live rows under 5 s; a 16-day recompute under 1 s. */
class SciencePerformanceTest {

    @Test
    fun `60 days plus 200,000 hr_live rows under 5 s, 16 days under 1 s`() {
        val f = ScienceFixture()
        f.history(60, temp = true)
        // One in-band value a day so the live-support path runs, and about 3,300 live rows a day around it.
        val samples = f.extra.base.samples
        var live = 0
        for (k in 0 until 60) {
            val d = f.today.minusDays(k.toLong() + 1)
            f.plant("hr", d, 15 * 60, 97.0)
            var sec = 0
            while (sec < 3334 && live < 200_000) {
                val t = "%sT%02d:%02d:%02dZ".format(d, 14 + sec / 3600, (sec / 60) % 60, sec % 60)
                samples[Triple(f.device, "hr_live", t)] = StoredSample("hr_live", t, 1, 60.0 + sec % 7, 0)
                sec++
                live++
            }
        }
        assertEquals(200_000, samples.keys.count { it.second == "hr_live" })

        val t0 = System.nanoTime()
        val rep = f.recompute(0)
        val full = (System.nanoTime() - t0) / 1_000_000
        assertEquals(61, rep.days)
        assertTrue(full < 5_000, "full recompute took $full ms")

        val t1 = System.nanoTime()
        f.recompute(16)
        val short = (System.nanoTime() - t1) / 1_000_000
        assertTrue(short < 1_000, "16-day recompute took $short ms")

        // The live rows never become metrics.
        assertTrue(f.science.nightlyRows.values.none { it.metric.contains("live") })
        assertEquals(MetricStatus.OK.key, f.nightly(Metrics.RHR, f.today.minusDays(1))!!.status)
    }
}
