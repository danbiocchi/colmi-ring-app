package dev.ringlab.app.ui

import dev.ringlab.app.sensors.MeasureOutcome
import dev.ringlab.core.MeasureKind

/**
 * The lines under a vendor on-demand reading. Built from the outcome's fields,
 * never from MeasureOutcome.lines(): the synthetic beat-interval bytes are never shown, and a vendor
 * value is never called "confirmed". Every value is a vendor value (tagged X when stored).
 */
object VendorReadingText {
    const val HELD = "the ring repeated this value"
    const val ONCE = "the ring sent it once"
    const val NOT_SETTLED = "the ring did not settle on a value; not stored"
    const val TEMPERATURE_NOTE =
        "live temperature is replaced by random values below 35.0; nightly values are used instead"

    // Firmware 1.0: its values are not made up, so they are not called vendor values.
    const val NO_VALUE = "no value: the ring could not measure this time"
    const val STORED_V1 = "Stored as a ring value."
    const val TEMPERATURE_NOTE_V1 = "firmware 1.0: skin temperature at the ring, not remapped; nightly values are used instead"
    const val SPO2_NOTE_V1 = "firmware 1.0: library output, not validated; not used"
    const val DERIVED_NOTE_V1 = "firmware 1.0: derived from heart-rate changes, not from single beats; not used"

    /**
     * The value as drawn: small, grey and struck through, with its words; null without a value. v0.9: no "~" (that now
     * marks an estimate); a vendor value is not one, so it looks like the greyed values everywhere else.
     */
    fun value(outcome: MeasureOutcome): String? =
        outcome.valueText?.let { if (outcome.firmware10) "$it (ring value)" else "$it (vendor value)" }

    fun lines(outcome: MeasureOutcome): List<String> {
        val out = mutableListOf<String>()
        val v = outcome.valueText
        val error = if (outcome.errorText.isNotEmpty()) " · ${outcome.errorText}" else ""
        if (outcome.running) {
            out += "still measuring… ${outcome.elapsedS} s · ${outcome.packets} packets$error"
            if (v != null) out += "value so far: $v (${if (outcome.firmware10) "ring value" else "vendor value"}, not final)"
        } else {
            val detail = "${outcome.packets} packets, ${outcome.zeroFrames} still-measuring, ${outcome.elapsedS} s"
            out += when {
                outcome.note.isNotEmpty() -> outcome.note
                outcome.ended == "value" -> "$v: $HELD ($detail). ${stored(outcome)}"
                outcome.ended == "single value" -> "$v: $ONCE and then went quiet ($detail). ${stored(outcome)}"
                outcome.ended == "refused" -> "refused by the ring (error reply)"
                outcome.ended == "no data" -> "no reply at all from the ring"
                outcome.ended == "no value" -> "$NO_VALUE ($detail)"
                v != null -> {
                    val why = if (outcome.ended == "disconnected") "the ring disconnected" else "timed out"
                    "$v: $NOT_SETTLED ($why; $detail)"
                }
                outcome.ended == "disconnected" -> "no value (the ring disconnected; $detail)"
                else -> "no value (timed out; $detail)"
            }
        }
        if (outcome.firmware10) {
            out += when (outcome.kind) {
                MeasureKind.TEMPERATURE -> TEMPERATURE_NOTE_V1
                MeasureKind.SPO2 -> SPO2_NOTE_V1
                else -> DERIVED_NOTE_V1
            }
        } else if (outcome.kind == MeasureKind.TEMPERATURE) {
            out += TEMPERATURE_NOTE
        }
        return out.map { CONFIRM.replace(BEAT.replace(it, "reading"), "repeated") }
    }

    private fun stored(outcome: MeasureOutcome): String = if (outcome.firmware10) STORED_V1 else "Stored as a vendor value."

    /** Free-text notes (exception messages) could carry the words this screen never uses. */
    private val CONFIRM = Regex("(?i)(not +)?confirmed")
    private val BEAT = Regex("(?i)beat +interval")
}
