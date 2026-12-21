package dev.ringlab.app

import dev.ringlab.app.ble.RingLink
import dev.ringlab.app.data.Coverage
import dev.ringlab.app.data.PreviousSync
import dev.ringlab.app.data.RingStore
import dev.ringlab.app.data.RingStoreReader
import dev.ringlab.app.data.StoredDevice
import dev.ringlab.app.data.StoredSample
import dev.ringlab.app.data.StoredSleep
import dev.ringlab.app.data.StoredStage
import dev.ringlab.app.data.UpsertStats
import dev.ringlab.app.data.UtcTime
import dev.ringlab.core.Protocol
import dev.ringlab.core.Sample
import dev.ringlab.core.SleepSession
import dev.ringlab.core.SleepStage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.ZoneId
import java.time.ZoneOffset

fun hx(s: String): ByteArray {
    val clean = s.replace(" ", "")
    require(clean.length % 2 == 0) { "odd hex: $s" }
    return ByteArray(clean.length / 2) { clean.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}

fun ByteArray.hex(): String = Protocol.toHex(this)

/** A received 16-byte packet (any opcode) with a valid checksum. */
fun pkt(bodyHex: String): ByteArray {
    val packet = hx(bodyHex).copyOf(16)
    packet[15] = (packet.take(15).sumOf { it.toInt() and 0xFF } and 0xFF).toByte()
    return packet
}

/** A big-data frame: bc <type> <len LE16> <crc LE16> <payload>. */
fun big(kind: Int, payload: ByteArray): ByteArray {
    val crc = Protocol.crc16Modbus(payload)
    val head = intArrayOf(0xBC, kind, payload.size and 0xFF, payload.size shr 8, crc and 0xFF, crc shr 8)
    return ByteArray(6) { head[it].toByte() } + payload
}

// ------------------------------------------------------------- fake link

/**
 * Stands in for the GATT link. Every write is recorded; [onWrite] decides
 * which notifications the "ring" sends back, one every [replyGapMs].
 */
class FakeLink(private val scope: CoroutineScope) : RingLink {
    override val address = "AA:BB:CC:DD:E0:07"
    override var name: String? = "COLMI Ring 2"
    override var hardware: String? = "RT09CR2_V3.0"
    override var firmware: String? = "RT09CR2_3.00.03_260929"
    override var hasCommandWrite = true
    override var hasBigDataWrite = true
    override val notifyChars = mutableListOf(Protocol.CHAR_NOTIFY_V1, Protocol.CHAR_NOTIFY_V2)
    override var listener: RingLink.Listener? = null

    /** The negotiated MTU the "phone" reports; null = unknown (the RingLink default). */
    override var mtu: Int? = null

    /** (write characteristic uuid, bytes) in the order written. */
    val written = mutableListOf<Pair<String, ByteArray>>()
    var closed = 0
    var replyGapMs = 5L

    /** (write char uuid, bytes) -> notifications to send back as (notify char uuid, bytes). */
    var onWrite: (String, ByteArray) -> List<Pair<String, ByteArray>> = { _, _ -> emptyList() }

    /** Called at the moment of every write, before the replies are scheduled. */
    var beforeWrite: (String, ByteArray) -> Unit = { _, _ -> }

    /** A 16-byte command for which this says true is NOT written: the write throws, like a failed GATT write. */
    var failWrite: (ByteArray) -> Boolean = { false }

    /** Hex of every command whose write was made to fail. */
    val failed = mutableListOf<String>()

    /** What a failed write throws (v0.14: a dead Bluetooth stack throws a RuntimeException, not a RingError). */
    var failError: () -> Exception = { dev.ringlab.app.ble.RingError("Android refused to start the operation") }

    /** Virtual time of every close(), when [clock] is set. */
    var clock: (() -> Long)? = null
    val closedAt = mutableListOf<Long>()

    private fun respond(char: String, data: ByteArray) {
        beforeWrite(char, data)
        written.add(char to data.copyOf())
        val replies = onWrite(char, data)
        scope.launch {
            for ((replyChar, bytes) in replies) {
                delay(replyGapMs)
                listener?.onNotification(replyChar, bytes)
            }
        }
    }

    override suspend fun writeCommand(packet: ByteArray) {
        check(Protocol.isPermittedV1(packet)) { "the transport let a forbidden command through: ${packet.hex()}" }
        if (failWrite(packet)) {
            failed.add(packet.hex())
            throw failError()
        }
        respond(Protocol.CHAR_WRITE_V1, packet)
    }

    override suspend fun writeBigData(data: ByteArray) {
        check(Protocol.isPermittedV2(data)) { "the transport let a forbidden big-data request through: ${data.hex()}" }
        respond(Protocol.CHAR_WRITE_V2, data)
    }

    override suspend fun close() {
        closed++
        clock?.let { closedAt.add(it()) }
        listener?.onDisconnected()
    }

    fun push(char: String, data: ByteArray) {
        listener?.onNotification(char, data)
    }

    fun drop() {
        listener?.onDisconnected()
    }

    fun writesWithOpcode(opcode: Int): List<ByteArray> =
        written.filter { it.first == Protocol.CHAR_WRITE_V1 && (it.second[0].toInt() and 0xFF) == opcode }.map { it.second }
}

// ------------------------------------------------------- golden captures

class GoldenRequest(
    val kind: String,
    val writeChar: String,
    val tx: ByteArray,
    val rx: List<Pair<String, ByteArray>>,
    val samples: List<Sample>,
    val sessions: List<SleepSession>,
    val warnings: List<String>,
)

/** One sync fixture (synthetic packets, expected results from the Python decoders; see :core's GoldenParityTest). */
class Golden(val name: String) {
    private val doc: JsonObject = run {
        // Unit tests run with the module directory (app/app) as working directory.
        val file = listOf("../core/src/test/resources/golden/$name.json", "core/src/test/resources/golden/$name.json")
            .map { File(it) }.firstOrNull { it.isFile }
            ?: error("golden/$name.json not found from ${File(".").absolutePath}")
        Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content

    val now: LocalDateTime = LocalDateTime.parse(doc.str("now"))
    val today: LocalDate = LocalDate.parse(doc.str("today"))
    val zone: ZoneId = ZoneOffset.ofTotalSeconds(doc.getValue("utc_offset_min").jsonPrimitive.int * 60)

    val requests: List<GoldenRequest> = doc.getValue("requests").jsonArray.map { element ->
        val r = element.jsonObject
        GoldenRequest(
            kind = r.str("kind"),
            writeChar = if (r.str("char") == "v1") Protocol.CHAR_WRITE_V1 else Protocol.CHAR_WRITE_V2,
            tx = hx(r.str("tx")),
            rx = r.getValue("rx").jsonArray.map {
                val o = it.jsonObject
                (if (o.str("char") == "v1") Protocol.CHAR_NOTIFY_V1 else Protocol.CHAR_NOTIFY_V2) to hx(o.str("hex"))
            },
            samples = r["samples"]?.jsonArray.orEmpty().map {
                val s = it.jsonObject
                Sample(
                    s.str("metric"), LocalDateTime.parse(s.str("start")),
                    s.getValue("duration_s").jsonPrimitive.int, s.getValue("value").jsonPrimitive.double,
                )
            },
            sessions = r["sessions"]?.jsonArray.orEmpty().map { element2 ->
                val s = element2.jsonObject
                SleepSession(
                    LocalDateTime.parse(s.str("start")), LocalDateTime.parse(s.str("end")),
                    s.getValue("stages").jsonArray.map {
                        val st = it.jsonObject
                        SleepStage(st.str("stage"), LocalDateTime.parse(st.str("start")), st.getValue("minutes").jsonPrimitive.int)
                    },
                )
            },
            warnings = r["warnings"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content },
        )
    }

    /** Days back the real sync asked for: one activity request per day, today included. */
    val days: Int = requests.count { it.kind == "activity" } - 1

    fun count(kind: String): Int = requests.count { it.kind == kind }

    /**
     * Make [link] behave like the ring of this capture: the n-th write must be
     * the n-th request of the capture, and gets exactly the notifications the
     * real ring sent. Anything else is recorded in the returned list.
     */
    fun replayInto(link: FakeLink): List<String> {
        val problems = mutableListOf<String>()
        var index = 0
        link.onWrite = { char, data ->
            val expected = requests.getOrNull(index)
            if (expected == null) {
                problems.add("write #$index ${data.hex()}: the real sync sent nothing more")
                emptyList()
            } else {
                if (expected.writeChar != char || !expected.tx.contentEquals(data)) {
                    problems.add("write #$index: sent ${data.hex()} on $char, the real sync sent ${expected.tx.hex()} (${expected.kind})")
                }
                index++
                expected.rx
            }
        }
        return problems
    }

    /** A ring that answers any request the way this capture's ring answered the first request of that shape. */
    fun answerByShape(link: FakeLink) {
        link.onWrite = { char, data ->
            val shape = if (char == Protocol.CHAR_WRITE_V2) 2 else 1
            requests.firstOrNull { it.writeChar == char && it.tx.take(shape) == data.take(shape) }?.rx.orEmpty()
        }
    }
}

// ---------------------------------------------------------- memory store

/** The store as plain collections, with the same upsert rules as SqliteStore. */
class MemoryStore : RingStore, RingStoreReader {
    class Run(val id: Long, val deviceId: Long, val tzOffsetMin: Int, val startedUtc: String) {
        var finished = false
        var note: String? = null
    }

    data class Raw(val deviceId: Long, val runId: Long?, val direction: String, val char: String?, val hex: String)

    /** The UTC time stamped on a new sync run. */
    var nowUtc: () -> String = { UtcTime.now() }

    private val deviceRows = mutableListOf<StoredDevice>()
    val runs = mutableListOf<Run>()
    val raw = mutableListOf<Raw>()
    val samples = LinkedHashMap<Triple<Long, String, String>, StoredSample>()
    val sleeps = LinkedHashMap<Pair<Long, String>, StoredSleep>()

    override fun upsertDevice(address: String, name: String?, model: String?, hardware: String?, firmware: String?): Long {
        val index = deviceRows.indexOfFirst { it.address == address }
        if (index < 0) {
            deviceRows.add(StoredDevice(deviceRows.size + 1L, address, name, model, hardware, firmware))
            return deviceRows.last().id
        }
        val old = deviceRows[index]
        deviceRows[index] = old.copy(
            name = name ?: old.name, model = model ?: old.model,
            hardware = hardware ?: old.hardware, firmware = firmware ?: old.firmware,
        )
        return old.id
    }

    override fun startSync(deviceId: Long, tzOffsetMin: Int): Long {
        runs.add(Run(runs.size + 1L, deviceId, tzOffsetMin, nowUtc()))
        return runs.last().id
    }

    override fun previousSync(deviceId: Long, beforeRunId: Long): PreviousSync? =
        runs.lastOrNull { it.deviceId == deviceId && it.id < beforeRunId }?.let { PreviousSync(it.startedUtc, it.tzOffsetMin) }

    override fun finishSync(runId: Long, note: String?) {
        val run = runs.first { it.id == runId }
        run.finished = true
        if (note != null) run.note = note
    }

    override fun addRaw(deviceId: Long, runId: Long?, direction: String, char: String?, data: ByteArray) {
        require(direction == "tx" || direction == "rx")
        raw.add(Raw(deviceId, runId, direction, char, data.hex()))
    }

    override fun addSamples(deviceId: Long, runId: Long?, samples: List<Sample>, zone: ZoneId): UpsertStats {
        var new = 0
        var changed = 0
        var unchanged = 0
        var collided = 0
        val seen = HashSet<Pair<String, String>>()
        for (s in samples) {
            val (startUtc, offset) = UtcTime.localToUtc(s.start, zone)
            if (!seen.add(s.metric to startUtc)) {
                collided++
                continue
            }
            val key = Triple(deviceId, s.metric, startUtc)
            val old = this.samples[key]
            when {
                old == null -> new++
                old.value == s.value && old.durationS == s.durationS -> {
                    unchanged++
                    continue
                }
                else -> changed++
            }
            this.samples[key] = StoredSample(s.metric, startUtc, s.durationS, s.value, offset)
        }
        return UpsertStats(new, changed, unchanged, collided)
    }

    override fun addSleep(deviceId: Long, runId: Long?, sessions: List<SleepSession>, zone: ZoneId): UpsertStats {
        var new = 0
        var changed = 0
        var unchanged = 0
        for (sess in sessions) {
            val (startUtc, offset) = UtcTime.localToUtc(sess.start, zone)
            val (endUtc, endOffset) = UtcTime.localToUtc(sess.end, zone)
            val stored = StoredSleep(
                startUtc, endUtc, offset, endOffset,
                sess.stages.map { StoredStage(it.stage, UtcTime.localToUtc(it.start, zone).first, it.minutes) },
            )
            val key = deviceId to startUtc
            val old = sleeps[key]
            when {
                old == null -> new++
                old.endUtc == endUtc && old.stages == stored.stages -> {
                    unchanged++
                    continue
                }
                else -> changed++
            }
            sleeps[key] = stored
        }
        return UpsertStats(new, changed, unchanged)
    }

    override fun devices(): List<StoredDevice> = deviceRows.toList()

    override fun samplesBetween(deviceId: Long, loUtc: String, hiUtc: String): List<StoredSample> =
        samples.filterKeys { it.first == deviceId }.values.filter { it.startUtc >= loUtc && it.startUtc < hiUtc }.sortedBy { it.startUtc }

    override fun sleepEndingBetween(deviceId: Long, loUtc: String, hiUtc: String): List<StoredSleep> =
        sleeps.filterKeys { it.first == deviceId }.values.filter { it.endUtc >= loUtc && it.endUtc < hiUtc }.sortedBy { it.startUtc }

    override fun latestSamples(deviceId: Long, metric: String, limit: Int): List<StoredSample> =
        samples.filterKeys { it.first == deviceId && it.second == metric }.values.sortedByDescending { it.startUtc }.take(limit)

    override fun coverage(deviceId: Long): List<Coverage> {
        val out = samples.filterKeys { it.first == deviceId }.values.groupBy { it.metric }.toSortedMap().map { (metric, rows) ->
            Coverage(metric, rows.minOf { it.startUtc }, rows.maxOf { it.startUtc }, rows.size)
        }.toMutableList()
        val nights = sleeps.filterKeys { it.first == deviceId }.values
        if (nights.isNotEmpty()) out.add(Coverage("sleep", nights.minOf { it.startUtc }, nights.maxOf { it.startUtc }, nights.size))
        return out
    }
}

// ------------------------------------------------------- extra store

/**
 * A plain recording [dev.ringlab.app.data.RingExtraStore] for the sync / push tests:
 * every call is kept in a list. The full double with the SQL store's rules is
 * MemoryExtraStore; this one only needs the few rules the sync relies on (change-only
 * device_info, workout keys, tick dedupe, sync_state replace).
 */
class RecordingExtraStore : dev.ringlab.app.data.RingExtraStore {
    data class Status(val deviceId: Long, val runId: Long?, val tUtc: String, val source: String, val status: dev.ringlab.core.DeviceStatus)
    data class Totals(val deviceId: Long, val tUtc: String, val localDate: LocalDate, val source: String, val totals: dev.ringlab.core.TodayTotals)
    data class Info(val deviceId: Long, val tUtc: String, val kind: String, val value: String, val rawHex: String?)
    data class SettingRow(val kind: String, val action: String, val valueJson: String, val rawHex: String?)
    data class StoredWorkout(val workout: dev.ringlab.core.Workout, var hrFetched: Boolean = false, var hr: dev.ringlab.core.WorkoutHr? = null)
    data class SportRow(val id: Long, val sportType: Int, val startedUtc: String, val startRaw: Long?, var endedUtc: String? = null, var endReason: String? = null)

    val statuses = mutableListOf<Status>()
    val totals = mutableListOf<Totals>()
    val info = mutableListOf<Info>()
    val settings = mutableListOf<SettingRow>()
    val sleepRecords = mutableListOf<dev.ringlab.core.SleepRecord>()
    val workouts = LinkedHashMap<Long, StoredWorkout>()
    val sports = mutableListOf<SportRow>()
    val ticks = LinkedHashMap<Pair<Long, Int>, dev.ringlab.core.SportStatus>()
    val gestureEvents = mutableListOf<dev.ringlab.app.data.GestureEventRow>()
    val syncStates = LinkedHashMap<Pair<Long, String>, dev.ringlab.app.data.SyncStateRow>()
    val metaMap = LinkedHashMap<String, String>()
    val marks = mutableListOf<Pair<String, Int>>()

    override fun addDeviceStatus(deviceId: Long, runId: Long?, tUtc: String, source: String, status: dev.ringlab.core.DeviceStatus) {
        statuses.add(Status(deviceId, runId, tUtc, source, status))
    }

    override fun addTodayTotals(deviceId: Long, tUtc: String, localDate: LocalDate, source: String, totals: dev.ringlab.core.TodayTotals) {
        this.totals.add(Totals(deviceId, tUtc, localDate, source, totals))
    }

    override fun recordDeviceInfo(deviceId: Long, tUtc: String, kind: String, value: String, rawHex: String?): Boolean {
        if (latestDeviceInfo(deviceId, kind) == value) return false
        info.add(Info(deviceId, tUtc, kind, value, rawHex))
        return true
    }

    override fun latestDeviceInfo(deviceId: Long, kind: String): String? =
        info.lastOrNull { it.deviceId == deviceId && it.kind == kind }?.value

    /** v0.11: the sync run starts the firmware 1.0 boundary reads (tests set them; the SQL store reads sync_runs). */
    val runStarts = mutableListOf<String>()

    override fun firmwareObservations(deviceId: Long): List<Pair<String, String>> =
        info.filter { it.deviceId == deviceId && it.kind in dev.ringlab.app.data.FirmwareEras.FW_KINDS }.sortedBy { it.tUtc }.map { it.tUtc to it.value }

    override fun syncRunStarts(deviceId: Long): List<String> = runStarts.sorted()

    /** v0.11: (started_utc, DIS string) of runs that noted the string they read (tests set them). */
    val runFirmware = mutableListOf<Pair<String, String>>()

    /** (runId, DIS string) of every recordRunFirmware call. */
    val runFirmwareRecorded = mutableListOf<Pair<Long, String>>()

    override fun syncRunFirmware(deviceId: Long): List<Pair<String, String>> = runFirmware.sortedBy { it.first }

    override fun recordRunFirmware(deviceId: Long, runId: Long, firmware: String) {
        runFirmwareRecorded.add(runId to firmware)
    }

    override fun logSettingSnapshot(deviceId: Long, tUtc: String, kind: String, action: String, valueJson: String, rawHex: String?) {
        settings.add(SettingRow(kind, action, valueJson, rawHex))
    }

    override fun addSleepRecords(deviceId: Long, runId: Long?, records: List<dev.ringlab.core.SleepRecord>, zone: ZoneId): UpsertStats {
        sleepRecords.addAll(records)
        return UpsertStats(new = records.size)
    }

    override fun addWorkouts(deviceId: Long, runId: Long?, workouts: List<dev.ringlab.core.Workout>, zone: ZoneId): UpsertStats {
        var new = 0
        var unchanged = 0
        for (w in workouts) {
            if (w.startRaw in this.workouts) unchanged++ else {
                this.workouts[w.startRaw] = StoredWorkout(w)
                new++
            }
        }
        return UpsertStats(new = new, unchanged = unchanged)
    }

    override fun addWorkoutHr(deviceId: Long, hr: dev.ringlab.core.WorkoutHr, zone: ZoneId): Int {
        val w = workouts[hr.startRaw] ?: return 0
        w.hrFetched = true
        w.hr = hr
        return hr.bpm.size
    }

    override fun newestWorkoutStartRaw(deviceId: Long): Long? = workouts.keys.maxOrNull()

    override fun workoutsWithoutHr(deviceId: Long): List<Pair<Int, Long>> =
        workouts.values.filter { !it.hrFetched }.map { it.workout.sportType to it.workout.startRaw }

    override fun startSportSession(deviceId: Long, sportType: Int, startedUtc: String, startRaw: Long?): Long {
        sports.add(SportRow(sports.size + 1L, sportType, startedUtc, startRaw))
        return sports.last().id
    }

    override fun addSportTick(sessionId: Long, status: dev.ringlab.core.SportStatus): Boolean {
        val key = sessionId to status.elapsedS
        if (key in ticks) return false
        ticks[key] = status
        return true
    }

    override fun finishSportSession(sessionId: Long, endedUtc: String, endReason: String) {
        val row = sports.first { it.id == sessionId }
        row.endedUtc = endedUtc
        row.endReason = endReason
    }

    override fun addGestureEvent(row: dev.ringlab.app.data.GestureEventRow): Long {
        gestureEvents.add(row.copy(id = gestureEvents.size + 1L))
        return gestureEvents.size.toLong()
    }

    override fun recentGestureEvents(limit: Int): List<dev.ringlab.app.data.GestureEventRow> =
        gestureEvents.reversed().take(limit)

    override fun syncState(deviceId: Long, kind: String): dev.ringlab.app.data.SyncStateRow? = syncStates[deviceId to kind]

    override fun setSyncState(deviceId: Long, kind: String, lastOkUtc: String, value: String?) {
        syncStates[deviceId to kind] = dev.ringlab.app.data.SyncStateRow(kind, lastOkUtc, value)
    }

    override fun meta(key: String): String? = metaMap[key]

    override fun setMeta(key: String, value: String) {
        metaMap[key] = value
    }

    override fun markQuality(
        deviceId: Long, metric: String, starts: List<LocalDateTime>, zone: ZoneId, flag: dev.ringlab.core.QualityFlag,
    ): Int {
        marks.add(metric to starts.size)
        return starts.size
    }
}
