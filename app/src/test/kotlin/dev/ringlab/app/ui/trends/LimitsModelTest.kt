package dev.ringlab.app.ui.trends

import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.GateFormat
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.SourceTree
import dev.ringlab.app.ui.trends.TrendsFake.Companion.TODAY
import dev.ringlab.app.ui.trends.TrendsFake.Companion.gates
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Health → Limits: gates, locked features, data honesty, the four fixed texts. All text through the claims lint. */
class LimitsModelTest {
    private fun build(f: TrendsFake): LimitsView = LimitsModel.build(f, 1L, TODAY).also { saidAll(it.allText()) }

    @Test
    fun everyGateIsSaidInScienceTextsWordsWithItsLabelAsTheTitle() {
        val f = TrendsFake(temperature = true, gateList = gates(have = 20, temp = true))
        val v = build(f)
        assertEquals(f.gateList.size, v.gates.size)
        for ((g, row) in f.gateList.zip(v.gates)) {
            assertEquals(ScienceText.gateLabel(g.gate), row.title)
            // v0.8 (LK): the short face; the engine's need, have and unlock texts word for word behind "Why?".
            said(row.text)
            if (g.passed) {
                assertEquals(GateFormat.unlocked(g.have).face, row.text)
            } else {
                assertEquals(GateFormat.lockedShort(g), row.text)
                val detail = said(row.detail!!)
                assertTrue(g.need.trimEnd('.') in detail && g.unlocks.trimEnd('.') in detail && g.have.trimEnd('.') in detail, detail)
            }
            assertEquals(!g.passed, row.locked)
        }
        val trends = v.gates.first { it.title == "Trends" }
        assertFalse(trends.locked)
        assertEquals("unlocked · 20 nights (needs 14)", trends.text)
        val calendar = v.gates.first { it.title == "Unusual-night calendar" }
        assertTrue(calendar.locked)
        assertEquals(said("Locked: needs 30 usable nights. So far: 20 of 30."), calendar.text)
    }

    @Test
    fun temperatureGatesAreHiddenOnARingWithoutTheSensor() {
        val v = build(TrendsFake(temperature = false, gateList = gates(have = 20)))
        assertTrue(v.gates.none { it.title.contains("Temperature") })
        assertTrue(build(TrendsFake(temperature = true, gateList = gates(have = 20, temp = true))).gates.any { it.title == "Temperature deviation" })
    }

    @Test
    fun hrvBreathingAndActivationStayLockedWithTheEnginesReasonAndTheCaptureVerdict() {
        val v = build(TrendsFake(gateList = gates(have = 20, rawPassed = true)))
        // v0.8 (S077, S078): one row for the three features; the engine's full lock text word for word behind "Why?".
        assertEquals(listOf(LimitsModel.FEATURES_ROW), v.features.map { it.title })
        assertTrue(v.features.all { it.locked })
        said(v.features[0].text)
        assertTrue(v.features[0].text.startsWith("Locked: "), v.features[0].text)
        assertEquals(
            said("Locked: needs a 25 Hz raw capture; this app's raw stream delivers about 1 sample per second. So far: about 1.0 samples per second: too slow for beat timing (25 per second needed)."),
            v.features[0].detail,
        )
    }

    @Test
    fun dataHonestyIsTheHealthModelsDescription() {
        val f = TrendsFake(temperature = true, gateList = gates(have = 20, temp = true))
        val v = build(f)
        assertEquals(HealthModel.honesty(f.shares, true), v.honesty)
        assertEquals("Heart rate (5-minute readings): 12%", v.honesty[1])
        // Without the sensor the temperature share is left out; without a share nothing is claimed.
        assertTrue(build(TrendsFake()).honesty.none { it.contains("temperature") })
        assertTrue(build(TrendsFake(shares = null)).honesty.isEmpty())
    }

    @Test
    fun aFailingStoreStillListsTheLockedFeatures() {
        val v = build(TrendsFake(failing = true))
        assertTrue(v.gates.isEmpty())
        assertEquals(1, v.features.size)
        assertTrue(v.features[0].detail!!.endsWith("So far: no raw session checked."))
        assertTrue(v.honesty.isEmpty())
    }

    @Test
    fun theFourCannotTextsAreTheFixedOnesAndComeFromTheStringResources() {
        assertEquals(HealthModel.CANNOT, LimitsModel.CANNOT.map { it.text })
        assertEquals(listOf("cannot_bp_glucose", "cannot_spo2", "cannot_stages", "cannot_stress"), LimitsModel.CANNOT.map { it.key })
        val xml = SourceTree.file("app/src/main/res/values/strings_science.xml").readText()
        val screen = SourceTree.file("app/src/main/kotlin/dev/ringlab/app/screens/health/LimitsScreen.kt").readText()
        for (item in LimitsModel.CANNOT) {
            said(item.text)
            item.title?.let { said(it) }
            assertTrue("<string name=\"${item.key}\"" in xml, item.key)
            assertTrue("R.string.${item.key}" in screen, item.key)
        }
        assertTrue("stringResource(cannotRes(item.key))" in screen)
        saidAll(listOf(LimitsModel.TITLE, LimitsModel.GATES_TITLE, LimitsModel.FEATURES_TITLE, LimitsModel.HONESTY_TITLE, LimitsModel.HONESTY_EMPTY,
            LimitsModel.CANNOT_TITLE, LimitsModel.GATES_EMPTY))
    }

    @Test
    fun onFirmware10TheCannotItemsSayWhatTheRingSendsInstead() {
        // v0.11: same keys plus _v1, same titles and short texts; the long texts no longer say "made up"
        val old = LimitsModel.cannot(false)
        val v1 = LimitsModel.cannot(true)
        assertEquals(LimitsModel.CANNOT, old)
        assertEquals(old.size, v1.size)
        assertEquals(old[0], v1[0]) // blood pressure and glucose: unchanged
        for ((a, b) in old.drop(1).zip(v1.drop(1))) {
            assertEquals(a.key + "_v1", b.key)
            assertEquals(a.title, b.title)
            assertEquals(a.short, b.short)
            said(b.text)
            assertTrue("not measurable" in b.text.lowercase(), b.text)
            assertTrue("firmware 1.0" in b.text.lowercase(), b.text)
        }
        assertEquals(ScienceText.CANNOT_STAGES_V1, v1.first { it.key == "cannot_stages_v1" }.text)
        assertEquals(v1, LimitsView(emptyList(), emptyList(), emptyList(), firmware10 = true).cannot)
        assertEquals(old, LimitsView(emptyList(), emptyList(), emptyList()).cannot)
    }
}
