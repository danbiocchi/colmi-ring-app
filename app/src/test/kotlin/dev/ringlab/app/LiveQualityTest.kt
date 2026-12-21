@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.live.LiveSession
import dev.ringlab.core.DataQuality
import dev.ringlab.core.Quality
import dev.ringlab.core.QualityFlag
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.datetime.toKotlinLocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * LiveSession marks `hr_live` values in a run of at least 30
 * identical values as "may be estimated" ("frozen during SpO2 mode"), AFTER saving them
 * (the store recomputes quality on insert), also when the run spans several batches.
 */
class LiveQualityTest {
    private val zone = ZoneOffset.UTC

    private class Rig(val live: LiveSession, val store: MemoryExtraStore, val deviceId: Long, val ring: SensorRing, val rig: SensorRig)

    private suspend fun TestScope.rig(bpm: (Int) -> Int): Rig {
        val r = sensorRig()
        r.ring.hrBpm = bpm
        val store = MemoryExtraStore()
        val id = store.upsertDevice(r.connection.address, r.connection.name, r.connection.model, null, null)
        val base = java.time.LocalDateTime.of(2026, 12, 4, 12, 0, 0)
        val localNow = { base.plusSeconds(testScheduler.currentTime / 1000).toKotlinLocalDateTime() }
        val live = LiveSession(
            backgroundScope, localNow,
            save = { store.addSamples(id, null, it, zone) },
            timeSource = testTimeSource, method = "1e",
            flushAtCount = 10, // small batches: a run of 30 spans several of them
            markFrozen = { starts ->
                store.markQuality(id, LiveSession.LIVE_METRIC, starts, zone, QualityFlag(Quality.MAY_BE_ESTIMATED, DataQuality.REASON_FROZEN))
            },
        )
        return Rig(live, store, id, r.ring, r)
    }

    private fun Rig.live(): List<Pair<Double, String?>> =
        store.base.samples.values.filter { it.metric == LiveSession.LIVE_METRIC }.sortedBy { it.startUtc }.map { it.value to it.quality }

    @Test
    fun aFrozenRunAcrossBatchesIsMarkedAfterSaving() = runTest {
        val r = rig { n -> if (n < 2) 0 else 70 } // the ring repeats one value: frozen
        assertTrue(r.live.start(r.rig.connection))
        delay(45_000)
        r.live.stop()
        val rows = r.live()
        assertTrue(rows.size >= 40, "values stored: ${rows.size}")
        assertTrue(rows.all { it.first == 70.0 })
        assertTrue(rows.all { it.second == Quality.MAY_BE_ESTIMATED.key }, "every value of the run is marked: $rows")
        assertTrue(r.store.qualityReasons.values.all { it == DataQuality.REASON_FROZEN })
        assertEquals(rows.size, r.store.qualityReasons.size)
    }

    @Test
    fun changingValuesStayMeasured() = runTest {
        val r = rig { n -> if (n < 2) 0 else 60 + n % 7 }
        assertTrue(r.live.start(r.rig.connection))
        delay(45_000)
        r.live.stop()
        val rows = r.live()
        assertTrue(rows.size >= 40)
        assertTrue(rows.all { it.second == Quality.MEASURED.key }, "$rows")
        assertTrue(r.store.qualityReasons.isEmpty())
    }

    @Test
    fun twoShortRunsAreNotAFrozenOne() = runTest {
        // 20 values of 70, then 20 of 71: neither run reaches 30
        val r = rig { n -> if (n < 2) 0 else if (n < 22) 70 else 71 }
        assertTrue(r.live.start(r.rig.connection))
        delay(41_500)
        r.live.stop()
        val rows = r.live()
        assertTrue(rows.size in 38..41, "values stored: ${rows.size}")
        assertTrue(rows.all { it.second == Quality.MEASURED.key }, "$rows")
    }

    @Test
    fun withoutAMarkerNothingChanges() = runTest {
        val r = sensorRig()
        r.ring.hrBpm = { n -> if (n < 2) 0 else 70 }
        val store = MemoryExtraStore()
        val base = java.time.LocalDateTime.of(2026, 12, 4, 12, 0, 0)
        val live = LiveSession(
            backgroundScope, { base.plusSeconds(testScheduler.currentTime / 1000).toKotlinLocalDateTime() },
            save = { store.addSamples(1, null, it, zone) }, timeSource = testTimeSource, method = "1e",
        )
        assertTrue(live.start(r.connection))
        delay(40_000)
        live.stop()
        assertTrue(store.base.samples.values.all { it.quality == Quality.MEASURED.key })
    }
}
