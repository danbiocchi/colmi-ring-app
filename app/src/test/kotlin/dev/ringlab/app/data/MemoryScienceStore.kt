package dev.ringlab.app.data

import dev.ringlab.app.MemoryExtraStore
import dev.ringlab.app.sensors.RawRow
import dev.ringlab.core.Quality
import dev.ringlab.core.science.ScienceTags
import dev.ringlab.core.science.ValueTag

/**
 * In-memory [ScienceStore] with the same rules as [SqlScienceStore], for the
 * tests that run without SQLite. ScienceStoreContractTest runs the same cases against both.
 *
 * The source data (samples, device info, status, sleep, workouts, sport sessions, meta) lives in the
 * [extra] double, so a test can fill it through the ordinary store interfaces or with [plant].
 * Raw sensor rows have no place in [MemoryExtraStore]; they go in through [addRawSamples].
 *
 * Provenance is kept beside the samples (MemoryStore does not store it): an entry is only valid
 * while the sample still has the value it was tagged at, like the SQL store, which re-tags a row
 * when addSamples changes its value.
 */
class MemoryScienceStore(
    val extra: MemoryExtraStore = MemoryExtraStore(),
    private val clock: () -> String = { UtcTime.now() },
) : ScienceStore {

    /** A stored provenance: the tag, the value it was written for, and prov_algo. */
    data class TagEntry(val value: Double, val tag: ValueTag, val algo: String?)

    private val samples get() = extra.base.samples

    /** Stored provenance by sample key (device, metric, start UTC). */
    val tagEntries = LinkedHashMap<Triple<Long, String, String>, TagEntry>()

    val raw = mutableListOf<Pair<Long, RawRow>>()
    val nightlyRows = LinkedHashMap<Triple<Long, String, String>, NightlyRow>()
    val baselineRows = LinkedHashMap<Triple<Long, String, String>, BaselineRow>()
    val gapRows = LinkedHashMap<Pair<Long, String>, GapRow>()
    val gateRows = LinkedHashMap<Pair<Long, String>, GateRow>()
    val epochRows = mutableListOf<EpochRow>()
    val tagRows = mutableListOf<TagRow>()
    val calibrationRows = mutableListOf<CalibrationRow>()
    val importRows = mutableListOf<ImportRow>()
    private var nextId = 1L

    // ------------------------------------------------------------- test helpers

    /** Put one sample straight into the store (no provenance stored, as the Python tool writes it). */
    fun plant(deviceId: Long, metric: String, startUtc: String, value: Double, offsetMin: Int = 0, durationS: Int = 60, quality: String? = null) {
        samples[Triple(deviceId, metric, startUtc)] = StoredSample(metric, startUtc, durationS, value, offsetMin, quality)
    }

    fun addRawSamples(deviceId: Long, rows: List<RawRow>): Int {
        rows.forEach { raw.add(deviceId to it) }
        return rows.size
    }

    /** prov_algo of one sample, or null. */
    fun provAlgo(deviceId: Long, metric: String, startUtc: String): String? = validEntry(Triple(deviceId, metric, startUtc))?.algo

    private fun validEntry(key: Triple<Long, String, String>): TagEntry? {
        val s = samples[key] ?: return null
        return tagEntries[key]?.takeIf { it.value == s.value || (it.value.isNaN() && s.value.isNaN()) }
    }

    private fun withTag(key: Triple<Long, String, String>, s: StoredSample): StoredSample {
        val e = validEntry(key) ?: return s.copy(provenance = null, grade = null, provReason = null)
        return s.copy(provenance = e.tag.provenance.key, grade = e.tag.grade.key, provReason = e.tag.reason)
    }

    // ------------------------------------------------------------- samples and provenance

    override fun fillMissingProvenance(deviceId: Long): Int {
        var count = 0
        for ((key, s) in samples) {
            if (key.first != deviceId || validEntry(key) != null) continue
            val tag = if (s.metric == "hr_live" && s.quality == Quality.MAY_BE_ESTIMATED.key) ScienceTags.FROZEN else ScienceTags.initial(s.metric, s.value)
            tagEntries[key] = TagEntry(s.value, tag, tagEntries[key]?.algo)
            count++
        }
        return count
    }

    override fun setTags(deviceId: Long, metric: String, tags: List<Pair<String, ValueTag>>, algo: String): Int =
        writeTags(deviceId, metric, tags.map { Triple(it.first, null, it.second) }, algo)

    override fun setValueTags(deviceId: Long, metric: String, updates: List<TagUpdate>, algo: String): Int =
        writeTags(deviceId, metric, updates.map { Triple(it.startUtc, it.value, it.tag) }, algo)

    /** Same rules as the SQL store: skip a missing row, a changed value (when guarded) and an unchanged tag. */
    private fun writeTags(deviceId: Long, metric: String, items: List<Triple<String, Double?, ValueTag>>, algo: String): Int {
        var count = 0
        for ((start, value, tag) in items) {
            val key = Triple(deviceId, metric, start)
            val s = samples[key] ?: continue
            if (value != null && !(s.value == value || (s.value.isNaN() && value.isNaN()))) continue
            val have = validEntry(key)
            if (have != null && have.tag == tag && have.algo == algo) continue
            tagEntries[key] = TagEntry(s.value, tag, algo)
            count++
        }
        return count
    }

    /** Calls of [putBaselines] / [putGates] (one transaction each in the SQL store). */
    var baselineBatches = 0
    var gateBatches = 0

    override fun putBaselines(rows: List<BaselineRow>) {
        if (rows.isEmpty()) return
        baselineBatches++
        rows.forEach(::putBaseline)
    }

    override fun putGates(rows: List<GateRow>) {
        if (rows.isEmpty()) return
        gateBatches++
        rows.forEach(::putGate)
    }

    override fun rawStamp(deviceId: Long): RawStamp {
        val rows = raw.filter { it.first == deviceId }
        return RawStamp(rows.size.toLong(), rows.maxOfOrNull { it.second.tUtc })
    }

    override fun sampleDayRange(deviceId: Long): Pair<String, String>? {
        val rows = samples.filterKeys { it.first == deviceId }.values
        if (rows.isEmpty()) return null
        fun day(s: StoredSample) = SqlScienceStore.parseUtc(s.startUtc).plusMinutes(s.localOffsetMin.toLong()).toLocalDate().toString()
        return day(rows.minBy { it.startUtc }) to day(rows.maxBy { it.startUtc })
    }

    override fun firmwareHistory(deviceId: Long): List<Pair<String, String>> {
        fun of(kind: String) = extra.infoRows.withIndex().filter { it.value.deviceId == deviceId && it.value.kind == kind }
            .sortedWith(compareBy({ it.value.tUtc }, { it.index })).map { it.value.tUtc to it.value.value }
        return of(ScienceStore.KIND_FW).ifEmpty { of(ScienceStore.KIND_FW_FALLBACK) }
    }

    override fun samples(deviceId: Long, loUtc: String, hiUtc: String, metrics: Set<String>): List<StoredSample> =
        samples.entries.filter { (k, s) -> k.first == deviceId && s.metric in metrics && s.startUtc >= loUtc && s.startUtc < hiUtc }
            .sortedWith(compareBy({ it.value.startUtc }, { it.value.metric })).map { withTag(it.key, it.value) }

    override fun liveHrAround(deviceId: Long, centresUtc: List<String>, windowMin: Int): List<StoredSample> {
        val windows = SqlScienceStore.mergeWindows(centresUtc, windowMin)
        val live = samples.entries.filter { it.key.first == deviceId && it.key.second == "hr_live" }.sortedBy { it.value.startUtc }
        return windows.flatMap { (lo, hi) ->
            live.filter { it.value.startUtc >= lo && it.value.startUtc <= hi }.map { withTag(it.key, it.value) }
        }
    }

    override fun lastSyncUtc(deviceId: Long): String? =
        listOf("quick", "regular", "full").mapNotNull { extra.syncState(deviceId, it)?.lastOkUtc }.maxOrNull()

    override fun chargingTimes(deviceId: Long, loUtc: String, hiUtc: String): List<String> =
        extra.statusRows.filter { it.deviceId == deviceId && it.status.charging == true && it.tUtc >= loUtc && it.tUtc < hiUtc }
            .map { it.tUtc }.sorted()

    override fun vendorSleep(deviceId: Long, loUtc: String, hiUtc: String): List<StoredSleep> =
        extra.sleepRows.filter { it.deviceId == deviceId && it.kind != Schema.KIND_SUPERSEDED && it.endUtc >= loUtc && it.endUtc < hiUtc }
            .sortedWith(compareBy({ it.endUtc }, { it.id }))
            .map { StoredSleep(it.startUtc, it.endUtc, it.offset, it.endOffset, it.stages, it.kind) }

    override fun workoutSpans(deviceId: Long, loUtc: String, hiUtc: String): List<Pair<String, String>> {
        val spans = ArrayList<Pair<String, String>>()
        for (w in extra.workoutRows) {
            if (w.deviceId != deviceId) continue
            val d = w.workout.durationS ?: continue
            spans += w.startUtc to SqlScienceStore.plusSeconds(w.startUtc, d.toLong())
        }
        for (s in extra.sportRows) {
            if (s.deviceId != deviceId) continue
            val end = s.endedUtc ?: s.last?.let { SqlScienceStore.plusSeconds(s.startedUtc, it.elapsedS.toLong()) } ?: continue
            spans += s.startedUtc to end
        }
        return spans.filter { it.first < hiUtc && it.second > loUtc }.sortedWith(compareBy({ it.first }, { it.second }))
    }

    override fun rawSessions(deviceId: Long): List<RawSessionInfo> {
        val rows = raw.withIndex().filter { it.value.first == deviceId }
            .sortedWith(compareBy({ it.value.second.tUtc }, { it.index })).map { it.value.second }
        val out = ArrayList<RawSessionInfo>()
        var group = ArrayList<RawRow>()
        var lastSecond: Long? = null
        fun close() {
            if (group.isNotEmpty()) {
                val kinds = LinkedHashMap<String, Int>()
                group.forEach { kinds.merge(it.kind, 1, Int::plus) }
                out += RawSessionInfo(group.first().tUtc, group.last().tUtc, group.size, kinds)
            }
        }
        for (r in rows) {
            val second = SqlScienceStore.parseInstant(r.tUtc).epochSecond
            if (lastSecond == null || second - lastSecond > ScienceStore.RAW_SESSION_GAP_S) {
                close()
                group = ArrayList()
            }
            group += r
            lastSecond = second
        }
        close()
        return out
    }

    override fun rawSamples(deviceId: Long, loUtc: String, hiUtc: String): List<RawSampleRow> =
        raw.withIndex().filter { it.value.first == deviceId && it.value.second.tUtc >= loUtc && it.value.second.tUtc < hiUtc }
            .sortedWith(compareBy({ it.value.second.tUtc }, { it.index })).map { (_, p) ->
                val r = p.second
                RawSampleRow(r.tUtc, r.elapsedMs, r.kind, r.fields.mapValues { it.value.toDouble() })
            }

    // ------------------------------------------------------------- derived caches

    override fun putNightly(rows: List<NightlyRow>) {
        for (r in rows) nightlyRows[Triple(r.deviceId, r.day, r.metric)] = r
    }

    override fun nightly(deviceId: Long, metric: String, loDay: String, hiDay: String): List<NightlyRow> =
        nightlyRows.values.filter { it.deviceId == deviceId && it.metric == metric && it.day >= loDay && it.day <= hiDay }.sortedBy { it.day }

    override fun nightlyOn(deviceId: Long, day: String): List<NightlyRow> =
        nightlyRows.values.filter { it.deviceId == deviceId && it.day == day }.sortedBy { it.metric }

    override fun putBaseline(row: BaselineRow) {
        baselineRows[Triple(row.deviceId, row.metric, row.asOfDay)] = row
    }

    override fun baseline(deviceId: Long, metric: String, asOfDay: String): BaselineRow? = baselineRows[Triple(deviceId, metric, asOfDay)]

    override fun replaceGaps(deviceId: Long, loUtc: String, hiUtc: String, gaps: List<GapRow>) {
        gapRows.keys.removeAll { it.first == deviceId && it.second >= loUtc && it.second < hiUtc }
        for (g in gaps) gapRows[g.deviceId to g.startUtc] = g
    }

    override fun gaps(deviceId: Long, loUtc: String, hiUtc: String): List<GapRow> =
        gapRows.values.filter { it.deviceId == deviceId && it.startUtc < hiUtc && it.endUtc > loUtc }.sortedBy { it.startUtc }

    override fun putGate(row: GateRow) {
        gateRows[row.deviceId to row.gate] = row
    }

    override fun gates(deviceId: Long): List<GateRow> = gateRows.values.filter { it.deviceId == deviceId }.sortedBy { it.gate }

    // ------------------------------------------------------------- user data

    override fun addEpoch(deviceId: Long, startDay: String, reason: String): Boolean {
        if (epochRows.any { it.deviceId == deviceId && it.startDay == startDay && it.reason == reason }) return false
        epochRows += EpochRow(nextId++, deviceId, startDay, reason, clock())
        return true
    }

    override fun epochs(deviceId: Long): List<EpochRow> =
        epochRows.filter { it.deviceId == deviceId }.sortedWith(compareBy({ it.startDay }, { it.id }))

    override fun putTag(day: String, tag: String, value: Double?, note: String?) {
        val i = tagRows.indexOfFirst { it.day == day && it.tag == tag }
        if (i < 0) tagRows += TagRow(nextId++, day, tag, value, note, clock()) else tagRows[i] = tagRows[i].copy(value = value, note = note)
    }

    override fun removeTag(day: String, tag: String) {
        tagRows.removeAll { it.day == day && it.tag == tag }
    }

    override fun tags(loDay: String, hiDay: String): List<TagRow> =
        tagRows.filter { it.day >= loDay && it.day <= hiDay }.sortedWith(compareBy({ it.day }, { it.tag }))

    override fun addCalibration(row: CalibrationRow): Long {
        val id = nextId++
        calibrationRows += row.copy(id = id)
        return id
    }

    override fun setCalibrationActive(id: Long, active: Boolean) {
        val i = calibrationRows.indexOfFirst { it.id == id }
        if (i >= 0) calibrationRows[i] = calibrationRows[i].copy(active = active)
    }

    override fun calibrations(deviceId: Long, kind: String): List<CalibrationRow> =
        calibrationRows.filter { it.deviceId == deviceId && it.kind == kind }.sortedWith(compareByDescending<CalibrationRow> { it.tUtc }.thenByDescending { it.id })

    override fun putImport(row: ImportRow): Boolean {
        val i = importRows.indexOfFirst {
            it.sourceDevice == row.sourceDevice && it.metric == row.metric && it.day == row.day && it.context == row.context
        }
        if (i < 0) {
            importRows += row.copy(id = nextId++)
            return true
        }
        val old = importRows[i]
        importRows[i] = row.copy(id = old.id, createdUtc = old.createdUtc)
        return false
    }

    override fun removeImport(id: Long) {
        importRows.removeAll { it.id == id }
    }

    override fun imports(metric: String?, sourceDevice: String?): List<ImportRow> =
        importRows.filter { (metric == null || it.metric == metric) && (sourceDevice == null || it.sourceDevice == sourceDevice) }
            .sortedWith(compareBy({ it.day }, { it.id }))

    override fun meta(key: String): String? = extra.meta(key)

    override fun setMeta(key: String, value: String) = extra.setMeta(key, value)
}
