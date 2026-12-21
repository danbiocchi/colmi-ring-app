package dev.ringlab.app.data

import dev.ringlab.app.JdbcSqlExec
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * v0.14: the one-time prune (RunPrune.runOnce, the app's own code) on a COPY of a real database. Runs only when
 * both environment variables are set, so the normal build never sees real data:
 *   RINGLAB_PRUNE_SRC   the database to copy (only read: copied with Files.copy, never opened)
 *   RINGLAB_PRUNE_WORK  a scratch folder: the copy and prune-report.txt are written there
 * The report has the rows per table before and after, the file size before and after VACUUM, the run times, and the
 * firmware timeline signature of every device before and after (they must be identical).
 */
class RunPruneRealCopyTest {
    @Test
    fun pruneACopyOfARealDatabase() {
        val src = System.getenv("RINGLAB_PRUNE_SRC")
        val work = System.getenv("RINGLAB_PRUNE_WORK")
        assumeTrue(!src.isNullOrBlank() && !work.isNullOrBlank(), "RINGLAB_PRUNE_SRC / RINGLAB_PRUNE_WORK not set")
        val dir = File(work!!).apply { mkdirs() }
        val copy = File(dir, "prune-copy.sqlite")
        require(copy.canonicalPath != File(src!!).canonicalPath) { "the copy must not be the source" }
        File(copy.path + "-journal").delete()
        Files.copy(File(src).toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING)
        val out = StringBuilder()
        fun line(s: String) {
            out.appendLine(s)
            println(s)
        }
        val exec = JdbcSqlExec.open("jdbc:sqlite:" + copy.path.replace('\\', '/'))
        try {
            val store = SqlRingStore(exec)
            fun tables(): List<String> =
                exec.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name").map { it[0] as String }
            fun counts(): Map<String, Long> = tables().associateWith { (exec.query("SELECT count(*) FROM \"$it\"").first()[0] as Number).toLong() }
            fun devices(): List<Long> = exec.query("SELECT id FROM devices ORDER BY id").map { (it[0] as Number).toLong() }
            fun bytes() = copy.length() + File(copy.path + "-journal").length() + File(copy.path + "-wal").length()

            val now = exec.query("SELECT max(started_utc) FROM sync_runs").first()[0] as String
            val countsBefore = counts()
            // The failed runs that are not storm runs (no DeadObjectException), to name the ones deleted
            val mac = Regex("""[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}""")
            val otherFailed = exec.query(
                "SELECT id, started_utc, note FROM sync_runs WHERE substr(note, 1, 8) = 'aborted:' AND instr(note, 'DeadObjectException') = 0 ORDER BY id",
            ).map { Triple((it[0] as Number).toLong(), it[1] as String, mac.replace(it[2] as String, "<addr>")) }
            val otherPackets = otherFailed.associate { (id, _, _) ->
                id to exec.query("SELECT dir, substr(hex, 1, 2) FROM raw_packets WHERE sync_run_id = ? ORDER BY id", listOf(id))
                    .joinToString("+") { "${it[0]} ${it[1]}" }.ifEmpty { "none" }
            }
            val sigBefore = devices().associateWith { FirmwareEras.timeline(store, it).signature }
            val sizeBefore = bytes()
            line("RunPrune on a copy: ${copy.name}; now = newest run start = $now; cutoff ${RunPrune.cutoffUtc(now)}")
            line("file before: $sizeBefore bytes")
            val logs = mutableListOf<String>()
            val t0 = System.nanoTime()
            val outcome = runBlocking {
                RunPrune.runOnce(
                    store, StoreQueue.Inline, nowUtc = { now }, mayRun = { true }, waitForIdle = { false },
                    diskFreeBytes = { dir.usableSpace }, fileBytes = ::bytes, log = { logs += it; println(it) },
                )
            }
            val totalMs = (System.nanoTime() - t0) / 1_000_000
            val countsAfter = counts()
            val sigAfter = devices().associateWith { FirmwareEras.timeline(store, it).signature }
            val sizeAfter = bytes()
            line("outcome: $outcome")
            logs.firstOrNull { it.startsWith("prune: helper") }?.let { line(it) }
            line("anchor runs (rule 4) after the prune: ${RunPrune.anchors(store).sorted()}")
            line("total time ${totalMs} ms (prune ${outcome.pruneMs} ms, vacuum ${outcome.vacuumMs} ms)")
            val batchMs = logs.filter { it.startsWith("prune: batch ") }.mapNotNull { Regex("""in (\d+) ms$""").find(it)?.groupValues?.get(1)?.toLong() }
            if (batchMs.isNotEmpty()) line("batches: ${batchMs.size}, ms per batch: min ${batchMs.min()}, max ${batchMs.max()}, mean ${batchMs.average().toLong()}")
            line("file after: $sizeAfter bytes (auto_vacuum = ${exec.query("PRAGMA auto_vacuum").first()[0]}, free pages ${exec.query("PRAGMA freelist_count").first()[0]})")
            line("integrity_check: ${exec.query("PRAGMA integrity_check").first()[0]}; foreign_key_check rows: ${exec.query("PRAGMA foreign_key_check").size}")
            line("rows per table (before -> after):")
            for (t in (countsBefore.keys + countsAfter.keys).toSortedSet()) {
                val b = countsBefore[t]
                val a = countsAfter[t]
                // A table that grew (app_meta) shows +n, one that shrank -n
                line("  %-18s %10s -> %10s%s".format(t, b, a, if (b != a) "   (%+d)".format((a ?: 0) - (b ?: 0)) else ""))
            }
            val left = exec.query("SELECT id FROM sync_runs").map { (it[0] as Number).toLong() }.toSet()
            val otherDeleted = otherFailed.filter { it.first !in left }
            line("failed runs without DeadObjectException: ${otherFailed.size}, deleted ${otherDeleted.size}:")
            for ((id, start, note) in otherDeleted) line("  run $id  $start  packets: ${otherPackets[id]}  $note")
            line("helper indexes left: ${exec.query("SELECT name FROM sqlite_master WHERE name LIKE 'prune_v1_%'").map { it[0] }}")
            line("firmware timeline per device (before == after):")
            for (d in sigBefore.keys) line("  device $d: ${sigBefore[d] == sigAfter[d]}  ${sigAfter[d]}")
            line("app_meta ${RunPrune.META_KEY} = ${exec.meta(RunPrune.META_KEY)}")
            line("app_meta ${RunPrune.META_VACUUM_KEY} = ${exec.meta(RunPrune.META_VACUUM_KEY)}")
            File(dir, "prune-report.txt").writeText(out.toString())

            assertEquals(sigBefore, sigAfter, "the firmware timeline of every device is unchanged")
            for (t in countsBefore.keys - setOf("sync_runs", "raw_packets", "app_meta")) {
                assertEquals(countsBefore[t], countsAfter[t], "$t untouched")
            }
            assertEquals("done", outcome.state)
            assertEquals(countsBefore.getValue("sync_runs") - outcome.runs, countsAfter.getValue("sync_runs"))
            assertEquals(countsBefore.getValue("raw_packets") - outcome.rawPackets, countsAfter.getValue("raw_packets"))
            assertTrue(sizeAfter < sizeBefore)
        } finally {
            exec.conn.close()
        }
    }
}
