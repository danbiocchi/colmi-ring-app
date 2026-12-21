package dev.ringlab.app.data

import dev.ringlab.core.FirmwareTimeline
import dev.ringlab.core.FwEra
import dev.ringlab.core.FwObservation
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * Firmware 1.0 boundary, per device (app v0.11).
 *
 * Nothing new is stored for it except two change-only device_info kinds, written only for a ring that runs (or once
 * ran) firmware 1.0, so an old ring's database gets no new row:
 *   [KIND_FW_SEEN]   the DIS firmware string at the start of a sync;
 *   [KIND_FW_RULES]  the timeline signature the stored rows were last brought up to (SqliteStore.applyFirmwareRules).
 * The boundary itself is worked out each time from existing rows:
 *   device_info  dis_fw / fw_93 / fw_seen   the firmware strings, with the time each was first seen
 *   sync_runs    started_utc                the run that stored a new string (the start of the new firmware)
 *   sync_runs    note "dis_fw=<string>"     the DIS string a run read at its start ([RUN_FW_PREFIX], app v0.11 on):
 *                                           when the app last saw the old firmware
 * (core FirmwareTimeline.build). A run without that note (older app versions, the Python tool, a DIS read that
 * failed) is no proof of which firmware ran, so it only widens the UNKNOWN window. No new table or column;
 * schema_version stays 1.
 */

/** What the firmware boundary is read from. Every method has a default, so a store without the rows is "all old". */
interface FirmwareHistoryReader {
    /** device_info rows of kinds dis_fw, fw_93 and fw_seen: (t_utc, value), oldest first. */
    fun firmwareObservations(deviceId: Long): List<Pair<String, String>> = emptyList()

    /** started_utc of every sync run of the device, oldest first. */
    fun syncRunStarts(deviceId: Long): List<String> = emptyList()

    /** (started_utc, DIS firmware string) of every sync run that recorded the string it read, oldest first. */
    fun syncRunFirmware(deviceId: Long): List<Pair<String, String>> = emptyList()
}

object FirmwareEras {
    /** device_info kind: the DIS firmware string seen at a sync start (change-only; 1.0 rings only). */
    const val KIND_FW_SEEN = "fw_seen"

    /**
     * device_info kind: the timeline signature ([FirmwareTimeline.signature]) the stored rows were last brought up to
     * (change-only). While it is unchanged, a sync re-checks only the last [RECHECK_DAYS] days.
     */
    const val KIND_FW_RULES = "fw_rules"

    /**
     * sync_runs.note of an app run (v0.11 on) that read the DIS firmware string at its start: this prefix, then the
     * string. A later note of the run (aborted, background) is added after [RUN_FW_SEPARATOR].
     */
    const val RUN_FW_PREFIX = "dis_fw="
    const val RUN_FW_SEPARATOR = " | "

    /** The DIS string in a sync_runs note, or null when the note has none. */
    fun runFirmwareOf(note: String?): String? {
        if (note == null || !note.startsWith(RUN_FW_PREFIX)) return null
        return note.substring(RUN_FW_PREFIX.length).substringBefore(RUN_FW_SEPARATOR).takeIf { it.isNotBlank() }
    }

    /** Days a sync re-checks when the boundary did not move: the ring keeps about 7 days, plus margin. */
    const val RECHECK_DAYS = 9L

    /** The device_info kinds that carry a firmware string. */
    val FW_KINDS: List<String> = listOf("dis_fw", "fw_93", KIND_FW_SEEN)

    /** UTC epoch seconds of stored UTC text. */
    fun utcSec(text: String): Long = UtcTime.parse(text).toEpochSecond(ZoneOffset.UTC)

    /** The device's timeline; [extra] = the current DIS string seen at [extraAtUtc] (a sync that has not stored it yet). */
    fun timeline(reader: FirmwareHistoryReader, deviceId: Long, extra: String? = null, extraAtUtc: String? = null): FirmwareTimeline {
        val obs = reader.firmwareObservations(deviceId).mapNotNull { (t, v) ->
            runCatching { FwObservation(utcSec(t), v) }.getOrNull()
        }.toMutableList()
        // Every run that recorded the string it read is a sighting of that firmware at the run's start.
        for ((t, v) in reader.syncRunFirmware(deviceId)) runCatching { obs.add(FwObservation(utcSec(t), v)) }
        if (extra != null && extraAtUtc != null) runCatching { obs.add(FwObservation(utcSec(extraAtUtc), extra)) }
        val runs = reader.syncRunStarts(deviceId).mapNotNull { runCatching { utcSec(it) }.getOrNull() }
        return FirmwareTimeline.build(obs, runs)
    }

    /** The era of a stored UTC time. */
    fun eraOfUtc(timeline: FirmwareTimeline, utcText: String): FwEra =
        runCatching { timeline.eraAt(utcSec(utcText)) }.getOrDefault(FwEra.OLD)

    /** The era of a local wall-clock time in [zone] (what the decoders see). */
    fun eraOfLocal(timeline: FirmwareTimeline, local: kotlinx.datetime.LocalDateTime, zone: ZoneId): FwEra =
        if (!timeline.anyNew) FwEra.OLD else eraOfUtc(timeline, UtcTime.localToUtc(local, zone).first)
}
