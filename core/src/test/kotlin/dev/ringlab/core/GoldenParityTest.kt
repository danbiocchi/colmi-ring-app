package dev.ringlab.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Parity with the Python reference tool on sync traffic.
 *
 * src/test/resources/golden/<name>.json holds every request of a sync (tx bytes, the rx
 * notifications that followed, and what the PYTHON reference decoders made of them). The
 * packets are SYNTHETIC: they keep the shape of real syncs (empty replies, 0x73
 * notifications between replies, multi-frame big data, a night of sleep, stale slots
 * after "now") but every value and date is made up; the expected results were produced
 * by the Python decoders from those synthetic packets. Here the same rx bytes go through
 * the Kotlin code and the result must be identical: samples, sleep sessions, warnings,
 * describe() texts.
 *
 * The routing below (which rx packet belongs to the request) mirrors ringlab/ble.py:
 * RingSession.collect / _on_notify / bigdata_frames.
 */
class GoldenParityTest {
    companion object {
        /**
         * Metrics only the Kotlin decoders make: the Python tool has no
         * equivalent, so they are filtered out before comparing with the golden files.
         */
        val KOTLIN_ONLY_METRICS: Set<String> = setOf("skin_temp_est_c", "active_min", "movement")
    }

    private data class Totals(val byMetric: Map<String, Int>, val sleepSessions: Int, val requests: Int)

    private fun load(name: String): JsonObject {
        val stream = assertNotNull(javaClass.getResourceAsStream("/golden/$name.json"), "golden/$name.json is missing")
        return Json.parseToJsonElement(stream.use { it.readBytes().decodeToString() }).jsonObject
    }

    private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content
    private fun JsonObject.strings(key: String): List<String> = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private fun sampleRows(samples: List<Sample>): List<String> =
        samples.map { "${it.metric} ${it.start} ${it.durationS} ${it.value}" }

    private fun goldenSampleRows(request: JsonObject): List<String> = request.getValue("samples").jsonArray.map {
        val s = it.jsonObject
        val start = LocalDateTime.parse(s.str("start"))
        "${s.str("metric")} $start ${s.getValue("duration_s").jsonPrimitive.int} ${s.getValue("value").jsonPrimitive.double}"
    }

    /** ble._answers */
    private fun answers(packet: ByteArray, replyOpcode: Int): Boolean {
        if (packet.size != Protocol.PACKET_LEN) return false
        val op = packet[0].toInt() and 0xFF
        if (op == replyOpcode) return true
        return Protocol.isErrorReply(packet) && (op and 0x7F) == replyOpcode
    }

    /** RingSession.collect: feed matching packets until done or an error reply. Returns packets fed. */
    private fun collect(collector: HistoryCollector, replyOpcode: Int, rx: List<Pair<String, ByteArray>>): Int {
        var fed = 0
        for ((char, packet) in rx) {
            if (collector.done) break
            if (char != "v1" || !answers(packet, replyOpcode)) continue
            if (Protocol.isErrorReply(packet)) break
            fed++
            collector.feed(packet)
        }
        return fed
    }

    /** RingSession._on_notify / _on_bigdata / bigdata_frames. */
    private fun bigDataFrames(expectType: Int, count: Int, rx: List<Pair<String, ByteArray>>): Pair<List<ByteArray>, List<String>> {
        val assembler = BigDataAssembler()
        val frames = mutableListOf<ByteArray>()
        for ((char, packet) in rx) {
            val startsFrame = packet.isNotEmpty() && (packet[0].toInt() and 0xFF) == Protocol.OP_BIGDATA
            if (char != "v2" || !(assembler.pending || startsFrame)) continue
            val frame = assembler.feed(packet) ?: continue
            if ((frame[1].toInt() and 0xFF) == expectType && frames.size < count) frames.add(frame)
        }
        return frames to assembler.warnings.toList()
    }

    private fun replay(name: String): Totals {
        val doc = load(name)
        val now = LocalDateTime.parse(doc.str("now"))
        val today = LocalDate.parse(doc.str("today"))
        assertEquals(today, now.date)
        assertEquals(doc.str("model"), Protocol.ringModelFromHardware(doc.str("hardware")))
        val byMetric = sortedMapOf<String, Int>()
        var sleepSessions = 0
        val requests = doc.getValue("requests").jsonArray.map { it.jsonObject }
        for ((number, request) in requests.withIndex()) {
            val kind = request.str("kind")
            val where = "$name request #$number ($kind)"
            val tx = hx(request.str("tx"))
            val params = request.getValue("params").jsonObject
            val rx = request.getValue("rx").jsonArray.map { it.jsonObject.str("char") to hx(it.jsonObject.str("hex")) }

            // 1. what was really sent is permitted, and only on its own characteristic
            val v1 = request.str("char") == "v1"
            assertTrue(if (v1) Protocol.isPermittedV1(tx) else Protocol.isPermittedV2(tx), "$where: tx not permitted")
            assertTrue(!(if (v1) Protocol.isPermittedV2(tx) else Protocol.isPermittedV1(tx)), where)

            // 2. describe() says the same about every received 16-byte packet
            assertEquals(request.strings("describe"), rx.filter { it.first == "v1" }.map { Protocol.describe(it.second) }, where)

            // 3. the Kotlin builder makes the same request bytes; the Kotlin decoder the same result
            var collector: HistoryCollector? = null
            var samples: List<Sample>? = null
            var warnings: List<String> = emptyList()
            when (kind) {
                "phone_name" -> assertEquals(tx.hex(), Protocol.phoneNameRequest().hex(), where)
                "set_time" -> {
                    assertEquals(tx.hex(), Protocol.setTimeRequest(now).hex(), where)
                    val golden = request["capabilities"]?.jsonObject
                    val reply = rx.firstOrNull { it.first == "v1" && answers(it.second, Protocol.OP_SET_TIME) }?.second
                    assertEquals(golden != null, reply != null, where)
                    if (golden != null && reply != null) {
                        assertEquals(
                            Capabilities(
                                supportsTemperature = golden.getValue("supports_temperature").jsonPrimitive.boolean,
                                realtekMcu = golden.getValue("realtek_mcu").jsonPrimitive.boolean,
                                supportsHrv = golden.getValue("supports_hrv").jsonPrimitive.boolean,
                                supportsStress = golden.getValue("supports_stress").jsonPrimitive.boolean,
                                rawHex = golden.str("raw_hex"),
                            ),
                            Protocol.parseSetTimeReply(reply),
                            where,
                        )
                    }
                }
                "activity" -> {
                    val daysAgo = params.getValue("daysAgo").jsonPrimitive.int
                    assertEquals(tx.hex(), Protocol.activityHistoryRequest(daysAgo).hex(), where)
                    collector = ActivityDayCollector(daysAgo, today, now)
                }
                "hr" -> {
                    val day = LocalDate.parse(params.str("day"))
                    val usesNow = params.getValue("todayUsesNow").jsonPrimitive.boolean
                    assertEquals(tx.hex(), Protocol.hrHistoryRequest(day, now, todayUsesNow = usesNow).hex(), where)
                    collector = HrDayCollector(day, now)
                }
                "stress" -> {
                    assertEquals(tx.hex(), Protocol.stressHistoryRequest().hex(), where)
                    collector = StressCollector(today, now)
                }
                "hrv" -> {
                    val daysAgo = params.getValue("daysAgo").jsonPrimitive.int
                    assertEquals(tx.hex(), Protocol.hrvHistoryRequest(daysAgo).hex(), where)
                    collector = HrvDayCollector(daysAgo, today, now)
                }
                "spo2", "sleep", "temperature" -> {
                    val (type, permitted) = when (kind) {
                        "spo2" -> Protocol.BIGDATA_TYPE_SPO2 to Protocol.BIGDATA_SPO2
                        "sleep" -> Protocol.BIGDATA_TYPE_SLEEP to Protocol.BIGDATA_SLEEP
                        else -> Protocol.BIGDATA_TYPE_TEMPERATURE to Protocol.BIGDATA_TEMPERATURE
                    }
                    assertEquals(tx.hex(), permitted.hex(), where)
                    val (frames, assemblerWarnings) = bigDataFrames(type, params.getValue("frameCount").jsonPrimitive.int, rx)
                    assertEquals(request.strings("frames"), frames.map { it.hex() }, "$where: assembled frames")
                    assertEquals(request.strings("assembler_warnings"), assemblerWarnings, where)
                    assertEquals(
                        request.getValue("crc_ok").jsonArray.map { it.jsonPrimitive.boolean },
                        frames.map { Protocol.bigDataCrcOk(it) },
                        where,
                    )
                    val decodeWarnings = mutableListOf<String>()
                    when (kind) {
                        "spo2" -> samples = frames.flatMap { decodeSpo2(it, today, decodeWarnings, now) }
                        "temperature" -> {
                            samples = frames.flatMap { decodeTemperature(it, today, decodeWarnings, now) }
                            // the multi-frame decoder gives the same reported values, plus estimates
                            val both = decodeTemperatureFrames(frames, today, mutableListOf()).filter { it.start <= now }
                            assertEquals(
                                sampleRows(samples),
                                sampleRows(both.filter { it.metric !in KOTLIN_ONLY_METRICS }),
                                "$where: decodeTemperatureFrames",
                            )
                            for (s in both.filter { it.metric == "skin_temp_est_c" }) {
                                val reported = both.single { it.metric == "skin_temp_c" && it.start == s.start }
                                assertEquals(Temperature.skinEstimate(reported.value), s.value, where)
                            }
                        }
                        else -> {
                            val sessions = frames.flatMap { decodeSleep(it, today, decodeWarnings) }
                            val golden = request.getValue("sessions").jsonArray.map { element ->
                                val s = element.jsonObject
                                SleepSession(
                                    LocalDateTime.parse(s.str("start")),
                                    LocalDateTime.parse(s.str("end")),
                                    s.getValue("stages").jsonArray.map {
                                        val st = it.jsonObject
                                        SleepStage(
                                            st.str("stage"),
                                            LocalDateTime.parse(st.str("start")),
                                            st.getValue("minutes").jsonPrimitive.int,
                                        )
                                    },
                                )
                            }
                            assertEquals(golden, sessions, "$where: sleep sessions")
                            sleepSessions += sessions.size
                        }
                    }
                    warnings = decodeWarnings
                }
                else -> throw AssertionError("$where: unknown kind in the golden file")
            }
            if (collector != null) {
                val fed = collect(collector, tx[0].toInt() and 0xFF, rx)
                val decoded = collector.samples() // may add a warning, so before reading them
                assertEquals(request.getValue("fed").jsonPrimitive.int, fed, "$where: packets fed")
                assertEquals(request.getValue("done").jsonPrimitive.boolean, collector.done, "$where: done")
                assertEquals(request.getValue("empty").jsonPrimitive.boolean, collector.empty, "$where: empty")
                samples = if (fed > 0) decoded else emptyList()
                warnings = collector.warnings
            }
            if (kind !in setOf("phone_name", "set_time")) {
                assertEquals(request.strings("warnings"), warnings, "$where: warnings")
            }
            if (samples != null) {
                samples = samples.filter { it.metric !in KOTLIN_ONLY_METRICS }
                assertEquals(goldenSampleRows(request), sampleRows(samples), "$where: samples")
                for (s in samples) byMetric[s.metric] = (byMetric[s.metric] ?: 0) + 1
            }
        }
        val goldenTotals = doc.getValue("totals_by_metric").jsonObject.mapValues { it.value.jsonPrimitive.int }
        assertEquals(goldenTotals, byMetric.toMap(), "$name: totals by metric")
        assertEquals(doc.getValue("totals").jsonObject.getValue("sleep").jsonPrimitive.int, sleepSessions)
        println("golden parity $name: ${requests.size} requests, samples $byMetric, sleep sessions $sleepSessions")
        return Totals(byMetric, sleepSessions, requests.size)
    }

    @Test
    fun overnightSyncDecodesExactlyLikeThePythonTool() {
        val totals = replay("overnight")
        // The fixture's counts: hr 175, stress 20, spo2 32, sleep 1 session, hrv 13,
        // temperature 29, activity 24.
        val m = totals.byMetric
        assertEquals(175, m["hr"])
        assertEquals(20, m["stress"])
        assertEquals(32, m.getValue("spo2_min") + m.getValue("spo2_max"))
        assertEquals(13, m["hrv"])
        assertEquals(29, m["skin_temp_c"])
        assertEquals(24, m.getValue("steps") + m.getValue("calories") + m.getValue("distance_m"))
        assertEquals(1, totals.sleepSessions)
        assertEquals(15, totals.requests)
    }

    @Test
    fun overnightSleepSessionIsTheNightWeKnow() {
        val doc = load("overnight")
        val request = doc.getValue("requests").jsonArray.map { it.jsonObject }.single { it.str("kind") == "sleep" }
        val frame = hx(request.strings("frames").single())
        val session = decodeSleep(frame, LocalDate.parse(doc.str("today"))).single()
        assertEquals(dt(2024, 12, 3, 0, 35), session.start)
        assertEquals(dt(2024, 12, 3, 7, 20), session.end)
        assertEquals(18, session.stages.size)
        assertEquals(SleepStage("light", dt(2024, 12, 3, 0, 35), 20), session.stages.first())
        assertEquals(SleepStage("light", dt(2024, 12, 3, 6, 47), 33), session.stages.last())
        assertEquals(405, session.stages.sumOf { it.minutes })
    }

    @Test
    fun wornSyncDecodesExactlyLikeThePythonTool() {
        val totals = replay("worn-sync")
        assertEquals(
            mapOf("calories" to 2, "distance_m" to 2, "hr" to 8, "skin_temp_c" to 1, "spo2_max" to 1, "spo2_min" to 1, "steps" to 2, "stress" to 1),
            totals.byMetric,
        )
        assertEquals(0, totals.sleepSessions)
    }

    @Test
    fun allEmptySyncOfABrandNewRingDecodesToNothing() {
        val totals = replay("empty-sync")
        assertEquals(emptyMap(), totals.byMetric)
        assertEquals(0, totals.sleepSessions)
        assertEquals(29, totals.requests)
    }

    @Test
    fun syncWithBatteryNotificationsBetweenRepliesDecodesExactlyLikeThePythonTool() {
        val totals = replay("after-fw-sync")
        assertEquals(mapOf("calories" to 1, "distance_m" to 1, "steps" to 1), totals.byMetric)
    }
}
