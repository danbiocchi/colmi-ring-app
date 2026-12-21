package dev.ringlab.core

import kotlinx.datetime.LocalDateTime

/*
 * Shared record and push types.
 *
 * Frozen: the protocol layer produces these from ring replies, the store keeps them,
 * the sync routes them and the gesture engine reacts to gesture pushes. Pure data, no logic beyond trivial
 * unit conversions. Every record keeps the raw reply as hex so a decode can be
 * re-checked or re-run later.
 */

/** How far a stored value can be trusted. [key] is what the store writes. */
enum class Quality(val key: String) {
    MEASURED("measured"),
    MAY_BE_ESTIMATED("may_be_estimated"),
    ESTIMATE("estimate"),
    SYNTHETIC_SPLIT("synthetic_split"),
}

data class QualityFlag(val quality: Quality, val reason: String?)

/** Hardware status reply: battery, charger and sensor calibration fields. Null = not in this reply. */
data class DeviceStatus(
    val percent: Int?,
    val charging: Boolean?,
    val millivolts: Int?,
    val chargerId: Int?,
    val sensorA: Int?,
    val sensorB: Int?,
    val ppgCalA: Int?,
    val ppgCalB: Int?,
    val rawHex: String,
)

/** Today's running totals. Calories are in small calories (cal), as the ring sends them. */
data class TodayTotals(
    val steps: Int,
    val caloriesCal: Int,
    val distanceM: Int,
    val activeMinutes: Int?,
    val rawHex: String,
) {
    val kcal: Double get() = caloriesCal / 1000.0
}

data class Profile(
    val timeFormat: Int,
    val units: Int,
    val sex: Int,
    val age: Int,
    val heightCm: Int,
    val weightKg: Int,
    val rawHex: String = "",
)

data class TapModeState(val mode: Int, val sensitivity: Int, val rawHex: String)

data class SportStatus(
    val sportType: Int,
    val state: Int,
    val elapsedS: Int,
    val hr: Int,
    val steps: Int,
    val distanceM: Int,
    val caloriesCal: Int,
    val rawHex: String,
)

/** One day's sleep summary record; [session] carries the stage timeline when the record has one. */
data class SleepRecord(
    val daysAgo: Int,
    val dayNumber: Long,
    val state: Int,
    val segments: Int,
    val totalMin: Int,
    val deepMin: Int,
    val lightMin: Int,
    val awakeMin: Int,
    val startMinute: Int,
    val endMinute: Int,
    val hrBaseline: Int,
    val session: SleepSession?,
    val rawHex: String,
)

/** One stored workout. [startRaw] is the ring's own start key; [startLocal] is local wall-clock. */
data class Workout(
    val startRaw: Long,
    val sportType: Int,
    val startLocal: LocalDateTime,
    val durationS: Int?,
    val distanceM: Int?,
    val caloriesCal: Int?,
    val avgSpeed: Int?,
    val maxSpeedCms: Int?,
    val hrAvg: Int?,
    val hrMin: Int?,
    val hrMax: Int?,
    val cadence: Int?,
    val steps: Int?,
    val tlvHex: String,
)

/** Heart-rate series of one workout; [bpm] holds at most 80 values. */
data class WorkoutHr(val startRaw: Long, val sportType: Int, val intervalS: Int, val bpm: List<Int>)

enum class StoredKind { HR, SPO2, ACTIVITY, WORKOUT }

/** Everything the ring sends unasked. [hex] is the whole packet. */
sealed interface RingPush {
    val hex: String

    data class Battery(val percent: Int, val charging: Boolean, override val hex: String) : RingPush
    data class LiveActivity(val steps: Int, val caloriesCal: Int, val distanceM: Int, override val hex: String) : RingPush
    data class Stored(val what: StoredKind, override val hex: String) : RingPush
    data class StoredValue(val metric: String, val raw: Int, override val hex: String) : RingPush

    /** A tap gesture; [sourceMode] is the tap mode that produced it (7 or 10). */
    data class GestureTap(val sourceMode: Int, override val hex: String) : RingPush
    data class Shake(override val hex: String) : RingPush
    data class GestureOther(val subtype: Int, val arg: Int, override val hex: String) : RingPush
    data class PacketSize(val n: Int, override val hex: String) : RingPush
    data class Sport(val status: SportStatus, override val hex: String) : RingPush
    data class Unknown(override val hex: String) : RingPush
}
