package dev.ringlab.app.debug

import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.data.RingExtraStore
import dev.ringlab.core.Protocol
import dev.ringlab.core.decodeHourly
import dev.ringlab.core.decodeIdentity
import dev.ringlab.core.decodeSleepFrames
import dev.ringlab.core.decodeSleepRecord
import dev.ringlab.core.decodeTemperatureFrames
import dev.ringlab.core.decodeWorkouts
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDateTime

/**
 * "Probe new reads" (hardware tests S0-S5): send each new READ once
 * and show what came back. Nothing here writes a setting. Every packet both ways is stored
 * in raw_packets by the connection's onRaw hook (that is "the capture"); the hardware
 * status and identity also go to device_status / device_info.
 *
 * The caller runs this through RingActivities.exclusive (live heart rate is paused).
 * Every step is isolated: a step that fails or gets no answer is reported and the next one
 * runs. Only the exact request shapes the allow-list permits are built (Protocol refuses
 * anything else).
 */
class ProbeReads(
    private val c: RingConnection,
    private val extra: RingExtraStore?,
    private val deviceId: Long?,
    private val now: LocalDateTime,
    private val nowUtc: () -> String,
    private val out: (String) -> Unit,
) {
    private val lines = mutableListOf<String>()

    private fun say(text: String) {
        lines.add(text)
        out(lines.joinToString("\n"))
    }

    private suspend fun step(name: String, block: suspend () -> String) {
        if (c.isDisconnected) {
            say("$name: skipped, the ring is disconnected")
            return
        }
        val text = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "failed: ${e.message ?: e.javaClass.simpleName}"
        }
        say("$name: $text")
    }

    private fun warnings(w: List<String>): String = if (w.isEmpty()) "" else "\n    warnings: " + w.take(5).joinToString("; ")

    suspend fun run(): List<String> {
        say("S0 link: MTU ${c.mtu ?: "unknown"}, packet size (2f) ${c.payloadSize?.let { "0x" + it.toString(16) } ?: "not seen"}, " +
            "big data ${if (c.bulkOk) "ON" else "OFF (${c.bulkProblem})"}")
        // ---- S1: V1 reads
        step("48 today") {
            c.todayTotals()?.let { "steps ${it.steps}, ${it.kcal} kcal, ${it.distanceM} m, active ${it.activeMinutes ?: "-"} min  [${it.rawHex}]" }
                ?: "no answer"
        }
        step("a0 hardware status") {
            val s = c.hwStatus() ?: return@step "no answer"
            if (extra != null && deviceId != null) extra.addDeviceStatus(deviceId, null, nowUtc(), "a0", s)
            "battery ${s.percent ?: "-"}%, ${s.millivolts ?: "-"} mV, charging ${s.charging ?: "-"}, " +
                "bytes[2]/[3] ${s.sensorA ?: "-"}/${s.sensorB ?: "-"}  [${s.rawHex}]"
        }
        step("0a 01 profile") {
            c.readProfile()?.let { "format ${it.timeFormat}, units ${it.units}, sex ${it.sex}, age ${it.age}, ${it.heightCm} cm, ${it.weightKg} kg  [${it.rawHex}]" }
                ?: "no answer"
        }
        step("93 firmware version") { c.firmwareVersion()?.also { info("fw_93", it) } ?: "no answer" }
        step("9e model") { c.modelString()?.also { info("model_9e", it) } ?: "no answer" }
        step("3c features") { c.features()?.let { Protocol.toHex(it).also { hex -> info("features_3c", hex) } } ?: "no answer" }
        step("3b 01 01 tap mode") { c.readTapMode()?.let { "mode ${it.mode}, sensitivity ${it.sensitivity}  [${it.rawHex}]" } ?: "no answer" }
        // ---- S2-S5 and the rest: DE5B reads, only when the big-data gate is open
        if (!c.bulkOk) {
            say("DE5B reads skipped: ${c.bulkProblem ?: "big data is off"}")
            return lines
        }
        val today = now.date
        step("S2 bc 27 ff 01 (sleep + naps)") {
            val frames = c.bigDataExchange(
                Protocol.sleepRequest(0xFF, naps = true),
                setOf(Protocol.BIGDATA_TYPE_NAPS, Protocol.BIGDATA_TYPE_SLEEP),
                isLast = { (it[1].toInt() and 0xFF) == Protocol.BIGDATA_TYPE_SLEEP },
            )
            val w = mutableListOf<String>()
            val sessions = decodeSleepFrames(frames, today, w)
            "${frames.size} frames (types ${frames.joinToString { "%02x".format(it[1].toInt() and 0xFF) }}), " +
                "${sessions.count { it.kind == "main" }} main, ${sessions.count { it.kind == "nap" }} naps" + warnings(w)
        }
        for (d in 0..1) {
            step("S3 bc 12 0$d (hourly activity)") {
                val frames = c.bigDataExchange(Protocol.hourlyActivityRequest(d), setOf(Protocol.BIGDATA_TYPE_HOURLY), isLast = { true })
                val f = frames.lastOrNull() ?: return@step "no answer"
                val w = mutableListOf<String>()
                val samples = decodeHourly(f, today, now, w)
                "${samples.size} values: " + samples.groupBy { it.metric }.entries.joinToString { (m, v) -> "$m ${v.size}" } + warnings(w)
            }
        }
        step("S4 bc 11 00 (raw sleep record)") {
            val frames = c.bigDataExchange(Protocol.sleepRecordRequest(0), setOf(Protocol.BIGDATA_TYPE_SLEEP_RECORD), isLast = { true })
            val f = frames.lastOrNull() ?: return@step "no answer"
            val w = mutableListOf<String>()
            val r = decodeSleepRecord(f, today, w) ?: return@step "no record" + warnings(w)
            "state ${r.state}, total ${r.totalMin} min (deep ${r.deepMin}, light ${r.lightMin}, awake ${r.awakeMin}), " +
                "hr baseline ${r.hrBaseline}" + warnings(w)
        }
        step("S5 bc 25 06 (temperature, 7 days)") {
            val frames = c.bigDataExchange(
                Protocol.temperatureRequest(6), setOf(Protocol.BIGDATA_TYPE_TEMPERATURE),
                isLast = { it.size > 6 && it[6].toInt() == 0 },
            )
            val w = mutableListOf<String>()
            val samples = decodeTemperatureFrames(frames, today, w)
            "${frames.size} frames, ${samples.size} values" + warnings(w)
        }
        step("bc 41 since 0 (workout list)") {
            val frames = c.bigDataExchange(
                Protocol.workoutListRequest(0),
                setOf(Protocol.BIGDATA_TYPE_WORKOUTS_REQ, Protocol.BIGDATA_TYPE_WORKOUTS),
                isLast = { (it[1].toInt() and 0xFF) == Protocol.BIGDATA_TYPE_WORKOUTS },
            )
            val f = frames.lastOrNull { (it[1].toInt() and 0xFF) == Protocol.BIGDATA_TYPE_WORKOUTS }
                ?: return@step "${frames.size} frames, no workout list"
            val w = mutableListOf<String>()
            val list = decodeWorkouts(f, w)
            "${list.size} workouts" + list.take(3).joinToString("") { "\n    type ${it.sportType} at ${it.startLocal}, ${it.durationS ?: "-"} s" } + warnings(w)
        }
        for (sub in listOf(0x01, 0x03)) {
            step("bc 5a 0$sub (identity strings)") {
                val frames = c.bigDataExchange(Protocol.identityRequest(sub), setOf(Protocol.BIGDATA_TYPE_IDENTITY), isLast = { true })
                val f = frames.lastOrNull() ?: return@step "no answer"
                val w = mutableListOf<String>()
                val ids = decodeIdentity(f, w)
                ids.entries.joinToString { (k, v) -> "$k=$v" }.ifEmpty { "empty" } + warnings(w)
            }
        }
        say("Done. Every packet is stored in raw_packets (Data > Share database).")
        return lines
    }

    private fun info(kind: String, value: String) {
        if (extra == null || deviceId == null) return
        try {
            extra.recordDeviceInfo(deviceId, nowUtc(), kind, value, null)
        } catch (_: Exception) {
        }
    }
}
