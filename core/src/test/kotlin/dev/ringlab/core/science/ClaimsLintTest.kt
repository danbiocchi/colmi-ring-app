package dev.ringlab.core.science

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

class ClaimsLintTest {
    private fun terms(text: String, external: Boolean = false) = ClaimsLint.check(text, external).map { it.term }.toSet()
    private fun assertClean(text: String) = assertEquals(emptyList(), ClaimsLint.check(text), text)
    private fun assertHit(text: String) = assertTrue(ClaimsLint.check(text).isNotEmpty(), "expected a hit: $text")

    private val cannotBpGlucose =
        "This ring cannot measure blood pressure or blood glucose. No ring has been shown to measure them reliably. The app never asks the ring for them."

    // ---- terms

    @Test
    fun everyBlocklistTermIsCaught() {
        assertEquals(21, ClaimsLint.BLOCKLIST_4_6.size)
        assertEquals(16, ClaimsLint.BLOCKLIST_ADDED.size)
        for (t in ClaimsLint.BLOCKLIST) {
            val text = "Your $t reading is here"
            val hits = ClaimsLint.check(text)
            assertTrue(hits.any { it.term == t && it.kind == ClaimsLint.KIND_BLOCKLIST }, "$t not caught")
        }
        // case-insensitive substring for the others
        assertTrue("diagnos" in terms("We DIAGNOSE nothing"))
        assertTrue("fever" in terms("Feverish night"))
        assertTrue("ovulat" in terms("Ovulation window"))
        assertTrue("pregnan" in terms("pregnancy mode"))
        assertTrue("HbA1c" in terms("hba1c estimate"))
    }

    @Test
    fun shortTermsAreCaseSensitiveWholeWords() {
        assertTrue("BP" in terms("BP"))
        assertTrue("BP" in terms("Your BP: high"))
        assertTrue("AF" in terms("AF burden"))
        assertTrue("AHI" in terms("AHI 12"))
        for (t in listOf("62 BPM", "bpm", "bp", "Bp", "BPx", "BP1", "AFTER", "after", "SAFE", "0xAF", "#AF", "a1 AF 02", "frame 01:AF:02",
                "AHIx", "SHAHI")) {
            val hits = terms(t).intersect(setOf("BP", "AF", "AHI"))
            assertTrue(hits.isEmpty(), "'$t' gave $hits")
        }
    }

    @Test
    fun neverSayHasNoExemption() {
        assertEquals(27, ClaimsLint.NEVER_SAY.size)
        for (t in ClaimsLint.NEVER_SAY) {
            val text = "This ring cannot say: ${t.uppercase()}"
            assertTrue(ClaimsLint.check(text).any { it.term == t && it.kind == ClaimsLint.KIND_NEVER_SAY }, t)
            assertTrue(ClaimsLint.check(text, externalLabel = true).any { it.term == t }, "$t external")
        }
        assertTrue("burned" in terms("Calories Burned today"))
        assertTrue("burned" !in terms("sunburnedness"))
        assertHit("Deep sleep: 1 h 51 min")
        assertHit("Your blood pressure is fine")
    }

    // ---- exemption

    @Test
    fun cannotSentencesAreExempt() {
        assertClean(cannotBpGlucose)
        assertClean("Oxygen saturation is not measurable on this ring.")
        assertClean("Sleep stages are not measurable on this ring. The ring's software draws its light, deep and REM split at random, so the app shows only when you were asleep.")
        assertClean("This ring can't detect sleep apnea.")
        assertClean("The ring does not measure body temperature; it reads finger skin.")
        assertClean("No ring can measure blood glucose.")
    }

    @Test
    fun failingExemptionExamples() {
        assertHit("Stress level 42 (not validated on this ring)")       // "not validated" is not a marker
        assertHit("Blood pressure 120/80. We cannot be sure.")           // marker in another sentence, after the term, value present
        assertHit("This ring cannot measure blood pressure: 120/80")     // value
        assertHit("Blood pressure is high. This ring cannot do more.")   // marker after the term, other sentence
        assertHit("This ring cannot measure glucose; glucose 5.4 mmol/L") // second occurrence not negated
        assertHit("This ring cannot measure blood sugar 110 mg/dL")
        assertHit("No ring measures fever")                              // "no ring" alone is not a marker
        assertHit("Not validated on this ring: fever")
    }

    @Test
    fun externalLabelExemptsBlocklistOnly() {
        val label = "Blood pressure from your Omron cuff"
        assertTrue(terms(label).contains("blood pressure"))
        assertEquals(emptySet(), terms(label, external = true))
        assertTrue(terms("Sleep score from your Garmin", external = true).contains("sleep score"), "never-say stays")
    }

    // ---- extractor

    @Test
    fun extractorCommentsEscapesRawStrings() {
        val src = """
            // "line comment"
            /* outer /* "nested" */ still "comment" */
            val a = "plain \"quoted\" \\ end\n"
            val b = ${"\"\"\""}raw "inside" ${'$'}x tail${"\"\"\""}
            val c = "after"
        """.trimIndent()
        val lits = ClaimsLint.kotlinStringLiterals(src)
        assertEquals(listOf("plain \"quoted\" \\ end\n", "raw \"inside\"   tail", "after"), lits)
    }

    @Test
    fun charLiteralsDoNotOpenAString() {
        val src = """
            val q = '"'
            val s = '\''
            val b = '\\'
            val u = '"'
            val t = "next"
            if (c == '"') sb.append("\\\"")
        """.trimIndent()
        assertEquals(listOf("next", "\\\""), ClaimsLint.kotlinStringLiterals(src))
    }

    @Test
    fun nestedTemplatesStayInSync() {
        val src = "val x = \"\${\"%02d\".format(m)} min ago\"\nval y = \"next one\""
        assertEquals(listOf("  min ago", "%02d", "next one"), ClaimsLint.kotlinStringLiterals(src))
        val deep = "f(\"a \${ listOf(\"b\").map { \"c\${it}\" } } d\", 'x', \"e\")"
        assertEquals(listOf("a   d", "b", "c ", "e"), ClaimsLint.kotlinStringLiterals(deep))
    }

    @Test
    fun simpleTemplatesAndOneWordLiterals() {
        val src = "val a = \"\$minutes min ago\"\nval b = \"BP\"\nval c = \"cost \\\$5\""
        val lits = ClaimsLint.kotlinStringLiterals(src)
        assertEquals(listOf("  min ago", "BP", "cost \$5"), lits)
        assertTrue(ClaimsLint.check(lits[1]).isNotEmpty(), "a lone BP label is caught")
    }

    @Test
    fun xmlStrings() {
        val xml = """
            <resources>
                <!-- <string name="commented">fever</string> -->
                <string name="a">Hello &amp; welcome</string>
                <string name="b" translatable="false">It\'s \"quoted\"</string>
                <string-array name="arr"><item>one</item><item>two</item></string-array>
                <plurals name="p"><item quantity="one">%d night</item><item quantity="other">%d nights</item></plurals>
                <string name="c"><![CDATA[<b>bold</b> text]]></string>
            </resources>
        """.trimIndent()
        assertEquals(
            listOf("a" to "Hello & welcome", "b" to "It's \"quoted\"", "c" to "bold text",
                "arr[0]" to "one", "arr[1]" to "two", "p:one" to "%d night", "p:other" to "%d nights"),
            ClaimsLint.xmlStrings(xml),
        )
    }

    @Test
    fun scienceFoundationLiteralsPassTheLint() {
        val dir = File(repoApp(), "core/src/main/kotlin/dev/ringlab/core/science")
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".kt") && f.name != "ClaimsLint.kt" }!!.sortedBy { it.name }
        assertTrue(files.any { it.name == "Types.kt" } && files.any { it.name == "VendorScreen.kt" })
        val hits = files.flatMap { f -> ClaimsLint.kotlinStringLiterals(f.readText()).flatMap { ClaimsLint.check(it) }.map { "${f.name}: $it" } }
        assertEquals(emptyList(), hits)
    }

    // ---- paraphrases and the reach of a negation marker

    @Test
    fun closeParaphrasesAreCaught() {
        for (t in listOf(
            "SpO2 is normal", "Your oxygen level is normal tonight", "you seem stressed", "you are getting sick",
            "Stress score: 40", "Recovery score 80", "REM: 1 h 20", "deep 111 min", "Light sleep 3 h", "450 kcal burnt",
            "your calorie budget", "COVID", "irregular heartbeat detected",
        )) {
            assertTrue(ClaimsLint.check(t).isNotEmpty(), "should be caught: $t")
        }
    }

    @Test
    fun aNegationMarkerMustGovernTheTerm() {
        assertTrue(ClaimsLint.check("If you cannot sleep, fever may be the cause").isNotEmpty())
        assertTrue(ClaimsLint.check("This ring cannot measure blood pressure or blood glucose. No ring has been shown to measure them reliably.").isEmpty())
        assertTrue(ClaimsLint.check("Oxygen saturation is not measurable on this ring.").isEmpty())
        // a marker far before the term in one long clause no longer exempts it
        assertTrue(ClaimsLint.check("The app cannot sync while the ring is charging or out of range and then shows fever").isNotEmpty())
    }

    // ---- hand counts against the frozen v0.5 snapshot

    private fun repoApp(): File {
        var d: File? = File("").absoluteFile
        while (d != null) {
            if (File(d, "settings.gradle.kts").isFile) return d
            d = d.parentFile
        }
        fail("settings.gradle.kts not found above ${File("").absolutePath}")
    }

    /** The two frozen v0.5 source files, kept as test resources (src/test/resources/v05-snapshot, .kt.txt). */
    private fun snapshot(rel: String): String {
        val stream = javaClass.getResourceAsStream("/v05-snapshot/$rel.txt")
        assertTrue(stream != null, "snapshot missing: v05-snapshot/$rel.txt")
        return stream.use { it.readBytes().decodeToString() }
    }

    /** Counted by hand, line by line (outer template literals and the literals nested in them each count once). */
    private val homeSummaryLiterals = 37
    private val gestureCodecLiterals = 63

    @Test
    fun handCountsOnTheV05Snapshot() {
        val home = ClaimsLint.kotlinStringLiterals(snapshot("data/HomeSummary.kt"))
        assertEquals(homeSummaryLiterals, home.size, home.joinToString("\n"))
        assertEquals("Last stored: nothing yet", home.first())
        assertEquals(3, home.count { it == "%02d" })
        assertTrue(home.contains(" ~"))
        val codec = ClaimsLint.kotlinStringLiterals(snapshot("gesture/engine/GestureSettingsCodec.kt"))
        assertEquals(gestureCodecLiterals, codec.size, codec.joinToString("\n"))
        assertEquals("enabled", codec.first())
        assertEquals("bad object at  ", codec.last())
        assertTrue(codec.contains("\\\""), "the literal after the '\"' char literal is found")
        assertTrue(codec.contains(".eE+-"))
    }
}
