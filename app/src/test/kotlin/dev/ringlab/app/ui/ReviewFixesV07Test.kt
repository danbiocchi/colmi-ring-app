package dev.ringlab.app.ui

import dev.ringlab.app.design.TrendPoint
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.calibration.ProfileModel
import dev.ringlab.app.ui.calibration.SessionWalk
import dev.ringlab.app.ui.calibration.WalkDraft
import dev.ringlab.app.ui.calibration.WalkModel
import dev.ringlab.app.ui.home.HomeTexts
import dev.ringlab.app.ui.home.OnboardingModel
import dev.ringlab.app.ui.nights.TagsModel
import dev.ringlab.app.ui.rings.RingsModel
import dev.ringlab.app.ui.trends.MetricTrendModel
import dev.ringlab.app.ui.trends.TrendsModel
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The view-model and formatting logic added by the v0.7 fixes. Pure; no Android class. */
class ReviewFixesV07Test {
    private val base = "app/src/main/kotlin/dev/ringlab/app"

    // ---------------------------------------------------------------- model reads

    @Test
    fun manyChangesDuringOneReadCostOneMoreReadAndNoQueue() {
        val waiting = ArrayDeque<(String?, Boolean) -> Unit>()
        val published = mutableListOf<ModelRead<String>>()
        val r = ModelReader<String>(read = { then -> waiting.add(then) }, publish = { published += it })
        r.request()
        repeat(10) { r.request() } // ten changes of the stored data while the first read runs
        assertEquals(1, r.reads)
        assertEquals(1, waiting.size)
        waiting.removeFirst()("stale", false)
        // the stale result is dropped and read once more: two reads for eleven requests
        assertTrue(published.isEmpty())
        assertEquals(2, r.reads)
        waiting.removeFirst()("fresh", false)
        assertEquals(listOf(ModelRead("fresh", pending = false, failed = false)), published)
        assertTrue(waiting.isEmpty(), "no read is queued behind the last one")
    }

    @Test
    fun aFailedReadIsSaidAsFailedAndKeepsTheLastValue() {
        val waiting = ArrayDeque<(String?, Boolean) -> Unit>()
        val published = mutableListOf<ModelRead<String>>()
        val r = ModelReader<String>(read = { then -> waiting.add(then) }, publish = { published += it })
        r.request()
        waiting.removeFirst()(null, true)
        assertEquals(ModelRead<String>(null, pending = false, failed = true), published.last())
        r.request()
        waiting.removeFirst()("value", false)
        r.request()
        waiting.removeFirst()(null, true)
        assertEquals(ModelRead("value", pending = false, failed = true), published.last())
        // no ring stored: a finished read without a value, not a failure
        r.request()
        waiting.removeFirst()(null, false)
        assertEquals(ModelRead<String>(null, pending = false, failed = false), published.last())
        // the screen is gone: a late result is dropped and nothing is read again
        r.request()
        r.close()
        val before = published.size
        waiting.removeFirst()("late", false)
        r.request()
        assertEquals(before, published.size)
        assertTrue(waiting.isEmpty())
        said(ModelRead.FAILED)
        said(ModelRead.FAILED_HINT)
        said(HomeTexts.READ_FAILED)
        said(HomeTexts.READ_FAILED_HINT)
    }

    @Test
    fun screenModelsFollowTheStoredDataNotTheHomeRead() {
        val state = SourceTree.file("$base/screens/common/ModelState.kt").readText()
        assertTrue("DisposableEffect(c.storedEpoch, *keys)" in state)
        assertFalse(Regex("""DisposableEffect\([^)]*c\.home""").containsMatchIn(state), "a model read keyed on c.home runs every live flush")
        // c.home changes about every 10 s while live heart rate runs: no screen may pass it as a key, except the first
        // sync of the first run (a light read that has to follow the sync).
        val keyed = SourceTree.kotlinFiles("$base/screens").filter { f ->
            Regex("""rememberModel(Read)?\(c[^)]*\bc\.home\b""").containsMatchIn(f.readText())
        }.map { it.name }
        assertEquals(listOf("OnboardingFlow.kt"), keyed)
        val controller = SourceTree.file("$base/RingController.kt").readText()
        assertTrue(Regex("""health = built \?: HealthView\([^\n]*\n\s*storedEpoch\+\+""").containsMatchIn(controller))
        assertEquals(1, Regex("""storedEpoch\+\+""").findAll(controller).count())
    }

    // ---------------------------------------------------------------- counted walk

    @Test
    fun aWalkInProgressSurvivesTheSavedState() {
        val draft = WalkDraft(
            picked = "brisk", trueSteps = "201", before = 4100, after = 4312, beforeAge = 2, afterAge = 3,
            startDay = LocalDate.of(2026, 12, 11), stopDay = LocalDate.of(2026, 12, 11), note = "Stop taken: the ring's step total arrived 3 s ago.",
            session = mapOf("slow" to SessionWalk(200, 208), "normal" to SessionWalk(200, 20)), acted = true,
        )
        assertEquals(draft, WalkDraft.decode(draft.encode()))
        assertEquals(WalkDraft(), WalkDraft.decode(WalkDraft().encode()))
        assertTrue(draft.open)
        assertFalse(WalkDraft().open)
        // after the save the totals are gone, the rest stays
        val cleared = draft.cleared()
        assertNull(cleared.before)
        assertNull(cleared.after)
        assertNull(cleared.startDay)
        assertEquals(draft.session, cleared.session)
        // anything that does not parse is an empty draft, never a made-up total
        for (bad in listOf(null, "", "x", "brisk\n200\nabc\n\n\n\n\n\n\n0\n", draft.encode().replace("4100", "four"))) {
            assertEquals(WalkDraft(), WalkDraft.decode(bad), "$bad")
        }
        val screen = SourceTree.file("$base/screens/calibration/CountedWalkScreen.kt").readText()
        assertTrue("rememberSaveable(stateSaver = WalkDraftSaver) { mutableStateOf(WalkDraftHolder.current) }" in screen)
        assertTrue("WalkModel.sessionReason(row.pace, it)" in screen, "a walk the engine did not accept says why")
        // the title carries no grade word next to the badge
        assertEquals("Steps", said(WalkModel.CARD_TITLE))
    }

    // ---------------------------------------------------------------- finger temperature

    @Test
    fun fingerTemperatureIsADeviationWithItsBandOrWordsInsideTheBand() {
        assertEquals("within your usual", said(TempText.deviation(0.3, 0.4)))
        assertEquals("within your usual", TempText.deviation(-0.4, 0.4))
        assertEquals("+0.9 °C (±0.4)", said(TempText.deviation(0.9, 0.4)))
        assertEquals("−0.6 °C (±0.4)", said(TempText.deviation(-0.6, 0.4)))
        assertEquals("finger skin estimate, uncalibrated", said(TempText.ABSOLUTE_LABEL))
        // inside the band no digit is shown at all
        assertFalse(TempText.deviation(0.3, 0.4).any { it.isDigit() })
    }

    // ---------------------------------------------------------------- the mean line

    @Test
    fun theMeanLineEndsOnTheEnginesMean() {
        val runs = listOf(listOf(TrendPoint(6, 54.0), TrendPoint(7, 54.5)), listOf(TrendPoint(10, 55.0), TrendPoint(11, 55.6)))
        val pinned = MetricTrendModel.pinToEngine(runs, past = 12, engineMean = 56.0)
        assertEquals(56.0, pinned.last().last().value)
        assertEquals(11, pinned.last().last().index)
        assertEquals(runs.first(), pinned.first())
        assertEquals(55.0, pinned.last().first().value)
        // no engine mean, or no point for today: nothing is changed
        assertEquals(runs, MetricTrendModel.pinToEngine(runs, past = 12, engineMean = null))
        assertEquals(runs, MetricTrendModel.pinToEngine(runs, past = 14, engineMean = 56.0))
        assertEquals(emptyList(), MetricTrendModel.pinToEngine(emptyList(), past = 12, engineMean = 56.0))
    }

    // ---------------------------------------------------------------- small rules

    @Test
    fun homeControlsAndTexts() {
        // connected: no connect controls; a gate card stands in their place; in the hero; else below the cards
        assertNull(HomeTexts.controlsPlace(connected = true, gateUp = false, heroSync = false))
        assertNull(HomeTexts.controlsPlace(connected = false, gateUp = true, heroSync = true))
        assertEquals(HomeTexts.ControlsPlace.HERO, HomeTexts.controlsPlace(connected = false, gateUp = false, heroSync = true))
        assertEquals(HomeTexts.ControlsPlace.BELOW_CARDS, HomeTexts.controlsPlace(connected = false, gateUp = false, heroSync = false))
        assertEquals("Last sync: not read yet", said(HomeTexts.syncTitle(null, syncing = false)))
        assertEquals(HomeTexts.SYNC_RUNNING, HomeTexts.syncTitle(null, syncing = true))
        said(HomeTexts.LEGEND_LINK)
        // the dead "Sync now" of the not-connected block is gone; v0.10: the real one is the header sync button
        // (same action, same enabled condition: see SyncButtonTest)
        val home = SourceTree.file("$base/screens/home/HomeScreen.kt").readText()
        assertFalse("""PrimaryButton("Sync now"""" in home)
        assertTrue("onClick = { c.sync() }" in home && "SyncIconButton(" in home)
        assertTrue("if (c.connected) SyncQuiet(c, null)" in home, "a connected ring can be synced when the cards could not be read")
        assertTrue("nav.go(Dest.TrustLegend)" in home && "nav.go(Dest.TrustLegend)" in SourceTree.file("$base/screens/health/TrendsTab.kt").readText())
        said(TrendsModel.LEGEND_TITLE)
        said(TrendsModel.LEGEND_SUB)
        said(TrendsModel.NOT_COMPUTED_YET)
    }

    @Test
    fun theFirstRunGoesOneStepBack() {
        assertNull(OnboardingModel.backFrom(1, connected = false))
        assertEquals(1, OnboardingModel.backFrom(2, connected = false))
        assertNull(OnboardingModel.backFrom(2, connected = true), "step 1 ends by itself once a ring is connected")
        assertEquals(2, OnboardingModel.backFrom(3, connected = true))
        assertEquals(1, OnboardingModel.backFrom(3, connected = false))
        // the step that back leads to is the step that shows
        assertEquals(2, OnboardingModel.step(OnboardingModel.backFrom(3, true)!!, connected = true))
        assertEquals(1, OnboardingModel.step(OnboardingModel.backFrom(3, false)!!, connected = false))
        val flow = SourceTree.file("$base/screens/onboarding/OnboardingFlow.kt").readText()
        assertTrue("BackHandler(enabled = step > 1)" in flow)
    }

    @Test
    fun aTypedNightAndTheFreeDays() {
        val today = LocalDate.of(2026, 12, 11)
        assertEquals(LocalDate.of(2026, 9, 4), TagsModel.typedDay(" 2026-09-04 ", today))
        assertEquals(today, TagsModel.typedDay("2026-12-11", today))
        assertNull(TagsModel.typedDay("2026-12-12", today))
        assertNull(TagsModel.typedDay("4.9.2026", today))
        assertNull(TagsModel.typedDayError("", today))
        assertNull(TagsModel.typedDayError("2026-09-04", today))
        assertEquals(TagsModel.DATE_BAD, said(TagsModel.typedDayError("4 Sept", today)!!))
        assertEquals(TagsModel.DATE_FUTURE, said(TagsModel.typedDayError("2027-01-01", today)!!))
        said(TagsModel.DATE_LABEL)

        assertEquals("6,7", ProfileModel.encodeDays(setOf(7, 6)))
        assertEquals(setOf(1, 5), ProfileModel.decodeDays(ProfileModel.encodeDays(setOf(5, 1))))
        assertEquals(emptySet(), ProfileModel.decodeDays(""))
        assertEquals(setOf(3), ProfileModel.decodeDays("3,9,x,0"))
        said(ProfileModel.NOT_READ)
        // nothing can be saved before the stored values were read
        val profile = SourceTree.file("$base/screens/calibration/ProfileScreen.kt").readText()
        assertTrue("enabled = read && typed != null" in profile)
        assertTrue(Regex("""PrimaryButton\("Save free days"[^\n]*enabled = read\)""").containsMatchIn(profile))
    }

    @Test
    fun ringsWordsAndTheDataScreenRead() {
        assertEquals("rough estimate · last night not graded", said(RingsModel.NOT_GRADED))
        // one read on opening Data: the Rings tab only sets the ring to show, it starts no read of its own
        val rings = SourceTree.file("$base/screens/rings/RingsScreen.kt").readText()
        assertFalse("selectDataDevice" in rings)
        assertFalse("refreshData" in rings)
        assertTrue("c.dataDeviceId = other.id" in rings && "c.dataDeviceId = null" in rings)
        assertTrue(Dest.Data.route().isNotEmpty())
    }

    // ---------------------------------------------------------------- the shipped APK

    @Test
    fun noPreviewToolingAndNoSampleValuesShip() {
        val gradle = SourceTree.file("app/build.gradle.kts").readText()
        assertFalse("compose.ui.tooling" in gradle, "ui-tooling adds an exported PreviewActivity to the debug APK")
        for (gone in listOf("design/components/Previews.kt", "design/components/Placeholder.kt")) {
            assertFalse(SourceTree.file("$base/$gone").exists(), "$gone still ships")
        }
        val sources = SourceTree.kotlinFiles(base)
        assertTrue(sources.size > 100)
        for (f in sources) {
            val text = f.readText()
            assertFalse("@Preview" in text, "${f.name} has a preview with sample values")
            assertFalse("tooling.preview" in text, f.name)
        }
        assertFalse("PreviewActivity" in SourceTree.file("app/src/main/AndroidManifest.xml").readText())
    }

    // ---------------------------------------------------------------- guards

    @Test
    fun composablesReadTheStoreOnlyOffTheMainThreadAndModelsNeverWrite() {
        val composables = listOf("screens", "design", "nav", "gesture/ui").flatMap { SourceTree.kotlinFiles("$base/$it") } +
            SourceTree.file("$base/MainActivity.kt")
        assertTrue(composables.size >= 50)
        // The store is read by the screen models (c.readModel). The one direct read is the gesture event log, on Dispatchers.IO.
        val storeLines = composables.flatMap { f -> f.readLines().filter { Regex("""\bc\.store\b""").containsMatchIn(it) }.map { f.name to it.trim() } }
        assertEquals(listOf("GesturesTabScreen.kt"), storeLines.map { it.first })
        assertTrue(storeLines.all { "withContext(Dispatchers.IO)" in it.second }, storeLines.toString())

        // The screen models get the whole facade but are reads: none of them calls a user action or a recompute.
        val mutators = listOf(
            "setTag", "removeTag", "addCountedWalk", "addReference", "importReferenceCsv", "setProfile", "setFreeWeekdays",
            "resetBaseline", "setExperimental", "removeReference", "recompute", "recomputeIfStale",
        )
        val call = Regex("""\.(${mutators.joinToString("|")})\(""")
        val models = listOf("home", "nights", "trends", "calibration", "rings", "live").flatMap { SourceTree.kotlinFiles("$base/ui/$it") } +
            listOf("ModelReader.kt", "TempText.kt", "ScreenSources.kt", "TrustModel.kt").map { SourceTree.file("$base/ui/$it") }
        assertTrue(models.size >= 18, "only ${models.size} model files found")
        for (f in models) {
            val hit = call.find(f.readText())
            assertNull(hit, "${SourceTree.relative(f)} calls ${hit?.value}: a screen model must not write")
        }
    }
}
