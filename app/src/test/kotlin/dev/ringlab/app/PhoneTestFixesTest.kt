@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.DeviceInfoText
import dev.ringlab.app.ble.RingConnection
import dev.ringlab.app.data.HomeData
import dev.ringlab.app.data.HomeSummary
import dev.ringlab.app.data.Summaries
import dev.ringlab.app.sync.TABLE_WIDTH
import dev.ringlab.app.sync.syncRing
import dev.ringlab.core.Protocol
import dev.ringlab.core.Sample
import dev.ringlab.core.SleepSession
import dev.ringlab.core.SleepStage
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.datetime.LocalDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the first test on a real phone showed, as rules. */
class PhoneTestFixesTest {
    private val zone = ZoneOffset.ofHours(-5)

    // ---------------------------------------------- hardware / firmware string

    @Test
    fun deviceInfoTextIsNeverCutShort() {
        fun text(s: String) = s.toByteArray(Charsets.UTF_8)
        assertEquals("RT11CR_V1.0", DeviceInfoText.decode(text("RT11CR_V1.0")))
        assertEquals("RT11CR_1.00.08_250514", DeviceInfoText.decode(text("RT11CR_1.00.08_250514")))
        // padded the way a fixed-size firmware field is: NULs, spaces, line ends
        assertEquals("RT11CR_V1.0", DeviceInfoText.decode(text("RT11CR_V1.0\u0000\u0000\u0000\u0000\u0000")))
        assertEquals("RT11CR_V1.0", DeviceInfoText.decode(text("\u0000 RT11CR_V1.0 \r\n")))
        // a NUL in the MIDDLE must not end the string (a C-style reader would show "RT11")
        assertEquals("RT11CR_V1.0", DeviceInfoText.decode(text("RT11\u0000CR_V1.0")))
        assertEquals("RT09CR2_V3.0", DeviceInfoText.decode(text("RT09CR2_V3.0")))
        assertNull(DeviceInfoText.decode(null))
        assertNull(DeviceInfoText.decode(ByteArray(0)))
        assertNull(DeviceInfoText.decode(ByteArray(8)))
        assertNull(DeviceInfoText.decode(text("  \r\n")))
        // and the model is still recognised from it
        assertEquals("R12", Protocol.ringModelFromHardware(DeviceInfoText.decode(text("RT11CR_V1.0\u0000"))))
    }

    // ------------------------------------------------------------- sleep rule

    /** A sleep big-data frame with one night ending today. */
    private fun sleepFrame(startMin: Int, endMin: Int, stages: List<Pair<Int, Int>>): ByteArray {
        var body = byteArrayOf((startMin and 0xFF).toByte(), (startMin shr 8).toByte(), (endMin and 0xFF).toByte(), (endMin shr 8).toByte())
        for ((stage, minutes) in stages) body += byteArrayOf(stage.toByte(), minutes.toByte())
        return big(0x27, byteArrayOf(1, 0, body.size.toByte()) + body)
    }

    private suspend fun TestScope.syncWithSleep(frame: ByteArray, store: MemoryStore) = run {
        val golden = Golden("empty-sync")
        val link = FakeLink(backgroundScope)
        golden.answerByShape(link)
        val normal = link.onWrite
        link.onWrite = { char, data ->
            if ((data[0].toInt() and 0xFF) == 0xBC && (data[1].toInt() and 0xFF) == 0x27) listOf(Protocol.CHAR_NOTIFY_V2 to frame) else normal(char, data)
        }
        val c = RingConnection(link, testTimeSource)
        c.start()
        golden to syncRing(c, store, golden.now, golden.zone, days = 0, timeSource = testTimeSource)
    }

    @Test
    fun theUnwornRingsNightIsNotStoredAsSleepAndTheWarningIsKept() = runTest {
        // What the R12 that was never worn sent: 18:00 -> 15:59, 17 minutes of stages.
        val store = MemoryStore()
        val (_, report) = syncWithSleep(sleepFrame(18 * 60, 15 * 60 + 59, listOf(2 to 17)), store)
        val sleep = report.types.getValue("sleep")
        assertEquals(1, sleep.requested)
        assertEquals(1, sleep.answered)
        assertEquals(0, sleep.samples)
        assertTrue(store.sleeps.isEmpty())
        assertEquals(2, sleep.warnings.size, sleep.warnings.toString())
        assertTrue("has stages adding up to 17 min, but start/end are 1319 min apart" in sleep.warnings[0]) // the old warning
        assertTrue("is not sleep" in sleep.warnings[1] && "NOT stored" in sleep.warnings[1], sleep.warnings[1])
        assertTrue("is not sleep" in report.format())
    }

    @Test
    fun aRealNightIsStillStored() = runTest {
        val store = MemoryStore()
        val (golden, report) = syncWithSleep(sleepFrame(55, 7 * 60 + 45, listOf(2 to 200, 3 to 110, 4 to 100)), store)
        assertTrue(golden.now.hour >= 8, "the capture was taken after the night ended")
        assertEquals(1, report.types.getValue("sleep").samples)
        assertEquals(emptyList(), report.types.getValue("sleep").warnings)
        assertEquals(1, store.sleeps.size)
    }

    @Test
    fun aGarbageSessionAlreadyInTheDatabaseIsNotShownAsSleep() {
        // Stored by the first app version, before the rule existed.
        val store = MemoryStore()
        val id = store.upsertDevice("AA:BB:CC:DD:E0:0A", "COLMI R12_E00A", "R12", null, null)
        val garbage = SleepSession(
            LocalDateTime(2026, 11, 30, 18, 0), LocalDateTime(2026, 12, 1, 15, 59),
            listOf(SleepStage("light", LocalDateTime(2026, 11, 30, 18, 0), 17)),
        )
        store.addSleep(id, null, listOf(garbage), zone)
        val day = java.time.LocalDate.of(2026, 12, 1)
        val morning = java.time.LocalDateTime.of(2026, 12, 1, 10, 0)
        val evening = java.time.LocalDateTime.of(2026, 12, 1, 22, 0)
        assertNull(Summaries.daily(store, id, day, morning).sleep) // it ends in the future
        assertNull(Summaries.daily(store, id, day, evening).sleep) // 17 of 1319 minutes
        assertNull(Summaries.daily(store, id, day).sleep)
        assertEquals("it ends in the future", Summaries.storedSleepProblem(store.sleeps.values.single(), morning))
        assertTrue("  Sleep:      no data" in Summaries.format(Summaries.daily(store, id, day, evening)))
        assertFalse(Summaries.daily(store, id, day, evening).hasData)

        // a real night next to it is shown
        val real = SleepSession(
            LocalDateTime(2026, 12, 1, 0, 35), LocalDateTime(2026, 12, 1, 7, 20),
            listOf(SleepStage("light", LocalDateTime(2026, 12, 1, 0, 35), 250), SleepStage("deep", LocalDateTime(2026, 12, 1, 4, 45), 155)),
        )
        store.addSleep(id, null, listOf(real), zone)
        val shown = assertNotNull(Summaries.daily(store, id, day, morning).sleep)
        assertEquals(1, shown.sessions)
        assertEquals(405, shown.minutesAsleep)
        assertEquals(java.time.LocalDateTime.of(2026, 12, 1, 0, 35), shown.start)
    }

    // ------------------------------------------------- days without any data

    private fun hr(day: Int, hour: Int, minute: Int, bpm: Int, metric: String = "hr") =
        Sample(metric, LocalDateTime(2026, 12, day, hour, minute), if (metric == "hr") 300 else 1, bpm.toDouble())

    @Test
    fun theDataScreenListsOnlyDaysThatHoldAValueNewestFirst() {
        val store = MemoryStore()
        val id = store.upsertDevice("AA:BB:CC:DD:E0:0A", "COLMI R12_E00A", "R12", null, null)
        val today = java.time.LocalDate.of(2026, 12, 7)
        assertEquals(emptyList(), Summaries.recentDays(store, id, today, 7)) // a ring never worn: no "no data" x7

        store.addSamples(id, null, listOf(hr(7, 9, 0, 62), hr(7, 9, 5, 64), hr(4, 23, 55, 58)), zone)
        store.addSamples(id, null, listOf(Sample("steps", LocalDateTime(2026, 12, 2, 12, 0), 900, 420.0)), zone)
        store.addSamples(id, null, listOf(hr(5, 8, 0, 71, "hr_live")), zone) // a day with only live readings counts
        store.addSamples(id, null, listOf(hr(1, 8, 0, 70)), zone) // 12-01 is the oldest of the seven days
        val days = Summaries.recentDays(store, id, today, 7)
        assertEquals(listOf("2026-12-07", "2026-12-05", "2026-12-04", "2026-12-02", "2026-12-01"), days.map { it.date.toString() })
        assertTrue(days.all { it.hasData })
        assertEquals(2, days[0].hrCount)
        assertEquals(0, days[1].hrCount)
        assertEquals(1, days[1].liveCount)
        val text = days.joinToString("\n") { Summaries.format(it) }
        assertFalse("2026-12-06" in text || "2026-12-03" in text)
        assertTrue("  Live HR:    71-71 bpm, avg 71 (1 readings)" in text)
        // live readings stay out of the day's heart-rate figures
        assertTrue("2026-12-05\n  Heart rate: no data" in text)
        // an older day is outside the window
        assertEquals(listOf("2026-12-07"), Summaries.recentDays(store, id, today, 1).map { it.date.toString() })
    }

    // ------------------------------------------------------------ home screen

    @Test
    fun theHomeScreenReadsTheDatabaseWithoutARing() {
        val store = MemoryStore()
        val now = java.time.LocalDateTime.of(2026, 12, 1, 14, 20)
        assertEquals(HomeData(), HomeSummary.build(store, null, now, zone))
        val id = store.upsertDevice("AA:BB:CC:DD:E0:0A", "COLMI R12_E00A", "R12", null, null)
        val empty = HomeSummary.build(store, id, now, zone)
        assertEquals("Last stored: nothing yet", empty.lastStored)
        assertEquals("Today: no readings yet", empty.today)
        assertEquals("", empty.liveToday)
        assertEquals("Last night: no sleep stored", empty.sleep)
        assertEquals(emptyList(), empty.recent)

        store.addSamples(
            id, null,
            listOf(hr(1, 11, 15, 90), hr(1, 11, 25, 58), hr(1, 13, 55, 75), hr(1, 14, 5, 62), hr(1, 8, 0, 48), hr(1, 14, 25, 99)),
            zone,
        )
        store.addSleep(
            id, null,
            listOf(
                SleepSession(
                    LocalDateTime(2026, 12, 1, 0, 35), LocalDateTime(2026, 12, 1, 7, 20),
                    listOf(
                        SleepStage("light", LocalDateTime(2026, 12, 1, 0, 35), 228), SleepStage("deep", LocalDateTime(2026, 12, 1, 4, 23), 104),
                        SleepStage("rem", LocalDateTime(2026, 12, 1, 6, 7), 70), SleepStage("awake", LocalDateTime(2026, 12, 1, 7, 17), 3),
                    ),
                ),
            ),
            zone,
        )
        var home = HomeSummary.build(store, id, now, zone)
        // 14:25 is stored but lies after "now" (cannot happen on a phone; it must not confuse the list)
        assertEquals(listOf("14:05   62  ██████", "13:55   75  █████████", "11:25   58  █████"), home.recent)
        // v0.6: 48 and 99 lie in the ring's fallback bands without corroboration: greyed, not in the range or the median
        assertEquals("Today: 58–90 bpm, median 69 (6 readings, 2 greyed)", home.today)
        assertEquals("Last night: 00:35 -> 07:20, asleep 6 h 42 min", home.sleep)
        assertEquals("", home.recentLegend) // no greyed row in the last three hours yet
        assertTrue(home.recent.none { "light" in it || "deep" in it || "rem" in it }) // no stage minutes

        val later = java.time.LocalDateTime.of(2026, 12, 1, 14, 39)
        home = HomeSummary.build(store, id, later, zone)
        // v0.6: a greyed reading never becomes the headline value; the newest usable one is shown
        assertEquals("Last stored: 62 bpm, 34 min ago (a newer reading 14 min ago is greyed: may be filled in by the ring's software)", home.lastStored)
        assertEquals("14:25   99  █████████████ ~", home.recent.first()) // greyed: may be filled in by the ring's software
        assertEquals("greyed = may be filled in by the ring's software", home.recentLegend)
        assertEquals(3, home.recent.size) // 11:25 has dropped out: the three hours now start at 11:39
        assertEquals("", home.liveToday)

        // a live reading is newer than the 5-minute history
        store.addSamples(id, null, listOf(Sample("hr_live", LocalDateTime(2026, 12, 1, 14, 38, 30), 1, 66.0)), zone)
        home = HomeSummary.build(store, id, later, zone)
        assertEquals("Last stored: 66 bpm, just now (live)", home.lastStored)
        assertEquals("Live today (ring estimate): 66-66 bpm, avg 66 (1 readings)", home.liveToday)
        assertEquals("Today: 58–90 bpm, median 69 (6 readings, 2 greyed)", home.today) // unchanged by live readings
        assertEquals(3, home.recent.size) // the strip is the 5-minute history only

        // the next morning: yesterday's readings are old, today is empty
        val nextDay = java.time.LocalDateTime.of(2026, 12, 2, 9, 0)
        home = HomeSummary.build(store, id, nextDay, zone)
        assertEquals("Last stored: 66 bpm, 18 h 21 min ago (live)", home.lastStored)
        assertEquals("Today: no readings yet", home.today)
        assertEquals("Last night: no sleep stored", home.sleep)
        assertEquals(emptyList(), home.recent)
    }

    @Test
    fun agesAndBarsReadPlainly() {
        assertEquals("just now", HomeSummary.age(0))
        assertEquals("just now", HomeSummary.age(-3))
        assertEquals("1 min ago", HomeSummary.age(1))
        assertEquals("59 min ago", HomeSummary.age(59))
        assertEquals("1 h 00 min ago", HomeSummary.age(60))
        assertEquals("2 h 05 min ago", HomeSummary.age(125))
        assertEquals("2 days ago", HomeSummary.age(2 * 24 * 60 + 5))
        assertEquals(1, HomeSummary.bar(20).length)
        assertEquals(6, HomeSummary.bar(62).length)
        assertEquals(24, HomeSummary.bar(250).length)
    }

    // ------------------------------------------------- nothing runs off the screen

    @Test
    fun theSyncTableFitsAPhoneScreenAndShowsTheWholeHardwareString() = runTest {
        val golden = Golden("empty-sync")
        val link = FakeLink(backgroundScope).apply {
            name = "COLMI R12_E00A"
            hardware = "RT11CR_V1.0"
            firmware = "RT11CR_1.00.08_250514"
        }
        golden.answerByShape(link)
        val c = RingConnection(link, testTimeSource)
        c.start()
        val report = syncRing(c, MemoryStore(), golden.now, golden.zone, days = 7, timeSource = testTimeSource)
        val lines = report.format().lines()
        assertTrue("Hardware: RT11CR_V1.0" in lines) // on a line of its own, not at the far end of a long one
        assertTrue("Firmware: RT11CR_1.00.08_250514" in lines)
        val table = lines.filter { line -> line.startsWith("DATA ") || report.types.keys.any { line.startsWith("$it ") } }
        assertEquals(1 + report.types.size, table.size)
        assertTrue(table.all { it.length == TABLE_WIDTH }, table.joinToString("\n"))
        // Everything above the warnings fits 45 monospace characters (a 360 dp wide phone shows about 52).
        val head = lines.takeWhile { !it.startsWith("Warnings") && !it.startsWith("NOTE") }
        assertTrue(head.all { it.length <= 52 }, head.filter { it.length > 52 }.joinToString("\n"))
    }

    // ---------------------------------------------- the automatic reconnect

    @Test
    fun theAutomaticReconnectOnlyEverMatchesTheRememberedAddress() {
        // An R09 advertises the generic name "COLMI Ring 2": another ring with the same
        // name must never be opened (and get its clock set) by the app on its own.
        val mine = SavedRing("AA:BB:CC:DD:E0:07", "COLMI Ring 2")
        assertTrue(RingController.isRememberedRing("AA:BB:CC:DD:E0:07", mine))
        assertTrue(RingController.isRememberedRing("AA:BB:CC:DD:E0:07".lowercase(), mine))
        assertFalse(RingController.isRememberedRing("AA:BB:CC:DD:E0:08", mine)) // same name, other ring
        assertFalse(RingController.isRememberedRing("", mine))
        // The matcher takes no name at all, and the scan code does not compare names.
        val source = java.io.File("src/main/kotlin/dev/ringlab/app/RingController.kt").readText()
        assertFalse("sameName" in source)
        assertFalse(Regex("""candidate\.name\s*==""").containsMatchIn(source))
    }
}
