package dev.ringlab.app.shots

import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.HealthSection
import dev.ringlab.app.ui.CardFaceRules
import dev.ringlab.core.science.ClaimsLint
import java.io.File

/**
 * Writes the two summaries from the records of every shot on disk (so a run limited with -Pringlab.shots.only keeps
 * the other screens' rows): text/<phase>/WORDS.md and shots/INDEX.md (INDEX-<phase>.md for a phase other than "before").
 */
object ShotReports {
    private class Rec(val map: Map<String, String>) {
        operator fun get(k: String) = map[k].orEmpty()
        val id get() = this["id"]
        val words get() = this["words"].toIntOrNull() ?: 0
        val blocks get() = this["blocks"].toIntOrNull() ?: 0
        val longest get() = this["longest"].toIntOrNull() ?: 0
        val images get() = this["images"].split(',').filter { it.isNotBlank() }
        val screenName get() = this["screen"].substringBefore(" (").trim()
    }

    private fun records(): List<Rec> = (ShotOut.records.listFiles { f -> f.name.endsWith(".txt") } ?: emptyArray())
        .sortedBy { it.name }
        .map { f -> Rec(f.readLines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }) }
        .filterNot { it.id.startsWith("smoke-") }

    /**
     * One row of app/src/test/resources/word-ceiling-v08.tsv. [before] is null for a state
     * that has no v0.7.1 shot ("-" in the file, e.g. the four world E states).
     */
    class Ceiling(val state: String, val screen: String, val before: Int?, val ceiling: Int)

    /** The per-state word ceilings; empty when the file is not on the test classpath. */
    val ceilings: Map<String, Ceiling> by lazy {
        val text = ShotReports::class.java.classLoader?.getResource("word-ceiling-v08.tsv")?.readText(Charsets.UTF_8).orEmpty()
        text.lines().drop(1).filter { it.isNotBlank() }.map { it.split('\t') }
            .associate { c -> c[0] to Ceiling(c[0], c[1], c[2].toIntOrNull(), c[3].toInt()) }
    }

    /** Never-say pattern hits in the rendered text of every state: "<state>: <term> in <line>". */
    private fun renderedLint(recs: List<Rec>): List<String> = recs.flatMap { r ->
        val f = File(ShotOut.text, "${r.id}.txt")
        if (!f.exists()) return@flatMap emptyList()
        f.readLines().filter { it.startsWith("- ") || it.startsWith("  ") }.flatMap { line ->
            val t = line.removePrefix("- ").trim().replace(Regex("""\s+\[\d+]$"""), "")
            ClaimsLint.NEVER_SAY_PATTERNS.filter { (_, re) -> re.containsMatchIn(t) }.map { (name, _) -> "${r.id}: \"$name\" in: $t" }
        }
    }

    fun write() {
        val recs = records()
        val lint = renderedLint(recs)
        writeWords(recs, lint)
        writeIndex(recs)
        // The after phase fails on any state over its ceiling and on a never-say pattern in rendered text.
        if (ShotOut.phase == "after") {
            val over = recs.mapNotNull { r -> ceilings[r.id]?.takeIf { r.words > it.ceiling }?.let { "${r.id}: ${r.words} words, ceiling ${it.ceiling}" } }
            // Every state has a ceiling; a state without one is a problem, not a silent pass.
            val noCeiling = recs.filter { ceilings[it.id] == null }.map { "no ceiling: ${it.id}" }
            // The card-face limits on the rendered text of every state.
            val r12 = CardFaceRules.check(ShotOut.text).map { "R12: $it" }
            val problems = over.map { "over its ceiling: $it" } + noCeiling + r12 + lint.map { "never-say: $it" }
            if (problems.isNotEmpty()) error("v0.8 word check failed:\n" + problems.joinToString("\n"))
        }
    }

    private fun cell(s: String) = s.replace("|", "\\|")

    private fun writeWords(recs: List<Rec>, lint: List<String>) {
        val sb = StringBuilder()
        sb.append("# Visible words per screen (${ShotOut.phase})\n\n")
        sb.append("Counted from the Compose semantics tree of the phone-light variant (411x900 dp, font scale 1.0), over the ")
        sb.append("whole scroll height. A block is one Text (or text field); a word is a whitespace-separated piece with a ")
        sb.append("letter or digit in it. The bottom bar's five labels count on the tab screens (5 words). The full text ")
        sb.append("of each screen is in `<screen>.txt` next to this file. A screen marked 'cut' is a long list (the Data ")
        sb.append("screen's stored rows): its count stops after ${ShotCamera.MAX_PAGES} scroll pages, so it is a lower bound.\n\n")
        sb.append("Screens: ${recs.size}. Words on all screens: ${recs.sumOf { it.words }}.\n\n")
        val known = recs.filter { ceilings[it.id] != null }
        if (known.isNotEmpty()) {
            sb.append("Before (v0.7) on the same states: ${known.sumOf { ceilings.getValue(it.id).before ?: 0 }}")
            val new = known.count { ceilings.getValue(it.id).before == null }
            if (new > 0) sb.append(" ($new states have no v0.7 shot)")
            sb.append(". ")
            sb.append("Ceilings (word-ceiling-v08.tsv): ${known.sumOf { ceilings.getValue(it.id).ceiling }}. ")
            sb.append("Over the ceiling: ${known.count { it.words > ceilings.getValue(it.id).ceiling }}.\n\n")
        }
        sb.append("Never-say patterns in rendered text: ${if (lint.isEmpty()) "none" else lint.size.toString()}.\n\n")
        val r12 = CardFaceRules.check(ShotOut.text)
        sb.append("R12 card-face limits (overline 4, sentence 15, row 12; CardFaceRules): ${if (r12.isEmpty()) "kept in every state" else "${r12.size} over"}.\n\n")
        for (l in r12) sb.append("- ${cell(l)}\n")
        if (r12.isNotEmpty()) sb.append('\n')
        for (l in lint) sb.append("- ${cell(l)}\n")
        if (lint.isNotEmpty()) sb.append('\n')
        sb.append("## Sorted by words, most first\n\n")
        sb.append("| Screen | Visible words | Ceiling | Before | Text blocks | Longest block (words) |\n|---|---:|---:|---:|---:|---:|\n")
        for (r in recs.sortedWith(compareByDescending<Rec> { it.words }.thenBy { it.id })) {
            val cut = if ("CUT" in r["notes"]) " (cut: the list goes on)" else ""
            val c = ceilings[r.id]
            val over = if (c != null && r.words > c.ceiling) " (over)" else ""
            sb.append("| ${cell(r.id)}$cut | ${r.words}$over | ${c?.ceiling ?: "-"} | ${c?.before ?: "-"} | ${r.blocks} | ${r.longest} |\n")
        }
        sb.append("\n## The longest block of each screen\n\n")
        sb.append("| Screen | Words | Longest block |\n|---|---:|---|\n")
        for (r in recs) sb.append("| ${cell(r.id)} | ${r.longest} | ${cell(r["longestText"])} |\n")
        File(ShotOut.text, "WORDS.md").writeText(sb.toString())
    }

    private fun writeIndex(recs: List<Rec>) {
        val name = if (ShotOut.phase == "before") "INDEX.md" else "INDEX-${ShotOut.phase}.md"
        val sb = StringBuilder()
        sb.append("# Screenshots, ${ShotOut.phase} (v0.8 readability job)\n\n")
        sb.append("Made offline by the JVM harness: Robolectric 4.18.1 (SDK 36, native graphics) draws the real screen ")
        sb.append("composables; nothing ran on a phone, nothing touched Bluetooth or a ring. How to run it: docs/development.md.\n\n")
        sb.append("- Images: `${ShotOut.phase}/<screen>__<variant>.png`, one tall image of the whole scroll height per variant ")
        sb.append("(the scroll pages are stitched; the title row stays on top and the bottom bar at the very bottom).\n")
        sb.append("- Text: `../text/${ShotOut.phase}/<screen>.txt` (phone-light variant) and `../text/${ShotOut.phase}/WORDS.md`.\n")
        sb.append("- Variants: ")
        sb.append(Variants.ALL.joinToString("; ") { "`${it.id}` = ${it.label}" }).append(".\n")
        sb.append("- Screens (screen states): ${recs.size}. Images: ${recs.sumOf { it.images.size }}.\n\n")

        sb.append("## How the screens are reached in the harness\n\n")
        sb.append("Each screen is drawn through AppShell's own `Screen(c, dest, nav, gate)` dispatch (made `internal` for ")
        sb.append("this, no other change) inside a copy of the shell frame: the screen, then the bottom bar on the five ")
        sb.append("tab roots. The first run is `OnboardingFlow` in the shell's full-screen box. Navigation is a no-op ")
        sb.append("(`NoNav`); a few states are reached by tapping in the screen (said per state below). The controller is ")
        sb.append("the real `RingController` on a Robolectric app with a fresh SQLite database per world. 'Connected', ")
        sb.append("'syncing', status and error lines, found rings, the live and raw-stream states are plain UI state set by the ")
        sb.append("test (the controller never gets a connection).\n\n")

        sb.append("## What data was faked (all synthetic)\n\n")
        sb.append("- World A (ids ending `-noring`, `onboarding-1-*`, `onboarding-3-*`, `legend`, `pick-ring-*`): a fresh install, ")
        sb.append("no ring remembered, empty database. Found rings in a scan: two made-up rings (fake scan results).\n")
        sb.append("- World B (ids without a suffix, `-expanded`, `-syncing`, `-error`, `-note`, ...): ring connected (flag) with ")
        sb.append("this synthetic history:\n")
        for (line in SyntheticWorld.DESCRIPTION) sb.append("  - ").append(line).append('\n')
        sb.append("  - The science pass (`ScienceEngine.recompute`) ran on it as in the app; every mark, grade and caveat ")
        sb.append("on the screens comes from the app's own models.\n")
        sb.append("  - Ring details: a synthetic sync report, settings text and six log lines (marked `(synthetic)`).\n")
        sb.append("  - Live: 20 synthetic heart-rate readings fed into the live session's state; raw stream: synthetic ")
        sb.append("accelerometer, PPG and SpO2 sine waves fed into the raw session's state.\n")
        sb.append("- World C (`-disconnected`, `home-connecting`, `home-bluetooth-off`): the world B history, ring not ")
        sb.append("connected, last sync 30 hours ago.\n")
        sb.append("- World D (`-nodata`): ring connected (flag), only its device row stored, no data.\n")
        sb.append("- World F (`-released`, v0.12): the world B history, ring remembered and released (the stored flag), ")
        sb.append("not connected.\n\n")

        sb.append("## Every screen and state\n\n")
        val byScreen = recs.groupBy { it.screenName }
        for ((screen, list) in byScreen) {
            sb.append("### ").append(screen).append("\n\n")
            sb.append("| Id | Destination | How reached | State | Images | Notes |\n|---|---|---|---|---:|---|\n")
            for (r in list) {
                sb.append("| ${cell(r.id)} | ${cell(r["screen"])} | ${cell(r["reached"])} | ${cell(r["state"])} | ${r.images.size} | ${cell(r["notes"])} |\n")
            }
            sb.append('\n')
        }

        sb.append("## Coverage of nav/Dest.kt\n\n")
        sb.append("| Destination | Shots |\n|---|---|\n")
        val dests = Dest.FIXED.map { it.route() } + listOf("day/<date>", "metric/<metric>")
        for (route in dests) {
            val shots = recs.filter { r -> routeOf(r) == route }.map { it.id }
            sb.append("| `$route` | ${if (shots.isEmpty()) "**not rendered**" else shots.joinToString(", ")} |\n")
        }
        sb.append("| First run steps 1, 2, 3 | ${recs.filter { it.id.startsWith("onboarding-") }.joinToString(", ") { it.id }} |\n")
        sb.append("| Connection / permission gate card | ${recs.filter { it.id.contains("permission") || it.id.contains("bluetooth-off") }.joinToString(", ") { it.id }} |\n\n")

        sb.append("## Not rendered, and why\n\n")
        for (line in NOT_RENDERED) sb.append("- ").append(line).append('\n')
        File(ShotOut.root, "shots/$name").writeText(sb.toString())
    }

    /** The Dest route a record shows, from its "screen" text. */
    private fun routeOf(r: Rec): String? {
        val s = r["screen"]
        return when {
            "DayDetail" in s -> "day/<date>"
            "MetricTrend" in s -> "metric/<metric>"
            "Dest.Health(" in s -> "health/" + HealthSection.entries.first { "Dest.Health(${it.name})" in s }.key
            else -> Dest.FIXED.firstOrNull { d -> "(Dest.${d.javaClass.simpleName})" in s }?.route()
        }
    }

    /** What the harness does not show. Kept in step with the shots in [ScreenShotsTest]. */
    val NOT_RENDERED: List<String> = listOf(
        "The fonts. The app loads Hanken Grotesk and IBM Plex Mono as downloadable fonts from Google Play services; " +
            "Robolectric has no font provider, so every image uses the device fallbacks the app names (sans-serif, " +
            "monospace). Line breaks and widths differ a little from the phone.",
        "The system bars and the camera cutout. Robolectric draws no status or navigation bar and gives zero insets, so " +
            "the screens start at the top edge and the bottom bar sits at the bottom edge.",
        "AppShell itself: the permission request, the back gesture, auto-connect, the screen-on flag. Its frame is " +
            "copied in the test and its Screen() dispatch is used, so the screens are the same; the behaviour around " +
            "them is not exercised.",
        "Swipes between tabs (v0.13). A picture cannot show a swipe, its slide or its shunt; TabSwipeShellTest drives " +
            "the real AppShell with swipes in the same run.",
        "System windows: the permission dialog, the share sheet (Share database, Share CSV), the Bluetooth settings, " +
            "the RingLab camera activity (gestures). They are not the app's screens.",
        "Gestures in any state but 'off'. The tap mode, arming, pairing and the recognised-gesture states come from the " +
            "gesture engine (gesture/**, frozen) running against a ring; the harness shows the off state with three " +
            "stored synthetic events.",
        "The on-demand vendor readings while one runs (MeasureSession running, a value arriving): its state is a " +
            "frozen session class fed by the ring. The collapsed and opened card without a running reading is shown.",
        "Live heart rate in the starting, no-signal, stopped and error phases (only idle, measuring and paused are " +
            "shown). The words of those phases come from LiveSession (frozen); they can be added the same way as 'paused'.",
        "A scan in progress (the 'Scanning ...' button) and a connection in progress from Pick a ring: the scan runs on " +
            "the Bluetooth scanner. 'Connecting' is shown on Home (world C).",
        "The Data screen's list of stored rows is long (up to 500 rows): its image and text are cut after 12 scroll " +
            "pages when the list goes on (the note of the shot says so when it happened).",
        "Results of owner actions other than a saved tag (walk accepted, reference saved, profile saved, reset done): " +
            "each is one line in the same quiet card; only 'Tag saved' is shown.",
    )
}
