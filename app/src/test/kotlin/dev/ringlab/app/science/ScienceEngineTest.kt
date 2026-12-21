package dev.ringlab.app.science

import dev.ringlab.app.data.MemoryScienceStore
import dev.ringlab.app.data.RingExtraReader
import dev.ringlab.app.data.RingStoreReader
import dev.ringlab.app.data.ScienceStore
import dev.ringlab.app.data.StoredSample
import dev.ringlab.app.MemoryExtraStore
import dev.ringlab.core.science.AgreementCalc
import dev.ringlab.core.science.Algo
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.Gates
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.TagNames
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The engine over MemoryScienceStore + MemoryExtraStore with synthetic days. */
class ScienceEngineTest {

    private inline fun <reified T> throwing(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> throw AssertionError("store call ${m.name}") } as T

    @Test
    fun `constructing the engine over throwing doubles performs no store call`() {
        val engine = ScienceEngine(throwing<RingStoreReader>(), throwing<RingExtraReader>(), throwing<ScienceStore>()) { throw AssertionError("clock") }
        // The first method call does reach the store (so the doubles really throw).
        assertFailsWith<AssertionError> { engine.hasTemperature(1) }
    }

    @Test
    fun `every derived row is ring_reported_unverified and none is app_computed`() {
        val f = ScienceFixture()
        f.history(20, temp = true)
        f.engine.setProfile(UserProfile(true, 1988, 180, 78.5))
        f.recompute()
        assertTrue(f.science.nightlyRows.isNotEmpty())
        assertTrue(f.science.nightlyRows.values.none { it.provenance == Provenance.APP_COMPUTED.key })
        assertTrue(f.science.nightlyRows.values.all { it.provenance == Provenance.RING_REPORTED.key })
        val night = f.engine.night(f.device, f.today.minusDays(2))
        for (v in listOfNotNull(night.window, night.asleep, night.rhr, night.temp)) assertEquals(Provenance.RING_REPORTED, v.provenance)
    }

    @Test
    fun `recompute is idempotent`() {
        val f = ScienceFixture()
        f.history(25, temp = true)
        f.engine.setTag(f.today.minusDays(4), TagNames.ALCOHOL, 2.0, null)
        f.recompute()
        fun snapshot() = listOf(f.science.nightlyRows.toMap(), f.science.baselineRows.toMap(), f.science.gapRows.toMap(),
            f.science.gateRows.toMap(), f.science.tagEntries.toMap(), f.science.epochRows.toList(), f.science.calibrationRows.toList())
        val first = snapshot()
        f.recompute()
        assertEquals(first, snapshot())
        f.recompute(16)
        assertEquals(first, snapshot())
    }

    @Test
    fun `substituted and synthetic values never reach nightly metrics, baselines or comparisons`() {
        val f = ScienceFixture()
        f.history(20)
        val x = f.today.minusDays(5)
        // A night of 97s (the high fallback band) and vendor HRV / stress / SpO2 rows everywhere.
        for (m in -60 until 7 * 60 step 5) f.plant("hr", x, m, 97.0)
        for (k in 0 until 20) {
            val d = f.today.minusDays(k.toLong())
            f.plant("hrv", d, 120, 45.0, 1800)
            f.plant("stress", d, 120, 30.0, 1800)
            f.plant("spo2", d, 120, 98.0, 1800)
        }
        // A chest strap entry on every night, including the 97 night.
        for (k in 0 until 20) f.engine.addReference("Polar H10", "chest_strap", Metrics.RHR, f.today.minusDays(k.toLong()), "night", 54.0)
        f.recompute()

        val rhrX = f.nightly(Metrics.RHR, x)!!
        assertEquals(MetricStatus.INSUFFICIENT.key, rhrX.status)
        assertNull(rhrX.value)
        assertEquals(Provenance.LIKELY_SUBSTITUTED, f.tagOf("hr", x, 120).provenance)
        assertTrue(f.science.nightlyRows.values.filter { it.metric == Metrics.RHR }.all { (it.value ?: 0.0) < 60.0 })
        assertTrue(f.science.baselineRows.values.filter { it.metric == Metrics.RHR }.all { (it.median ?: 0.0) < 60.0 })
        assertTrue(f.science.nightlyRows.values.none { it.metric.contains("hrv") || it.metric.contains("stress") || it.metric.contains("spo2") })
        val v = f.engine.validations(f.device).single { it.metric == Metrics.RHR }
        val okNights = f.science.nightlyRows.values.count { it.metric == Metrics.RHR && it.status == MetricStatus.OK.key }
        assertEquals(okNights, v.n, "the 97 night is not paired")
        assertTrue(f.engine.day(f.device, x).hrFlagged >= 84)
    }

    @Test
    fun `a gap night is stored as no_data and shown as a gap, never as awake`() {
        val f = ScienceFixture()
        f.history(20)
        val x = f.today.minusDays(6)
        f.removeSamples("hr", f.utc(x, -120), f.utc(x, 8 * 60))
        f.removeVendor(x)
        f.recompute()
        val nightRows = f.science.nightlyOn(f.device, x.toString()).filter { it.metric in ScienceEngine.NIGHT_METRICS }
        assertEquals(listOf(Metrics.SLEEP_TIB), nightRows.map { it.metric })
        assertEquals(MetricStatus.NO_DATA.key, nightRows.single().status)
        val report = f.engine.night(f.device, x)
        assertFalse(report.hasData)
        assertTrue(report.flag == NightFlag.NO_DATA || report.flag == NightFlag.LEARNING)
        assertTrue(report.gapsText.isNotEmpty())
        val nights = f.engine.nights(f.device, f.today, 10)
        assertEquals(10, nights.size)
        assertEquals((0 until 10).map { f.today.minusDays(it.toLong()) }, nights.map { it.day })
        assertFalse(nights.single { it.day == x }.hasData)

        // Data that comes back later replaces the gap; a stale window is never left behind when it goes again.
        f.plantDay(x.minusDays(1))
        f.plantDay(x)
        f.recompute()
        assertEquals(MetricStatus.OK.key, f.nightly(Metrics.SLEEP_TIB, x)!!.status)
        f.removeSamples("hr", f.utc(x, -120), f.utc(x, 8 * 60))
        f.removeVendor(x)
        f.recompute()
        assertTrue(f.science.nightlyOn(f.device, x.toString()).filter { it.metric in ScienceEngine.NIGHT_METRICS }.all { it.status == MetricStatus.NO_DATA.key })
    }

    @Test
    fun `temperature rows only for an R09 hardware string`() {
        val r12 = ScienceFixture(hardware = "RT12_V2.1")
        r12.history(20, temp = true)
        r12.recompute()
        assertFalse(r12.engine.hasTemperature(r12.device))
        assertTrue(r12.science.nightlyRows.values.none { it.metric == Metrics.TEMP })
        assertNull(r12.engine.night(r12.device, r12.today.minusDays(1)).temp)
        assertNull(r12.engine.change(r12.device, Metrics.TEMP, r12.today))
        assertFalse(r12.engine.gates(r12.device).single { it.gate == Gates.TEMP_DEVIATION }.passed)

        val r09 = ScienceFixture(hardware = "R09_V3")
        r09.history(20, temp = true)
        r09.recompute()
        assertTrue(r09.engine.hasTemperature(r09.device))
        val t = r09.nightly(Metrics.TEMP, r09.today.minusDays(1))!!
        assertEquals(MetricStatus.OK.key, t.status)
        assertEquals(Grade.C.key, t.grade, "grade C until the temperature_validated gate passes")
        assertNotNull(r09.engine.night(r09.device, r09.today.minusDays(1)).temp)
    }

    @Test
    fun `a firmware change written with the kind constant adds an epoch and resets the baseline, other kinds do nothing`() {
        val f = ScienceFixture()
        f.history(30)
        f.extra.recordDeviceInfo(f.device, f.utc(f.today.minusDays(29), 600), ScienceStore.KIND_FW, "R09_3.00.10", null)
        f.extra.recordDeviceInfo(f.device, f.utc(f.today.minusDays(10), 600), "firmware", "something else", null)
        f.recompute()
        assertTrue(f.science.epochs(f.device).isEmpty(), "rows of kind 'firmware' and an unchanged dis_fw do nothing")
        assertEquals(BaselineState.ESTABLISHED.name, f.baseline(Metrics.RHR, f.today)!!.state)

        f.extra.recordDeviceInfo(f.device, f.utc(f.today.minusDays(10), 600), ScienceStore.KIND_FW, "R09_3.00.11", null)
        f.recompute()
        val epochs = f.science.epochs(f.device)
        assertEquals(listOf(f.today.minusDays(10).toString()), epochs.map { it.startDay })
        assertEquals(ScienceEngine.REASON_FIRMWARE, epochs.single().reason)
        val b = f.baseline(Metrics.RHR, f.today)!!
        assertEquals(BaselineState.NONE.name, b.state)
        assertEquals(10, b.n)
        assertEquals(f.today.minusDays(10).toString(), b.epochStart)
    }

    @Test
    fun `a tag keeps its night out of the baseline and removing it brings the night back`() {
        val f = ScienceFixture()
        f.history(20)
        f.recompute()
        val n0 = f.baseline(Metrics.RHR, f.today)!!.n
        f.engine.setTag(f.today.minusDays(5), TagNames.ALCOHOL, 3.0, "party")
        assertEquals(n0 - 1, f.baseline(Metrics.RHR, f.today)!!.n)
        assertEquals(n0 - 1, f.baseline(Metrics.SLEEP_TIB, f.today)!!.n, "the same exclusion set for every metric")
        assertEquals(listOf(TagNames.ALCOHOL to 3.0), f.engine.tagsOn(f.today.minusDays(5)))
        f.engine.setTag(f.today.minusDays(5), TagNames.LATE_MEAL, null, null)
        assertEquals(n0 - 1, f.baseline(Metrics.RHR, f.today)!!.n, "late meal does not exclude")
        f.engine.removeTag(f.today.minusDays(5), TagNames.ALCOHOL)
        assertEquals(n0, f.baseline(Metrics.RHR, f.today)!!.n)
        assertFailsWith<IllegalArgumentException> { f.engine.setTag(f.today, "fever", null, null) }
    }

    @Test
    fun `a random 45 planted 20 minutes into a vendor session never reaches the nightly median or p10`() {
        val f = ScienceFixture()
        f.history(20)
        val x = f.today.minusDays(3)
        val y = f.today.minusDays(6)
        f.plant("hr", x, -30, 45.0)          // 23:30, session start 23:10 + 20 min
        f.plant("hr", y, 40, 47.0)           // 00:40, session start + 90 min, neighbours 52..56 in the sleep state
        f.recompute()
        val clean = f.detail(Metrics.RHR, f.today.minusDays(4)).int("n")!!
        assertEquals(Provenance.LIKELY_SUBSTITUTED, f.tagOf("hr", x, -30).provenance)
        assertEquals(Grade.X, f.tagOf("hr", x, -30).grade)
        assertEquals(clean - 1, f.detail(Metrics.RHR, x).int("n"), "the 45 is left out")
        val rhrX = f.nightly(Metrics.RHR, x)!!
        assertEquals(54.0, rhrX.value)
        assertTrue(rhrX.value2!! >= 52.0)

        val kept = f.tagOf("hr", y, 40)
        assertEquals(Provenance.RING_REPORTED, kept.provenance)
        assertEquals(Grade.C, kept.grade)
        assertNotNull(kept.reason)
        assertEquals(clean, f.detail(Metrics.RHR, y).int("n"))
    }

    @Test
    fun `an in-band value with live support is kept, the same value without it is flagged`() {
        val f = ScienceFixture()
        f.history(5)
        val x = f.today.minusDays(2)
        f.plant("hr", x, 15 * 60, 47.0)
        f.plant("hr", x, 16 * 60, 47.0 + 0.0)
        for ((i, s) in listOf("14:58:30", "14:59:30", "15:00:30", "15:01:30").withIndex()) {
            f.science.plant(f.device, "hr_live", "${x}T${s}Z", listOf(46.0, 47.0, 48.0, 47.0)[i], durationS = 1)
        }
        f.recompute()
        val live = f.tagOf("hr", x, 15 * 60)
        assertEquals(Provenance.RING_REPORTED, live.provenance)
        assertEquals(Grade.C, live.grade)
        assertEquals(Provenance.LIKELY_SUBSTITUTED, f.tagOf("hr", x, 16 * 60).provenance)
        assertEquals(Algo.SCREEN, f.science.provAlgo(f.device, "hr", f.utc(x, 15 * 60)))
    }

    @Test
    fun `the engine reads hr_live only through liveHrAround`() {
        val base = MemoryScienceStore(MemoryExtraStore())
        var liveCalls = 0
        val guard = object : ScienceStore by base {
            override fun samples(deviceId: Long, loUtc: String, hiUtc: String, metrics: Set<String>): List<StoredSample> {
                check("hr_live" !in metrics) { "hr_live read by span" }
                check(metrics.size == 1) { "one metric per read" }
                return base.samples(deviceId, loUtc, hiUtc, metrics)
            }
            override fun liveHrAround(deviceId: Long, centresUtc: List<String>, windowMin: Int): List<StoredSample> {
                liveCalls++
                return base.liveHrAround(deviceId, centresUtc, windowMin)
            }
        }
        val f = ScienceFixture(science = base)
        f.history(10)
        f.plant("hr", f.today.minusDays(1), 15 * 60, 97.0)
        val d = f.today.minusDays(1)
        for (s in 0 until 600) base.plant(f.device, "hr_live", "%sT14:%02d:%02dZ".format(d, 55 + s / 60 % 5, s % 60), 70.0 + s % 3, durationS = 1)
        val engine = ScienceEngine(f.extra, f.extra, guard) { f.clock }
        engine.recompute(f.device, f.today, f.zone, 0)
        engine.night(f.device, f.today)
        engine.day(f.device, f.today)
        assertTrue(liveCalls >= 1)
    }

    @Test
    fun `incomplete days and today are stored INSUFFICIENT and stay out of the steps baseline and the 7-day mean`() {
        val f = ScienceFixture()
        f.history(20)
        val x = f.today.minusDays(4)
        f.removeSamples("hr", f.utc(x, 12 * 60), f.utc(x, 15 * 60))   // 3 h without data in the daytime
        f.recompute()
        val rx = f.nightly(Metrics.STEPS, x)!!
        assertEquals(MetricStatus.INSUFFICIENT.key, rx.status)
        assertTrue(rx.reason!!.contains("without data"))
        assertEquals(1620.0, rx.value, "the count is kept as a lower bound")
        val rt = f.nightly(Metrics.STEPS, f.today)!!
        assertEquals(MetricStatus.INSUFFICIENT.key, rt.status)
        assertTrue(f.engine.day(f.device, f.today).soFar)
        assertFalse(f.engine.day(f.device, x).soFar)
        assertEquals(3.0, f.engine.day(f.device, x).gapHoursDaytime, 0.01)

        val okBefore = f.science.nightlyRows.values.count { it.metric == Metrics.STEPS && it.status == MetricStatus.OK.key && it.day < f.today.toString() }
        assertEquals(18, okBefore)
        assertEquals(okBefore, f.baseline(Metrics.STEPS, f.today)!!.n)
        assertEquals(5, f.engine.change(f.device, Metrics.STEPS, f.today)!!.nightsInMean, "today and the gappy day are not in the mean")
        assertEquals(6, f.engine.change(f.device, Metrics.STEPS, f.today.minusDays(1))!!.nightsInMean)
    }

    @Test
    fun `an illness tag keeps the following nights out until values settle and those nights are ANNOTATED`() {
        val f = ScienceFixture()
        val x = f.today.minusDays(8)
        val sick = setOf(x.plusDays(1), x.plusDays(2), x.plusDays(3))
        f.history(45) { if (it in sick) 8.0 else 0.0 }
        f.recompute()
        f.engine.setTag(x, TagNames.ILLNESS, null, null)
        for (d in listOf(x) + sick) {
            val n = f.engine.night(f.device, d)
            assertEquals(NightFlag.ANNOTATED, n.flag, "night $d")
            assertTrue(n.flagDetail["annotation"]!!.contains("illness"))
        }
        val after = f.engine.night(f.device, x.plusDays(4))
        assertEquals(NightFlag.GREEN, after.flag)
        // The sick nights are not in the baseline: 45 nights, minus today's own, minus the tagged and 3 carried nights.
        val b = f.baseline(Metrics.RHR, f.today)!!
        assertEquals(54.0, b.median)
        val all = f.science.nightlyRows.values.count { it.metric == Metrics.RHR && it.status == MetricStatus.OK.key && it.day < f.today.toString() }
        assertEquals(all - 4, b.n)
        assertEquals(0, f.engine.flagStats(f.device).flagged)
    }

    @Test
    fun `a grade C night never produces a yellow or red flag, a grade B one does`() {
        val f = ScienceFixture()
        f.history(40)
        val x = f.today.minusDays(3)
        f.replaceNight(x, 10.0, every = 3)          // coverage 1/3: grade C
        f.replaceNight(x.plusDays(1), 10.0, every = 3)
        f.recompute()
        for (d in listOf(x, x.plusDays(1))) {
            val r = f.nightly(Metrics.RHR, d)!!
            assertEquals(MetricStatus.OK.key, r.status)
            assertEquals(Grade.C.key, r.grade)
            assertEquals(NightFlag.NO_DATA, f.engine.night(f.device, d).flag)
        }
        assertEquals(0, f.engine.flagStats(f.device).flagged)

        // Control: the same rise on two grade B nights is yellow, then red.
        f.replaceNight(x, 10.0)
        f.replaceNight(x.plusDays(1), 10.0)
        f.recompute()
        assertEquals(NightFlag.YELLOW, f.engine.night(f.device, x).flag)
        assertEquals(NightFlag.RED, f.engine.night(f.device, x.plusDays(1)).flag)
        f.engine.setTag(x, TagNames.HARD_TRAINING, null, null)
        val stats = f.engine.flagStats(f.device)
        assertEquals(2, stats.flagged)
        assertEquals(2, stats.flaggedWithTag)
    }

    @Test
    fun `counted walks give a calibration, calibrated steps and grade B when the paces agree`() {
        val f = ScienceFixture()
        f.history(10)
        f.recompute()
        val rejected = f.engine.addCountedWalk(f.device, "slow", 199, 1000, 1210, 1, 1)
        assertFalse(rejected.accepted)
        assertEquals("too short: count at least 200 steps", rejected.reason)
        for (pace in listOf("slow", "normal", "brisk")) f.engine.addCountedWalk(f.device, pace, 200, 1000, 1210, 1, 1)
        val cal = f.engine.stepCalibration(f.device)
        assertTrue(cal.calibrated)
        assertTrue(cal.pacesAgree)
        assertEquals(1.05, cal.ratio!!, 1e-9)
        assertEquals(4, f.science.calibrations(f.device, ScienceEngine.KIND_WALK).size, "rejected walks are kept too")
        assertTrue(f.science.calibrations(f.device, ScienceEngine.KIND_RATIO).isNotEmpty())
        val r = f.nightly(Metrics.STEPS, f.today.minusDays(2))!!
        assertEquals(1620.0, r.value)
        assertEquals(Math.round(1620 / 1.05).toDouble(), r.value2)
        assertEquals(Grade.B.key, r.grade)
        assertTrue(f.engine.gates(f.device).single { it.gate == Gates.STEPS_CALIBRATED }.passed)
    }

    @Test
    fun `steps stay grade C when the paces disagree`() {
        val f = ScienceFixture()
        f.history(10)
        f.recompute()
        f.engine.addCountedWalk(f.device, "slow", 200, 0, 210, 1, 1)
        f.engine.addCountedWalk(f.device, "normal", 200, 0, 210, 1, 1)
        val w = f.engine.addCountedWalk(f.device, "brisk", 200, 0, 240, 1, 1)
        assertTrue(w.accepted)
        assertTrue(w.calibration.calibrated)
        assertFalse(w.calibration.pacesAgree)
        val r = f.nightly(Metrics.STEPS, f.today.minusDays(2))!!
        assertEquals(Grade.C.key, r.grade)
        assertNotNull(r.value2)
        assertTrue(r.reason!!.contains("paces disagree"))
        assertFalse(f.engine.gates(f.device).single { it.gate == Gates.STEPS_CALIBRATED }.passed)
    }

    @Test
    fun `reference pairs give a validation with the right label`() {
        val f = ScienceFixture()
        f.history(12)
        f.recompute()
        for (k in 1..8) {
            val d = f.today.minusDays(k.toLong())
            assertTrue(f.engine.addReference("Polar H10", "chest_strap", Metrics.RHR, d, "night", 53.0 + (k % 3)))
            f.engine.addReference("Garmin Venu", "garmin", Metrics.RHR, d, "night", 56.0 + (k % 2))
            f.engine.addReference("Polar H10", "chest_strap", Metrics.SLEEP_ONSET, d, "night", -40.0 - k)
        }
        assertFalse(f.engine.addReference("Polar H10", "chest_strap", Metrics.RHR, f.today.minusDays(1), "night", 54.0), "an update, not new")
        val v = f.engine.validations(f.device)
        val polar = v.single { it.referenceDevice == "Polar H10" && it.metric == Metrics.RHR }
        assertTrue(polar.isAccuracy)
        assertEquals(8, polar.n)
        assertTrue(polar.fewPairs)
        assertNull(polar.accepted)
        assertFalse(v.single { it.referenceDevice == "Garmin Venu" }.isAccuracy, "a Garmin is a peer: consistency")
        assertFalse(v.single { it.metric == Metrics.SLEEP_ONSET }.isAccuracy, "a chest strap is no referee for sleep onset")
        val badge = f.engine.night(f.device, f.today.minusDays(1)).rhr!!.validation
        assertNotNull(badge)
        assertTrue(badge.isAccuracy)
        assertEquals(listOf("Garmin Venu", "Polar H10"), f.engine.references())
        assertFailsWith<IllegalArgumentException> { f.engine.addReference("X", "doctor", Metrics.RHR, f.today, "night", 50.0) }
        assertFailsWith<IllegalArgumentException> { f.engine.addReference("X", "other", "blood_pressure", f.today, "night", 50.0) }
    }

    @Test
    fun `temperature stays grade C with a logger comparison of 7 nights and wide limits, grade B after a narrow one`() {
        val wide = ScienceFixture()
        wide.history(20, temp = true)
        wide.recompute()
        val swings = listOf(1.0, -1.0, 0.8, -0.6, 1.2, -1.1, 0.3)
        for ((i, s) in swings.withIndex()) wide.engine.addReference("Logger", "logger", Metrics.TEMP, wide.today.minusDays(i + 1L), "night", 33.0 + s)
        val v = wide.engine.validations(wide.device).single { it.metric == Metrics.TEMP }
        assertEquals(7, v.n)
        assertEquals(false, v.accepted)
        assertFalse(wide.engine.gates(wide.device).single { it.gate == Gates.TEMP_VALIDATED }.passed)
        assertEquals(Grade.C.key, wide.nightly(Metrics.TEMP, wide.today.minusDays(1))!!.grade)

        // Acceptance needs a logger that varied and a ring that follows it (fine region, reported >= 37.0)
        val narrow = ScienceFixture()
        narrow.history(20)
        val shifts = listOf(0.3, -0.2, 0.1, -0.3, 0.4, 0.0, -0.1)
        for (k in 0 until 20) {
            val sh = if (k in 1..7) shifts[k - 1] else 0.0
            narrow.plantTemp(narrow.today.minusDays(k.toLong()), 37.2 + sh, 37.2 + sh)
        }
        narrow.recompute()
        val noise = listOf(0.03, -0.02, 0.01, -0.03, 0.02, -0.01, 0.0)
        for ((i, sh) in shifts.withIndex()) narrow.engine.addReference("Logger", "logger", Metrics.TEMP, narrow.today.minusDays(i + 1L), "night", 33.0 + sh + noise[i])
        assertEquals(true, narrow.engine.validations(narrow.device).single().accepted)
        assertTrue(narrow.engine.gates(narrow.device).single { it.gate == Gates.TEMP_VALIDATED }.passed)
        assertEquals(Grade.B.key, narrow.nightly(Metrics.TEMP, narrow.today.minusDays(1))!!.grade)
        narrow.recompute()
        assertEquals(Grade.B.key, narrow.nightly(Metrics.TEMP, narrow.today.minusDays(1))!!.grade, "a recompute keeps the gate's grade")
    }

    @Test
    fun `a constant ring against a quiet logger is not accepted however narrow the limits`() {
        val f = ScienceFixture()
        f.history(20, temp = true)
        f.recompute()
        val small = listOf(0.05, -0.05, 0.02, -0.03, 0.04, -0.01, 0.0)
        for ((i, s) in small.withIndex()) f.engine.addReference("Logger", "logger", Metrics.TEMP, f.today.minusDays(i + 1L), "night", 33.0 + s)
        val v = f.engine.validations(f.device).single()
        assertEquals(false, v.accepted)
        assertEquals(AgreementCalc.R_TEMP_FLAT, v.note)
        val g = f.engine.gates(f.device).single { it.gate == Gates.TEMP_VALIDATED }
        assertFalse(g.passed)
        assertTrue(g.have.contains(AgreementCalc.R_TEMP_FLAT), g.have)
        assertEquals(Grade.C.key, f.nightly(Metrics.TEMP, f.today.minusDays(1))!!.grade)
    }

    @Test
    fun `a fingerprint change triggers a full recompute`() {
        val f = ScienceFixture()
        f.history(40)
        val first = f.engine.recomputeIfStale(f.device, f.today, f.zone)
        assertNotNull(first)
        assertEquals(40, first.days)
        assertEquals(Algo.FINGERPRINT, f.science.meta(ScienceEngine.META_ALGO))
        assertNull(f.engine.recomputeIfStale(f.device, f.today, f.zone))
        assertEquals(Algo.FINGERPRINT, f.science.meta(f.engine.algoKey(f.device)))
        f.science.setMeta(f.engine.algoKey(f.device), "vs0+gp1")
        val again = f.engine.recomputeIfStale(f.device, f.today, f.zone)
        assertNotNull(again)
        assertEquals(40, again.days)
        assertEquals(40, again.nights)
    }

    @Test
    fun `a baseline reset adds an epoch and the usual is learned again`() {
        val f = ScienceFixture()
        f.history(30)
        f.recompute()
        f.engine.resetBaseline(f.device, f.today.minusDays(2), "finger changed")
        assertEquals("finger changed", f.science.epochs(f.device).single().reason)
        val b = f.baseline(Metrics.RHR, f.today)!!
        assertEquals(BaselineState.NONE.name, b.state)
        assertEquals(2, b.n)
        assertNotEquals(BaselineState.NONE.name, f.baseline(Metrics.RHR, f.today.minusDays(3))!!.state, "old nights are kept")
    }

    @Test
    fun `energy follows the step status and the profile stays local`() {
        val f = ScienceFixture()
        f.history(5)
        f.recompute()
        assertEquals(MetricStatus.NO_DATA.key, f.nightly(Metrics.ENERGY, f.today.minusDays(1))!!.status)
        val p = UserProfile(false, 1990, 165, 60.0)
        f.engine.setProfile(p)
        assertEquals(p, f.engine.profile())
        assertEquals("sex=f;birth=1990;cm=165;kg=60.0", f.science.meta(ScienceEngine.META_PROFILE))
        val ok = f.nightly(Metrics.ENERGY, f.today.minusDays(1))!!
        assertEquals(MetricStatus.OK.key, ok.status)
        assertNotNull(ok.value)
        assertEquals(Grade.C.key, ok.grade)
        val so = f.nightly(Metrics.ENERGY, f.today)!!
        assertEquals(MetricStatus.INSUFFICIENT.key, so.status)
        assertNull(so.value, "no total for an unfinished day")
        assertNotNull(so.value2)
    }

    @Test
    fun `HRV and breathing are locked and nothing is written for them`() {
        val f = ScienceFixture()
        f.history(5)
        f.recompute()
        val n = f.engine.night(f.device, f.today.minusDays(1))
        assertEquals(MetricStatus.LOCKED, n.hrv.status)
        assertEquals(MetricStatus.LOCKED, n.breathing.status)
        assertEquals(ScienceEngine.LOCKED_REASON, n.hrv.reason)
        assertTrue(f.science.nightlyRows.values.none { it.metric == Metrics.LN_RMSSD || it.metric == Metrics.BREATHING })
        assertNull(f.engine.change(f.device, Metrics.LN_RMSSD, f.today))
        assertFalse(f.engine.gates(f.device).single { it.gate == Gates.RAW_25HZ }.passed)
    }

    @Test
    fun `tag effects compare against nights outside the exclusion set`() {
        val f = ScienceFixture()
        val alcohol = (3..13).map { f.today.minusDays(it * 3L) }.toSet()   // 11 tagged nights: the minimum is 10
        val ill = f.today.minusDays(2)
        f.history(40) { if (it in alcohol) 3.0 else if (it == ill.plusDays(1)) 9.0 else 0.0 }
        f.recompute()
        for (d in alcohol) f.engine.setTag(d, TagNames.ALCOHOL, 2.0, null)
        f.engine.setTag(ill, TagNames.ILLNESS, null, null)
        val e = f.engine.tagEffects(f.device).single { it.tag == TagNames.ALCOHOL && it.metric == Metrics.RHR }
        assertEquals(11, e.tagged)
        assertEquals(3.0, e.diff!!, 1e-9, "the comparison holds no illness or carry-over night")
        assertTrue(e.reportable)
        val okNights = f.science.nightlyRows.values.count { it.metric == Metrics.RHR && it.status == MetricStatus.OK.key }
        assertTrue(e.untagged <= okNights - 11 - 2)
        val again = f.engine.tagEffects(f.device).single { it.tag == TagNames.ALCOHOL && it.metric == Metrics.RHR }
        assertEquals(e, again, "deterministic with the fixed seed")
    }

    @Test
    fun `the capture check of the 1 Hz raw stream does not pass`() {
        val f = ScienceFixture()
        f.history(2)
        val rows = (0 until 400).map { i ->
            dev.ringlab.app.sensors.RawRow("%sT10:%02d:%02d.000Z".format(f.today, i / 60, i % 60), i * 1000L, "ppg", "", mapOf("raw" to 1000 + i))
        }
        f.science.addRawSamples(f.device, rows)
        val c = f.engine.captureCheck(f.device)
        assertEquals(1, c.sessions)
        assertFalse(c.passed)
        assertEquals(1.0, c.rateHz!!, 0.01)
        assertTrue(c.verdict.contains("too slow for beat timing"))
        f.recompute()
        assertFalse(f.engine.gates(f.device).single { it.gate == Gates.RAW_25HZ }.passed)
        assertEquals(ScienceEngine.VERDICT_NO_CAPTURE, ScienceFixture().engine.captureCheck(1).verdict)
    }

    @Test
    fun `day statistics use usable values only and timing needs enough nights`() {
        val f = ScienceFixture()
        f.history(20)
        val x = f.today.minusDays(1)
        f.plant("hr", x, 15 * 60, 99.0)
        f.plant("hr", x, 15 * 60 + 5, 230.0)
        f.recompute()
        val d = f.engine.day(f.device, x)
        assertTrue(d.hrFlagged >= 2)
        assertEquals(72.0, d.hrMax)
        assertEquals(52.0, d.hrMin)
        val t = f.engine.timing(f.device, f.today)
        assertEquals(20, t.nights)
        assertNotNull(t.sri)
        assertEquals(100.0, t.sri!!, 1e-9)
        assertEquals(180.0, t.midSleepMin!!, 1e-9)
        assertEquals(0.0, t.socialJetlagMin!!, 1e-9)
        f.engine.setFreeWeekdays(setOf(5, 6))
        assertEquals("5,6", f.science.meta(ScienceEngine.META_FREE_DAYS))
        val short = ScienceFixture()
        short.history(5)
        short.recompute()
        val ts = short.engine.timing(short.device, short.today)
        assertNull(ts.midSleepMin)
        assertNull(ts.sri)
    }

    @Test
    fun `experimental toggles are stored only by an explicit call`() {
        val f = ScienceFixture()
        assertFalse(f.engine.experimental("breathing_rate"))
        f.engine.setExperimental("breathing_rate", true)
        assertTrue(f.engine.experimental("breathing_rate"))
        assertEquals("1", f.science.meta("exp_breathing_rate"))
        f.engine.setExperimental("breathing_rate", false)
        assertFalse(f.engine.experimental("breathing_rate"))
        assertFailsWith<IllegalArgumentException> { f.engine.setExperimental("stress", true) }
    }

    @Test
    fun `local time comes from each row's own offset`() {
        val f = ScienceFixture(offsetMin = 60)
        f.history(16)
        f.recompute()
        val r = f.nightly(Metrics.SLEEP_ONSET, f.today.minusDays(1))!!
        assertEquals(-50.0, r.value, "23:10 local, not 22:10")
        assertEquals("23:10", f.engine.night(f.device, f.today.minusDays(1)).window!!.detail["onset"])
        assertEquals(MetricStatus.OK.key, f.nightly(Metrics.STEPS, f.today.minusDays(1))!!.status)
        assertEquals(1620.0, f.nightly(Metrics.STEPS, f.today.minusDays(1))!!.value)
    }

    /**
     * A night whose only window is the ring's own session (no app still block: every night hour moving) stays
     * visible as grade C, but none of its night metrics enters a baseline, the gate counts, a flag or the timing figures.
     * Compared with the same history where those nights have no data at all, every figure is the same.
     */
    @Test
    fun `vendor-only nights are shown but raise no baseline n, give no flag and are not in the mid-sleep mean`() {
        val vendorNights = listOf(3L, 5L, 8L, 11L)
        fun build(vendorOnly: Boolean): ScienceFixture {
            val f = ScienceFixture()
            f.history(30, temp = true)
            for (k in vendorNights) {
                val w = f.today.minusDays(k)
                f.removeVendor(w)
                if (vendorOnly) {
                    // moving all night (no still block), the ring's session two hours later than the usual window
                    for (m in -60 until 7 * 60 step 60) f.plant("steps", w, m, 400.0, durationS = 3600)
                    f.plantVendor(w, startMin = 70, endMin = 8 * 60 + 50)
                } else {
                    f.removeSamples("hr", f.utc(w, -60), f.utc(w, 7 * 60))
                    f.removeSamples("skin_temp_c", f.utc(w, -60), f.utc(w, 7 * 60))
                }
            }
            f.recompute()
            return f
        }
        val a = build(vendorOnly = true)
        val b = build(vendorOnly = false)
        for (k in vendorNights) {
            val w = a.today.minusDays(k)
            val tib = a.nightly(Metrics.SLEEP_TIB, w)!!
            assertEquals("vendor_only", a.detail(Metrics.SLEEP_TIB, w)["source"], "night $w")
            assertEquals(MetricStatus.OK.key, tib.status, "kept visible")
            assertEquals(Grade.C.key, tib.grade)
            a.nightly(Metrics.RHR, w)?.let { assertFalse(a.detail(Metrics.RHR, w).bool("flagEligible"), "no flag from night $w") }
            val n = a.engine.night(a.device, w)
            assertTrue(n.flag != NightFlag.YELLOW && n.flag != NightFlag.RED && n.flag != NightFlag.GREEN, "night $w flag ${n.flag}")
        }
        assertTrue(vendorNights.any { a.nightly(Metrics.RHR, a.today.minusDays(it))?.status == MetricStatus.OK.key },
            "fixture: the vendor-only windows select resting heart rate samples")
        // Baselines: the same n and median as when those nights had no data at all.
        for (m in listOf(Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.SLEEP_TIB, Metrics.SLEEP_MID, Metrics.RHR, Metrics.TEMP)) {
            val ba = a.baseline(m, a.today)!!
            val bb = b.baseline(m, b.today)!!
            assertEquals(bb.n, ba.n, "baseline n of $m")
            assertEquals(bb.median, ba.median, "baseline median of $m")
        }
        // Gate evidence and timing.
        fun ev(f: ScienceFixture) = FlatJson.decode(f.science.gateRows.values.first { it.gate == Gates.TRENDS }.evidenceJson)
        for (key in listOf("rhrBaselineNights", "flagBaselineNights", "tempBaselineNights", "sleepWindowNights28")) {
            assertEquals(ev(b)[key], ev(a)[key], key)
        }
        val ta = a.engine.timing(a.device, a.today)
        val tb = b.engine.timing(b.device, b.today)
        assertEquals(tb.midSleepMin, ta.midSleepMin, "vendor-only nights are not in the mid-sleep mean")
        assertEquals(tb.nights, ta.nights)
        assertEquals(tb.socialJetlagMin, ta.socialJetlagMin)
    }
}
