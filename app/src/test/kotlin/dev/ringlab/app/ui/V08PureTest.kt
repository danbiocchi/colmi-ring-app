package dev.ringlab.app.ui

import dev.ringlab.app.science.GateView
import dev.ringlab.app.ui.Said.said
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** StatusKindTest: each known prefix maps to its kind; unknown text is QUIET; nothing of the text is lost. */
class StatusKindTest {
    @Test
    fun knownPrefixesMapToTheirKind() {
        assertEquals(StatusKind.ALERT, StatusKinds.classify("Sync failed: the ring did not answer."))
        assertEquals(StatusKind.ALERT, StatusKinds.classify("Scan failed (code 2)."))
        assertEquals(StatusKind.ALERT, StatusKinds.classify("Could not find R09_TEST."))
        assertEquals(StatusKind.ALERT, StatusKinds.classify("Error: timeout"))
        assertEquals(StatusKind.ALERT, StatusKinds.classify("Bluetooth is off."))
        assertEquals(StatusKind.WARN, StatusKinds.classify("Sync was cut short after 3 days."))
        assertEquals(StatusKind.PROGRESS, StatusKinds.classify("Sync: day 2 of 7"))
        assertEquals(StatusKind.PROGRESS, StatusKinds.classify("Connecting…"))
        assertEquals(StatusKind.QUIET, StatusKinds.classify("Synced 09:12"))
        assertEquals(StatusKind.QUIET, StatusKinds.classify(""))
    }

    @Test
    fun titleAndBodyKeepEveryWord() {
        for (t in listOf("Sync failed: the ring did not answer.", "Could not find R09_TEST. Touch it to its charger.", "Sync was cut short after 3 days.")) {
            val title = said(StatusKinds.title(t)!!)
            val body = StatusKinds.body(t)
            assertTrue(t.startsWith(title), t)
            assertTrue(t.endsWith(body), t)
        }
        assertEquals("Could not find R09_TEST", StatusKinds.title("Could not find R09_TEST. Touch it to its charger."))
        assertNull(StatusKinds.title("Synced 09:12"))
        assertEquals("Synced 09:12", StatusKinds.body("Synced 09:12"))
    }
}

/** GateFormatTest (LK): unlocked faces, the shortHave map, unknown text unchanged, the 8.1 lock form. */
class GateFormatTest {
    private fun gate(id: String, passed: Boolean, need: String, have: String) =
        GateView(gate = id, passed = passed, have = have, need = need, unlocks = "something")

    @Test
    fun unlockedFaces() {
        assertEquals(GateFormat.Unlocked("unlocked · 41 nights (needs 14)", null), GateFormat.unlocked("41 of 14 nights"))
        assertEquals(GateFormat.Unlocked("unlocked", "9 days in a row, 89% valid"), GateFormat.unlocked("9 days in a row, 89% valid."))
    }

    @Test
    fun shortHaveMap() {
        assertEquals("none", GateFormat.shortHave("no raw capture checked yet"))
        assertEquals("none", GateFormat.shortHave("no raw capture stored yet."))
        assertEquals("0 of 14", GateFormat.shortHave("0 of 14 nights"))
        assertEquals("none", GateFormat.shortHave("0 chest-strap nights and 0 mornings; raw capture locked"))
        assertEquals("3 nights and 2 mornings", GateFormat.shortHave("3 chest-strap nights and 2 mornings"))
        assertEquals("0 nights", GateFormat.shortHave("0 logger nights; not validated on this ring"))
        assertEquals("1 of 3 paces", GateFormat.shortHave("1 of 3 paces; not calibrated"))
        assertEquals("something the map does not know", GateFormat.shortHave("something the map does not know"))
    }

    @Test
    fun lockedShortKeepsTheForm() {
        val g = gate("raw_25hz", false, "3 raw captures at 25 samples per second with no dropped samples, 30 minutes in all.", "no raw capture checked yet")
        val face = said(GateFormat.lockedShort(g))
        assertEquals("Locked: needs 3 clean fast captures. So far: none.", face)
        assertTrue(GateFormat.lockedDetail(g).startsWith("Needs: 3 raw captures at 25 samples per second"))
        val unknown = gate("new_gate", false, "a new thing.", "2 of 5 things")
        assertEquals("Locked: needs a new thing. So far: 2 of 5 things.", GateFormat.lockedShort(unknown))
    }
}

/** DataDaysTest: every line lands in exactly one block; titles; only the vendor minutes go. */
class DataDaysTest {
    private val today = LocalDate.of(2026, 12, 14)
    private val text = listOf(
        "2026-12-14 (so far)",
        "  Heart rate: 59–83 bpm, median 68 (233 readings, 8 greyed)",
        "  Steps:      9,628 so far (ring count, rough estimate)",
        "2026-12-13",
        "  Sleep:      in bed about 22:53–08:00 (±30 / ±82 min; ring's record, not checked; ○ rough estimate)",
        "              still until 08:00; ring's record ends 06:38 (uncertain)",
        "",
        "  no readings 02:00–07:00",
    ).joinToString("\n")

    @Test
    fun splitKeepsEveryLineOnce() {
        val days = DataDays.split(text, today)
        assertEquals(2, days.size)
        val back = days.flatMap { listOf(it.head) + it.rows }
        assertEquals(text.split("\n"), back)
        assertEquals("Mon 14 Dec · so far", days[0].title)
        assertEquals("Sun 13 Dec", days[1].title)
        assertEquals("Mon 15 Dec 2025", DataDays.title("2025-12-15", today))
    }

    @Test
    fun stripVendorMinutesRemovesOnlyTheGroup() {
        assertEquals(
            "Sleep:      22:53 -> 06:38, asleep 7 h 31 min",
            DataDays.stripVendorMinutes("Sleep:      22:53 -> 06:38, asleep 7 h 31 min (minutes: awake 14, deep 70, light 280, rem 101)"),
        )
        assertEquals("HR: 62 bpm (vendor)", DataDays.stripVendorMinutes("HR: 62 bpm (vendor)"))
    }
}

/** FormatsTest: deltas, energy rounding, day labels, en dash ranges. */
class FormatsTest {
    @Test
    fun deltas() {
        assertEquals("+0 bpm", Formats.signedBpm(0.2))
        assertEquals("+0 bpm", Formats.signedBpm(-0.4))
        assertEquals("+2 bpm", Formats.signedBpm(2.0))
        assertEquals("-1 bpm", Formats.signedBpm(-1.0))
        assertEquals("+7", Formats.signedWhole(6.6))
    }

    @Test
    fun energyAndDays() {
        assertEquals("~2,300 kcal", Formats.energy(2310.0))
        assertEquals("Mon 14 Dec", Formats.dayLabel(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 20)))
        assertEquals("Sun 14 Dec 2025", Formats.dayLabel(LocalDate.of(2025, 12, 14), LocalDate.of(2026, 1, 2)))
        assertEquals("22:53–08:00", Formats.range("22:53", "08:00"))
    }
}

/** ScienceTextGapTest: a whole-day gap is said as one; a gap never repeats the causes inline. */
class ScienceTextGapTest {
    @Test
    fun wholeDayGap() {
        assertEquals("no readings all day", said(ScienceText.gap("00:00", "00:00")))
        assertEquals("no readings 02:10–03:40", said(ScienceText.gap("02:10", "03:40")))
        assertFalse("charger" in ScienceText.gap("02:10", "03:40"))
        assertTrue(said(ScienceText.GAP_WHY).contains(ScienceText.GAP_CAUSES))
    }
}
