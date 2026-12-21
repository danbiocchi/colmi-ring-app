package dev.ringlab.core

import dev.ringlab.core.science.Grade
import dev.ringlab.core.science.HrPoint
import dev.ringlab.core.science.Provenance
import dev.ringlab.core.science.ScienceTags
import dev.ringlab.core.science.ScreenContext
import dev.ringlab.core.science.ValueTag
import dev.ringlab.core.science.VendorScreen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Firmware 1.0 rules (app v0.11). Synthetic strings,
 * frames and series only. Every old-firmware case must give exactly what it gave before.
 */
class FirmwareRulesTest {
    private val stock = "RT09CR2_3.00.03_260929"
    private val v1 = "RT09CR2_3.00.03_RL1.00"

    // ------------------------------------------------------------------ marker

    @Test
    fun theMarkerIsRl1InTheDisAnd93Strings() {
        assertTrue(FirmwareRules.isV1(v1))
        assertTrue(FirmwareRules.isV1("3.00.03_RL1.00"))
        assertTrue(FirmwareRules.isV1("RT09CR2_3.00.03_RL1.01"))
        assertTrue(FirmwareRules.isV1("RT09CR2_3.00.03_RL1.10")) // firmware 1.1: same rules as 1.0
        assertTrue(FirmwareRules.isV1("3.00.03_RL1.10"))
        for (other in listOf(stock, "3.00.03_260929", "RT11CR_1.00.08_250514", "RT09CR2_V3.0", "RL10", "XRL1.00", "", null)) {
            assertFalse(FirmwareRules.isV1(other), "$other")
        }
    }

    // ------------------------------------------------------------------ timeline (boundary by sample time)

    @Test
    fun aRingThatNeverShowedTheMarkerIsAllOld() {
        val tl = FirmwareTimeline.build(listOf(FwObservation(100, stock), FwObservation(900, "3.00.03_260929")), listOf(100, 500, 900))
        assertFalse(tl.anyNew)
        assertNull(tl.firstNotOld)
        for (t in listOf(Long.MIN_VALUE, 0L, 1_000L, Long.MAX_VALUE)) assertEquals(FwEra.OLD, tl.eraAt(t))
        assertEquals(FirmwareTimeline.ALL_OLD.signature, tl.signature)
    }

    @Test
    fun anInstallGivesOldThenUnknownThenV1() {
        // dis_fw stock first stored at 100; syncs at 100, 500, 900; the run at 500 noted the stock DIS string it read
        // (a run observation); the sync at 900 stored the 1.0 string at 905
        val tl = FirmwareTimeline.build(
            listOf(FwObservation(100, stock), FwObservation(500, stock), FwObservation(905, v1)),
            listOf(100, 500, 900),
        )
        assertTrue(tl.anyNew)
        assertEquals(FwEra.OLD, tl.eraAt(499))   // before the last sync that still saw the old firmware
        assertEquals(FwEra.UNKNOWN, tl.eraAt(500)) // the install happened somewhere in [500, 900)
        assertEquals(FwEra.UNKNOWN, tl.eraAt(899))
        assertEquals(FwEra.V1, tl.eraAt(900))      // from the start of the sync that saw 1.0
        assertEquals(FwEra.V1, tl.eraAt(10_000))
        assertEquals(500L, tl.firstNotOld)
        assertEquals(listOf(500L to FwEra.UNKNOWN, 900L to FwEra.V1), tl.changes)
    }

    @Test
    fun aRunThatNotedNoFirmwareIsNoProofOfOldFirmware() {
        // An install: stock noted at 100, 1.0 installed at 1_000. Push fetches and
        // QUICK syncs (older app versions store no firmware string), and a run whose DIS read failed, start at
        // 2_000..9_000; the first run that stored the 1.0 string starts at 10_000.
        val runs = listOf(100L) + (2_000L..9_000L step 1_000L) + listOf(10_000L)
        val tl = FirmwareTimeline.build(listOf(FwObservation(100, stock), FwObservation(10_005, v1)), runs)
        // every moment after the last proof of stock is UNKNOWN, never OLD
        assertEquals(FwEra.OLD, tl.eraAt(99))
        assertEquals(FwEra.UNKNOWN, tl.eraAt(100))
        assertEquals(FwEra.UNKNOWN, tl.eraAt(1_000 + 1_800)) // install + 30 min
        assertEquals(FwEra.UNKNOWN, tl.eraAt(9_999))
        assertEquals(FwEra.V1, tl.eraAt(10_000))
        assertEquals(listOf(100L to FwEra.UNKNOWN, 10_000L to FwEra.V1), tl.changes)
        // a run that did note the stock string it read moves L to its start, and no further
        val noted = FirmwareTimeline.build(
            listOf(FwObservation(100, stock), FwObservation(500, stock), FwObservation(10_005, v1)), runs,
        )
        assertEquals(FwEra.OLD, noted.eraAt(499))
        assertEquals(FwEra.UNKNOWN, noted.eraAt(500))
        assertEquals(FwEra.UNKNOWN, noted.eraAt(2_000))
    }

    @Test
    fun aDatabaseThatFirstSawTheRingOn10TreatsOlderHistoryAsUnknown() {
        val tl = FirmwareTimeline.build(listOf(FwObservation(905, v1)), listOf(900))
        assertEquals(FwEra.UNKNOWN, tl.eraAt(0))
        assertEquals(FwEra.V1, tl.eraAt(900))
    }

    @Test
    fun aReturnToOldFirmwareEndsTheV1Span() {
        // the run at 1_500 noted the 1.0 string it read; the run at 2_000 stored the stock string
        val tl = FirmwareTimeline.build(
            listOf(FwObservation(100, stock), FwObservation(905, v1), FwObservation(1_500, v1), FwObservation(2_005, stock)),
            listOf(100, 500, 900, 1_500, 2_000),
        )
        assertEquals(FwEra.V1, tl.eraAt(1_499))
        assertEquals(FwEra.UNKNOWN, tl.eraAt(1_500))
        assertEquals(FwEra.OLD, tl.eraAt(2_000))
        // without that note, 1.0 is proven only up to its own row: the rest is UNKNOWN
        val unnoted = FirmwareTimeline.build(
            listOf(FwObservation(100, stock), FwObservation(905, v1), FwObservation(2_005, stock)),
            listOf(100, 500, 900, 1_500, 2_000),
        )
        assertEquals(FwEra.UNKNOWN, unnoted.eraAt(905))
        assertEquals(FwEra.UNKNOWN, unnoted.eraAt(1_999))
        assertEquals(FwEra.OLD, unnoted.eraAt(2_000))
        // a repeated string of the same family changes nothing
        val again = FirmwareTimeline.build(
            listOf(FwObservation(100, stock), FwObservation(905, v1), FwObservation(1_200, "3.00.03_RL1.00")),
            listOf(100, 500, 900, 1_200),
        )
        assertEquals(listOf(100L to FwEra.UNKNOWN, 900L to FwEra.V1), again.changes)
        assertTrue(again.signature != tl.signature)
    }

    // ------------------------------------------------------------------ temperature

    @Test
    fun skinEstimateFollowsTheEraOfTheSlot() {
        // old firmware: the inverse of the vendor remap, exactly as before (35.0 -> 19.65, 36.5 -> 32.35, 37.2 -> 36.2)
        for (r in listOf(35.0, 36.5, 37.2, 34.5, 36.0)) assertEquals(Temperature.skinEstimate(r), FirmwareRules.skinEstimate(r, FwEra.OLD))
        assertEquals(19.65, assertNotNull(FirmwareRules.skinEstimate(35.0, FwEra.OLD)), 1e-9)
        // 1.0: the raw skin value itself, never the inverse remap
        assertEquals(35.0, FirmwareRules.skinEstimate(35.0, FwEra.V1))
        assertEquals(36.5, FirmwareRules.skinEstimate(36.5, FwEra.V1))
        assertEquals(37.2, FirmwareRules.skinEstimate(37.2, FwEra.V1))
        assertEquals(31.4, FirmwareRules.skinEstimate(31.4, FwEra.V1))
        assertNull(FirmwareRules.skinEstimate(20.0, FwEra.V1)) // outside what 1.0 stores (20.1-44.9)
        // the changeover: neither rule is known
        assertNull(FirmwareRules.skinEstimate(35.0, FwEra.UNKNOWN))
    }

    @Test
    fun theTemperatureDecoderUsesTheEraOfEachSlot() {
        val today = d(2026, 12, 19)
        // yesterday 01:00 = 35.0 (old firmware), today 01:00 = 35.0 (firmware 1.0)
        fun block(daysAgo: Int) = bytes(daysAgo, 0x1E) + ByteArray(48) { if (it == 2) 150.toByte() else 0 }
        val frames = listOf(big(0x25, block(1)), big(0x25, block(0)))
        val before = decodeTemperatureFrames(frames, today, mutableListOf())
        val eraAt: (kotlinx.datetime.LocalDateTime) -> FwEra = { if (it >= dt(2026, 12, 19)) FwEra.V1 else FwEra.OLD }
        val after = decodeTemperatureFrames(frames, today, mutableListOf(), eraAt = eraAt)
        fun est(s: List<Sample>) = byStart(s, "skin_temp_est_c")
        assertEquals(byStart(before, "skin_temp_c"), byStart(after, "skin_temp_c"), "skin_temp_c is the same in every era")
        assertEquals(19.65, est(before).getValue(dt(2026, 12, 19, 1)), 1e-9)
        assertEquals(19.65, est(after).getValue(dt(2026, 12, 18, 1)), 1e-9, "an old slot keeps the inverse remap")
        assertEquals(35.0, est(after).getValue(dt(2026, 12, 19, 1)), "a 1.0 slot: the raw skin value")
        val unknown = decodeTemperatureFrames(frames, today, mutableListOf(), eraAt = { FwEra.UNKNOWN })
        assertTrue(est(unknown).isEmpty())
    }

    // ------------------------------------------------------------------ sleep

    @Test
    fun stage2IsAsleepOnlyForNightsThatStartOn10() {
        val today = d(2026, 12, 19)
        fun night(daysAgo: Int) = bytes(daysAgo, 8) + le16(23 * 60) + le16(6 * 60) + bytes(2, 200, 5, 20) // 23:00-06:00
        val frame = big(0x27, bytes(2) + night(1) + night(0))
        val old = decodeSleep(frame, today)
        assertEquals(listOf("light", "awake"), old[1].stages.map { it.stage })
        val v1At: (kotlinx.datetime.LocalDateTime) -> Boolean = { it >= dt(2026, 12, 18, 12) }
        val mixed = decodeSleep(frame, today, null, v1At)
        assertEquals(listOf("light", "awake"), mixed[0].stages.map { it.stage }, "the night before the install")
        assertEquals(listOf("asleep", "awake"), mixed[1].stages.map { it.stage }, "the first 1.0 night")
        assertEquals(old.map { it.start to it.end }, mixed.map { it.start to it.end })
        // the frames decoder and the 11 record take the same rule
        assertEquals(listOf("asleep", "awake"), decodeSleepFrames(listOf(frame), today, mutableListOf(), v1At)[1].stages.map { it.stage })
        val body = Frames.sleepRecordBody(
            dayNumber = Frames.dayNumber(today), state = 2, segments = 1, totalMin = 420, deepMin = 0, lightMin = 400,
            awakeMin = 20, startMin = 1380, endMin = 360, hrBaseline = 58, stages = listOf(2 to 200, 5 to 20, 2 to 200),
        )
        val rec = assertNotNull(decodeSleepRecord(Frames.sleepRecord(0, body), today, mutableListOf(), v1At)?.session)
        assertEquals(listOf("asleep", "awake", "asleep"), rec.stages.map { it.stage })
        val recOld = assertNotNull(decodeSleepRecord(Frames.sleepRecord(0, body), today, mutableListOf())?.session)
        assertEquals(listOf("light", "awake", "light"), recOld.stages.map { it.stage })
        assertEquals("light", FirmwareRules.stageName(2, false))
        assertEquals("deep", FirmwareRules.stageName(3, true), "1.0 never sends 3, but its name stays")
    }

    // ------------------------------------------------------------------ quality and provenance

    @Test
    fun oldAndUnknownTagsAreExactlyTheOldRules() {
        val cases = listOf("hr" to 45.0, "hr" to 100.0, "hr" to 70.0, "skin_temp_c" to 34.0, "skin_temp_c" to 36.0,
            "skin_temp_c" to 36.6, "hrv" to 40.0, "stress" to 35.0, "spo2_min" to 97.0, "steps" to 120.0, "skin_temp_spot_c" to 36.3)
        for ((m, v) in cases) {
            assertEquals(ScienceTags.initial(m, v), FirmwareRules.tag(m, v, FwEra.OLD), "$m $v")
            assertEquals(DataQuality.classify(m, v), FirmwareRules.quality(m, v, FwEra.OLD), "$m $v")
            assertEquals(DataQuality.classify(m, v), FirmwareRules.quality(m, v, FwEra.UNKNOWN), "$m $v")
            if (m != "skin_temp_c") assertEquals(ScienceTags.initial(m, v), FirmwareRules.tag(m, v, FwEra.UNKNOWN), "$m $v")
        }
        // a history temperature of the changeover is not used (remapped or raw is not known)
        val t = FirmwareRules.tag("skin_temp_c", 36.6, FwEra.UNKNOWN)
        assertEquals(Provenance.RING_NOT_VALIDATED, t.provenance)
        assertFalse(t.provenance.usable)
    }

    @Test
    fun v1RowsHaveNoFillScreens() {
        // heart rate 40-49 and 95-104: real on 1.0
        for (v in listOf(40.0, 45.0, 49.0, 95.0, 100.0, 104.0, 70.0)) {
            assertEquals(ValueTag(Provenance.RING_REPORTED, Grade.B, null), FirmwareRules.tag("hr", v, FwEra.V1), "$v")
            assertEquals(Quality.MEASURED, FirmwareRules.quality("hr", v, FwEra.V1).quality)
        }
        assertEquals(Provenance.RING_NOT_VALIDATED, FirmwareRules.tag("hr", 250.0, FwEra.V1).provenance)
        // skin temperature <= 34.5 and exactly 36.0 / 36.1: real raw skin values on 1.0
        for (v in listOf(31.0, 34.5, 36.0, 36.1, 37.4)) {
            val tag = FirmwareRules.tag("skin_temp_c", v, FwEra.V1)
            assertEquals(Provenance.RING_REPORTED, tag.provenance, "$v")
            assertEquals(Grade.C, tag.grade)
            assertEquals(FirmwareRules.R_RAW_TEMP, tag.reason)
            assertTrue(tag.provenance.usable)
            assertEquals(Quality.MEASURED, FirmwareRules.quality("skin_temp_c", v, FwEra.V1).quality)
        }
        assertFalse(FirmwareRules.tag("skin_temp_c", 19.0, FwEra.V1).provenance.usable)
        // HRV / stress / SpO2: not used, with their own words (no "made up")
        for (m in listOf("hrv", "hrv_spot", "stress", "stress_spot")) {
            val tag = FirmwareRules.tag(m, 40.0, FwEra.V1)
            assertEquals(Provenance.RING_NOT_VALIDATED, tag.provenance)
            assertEquals(FirmwareRules.R_DERIVED, tag.reason)
            assertFalse(tag.provenance.usable)
            assertEquals(FirmwareRules.Q_DERIVED, FirmwareRules.quality(m, 40.0, FwEra.V1).reason)
        }
        for (m in listOf("spo2_min", "spo2_max", "spo2_spot")) {
            val tag = FirmwareRules.tag(m, 97.0, FwEra.V1)
            assertEquals(Provenance.RING_NOT_VALIDATED, tag.provenance)
            assertEquals(FirmwareRules.R_SPO2, tag.reason)
            assertFalse(tag.provenance.usable)
        }
        // metrics 1.0 does not change keep the old tag
        assertEquals(ScienceTags.initial("steps", 100.0), FirmwareRules.tag("steps", 100.0, FwEra.V1))
        // no 1.0 reason uses the "may be filled in" words
        for (r in FirmwareRules.REASONS) assertFalse("filled in" in r || "made up" in r, r)
    }

    // ------------------------------------------------------------------ the contextual heart-rate screen

    @Test
    fun theScreenIsOffForV1RowsAndUnchangedForOldOnes() {
        val day0 = 20_000L * 1440
        // in-band values and a run of identical values, every 5 minutes
        val series = listOf(45.0, 45.0, 45.0, 100.0, 100.0, 62.0).mapIndexed { i, v -> HrPoint(day0 + 600 + 5L * i, v) }
        val oldCtx = ScreenContext(emptyList(), emptyList(), emptyList(), emptyMap(), 5)
        val v1Ctx = oldCtx.copy(firmware10 = { true })
        val old = VendorScreen.screenHr(series, oldCtx)
        val new = VendorScreen.screenHr(series, v1Ctx)
        assertEquals(VendorScreen.screenHr(series, ScreenContext(emptyList(), emptyList(), emptyList(), emptyMap(), 5)), old)
        assertTrue(old.take(5).all { !it.provenance.usable }, "old firmware: the bands are screened, as before")
        assertTrue(new.all { it.provenance == Provenance.RING_REPORTED && it.grade == Grade.B }, new.toString())
        // implausible on 1.0: not validated (1.0 makes nothing up); on old firmware: likely substituted, as before
        val bad = listOf(HrPoint(day0, 250.0))
        assertEquals(Provenance.RING_NOT_VALIDATED, VendorScreen.screenHr(bad, v1Ctx).single().provenance)
        assertEquals(Provenance.LIKELY_SUBSTITUTED, VendorScreen.screenHr(bad, oldCtx).single().provenance)
        // a mixed series: only the 1.0 times lose the screen
        val boundary = day0 + 600 + 10
        val mixed = VendorScreen.screenHr(series, oldCtx.copy(firmware10 = { it >= boundary }))
        assertEquals(old.take(2), mixed.take(2))
        assertTrue(mixed.drop(2).all { it.provenance.usable })
    }

    // ------------------------------------------------------------------ live status words

    @Test
    fun status03IsNoValueOnlyOn10() {
        assertEquals("no value", FirmwareRules.liveStatusText(3, true))
        assertNull(FirmwareRules.liveStatusText(3, false))
        assertNull(FirmwareRules.liveStatusText(1, true))
        assertNull(FirmwareRules.liveStatusText(null, true))
    }
}
