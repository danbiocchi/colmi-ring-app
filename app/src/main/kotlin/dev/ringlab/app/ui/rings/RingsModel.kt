package dev.ringlab.app.ui.rings

import dev.ringlab.app.data.Coverage
import dev.ringlab.app.data.StoredDevice
import dev.ringlab.app.science.DayReport
import dev.ringlab.app.science.MetricView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.StepCalibrationView
import dev.ringlab.app.ui.CalibrationModel
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.TrustMarkKind
import dev.ringlab.app.ui.TrustModel
import dev.ringlab.core.science.BaselineCalc
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Provenance
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One line of the hero "what this ring gives": the mark, what it is about, and the grade words. */
data class HeroRow(val mark: TrustMarkKind, val title: String, val badge: String)

/** Where the "your usual" of the resting heart rate stands. [have] of [need] segments are filled. */
data class UsualProgress(val title: String, val meta: String, val have: Int, val need: Int, val body: String)

/** A stored ring that is not the one the screens show. */
data class StoredRingRow(val id: Long, val title: String, val sub: String, val address: String? = null)

/** Everything of the Rings tab that is read from the database. Built off the main thread. */
data class RingsView(
    val synced: String,
    val heroRows: List<HeroRow>,
    val usual: UsualProgress,
    val otherRings: List<StoredRingRow>,
    val dataSummary: String,
    /** v0.9: "as of 13:38": how old the stored data is, shown while the ring is not connected; null before a sync. */
    val asOf: String? = null,
    /** The last sync was today (the same fact as Home's sync card), for the sync button's check. */
    val syncedToday: Boolean = false,
)

/**
 * The Rings tab. Pure: [build] reads the screen sources once (on Dispatchers.IO, inside the
 * controller's science section), everything else works on plain values. No number is invented: a part that cannot
 * be read says so.
 */
object RingsModel {
    const val READING = "Reading …"
    const val NOT_SYNCED = "not synced yet"
    const val NOT_WORKED_OUT = "not worked out yet"
    /** The words match the hollow mark drawn next to them. */
    const val NOT_GRADED = "rough estimate · last night not graded"
    const val DATA_FALLBACK = "Stored on this phone · export"
    const val NO_RING_TITLE = "No ring yet"
    const val NO_RING_BODY = "Pick a ring, then sync."
    const val USUAL_OF = "Resting heart rate"
    const val RESET_SUB = "after a ring or finger change"
    const val LEGEND_SUB = "how far to trust each number"
    /** One name for the legend everywhere. */
    const val LEGEND_TITLE = "What the marks mean"
    /** One label for the ring details row in every state. */
    const val DETAIL_TITLE = "Ring details and log"
    const val DETAIL_SUB = "device info, sync, measurements, log"
    const val SETTINGS_SUB = "background connection, fast link, ring settings"
    const val DEVELOPER_SUB = "probe new reads, test workout"
    const val PICK_SUB = "disconnects this ring, then scans"
    const val PICK_FIRST_SUB = "scan for a ring nearby"
    val PACES: List<String> = listOf("slow", "normal", "brisk")

    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val DATE_TEXT = Regex("""\d{4}-\d{2}-\d{2}""")

    private fun <T> part(block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        null
    } catch (e: NotImplementedError) {
        null
    }

    /** Reads the sources. A failing read leaves its part in the honest "not worked out" form; it never breaks the rest. */
    fun build(src: ScreenSources): RingsView {
        val today = src.now.toLocalDate()
        val night = part { src.science.night(src.deviceId, today) }
        val day = part { src.science.day(src.deviceId, today) }
        val cal = part { src.science.stepCalibration(src.deviceId) }
        val hasTemp = part { src.science.hasTemperature(src.deviceId) } ?: false
        val coverage = part { src.reader.coverage(src.deviceId) }
        return RingsView(
            synced = syncedText(src.lastSyncLocal, src.now),
            heroRows = heroRows(night, day, cal, hasTemp,
                firmware10 = dev.ringlab.core.FirmwareRules.isV1(src.devices.firstOrNull { it.id == src.deviceId }?.firmware)),
            usual = usual(night?.let { usualNights(it) }),
            otherRings = otherRings(src.devices, src.deviceId),
            dataSummary = dataSummary(coverage),
            asOf = dev.ringlab.app.ui.ConnectionStatus.asOf(src.lastSyncLocal, src.now),
            syncedToday = syncedToday(src.lastSyncLocal, src.now),
        )
    }

    // ---------------------------------------------------------------- hero

    /** "Connected" / "Connecting" / "Not connected": the overline of the hero. */
    fun connectionWord(connected: Boolean, connecting: Boolean, released: Boolean = false): String = when {
        connected -> "Connected"
        connecting -> "Connecting"
        released -> "Released"
        else -> "Not connected"
    }

    /** The same rule as Home's sync card (HomeCards.sync): the last sync's day is not before today. */
    fun syncedToday(last: LocalDateTime?, now: LocalDateTime): Boolean = last != null && !last.toLocalDate().isBefore(now.toLocalDate())

    /** "synced 09:12", "synced yesterday 21:40", "synced 3 Dec", or "not synced yet". */
    fun syncedText(last: LocalDateTime?, now: LocalDateTime): String {
        if (last == null) return NOT_SYNCED
        val day = last.toLocalDate()
        return when {
            day == now.toLocalDate() -> "synced ${last.format(CLOCK)}"
            day == now.toLocalDate().minusDays(1) -> "synced yesterday ${last.format(CLOCK)}"
            else -> "synced ${day.format(DAY)}"
        }
    }

    /**
     * "62%" or "62% · charging"; no reading -> "battery not read". The app has no estimate of the time left, so none
     * is shown.
     */
    fun batteryText(percent: Int?, charging: Boolean): String = when {
        percent == null -> "battery not read"
        charging -> "$percent% · charging"
        else -> "$percent%"
    }

    /** The name in the hero: the connected ring's name, else the remembered ring's, else its address. */
    fun ringTitle(ringName: String?, savedLabel: String?, address: String?): String =
        ringName?.takeIf { it.isNotBlank() } ?: savedLabel?.takeIf { it.isNotBlank() } ?: address?.takeIf { it.isNotBlank() } ?: NO_RING_TITLE

    private data class Graded(val name: String, val mark: TrustMarkKind, val badge: String)

    private fun rank(mark: TrustMarkKind): Int = when (mark) {
        TrustMarkKind.SOLID -> 0
        TrustMarkKind.HALF -> 1
        TrustMarkKind.HOLLOW -> 2
        TrustMarkKind.DASHED -> 3
        TrustMarkKind.NONE -> 4
    }

    /** The stored grade of a value the app holds; null when there is no value or no grade to show. */
    private fun graded(name: String, v: MetricView?): Graded? {
        if (v == null || v.value == null) return null
        if (v.status != MetricStatus.OK && v.status != MetricStatus.INSUFFICIENT) return null
        val mark = TrustModel.markOf(v.grade, v.provenance)
        if (mark == TrustMarkKind.NONE) return null
        return Graded(name, mark, TrustModel.badgeText(v.grade, v.provenance))
    }

    /** Steps without a stored grade today: a ring estimate once the counted walks agree, a rough estimate before. */
    private fun stepsFromCalibration(cal: StepCalibrationView?): Graded? {
        if (cal == null) return null
        val grade = if (cal.calibrated && cal.pacesAgree) Grade.B else Grade.C
        return Graded("Steps", TrustModel.markOf(grade, Provenance.RING_REPORTED), TrustModel.badgeText(grade, Provenance.RING_REPORTED))
    }

    /**
     * Rows of one group. Same mark -> one row for the group. Different marks -> one row per metric, so no metric is
     * shown better or worse than it was stored. Nothing graded -> one row that says so, with the hollow mark.
     */
    private fun group(names: List<String>, graded: List<Graded?>): List<HeroRow> {
        val known = graded.filterNotNull()
        val title = names.joinToString(", ").replaceFirstChar { it.uppercase() }
        if (known.isEmpty()) return listOf(HeroRow(TrustMarkKind.HOLLOW, title, NOT_GRADED))
        if (known.size == names.size && known.map { it.mark }.distinct().size == 1) {
            val worst = known.maxBy { rank(it.mark) }
            return listOf(HeroRow(worst.mark, title, worst.badge))
        }
        return names.mapIndexed { i, name ->
            val g = graded[i]
            val own = name.replaceFirstChar { it.uppercase() }
            if (g == null) HeroRow(TrustMarkKind.HOLLOW, own, NOT_GRADED) else HeroRow(g.mark, own, g.badge)
        }
    }

    /**
     * What this ring gives and at which grade, from the stored grades of last night and today. The
     * last row is fixed: the ring's SpO2, stress and HRV numbers are not used. v0.11: on firmware 1.0
     * they are not made up, so the row says "not validated" instead ([firmware10]).
     */
    fun heroRows(
        night: NightReport?, day: DayReport?, cal: StepCalibrationView?, hasTemperature: Boolean, firmware10: Boolean = false,
    ): List<HeroRow> {
        val out = mutableListOf<HeroRow>()
        out += group(
            listOf("resting heart rate", "sleep window"),
            listOf(graded("resting heart rate", night?.rhr), graded("sleep window", night?.window)),
        )
        val steps = graded("steps", day?.steps) ?: stepsFromCalibration(cal)
        out += if (hasTemperature) {
            group(listOf("steps", "finger temperature"), listOf(steps, graded("finger temperature", night?.temp)))
        } else {
            group(listOf("steps"), listOf(steps))
        }
        out += HeroRow(
            // The same order as the Ring detail note.
            TrustMarkKind.DASHED, "HRV, stress and SpO2 numbers",
            if (firmware10) TrustModel.badgeText(Grade.X, Provenance.RING_NOT_VALIDATED)
            else TrustModel.badgeText(Grade.X, Provenance.VENDOR_SYNTHETIC) + " · not used",
        )
        return out
    }

    // ---------------------------------------------------------------- your usual

    /** The nights the resting-heart-rate usual holds as of this night; null when the night says nothing about it. */
    fun usualNights(n: NightReport): Int? = ScienceText.usualNights(n.flagDetail) ?: n.rhr?.baseline?.nights

    /**
     * Learning (n of 14) -> provisional (n of 28) -> settled. The two limits are the engine's own
     * ([BaselineCalc.MIN_NIGHTS], [BaselineCalc.ESTABLISHED_NIGHTS]); null = not worked out yet.
     */
    fun usual(nights: Int?): UsualProgress {
        val min = BaselineCalc.MIN_NIGHTS
        val settled = BaselineCalc.ESTABLISHED_NIGHTS
        return when {
            nights == null -> UsualProgress(
                "Your usual", NOT_WORKED_OUT, 0, min,
                "$USUAL_OF. It appears after $min usable nights; provisional until $settled.",
            )
            nights < min -> UsualProgress(
                "Your usual · learning", TrustModel.progressWords(nights, min), nights.coerceAtLeast(0), min,
                "$USUAL_OF. Comparisons start after $min usable nights.",
            )
            nights < settled -> UsualProgress(
                "Your usual · provisional", TrustModel.progressWords(nights, settled), nights, settled,
                "$USUAL_OF. Until $settled nights a change reads \"too early to say\".",
            )
            // The nights are in the line under it, not in a chip as well.
            else -> UsualProgress(
                "Your usual", "", settled, settled,
                "$USUAL_OF, from $nights nights.",
            )
        }
    }

    // ---------------------------------------------------------------- stored rings, data

    /** "(no name)" for a ring that never told its name. */
    fun deviceTitle(d: StoredDevice): String = d.name?.takeIf { it.isNotBlank() } ?: "(no name)"

    /** "R12 · AA:BB:CC:DD:EE:FF" (model when known, then the address). */
    fun deviceSub(d: StoredDevice): String = listOfNotNull(d.model?.takeIf { it.isNotBlank() }, d.address).joinToString(" · ")

    /** Every stored ring but [shownId], as "stored, not connected" rows. */
    fun otherRings(devices: List<StoredDevice>, shownId: Long): List<StoredRingRow> =
        // The address on its own mono line, not inside the sentence.
        devices.filter { it.id != shownId }.map {
            StoredRingRow(
                it.id, deviceTitle(it),
                listOfNotNull("stored · not connected", it.model?.takeIf { m -> m.isNotBlank() }).joinToString(" · "),
                it.address.takeIf { a -> a.isNotBlank() },
            )
        }

    /** "Stored since 2 Nov 2026 · export", "Nothing stored yet · export", or the plain line when the dates are unreadable. */
    fun dataSummary(coverage: List<Coverage>?): String {
        if (coverage == null) return DATA_FALLBACK
        if (coverage.isEmpty()) return "Nothing stored yet · export"
        val first = coverage.mapNotNull { c -> DATE_TEXT.find(c.first)?.value }.minOrNull() ?: return DATA_FALLBACK
        val day = try {
            LocalDate.parse(first)
        } catch (e: java.time.format.DateTimeParseException) {
            return DATA_FALLBACK
        }
        return "Stored since ${day.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))} · export"
    }

    // ---------------------------------------------------------------- calibration rows (from c.health.calibration)

    /** How many of the three paces have an accepted walk. */
    fun pacesDone(cal: CalibrationModel): Int = PACES.count { (cal.walksByPace[it] ?: 0) > 0 }

    /** "2 of 3 paces" at the right of the Counted walks row. */
    fun walksValue(cal: CalibrationModel): String = TrustModel.progressWords(pacesDone(cal), PACES.size, "paces")

    /** The step-calibration sentence of the app, or what is missing. */
    fun walksSub(ready: Boolean, cal: CalibrationModel): String = when {
        !ready -> READING
        // The row shows "1 of 3 paces" at its right; the sub says the state only.
        cal.stepCalibration.startsWith("Not calibrated") -> "Steps not calibrated"
        cal.stepCalibration.isNotBlank() -> cal.stepCalibration
        else -> "Steps not calibrated"
    }

    /** The first comparison sentence; else the devices that have entries; else the badge "Not validated on this ring". */
    fun referencesSub(ready: Boolean, cal: CalibrationModel): String = when {
        !ready -> READING
        cal.validations.isNotEmpty() -> cal.validations.first() +
            if (cal.validations.size > 1) " (+${cal.validations.size - 1} more)" else ""
        cal.entries.isNotEmpty() || cal.references.isNotEmpty() -> {
            val devices = (cal.entries.map { it.device } + cal.references).distinct().joinToString(", ")
            val count = if (cal.entries.isEmpty()) "" else " · ${cal.entries.size} " + (if (cal.entries.size == 1) "entry" else "entries")
            "$devices$count · no comparison yet"
        }
        else -> "none yet · ${ScienceText.NOT_VALIDATED_SHORT}"
    }

    private val WEEKDAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    /** "Sat, Sun" (ISO weekdays 1..7 in week order); "none" when empty. */
    fun freeDaysText(isoWeekdays: Set<Int>): String =
        isoWeekdays.filter { it in 1..7 }.sorted().joinToString(", ") { WEEKDAYS[it - 1] }.ifEmpty { "none" }

    /** The stored profile in short, or the app's prompt for it; then the free days. */
    fun profileSub(ready: Boolean, cal: CalibrationModel): String {
        if (!ready) return READING
        val p = cal.profile
        val profile = if (p == null) {
            "not set"
        } else {
            val kg = if (p.weightKg == Math.rint(p.weightKg)) p.weightKg.toLong().toString() else String.format(Locale.ROOT, "%.1f", p.weightKg)
            "${if (p.sexMale) "male" else "female"}, born ${p.birthYear}, ${p.heightCm} cm, $kg kg"
        }
        return "$profile · free days: ${freeDaysText(cal.freeWeekdays)}"
    }
}
