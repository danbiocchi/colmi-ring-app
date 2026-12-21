package dev.ringlab.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Nothing under app/science/ or app/ui/ imports the ring-talking packages or the
 * protocol. One listed exception: ui/VendorReadingText.kt may import the data types MeasureOutcome and
 * MeasureKind (types only, no session).
 */
class ImportGuardTest {
    private val banned = listOf(
        "dev.ringlab.app.ble", "dev.ringlab.app.sync", "dev.ringlab.app.sensors", "dev.ringlab.app.live",
        "dev.ringlab.app.settings", "dev.ringlab.core.Protocol",
    )
    private val exceptions = mapOf(
        "app/src/main/kotlin/dev/ringlab/app/ui/VendorReadingText.kt" to setOf("dev.ringlab.app.sensors.MeasureOutcome"),
    )

    private fun importsOf(text: String): List<String> =
        text.lines().map { it.trim() }.filter { it.startsWith("import ") }.map { it.removePrefix("import ").substringBefore(" as ").trim() }

    private fun isBanned(imp: String): Boolean = banned.any { imp == it || imp.startsWith("$it.") }

    @Test
    fun scienceAndUiDoNotImportBleSyncSensorsLiveSettingsOrTheProtocol() {
        val files = SourceTree.kotlinFiles("app/src/main/kotlin/dev/ringlab/app/science") +
            SourceTree.kotlinFiles("app/src/main/kotlin/dev/ringlab/app/ui")
        assertTrue(files.any { it.name == "ScienceText.kt" } && files.any { it.name == "ScienceApi.kt" }, "wrong folders: $files")
        val bad = mutableListOf<String>()
        for (f in files) {
            val rel = SourceTree.relative(f)
            val text = f.readText()
            for (imp in importsOf(text)) {
                if (isBanned(imp) && imp !in exceptions[rel].orEmpty()) bad += "$rel imports $imp"
            }
            // fully qualified use without an import
            for (b in banned) {
                val body = text.lines().filterNot { it.trim().startsWith("import ") || it.trim().startsWith("package ") }.joinToString("\n")
                if (Regex(Regex.escape(b) + "\\b").containsMatchIn(body)) bad += "$rel names $b"
            }
        }
        assertEquals(emptyList(), bad)
    }

    @Test
    fun theExceptionIsTypesOnly() {
        val text = SourceTree.file("app/src/main/kotlin/dev/ringlab/app/ui/VendorReadingText.kt").readText()
        val sensors = importsOf(text).filter { it.startsWith("dev.ringlab.app.sensors") }
        assertEquals(listOf("dev.ringlab.app.sensors.MeasureOutcome"), sensors)
        assertTrue(importsOf(text).contains("dev.ringlab.core.MeasureKind"))
        assertTrue("MeasureSession" !in text && "RingConnection" !in text)
    }
}
