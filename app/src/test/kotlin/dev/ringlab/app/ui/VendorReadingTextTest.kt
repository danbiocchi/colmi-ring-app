package dev.ringlab.app.ui

import dev.ringlab.app.sensors.MeasureOutcome
import dev.ringlab.core.MeasureKind
import dev.ringlab.core.science.ClaimsLint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Vendor readings never show the synthetic beat interval and are never "confirmed". */
class VendorReadingTextTest {
    private fun shapes(kind: MeasureKind): List<MeasureOutcome> {
        val ibi = MeasureOutcome(kind, running = false, ibiLast = 812, ibiMin = 700, ibiMax = 900, ibiPackets = 5)
        return listOf(
            MeasureOutcome(kind, running = true, elapsedS = 12, packets = 4),
            MeasureOutcome(kind, running = true, elapsedS = 30, packets = 9, raw = 97, errorText = "worn incorrectly"),
            ibi.copy(raw = 46, confirmed = true, final = true, ended = "value", packets = 12),
            ibi.copy(raw = 46, final = true, ended = "single value", packets = 3),
            ibi.copy(raw = 46, ended = "timeout", packets = 20),
            ibi.copy(raw = 46, ended = "disconnected"),
            ibi.copy(ended = "refused"),
            ibi.copy(ended = "no data"),
            ibi.copy(ended = "disconnected"),
            ibi.copy(ended = "timeout"),
            ibi.copy(note = "Stopped."),
            ibi.copy(note = "The measurement failed: value not confirmed, beat interval odd"),
            MeasureOutcome(kind, running = true, raw = 46, ibiLast = 812, ibiPackets = 2),
        )
    }

    @Test
    fun neverABeatIntervalAndNeverConfirmedForEveryKindAndShape() {
        for (kind in MeasureKind.entries) {
            for (o in shapes(kind)) {
                val lines = VendorReadingText.lines(o) + listOfNotNull(VendorReadingText.value(o))
                assertTrue(lines.isNotEmpty())
                for (line in lines) {
                    val low = line.lowercase()
                    assertFalse("beat interval" in low, "$kind: $line")
                    assertFalse("confirmed" in low, "$kind: $line")
                    assertFalse(o.ibiLast != null && "812" in line, "$kind: the RR bytes leaked: $line")
                    assertEquals(emptyList(), ClaimsLint.check(line), line)
                }
            }
        }
    }

    @Test
    fun theThreeOutcomeWordings() {
        val held = MeasureOutcome(MeasureKind.SPO2, running = false, raw = 97, confirmed = true, final = true, ended = "value", packets = 5)
        assertTrue(VendorReadingText.lines(held).first().contains(VendorReadingText.HELD))
        val once = held.copy(confirmed = false, ended = "single value")
        assertTrue(VendorReadingText.lines(once).first().contains(VendorReadingText.ONCE))
        val notSettled = held.copy(final = false, confirmed = false, ended = "timeout")
        assertTrue(VendorReadingText.lines(notSettled).first().contains(VendorReadingText.NOT_SETTLED))
        // v0.9: "~" marks an estimate; a vendor value is not one: no "~", its words instead (drawn struck through)
        assertTrue(VendorReadingText.value(held)!!.endsWith(" (vendor value)") && "~" !in VendorReadingText.value(held)!!)
    }

    @Test
    fun temperatureCarriesTheLiveTemperatureNote() {
        val t = MeasureOutcome(MeasureKind.TEMPERATURE, running = false, raw = 35, final = true, ended = "value")
        assertTrue(VendorReadingText.lines(t).contains(VendorReadingText.TEMPERATURE_NOTE))
    }

    @Test
    fun theMeasureKindsAreStillExactlyTheFourVendorReadings() {
        assertEquals(listOf(MeasureKind.SPO2, MeasureKind.STRESS, MeasureKind.HRV, MeasureKind.TEMPERATURE), MeasureKind.entries.toList())
    }

    @Test
    fun firmware10ReadingsAreRingValuesWithTheirOwnNotesAndNoValueSaysSo() {
        // v0.11: every shape and kind on 1.0 still passes the same rules, plus "no value" (status 03)
        for (kind in MeasureKind.entries) {
            for (o in shapes(kind).map { it.copy(firmware10 = true) } + MeasureOutcome(kind, running = false, ended = "no value", packets = 61, zeroFrames = 60, elapsedS = 61, firmware10 = true)) {
                val lines = VendorReadingText.lines(o) + listOfNotNull(VendorReadingText.value(o))
                for (line in lines) {
                    val low = line.lowercase()
                    assertFalse("beat interval" in low || "confirmed" in low || "vendor value" in low, "$kind: $line")
                    assertFalse(o.ibiLast != null && "812" in line, "$kind: the RR bytes leaked: $line")
                    assertEquals(emptyList(), ClaimsLint.check(line), line)
                }
            }
        }
        val none = MeasureOutcome(MeasureKind.SPO2, running = false, ended = "no value", packets = 61, zeroFrames = 60, elapsedS = 61, firmware10 = true)
        assertEquals(listOf("${VendorReadingText.NO_VALUE} (61 packets, 60 still-measuring, 61 s)", VendorReadingText.SPO2_NOTE_V1), VendorReadingText.lines(none))
        val temp = MeasureOutcome(MeasureKind.TEMPERATURE, running = false, raw = 34, final = true, ended = "value", firmware10 = true)
        assertTrue(VendorReadingText.lines(temp).last() == VendorReadingText.TEMPERATURE_NOTE_V1)
        assertFalse(VendorReadingText.lines(temp).any { "random" in it })
        // the debug line of an HRV on 1.0 names the interval for what it is
        val hrv = MeasureOutcome(MeasureKind.HRV, running = false, ibiLast = 833, ibiMin = 833, ibiMax = 833, ibiPackets = 3, firmware10 = true)
        assertEquals("interval derived from heart rate (60000 / HR), not a beat interval: 833 ms (in 3 packets)", hrv.ibiText)
        assertEquals("possible beat interval (unverified): 833 ms (in 3 packets)", hrv.copy(firmware10 = false).ibiText)
    }

    @Test
    fun theDataTabsVendorWordingFollowsTheShownRingNotTheConnectedOne() {
        // The R09 on 1.0 is connected, the Data tab shows the R12 (never ran 1.0)
        val devices = listOf(
            dev.ringlab.app.data.StoredDevice(1, "AA:BB:CC:DD:E0:01", "R09", "R09", "RT09CR2_V3.0", "RT09CR2_3.00.03_RL1.00"),
            dev.ringlab.app.data.StoredDevice(2, "AA:BB:CC:DD:E0:02", "R12", "R12", "RT11CR_V1.0", "RT11CR_1.00.08_250514"),
        )
        assertFalse(dev.ringlab.app.RingController.storedFirmware10(devices, 2))
        assertTrue(dev.ringlab.app.RingController.storedFirmware10(devices, 1))
        assertFalse(dev.ringlab.app.RingController.storedFirmware10(devices, null))
        assertFalse(dev.ringlab.app.RingController.storedFirmware10(devices, 3))
        // the vendor card reads the shown ring's flag, not the connected ring's
        val src = SourceTree.file("app/src/main/kotlin/dev/ringlab/app/screens/rings/DataScreen.kt").readText()
        assertTrue("val v1 = c.dataFirmware10" in src)
        assertFalse("c.firmware10" in src)
    }
}
