package dev.ringlab.app.science

import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EngineSupportTest {

    @Test
    fun `flat JSON round trip keeps text, numbers, booleans and nulls`() {
        val text = FlatJson.encode(linkedMapOf("a" to "x \"q\" \\ \n", "n" to 5, "d" to 0.25, "w" to 3.0, "b" to true, "z" to null, "nan" to Double.NaN))
        assertEquals("""{"a":"x \"q\" \\ \n","n":5,"d":0.25,"w":3,"b":true,"z":null,"nan":null}""", text)
        val back = FlatJson.decode(text)
        assertEquals("x \"q\" \\ \n", back["a"])
        assertEquals(5, back.int("n"))
        assertEquals(0.25, back.dbl("d"))
        assertTrue(back.bool("b"))
        assertEquals(null, back["z"])
        assertTrue(back.containsKey("z"))
        assertEquals(emptyMap(), FlatJson.decode(null))
        assertEquals(emptyMap(), FlatJson.decode("{}"))
    }

    @Test
    fun `time helpers convert between stored UTC text and the local time line`() {
        assertEquals(LocalDate.of(2026, 12, 4).toEpochDay() * 1440 + 23 * 60 + 10, EngineTime.localMin("2026-12-04T22:10:00Z", 60))
        assertEquals(EngineTime.localMin("2026-12-04T22:10:00Z", 60), EngineTime.localMin("2026-12-04T22:10:59.123456Z", 60))
        val berlin = ZoneId.of("Europe/Berlin")
        val local = LocalDate.of(2026, 7, 1).toEpochDay() * 1440 + 12 * 60
        assertEquals("2026-07-01T10:00:00Z", EngineTime.utcOf(local, berlin))
        assertEquals(local, EngineTime.localMin("2026-07-01T10:00:00Z", berlin))
        assertEquals("23:10", EngineTime.hhmm(-50))
        assertEquals("2026-12-04", EngineTime.iso(EngineTime.epochDay("2026-12-04")))
    }

    @Test
    fun `profile text round trip`() {
        val p = UserProfile(true, 1988, 180, 78.5)
        assertEquals("sex=m;birth=1988;cm=180;kg=78.5", ScienceEngine.encodeProfile(p))
        assertEquals(p, ScienceEngine.decodeProfile("sex=m;birth=1988;cm=180;kg=78.5"))
        assertEquals(null, ScienceEngine.decodeProfile("sex=x;birth=1988;cm=180;kg=78.5"))
        assertEquals(null, ScienceEngine.decodeProfile(null))
    }

    @Test
    fun `temperature follows the hardware string, and the stored model only when the hardware string is missing`() {
        val t = ScienceEngine.Companion
        assertTrue(t.hasTemperatureSensor("RT09_V3.0", null))
        assertTrue(t.hasTemperatureSensor("R09", "R12"), "a stored R09 hardware string decides")
        assertTrue(t.hasTemperatureSensor(null, "R09"), "hardware missing (DIS read failed): the advertised model decides")
        assertTrue(t.hasTemperatureSensor("  ", "R09"), "a blank hardware string counts as missing")
        assertEquals(false, t.hasTemperatureSensor("RT11CR", "R09"), "an R12-style hardware string never gives temperature")
        assertEquals(false, t.hasTemperatureSensor("RT12_V2", null))
        assertEquals(false, t.hasTemperatureSensor(null, "R12"))
        assertEquals(false, t.hasTemperatureSensor(null, null))
        assertEquals(false, t.hasTemperatureSensor(null as dev.ringlab.app.data.StoredDevice?))
    }

    @Test
    fun `the engine writes and shows temperature for a ring whose hardware string is missing but whose model is R09`() {
        for ((hw, model, want) in listOf(Triple(null, "R09", true), Triple("RT11CR", "R09", false), Triple(null, null, false))) {
            val f = ScienceFixture()
            val d2 = f.extra.upsertDevice("CC:DD", null, model, hw, "fw1")
            f.history(4, temp = true, device = d2)
            f.recompute(device = d2)
            assertEquals(want, f.engine.hasTemperature(d2), "hw=$hw model=$model")
            assertEquals(want, f.nightly(dev.ringlab.core.science.Metrics.TEMP, f.today.minusDays(1), d2) != null, "temperature rows for hw=$hw model=$model")
        }
    }

    /** The engine never reaches the ring: no import from ble, sync, sensors, live, settings or core.Protocol. */
    @Test
    fun `science sources import nothing that can talk to a ring`() {
        val dir = sequenceOf(File("src/main/kotlin/dev/ringlab/app/science"), File("app/src/main/kotlin/dev/ringlab/app/science"))
            .firstOrNull { it.isDirectory } ?: error("science sources not found from ${File(".").absolutePath}")
        val forbidden = listOf("dev.ringlab.app.ble", "dev.ringlab.app.sync", "dev.ringlab.app.sensors", "dev.ringlab.app.live",
            "dev.ringlab.app.settings", "dev.ringlab.core.Protocol")
        val files = dir.listFiles { f -> f.extension == "kt" }!!.toList()
        assertTrue(files.any { it.name == "ScienceEngine.kt" })
        for (f in files) {
            val imports = f.readLines().filter { it.trim().startsWith("import ") }
            for (line in imports) {
                assertTrue(forbidden.none { line.contains(it) }, "${f.name}: $line")
            }
            val body = f.readText()
            assertTrue(!body.contains("Protocol."), "${f.name} uses Protocol")
        }
    }
}
