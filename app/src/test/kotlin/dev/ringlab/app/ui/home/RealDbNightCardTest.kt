package dev.ringlab.app.ui.home

import dev.ringlab.app.JdbcSqlExec
import dev.ringlab.app.data.SqlRingStore
import dev.ringlab.app.data.SqlScienceStore
import dev.ringlab.app.science.ScienceEngine
import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.nights.DayDetailModel
import dev.ringlab.app.ui.trends.TrendsModel
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * v0.14.1: the Home "Last night" card, Day detail, Health's last night and the Trends asleep row, built by the app's
 * own code over a COPY of a real database, plus the night rules of [NightCardRules] checked on every stored night.
 * Runs only when both environment variables are set, so the normal build never sees real data:
 *   RINGLAB_REALDB_SRC   the database to copy (only read by Files.copy, never opened)
 *   RINGLAB_REALDB_WORK  a scratch folder: the copy and night-card-report.txt are written there
 * Optional: RINGLAB_REALDB_NOW (UTC instant, default the newest sync run start), RINGLAB_REALDB_ZONE (default the
 * JVM's time zone), RINGLAB_REALDB_DAY (the night to print in full, default the local date of "now").
 * The stored nightly rows are read as they are (no recompute), as the phone showed them.
 */
class RealDbNightCardTest {
    @Test
    fun nightCardsOnACopyOfARealDatabase() {
        val src = System.getenv("RINGLAB_REALDB_SRC")
        val work = System.getenv("RINGLAB_REALDB_WORK")
        assumeTrue(!src.isNullOrBlank() && !work.isNullOrBlank(), "RINGLAB_REALDB_SRC / RINGLAB_REALDB_WORK not set")
        val dir = File(work!!).apply { mkdirs() }
        val copy = File(dir, "nightcard-copy.sqlite")
        require(copy.canonicalPath != File(src!!).canonicalPath) { "the copy must not be the source" }
        if (!copy.exists() || copy.length() != File(src).length()) {
            Files.copy(File(src).toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        val out = StringBuilder()
        fun line(s: String) {
            out.appendLine(s)
            println(s)
        }
        val exec = JdbcSqlExec.open("jdbc:sqlite:" + copy.path.replace('\\', '/'))
        val problems = mutableListOf<String>()
        try {
            val store = SqlRingStore(exec)
            val zone = System.getenv("RINGLAB_REALDB_ZONE")?.let { ZoneId.of(it) } ?: ZoneId.systemDefault()
            val nowUtc = System.getenv("RINGLAB_REALDB_NOW")
                ?: (exec.query("SELECT max(started_utc) FROM sync_runs").first()[0] as String)
            val nowInstant = Instant.parse(if (nowUtc.endsWith("Z")) nowUtc else nowUtc + "Z")
            val now = LocalDateTime.ofInstant(nowInstant, zone)
            val engine = ScienceEngine(store, store, SqlScienceStore(store)) { nowUtc }
            val focus = System.getenv("RINGLAB_REALDB_DAY")?.let { LocalDate.parse(it) } ?: now.toLocalDate()
            line("now $now ($zone); night printed in full: $focus")
            for (device in store.devices()) {
                val id = device.id
                line("")
                line("== device $id (${device.model})")
                val src2 = ScreenSources(engine, store, store, id, now, zone, now, emptyList(), store.devices())
                val home = HomeCards.build(src2)
                line("Home LAST NIGHT (${home.lastNight::class.simpleName}):")
                when (val n = home.lastNight) {
                    is LastNight.Window -> {
                        for (s in n.face()) line("  face: $s")
                        line("  bar: in bed ${n.stretch.start}-${n.stretch.end}; no data " + n.gaps.joinToString { "${it.start}-${it.end}" })
                        for (s in n.why) line("  why: $s")
                    }
                    is LastNight.Empty -> {
                        line("  ${n.title} / ${n.body}")
                        for (s in n.gapLines) line("  gap: $s")
                        line("  bar: no data " + n.gaps.joinToString { "${it.start}-${it.end}" })
                    }
                }
                line("Home RESTING: ${home.restingHr.value} ${home.restingHr.unit.orEmpty()} · " + home.restingHr.lines.joinToString(" | ") +
                    " · learning " + (home.learning?.let { "${it.have} of ${it.need}" } ?: "none"))
                val night = engine.night(id, focus)
                // What v0.14 put on the card for this night (its own calls, on the engine's raw report).
                if (night.window != null && night.hasData) {
                    line("v0.14 logic, for comparison:")
                    for (g in night.gapsText) line("  v0.14 gap line: ${dev.ringlab.app.ui.ScienceText.gap(g.first, g.second)}")
                    dev.ringlab.app.ui.ScienceText.asleep(night.asleep, night.window, night.gapsText)
                        ?.let { line("  v0.14 asleep line: ${HomeCards.asleepFace(it)}") }
                    line("  stored: in bed ${night.window!!.value} min, gapMin ${night.window!!.detail["gapMin"]}, asleep high ${night.asleep?.value} low ${night.asleep?.value2}; " +
                        "source ${night.window!!.detail["source"]}, hrConfirmed ${night.window!!.detail["hrConfirmed"]}, ring record ${night.window!!.detail["vendorStart"]}-${night.window!!.detail["vendorEnd"]}")
                }
                val dd = DayDetailModel.build(engine, id, focus)
                line("Day detail ${dd.title}: inBed ${dd.inBed}; bar no data " + dd.gaps.joinToString { "${it.start}-${it.end}" })
                for (s in dd.top.lines) line("  top: $s")
                for (s in dd.gapLines) line("  gap: $s")
                dd.stillOnly?.let { line("  stillness: $it") }
                for (r in dd.rows) line("  row: ${r.name} | ${r.value} | ${r.note.orEmpty()}" + (r.why?.let { " | why: $it" } ?: ""))
                for (s in HealthModel.lastNight(night, emptyList(), emptyList(), engine.hasTemperature(id))) line("  health: $s")
                val tr = TrendsModel.asleepRow(night)
                line("  trends asleep row: ${tr.value} | ${tr.note.orEmpty().replace("\n", " / ")}")

                // Every stored night of the device: the rules of the card hold.
                val days = exec.query("SELECT DISTINCT day FROM nightly_metrics WHERE device_id = ? AND metric = 'sleep_tib_min' ORDER BY day", listOf(id))
                    .map { LocalDate.parse(it[0] as String) }
                var checked = 0
                for (d in days) {
                    val n = engine.night(id, d)
                    val card = HomeCards.lastNight(n, neverSynced = false, anyNightBefore = true)
                    val detail = DayDetailModel.build(engine, id, d)
                    problems += NightCardRules.check(n, card, detail).map { "device $id night $d: $it" }
                    checked++
                }
                line("rules checked on $checked stored nights of device $id")
            }
            line("")
            line(if (problems.isEmpty()) "rule problems: none" else "rule problems (${problems.size}):")
            for (p in problems) line("  $p")
            File(dir, System.getenv("RINGLAB_REALDB_REPORT") ?: "night-card-report.txt").writeText(out.toString())
        } finally {
            exec.conn.close()
        }
        if (System.getenv("RINGLAB_REALDB_STRICT") == "1") assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }
}
