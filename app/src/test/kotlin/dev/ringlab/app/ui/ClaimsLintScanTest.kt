package dev.ringlab.app.ui

import dev.ringlab.core.science.ClaimsLint
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Every Kotlin string literal of :app and :core main sources and every string of
 * res/values passes the claims lint. One file is excluded by path (it holds every term as a literal).
 */
class ClaimsLintScanTest {
    companion object {
        /** The only excluded file. */
        const val EXCLUDED = "core/src/main/kotlin/dev/ringlab/core/science/ClaimsLint.kt"
        const val ALLOW_FILE = "app/src/test/resources/claims-allow.txt"
        val KOTLIN_ROOTS = listOf("app/src/main/kotlin", "core/src/main/kotlin")
        const val VALUES = "app/src/main/res/values"
    }

    /** Exact literal -> reason. Every entry needs a reason; none may be user-facing. */
    private fun allowed(): Map<String, String> {
        val f = SourceTree.file(ALLOW_FILE)
        if (!f.exists()) return emptyMap()
        return f.readLines(Charsets.UTF_8).filter { it.isNotBlank() && !it.startsWith("#") }.associate { line ->
            val tab = line.indexOf('\t')
            assertTrue(tab > 0 && line.substring(tab + 1).isNotBlank(), "claims-allow.txt entry without a reason: $line")
            line.substring(0, tab) to line.substring(tab + 1)
        }
    }

    private data class Hit(val file: String, val text: String, val term: String)

    private fun scan(): Pair<List<Hit>, List<String>> {
        val allow = allowed()
        val hits = mutableListOf<Hit>()
        val excluded = mutableListOf<String>()
        for (root in KOTLIN_ROOTS) {
            for (f in SourceTree.kotlinFiles(root)) {
                val rel = SourceTree.relative(f)
                if (rel == EXCLUDED) {
                    excluded += rel
                    continue
                }
                for (lit in ClaimsLint.kotlinStringLiterals(f.readText(Charsets.UTF_8))) {
                    if (lit in allow) continue
                    for (h in ClaimsLint.check(lit)) hits += Hit(rel, lit, h.term)
                }
            }
        }
        val values = SourceTree.file(VALUES).listFiles { f: File -> f.extension == "xml" }.orEmpty().sortedBy { it.name }
        assertTrue(values.isNotEmpty(), "no res/values xml found")
        for (f in values) {
            for ((name, text) in ClaimsLint.xmlStrings(f.readText(Charsets.UTF_8))) {
                val plain = text.replace("\\'", "'").replace("\\\"", "\"")
                if (plain in allow) continue
                for (h in ClaimsLint.check(plain, externalLabel = name.startsWith("ext_"))) hits += Hit(SourceTree.relative(f) + "#" + name, plain, h.term)
            }
        }
        return hits to excluded
    }

    @Test
    fun everyLiteralAndStringPassesTheLint() {
        val (hits, excluded) = scan()
        if (hits.isNotEmpty()) {
            fail("claims lint hits:\n" + hits.joinToString("\n") { "${it.file}: \"${it.text}\" (term \"${it.term}\")" })
        }
        assertEquals(listOf(EXCLUDED), excluded, "exactly one file is excluded")
    }

    @Test
    fun theExcludedFileExistsAndIsTheOnlyExclusion() {
        assertTrue(SourceTree.file(EXCLUDED).isFile, "$EXCLUDED is missing: the exclusion would hide nothing or the wrong file")
        val all = KOTLIN_ROOTS.flatMap { SourceTree.kotlinFiles(it) }.map { SourceTree.relative(it) }
        assertEquals(1, all.count { it == EXCLUDED })
        assertTrue(all.size > 50, "the scan found only ${all.size} files: wrong root?")
    }

    @Test
    fun theScannerCatchesClaimsInATemporarySource() {
        val dir = java.nio.file.Files.createTempDirectory("claims").toFile()
        try {
            val src = File(dir, "Bad.kt")
            src.writeText(
                """
                package x
                val a = "Your blood pressure is fine"
                val b = "Deep sleep: 1 h 51 min" // a comment with "blood sugar" is not a literal
                val ok = "${'$'}{"%02d".format(3)} min ago"
                """.trimIndent(),
            )
            val lits = ClaimsLint.kotlinStringLiterals(src.readText())
            val hits = lits.flatMap { ClaimsLint.check(it) }
            assertTrue(hits.any { it.term.equals("blood pressure", true) }, "$hits")
            assertTrue(hits.any { it.term.equals("deep sleep", true) }, "$hits")
            assertTrue(hits.none { it.term.equals("blood sugar", true) }, "a comment was read as a literal: $hits")
            val xml = SourceTree.file("$VALUES/strings_science.xml").readText()
            val bp = ClaimsLint.xmlStrings(xml).single { it.first == "cannot_bp_glucose" }.second
            assertEquals(emptyList(), ClaimsLint.check(bp))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun theAllowFileHasAReasonForEveryEntry() {
        allowed() // asserts the format
    }
}
