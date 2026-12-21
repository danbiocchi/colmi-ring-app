package dev.ringlab.app.science

import dev.ringlab.app.data.BaselineRow
import dev.ringlab.app.data.GateRow
import dev.ringlab.app.data.MemoryScienceStore
import dev.ringlab.app.data.RawStamp
import dev.ringlab.app.data.ScienceStore
import dev.ringlab.app.data.TagUpdate
import dev.ringlab.core.science.Algo
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.ScienceTags
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Engine-side regression checks: tag races, batched writes, walk calibration, gates and flag details. */
class MissedFindingsEngineTest {

    /** A store that, at the engine's tag write, first stores [newValue] at [start] (a sync landing in between). */
    private class RacingStore(val inner: MemoryScienceStore, val device: Long, val start: String, val newValue: Double) : ScienceStore by inner {
        var raced = false
        override fun setValueTags(deviceId: Long, metric: String, updates: List<TagUpdate>, algo: String): Int {
            if (!raced && metric == "hr" && updates.any { it.startUtc == start }) {
                inner.plant(device, "hr", start, newValue)
                raced = true
            }
            return inner.setValueTags(deviceId, metric, updates, algo)
        }
    }

    /** Counts the batched writes and the capture-check scans. */
    private class CountingStore(val inner: MemoryScienceStore) : ScienceStore by inner {
        var single = 0
        var batches = 0
        var rawScans = 0
        override fun putBaseline(row: BaselineRow) { single++; inner.putBaseline(row) }
        override fun putGate(row: GateRow) { single++; inner.putGate(row) }
        override fun putBaselines(rows: List<BaselineRow>) { batches++; inner.putBaselines(rows) }
        override fun putGates(rows: List<GateRow>) { batches++; inner.putGates(rows) }
        override fun rawSessions(deviceId: Long) = inner.rawSessions(deviceId).also { rawScans++ }
        override fun rawStamp(deviceId: Long): RawStamp = inner.rawStamp(deviceId)
    }

    @Test
    fun `a value changed between the engine's read and its tag write keeps the tag the store gave it`() {
        val f = ScienceFixture()
        f.history(10)
        val night = f.today.minusDays(2)
        val start = f.utc(night, 3 * 60)
        // A sleeping 46 under the ring's own sleep record: the contextual screen keeps it, the context-free tag does not.
        f.plant("hr", night, 3 * 60, 46.0)

        // Control: without a race the engine writes its screen tag on this row.
        val control = ScienceFixture()
        control.history(10)
        control.plant("hr", night, 3 * 60, 46.0)
        control.recompute()
        assertEquals(Algo.SCREEN, control.science.provAlgo(control.device, "hr", start))

        val racing = RacingStore(f.science, f.device, start, 47.0)
        val engine = ScienceEngine(f.extra, f.extra, racing) { f.clock }
        engine.recompute(f.device, f.today, f.zone, 0)
        assertTrue(racing.raced)
        val row = f.science.samples(f.device, start, f.utc(night, 3 * 60 + 1), setOf("hr")).single()
        assertEquals(47.0, row.value)
        assertEquals(ScienceTags.initial("hr", 47.0), row.tag, "the new value keeps the tag it was stored with")
        assertNull(f.science.provAlgo(f.device, "hr", start), "no screen tag was written onto the new value")
    }

    @Test
    fun `baselines and gates are written in one batch each and the capture check is cached on the raw stamp`() {
        val f = ScienceFixture()
        f.history(20)
        val counting = CountingStore(f.science)
        val engine = ScienceEngine(f.extra, f.extra, counting) { f.clock }
        engine.recompute(f.device, f.today, f.zone, 0)
        assertEquals(0, counting.single, "no row-by-row baseline or gate writes")
        assertTrue(counting.batches >= 2)
        assertTrue(f.science.baselineRows.isNotEmpty() && f.science.gateRows.isNotEmpty())

        val scans = counting.rawScans
        engine.captureCheck(f.device)
        engine.captureCheck(f.device)
        assertEquals(scans, counting.rawScans, "unchanged raw rows: the cached check is used")
        f.science.addRawSamples(f.device, listOf(dev.ringlab.app.sensors.RawRow("2026-12-05T10:00:00.000Z", 0L, "ppg", "", emptyMap())))
        engine.captureCheck(f.device)
        assertEquals(scans + 1, counting.rawScans, "a new raw row invalidates the cache")
    }

    @Test
    fun `a walk with a ring total older than five seconds is stored with its ages and never calibrates`() {
        val f = ScienceFixture()
        val stale = f.engine.addCountedWalk(f.device, "normal", 200, 1000, 1200, beforeAgeS = 2, afterAgeS = 9)
        assertFalse(stale.accepted)
        assertEquals(ScienceEngine.REASON_WALK_STALE, stale.reason)
        val row = f.science.calibrationRows.last { it.kind == ScienceEngine.KIND_WALK }
        val j = FlatJson.decode(row.payloadJson)
        assertEquals("2", j["beforeAgeS"]); assertEquals("9", j["afterAgeS"]); assertEquals("false", j["typed"])
        assertFalse(row.active)
        for (pace in listOf("slow", "normal", "brisk")) f.engine.addCountedWalk(f.device, pace, 200, 1000, 1200, beforeAgeS = 9, afterAgeS = 1)
        assertFalse(f.engine.stepCalibration(f.device).calibrated, "stale walks never calibrate")

        val typed = f.engine.addCountedWalk(f.device, "normal", 200, 1000, 1200)
        assertFalse(typed.accepted, "typed totals have no freshness evidence")
        assertEquals(ScienceEngine.REASON_WALK_TYPED, typed.reason)
        val typedRow = f.science.calibrationRows.last { it.kind == ScienceEngine.KIND_WALK }
        assertEquals("true", FlatJson.decode(typedRow.payloadJson)["typed"])
        assertFalse(typedRow.active, "kept for the record, never used")
    }

    @Test
    fun `typed walks never calibrate, and one typed total marks the walk as typed (review S8 re-check)`() {
        val f = ScienceFixture()
        f.history(10)
        f.recompute()
        for ((pace, ring) in listOf("slow" to 1210, "normal" to 1210, "brisk" to 1210)) {
            val w = f.engine.addCountedWalk(f.device, pace, 200, 1000, ring)
            assertFalse(w.accepted)
            assertEquals(ScienceEngine.REASON_WALK_TYPED, w.reason)
        }
        val half = f.engine.addCountedWalk(f.device, "normal", 200, 1000, 1210, beforeAgeS = 1, afterAgeS = null)
        assertFalse(half.accepted)
        assertEquals("true", FlatJson.decode(f.science.calibrationRows.last { it.kind == ScienceEngine.KIND_WALK }.payloadJson)["typed"])
        val cal = f.engine.stepCalibration(f.device)
        assertFalse(cal.calibrated, "no calibration from typed totals")
        assertTrue(cal.walksByPace.values.all { it == 0 })
        assertNotEquals(dev.ringlab.core.science.Grade.B.key, f.nightly(Metrics.STEPS, f.today.minusDays(2))!!.grade)
        // Live totals at most 5 s old still calibrate.
        for (pace in listOf("slow", "normal", "brisk")) assertTrue(f.engine.addCountedWalk(f.device, pace, 200, 1000, 1210, 1, 2).accepted)
        assertTrue(f.engine.stepCalibration(f.device).calibrated)
    }

    @Test
    fun `saving free days re-evaluates the gates of every ring with derived rows`() {
        val f = ScienceFixture()
        val second = f.extra.upsertDevice("CC:DD", "R09", "R09", "RT09_V1.0", "fw1")
        f.history(30)
        f.history(30, device = second)
        f.recompute()
        f.recompute(device = second)
        val before = f.science.gateRows[second to "social_jetlag"]!!.evidenceJson
        f.engine.setFreeWeekdays(setOf(1, 2, 3))
        assertNotEquals(before, f.science.gateRows[second to "social_jetlag"]!!.evidenceJson)
    }

    @Test
    fun `fallback shares cover hr and steps over fourteen days and never hr_live`() {
        val f = ScienceFixture()
        f.history(20)
        f.plant("hr", f.today, 9 * 60 + 2, 45.0)            // in the low fallback band, awake: not usable
        f.plant("hr_live", f.today, 9 * 60 + 3, 250.0)
        f.recompute()
        val shares = f.engine.fallbackShares(f.device)
        assertEquals(setOf("hr", "steps", "skin_temp_c").intersect(shares.keys), shares.keys)
        assertFalse("hr_live" in shares)
        assertTrue(shares.getValue("hr") > 0.0)
        assertNotNull(shares["steps"])
        assertTrue(shares.values.all { it in 0.0..1.0 })
    }

    @Test
    fun `an elevated run gives the exact count of the last five nights in the flag detail`() {
        val f = ScienceFixture()
        val shifted = setOf(f.today.minusDays(4), f.today.minusDays(2), f.today.minusDays(1), f.today)
        f.history(45) { if (it in shifted) 9.0 else 0.0 }
        f.recompute()
        val n = f.engine.night(f.device, f.today)
        assertEquals("true", n.flagDetail["elevatedRun"])
        assertEquals("4", n.flagDetail["elevatedNights"])
        assertNull(f.engine.night(f.device, f.today.minusDays(6)).flagDetail["elevatedNights"])
        assertTrue(Metrics.RHR.isNotEmpty())
    }
}
