package dev.ringlab.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The RingController edit stays inside its limits, and no ScienceFacade method is called
 * from composition or the main thread. Source scans against the v0.5 snapshot of RingController.kt, kept as a test
 * resource (src/test/resources/v05-snapshot/RingController.kt.txt).
 */
class WiringGuardTest {
    private val controller = "app/src/main/kotlin/dev/ringlab/app/RingController.kt"
    private val now: String by lazy { lf(SourceTree.file(controller).readText()) }
    private val before: String by lazy {
        val stream = requireNotNull(javaClass.getResourceAsStream("/v05-snapshot/RingController.kt.txt")) { "v05-snapshot/RingController.kt.txt is missing" }
        lf(stream.use { it.readBytes().decodeToString() })
    }

    /** The live checkout has CRLF line endings, the snapshot LF: compare the text, not the line endings. */
    private fun lf(s: String) = s.replace("\r", "")

    /** The text from [start] to its matching closing parenthesis. */
    private fun block(text: String, start: String): String {
        val i = text.indexOf(start)
        assertTrue(i >= 0, "$start not found")
        var depth = 0
        var j = text.indexOf('(', i)
        while (j < text.length) {
            when (text[j]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return text.substring(i, j + 1)
            }
            j++
        }
        error("unbalanced $start")
    }

    @Test
    fun theSessionConstructionBlocksAreByteIdentical() {
        for (start in listOf("= LiveSession(", "= RawSession(", "= MeasureSession(", "= RingActivities(")) {
            assertEquals(block(before, start), block(now, start), start)
        }
    }

    @Test
    fun noNewCallOnTheRingTalkingObjects() {
        val pattern = Regex("""\b(connection|c|activities|raw|live|measure|settings|desiredSettings)\s*[?!]*\.\s*\w+|\b(prepare|confirm)\w*\s*\(""")
        fun calls(text: String) = pattern.findAll(text).map { it.value.replace(Regex("\\s+"), "") }.groupingBy { it }.eachCount()
        val old = calls(before)
        val added = calls(now).mapValues { (k, n) -> n - (old[k] ?: 0) }.filterValues { it > 0 }
        // The science section reads `connection?.address` once to find the device row (as refreshHome does): a read, not a call.
        assertEquals(mapOf("connection?.address" to 1), added, "new calls on ring objects: $added")
    }

    /**
     * v0.14: the check above sees only `c.x` calls, so a helper that takes a ring object (`helper(c, ...)`)
     * was a blind spot. Every call that passes a ring object as its first argument is counted against the v0.5 snapshot
     * too; each new one is listed here on purpose, with what it does to the ring.
     */
    @Test
    fun noNewHelperGetsARingTalkingObject() {
        val pattern = Regex("""\b(\w+)\s*\(\s*(connection|c|activities|raw|live|measure|settings|desiredSettings)\b(?!\s*(?:[?!]*\.|->|=))""")
        val keywords = setOf("if", "while", "when", "for", "return", "catch")
        fun calls(text: String) = pattern.findAll(text).filter { it.groupValues[1] !in keywords }
            .map { it.value.replace(Regex("\\s+"), "") }.groupingBy { it }.eachCount()
        val old = calls(before)
        val added = calls(now).mapValues { (k, n) -> n - (old[k] ?: 0) }.filterValues { it != 0 }
        assertEquals(
            mapOf(
                // v0.12 Release / v0.13 Never use here: stopAll (the stop / off packets RingActivities always sent), then close.
                "endRingConnection(activities" to 1,
                // v0.14: closes the link after a DeadObjectException sync. close() sends nothing to the ring.
                "closeIfBluetoothStackDead(c" to 1,
            ),
            added,
            "new calls that hand a ring object to a helper: $added",
        )
    }

    /**
     * v0.14: AndroidRingLink.close() always releases the GATT object (gatt.close()), whatever
     * disconnect() throws. A dead Bluetooth stack throws a RuntimeException there, not only a SecurityException.
     */
    @Test
    fun theLinkCloseAlwaysReleasesTheGattObject() {
        val text = lf(SourceTree.file("app/src/main/kotlin/dev/ringlab/app/ble/AndroidRingLink.kt").readText())
        val i = text.indexOf("override suspend fun close()")
        assertTrue(i >= 0)
        val body = text.substring(i, text.indexOf("\n    }\n", i))
        val tryAt = body.indexOf("g.disconnect()")
        val catchAt = body.indexOf("} catch (e: Exception) {", tryAt)
        val releaseAt = body.indexOf("releaseGatt()", catchAt)
        assertTrue(tryAt in 0 until catchAt && catchAt < releaseAt, body)
        assertFalse("catch (e: SecurityException)" in body, body)
    }

    /** Every use of `science` in RingController (other than its declaration) sits inside withContext(Dispatchers.IO) or scienceIo { }. */
    @Test
    fun theScienceEngineIsOnlyCalledOnTheIoDispatcher() {
        val text = now
        val regions = mutableListOf<IntRange>()
        for (opener in listOf("withContext(Dispatchers.IO) {", "scienceIo {", "scienceIo { id ->", "ownerAction {", "ownerAction { id ->")) {
            var at = text.indexOf(opener)
            while (at >= 0) {
                val open = text.indexOf('{', at)
                var depth = 0
                var j = open
                while (j < text.length) {
                    if (text[j] == '{') depth++
                    if (text[j] == '}' && --depth == 0) break
                    j++
                }
                regions += open..j
                at = text.indexOf(opener, at + 1)
            }
        }
        // ownerAction itself must run its block through scienceIo
        assertTrue(Regex("""private fun ownerAction\(block: \(Long\) -> String\) \{[\s\S]*?scienceIo\(block\)""").containsMatchIn(text))
        val uses = Regex("""(?<![.\w])science\s*[.,)]""").findAll(text).map { it.range.first }.toList()
        assertTrue(uses.size > 10, "found only ${uses.size} uses")
        val outside = uses.filter { pos -> regions.none { pos in it } }
            .map { pos -> text.substring(text.lastIndexOf('\n', pos) + 1, text.indexOf('\n', pos)).trim() }
            .filterNot { it.startsWith("val science: ScienceFacade") || it.startsWith("*") || it.startsWith("//") }
        assertEquals(emptyList(), outside)
    }

    /**
     * v0.7: every composable file. The screens get their data from `c.readModel { }` through pure models in `ui/`,
     * never from the engine itself.
     */
    @Test
    fun composablesNeverCallTheEngine() {
        val base = "app/src/main/kotlin/dev/ringlab/app"
        val files = listOf("screens", "design", "nav", "gesture/ui").flatMap { dir ->
            val found = SourceTree.kotlinFiles("$base/$dir")
            assertTrue(found.isNotEmpty(), "no Kotlin file under $dir: wrong folder?")
            found
        } + SourceTree.file("$base/MainActivity.kt")
        assertTrue(files.size >= 50, "the scan found only ${files.size} files")
        for (required in listOf("screens/shell/AppShell.kt", "screens/home/HomeScreen.kt", "screens/health/HealthScreen.kt",
            "screens/live/RawSignalScreen.kt", "screens/rings/DataScreen.kt", "screens/calibration/CountedWalkScreen.kt",
            "gesture/ui/GesturesScreen.kt", "MainActivity.kt")) {
            assertTrue(files.any { SourceTree.relative(it).endsWith("/$required") }, "$required is not scanned")
        }
        for (f in files) {
            val text = f.readText()
            assertTrue(!Regex("""\bc\.science\b|\bscience\.\w+\(""").containsMatchIn(text), "${SourceTree.relative(f)} calls the engine")
        }
        // The old screens are gone, not left unscanned.
        for (old in listOf("SensorsScreen.kt", "ui/HealthScreen.kt")) assertFalse(SourceTree.file("$base/$old").exists(), "$old still exists")
    }
}
