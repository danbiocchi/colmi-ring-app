@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.data.FirmwareEras
import dev.ringlab.app.data.UtcTime
import dev.ringlab.app.sync.SyncMode
import dev.ringlab.app.sync.syncAll
import dev.ringlab.core.Protocol
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.datetime.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A sync of a ring on firmware 1.0 (app v0.11): the decoders take the rule of each sample's own time, the boundary
 * comes from the stored firmware strings and sync starts, and a stock ring syncs exactly as before. Synthetic frames.
 */
class Firmware10SyncTest {
    private val zone: ZoneId = ZoneOffset.ofHours(-5)
    private val now = LocalDateTime(2026, 11, 30, 15, 31, 0)
    private val stock = "RT09CR2_3.00.03_260929"
    private val v1 = "RT09CR2_3.00.03_RL1.00"

    private class Rig(val ring: BulkFakeRing, val store: MemoryStore, val extra: RecordingExtraStore, val connection: RingConnection)

    private suspend fun TestScope.rig(firmware: String): Rig {
        val link = FakeLink(backgroundScope)
        link.firmware = firmware
        val ring = BulkFakeRing(link)
        ring.firmwareString = firmware.removePrefix("RT09CR2_")
        // temperature: 01:00 local = 35.0 on each of the last three days (the day-0 frame last)
        ring.bulk[Protocol.BIGDATA_TYPE_TEMPERATURE] = {
            (2 downTo 0).map { d -> big(Protocol.BIGDATA_TYPE_TEMPERATURE, byteArrayOf(d.toByte(), 0x1e) + ByteArray(48) { if (it == 2) 150.toByte() else 0 }) }
        }
        // sleep: last night 23:00-06:00 with stage 2 only (as 1.0 stores it) and one awake stretch
        ring.bulk[Protocol.BIGDATA_TYPE_SLEEP] = { d ->
            val night = byteArrayOf(0, 10) + le16(23 * 60) + le16(6 * 60) + byteArrayOf(2, 200.toByte(), 5, 20, 2, 200.toByte())
            val main = listOf(big(Protocol.BIGDATA_TYPE_SLEEP, byteArrayOf(1) + night))
            if (d.size - Protocol.BIGDATA_HEADER_LEN == 2) listOf(big(Protocol.BIGDATA_TYPE_NAPS, byteArrayOf(0))) + main else main
        }
        val store = MemoryStore()
        val extra = RecordingExtraStore()
        val c = RingConnection(link, testTimeSource)
        store.upsertDevice(c.address, c.name, c.model, c.hardware, c.firmware)
        c.start()
        link.written.clear()
        return Rig(ring, store, extra, c)
    }

    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), (v shr 8).toByte())

    private suspend fun TestScope.sync(r: Rig) = syncAll(r.connection, r.store, r.extra, now, zone, SyncMode.REGULAR, null, timeSource = testTimeSource)

    private fun utc(local: String) = UtcTime.localToUtc(LocalDateTime.parse(local), zone).first

    private fun value(r: Rig, metric: String, local: String): Double? = r.store.samples[Triple(1L, metric, utc(local))]?.value

    @Test
    fun a10RingGetsTheRawEstimateAndAsleepForItsOwnTimesOnly() = runTest {
        val r = rig(v1)
        // stock until the sync of 2026-11-20; v0.10 synced on 1.0 at 2026-11-29 00:00 local and stored the string
        r.extra.recordDeviceInfo(1, "2026-11-01T00:00:00Z", "dis_fw", stock, null)
        r.extra.runStarts += listOf("2026-11-01T00:00:00Z", "2026-11-20T05:00:00Z", "2026-11-29T05:00:00Z")
        // the run of 2026-11-20 noted the stock DIS string it read (v0.11): the last proof of the old firmware
        r.extra.runFirmware += "2026-11-20T05:00:00Z" to stock
        r.extra.recordDeviceInfo(1, "2026-11-29T05:00:10Z", "dis_fw", v1, null)
        val report = sync(r)
        assertNull(report.aborted)
        // this run notes the DIS string it read in its own sync_runs row
        assertEquals(listOf(report.runId to v1), r.extra.runFirmwareRecorded)
        // skin_temp_c is the same number in every era
        for (day in listOf("2026-11-28", "2026-11-29", "2026-11-30")) assertEquals(35.0, value(r, "skin_temp_c", "${day}T01:00"))
        // 1.0 times: the raw skin value; the changeover (2026-11-20 05:00Z .. 2026-11-29 05:00Z): none
        assertEquals(35.0, value(r, "skin_temp_est_c", "2026-11-30T01:00"))
        assertEquals(35.0, value(r, "skin_temp_est_c", "2026-11-29T01:00"))
        assertNull(value(r, "skin_temp_est_c", "2026-11-28T01:00"))
        // last night started after the boundary: stage 2 is "asleep"
        val night = r.store.sleeps.values.single()
        assertEquals(listOf("asleep", "awake", "asleep"), night.stages.map { it.stage })
        // the 1.0 string of this sync is kept (change-only) for the next boundary read
        assertEquals(v1, r.extra.latestDeviceInfo(1, FirmwareEras.KIND_FW_SEEN))
    }

    @Test
    fun aStockRingSyncsExactlyAsBefore() = runTest {
        val r = rig(stock)
        r.extra.recordDeviceInfo(1, "2026-11-01T00:00:00Z", "dis_fw", stock, null)
        r.extra.runStarts += listOf("2026-11-01T00:00:00Z", "2026-11-29T05:00:00Z")
        val report = sync(r)
        assertNull(report.aborted)
        for (day in listOf("2026-11-28", "2026-11-29", "2026-11-30")) {
            assertEquals(19.65, value(r, "skin_temp_est_c", "${day}T01:00")!!, 1e-9) // the inverse of the vendor remap
        }
        assertEquals(listOf("light", "awake", "light"), r.store.sleeps.values.single().stages.map { it.stage })
        assertFalse(r.extra.info.any { it.kind == FirmwareEras.KIND_FW_SEEN }, "no new row for a ring that never ran 1.0")
        // only a note in this run's own row (no new row): the proof that the stock firmware ran at its start
        assertEquals(listOf(report.runId to stock), r.extra.runFirmwareRecorded)
        assertTrue(report.notes.none { "firmware 1.0" in it })
    }
}
