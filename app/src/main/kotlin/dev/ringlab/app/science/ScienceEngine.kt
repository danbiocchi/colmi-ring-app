package dev.ringlab.app.science

import dev.ringlab.app.data.BaselineRow
import dev.ringlab.app.data.CalibrationRow
import dev.ringlab.app.data.FirmwareEras
import dev.ringlab.app.data.GapRow
import dev.ringlab.app.data.GateRow
import dev.ringlab.app.data.ImportRow
import dev.ringlab.app.data.NightlyRow
import dev.ringlab.app.data.RingExtraReader
import dev.ringlab.app.data.RingStoreReader
import dev.ringlab.app.data.ScienceStore
import dev.ringlab.app.data.StoredDevice
import dev.ringlab.app.data.StoredSample
import dev.ringlab.app.data.StoredSleep
import dev.ringlab.app.data.TagUpdate
import dev.ringlab.app.data.RawStamp
import dev.ringlab.core.FirmwareRules
import dev.ringlab.core.FirmwareTimeline
import dev.ringlab.core.FwEra
import dev.ringlab.core.science.Agreement
import dev.ringlab.core.science.AgreementCalc
import dev.ringlab.core.science.Algo
import dev.ringlab.core.science.Baseline
import dev.ringlab.core.science.BaselineCalc
import dev.ringlab.core.science.BaselineState
import dev.ringlab.core.science.ChangeCalc
import dev.ringlab.core.science.EpochDay
import dev.ringlab.core.science.Exclusions
import dev.ringlab.core.science.GateEvidence
import dev.ringlab.core.science.GateState
import dev.ringlab.core.science.Gates
import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.HrPoint
import dev.ringlab.core.science.LocalMin
import dev.ringlab.core.science.MetricStatus
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.NightFlag
import dev.ringlab.core.science.NightPoint
import dev.ringlab.core.science.Pair2
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.RhrNight
import dev.ringlab.core.science.ScreenContext
import dev.ringlab.core.science.Stats
import dev.ringlab.core.science.TagEffectCalc
import dev.ringlab.core.science.TagNames
import dev.ringlab.core.science.UnusualNightCalc
import dev.ringlab.core.science.VendorScreen
import dev.ringlab.core.science.night.CountedWalk
import dev.ringlab.core.science.night.EnergyCalc
import dev.ringlab.core.science.night.EnergyProfile
import dev.ringlab.core.science.night.Gap
import dev.ringlab.core.science.night.HourState
import dev.ringlab.core.science.night.NightProvenance
import dev.ringlab.core.science.night.NightTemperatureCalc
import dev.ringlab.core.science.night.NightlyHrCalc
import dev.ringlab.core.science.night.NightSpan
import dev.ringlab.core.science.night.SleepTiming
import dev.ringlab.core.science.night.SleepWindow
import dev.ringlab.core.science.night.SleepWindowFinder
import dev.ringlab.core.science.night.SleepWindowInput
import dev.ringlab.core.science.night.StepCalibration
import dev.ringlab.core.science.night.StepsCalc
import dev.ringlab.core.science.night.TempKind
import dev.ringlab.core.science.night.TempSlot
import dev.ringlab.core.science.night.VendorNight
import dev.ringlab.core.science.night.Wear
import dev.ringlab.core.science.signal.CaptureCheck
import dev.ringlab.core.science.signal.CaptureChecker
import dev.ringlab.core.science.signal.CaptureSession
import dev.ringlab.core.sleepProblem
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * The science engine: reads the store, runs the :core science code, writes the derived tables
 * (nightly_metrics, baselines, data_gaps, feature_gates, sample tags) and answers the UI's reads.
 *
 * Rules kept here:
 * - The constructor performs no store call (it only keeps the references); every method touches the store and is
 *   called off the main thread.
 * - Nothing here talks to a ring: no BLE, no sync, no sensors, no settings, no protocol object. Nothing is ever sent.
 * - Every derived night or day value is `ring_reported_unverified`; no row is `app_computed`.
 * - Values whose tag is not usable (likely substituted, vendor synthetic) never enter a metric, baseline, trend,
 *   comparison or message. Missing data is never imputed and never read as rest, sedentary or wake.
 * - `hr_live` is never read by span: only through [ScienceStore.liveHrAround] around in-band stored `hr` values.
 * - History is processed in slices of at most [SLICE_DAYS] days, oldest first.
 */
class ScienceEngine(
    private val store: RingStoreReader,
    /** Read for the firmware 1.0 boundary only (device_info firmware rows, sync run starts). */
    private val extra: RingExtraReader,
    private val science: ScienceStore,
    private val nowUtc: () -> String,
) : ScienceFacade {

    companion object {
        const val META_ALGO = "science_algo"
        const val META_ZONE = "science_zone"
        const val META_PROFILE = "science_profile"
        const val META_FREE_DAYS = "science_free_days"
        const val META_EXPERIMENTAL_PREFIX = "exp_"

        const val SLICE_DAYS = 30
        /** Days the "Data honesty" fallback shares cover. */
        const val HONESTY_DAYS = 14
        /** A counted walk's ring totals must be at most this old (seconds) when Start and Stop are pressed. */
        const val WALK_MAX_AGE_S = 5L
        const val REASON_WALK_STALE = "a ring step total was older than 5 s: press Start or Stop again for a fresh one"
        /** A walk whose Start or Stop total was typed by hand: kept for the record, never used for calibration. */
        const val REASON_WALK_TYPED = "ring totals typed by hand: not used for calibration"
        /** Days before a night that the daytime resting comparison reads. */
        const val DAYTIME_LOOKBACK_DAYS = 14
        const val DAYTIME_FROM_MIN = 10 * 60
        const val DAYTIME_TO_MIN = 20 * 60
        const val DAYTIME_MIN_VALUES = 20
        /** Margin around a local span when it is turned into a UTC query range (offsets never exceed 14 h). */
        private const val UTC_MARGIN_MIN = 14 * 60
        private const val ALL_LO = "0001-01-01"
        private const val ALL_HI = "9999-12-31"

        const val HR = "hr"
        const val HR_LIVE = "hr_live"
        const val STEPS = "steps"
        /** The reported nightly temperature (the remap is inverted by NightTemperatureCalc). */
        const val TEMP_METRIC = "skin_temp_c"

        const val KIND_WALK = "counted_walk"
        const val KIND_RATIO = "step_ratio"
        const val KIND_VALIDATION = "validation"
        const val REASON_FIRMWARE = "firmware changed"
        /** TEMP detail "quantity" of a night measured on firmware 1.0: raw skin temperature (absent = the inverted remap). */
        const val QUANTITY_RAW_SKIN = "raw_skin"

        const val LOCKED_REASON = "needs a 25 Hz raw capture; this app's raw stream delivers about 1 sample per second"
        const val REASON_NO_WINDOW = "no sleep window: no data for this night"
        const val REASON_ASLEEP_GAPS = "too much of the night has no data"
        const val REASON_NO_STEP_RECORDS = "no step records for this day"
        const val REASON_NO_PROFILE = "no profile: enter height, weight, sex and birth year"
        const val REASON_STEPS_INCOMPLETE = "steps of this day are incomplete"
        const val REASON_GRADE_C = "grade C"
        /** A night whose search span has not ended and that has no reading after its wake edge (sync during sleep). */
        const val REASON_NIGHT_NOT_FINISHED = "night not finished: sync again after waking"
        /** Wake evidence after the still block when no steps are stored yet: readings and rise over the night median. */
        const val AWAKE_MIN_READINGS = 2
        const val AWAKE_HR_RISE = 8.0
        /**
         * A night with stored readings whose hours are unknown only because the activity record does not reach them yet
         * (a push-driven fetch or Refresh before the morning sync). Not "no data": a sync works it out.
         */
        const val REASON_NOT_WORKED_OUT = "not worked out yet: sync to update"
        /** Kept-out note of a night whose window is the ring's own session only (a hint only). */
        const val REASON_VENDOR_ONLY = "ring's record only"
        /** felt_stress (1-5) counts as tagged from this value up. */
        const val FELT_STRESS_MIN = 4.0
        const val VERDICT_NO_CAPTURE = "no raw capture stored yet"

        val EXPERIMENTAL_FEATURES: Set<String> = setOf("breathing_rate", "activation")
        val SOURCE_KINDS: Set<String> = ReferenceCsv.KINDS
        val CONTEXTS: Set<String> = ReferenceCsv.CONTEXTS

        /** Night metrics written per wake date (day metrics share the `day` column with other names). */
        val NIGHT_METRICS: List<String> = listOf(Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.SLEEP_TIB, Metrics.SLEEP_MID,
            Metrics.SLEEP_ASLEEP, Metrics.RHR, Metrics.TEMP)
        /** Metrics a reference device can be compared on. */
        val COMPARABLE: Set<String> = setOf(Metrics.RHR, Metrics.STEPS, Metrics.SLEEP_ONSET, Metrics.SLEEP_WAKE, Metrics.SLEEP_TIB,
            Metrics.TEMP, Metrics.LN_RMSSD)
        /** Metrics tag effects are computed for (temperature only on a ring with a sensor). */
        val TAG_EFFECT_METRICS: List<String> = listOf(Metrics.RHR, Metrics.TEMP, Metrics.SLEEP_TIB, Metrics.SLEEP_ONSET,
            Metrics.SLEEP_WAKE, Metrics.SLEEP_MID, Metrics.STEPS)

        /**
         * The one temperature rule for engine and UI (`hasTemperature`): a stored hardware string decides
         * (RT09 / R09 prefix, the same two prefixes as the core ring-model rule `ringModelFromHardware`; any other
         * string, e.g. RT11CR or an R12, has no sensor); only when the hardware string is missing does the stored model
         * (set from the advertised name) decide, and only "R09" counts. Both missing: no temperature.
         * The engine may not import the protocol object (import guard), so the prefixes are repeated here.
         */
        fun hasTemperatureSensor(hardware: String?, model: String?): Boolean {
            val hw = hardware?.trim()
            if (!hw.isNullOrEmpty()) return hw.startsWith("RT09") || hw.startsWith("R09")
            return model?.trim() == "R09"
        }

        /** [hasTemperatureSensor] for a stored device row (null = unknown device: no temperature). */
        fun hasTemperatureSensor(device: StoredDevice?): Boolean = device != null && hasTemperatureSensor(device.hardware, device.model)

        fun encodeProfile(p: UserProfile): String =
            "sex=${if (p.sexMale) "m" else "f"};birth=${p.birthYear};cm=${p.heightCm};kg=${p.weightKg}"

        fun decodeProfile(text: String?): UserProfile? {
            if (text.isNullOrBlank()) return null
            val kv = text.split(';').mapNotNull { part -> part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
            val sex = kv["sex"] ?: return null
            val birth = kv["birth"]?.toIntOrNull() ?: return null
            val cm = kv["cm"]?.toIntOrNull() ?: return null
            val kg = kv["kg"]?.toDoubleOrNull() ?: return null
            if (sex != "m" && sex != "f") return null
            return UserProfile(sex == "m", birth, cm, kg)
        }

        private fun gateAlgo(gate: String): String? = when (gate) {
            Gates.RAW_25HZ -> Algo.CAPTURE
            Gates.HRV_ABSOLUTE -> Algo.HRV
            Gates.TRENDS -> Algo.BASELINE
            Gates.NIGHT_FLAGS -> Algo.NIGHT_FLAG
            Gates.TEMP_DEVIATION -> Algo.TEMP
            Gates.TEMP_VALIDATED -> Algo.AGREEMENT
            Gates.STEPS_CALIBRATED -> Algo.STEPS
            Gates.SRI, Gates.SOCIAL_JETLAG -> Algo.SLEEP_WINDOW
            else -> null
        }
    }

    private val ringReported: String = NightProvenance.PROVENANCE.key

    // =============================================================== helpers: zone, today, device

    private fun zone(): ZoneId = science.meta(META_ZONE)?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

    private fun nowLocal(zone: ZoneId): LocalMin = EngineTime.localMin(nowUtc(), zone)

    private fun todayDay(zone: ZoneId): EpochDay = Math.floorDiv(nowLocal(zone), 1440L)

    private fun deviceHasTemperature(deviceId: Long): Boolean = hasTemperatureSensor(store.devices().firstOrNull { it.id == deviceId })

    private fun epochDays(deviceId: Long): List<EpochDay> = science.epochs(deviceId).map { EngineTime.epochDay(it.startDay) }.sorted()

    private fun epochFor(epochs: List<EpochDay>, day: EpochDay): EpochDay? = epochs.lastOrNull { it <= day }

    /**
     * Firmware 1.0: the nightly temperature changes quantity at the boundary (the inverted
     * vendor remap before, the raw skin temperature after). The wake dates where the quantity of the OK TEMP nights
     * switches start a new TEMP baseline, so a baseline never mixes the two. None on a ring that never ran 1.0.
     */
    private fun tempSwitchDays(deviceId: Long): List<EpochDay> {
        var prev: Boolean? = null
        val out = ArrayList<EpochDay>()
        for ((d, r) in okPoints(deviceId, Metrics.TEMP).sortedBy { it.first }) {
            val raw = FlatJson.decode(r.detailJson)["quantity"] == QUANTITY_RAW_SKIN
            if (prev != null && raw != prev) out += d
            prev = raw
        }
        return out
    }

    /** The epochs that bound [metric]'s baseline: the device's, plus the temperature quantity switches for TEMP. */
    private fun epochsOf(deviceId: Long, metric: String, epochs: List<EpochDay>): List<EpochDay> {
        if (metric != Metrics.TEMP) return epochs
        val switches = tempSwitchDays(deviceId)
        return if (switches.isEmpty()) epochs else (epochs + switches).distinct().sorted()
    }

    /** The device's firmware timeline (firmware 1.0 rules by sample time); all old for a ring that never ran 1.0. */
    private fun firmwareTimeline(deviceId: Long): FirmwareTimeline = FirmwareEras.timeline(extra, deviceId)

    private fun utcSpan(fromLocal: LocalMin, toLocal: LocalMin, zone: ZoneId): Pair<String, String> =
        EngineTime.utcOf(fromLocal - UTC_MARGIN_MIN, zone) to EngineTime.utcOf(toLocal + UTC_MARGIN_MIN, zone)

    private fun lm(s: StoredSample): LocalMin = EngineTime.localMin(s.startUtc, s.localOffsetMin)

    private fun row(deviceId: Long, day: EpochDay, metric: String, status: MetricStatus, algo: String, computed: String,
        value: Double? = null, value2: Double? = null, n: Int? = null, coverage: Double? = null, grade: Grade? = null,
        reason: String? = null, detail: Map<String, Any?>? = null) = NightlyRow(
        deviceId = deviceId, day = EngineTime.iso(day), metric = metric, value = value, value2 = value2, n = n, coverage = coverage,
        provenance = ringReported, grade = grade?.key, status = status.key, reason = reason, algo = algo,
        detailJson = detail?.let { FlatJson.encode(it) }, computedUtc = computed,
    )

    // =============================================================== recompute

    override fun recompute(deviceId: Long, today: LocalDate, zone: ZoneId, days: Int): RecomputeReport {
        val started = System.nanoTime()
        science.setMeta(META_ZONE, zone.id)
        val computed = nowUtc()

        // 1. Provenance of rows written without it (Python tool).
        var retagged = science.fillMissingProvenance(deviceId)

        // 2. Epochs from firmware changes.
        updateFirmwareEpochs(deviceId, zone)

        // 3. Span, processed in slices of at most SLICE_DAYS days, oldest first.
        val todayE = today.toEpochDay()
        val first: EpochDay = if (days <= 0) {
            science.sampleDayRange(deviceId)?.first?.let { EngineTime.epochDay(it) }?.coerceAtMost(todayE) ?: todayE
        } else {
            // After a break longer than [days] (e.g. a ring set aside), start at the newest day the previous pass wrote:
            // every day of the break then gets its row and that last day is finished. Slices bound the work.
            val lastWritten = science.nightly(deviceId, Metrics.STEPS, ALL_LO, EngineTime.iso(todayE)).lastOrNull()?.day
                ?.let { EngineTime.epochDay(it) }
            minOf(todayE - days, lastWritten ?: todayE)
        }
        val r09 = deviceHasTemperature(deviceId)
        val cal = calibration(deviceId)
        val profile = profile()
        val tempValidated = science.gates(deviceId).firstOrNull { it.gate == Gates.TEMP_VALIDATED }?.status == "passed"
        val fw = firmwareTimeline(deviceId)
        var nights = 0
        var s0 = first
        while (s0 <= todayE) {
            val s1 = minOf(s0 + SLICE_DAYS - 1, todayE)
            val res = processSlice(deviceId, s0, s1, todayE, zone, r09, cal, profile, tempValidated, computed, fw)
            retagged += res.first
            nights += res.second
            s0 = s1 + 1
        }

        // 9. HRV and breathing: nothing is written (locked).
        // 10. Exclusions, then baselines for every day of the span.
        rebaseline(deviceId, first, todayE, Metrics.BASELINED, computed)

        // 11. Validations (each stored comparison recomputed), then gates on their results.
        refreshValidations(deviceId, computed)
        refreshGates(deviceId, todayE, zone, r09, computed)

        // 12. Fingerprint, per device, and only after a successful full-history pass: a 16-day pass after a sync
        // never marks older nights as current, and a second ring keeps its own key.
        if (days <= 0) {
            science.setMeta(algoKey(deviceId), Algo.FINGERPRINT)
            science.setMeta(META_ALGO, Algo.FINGERPRINT)
        }
        return RecomputeReport((todayE - first + 1).toInt(), retagged, nights, (System.nanoTime() - started) / 1_000_000)
    }

    /** The app_meta key holding the fingerprint of the last full recompute of [deviceId]. */
    fun algoKey(deviceId: Long): String = "${META_ALGO}_$deviceId"

    override fun recomputeIfStale(deviceId: Long, today: LocalDate, zone: ZoneId): RecomputeReport? {
        if (science.meta(algoKey(deviceId)) == Algo.FINGERPRINT) return null
        return recompute(deviceId, today, zone, 0)
    }

    private fun updateFirmwareEpochs(deviceId: Long, zone: ZoneId) {
        var prev: String? = null
        for ((t, value) in science.firmwareHistory(deviceId)) {
            if (prev != null && value != prev) {
                val day = Math.floorDiv(EngineTime.localMin(t, zone), 1440L)
                science.addEpoch(deviceId, EngineTime.iso(day), REASON_FIRMWARE)
            }
            prev = value
        }
    }

    private fun vendorNight(s: StoredSleep, nowLocal: LocalMin): VendorNight? {
        val start = EngineTime.localMin(s.startUtc, s.localOffsetMin)
        val end = EngineTime.localMin(s.endUtc, s.endOffsetMin)
        val stageMin = s.stages.sumOf { it.minutes.toLong() }
        if (sleepProblem(end - start, stageMin, end > nowLocal) != null) return null
        val awake = s.stages.filter { it.stage == "awake" }.sumOf { it.minutes }
        return VendorNight(start, end, awake)
    }

    /** Steps 4-8 for wake dates / calendar days s0..s1. Returns (tags written, nights with a window). */
    private fun processSlice(
        deviceId: Long, s0: EpochDay, s1: EpochDay, todayE: EpochDay, zone: ZoneId, r09: Boolean,
        cal: StepCalibration, profile: UserProfile?, tempValidated: Boolean, computed: String,
        fw: FirmwareTimeline = FirmwareTimeline.ALL_OLD,
    ): Pair<Int, Int> {
        val loLocal: LocalMin = (s0 - DAYTIME_LOOKBACK_DAYS - 1) * 1440
        val hiLocal: LocalMin = (s1 + 2) * 1440
        val (loUtc, hiUtc) = utcSpan(loLocal, hiLocal, zone)
        val nowL = nowLocal(zone)

        // 4. Read only what is needed. hr_live is never read by span.
        fun load(metric: String): List<Pair<StoredSample, LocalMin>> = science.samples(deviceId, loUtc, hiUtc, setOf(metric))
            .asSequence().filter { it.metric == metric }.map { it to lm(it) }.filter { it.second in loLocal until hiLocal }
            .sortedBy { it.second }.toList()
        val hrRows = load(HR)
        val stepRows = load(STEPS).filter { it.first.tag.provenance.usable }
        val tempRows = if (r09) load(TEMP_METRIC) else emptyList()
        val hourSteps = HashMap<Long, Int>()
        for ((s, t) in stepRows) hourSteps.merge(Math.floorDiv(t, 60L), s.value.roundToInt(), Int::plus)
        val activityDays: Set<EpochDay> = stepRows.map { Math.floorDiv(it.second, 1440L) }.toSet()
        val mainNights = science.vendorSleep(deviceId, loUtc, hiUtc).filter { it.kind == "main" }.mapNotNull { vendorNight(it, nowL) }
        val workouts: List<LongRange> = science.workoutSpans(deviceId, loUtc, hiUtc)
            .map { EngineTime.localMin(it.first, zone)..EngineTime.localMin(it.second, zone) }
        val charging: List<LocalMin> = science.chargingTimes(deviceId, loUtc, hiUtc).map { EngineTime.localMin(it, zone) }

        // 5. Screen stored hr and write the tags of the slice plus one day on each side.
        val series = hrRows.map { HrPoint(it.second, it.first.value) }
        val hrTimes = series.map { it.t }
        val interval = Wear.inferIntervalMin(hrTimes)
        val inBand = hrRows.filter { VendorScreen.inLow(it.first.value) || VendorScreen.inHigh(it.first.value) }
        val live: List<HrPoint> = if (inBand.isEmpty()) emptyList() else science
            .liveHrAround(deviceId, inBand.map { it.first.startUtc }, VendorScreen.LIVE_WINDOW_MIN)
            .filter { it.metric == HR_LIVE && it.tag.provenance.usable }
            .map { HrPoint(lm(it), it.value) }
        // Firmware 1.0 rows: no fallback bands and no stale-run rule (VendorScreen); old rows exactly as before.
        val v1Hr: Set<LocalMin> = if (!fw.anyNew) emptySet()
        else hrRows.filter { FirmwareEras.eraOfUtc(fw, it.first.startUtc) == FwEra.V1 }.map { it.second }.toHashSet()
        val ctx = ScreenContext(live, VendorScreen.sleepStateSpans(mainNights.map { it.start..it.end }), workouts, hourSteps, interval,
            firmware10 = { it in v1Hr })
        val tags = VendorScreen.screenHr(series, ctx)
        val writeLo = (s0 - 1) * 1440
        val writeHi = (s1 + 2) * 1440
        // Each tag carries the value it was computed for: a value a sync or push changed after this read keeps the
        // tag the store gave it. The store skips rows whose tag and prov_algo already match.
        val toWrite = hrRows.indices.filter { hrRows[it].second in writeLo until writeHi }
            .map { TagUpdate(hrRows[it].first.startUtc, hrRows[it].first.value, tags[it]) }
        val written = if (toWrite.isEmpty()) 0 else science.setValueTags(deviceId, HR, toWrite, Algo.SCREEN)
        val usable = series.filterIndexed { i, _ -> tags[i].provenance.usable }
        // Readings rejected for sitting in a fallback band: a one-sided loss that can bias the nightly median.
        val rejectedBand = series.filterIndexed { i, p -> !tags[i].provenance.usable && (VendorScreen.inLow(p.bpm) || VendorScreen.inHigh(p.bpm)) }.map { it.t }

        // 6. Gaps (never past now: the future is not a gap).
        val gapEnd = maxOf(loLocal, minOf(hiLocal, nowL))
        val gaps = Wear.gaps(hrTimes, charging, loLocal, gapEnd, interval)
        val gapLo = s0 * 1440
        val gapHi = (s1 + 1) * 1440
        // Every gap that overlaps the slice is stored, not only those starting in it: a gap that began earlier (a
        // previous slice, or before this pass's read range) is rewritten with its later end. Its true start comes
        // from the stored row that already covers the slice start, when the read range clipped it.
        val carried = science.gaps(deviceId, EngineTime.utcOf(gapLo, zone), EngineTime.utcOf(gapLo + 1, zone))
            .map { Gap(EngineTime.localMin(it.startUtc, zone), EngineTime.localMin(it.endUtc, zone), it.kind) }
            .filter { it.start < gapLo }
        val deleteLo = minOf(gapLo, carried.minOfOrNull { it.start } ?: gapLo)
        val slice = gaps.filter { it.start < gapHi && (it.end > gapLo || it.start >= deleteLo) }.map { g ->
            // a start at the read edge is a clipped start: take the true one from the stored row
            val earlier = if (g.start <= loLocal) carried.filter { it.kind == g.kind && it.end >= g.start }.minOfOrNull { it.start } else null
            if (earlier != null && earlier < g.start) g.copy(start = earlier) else g
        }
        science.replaceGaps(deviceId, EngineTime.utcOf(deleteLo, zone), EngineTime.utcOf(gapHi, zone),
            slice.map { GapRow(deviceId, EngineTime.utcOf(it.start, zone), EngineTime.utcOf(it.end, zone), it.kind, Algo.GAPS) })

        // 7. Nights. The activity history is known up to the last finished sync (or the newest step record): an
        // hour before that without a step row had no steps; the ring stores no row for it.
        val lastSyncL = science.lastSyncUtc(deviceId)?.let { runCatching { EngineTime.localMin(it, zone) }.getOrNull() }
        val knownUntil = listOfNotNull(lastSyncL, stepRows.lastOrNull()?.second).maxOrNull()?.let { minOf(it, nowL) }
        val states = Wear.hourStates((loLocal / 60) until (hiLocal / 60), hourSteps, hrTimes, gaps, activityDays, knownUntil)
        val usableNoWorkout = if (workouts.isEmpty()) usable else usable.filter { p -> workouts.none { p.t in it } }
        val daytimeByDay = HashMap<EpochDay, MutableList<Double>>()
        for (p in usable) {
            val mod = Math.floorMod(p.t, 1440L)
            if (mod >= DAYTIME_FROM_MIN && mod < DAYTIME_TO_MIN && states[Math.floorDiv(p.t, 60L)] == HourState.STILL) {
                daytimeByDay.getOrPut(Math.floorDiv(p.t, 1440L)) { ArrayList() }.add(p.bpm)
            }
        }
        val slots = tempRows.map { (sample, t) ->
            when (if (fw.anyNew) FirmwareEras.eraOfUtc(fw, sample.startUtc) else FwEra.OLD) {
                FwEra.OLD -> TempSlot(t, sample.value, sample.tag.provenance.usable)
                // 1.0: the raw skin value; usable by the 1.0 rule (a row an older app version tagged is not trusted).
                FwEra.V1 -> TempSlot(t, sample.value, FirmwareRules.tag(TEMP_METRIC, sample.value, FwEra.V1).provenance.usable, TempKind.RAW)
                FwEra.UNKNOWN -> TempSlot(t, sample.value, false, TempKind.UNKNOWN)
            }
        }
        val out = ArrayList<NightlyRow>()
        var nights = 0
        for (d in s0..s1) {
            val daytimeValues = ((d - DAYTIME_LOOKBACK_DAYS) until d).flatMap { daytimeByDay[it] ?: emptyList() }
            val daytime = if (daytimeValues.size >= DAYTIME_MIN_VALUES) Stats.median(daytimeValues) else null
            val spanS = SleepWindowFinder.spanStart(d)
            val spanE = SleepWindowFinder.spanEnd(d)
            val vendor = mainNights.filter { it.end > spanS && it.start < spanE }
            val window = SleepWindowFinder.find(SleepWindowInput(d, states, hourSteps, usable, daytime, vendor, gaps))
            if (window == null) {
                val pending = awaitsActivity(spanS, spanE, d, todayE, states, hrTimes, activityDays, knownUntil)
                val st = if (pending) MetricStatus.INSUFFICIENT else MetricStatus.NO_DATA
                val why = if (pending) REASON_NOT_WORKED_OUT else REASON_NO_WINDOW
                val pendingDetail = if (pending) linkedMapOf<String, Any?>("pending" to true, "flagEligible" to false) else null
                out += row(deviceId, d, Metrics.SLEEP_TIB, st, Algo.SLEEP_WINDOW, computed, reason = why, detail = pendingDetail)
                // Earlier rows of this night (data changed since) are overwritten, never left stale.
                val existing = science.nightlyOn(deviceId, EngineTime.iso(d)).map { it.metric }.filter { it in NIGHT_METRICS && it != Metrics.SLEEP_TIB }
                for (m in existing) out += row(deviceId, d, m, st, algoOf(m), computed, reason = why, detail = pendingDetail)
                continue
            }
            nights++
            val provisional = isProvisional(window, spanE, nowL, states, knownUntil, hrTimes, usable)
            out += windowRows(deviceId, d, window, computed, provisional)
            val nhr = NightlyHrCalc.compute(window, usableNoWorkout, states, interval, rejectedBand)
            // A vendor-only window is the ring's own record (a hint only): its values are shown, never flagged.
            val flagEligible = nhr.flagEligible && !provisional && window.source != SleepWindowFinder.SOURCE_VENDOR_ONLY
            out += row(deviceId, d, Metrics.RHR, provisionalStatus(nhr.status, provisional), Algo.RHR, computed, value = nhr.median,
                value2 = nhr.p10, n = nhr.nCounted, coverage = nhr.coverage, grade = nhr.grade,
                reason = if (provisional) REASON_NIGHT_NOT_FINISHED else nhr.reason,
                detail = linkedMapOf("n" to nhr.n, "nCounted" to nhr.nCounted, "expected" to nhr.expected, "mean" to nhr.mean,
                    "highBandShare" to nhr.highBandShare, "flagEligible" to flagEligible, "intervalMin" to interval,
                    "source" to window.source, "provisional" to provisional))
            if (r09) {
                val nightSlots = slots.filter { it.t in spanS until spanE }
                val nt = NightTemperatureCalc.compute(window, nightSlots)
                out += row(deviceId, d, Metrics.TEMP, provisionalStatus(nt.status, provisional), Algo.TEMP, computed, value = nt.trimmedMean,
                    value2 = nt.upperQuartileMean, n = nt.n, coverage = if (nt.inWindowSlots > 0) 1.0 - nt.fallbackShare else null,
                    grade = if (nt.status == MetricStatus.OK) nt.grade(tempValidated) else null,
                    reason = if (provisional) REASON_NIGHT_NOT_FINISHED else nt.reason,
                    detail = linkedMapOf<String, Any?>("inWindowSlots" to nt.inWindowSlots, "fallbackShare" to nt.fallbackShare, "iqr" to nt.iqr,
                        "fitHint" to nt.fitHint, "oneBucket" to nt.oneBucket, "source" to window.source, "provisional" to provisional)
                        .also { if (nt.raw) it["quantity"] = QUANTITY_RAW_SKIN })
            }
        }

        // 8. Calendar days: steps and energy with the completeness rule.
        for (d in s0..s1) {
            val dayRows = stepRows.filter { Math.floorDiv(it.second, 1440L) == d }
            val vendorSteps = if (dayRows.isEmpty()) null else dayRows.sumOf { it.first.value }
            val gapMin = StepsCalc.daytimeGapMinutes(gaps, d)
            out += dayMetricRows(deviceId, d, vendorSteps, gapMin, todayE, cal, profile, computed)
        }
        science.putNightly(out)
        return written to nights
    }

    /**
     * A night is provisional while its search span has not ended and the hour after the still
     * block is not yet known: a sync during sleep (e.g. the 03:00 or 03:10 background sync) gives a still block up to
     * the last finished hour, so the wake edge is only "the data so far". The decision looks at the hour that starts at
     * the still-block end, never at "any later sample" (readings of the running hour lie after the edge too). The night
     * is finished when that hour is MOVING (woken up), or when it lies wholly before the activity history's known edge
     * and readings exist after it (a real end, e.g. the ring taken off), or when the usable readings of that hour so far
     * are clearly awake (at least [AWAKE_MIN_READINGS], median at least [AWAKE_HR_RISE] bpm above the night's median:
     * a morning sync before the first steps). A wake edge taken from a finished ring session (a vendor hint, or a
     * vendor-only window) is a real end. The next recompute rewrites a provisional night.
     */
    private fun isProvisional(w: SleepWindow, spanEnd: LocalMin, nowL: LocalMin, states: Map<Long, HourState>,
        knownUntil: LocalMin?, hrTimes: List<LocalMin>, usable: List<HrPoint>): Boolean {
        if (spanEnd <= nowL) return false
        if (w.source == SleepWindowFinder.SOURCE_VENDOR_ONLY) return false
        if (w.source == SleepWindowFinder.SOURCE_APP_HINT && w.wake != w.stillEnd) return false
        val stillEnd = w.stillEnd ?: return false
        if (states[Math.floorDiv(stillEnd, 60L)] == HourState.MOVING) return false
        val next = stillEnd + 60
        val known = minOf(nowL, knownUntil ?: nowL)
        if (next <= known && hrTimes.any { it >= next }) return false
        val night = Stats.median(usable.filter { it.t >= w.onset && it.t < stillEnd }.map { it.bpm })
        val after = usable.filter { it.t >= stillEnd && it.t < next }.map { it.bpm }
        val afterMedian = Stats.median(after)
        if (night != null && afterMedian != null && after.size >= AWAKE_MIN_READINGS && afterMedian >= night + AWAKE_HR_RISE) return false
        return true
    }

    /**
     * True when the night of wake date [d] has stored `hr` readings in hours that are UNKNOWN only because the activity
     * record does not cover them yet: no step row that day and the hour ends after the known edge (the last finished
     * sync or newest step record). A push-driven fetch stores readings without moving that edge.
     */
    private fun awaitsActivity(spanS: LocalMin, spanE: LocalMin, d: EpochDay, todayE: EpochDay, states: Map<Long, HourState>,
        hrTimes: List<LocalMin>, activityDays: Set<EpochDay>, knownUntil: LocalMin?): Boolean {
        if (knownUntil == null && d < todayE - 1) return false
        var h = Math.floorDiv(spanS, 60L)
        val last = Math.floorDiv(spanE - 1, 60L)
        while (h <= last) {
            val from = h * 60
            val to = from + 60
            if (states[h] == HourState.UNKNOWN && Math.floorDiv(from, 1440L) !in activityDays &&
                (knownUntil == null || to > knownUntil) && hrTimes.any { it >= from && it < to }) return true
            h++
        }
        return false
    }

    /** OK becomes INSUFFICIENT for a provisional night; other statuses keep their own meaning. */
    private fun provisionalStatus(status: MetricStatus, provisional: Boolean): MetricStatus =
        if (provisional && status == MetricStatus.OK) MetricStatus.INSUFFICIENT else status

    private fun algoOf(metric: String): String = when (metric) {
        Metrics.RHR -> Algo.RHR
        Metrics.TEMP -> Algo.TEMP
        Metrics.STEPS -> Algo.STEPS
        Metrics.ENERGY -> Algo.ENERGY
        else -> Algo.SLEEP_WINDOW
    }

    private fun windowRows(deviceId: Long, d: EpochDay, w: SleepWindow, computed: String, provisional: Boolean = false): List<NightlyRow> {
        fun rel(m: LocalMin?): Long? = m?.let { EngineTime.minutesFrom(d, it) }
        val detail: MutableMap<String, Any?> = linkedMapOf(
            "onset" to rel(w.onset), "wake" to rel(w.wake), "source" to w.source, "onsetUnc" to w.onsetUncMin, "wakeUnc" to w.wakeUncMin,
            "hrConfirmed" to w.hrConfirmed, "gapMin" to w.gapMin, "edgeDisagrees" to w.edgeDisagrees,
            "stillStart" to rel(w.stillStart), "stillEnd" to rel(w.stillEnd), "vendorStart" to rel(w.vendorStart), "vendorEnd" to rel(w.vendorEnd),
        )
        if (provisional) {
            detail["provisional"] = true
            detail["flagEligible"] = false
        }
        val covered = if (w.tibMin > 0) w.coveredMin.toDouble() / w.tibMin else null
        val asleepOk = w.asleepHighMin != null
        // A provisional night keeps its values ("so far") but is not OK: no baseline, change, flag or timing uses it.
        val st = if (provisional) MetricStatus.INSUFFICIENT else MetricStatus.OK
        val why = if (provisional) REASON_NIGHT_NOT_FINISHED else null
        return listOf(
            row(deviceId, d, Metrics.SLEEP_ONSET, st, Algo.SLEEP_WINDOW, computed, value = rel(w.onset)!!.toDouble(), grade = w.grade, reason = why, detail = detail),
            row(deviceId, d, Metrics.SLEEP_WAKE, st, Algo.SLEEP_WINDOW, computed, value = rel(w.wake)!!.toDouble(), grade = w.grade, reason = why, detail = detail),
            row(deviceId, d, Metrics.SLEEP_TIB, st, Algo.SLEEP_WINDOW, computed, value = w.tibMin.toDouble(), coverage = covered, grade = w.grade, reason = why, detail = detail),
            row(deviceId, d, Metrics.SLEEP_MID, st, Algo.SLEEP_WINDOW, computed, value = w.midSleep - d * 1440.0, grade = w.grade, reason = why, detail = detail),
            row(deviceId, d, Metrics.SLEEP_ASLEEP, if (asleepOk && !provisional) MetricStatus.OK else MetricStatus.INSUFFICIENT, Algo.SLEEP_WINDOW, computed,
                value = w.asleepHighMin?.toDouble(), value2 = w.asleepLowMin?.toDouble(), coverage = covered, grade = w.asleepGrade,
                reason = why ?: if (asleepOk) null else REASON_ASLEEP_GAPS, detail = detail),
        )
    }

    /** STEPS and ENERGY rows of one calendar day. [vendorSteps] null = no step record at all (never shown as zero steps). */
    /**
     * [wasToday]: the stored row was written while its day was still running. Such a row stays unfinished until the
     * next sync recompute rewrites it from the samples: a later calibration or profile change never upgrades it.
     */
    private fun dayMetricRows(deviceId: Long, d: EpochDay, vendorSteps: Double?, gapMin: Int, todayE: EpochDay, cal: StepCalibration,
        profile: UserProfile?, computed: String, wasToday: Boolean = false): List<NightlyRow> {
        val out = ArrayList<NightlyRow>(2)
        val runningAtWrite = d == todayE || wasToday
        val ds = vendorSteps?.let { StepsCalc.day(it, gapMin, d < todayE && !wasToday, cal) }
        out += if (ds == null) {
            row(deviceId, d, Metrics.STEPS, MetricStatus.NO_DATA, Algo.STEPS, computed, reason = REASON_NO_STEP_RECORDS,
                detail = linkedMapOf("gapMinDaytime" to gapMin, "today" to runningAtWrite))
        } else {
            row(deviceId, d, Metrics.STEPS, ds.status, Algo.STEPS, computed, value = ds.vendorSteps, value2 = ds.calibratedSteps,
                grade = ds.grade, reason = ds.reason, detail = linkedMapOf("gapMinDaytime" to gapMin, "today" to runningAtWrite))
        }
        out += when {
            profile == null -> row(deviceId, d, Metrics.ENERGY, MetricStatus.NO_DATA, Algo.ENERGY, computed, reason = REASON_NO_PROFILE)
            else -> {
                val age = EngineTime.date(d).year - profile.birthYear
                val est = EnergyCalc.estimate(EnergyProfile(profile.sexMale, age, profile.heightCm, profile.weightKg), ds?.stepsForEnergy ?: 0.0)
                when {
                    ds == null -> row(deviceId, d, Metrics.ENERGY, MetricStatus.NO_DATA, Algo.ENERGY, computed, grade = Grade.C,
                        reason = REASON_NO_STEP_RECORDS, detail = linkedMapOf("resting" to est.restingKcal))
                    ds.status == MetricStatus.OK -> row(deviceId, d, Metrics.ENERGY, MetricStatus.OK, Algo.ENERGY, computed,
                        value = est.totalKcal, value2 = est.activeKcal, grade = Grade.C,
                        detail = linkedMapOf("resting" to est.restingKcal, "active" to est.activeKcal, "activeLow" to est.activeLowKcal,
                            "activeHigh" to est.activeHighKcal, "total" to est.totalKcal))
                    // Unfinished or gappy day: no total, the activity is a lower bound.
                    else -> row(deviceId, d, Metrics.ENERGY, MetricStatus.INSUFFICIENT, Algo.ENERGY, computed, value = null,
                        value2 = est.activeKcal, grade = Grade.C, reason = ds.reason ?: REASON_STEPS_INCOMPLETE,
                        detail = linkedMapOf("resting" to est.restingKcal, "active" to est.activeKcal))
                }
            }
        }
        return out
    }

    /** Rebuilds every STEPS / ENERGY row from the stored vendor count and gap minutes (after a calibration or profile change). */
    private fun rewriteDayRows(deviceId: Long, computed: String) {
        val zone = zone()
        val todayE = todayDay(zone)
        val cal = calibration(deviceId)
        val profile = profile()
        val rows = science.nightly(deviceId, Metrics.STEPS, ALL_LO, ALL_HI)
        if (rows.isEmpty()) return
        val out = ArrayList<NightlyRow>()
        for (r in rows) {
            val d = EngineTime.epochDay(r.day)
            val vendor = if (r.status == MetricStatus.NO_DATA.key) null else r.value
            val j = FlatJson.decode(r.detailJson)
            val gapMin = j.int("gapMinDaytime") ?: 0
            out += dayMetricRows(deviceId, d, vendor, gapMin, todayE, cal, profile, computed, wasToday = j.bool("today"))
        }
        science.putNightly(out)
    }

    // =============================================================== exclusions and baselines

    private fun okPoints(deviceId: Long, metric: String, lo: String = ALL_LO, hi: String = ALL_HI): List<Pair<EpochDay, NightlyRow>> =
        science.nightly(deviceId, metric, lo, hi).filter { it.status == MetricStatus.OK.key && it.value != null && it.provenance.let { p -> Provenance.fromKey(p)?.usable == true } }
            .map { EngineTime.epochDay(it.day) to it }

    /**
     * Wake dates whose window is the ring's own session only (source vendor_only; the vendor onset
     * and wake are a hint). Their rows stay visible (grade C) but no night metric of theirs enters a baseline, the
     * gate counts, the unusual-night history or the timing figures.
     */
    private fun vendorOnlyDays(deviceId: Long): Set<EpochDay> =
        science.nightly(deviceId, Metrics.SLEEP_TIB, ALL_LO, ALL_HI)
            .filter { FlatJson.decode(it.detailJson)["source"] == SleepWindowFinder.SOURCE_VENDOR_ONLY }
            .map { EngineTime.epochDay(it.day) }.toSet()

    /** True when [day]'s [metric] value is kept out of baselines: an exclusion, or a night metric of a vendor-only night. */
    private fun keptOut(metric: String, day: EpochDay, excl: Map<EpochDay, String>, vendorOnly: Set<EpochDay>): Boolean =
        day in excl || (metric in NIGHT_METRICS && day in vendorOnly)

    /** Wake dates kept out of every baseline, with the reason (user tags are not device-bound). */
    private fun exclusions(deviceId: Long, epochs: List<EpochDay>, rhr: List<Pair<EpochDay, Double>>,
        vendorOnly: Set<EpochDay> = vendorOnlyDays(deviceId)): Map<EpochDay, String> {
        val tagRows = science.tags(ALL_LO, ALL_HI)
        if (tagRows.isEmpty()) return emptyMap()
        val tags = HashMap<EpochDay, MutableMap<String, Double?>>()
        for (t in tagRows) tags.getOrPut(EngineTime.epochDay(t.day)) { LinkedHashMap() }[t.tag] = t.value
        val rhrMap = rhr.toMap()
        val floor = BaselineCalc.floorFor(Metrics.RHR)
        return Exclusions.days(tags, rhrMap) { day, excluded ->
            BaselineCalc.compute(rhr.map { NightPoint(it.first, it.second, it.first in excluded || it.first in vendorOnly) }, day, epochFor(epochs, day), floor)
        }
    }

    private fun rhrHistory(deviceId: Long): List<Pair<EpochDay, Double>> = okPoints(deviceId, Metrics.RHR).map { it.first to it.second.value!! }

    private fun rebaseline(deviceId: Long, fromDay: EpochDay, toDay: EpochDay, metrics: List<String>, computed: String) {
        if (toDay < fromDay) return
        val epochs = epochDays(deviceId)
        val vendorOnly = vendorOnlyDays(deviceId)
        val excl = exclusions(deviceId, epochs, rhrHistory(deviceId), vendorOnly)
        val out = ArrayList<BaselineRow>()
        for (metric in metrics) {
            val rows = okPoints(deviceId, metric, EngineTime.iso(fromDay - BaselineCalc.LOOKBACK_DAYS - 1), EngineTime.iso(toDay))
            if (rows.isEmpty() && science.nightly(deviceId, metric, EngineTime.iso(fromDay), EngineTime.iso(toDay)).isEmpty()) continue
            val points = rows.map { NightPoint(it.first, it.second.value!!, keptOut(metric, it.first, excl, vendorOnly)) }
            val floor = BaselineCalc.floorFor(metric)
            val metricEpochs = epochsOf(deviceId, metric, epochs)
            for (d in fromDay..toDay) {
                val ep = epochFor(metricEpochs, d)
                val b = BaselineCalc.compute(points, d, ep, floor)
                out += BaselineRow(deviceId, metric, EngineTime.iso(d), b.median, b.robustSd, b.te, b.n, b.state.name,
                    b.madFloor, ep?.let { EngineTime.iso(it) }, Algo.BASELINE, computed)
            }
        }
        // One transaction for the whole span.
        if (out.isNotEmpty()) science.putBaselines(out)
    }

    private fun baselineFrom(row: BaselineRow): Baseline =
        Baseline(runCatching { BaselineState.valueOf(row.state) }.getOrDefault(BaselineState.NONE), row.n, row.median, row.robustSd, row.madFloor, row.te)

    // =============================================================== read context

    /** What several reads share: epochs, exclusions, the RHR history and the device's capabilities. Built per call. */
    private inner class Ctx(val deviceId: Long) {
        val zone: ZoneId = zone()
        val today: EpochDay = todayDay(zone)
        val epochs: List<EpochDay> = epochDays(deviceId)
        val currentEpoch: EpochDay? = epochFor(epochs, today)
        val rhrRows: List<Pair<EpochDay, NightlyRow>> = okPoints(deviceId, Metrics.RHR)
        val rhr: List<Pair<EpochDay, Double>> = rhrRows.map { it.first to it.second.value!! }
        val vendorOnly: Set<EpochDay> = vendorOnlyDays(deviceId)
        val excl: Map<EpochDay, String> = exclusions(deviceId, epochs, rhr, vendorOnly)
        val r09: Boolean = deviceHasTemperature(deviceId)
        val tempValidated: Boolean = science.gates(deviceId).firstOrNull { it.gate == Gates.TEMP_VALIDATED }?.status == "passed"
        val validations: List<ValidationView> by lazy { validations(deviceId) }
        val rhrNights: List<RhrNight> = rhrRows.map { (d, r) ->
            val vendor = d in vendorOnly
            val reason = excl[d] ?: if (vendor) REASON_VENDOR_ONLY else null
            RhrNight(d, r.value!!, FlatJson.decode(r.detailJson).bool("flagEligible") && !vendor, reason != null, reason)
        }
        private val baselineCache = HashMap<Pair<String, EpochDay>, Baseline>()

        fun baseline(metric: String, day: EpochDay): Baseline = baselineCache.getOrPut(metric to day) {
            science.baseline(deviceId, metric, EngineTime.iso(day))?.let { baselineFrom(it) } ?: run {
                val points = okPoints(deviceId, metric, EngineTime.iso(day - BaselineCalc.LOOKBACK_DAYS - 1), EngineTime.iso(day))
                    .map { NightPoint(it.first, it.second.value!!, keptOut(metric, it.first, excl, vendorOnly)) }
                BaselineCalc.compute(points, day, epochFor(epochsOf(deviceId, metric, epochs), day), BaselineCalc.floorFor(metric))
            }
        }

        fun validationFor(metric: String): ValidationView? =
            validations.filter { it.metric == metric }.sortedWith(compareByDescending<ValidationView> { it.isAccuracy }.thenByDescending { it.n }).firstOrNull()
    }

    // =============================================================== reads

    private fun view(ctx: Ctx, r: NightlyRow, withBaseline: Boolean, detail: Map<String, String>? = null): MetricView {
        val d = EngineTime.epochDay(r.day)
        val status = MetricStatus.fromKey(r.status) ?: MetricStatus.NO_DATA
        val b = if (withBaseline && status == MetricStatus.OK && r.metric in Metrics.BASELINED) ctx.baseline(r.metric, d) else null
        val value = r.value
        val bv = b?.let {
            val median = it.median
            val dev = if (median != null && value != null) value - median else null
            BaselineView(it.state, it.n, median, it.robustSd, it.te, dev, value?.let { v -> BaselineCalc.z(v, it) })
        }
        return MetricView(
            metric = r.metric, day = EngineTime.date(d), status = status, value = r.value, value2 = r.value2, n = r.n, coverage = r.coverage,
            provenance = Provenance.fromKey(r.provenance) ?: Provenance.NO_DATA, grade = Grade.fromKey(r.grade), reason = r.reason,
            detail = detail ?: FlatJson.decode(r.detailJson).filterValues { it != null }.mapValues { it.value!! },
            baseline = bv, validation = if (r.metric in COMPARABLE) ctx.validationFor(r.metric) else null,
        )
    }

    private fun lockedView(metric: String, day: LocalDate) =
        MetricView(metric = metric, day = day, status = MetricStatus.LOCKED, reason = LOCKED_REASON)

    /** Window detail as the UI wants it: clock times as local "HH:mm", minutes as text. */
    private fun windowDetail(day: EpochDay, raw: Map<String, String?>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (k in listOf("onset", "wake", "stillStart", "stillEnd", "vendorStart", "vendorEnd")) {
            raw.dbl(k)?.let { out[k] = EngineTime.hhmm(day * 1440 + it.toLong()) }
        }
        for (k in listOf("onsetUnc", "wakeUnc", "source", "gapMin", "edgeDisagrees", "hrConfirmed", "provisional")) raw[k]?.let { out[k] = it }
        return out
    }

    private fun gapPairs(deviceId: Long, fromLocal: LocalMin, toLocal: LocalMin, zone: ZoneId): List<Pair<String, String>> =
        localGaps(deviceId, fromLocal, toLocal, zone).map { EngineTime.hhmm(it.start) to EngineTime.hhmm(it.end) }

    /** Stored gaps overlapping [fromLocal, toLocal), clipped, on the local time line. */
    private fun localGaps(deviceId: Long, fromLocal: LocalMin, toLocal: LocalMin, zone: ZoneId): List<Gap> =
        science.gaps(deviceId, EngineTime.utcOf(fromLocal, zone), EngineTime.utcOf(toLocal, zone)).mapNotNull { g ->
            val s = maxOf(fromLocal, EngineTime.localMin(g.startUtc, zone))
            val e = minOf(toLocal, EngineTime.localMin(g.endUtc, zone))
            if (e > s) Gap(s, e, g.kind) else null
        }

    override fun night(deviceId: Long, day: LocalDate): NightReport = night(Ctx(deviceId), day.toEpochDay())

    private fun night(ctx: Ctx, d: EpochDay): NightReport {
        val deviceId = ctx.deviceId
        val date = EngineTime.date(d)
        val rows = science.nightlyOn(deviceId, EngineTime.iso(d)).associateBy { it.metric }
        val stored = rows[Metrics.SLEEP_TIB]
        // A night awaiting the activity record reads like a night without a row: not worked out yet.
        val pending = stored != null && FlatJson.decode(stored.detailJson).bool("pending")
        val tib = stored.takeUnless { pending }
        val hasData = tib != null && tib.status != MetricStatus.NO_DATA.key
        val window = tib?.let { view(ctx, it, withBaseline = true, detail = windowDetail(d, FlatJson.decode(it.detailJson))) }
        val asleep = if (pending) null else rows[Metrics.SLEEP_ASLEEP]?.let { view(ctx, it, withBaseline = false) }
        val rhr = if (pending) null else rows[Metrics.RHR]?.let { view(ctx, it, withBaseline = true) }
        val temp = if (!ctx.r09 || pending) null else rows[Metrics.TEMP]?.let { view(ctx, it, withBaseline = true) }
            ?.let { t ->
                // One band rule for UI and engine: max(0.4, TE), or max(validated half-width, TE) after the gate.
                val te = (t.baseline ?: return@let t).te
                val half = if (ctx.tempValidated) ctx.validationFor(Metrics.TEMP)?.let { (it.loaHigh - it.loaLow) / 2.0 } else null
                t.copy(detail = t.detail + ("band" to NightTemperatureCalc.displayBand(te, half).toString()))
            }
            ?: MetricView(Metrics.TEMP, date, MetricStatus.NO_DATA, reason = REASON_NO_WINDOW)

        val res = UnusualNightCalc.classify(ctx.rhrNights, d, epochFor(ctx.epochs, d))
        val flagDetail = LinkedHashMap<String, String>()
        res.delta?.let { flagDetail["rhrDelta"] = it.toString() }
        flagDetail["baselineNights"] = res.baselineNights.toString()
        // The nights the "your usual" resting-HR baseline holds as of this night (every OK night of the epoch, capped as
        // the baseline is): the count the "your usual" words use, not the classifier's flag-eligible count.
        flagDetail["usualNights"] = ctx.baseline(Metrics.RHR, d).n.toString()
        flagDetail["needNights"] = UnusualNightCalc.MIN_BASELINE_NIGHTS.toString()
        if (res.elevatedRun) flagDetail["elevatedRun"] = "true"
        // The exact count for "above your usual on n of the last 5 nights".
        res.elevatedNights?.let { flagDetail["elevatedNights"] = it.toString() }
        // Temperature corroborates only outside its band, with its spread floored at one 0.8 °C step's error.
        val zTemp = if (ctx.tempValidated && temp?.status == MetricStatus.OK) temp.baseline?.let { b ->
            val dev = b.deviation ?: return@let null
            val band = temp.detail["band"]?.toDoubleOrNull() ?: NightTemperatureCalc.displayBand(b.te, null)
            val sd = maxOf(b.robustSd ?: 0.0, ChangeCalc.TEMP_STEP_SE_C)
            if (kotlin.math.abs(dev) < band) 0.0 else dev / sd
        } else null
        val corroborating = if (res.flag == NightFlag.YELLOW || res.flag == NightFlag.RED || res.flag == NightFlag.ANNOTATED)
            UnusualNightCalc.corroborating(null, zTemp, null) else emptyList()
        if (corroborating.isNotEmpty()) flagDetail["corroborating"] = corroborating.joinToString(",")
        (res.annotation ?: ctx.excl[d])?.let { flagDetail["annotation"] = it }

        return NightReport(
            day = date, hasData = hasData, window = window, asleep = asleep, rhr = rhr, temp = temp,
            hrv = lockedView(Metrics.LN_RMSSD, date), breathing = lockedView(Metrics.BREATHING, date),
            flag = res.flag, flagDetail = flagDetail,
            tags = science.tags(EngineTime.iso(d), EngineTime.iso(d)).map { it.tag },
            gapsText = gapPairs(deviceId, SleepWindowFinder.spanStart(d), SleepWindowFinder.spanEnd(d), ctx.zone),
        )
    }

    override fun nights(deviceId: Long, lastDay: LocalDate, count: Int): List<NightReport> {
        if (count <= 0) return emptyList()
        val ctx = Ctx(deviceId)
        val last = lastDay.toEpochDay()
        return (0 until count).map { night(ctx, last - it) }
    }

    override fun day(deviceId: Long, day: LocalDate): DayReport {
        val ctx = Ctx(deviceId)
        val d = day.toEpochDay()
        val from = d * 1440
        val to = (d + 1) * 1440
        val (lo, hi) = utcSpan(from, to, ctx.zone)
        val hr = science.samples(deviceId, lo, hi, setOf(HR)).filter { it.metric == HR && lm(it) in from until to }
        val (ok, flagged) = hr.partition { it.tag.provenance.usable }
        val values = ok.map { it.value }
        val rows = science.nightlyOn(deviceId, EngineTime.iso(d)).associateBy { it.metric }
        val steps = rows[Metrics.STEPS]?.let { view(ctx, it, withBaseline = true) }
        val energy = rows[Metrics.ENERGY]?.let { view(ctx, it, withBaseline = false) }
        val dayGaps = localGaps(deviceId, from, to, ctx.zone)
        val gapDaytime = rows[Metrics.STEPS]?.let { FlatJson.decode(it.detailJson).int("gapMinDaytime") }
            ?: Wear.gapMinutes(dayGaps, from + StepsCalc.DAY_FROM_MIN, from + StepsCalc.DAY_TO_MIN)
        return DayReport(
            day = day, hrCount = ok.size, hrFlagged = flagged.size, hrMin = values.minOrNull(), hrMax = values.maxOrNull(),
            hrMedian = Stats.median(values), steps = steps, energy = energy,
            gaps = dayGaps.map { EngineTime.hhmm(it.start) to EngineTime.hhmm(it.end) },
            soFar = d == ctx.today, gapHoursDaytime = gapDaytime / 60.0,
        )
    }

    override fun change(deviceId: Long, metric: String, day: LocalDate): ChangeView? {
        if (metric !in Metrics.BASELINED || metric == Metrics.LN_RMSSD || metric == Metrics.BREATHING) return null
        val ctx = Ctx(deviceId)
        if (metric == Metrics.TEMP && !ctx.r09) return null
        return change(ctx, metric, day.toEpochDay())
    }

    private fun change(ctx: Ctx, metric: String, d: EpochDay): ChangeView {
        val b = ctx.baseline(metric, d)
        val recentRows = okPoints(ctx.deviceId, metric, EngineTime.iso(d - (ChangeCalc.WINDOW_DAYS - 1)), EngineTime.iso(d))
            .filter { it.first < ctx.today || metric !in setOf(Metrics.STEPS, Metrics.ENERGY) }
        val recent = recentRows.map { NightPoint(it.first, it.second.value!!, false) }
        val loa = ctx.validationFor(metric)?.takeIf { it.isAccuracy }?.let { (it.loaHigh - it.loaLow) / 2.0 }
        val edgeUnc = if (metric in Metrics.SLEEP) {
            science.nightly(ctx.deviceId, Metrics.SLEEP_TIB, EngineTime.iso(d - (ChangeCalc.WINDOW_DAYS - 1)), EngineTime.iso(d))
                .filter { it.status == MetricStatus.OK.key }
                .mapNotNull { r -> FlatJson.decode(r.detailJson).let { j -> val a = j.dbl("onsetUnc"); val w = j.dbl("wakeUnc"); if (a != null && w != null) (a + w) / 2.0 else null } }
                .let { Stats.mean(it) }
        } else null
        val c = ChangeCalc.compute(metric, recent, d, b, loa, edgeUnc)
        val allAB = recentRows.isNotEmpty() && recentRows.all { val g = Grade.fromKey(it.second.grade); g == Grade.A || g == Grade.B }
        val may = c.messageOk && allAB
        // Grade C never gives a message of any tier: "trend only", also for "possibly" and "no change".
        val blocked = if (c.mean7 != null && !allAB) REASON_GRADE_C else c.blockedBy
        return ChangeView(metric, EngineTime.date(d), c.nights, c.mean7, c.delta, c.tier, c.direction, c.nightsBeyond,
            b.state == BaselineState.PROVISIONAL, may, blocked, b.robustSd)
    }

    private fun freeDays(): Set<Int> = science.meta(META_FREE_DAYS)?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.filter { it in 1..7 }?.toSet()
        ?: SleepTiming.DEFAULT_FREE_DAYS

    private data class TimingData(val view: TimingView, val free28: Int, val work28: Int)

    private fun timingData(deviceId: Long, d: EpochDay, zone: ZoneId): TimingData {
        val lo = EngineTime.iso(d - 27)
        val hi = EngineTime.iso(d)
        val onsets = okPoints(deviceId, Metrics.SLEEP_ONSET, lo, hi).associate { it.first to it.second.value!! }
        val wakes = okPoints(deviceId, Metrics.SLEEP_WAKE, lo, hi).associate { it.first to it.second.value!! }
        val vendorOnly = vendorOnlyDays(deviceId)
        val spans = onsets.keys.filter { it in wakes && it !in vendorOnly }.sorted().map { day ->
            NightSpan(day, day * 1440 + onsets.getValue(day).toLong(), day * 1440 + wakes.getValue(day).toLong())
        }
        val byDay = spans.associateBy { it.day }
        val sriNights = ((d - (SleepTiming.SRI_DAYS - 1))..d).map { byDay[it] }
        val gaps = localGaps(deviceId, (d - SleepTiming.SRI_DAYS) * 1440, (d + 1) * 1440, zone)
        val sri = SleepTiming.sri(sriNights, gaps)
        var inARow = 0
        while (byDay.containsKey(d - inARow)) inARow++
        val free = freeDays()
        val freeN = spans.count { SleepTiming.isoWeekday(it.day) in free }
        val view = TimingView(sri?.value, inARow, SleepTiming.meanMidSleep(spans), SleepTiming.socialJetlag(spans, free), spans.size, sri?.validShare)
        return TimingData(view, freeN, spans.size - freeN)
    }

    override fun timing(deviceId: Long, day: LocalDate): TimingView = timingData(deviceId, day.toEpochDay(), zone()).view

    // =============================================================== gates

    private fun evidence(deviceId: Long, today: EpochDay, zone: ZoneId, r09: Boolean): GateEvidence {
        val epochs = epochDays(deviceId)
        val current = epochFor(epochs, today)
        val rhrRows = okPoints(deviceId, Metrics.RHR)
        val rhr = rhrRows.map { it.first to it.second.value!! }
        val vendorOnly = vendorOnlyDays(deviceId)
        val excl = exclusions(deviceId, epochs, rhr, vendorOnly)
        // Counted through today's night, in the epoch of today's lines: a reset that starts tomorrow does
        // not show "learning 0 of 14" above today's comparisons with the old usual; from tomorrow both use the new one.
        fun baselineN(metric: String, points: List<Pair<EpochDay, Double>>): Int =
            BaselineCalc.compute(points.map { NightPoint(it.first, it.second, keptOut(metric, it.first, excl, vendorOnly)) }, today + 1,
                if (metric == Metrics.TEMP) epochFor(epochsOf(deviceId, metric, epochs), today) else current, BaselineCalc.floorFor(metric)).n
        val flagNights = rhrRows.count { (d, r) ->
            d <= today && (current == null || d >= current) && d !in excl && d !in vendorOnly && FlatJson.decode(r.detailJson).bool("flagEligible")
        }
        val cap = captureChecks(deviceId)
        val ringLn = okPoints(deviceId, Metrics.LN_RMSSD).map { it.first }.toSet()
        val chest = science.imports(Metrics.LN_RMSSD, null).filter { it.sourceKind == "chest_strap" && EngineTime.epochDay(it.day) in ringLn }
        val tempValidation = if (r09) validations(deviceId).filter { it.metric == Metrics.TEMP && it.referenceKind == "logger" }.maxByOrNull { it.n } else null
        val cal = calibration(deviceId)
        val timing = timingData(deviceId, today, zone)
        return GateEvidence(
            capturePassed = CaptureChecker.gate(cap), captureRateHz = cap.maxByOrNull { it.seconds }?.rateHz,
            chestStrapHrvNights = chest.count { it.context == "night" }, chestStrapHrvMornings = chest.count { it.context == "morning" },
            rhrBaselineNights = baselineN(Metrics.RHR, rhr), flagBaselineNights = flagNights,
            hasTemperature = r09,
            tempBaselineNights = if (r09) baselineN(Metrics.TEMP, okPoints(deviceId, Metrics.TEMP).map { it.first to it.second.value!! }) else 0,
            loggerTempNights = tempValidation?.n ?: 0,
            loggerTempLoaHalfWidth = tempValidation?.let { (it.loaHigh - it.loaLow) / 2.0 },
            stepPacesCalibrated = cal.perPace.size, stepPacesAgree = StepsCalc.withinWalkTolerance(cal),
            sriValidShare = timing.view.sriValidShare, sleepWindowDaysInARow = timing.view.sriDays, sleepWindowNights28 = timing.view.nights,
            freeNights28 = timing.free28, workNights28 = timing.work28,
            loggerTempRejectReason = tempValidation?.let { v -> if (v.accepted == true) null else v.note ?: AgreementCalc.R_TEMP_COARSE },
        )
    }

    private fun evidenceMap(e: GateEvidence, s: GateState): Map<String, Any?> = linkedMapOf(
        "have" to s.have, "need" to s.need, "unlocks" to s.unlocks,
        "capturePassed" to e.capturePassed, "captureRateHz" to e.captureRateHz,
        "chestStrapHrvNights" to e.chestStrapHrvNights, "chestStrapHrvMornings" to e.chestStrapHrvMornings,
        "rhrBaselineNights" to e.rhrBaselineNights, "flagBaselineNights" to e.flagBaselineNights,
        "hasTemperature" to e.hasTemperature, "tempBaselineNights" to e.tempBaselineNights,
        "loggerTempNights" to e.loggerTempNights, "loggerTempLoaHalfWidth" to e.loggerTempLoaHalfWidth,
        "stepPacesCalibrated" to e.stepPacesCalibrated, "stepPacesAgree" to e.stepPacesAgree,
        "sriValidShare" to e.sriValidShare, "sleepWindowDaysInARow" to e.sleepWindowDaysInARow,
        "sleepWindowNights28" to e.sleepWindowNights28, "freeNights28" to e.freeNights28, "workNights28" to e.workNights28,
    )

    private fun refreshGates(deviceId: Long, today: EpochDay, zone: ZoneId, r09: Boolean, computed: String) {
        val e = evidence(deviceId, today, zone, r09)
        val states = Gates.evaluate(e)
        // One transaction for every gate.
        science.putGates(states.map { s ->
            GateRow(deviceId, s.gate, if (s.passed) "passed" else "locked", FlatJson.encode(evidenceMap(e, s)), computed, "auto", gateAlgo(s.gate))
        })
        // Temperature grade follows the temperature_validated gate on its result.
        val validated = states.firstOrNull { it.gate == Gates.TEMP_VALIDATED }?.passed == true
        if (r09) {
            val want = if (validated) Grade.B.key else Grade.C.key
            val fix = science.nightly(deviceId, Metrics.TEMP, ALL_LO, ALL_HI).filter { it.status == MetricStatus.OK.key && it.grade != want }
            if (fix.isNotEmpty()) science.putNightly(fix.map { it.copy(grade = want) })
        }
    }

    override fun gates(deviceId: Long): List<GateView> {
        val rows = science.gates(deviceId).associateBy { it.gate }
        if (rows.isEmpty()) {
            val zone = zone()
            return Gates.evaluate(evidence(deviceId, todayDay(zone), zone, deviceHasTemperature(deviceId)))
                .map { GateView(it.gate, it.passed, it.have, it.need, it.unlocks) }
        }
        return Gates.ALL.mapNotNull { g ->
            rows[g]?.let { r ->
                val j = FlatJson.decode(r.evidenceJson)
                GateView(g, r.status == "passed", j["have"] ?: "", j["need"] ?: "", j["unlocks"] ?: "")
            }
        }
    }

    // =============================================================== validations

    private fun pairsFor(deviceId: Long, metric: String, refs: List<ImportRow>, epochStart: EpochDay?): List<Pair2> {
        val ring = okPoints(deviceId, metric).filter { (d, r) ->
            (epochStart == null || d >= epochStart) && Grade.fromKey(r.grade).let { it == Grade.A || it == Grade.B || it == Grade.C }
        }.associate { it.first to it.second.value!! }
        val usableRefs = refs.filter { metric == Metrics.STEPS || it.context == "night" }
        val pairs = usableRefs.groupBy { EngineTime.epochDay(it.day) }.mapNotNull { (d, list) ->
            ring[d]?.let { Pair2(it, list.maxBy { r -> r.createdUtc }.value) }
        }
        if (metric != Metrics.TEMP || pairs.isEmpty()) return pairs
        // Temperature: nightly deviations from each device's own mean over the paired nights.
        val rm = pairs.sumOf { it.ring } / pairs.size
        val fm = pairs.sumOf { it.reference } / pairs.size
        return pairs.map { Pair2(it.ring - rm, it.reference - fm) }
    }

    private fun refreshValidations(deviceId: Long, computed: String) {
        val allEpochs = epochDays(deviceId)
        val epochStart = epochFor(allEpochs, todayDay(zone()))
        val tempEpochStart = epochFor(epochsOf(deviceId, Metrics.TEMP, allEpochs), todayDay(zone()))
        val firmware = science.firmwareHistory(deviceId).lastOrNull()?.second
        val fresh = LinkedHashMap<Triple<String, String, String>, String>()
        val groups = science.imports(null, null).filter { it.metric in COMPARABLE }.groupBy { Triple(it.sourceDevice, it.sourceKind, it.metric) }
        for ((key, refs) in groups) {
            val (device, kind, metric) = key
            val a: Agreement = AgreementCalc.compute(pairsFor(deviceId, metric, refs, if (metric == Metrics.TEMP) tempEpochStart else epochStart)) ?: continue
            val payload = linkedMapOf<String, Any?>(
                "referenceDevice" to device, "referenceKind" to kind, "metric" to metric,
                "isAccuracy" to AgreementCalc.isAccuracy(kind, metric),
                "n" to a.n, "bias" to a.bias, "sdDiff" to a.sdDiff, "loaLow" to a.loaLow, "loaHigh" to a.loaHigh, "mape" to a.mape,
                "demingSlope" to a.demingSlope, "demingIntercept" to a.demingIntercept, "fewPairs" to a.fewPairs,
                "accepted" to if (metric == Metrics.TEMP) AgreementCalc.temperatureAccepted(a) else null,
                "acceptReason" to if (metric == Metrics.TEMP) AgreementCalc.temperatureRejectReason(a) else null,
                "firmware" to firmware, "algo" to Algo.AGREEMENT,
            )
            fresh[key] = FlatJson.encode(payload)
        }
        val active = science.calibrations(deviceId, KIND_VALIDATION).filter { it.active }
        val kept = HashSet<Triple<String, String, String>>()
        for (row in active) {
            val j = FlatJson.decode(row.payloadJson)
            val key = Triple(j["referenceDevice"] ?: "", j["referenceKind"] ?: "", j["metric"] ?: "")
            if (fresh[key] == row.payloadJson && key !in kept) kept += key else science.setCalibrationActive(row.id, false)
        }
        for ((key, payload) in fresh) {
            if (key in kept) continue
            science.addCalibration(CalibrationRow(deviceId = deviceId, kind = KIND_VALIDATION, metric = key.third, day = null, tUtc = computed, payloadJson = payload))
        }
    }

    override fun validations(deviceId: Long): List<ValidationView> =
        science.calibrations(deviceId, KIND_VALIDATION).filter { it.active }.mapNotNull { row ->
            val j = FlatJson.decode(row.payloadJson)
            val metric = j["metric"] ?: return@mapNotNull null
            val kind = j["referenceKind"] ?: return@mapNotNull null
            ValidationView(
                metric = metric, referenceDevice = j["referenceDevice"] ?: "", referenceKind = kind,
                isAccuracy = AgreementCalc.isAccuracy(kind, metric), n = j.int("n") ?: 0, bias = j.dbl("bias") ?: 0.0,
                loaLow = j.dbl("loaLow") ?: 0.0, loaHigh = j.dbl("loaHigh") ?: 0.0, mape = j.dbl("mape"),
                demingSlope = j.dbl("demingSlope"), demingIntercept = j.dbl("demingIntercept"), fewPairs = j.bool("fewPairs"),
                accepted = if (metric == Metrics.TEMP) j.bool("accepted") else null,
                deviationsOnly = metric == Metrics.TEMP, note = if (metric == Metrics.TEMP) j["acceptReason"] else null,
            )
        }.sortedWith(compareBy({ it.metric }, { it.referenceDevice }))

    // =============================================================== tag effects

    override fun tagEffects(deviceId: Long): List<TagEffectView> {
        val ctx = Ctx(deviceId)
        val tagRows = science.tags(ALL_LO, ALL_HI)
        if (tagRows.isEmpty()) return emptyList()
        // A tag counts only when it says something happened: no value, or a value above 0 (0 drinks is not alcohol);
        // felt stress only at 4 or 5 of 5.
        val present = tagRows.filter { t ->
            val v = t.value
            if (t.tag == TagNames.FELT_STRESS) v == null || v >= FELT_STRESS_MIN else v == null || v > 0.0
        }
        val tagDays: Map<String, Set<EpochDay>> = present.groupBy { it.tag }.mapValues { e -> e.value.map { EngineTime.epochDay(it.day) }.toSet() }
        val epoch = ctx.currentEpoch
        val out = ArrayList<TagEffectView>()
        for (metric in TAG_EFFECT_METRICS) {
            if (metric == Metrics.TEMP && !ctx.r09) continue
            // Grade A/B values only: no effect is ever reported from rough (grade C) values.
            val rows = okPoints(deviceId, metric).filter { (d, r) ->
                (epoch == null || d >= epoch) && Grade.fromKey(r.grade).let { it == Grade.A || it == Grade.B }
            }
            if (rows.isEmpty()) continue
            for (tag in TagNames.ALL) {
                val days = tagDays[tag] ?: continue
                val tagged = rows.filter { it.first in days }.map { it.second.value!! }
                if (tagged.isEmpty()) continue
                // Comparison: OK nights without this tag and outside the exclusion set (no other excluding tag, no carry-over).
                val comparison = rows.filter { it.first !in days && it.first !in ctx.excl }.map { it.second.value!! }
                val e = TagEffectCalc.compute(tagged, comparison, Random(TagEffectCalc.SEED))
                out += TagEffectView(tag, metric, e.tagged, e.comparison, e.diff, e.ciLow, e.ciHigh, e.reportable)
            }
        }
        return out
    }

    // =============================================================== capture check

    /** Per device: the raw_samples stamp the cached capture checks were computed on. */
    private val captureCache = HashMap<Long, Pair<RawStamp, List<CaptureCheck>>>()

    /** The capture checks of [deviceId], recomputed only when its raw rows changed (row count or newest time). */
    private fun captureChecks(deviceId: Long): List<CaptureCheck> {
        val stamp = science.rawStamp(deviceId)
        synchronized(captureCache) { captureCache[deviceId]?.takeIf { it.first == stamp }?.let { return it.second } }
        val checks = computeCaptureChecks(deviceId)
        synchronized(captureCache) { captureCache[deviceId] = stamp to checks }
        return checks
    }

    private fun computeCaptureChecks(deviceId: Long): List<CaptureCheck> = science.rawSessions(deviceId).mapNotNull { s ->
        if ((s.kinds["ppg"] ?: 0) == 0) return@mapNotNull null
        val hi = EngineTime.utcOfEpochSecond(EngineTime.epochSecond(s.endUtc) + 1)
        val arrivals = science.rawSamples(deviceId, s.startUtc, hi).filter { it.kind == "ppg" }.map { it.elapsedMs }.sorted()
        if (arrivals.isEmpty()) null else CaptureChecker.check(CaptureSession(arrivals.toLongArray(), null))
    }

    override fun captureCheck(deviceId: Long): CaptureCheckView {
        val checks = captureChecks(deviceId)
        if (checks.isEmpty()) return CaptureCheckView(0, 0.0, null, false, VERDICT_NO_CAPTURE)
        val passed = CaptureChecker.gate(checks)
        val longest = checks.maxBy { it.seconds }
        return CaptureCheckView(checks.size, checks.sumOf { it.seconds }, longest.rateHz, passed,
            if (passed) CaptureChecker.R_PASSED else longest.reason)
    }

    override fun hasTemperature(deviceId: Long): Boolean = deviceHasTemperature(deviceId)

    override fun fallbackShares(deviceId: Long): Map<String, Double> {
        val hi = nowUtc()
        val lo = EngineTime.utcOfEpochSecond(EngineTime.epochSecond(hi) - HONESTY_DAYS * 86_400L)
        val metrics = if (deviceHasTemperature(deviceId)) setOf(HR, STEPS, TEMP_METRIC) else setOf(HR, STEPS)
        return science.samples(deviceId, lo, hi, metrics).filter { it.metric in metrics }.groupBy { it.metric }
            .mapValues { (_, v) -> VendorScreen.fallbackShare(v.map { it.tag }) }
    }

    override fun flagStats(deviceId: Long): FlagStats {
        val ctx = Ctx(deviceId)
        val epoch = ctx.currentEpoch
        val nights = ctx.rhrNights.filter { (epoch == null || it.day >= epoch) && it.day <= ctx.today }
        val tagDays = science.tags(ALL_LO, ALL_HI).map { EngineTime.epochDay(it.day) }.toSet()
        var flagged = 0
        var withTag = 0
        for (n in nights) {
            val f = UnusualNightCalc.classify(ctx.rhrNights, n.day, epoch).flag
            if (f != NightFlag.YELLOW && f != NightFlag.RED) continue
            flagged++
            if ((-2L..2L).any { (n.day + it) in tagDays }) withTag++
        }
        val since = epoch ?: ctx.rhrNights.minOfOrNull { it.day }
        return FlagStats(flagged, withTag, since?.let { EngineTime.date(it) })
    }

    // =============================================================== user actions

    private fun afterTagChange(day: LocalDate) {
        val zone = zone()
        val today = todayDay(zone)
        val computed = nowUtc()
        for (dev in store.devices()) {
            if (science.nightly(dev.id, Metrics.SLEEP_TIB, ALL_LO, ALL_HI).isEmpty() && science.nightly(dev.id, Metrics.STEPS, ALL_LO, ALL_HI).isEmpty()) continue
            rebaseline(dev.id, minOf(day.toEpochDay(), today), today, Metrics.BASELINED, computed)
            refreshGates(dev.id, today, zone, hasTemperatureSensor(dev), computed)
        }
    }

    override fun setTag(day: LocalDate, tag: String, value: Double?, note: String?) {
        require(tag in TagNames.ALL) { "unknown tag: $tag" }
        science.putTag(day.toString(), tag, value, note)
        afterTagChange(day)
    }

    override fun removeTag(day: LocalDate, tag: String) {
        science.removeTag(day.toString(), tag)
        afterTagChange(day)
    }

    override fun tagsOn(day: LocalDate): List<Pair<String, Double?>> = science.tags(day.toString(), day.toString()).map { it.tag to it.value }

    private fun walks(deviceId: Long): List<CountedWalk> = science.calibrations(deviceId, KIND_WALK).filter { it.active }.mapNotNull { r ->
        val j = FlatJson.decode(r.payloadJson)
        val pace = j["pace"] ?: return@mapNotNull null
        CountedWalk(pace, j.int("trueSteps") ?: return@mapNotNull null, j.int("ringSteps") ?: return@mapNotNull null)
    }

    private fun calibration(deviceId: Long): StepCalibration = StepsCalc.calibrate(walks(deviceId))

    private fun calibrationView(cal: StepCalibration) = StepCalibrationView(cal.calibrated, cal.ratio, cal.ratioLow, cal.ratioHigh,
        cal.walksByPace, StepsCalc.withinWalkTolerance(cal))

    override fun addCountedWalk(deviceId: Long, pace: String, trueSteps: Int, ringBefore: Int, ringAfter: Int,
        beforeAgeS: Long?, afterAgeS: Long?): WalkResult {
        val computed = nowUtc()
        val zone = zone()
        val walk = CountedWalk(pace, trueSteps, ringAfter - ringBefore)
        // A ring total older than 5 s can be off by many steps (the stored totals are throttled): never calibrate on it.
        val stale = listOfNotNull(beforeAgeS, afterAgeS).any { it > WALK_MAX_AGE_S }
        // A typed total has no freshness evidence: the only number the user can read off is the throttled stored
        // total. Only a walk with both totals from a live reading at most 5 s old calibrates.
        val typed = beforeAgeS == null || afterAgeS == null
        val reason = when {
            stale -> REASON_WALK_STALE
            typed -> REASON_WALK_TYPED
            else -> StepsCalc.rejectReason(walk)
        }
        val ratio = StepsCalc.walkRatio(walk)
        val active = !stale && !typed
        science.addCalibration(CalibrationRow(deviceId = deviceId, kind = KIND_WALK, metric = Metrics.STEPS, day = EngineTime.iso(todayDay(zone)),
            tUtc = computed, active = active, payloadJson = FlatJson.encode(linkedMapOf("pace" to pace, "trueSteps" to trueSteps, "ringSteps" to walk.ringSteps,
                "ringBefore" to ringBefore, "ringAfter" to ringAfter, "beforeAgeS" to beforeAgeS, "afterAgeS" to afterAgeS, "typed" to typed,
                "accepted" to (reason == null), "ratio" to ratio, "reason" to reason))))
        val cal = calibration(deviceId)
        science.addCalibration(CalibrationRow(deviceId = deviceId, kind = KIND_RATIO, metric = Metrics.STEPS, day = EngineTime.iso(todayDay(zone)),
            tUtc = computed, payloadJson = FlatJson.encode(linkedMapOf("calibrated" to cal.calibrated, "ratio" to cal.ratio,
                "ratioLow" to cal.ratioLow, "ratioHigh" to cal.ratioHigh, "pacesAgree" to StepsCalc.withinWalkTolerance(cal),
                "slow" to cal.perPace[StepsCalc.PACE_SLOW], "normal" to cal.perPace[StepsCalc.PACE_NORMAL], "brisk" to cal.perPace[StepsCalc.PACE_BRISK],
                "algo" to Algo.STEPS))))
        rewriteDayRows(deviceId, computed)
        val first = science.nightly(deviceId, Metrics.STEPS, ALL_LO, ALL_HI).firstOrNull()?.day?.let { EngineTime.epochDay(it) }
        val today = todayDay(zone)
        if (first != null) rebaseline(deviceId, first, today, listOf(Metrics.STEPS), computed)
        refreshGates(deviceId, today, zone, deviceHasTemperature(deviceId), computed)
        return WalkResult(reason == null, ratio, reason, calibrationView(cal))
    }

    override fun stepCalibration(deviceId: Long): StepCalibrationView = calibrationView(calibration(deviceId))

    private fun afterReferenceChange() {
        val zone = zone()
        val today = todayDay(zone)
        val computed = nowUtc()
        for (dev in store.devices()) {
            refreshValidations(dev.id, computed)
            refreshGates(dev.id, today, zone, hasTemperatureSensor(dev), computed)
        }
    }

    override fun addReference(sourceDevice: String, sourceKind: String, metric: String, day: LocalDate, context: String, value: Double): Boolean {
        require(sourceDevice.isNotBlank()) { "device name required" }
        require(sourceKind in SOURCE_KINDS) { "unknown kind: $sourceKind" }
        require(context in CONTEXTS) { "unknown context: $context" }
        // The same checks as a CSV line (ranges, whole clock minutes): one table for every entry path.
        val (converted, why) = ReferenceCsv.convert(metric, ReferenceCsv.text(value))
        requireNotNull(converted) { why ?: "bad value" }
        val isNew = science.putImport(ImportRow(sourceDevice = sourceDevice.trim(), sourceKind = sourceKind, metric = converted.first,
            day = day.toString(), context = context, value = converted.second, unit = ReferenceCsv.unitOf(converted.first),
            provenance = Provenance.USER_ENTERED.key, batch = null, note = null, createdUtc = nowUtc()))
        afterReferenceChange()
        return isNew
    }

    override fun importReferenceCsv(text: String): ImportReport {
        val parsed = ReferenceCsv.parse(text)
        val batch = nowUtc()
        var added = 0
        var updated = 0
        for (e in parsed.entries) {
            val isNew = science.putImport(ImportRow(sourceDevice = e.device, sourceKind = e.kind, metric = e.metric, day = e.day.toString(),
                context = e.context, value = e.value, unit = e.unit, provenance = Provenance.EXTERNAL_IMPORT.key, batch = batch,
                note = null, createdUtc = batch))
            if (isNew) added++ else updated++
        }
        if (parsed.entries.isNotEmpty()) afterReferenceChange()
        return ImportReport(added, updated, parsed.rejected)
    }

    override fun references(): List<String> = science.imports(null, null).map { it.sourceDevice }.distinct().sorted()

    override fun referenceEntries(): List<ReferenceEntryView> = science.imports(null, null)
        .map { ReferenceEntryView(it.id, it.sourceDevice, it.sourceKind, it.metric, LocalDate.parse(it.day), it.context, it.value, it.unit, it.provenance) }
        .sortedWith(compareBy<ReferenceEntryView>({ it.sourceDevice }, { it.day }, { it.metric }, { it.id }))

    override fun removeReference(id: Long) {
        require(science.imports(null, null).any { it.id == id }) { "no reference entry $id" }
        // Only a user-entered or imported reference row; ring data and derived rows are never deleted here.
        science.removeImport(id)
        afterReferenceChange()
    }

    override fun freeWeekdays(): Set<Int> = freeDays()

    override fun setProfile(profile: UserProfile) {
        require(profile.heightCm in 50..260) { "height out of range" }
        require(profile.weightKg in 20.0..400.0) { "weight out of range" }
        require(profile.birthYear in 1900..2100) { "birth year out of range" }
        // Local only: stored in app_meta, never written to the ring.
        science.setMeta(META_PROFILE, encodeProfile(profile))
        val computed = nowUtc()
        for (dev in store.devices()) rewriteDayRows(dev.id, computed)
    }

    override fun profile(): UserProfile? = decodeProfile(science.meta(META_PROFILE))

    override fun setFreeWeekdays(isoWeekdays: Set<Int>) {
        require(isoWeekdays.all { it in 1..7 }) { "ISO weekdays are 1..7" }
        science.setMeta(META_FREE_DAYS, isoWeekdays.sorted().joinToString(","))
        // The social jetlag gate counts free and work nights: re-evaluate the gates of every ring that has derived
        // rows now, not at its next sync.
        val zone = zone()
        val today = todayDay(zone)
        val computed = nowUtc()
        for (dev in store.devices()) {
            if (science.gates(dev.id).isEmpty() && science.nightly(dev.id, Metrics.SLEEP_TIB, ALL_LO, ALL_HI).isEmpty()) continue
            refreshGates(dev.id, today, zone, hasTemperatureSensor(dev), computed)
        }
    }

    override fun resetBaseline(deviceId: Long, fromDay: LocalDate, reason: String) {
        require(reason.isNotBlank()) { "a reason is required" }
        science.addEpoch(deviceId, fromDay.toString(), reason)
        val zone = zone()
        val today = todayDay(zone)
        val computed = nowUtc()
        rebaseline(deviceId, minOf(fromDay.toEpochDay(), today), today, Metrics.BASELINED, computed)
        refreshValidations(deviceId, computed)
        refreshGates(deviceId, today, zone, deviceHasTemperature(deviceId), computed)
    }

    override fun setExperimental(feature: String, on: Boolean) {
        require(feature in EXPERIMENTAL_FEATURES) { "unknown experimental feature: $feature" }
        science.setMeta(META_EXPERIMENTAL_PREFIX + feature, if (on) "1" else "0")
    }

    override fun experimental(feature: String): Boolean = science.meta(META_EXPERIMENTAL_PREFIX + feature) == "1"
}
