package dev.ringlab.app

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.core.MeasureKind
import dev.ringlab.core.Protocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.testTimeSource

/**
 * A ring that does the raw stream, the 1e heart-rate stream and the on-demand
 * measurements the way the Python tool's fake ring (fakering.py) does, on
 * virtual time.
 *
 * Raw stream, modelled on RT09CR2_3.00.03 firmware: a1 04 04 / a1 04 switches
 * the sensor on ([sensorOn], its LEDs) and starts one SpO2, one PPG and one
 * accelerometer frame every [rawPeriodMs] (and an a1 05 frame with [rawExtra])
 * until an off or [rawLimit] ticks. a1 02 only stops the packets: the sensor
 * STAYS ON (the bug). a1 05 stops the packets and switches the sensor off.
 * It runs next to the heart-rate / measurement slot.
 *
 * Heart rate (1e) and the measurements share ONE slot: a start replaces what
 * was running. The slot sends a packet every [slotPeriodMs] and stops by itself
 * after [slotBudget] packets unless it gets a continue, which refills it.
 */
class SensorRing(private val link: FakeLink, private val scope: CoroutineScope) {
    companion object {
        // fakering.py's example frames
        val RAW_SPO2 = pkt("a1 01 30 39 00 05 00 07 00 09")
        val RAW_PPG = hx("a10229812acd29c1010c01000000003c")
        val RAW_ACCEL = hx("a10312030b0d170400000000000000ec")
        val RAW_EXTRA = pkt("a1 05 01 02 03")
    }

    /** "stream", "silent" (ignores the command) or "refuse" (answers with an error reply). */
    var rawMode = "stream"
    var rawPeriodMs = 1000L
    var rawLimit: Int? = null
    var rawExtra = false
    var rawIgnoresOff = false // a ring that ignores every off (a1 02 and a1 05)
    var rawOffsIgnored = 0 // ... or only the first this many off packets

    /** The PPG sensor and its LEDs: on after a1 04, off only after a1 05 (a1 02 leaves it on). */
    var sensorOn = false
        private set
    var rawFrames: (Int) -> List<ByteArray> = { listOf(RAW_SPO2, RAW_PPG, RAW_ACCEL) }

    var hrMode = "stream"
    var hrLimit: Int? = null
    var hrBpm: (Int) -> Int = { n -> if (n < 2) 0 else 60 + (n - 2) % 40 } // two "not locked yet" packets first

    var measureMode = "stream"
    val measureScript: MutableMap<MeasureKind, List<Int>> = mutableMapOf(
        MeasureKind.SPO2 to List(50) { 0 } + List(20) { 97 },
        MeasureKind.STRESS to List(5) { 0 } + List(20) { 42 },
        MeasureKind.HRV to List(114) { 0 } + listOf(46), // what an R09 was seen to do: ONE value, then nothing
        MeasureKind.TEMPERATURE to List(3) { 0 } + List(20) { 154 }, // 35.4 C
    )
    var measureError = 0
    var measureIbi = 0
    /** v0.11: the status byte of chosen packets (packet number -> status), e.g. a firmware 1.0 "69 t 03 00". */
    var statusAt: Map<Int, Int> = emptyMap()

    var slotPeriodMs = 1000L
    var slotBudget = 60

    /** What the ring understood, in order: "raw on", "raw on-short", "raw stop", "raw off", "1e start", "spo2 stop", ... */
    val log = mutableListOf<String>()

    /** Everything else (introduction, battery, a sync) is answered by this. */
    var other: (String, ByteArray) -> List<Pair<String, ByteArray>> = { _, data ->
        if ((data[0].toInt() and 0xFF) == Protocol.OP_BATTERY) listOf(Protocol.CHAR_NOTIFY_V1 to pkt("03 57 00")) else emptyList()
    }

    private var rawJob: Job? = null
    private var slotJob: Job? = null
    private var slot: String? = null
    private var budget = 0

    val rawStreaming: Boolean get() = rawJob?.isActive == true

    /** True while the heart-rate stream or a measurement is running on the ring. */
    val slotBusy: Boolean get() = slotJob?.isActive == true

    init {
        link.onWrite = { char, data -> handle(char, data) }
    }

    private fun startRaw() {
        if (rawStreaming) return
        rawJob = scope.launch {
            var tick = 0
            while (rawLimit == null || tick < rawLimit!!) {
                delay(rawPeriodMs)
                for (frame in rawFrames(tick) + if (rawExtra) listOf(RAW_EXTRA) else emptyList()) link.push(Protocol.CHAR_NOTIFY_V1, frame)
                tick++
            }
        }
    }

    private fun startSlot(name: String, packet: (Int) -> ByteArray?) {
        slotJob?.cancel()
        slot = name
        budget = slotBudget
        slotJob = scope.launch {
            var n = 0
            while (true) {
                delay(slotPeriodMs)
                if (budget <= 0) break
                link.push(Protocol.CHAR_NOTIFY_V1, packet(n) ?: break)
                n++
                budget--
            }
        }
    }

    private fun handle(char: String, data: ByteArray): List<Pair<String, ByteArray>> {
        val v1 = Protocol.CHAR_NOTIFY_V1
        val op = data[0].toInt() and 0xFF
        val a = data[1].toInt() and 0xFF
        val b = data[2].toInt() and 0xFF
        when (op) {
            Protocol.OP_RAW -> {
                if (a == 0x04) {
                    log.add(if (b == 0x04) "raw on" else "raw on-short")
                    when (rawMode) {
                        "stream" -> {
                            sensorOn = true
                            startRaw()
                        }
                        "refuse" -> return listOf(v1 to pkt("a1 ee"))
                    }
                } else {
                    log.add(if (a == 0x05) "raw stop" else "raw off")
                    val ignored = rawIgnoresOff || rawOffsIgnored > 0
                    if (rawOffsIgnored > 0) rawOffsIgnored--
                    if (!ignored) {
                        rawJob?.cancel() // a1 02 and a1 05 both stop the packets ...
                        if (a == 0x05) sensorOn = false // ... but only a1 05 releases the sensor
                    }
                }
            }
            Protocol.OP_LIVE_HR -> when (a) {
                0x01 -> {
                    log.add("1e start")
                    when (hrMode) {
                        "stream" -> startSlot("1e") { n -> if (hrLimit != null && n >= hrLimit!!) null else pkt("1e %02x".format(hrBpm(n))) }
                        "refuse" -> return listOf(v1 to pkt("9e ee"))
                    }
                }
                0x03 -> if (slot == "1e") budget = slotBudget
                else -> {
                    log.add("1e stop")
                    if (slot == "1e") slotJob?.cancel()
                }
            }
            Protocol.OP_MEASURE -> {
                val kind = MeasureKind.entries.first { it.type == a }
                if (b == 0x01) {
                    log.add("${kind.key} start")
                    when (measureMode) {
                        "stream" -> {
                            val script = measureScript.getValue(kind)
                            startSlot(kind.key) { n ->
                                // the measurement is over after the script: the ring goes quiet
                                script.getOrNull(n)?.let {
                                    pkt("69 %02x %02x %02x 00 00 %02x %02x".format(kind.type, statusAt[n] ?: measureError, it, measureIbi and 0xFF, measureIbi shr 8))
                                }
                            }
                        }
                        "refuse" -> return listOf(v1 to pkt("e9 ee"))
                    }
                } else if (slot == kind.key) {
                    budget = slotBudget
                }
            }
            Protocol.OP_MEASURE_STOP -> {
                if (a == Protocol.MEASURE_TYPE_HR) {
                    // v0.11: 6a 01 (sensor user 1) after an abandoned firmware 1.0 measurement
                    log.add("user1 stop")
                    return emptyList()
                }
                val kind = MeasureKind.entries.first { it.type == a }
                log.add("${kind.key} stop")
                if (slot == kind.key) slotJob?.cancel()
            }
            else -> return other(char, data)
        }
        return emptyList()
    }
}

/** A started connection to a [SensorRing], with every write since then recorded with its virtual time. */
class SensorRig(val link: FakeLink, val ring: SensorRing, val connection: RingConnection) {
    /** (virtual time in ms, hex) of every write since the connection was started. */
    val writes = mutableListOf<Pair<Long, String>>()
    val hex: List<String> get() = writes.map { it.second }

    /** The writes as short names ("raw on", "1e stop", "spo2 keep", ...), for readable assertions. */
    val names: List<String> get() = hex.map { name(it) }

    companion object {
        val ON = Protocol.rawOn().hex()
        val ON_SHORT = Protocol.rawOn(short = true).hex()
        val OFF = Protocol.rawOff().hex()
        val STOP = Protocol.rawStop().hex()

        /** The off sequence as hex: a1 05, a1 05, a1 02. */
        val OFF_SEQ = listOf(STOP, STOP, OFF)

        /** ... and as names. */
        val OFF_NAMES = listOf("raw stop", "raw stop", "raw off")
        val START_1E = Protocol.liveHrStart("1e").hex()
        val KEEP_1E = Protocol.liveHrContinue("1e").hex()
        val STOP_1E = Protocol.liveHrStop("1e").hex()
        val BATTERY = Protocol.batteryRequest().hex()
        /** v0.11: 6a 01 00 00. */
        val USER1_STOP = Protocol.liveHrStop("69").hex()

        fun name(hex: String): String {
            when (hex) {
                ON -> return "raw on"
                ON_SHORT -> return "raw on-short"
                OFF -> return "raw off"
                STOP -> return "raw stop"
                START_1E -> return "1e start"
                KEEP_1E -> return "1e keep"
                STOP_1E -> return "1e stop"
                BATTERY -> return "battery"
                USER1_STOP -> return "user1 stop"
            }
            for (kind in MeasureKind.entries) {
                when (hex) {
                    Protocol.measureStart(kind).hex() -> return "${kind.key} start"
                    Protocol.measureContinue(kind).hex() -> return "${kind.key} keep"
                    Protocol.measureStop(kind).hex() -> return "${kind.key} stop"
                }
            }
            return hex
        }
    }
}

suspend fun TestScope.sensorRig(): SensorRig {
    val link = FakeLink(backgroundScope)
    link.clock = { testScheduler.currentTime }
    val ring = SensorRing(link, backgroundScope)
    val c = RingConnection(link, testTimeSource)
    c.start()
    link.written.clear()
    val rig = SensorRig(link, ring, c)
    link.beforeWrite = { _, data -> rig.writes.add(testScheduler.currentTime to data.hex()) }
    return rig
}
