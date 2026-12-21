package dev.ringlab.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Wiring fixes in RingController and the screens. The controller needs an Android
 * context, so (as WiringGuardTest does) these are source checks of the wiring; the logic itself is tested in
 * HealthInputTest, HealthModelTest and HomeScienceTest.
 *
 * v0.7: the pinned screen texts moved with their code from MainActivity.kt and ui/HealthScreen.kt to the new
 * screens. Every check is kept; none was dropped or loosened.
 */
class ControllerFixesGuardTest {
    private fun src(path: String) = SourceTree.file(path).readText().replace("\r", "")
    private val controller by lazy { src("app/src/main/kotlin/dev/ringlab/app/RingController.kt") }
    private val screens = "app/src/main/kotlin/dev/ringlab/app/screens"
    private val main by lazy { src("app/src/main/kotlin/dev/ringlab/app/MainActivity.kt") }
    private val shell by lazy { src("$screens/shell/AppShell.kt") }
    private val dataScreen by lazy { src("$screens/rings/DataScreen.kt") }
    private val walkScreen by lazy { src("$screens/calibration/CountedWalkScreen.kt") }
    private val referencesScreen by lazy { src("$screens/calibration/ReferencesScreen.kt") }
    private val resetScreen by lazy { src("$screens/calibration/ResetUsualScreen.kt") }
    private val healthScreen by lazy { src("$screens/health/HealthScreen.kt") }
    private val tagEditor by lazy { src("$screens/health/NightsTagEditor.kt") }

    /** The body of `fun name(` up to its matching closing brace. */
    private fun body(text: String, signature: String): String {
        val i = text.indexOf(signature)
        assertTrue(i >= 0, "$signature not found")
        var j = text.indexOf('{', i)
        var depth = 0
        val start = j
        while (j < text.length) {
            if (text[j] == '{') depth++
            if (text[j] == '}' && --depth == 0) return text.substring(start, j + 1)
            j++
        }
        error("unbalanced $signature")
    }

    @Test
    fun theWalkFormTakesTheLiveTotalHeldInMemoryNeverTheStoredOne() {
        val tap = body(controller, "fun readTodaySteps(")
        assertTrue("liveSteps.read(connected" in tap, tap)
        assertFalse("latestTodayTotals" in tap, "the throttled stored total is never used for a walk")
        val push = body(controller, "private fun onPush(")
        assertTrue(Regex("""is RingPush\.LiveActivity\) liveSteps\.onReading\(p\.steps, SystemClock\.elapsedRealtime\(\), LocalDate\.now\(\)\)""").containsMatchIn(push))
        val walk = body(controller, "fun addCountedWalk(")
        assertTrue("WalkCheck.refuse(startDay, stopDay" in walk, walk)
        assertTrue("WalkCheck.refuse(startDay, stopDay, LocalDate.now(), beforeAge, afterAge)" in walkScreen)
        // The ring totals of a walk come from the two presses only: the screen has no field to type them.
        assertTrue("c.readTodaySteps" in walkScreen)
        assertFalse("latestTodayTotals" in walkScreen)
    }

    @Test
    fun theDataTabReadsOffTheMainThreadOneAtATimeAndOnlyWhenVisible() {
        val refresh = body(controller, "fun refreshData()")
        assertTrue("dataJob?.isActive == true" in refresh && "dataStale = true" in refresh, refresh)
        assertTrue("withContext(Dispatchers.IO) { readDataTab(" in refresh, refresh)
        assertFalse("store." in refresh, "no store read on the caller's thread")
        val science = body(controller, "private fun recomputeScience(")
        assertTrue("if (dataTabVisible) refreshData()" in science, science)
        assertTrue("c.dataTabVisible = true" in dataScreen && "c.dataTabVisible = false" in dataScreen)
        // One read on opening the screen, not two: the screen reads itself once, the shell and the Activity never do.
        assertEquals(1, Regex("""LaunchedEffect\(Unit\) \{ c\.refreshData\(\) \}""").findAll(dataScreen).count())
        assertEquals(1, Regex("""LaunchedEffect\(""").findAll(dataScreen).count(), "no second effect that could read on opening")
        assertFalse("refreshData" in shell, "the shell does not read the Data screen")
        assertFalse("refreshData" in main, "the Activity does not read the Data screen")
    }

    @Test
    fun anEmptyOrFailingDatabaseIsSaidAboveTheFoldAndCoverageIsOutsideTheVendorSection() {
        val refresh = body(controller, "fun refreshData()")
        assertTrue("dataScienceText = \"The database holds no rings yet." in refresh, refresh)
        assertTrue("dataScienceText = text" in refresh, refresh)
        assertTrue("coverageText = read.coverage" in refresh)
        val data = body(dataScreen, "fun DataScreen(")
        val coverage = data.indexOf("MonoBlock(c.coverageText)")
        val vendor = data.indexOf("if (vendorOpen)")
        assertTrue(coverage in 0 until vendor, "coverage lines are shown before (outside) the vendor section")
        val read = body(controller, "private fun readDataTab(")
        assertFalse(Regex("""summary\s*=.*formatCoverage""").containsMatchIn(read))
    }

    @Test
    fun pushFetchesAndTheHealthRefreshRunAScienceAndOwnerActionsRefreshHome() {
        val fetch = body(controller, "private fun requestFetch(")
        assertTrue("recomputeScience()" in fetch, fetch)
        assertTrue("c.recomputeAndRefreshHealth()" in healthScreen)
        val owner = body(controller, "private fun ownerAction(")
        assertTrue("refreshHome()" in owner && "if (dataTabVisible) refreshData()" in owner, owner)
        val free = body(controller, "fun setFreeWeekdays(")
        assertTrue("science.setFreeWeekdays(isoWeekdays)" in free, free)
        assertFalse("science.recompute(" in free, "the engine re-evaluates the gates itself; no full pass is needed")
    }

    @Test
    fun theScreenUsesTheCheckedInputsAndTonightsWakeDate() {
        assertTrue("c.resetBaseline(java.time.LocalDateTime.now()" in resetScreen)
        for (f in SourceTree.kotlinFiles(screens)) {
            assertFalse("c.resetBaseline(LocalDate.now()" in f.readText(), "${f.name} resets with a bare date")
        }
        val reset = body(controller, "fun resetBaseline(")
        assertTrue("HealthModel.resetStartDay(now, last.hasData && last.window != null)" in reset, reset)
        assertTrue("TagInput.check(tag, value)" in tagEditor)
        assertTrue("h.tagsByDay[day]" in tagEditor && "c.loadTags(day)" in tagEditor)
        assertTrue("ReferenceInput.check(metric, refValue)" in referencesScreen)
        // RlTextField takes its label as a string (v0.6: `label = { Text(ReferenceInput.CSV_LABEL) }`).
        assertTrue("label = ReferenceInput.CSV_LABEL" in referencesScreen)
        assertFalse("refValue.trim().toDoubleOrNull()" in referencesScreen, "the reference value is never parsed as a bare decimal")
    }
}
