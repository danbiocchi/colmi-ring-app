package dev.ringlab.app.ui.trends

import dev.ringlab.app.science.GateView
import dev.ringlab.app.science.NightReport
import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.GateFormat
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.nights.ActivationModel
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.trends.TrendsSupport.safe
import dev.ringlab.core.FirmwareRules
import java.time.LocalDate

/** One gate or locked feature: its name, the gate's own words, and whether it is still locked. */
data class LimitRow(val title: String, val text: String, val locked: Boolean, val detail: String? = null)

/**
 * One thing the ring cannot measure. [key] is the name of the string resource (R.string.cannot_...) the screen
 * shows; [text] is the same sentence from ScienceText (StringsScienceTest keeps both copies equal).
 */
data class CannotItem(val key: String, val title: String?, val text: String, val short: String = text)

/** Health → Limits: gates, locked features, data honesty. Built off the main thread. */
data class LimitsView(
    val gates: List<LimitRow>,
    val features: List<LimitRow>,
    val honesty: List<String>,
    /** v0.11: the ring runs firmware 1.0; the "cannot measure" items are then [LimitsModel.CANNOT_V1]. */
    val firmware10: Boolean = false,
) {
    /** The "cannot measure" items for this ring. */
    val cannot: List<CannotItem> get() = LimitsModel.cannot(firmware10)

    /** Every sentence of the view, for the claims lint in tests. */
    fun allText(): List<String> = (gates + features).flatMap { listOfNotNull(it.title, it.text, it.detail) } + honesty
}

/**
 * Builds [LimitsView]. Every gate is said by ScienceText.gate; the data-honesty lines are HealthModel.honesty
 * (a description of the stored data, never a score). The four "cannot measure" texts are fixed and need no read.
 */
object LimitsModel {
    const val TITLE = "Limits of this ring"
    const val GATES_TITLE = "Locked and unlocked"
    const val FEATURES_TITLE = "Locked features"
    const val HONESTY_TITLE = "Greyed data"
    const val HONESTY_EMPTY = "The share of filled-in values is not available yet."
    const val CANNOT_TITLE = "What it cannot measure"
    const val FEATURES_ROW = "HRV, breathing rate, body activation"
    const val GATES_EMPTY = "Sync a ring to see what is locked."
    private const val LOCKED_REASON = "needs a 25 Hz raw capture; this app's raw stream delivers about 1 sample per second"

    /** The four fixed texts, in the order of the old Health tab. */
    val CANNOT: List<CannotItem> = listOf(
        CannotItem("cannot_bp_glucose", null, ScienceText.CANNOT_BP_GLUCOSE, ScienceText.LIMITS_BP_SHORT),
        CannotItem("cannot_spo2", "Oxygen saturation", ScienceText.CANNOT_SPO2, ScienceText.LIMITS_SPO2_SHORT),
        CannotItem("cannot_stages", "Sleep stages", ScienceText.CANNOT_STAGES, ScienceText.LIMITS_STAGES_SHORT),
        CannotItem("cannot_stress", "Stress", ScienceText.CANNOT_STRESS, ScienceText.LIMITS_STRESS_SHORT),
    )

    /**
     * v0.11: the same four items for a ring on firmware 1.0. Blood pressure and glucose are unchanged (1.0 sends only
     * formulas, and the app never asks for them); the other three say what 1.0 sends instead of the vendor's fills.
     */
    val CANNOT_V1: List<CannotItem> = listOf(
        CANNOT[0],
        CannotItem("cannot_spo2_v1", "Oxygen saturation", ScienceText.CANNOT_SPO2_V1, ScienceText.LIMITS_SPO2_SHORT),
        CannotItem("cannot_stages_v1", "Sleep stages", ScienceText.CANNOT_STAGES_V1, ScienceText.LIMITS_STAGES_SHORT),
        CannotItem("cannot_stress_v1", "Stress", ScienceText.CANNOT_STRESS_V1, ScienceText.LIMITS_STRESS_SHORT),
    )

    fun cannot(firmware10: Boolean): List<CannotItem> = if (firmware10) CANNOT_V1 else CANNOT

    fun build(src: ScreenSources): LimitsView = build(
        src.science, src.deviceId, src.now.toLocalDate(),
        firmware10 = FirmwareRules.isV1(src.devices.firstOrNull { it.id == src.deviceId }?.firmware),
    )

    fun build(f: ScienceFacade, deviceId: Long, today: LocalDate, firmware10: Boolean = false): LimitsView {
        val hasTemp = safe(false) { f.hasTemperature(deviceId) }
        val gates = TrendsSupport.gatesOf(f, deviceId, hasTemp)
        val night = safe<NightReport?>(null) { f.night(deviceId, today) }
        val shares = safe<Map<String, Double>?>(null) { f.fallbackShares(deviceId) }
        return LimitsView(
            gates = gates.map { gateRow(it) },
            features = features(f, deviceId, night),
            honesty = HealthModel.honesty(shares, hasTemp),
            firmware10 = firmware10,
        )
    }

    /** The gate in ScienceText.gate's words, with its label as the row title. */
    fun gateRow(g: GateView): LimitRow {
        val label = ScienceText.gateLabel(g.gate)
        if (g.passed) {
            // "unlocked · 41 nights (needs 14)"; other have texts behind "Why?" word for word.
            val u = GateFormat.unlocked(g.have)
            // Every unlocked gate has a "Why?", as every locked one does: the have text when the
            // face does not hold it, then what the gate unlocks, both word for word.
            val detail = listOfNotNull(u.detail?.let { "So far: $it." }, "Unlocks: ${g.unlocks.trimEnd('.')}.").joinToString(" ")
            return LimitRow(label, u.face, locked = false, detail = detail)
        }
        // Locked: a short need and have; the engine's full texts behind "Why?".
        return LimitRow(label, GateFormat.lockedShort(g), locked = true, detail = "${GateFormat.lockedDetail(g)} So far: ${g.have.trimEnd('.')}.")
    }

    /** HRV, breathing rate and activation: locked in this version whatever the gates say, with the engine's reason. */
    private fun features(f: ScienceFacade, deviceId: Long, night: NightReport?): List<LimitRow> {
        val capture = safe("no raw session checked") { f.captureCheck(deviceId).verdict }
        val reason = night?.hrv?.reason ?: LOCKED_REASON
        val breathing = night?.breathing?.reason ?: reason
        // One row for the three features; the full lock texts behind "Why?".
        val full = listOf(ScienceText.locked(reason, capture), ScienceText.locked(breathing, capture)).distinct().joinToString(" ")
        return listOf(
            LimitRow(FEATURES_ROW, ActivationModel.lockShort(ScienceText.locked(reason, capture)), locked = true, detail = full),
        )
    }
}
