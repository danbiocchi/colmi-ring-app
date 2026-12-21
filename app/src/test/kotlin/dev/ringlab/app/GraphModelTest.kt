package dev.ringlab.app

import dev.ringlab.app.sensors.AxisRange
import dev.ringlab.app.sensors.Clipped
import dev.ringlab.app.sensors.GraphMath
import dev.ringlab.app.sensors.GraphPoint
import dev.ringlab.app.sensors.Mark
import dev.ringlab.app.sensors.RawCsv
import dev.ringlab.app.sensors.RawRow
import dev.ringlab.app.sensors.Rolling
import dev.ringlab.app.sensors.SensorGraphs
import dev.ringlab.core.LiveHr
import dev.ringlab.core.Protocol
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The data behind the Sensors screen's graphs, the tilt readout and the CSV export. No ring, no Android. */
class GraphModelTest {
    private fun accel(x: Int, y: Int, z: Int): ByteArray =
        pkt("a1 03 %02x %02x %02x %02x %02x %02x".format((x shr 8) and 0xFF, x and 0xFF, (y shr 8) and 0xFF, y and 0xFF, (z shr 8) and 0xFF, z and 0xFF))

    private fun ppg(raw: Int): ByteArray = pkt("a1 02 %02x %02x 36 35 35 87 00 ae".format(raw shr 8, raw and 0xFF))

    private fun spo2(raw: Int): ByteArray = pkt("a1 01 %02x %02x 00 e0 00 67 00 79".format(raw shr 8, raw and 0xFF))

    private fun near(expected: Double, actual: Double?, tolerance: Double = 1e-9) {
        assertNotNull(actual)
        assertTrue(abs(expected - actual) <= tolerance, "expected $expected, got $actual")
    }

    /** The synthetic raw session exported for :core (hex + what the Python tool decoded and wrote to its CSV). */
    private val golden = run {
        val file = listOf("../core/src/test/resources/golden/raw1.json", "core/src/test/resources/golden/raw1.json")
            .map { File(it) }.firstOrNull { it.isFile } ?: error("golden/raw1.json not found from ${File(".").absolutePath}")
        Json.parseToJsonElement(file.readText()).jsonObject
    }
    private val goldenPackets = golden.getValue("packets").jsonArray.map { it.jsonObject }

    // ------------------------------------------------ rolling window

    @Test
    fun theWindowKeepsTheNewest120SamplesOldestFirst() {
        assertEquals(120, GraphMath.WINDOW)
        val window = Rolling<Int>()
        for (i in 1..119) window.add(i)
        assertEquals((1..119).toList(), window.toList())
        for (i in 120..500) window.add(i)
        assertEquals(120, window.size)
        assertEquals((381..500).toList(), window.toList()) // the newest is last = drawn at the right edge
        window.clear()
        assertEquals(emptyList(), window.toList())
    }

    @Test
    fun everyGraphOfASessionRollsAt120() {
        val graphs = SensorGraphs()
        for (n in 0 until 300) {
            val t = n * 1000L
            graphs.onRaw(Protocol.parseRaw(spo2(100 + n))!!, t)
            graphs.onRaw(Protocol.parseRaw(ppg(13_000 + n))!!, t)
            graphs.onRaw(Protocol.parseRaw(accel(n, -n, 8192))!!, t)
            graphs.onRaw(Protocol.parseRaw(pkt("a1 05 %02x %02x".format(n shr 8, n and 0xFF)))!!, t)
            graphs.onHr(LiveHr("1e", 60 + n % 40, null), t)
        }
        val shot = graphs.snapshot()
        assertEquals(listOf(120, 120, 120, 120), listOf(shot.accel.size, shot.ppg.size, shot.spo2.size, shot.hr.size))
        assertEquals(180_000L, shot.accel.first().tMs)
        assertEquals(299_000L, shot.accel.last().tMs)
        assertEquals(13_299.0, shot.ppg.last().value)
        assertEquals(399.0, shot.spo2.last().value)
        near(299 / 8192.0, shot.accel.last().g1)
        near(-299 / 8192.0, shot.accel.last().g2)
        near(1.0, shot.accel.last().g3)
        // a1 05: the newest packet's hex and the u16 at [2..3]
        assertEquals(299, shot.unknownCounter)
        assertEquals(pkt("a1 05 01 2b").hex(), shot.unknownHex)
        assertEquals(60 + 299 % 40, shot.bpm)
        graphs.clear()
        assertEquals(dev.ringlab.app.sensors.GraphSnapshot(), graphs.snapshot())
    }

    @Test
    fun aHeartRatePacketWithoutAValueIsShownAsNoValueAndNotPlotted() {
        val graphs = SensorGraphs()
        graphs.onHr(LiveHr("1e", 0, null), 1000)
        assertNull(graphs.snapshot().bpm)
        assertTrue(graphs.snapshot().hr.isEmpty())
        graphs.onHr(LiveHr("1e", 72, null), 2000)
        assertEquals(72, graphs.snapshot().bpm)
        graphs.onHr(LiveHr("1e", 3, null), 3000) // not a heart rate
        assertNull(graphs.snapshot().bpm)
        assertEquals(listOf(GraphPoint(2000, 72.0)), graphs.snapshot().hr)
    }

    // ------------------------------------------------ scaling

    @Test
    fun autoScaleUsesTheWindowsMinAndMaxWithPaddingAndIgnoresZeros() {
        // a worn ring's PPG: raw 0 in the first packet, then 20,900..21,160
        val axis = assertNotNull(GraphMath.autoScale(listOf(0.0, 21_000.0, 20_900.0, 21_160.0, 21_100.0)))
        near(20_900 - 26.0, axis.low)
        near(21_160 + 26.0, axis.high)
        assertEquals(0.1, GraphMath.AUTO_PADDING)
        // without ignoring the zero the axis would start at 0 and the signal would be a flat line at the top
        assertTrue(axis.low > 20_000)
        assertNull(GraphMath.autoScale(emptyList()))
        assertNull(GraphMath.autoScale(listOf(0.0, 0.0)))
        // one value, or all equal: a span of 1 around it, never a zero-height axis
        assertEquals(AxisRange(99.5, 100.5), GraphMath.autoScale(listOf(100.0)))
        assertEquals(AxisRange(99.5, 100.5), GraphMath.autoScale(listOf(100.0, 0.0, 100.0)))
        // negative values are values
        assertEquals(AxisRange(-12.0, 12.0), GraphMath.autoScale(listOf(-10.0, 10.0)))
    }

    @Test
    fun theLabelsOfANarrowAutoScaledAxisGetADecimalSoNoTwoLinesReadTheSame() {
        // the ring off the finger: the window holds 100 and 101
        val narrow = assertNotNull(GraphMath.autoScale(listOf(100.0, 101.0)))
        assertEquals(listOf("99.9", "100.5", "101.1"), GraphMath.autoTicks(narrow).map { it.second })
        near(100.5, GraphMath.autoTicks(narrow)[1].first)
        assertEquals(listOf("99.5", "100.0", "100.5"), GraphMath.autoTicks(AxisRange(99.5, 100.5)).map { it.second })
        // a worn ring (span 234 in the golden session): whole numbers, as before
        val worn = assertNotNull(GraphMath.autoScale(listOf(20_884.0, 21_118.0)))
        assertEquals(listOf("20861", "21001", "21141"), GraphMath.autoTicks(worn).map { it.second })
        for (axis in listOf(narrow, worn, AxisRange(61.0, 248.0), AxisRange(3.0, 12.9))) {
            assertEquals(3, GraphMath.autoTicks(axis).map { it.second }.toSet().size, "$axis")
        }
    }

    @Test
    fun theSnapshotScalesPpgAndSpo2OnTheirOwnWindows() {
        val graphs = SensorGraphs()
        graphs.onRaw(Protocol.parseRaw(ppg(0))!!, 0) // the first PPG packet of a session is 0
        graphs.onRaw(Protocol.parseRaw(spo2(0))!!, 0)
        assertNull(graphs.snapshot().ppgAxis)
        assertNull(graphs.snapshot().spo2Axis)
        for ((n, raw) in listOf(20_884, 21_058, 20_971).withIndex()) graphs.onRaw(Protocol.parseRaw(ppg(raw))!!, 1000L * (n + 1))
        for ((n, raw) in listOf(61, 248).withIndex()) graphs.onRaw(Protocol.parseRaw(spo2(raw))!!, 1000L * (n + 1))
        val shot = graphs.snapshot()
        assertEquals(4, shot.ppg.size) // the zero stays in the window (it is a packet), it just does not set the scale
        near(20_884 - 17.4, shot.ppgAxis?.low)
        near(21_058 + 17.4, shot.ppgAxis?.high)
        near(61 - 18.7, shot.spo2Axis?.low)
        near(248 + 18.7, shot.spo2Axis?.high)
    }

    @Test
    fun valuesBeyondAFixedAxisAreDrawnOnTheEdgeAndFlagged() {
        assertEquals(2.0, GraphMath.ACCEL_AXIS_G)
        assertEquals(3.0, GraphMath.MAGNITUDE_AXIS_G)
        assertEquals(40.0 to 180.0, GraphMath.HR_AXIS_LOW to GraphMath.HR_AXIS_HIGH)
        assertEquals(Clipped(0.5, false), GraphMath.clip(0.5, -2.0, 2.0))
        assertEquals(Clipped(2.0, false), GraphMath.clip(2.0, -2.0, 2.0)) // on the edge is not beyond it
        assertEquals(Clipped(-2.0, false), GraphMath.clip(-2.0, -2.0, 2.0))
        assertEquals(Clipped(2.0, true), GraphMath.clip(2.001, -2.0, 2.0))
        assertEquals(Clipped(-2.0, true), GraphMath.clip(-3.9, -2.0, 2.0))
        assertEquals(Clipped(3.0, true), GraphMath.clip(5.2, 0.0, 3.0))
        assertEquals(Clipped(180.0, true), GraphMath.clip(200.0, 40.0, 180.0))
        // a hard knock: 16-bit counts reach +-4 g, the axis ends at +-2 g
        val graphs = SensorGraphs()
        graphs.onRaw(Protocol.parseRaw(accel(32767, -32768, 8192))!!, 0)
        val point = graphs.snapshot().accel.single()
        assertTrue(GraphMath.clip(point.g1, -2.0, 2.0).clipped && GraphMath.clip(point.g2, -2.0, 2.0).clipped)
        assertEquals(Clipped(1.0, false), GraphMath.clip(point.g3, -2.0, 2.0))
        near(-4.0, point.g2)
        assertTrue(GraphMath.clip(point.magnitude, 0.0, 3.0).clipped) // |g| = 5.7
    }

    // ------------------------------------------------ marks

    @Test
    fun marksAreNumberedAndSitWhereTheyWerePressedBetweenSamples() {
        val graphs = SensorGraphs()
        for (n in 0..4) graphs.onRaw(Protocol.parseRaw(accel(0, 0, 8192))!!, 1000L * n)
        assertEquals(Mark(1, 4_000), graphs.mark(4_000)) // pressed on the newest sample
        assertEquals(Mark(2, 4_250), graphs.mark(4_250)) // a quarter of a second later, before the next sample
        val times = graphs.snapshot().accel.map { it.tMs }
        assertEquals(4.0, GraphMath.markPosition(times, 4_000))
        assertEquals(4.0, GraphMath.markPosition(times, 4_250)) // nothing newer yet: on the newest sample
        graphs.onRaw(Protocol.parseRaw(accel(0, 0, 8192))!!, 5_000)
        val later = graphs.snapshot()
        assertEquals(listOf(Mark(1, 4_000), Mark(2, 4_250)), later.marks)
        val newTimes = later.accel.map { it.tMs }
        assertEquals(4.0, GraphMath.markPosition(newTimes, 4_000))
        assertEquals(4.25, GraphMath.markPosition(newTimes, 4_250)) // between sample 4 and sample 5, a quarter of the way
        assertEquals(Mark(3, 5_900), graphs.mark(5_900))
    }

    @Test
    fun aMarkScrollsOffWithItsSamplesAndIsTheSameInstantOnEveryGraph() {
        assertNull(GraphMath.markPosition(emptyList(), 1000))
        assertNull(GraphMath.markPosition(listOf(2000, 3000), 1999)) // older than the window: gone
        assertEquals(0.0, GraphMath.markPosition(listOf(2000, 3000), 2000))
        assertEquals(0.5, GraphMath.markPosition(listOf(2000, 3000), 2500))
        assertEquals(1.0, GraphMath.markPosition(listOf(2000, 3000), 9000))
        assertEquals(1.0, GraphMath.markPosition(listOf(2000, 2000, 3000), 2000)) // equal times do not divide by zero
        assertEquals(2.0, GraphMath.markPosition(listOf(2000, 2000, 2000), 2000))
        // Graphs whose samples arrived at different moments place the same mark by its time, not by its index.
        val accelTimes = listOf(1000L, 2000L, 3000L, 4000L)
        val ppgTimes = listOf(2100L, 3100L, 4100L) // one packet fewer, each 100 ms later
        assertEquals(2.5, GraphMath.markPosition(accelTimes, 3500))
        assertEquals(1.4, GraphMath.markPosition(ppgTimes, 3500)!!, 1e-9)
        // after 120 more samples the mark has left the window
        val graphs = SensorGraphs()
        graphs.onRaw(Protocol.parseRaw(accel(0, 0, 8192))!!, 0)
        val mark = graphs.mark(500)
        for (n in 1..120) graphs.onRaw(Protocol.parseRaw(accel(0, 0, 8192))!!, 1000L * n)
        val shot = graphs.snapshot()
        assertEquals(listOf(mark), shot.marks) // still in the session (and in the CSV) ...
        assertNull(GraphMath.markPosition(shot.accel.map { it.tMs }, mark.tMs)) // ... but no longer on the graph
    }

    // ------------------------------------------------ tilt

    @Test
    fun tiltOnKnownVectors() {
        fun tilt(x: Int, y: Int, z: Int) = GraphMath.tilt(GraphMath.countsToG(x), GraphMath.countsToG(y), GraphMath.countsToG(z))
        // lying so that axis 3 reads +1 g: level, not turned
        var t = assertNotNull(tilt(0, 0, 8192))
        near(0.0, t.axis1Deg)
        near(0.0, t.aroundAxis1Deg)
        // axis 1 straight up / straight down
        t = assertNotNull(tilt(8192, 0, 0))
        near(90.0, t.axis1Deg)
        near(0.0, t.aroundAxis1Deg) // undefined there; reads 0
        t = assertNotNull(tilt(-8192, 0, 0))
        near(-90.0, t.axis1Deg)
        // turned a quarter about axis 1: axis 2 reads +1 g, then -1 g
        t = assertNotNull(tilt(0, 8192, 0))
        near(0.0, t.axis1Deg)
        near(90.0, t.aroundAxis1Deg)
        t = assertNotNull(tilt(0, -8192, 0))
        near(-90.0, t.aroundAxis1Deg)
        // upside down: axis 3 reads -1 g
        t = assertNotNull(tilt(0, 0, -8192))
        near(0.0, t.axis1Deg)
        near(180.0, abs(t.aroundAxis1Deg))
        // 45 degrees both ways
        t = assertNotNull(tilt(5793, 0, 5793))
        near(45.0, t.axis1Deg, 1e-6)
        t = assertNotNull(tilt(0, 5793, 5793))
        near(45.0, t.aroundAxis1Deg, 1e-6)
        // the first accelerometer packet of the golden session (ring at rest, 0.997 g)
        t = assertNotNull(tilt(1713, -4486, 6607))
        near(12.1065, t.axis1Deg, 1e-3)
        near(-34.1756, t.aroundAxis1Deg, 1e-3)
    }

    @Test
    fun tiltIsOnlyGivenWhileTheVectorIsGravityAlone() {
        assertEquals(0.85 to 1.15, GraphMath.TILT_MIN_G to GraphMath.TILT_MAX_G)
        assertNotNull(GraphMath.tilt(0.0, 0.0, 0.85))
        assertNotNull(GraphMath.tilt(0.0, 0.0, 1.15))
        assertNull(GraphMath.tilt(0.0, 0.0, 0.849)) // falling / being moved
        assertNull(GraphMath.tilt(0.0, 0.0, 1.151)) // being shaken
        assertNull(GraphMath.tilt(0.0, 0.0, 0.0))
        assertNull(GraphMath.tilt(1.0, 1.0, 1.0)) // 1.73 g
        // the snapshot's tilt is the newest sample's
        val graphs = SensorGraphs()
        assertNull(graphs.snapshot().tilt)
        graphs.onRaw(Protocol.parseRaw(accel(8192, 0, 0))!!, 0)
        near(90.0, graphs.snapshot().tilt?.axis1Deg)
        graphs.onRaw(Protocol.parseRaw(accel(16000, 9000, 0))!!, 1000) // a move: 2.2 g
        assertNull(graphs.snapshot().tilt)
    }

    // ------------------------------------------------ the 16-bit decode on the golden session

    @Test
    fun theRealCaptureReadsOneGAtRestWithThe16BitDecode() {
        val graphs = SensorGraphs()
        for ((n, packet) in goldenPackets.withIndex()) {
            graphs.onRaw(Protocol.parseRaw(hx(packet.getValue("hex").jsonPrimitive.content))!!, n * 250L)
        }
        val shot = graphs.snapshot()
        assertEquals(listOf(31, 31, 33), listOf(shot.accel.size, shot.ppg.size, shot.spo2.size))
        // at rest the vector is 8168 counts = 0.997 g
        near(0.997, shot.accel.first().magnitude, 0.001)
        near(1713 / 8192.0, shot.accel.first().g1)
        near(-4486 / 8192.0, shot.accel.first().g2)
        near(6607 / 8192.0, shot.accel.first().g3)
        // At rest for the first samples, then moved. 24 of the 31 samples are
        // "gravity alone" (0.85..1.15 g) and get a tilt; one knock reached 3.31 g, beyond both fixed axes.
        assertEquals(24, shot.accel.count { GraphMath.tilt(it.g1, it.g2, it.g3) != null })
        assertEquals(1, shot.accel.count { p -> listOf(p.g1, p.g2, p.g3).any { GraphMath.clip(it, -2.0, 2.0).clipped } })
        assertEquals(1, shot.accel.count { GraphMath.clip(it.magnitude, 0.0, 3.0).clipped })
        near(3.312, shot.accel.maxOf { it.magnitude }, 0.001)
        // PPG: first packet 0, then 20,884..21,118; the axis ignores the zero
        assertEquals(0.0, shot.ppg.first().value)
        val axis = assertNotNull(shot.ppgAxis)
        assertTrue(axis.low in 20_800.0..20_884.0 && axis.high in 21_118.0..21_200.0, "$axis")
        // a1 05: the counter that rises from 0x0050
        assertEquals(0x0078, shot.unknownCounter) // the last packet, received after the off
        assertEquals(0x0050, GraphMath.unknownCounter(goldenPackets.filter { it.getValue("kind").jsonPrimitive.content == "unknown" }[1].getValue("hex").jsonPrimitive.content))
    }

    // ------------------------------------------------ the raw_samples table

    @Test
    fun theRawSamplesTableHasOneColumnPerCsvFieldAndItsSqlIsWhatSqliteWasCheckedWith() {
        val t = dev.ringlab.app.data.RawSamplesTable
        // This exact text was run against SQLite (create twice, index, insert, select) when it was written.
        assertEquals(
            "CREATE TABLE IF NOT EXISTS raw_samples (id INTEGER PRIMARY KEY, device_id INTEGER NOT NULL REFERENCES devices(id), " +
                "t_utc TEXT NOT NULL, elapsed_ms INTEGER NOT NULL, kind TEXT NOT NULL, hex TEXT NOT NULL, " +
                "\"raw\" INTEGER, \"max\" INTEGER, \"min\" INTEGER, \"diff\" INTEGER, \"b5\" INTEGER, \"b7\" INTEGER, \"b9\" INTEGER, " +
                "\"x12\" INTEGER, \"y12\" INTEGER, \"z12\" INTEGER, \"gx12\" REAL, \"gy12\" REAL, \"gz12\" REAL, \"mag12\" REAL, " +
                "\"x16\" INTEGER, \"y16\" INTEGER, \"z16\" INTEGER, \"mag16\" REAL, \"sub\" INTEGER, \"bpm\" INTEGER, " +
                "\"g1\" REAL, \"g2\" REAL, \"g3\" REAL, \"g\" REAL, \"u16\" INTEGER, \"mark\" INTEGER)",
            t.CREATE,
        )
        assertEquals(
            "INSERT INTO raw_samples (device_id, t_utc, elapsed_ms, kind, hex, " + RawCsv.FIELDS.joinToString(", ") { "\"$it\"" } +
                ") VALUES (" + List(5 + RawCsv.FIELDS.size) { "?" }.joinToString(", ") + ")",
            t.INSERT,
        )
        assertEquals(31, t.INSERT.count { it == '?' })
        assertTrue(t.INTEGER_FIELDS.all { it in RawCsv.FIELDS })
        // every decoded field of every kind of row has a column, and a whole number goes to a whole-number column
        val rows = goldenPackets.map { RawRow.of(Protocol.parseRaw(hx(it.getValue("hex").jsonPrimitive.content))!!, "t", 0) } +
            RawRow.ofHr(LiveHr("1e", 72, null), "", "t", 0) + RawRow.ofMark(Mark(1, 0), "t")
        for (row in rows) for ((name, value) in row.fields) {
            assertTrue(name in RawCsv.FIELDS, name)
            assertEquals(value is Int, name in t.INTEGER_FIELDS, "${row.kind} $name")
        }
    }

    // ------------------------------------------------ CSV

    @Test
    fun theCsvStartsWithThePythonToolsColumnsInItsOrder() {
        val python = golden.getValue("csv_columns").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(python, RawCsv.COLUMNS.take(python.size))
        assertEquals(listOf("g1", "g2", "g3", "g", "u16", "mark"), RawCsv.COLUMNS.drop(python.size))
        assertEquals(30, RawCsv.COLUMNS.size)
    }

    @Test
    fun everyPacketOfTheRealCaptureGivesThePythonToolsCsvCells() {
        for (packet in goldenPackets) {
            val sample = Protocol.parseRaw(hx(packet.getValue("hex").jsonPrimitive.content))!!
            val cells = RawCsv.line(RawRow.of(sample, "2024-12-04T01:00:41.144000Z", 189)).split(",")
            assertEquals(30, cells.size)
            assertEquals(listOf("2024-12-04T01:00:41.144000Z", "0.189"), cells.take(2))
            // kind, hex and the 20 Python fields: text for text what `ringlab raw --csv` wrote
            assertEquals(packet.getValue("csv").jsonPrimitive.content, cells.subList(2, 24).joinToString(","))
        }
    }

    @Test
    fun theCsvOfASessionHasPacketsHeartRateAndMarksWithTheirDecodedFields() {
        val accelRow = RawRow.of(Protocol.parseRaw(hx("a10306b1ee7a19cf00000000000000ab"))!!, "2024-12-04T01:00:41.144000Z", 189)
        val rows = listOf(
            RawRow.of(Protocol.parseRaw(hx("a101000000d2005c006e01000000003f"))!!, "2024-12-04T01:00:41.144000Z", 189),
            RawRow.of(Protocol.parseRaw(hx("a1025272527e519400ea000000000006"))!!, "2024-12-04T01:00:41.144100Z", 189),
            accelRow,
            RawRow.of(Protocol.parseRaw(hx("a105007800000000000000010000001f"))!!, "2024-12-04T01:00:41.145000Z", 190),
            RawRow.ofHr(LiveHr("1e", 72, null), "", "2024-12-04T01:00:41.500000Z", 545),
            RawRow.ofMark(Mark(1, 61_007), "2024-12-04T01:01:42.000000Z"),
        )
        val csv = RawCsv.build(rows)
        val lines = csv.split("\r\n")
        assertEquals(8, lines.size) // header, six rows, and the empty string after the last line end
        assertEquals("", lines.last())
        assertEquals(
            "t_utc,elapsed_s,kind,hex,raw,max,min,diff,b5,b7,b9,x12,y12,z12,gx12,gy12,gz12,mag12,x16,y16,z16,mag16,sub,bpm,g1,g2,g3,g,u16,mark",
            lines[0],
        )
        assertEquals("2024-12-04T01:00:41.144000Z,0.189,spo2,a101000000d2005c006e01000000003f,0,,,,210,92,110,,,,,,,,,,,,,,,,,,,", lines[1])
        assertEquals("2024-12-04T01:00:41.144100Z,0.189,ppg,a1025272527e519400ea000000000006,21106,21118,20884,234,,,,,,,,,,,,,,,,,,,,,,", lines[2])
        // the accelerometer: both decodes as the Python tool writes them, then the app's g values from the 16-bit one
        assertEquals(
            "2024-12-04T01:00:41.144000Z,0.189,accel,a10306b1ee7a19cf00000000000000ab,,,,,,,," +
                "415,97,-278,0.810547,0.189453,-0.542969,0.993828,1713,-4486,6607,8167.681066,,," +
                "0.209106,-0.547607,0.806519,0.997031,,",
            lines[3],
        )
        // a1 05: the sub-byte and the u16 at [2..3] (0x0078 = 120)
        assertEquals("2024-12-04T01:00:41.145000Z,0.190,unknown,a105007800000000000000010000001f,,,,,,,,,,,,,,,,,,,5,,,,,,120,", lines[4])
        assertEquals("2024-12-04T01:00:41.500000Z,0.545,hr,,,,,,,,,,,,,,,,,,,,,72,,,,,,", lines[5])
        assertEquals("2024-12-04T01:01:42.000000Z,61.007,mark,,,,,,,,,,,,,,,,,,,,,,,,,,,1", lines[6])
        assertTrue(lines.dropLast(1).all { it.count { ch -> ch == ',' } == 29 }) // every line has all 30 columns
        // what a row keeps for the database: the same names
        assertEquals(setOf("x12", "y12", "z12", "gx12", "gy12", "gz12", "mag12", "x16", "y16", "z16", "mag16", "g1", "g2", "g3", "g"), accelRow.fields.keys)
        assertTrue(rows.all { row -> row.fields.keys.all { it in RawCsv.FIELDS } })
        assertEquals("t_utc,elapsed_s,kind,hex," + RawCsv.FIELDS.joinToString(",") + "\r\n", RawCsv.build(emptyList()))
    }
}
