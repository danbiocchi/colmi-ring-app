package dev.ringlab.app.ui

import dev.ringlab.app.data.RingExtraReader
import dev.ringlab.app.data.RingStoreReader
import dev.ringlab.app.data.StoredDevice
import dev.ringlab.app.science.ScienceFacade
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Everything a v0.7 screen model may read. Built by the controller on Dispatchers.IO inside
 * its one-at-a-time science section and handed to a pure `build` function; it never leaves that function.
 * Read-only: no ring object is reachable from here.
 */
class ScreenSources(
    val science: ScienceFacade,
    val reader: RingStoreReader,
    val extra: RingExtraReader,
    /** The stored row of the ring the screens show (the connected one, else the remembered one). */
    val deviceId: Long,
    val now: LocalDateTime,
    val zone: ZoneId,
    /** The newest finished regular or full sync in local time; null = never synced. */
    val lastSyncLocal: LocalDateTime?,
    /** The kinds of data the ring drops at the next midnight unless a sync runs; empty = nothing at risk. */
    val dataAtRisk: List<String>,
    val devices: List<StoredDevice>,
)
