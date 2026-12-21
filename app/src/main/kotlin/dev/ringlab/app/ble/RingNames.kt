package dev.ringlab.app.ble

import dev.ringlab.core.Protocol

/**
 * Which ring model a scanned name suggests (v0.11.1).
 *
 * Protocol.ringModelFromName (frozen, not edited) knows "R09_", the R12 prefixes and "COLMI Ring". R09 rings that run a
 * custom firmware 1.0 build can advertise a personal name ending in " R09" instead of
 * "COLMI Ring 2". Such a name is treated exactly as "COLMI Ring 2" was: "COLMI", a ring whose model is known only from
 * its DIS hardware string after connecting. So nothing a ring is sent depends on this name; it only lets the picker
 * list the ring. Reconnects still match by address only.
 */
object RingNames {
    fun modelFromName(name: String?): String? =
        Protocol.ringModelFromName(name) ?: if (name != null && name.trimEnd().endsWith(" R09")) "COLMI" else null

    /**
     * The model label from the DIS hardware string (v0.14.1). Protocol.ringModelFromHardware (frozen, not edited)
     * calls anything starting RT11/RT12/R11/R12 an "R12", so a COLMI Ring 2 (hardware RT12CR2_...) showed as an R12;
     * the R12 itself reports RT11CR_.... Same rule as the PC tool colmi-ring-tools:
     *   RT09 / R09 -> "R09"; RT12CR2 -> "Ring 2"; RT11CR / R12 -> "R12"; anything else -> null (then the name decides).
     * A label only: which commands a ring is sent is decided by Protocol.isVerifiedFirmwareFamily (RT09CR2 only), and
     * the only model check with an effect is == "R09" (temperature), which this rule answers exactly as before.
     */
    fun modelFromHardware(hardware: String?): String? {
        val h = hardware?.trim()
        if (h.isNullOrEmpty()) return null
        return when {
            h.startsWith("RT09") || h.startsWith("R09") -> "R09"
            h.startsWith("RT12CR2") -> "Ring 2"
            h.startsWith("RT11CR") || h.startsWith("R12") -> "R12"
            else -> null
        }
    }
}
