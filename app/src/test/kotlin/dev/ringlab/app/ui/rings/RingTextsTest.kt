package dev.ringlab.app.ui.rings

import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.SourceTree
import dev.ringlab.core.science.ClaimsLint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The texts of the ring detail, settings, developer, pick-a-ring and data screens. */
class RingTextsTest {
    @Test
    fun theDeviceBlockIsWhatTheRingReported() {
        val text = RingTexts.deviceInfo(
            "R09_TEST", "AA:BB:CC:DD:E0:07", "R09", "RT09CR2", "3.10.25", 62, charging = true,
            capabilities = RingTexts.capabilityNames(temperature = true, realtek = true, hrv = false, stress = true), capabilitiesHex = "3c0010",
        )
        assertEquals(
            listOf(
                "Name:         R09_TEST",
                "Address:      AA:BB:CC:DD:E0:07",
                "Model:        R09",
                "Hardware:     RT09CR2",
                "Firmware:     3.10.25",
                "Battery:      62% (charging)",
                "Capabilities: temperature, realtek, stress",
                "  raw reply:  3c0010",
            ),
            text.lines(),
        )
        for (line in text.lines()) said(line)
    }

    @Test
    fun aRingThatDidNotAnswerShowsNoInventedValue() {
        val text = RingTexts.deviceInfo(null, null, null, null, null, null, charging = false, capabilities = null, capabilitiesHex = null)
        assertEquals(
            listOf(
                "Name:         (no name)",
                "Address:      -",
                "Model:        (unknown)",
                "Hardware:     (not readable)",
                "Firmware:     (not readable)",
                "Battery:      no reply",
                "Capabilities: no reply",
                "  raw reply:  -",
            ),
            text.lines(),
        )
        for (line in text.lines()) said(line)
        assertTrue("Capabilities: none" in RingTexts.deviceInfo(null, null, null, null, null, 80, false, emptyList(), "00"))
        assertTrue("Battery:      80%\n" in RingTexts.deviceInfo(null, null, null, null, null, 80, false, emptyList(), "00"))
        assertEquals(listOf("temperature", "realtek", "hrv", "stress"), RingTexts.capabilityNames(true, true, true, true))
        assertEquals(emptyList(), RingTexts.capabilityNames(false, false, false, false))
    }

    @Test
    fun notConnectedTheDeviceBlockDoesNotClaimTheRingWasAsked() {
        // v0.12: released (or not connected): "-", not "no reply" / "(not readable)".
        val text = RingTexts.deviceInfo(
            "R09_TEST", "AA:BB:CC:DD:E0:07", "R09", null, null, null, charging = false, capabilities = null, capabilitiesHex = null,
            connected = false,
        )
        assertTrue("Hardware:     -\n" in text, text)
        assertTrue("Firmware:     -\n" in text, text)
        assertTrue("Battery:      -\n" in text, text)
        assertTrue("Capabilities: -\n" in text, text)
        assertFalse("no reply" in text || "not readable" in text, text)
        // values read earlier still show
        assertTrue("Battery:      40%" in RingTexts.deviceInfo(null, null, null, null, null, 40, false, null, null, connected = false))
    }

    @Test
    fun thePacketDialogTexts() {
        assertEquals("This changes settings on R09_TEST. These packets will be sent:", said(RingTexts.planIntro("R09_TEST")))
        assertEquals("This changes settings on the ring. These packets will be sent:", said(RingTexts.planIntro(null)))
        assertEquals("16 02 01 05", RingTexts.spacedHex("16020105"))
        assertEquals("", RingTexts.spacedHex(""))
        assertEquals("16 02 0", RingTexts.spacedHex("16020"))
    }

    @Test
    fun theDesiredSettingsSentenceIsTheOneOfV06() {
        assertEquals(
            "Ring settings kept by every sync: heart rate every 5 min, SpO2 on, stress off, HRV on, temperature off.",
            said(RingTexts.desiredSettings(true, 5, spo2 = true, stress = false, hrv = true, temperature = false)),
        )
        assertEquals(
            "Ring settings kept by every sync: heart rate off, SpO2 off, stress on, HRV off, temperature on.",
            said(RingTexts.desiredSettings(false, 30, spo2 = false, stress = true, hrv = false, temperature = true)),
        )
    }

    @Test
    fun versionAndSmallTexts() {
        assertEquals("RingLab v0.7", said(RingTexts.version("0.7")))
        assertEquals("R09 · signal -58", said(RingTexts.foundSub(-58, "R09")))
        assertEquals("- · signal -71", RingTexts.foundSub(-71, null))
        assertEquals("No heart rate readings stored.", said(RingTexts.noSamples("hr")))
        assertTrue(RingTexts.greyedRow("~ 2026-12-05 08:00:00  97.0  (0 s)  may be filled in by the ring's software  X"))
        assertFalse(RingTexts.greyedRow("2026-12-05 08:00:00  61.0  (0 s)  ring estimate  B"))
    }

    @Test
    fun everyFixedSentencePassesTheLint() {
        for (t in listOf(
            RingTexts.SYNC_RUNNING, RingTexts.ONE_THING_NOTE, RingTexts.PLAN_TITLE, RingTexts.PLAN_BATTERY, RingTexts.PLAN_CONFIRM,
            RingTexts.LOG_TITLE, RingTexts.NOT_CONNECTED, RingTexts.STAY_CONNECTED, RingTexts.STAY_CONNECTED_SUB, RingTexts.GESTURES_KEEP_ON,
            RingTexts.FAST_LINK, RingTexts.FAST_LINK_SUB, RingTexts.SETTINGS_ONLY_READ, RingTexts.STOP_WRITING, RingTexts.PROBE_TITLE,
            RingTexts.PROBE_NOTE, RingTexts.WORKOUT_TITLE, RingTexts.WORKOUT_NOTE, RingTexts.LOCATION_NOTE, RingTexts.WAKE_NOTE,
            RingTexts.NOTHING_LISTED, RingTexts.DAYS_TITLE, RingTexts.VENDOR_OPEN, RingTexts.VENDOR_HIDE, RingTexts.RAW_TITLE,
            RingTexts.RAW_LEGEND, RingTexts.NO_RECEIVER,
        )) assertTrue(said(t).isNotBlank())
        // the old Sensors tab is gone: the note names the place the raw stream lives now
        assertFalse("Sensors tab" in RingTexts.ONE_THING_NOTE)
    }

    /** The screens of this package: every literal passes the lint, and the trust wiring that guard tests pin is in place. */
    @Test
    fun theScreensKeepTheGuardedWiring() {
        val dir = "app/src/main/kotlin/dev/ringlab/app/screens/rings"
        val files = SourceTree.kotlinFiles(dir)
        assertEquals(
            listOf("DataScreen.kt", "DeveloperScreen.kt", "PickRingScreen.kt", "RingDetailScreen.kt", "RingsScreen.kt", "SettingsScreen.kt"),
            files.map { it.name }.sorted(),
        )
        for (f in files) {
            val text = f.readText()
            for (lit in ClaimsLint.kotlinStringLiterals(text)) assertEquals(emptyList(), ClaimsLint.check(lit), "${f.name}: $lit")
            // no engine or store call from composition
            assertFalse(Regex("""\bc\.science\b|\bscience\.\w+\(|\bc\.store\b""").containsMatchIn(text), "${f.name} calls the engine or the store")
            assertFalse("PlaceholderScreen" in text, "${f.name} is still the stub")
        }
        val data = SourceTree.file("$dir/DataScreen.kt").readText().replace("\r", "")
        assertTrue("c.dataTabVisible = true" in data && "c.dataTabVisible = false" in data)
        assertEquals(1, Regex("""LaunchedEffect\(Unit\) \{ c\.refreshData\(\) \}""").findAll(data).count(), "one read on opening")
        val coverage = data.indexOf("MonoBlock(c.coverageText)")
        val vendor = data.indexOf("if (vendorOpen)")
        assertTrue(coverage in 0 until vendor, "coverage is shown before (outside) the vendor section")
        assertTrue(data.indexOf("R.string.vendor_banner") > data.indexOf("if (vendorOpen) {"), "the vendor values stay behind the banner")
        assertTrue("RingTexts.greyedRow(row)" in data)

        val detail = SourceTree.file("$dir/RingDetailScreen.kt").readText()
        assertTrue("c.pendingPlan?.let" in detail && "Protocol.toHex(packet)" in detail, "the dialog lists the exact packets")
        assertTrue("c.confirmEnableAll()" in detail && "c.cancelEnableAll()" in detail && "c.prepareEnableAll()" in detail)
        assertTrue("R.string.ring_measurements_note" in detail)

        val rings = SourceTree.file("$dir/RingsScreen.kt").readText()
        assertTrue("RingsModel.build(it)" in rings, "the tab's data comes through rememberModel")
        // v0.10: the battery as a glyph filled to the level the ring reported, with its percent in words
        assertTrue("BatteryGlyph(battery.percent" in rings && "RingsModel.batteryText(" in rings)
    }
}
