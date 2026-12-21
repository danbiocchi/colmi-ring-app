package dev.ringlab.app.screens.shell

import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.HealthSection
import dev.ringlab.app.nav.Tab
import dev.ringlab.app.ui.Said
import dev.ringlab.app.ui.SourceTree
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The decisions of the v0.7 shell: back stack, kept 0.6 behaviours, gate, first run. */
class ShellModelTest {
    private val day = Dest.DayDetail(LocalDate.of(2026, 12, 4))
    private val everyDest: List<Dest> = Dest.FIXED + day + Dest.MetricTrend("rhr")

    @Test
    fun theAppOpensOnHomeWithARingAndOnRingsWithout() {
        assertEquals(listOf<Dest>(Dest.Home), BackStack.start(ringKnown = true))
        assertEquals(listOf<Dest>(Dest.Rings), BackStack.start(ringKnown = false))
    }

    @Test
    fun aTabRootReplacesTheStackAndAnythingElseIsPushed() {
        var s = BackStack.start(true)
        s = BackStack.go(s, day)
        assertEquals(listOf(Dest.Home, day), s)
        s = BackStack.go(s, Dest.MetricTrend("rhr"))
        assertEquals(3, s.size)
        // the same screen twice is one entry
        assertEquals(s, BackStack.go(s, Dest.MetricTrend("rhr")))
        // a screen already below is returned to, not stacked again
        assertEquals(listOf(Dest.Home, day), BackStack.go(s, day))
        // a root replaces everything
        assertEquals(listOf<Dest>(Dest.Rings), BackStack.go(s, Dest.Rings))
        assertEquals(listOf<Dest>(Dest.Health(HealthSection.TAGS)), BackStack.go(s, Dest.Health(HealthSection.TAGS)))
        // a chip of Health replaces the chip that shows
        assertEquals(
            listOf<Dest>(Dest.Health(HealthSection.TRENDS)),
            BackStack.go(listOf(Dest.Health(HealthSection.CALENDAR)), Dest.Health(HealthSection.TRENDS)),
        )
        assertEquals(listOf<Dest>(Dest.Live), BackStack.go(emptyList(), Dest.Live))
    }

    @Test
    fun everyDestinationCanBeOpenedFromEveryTabAndLeftAgain() {
        for (tab in Tab.entries) for (dest in everyDest) {
            val s = BackStack.go(listOf(tab.root), dest)
            assertEquals(dest, s.last(), "$dest from $tab")
            assertTrue(s.first().isRoot)
            if (!dest.isRoot) assertEquals(listOf(tab.root), BackStack.back(s), "back from $dest")
        }
    }

    @Test
    fun aTabTapShowsThatTabsRootAndKeepsTheHealthChip() {
        val deep = listOf(Dest.Rings, Dest.RingDetail)
        assertEquals(listOf<Dest>(Dest.Rings), BackStack.selectTab(deep, Tab.RINGS))
        assertEquals(listOf<Dest>(Dest.Live), BackStack.selectTab(deep, Tab.LIVE))
        val trends = listOf<Dest>(Dest.Health(HealthSection.TRENDS))
        assertEquals(trends, BackStack.selectTab(trends, Tab.HEALTH))
        // a Health screen opened from Home: the Health tab is lit, a tap on it shows the Health root
        assertEquals(Tab.HEALTH, listOf(Dest.Home, day).last().tab)
        assertEquals(listOf<Dest>(Dest.Health()), BackStack.selectTab(listOf(Dest.Home, day), Tab.HEALTH))
        for (tab in Tab.entries) assertEquals(listOf(tab.root), BackStack.selectTab(deep + Dest.Developer, tab))
    }

    @Test
    fun backPopsThenGoesHomeThenLeavesTheApp() {
        assertEquals(listOf<Dest>(Dest.Rings), BackStack.back(listOf(Dest.Rings, Dest.Data)))
        assertEquals(listOf<Dest>(Dest.Home), BackStack.back(listOf(Dest.Rings)))
        assertEquals(listOf<Dest>(Dest.Home), BackStack.back(listOf(Dest.Health(HealthSection.TAGS))))
        assertNull(BackStack.back(listOf(Dest.Home)))
        assertFalse(BackStack.handlesBack(listOf(Dest.Home)))
        assertTrue(BackStack.handlesBack(listOf(Dest.Home, day)))
        assertTrue(BackStack.handlesBack(listOf(Dest.Live)))
    }

    @Test
    fun theStackSurvivesSavingAndABadSavedValueFallsBack() {
        val fallback = BackStack.start(true)
        for (dest in everyDest) {
            val s = BackStack.go(listOf(Dest.Rings), dest)
            assertEquals(s, BackStack.decode(BackStack.encode(s), fallback), "$dest")
        }
        assertEquals(fallback, BackStack.decode(null, fallback))
        assertEquals(fallback, BackStack.decode("", fallback))
        assertEquals(fallback, BackStack.decode("nonsense\nday/not-a-date", fallback))
        // an unknown line is dropped, the rest kept
        assertEquals(listOf(Dest.Rings, Dest.Data), BackStack.decode("rings\nold-screen\ndata", fallback))
        // a stack without its root gets the root of its tab
        assertEquals(listOf(Dest.Live, Dest.RawSignal), BackStack.decode("raw", fallback))
        assertEquals(listOf(Dest.Health(), day), BackStack.decode(day.route(), fallback))
        // never two roots, never the same screen twice
        assertEquals(listOf(Dest.Rings, Dest.Data), BackStack.decode("home\nrings\ndata\ndata", fallback))
    }

    @Test
    fun everyScreenAndEveryHealthChipHasItsOwnSavedState() {
        // Each chip keeps its own scroll position and picked day.
        assertEquals(HealthSection.entries.size, HealthSection.entries.map { BackStack.stateKey(Dest.Health(it)) }.toSet().size)
        assertEquals(everyDest.size, everyDest.map { BackStack.stateKey(it) }.toSet().size)
    }

    @Test
    fun theHealthTabComesBackOnTheChipThatWasLastShown() {
        val trends = Dest.Health(HealthSection.TRENDS)
        // the chip is remembered while other screens show
        var last = HealthSection.CALENDAR
        for (d in listOf(trends, Dest.Home, Dest.MetricTrend("rhr"), Dest.Live)) last = BackStack.healthSection(d, last)
        assertEquals(HealthSection.TRENDS, last)
        assertEquals(listOf<Dest>(trends), BackStack.selectTab(listOf(Dest.Live), Tab.HEALTH, last))
        assertEquals(listOf<Dest>(trends), BackStack.selectTab(listOf(Dest.Home, Dest.DayDetail(java.time.LocalDate.of(2026, 12, 4))), Tab.HEALTH, last))
        // a tap on the Health tab while a chip shows changes nothing; other tabs are not touched by the chip
        val tags = listOf<Dest>(Dest.Health(HealthSection.TAGS))
        assertEquals(tags, BackStack.selectTab(tags, Tab.HEALTH, last))
        assertEquals(listOf<Dest>(Dest.Rings), BackStack.selectTab(tags, Tab.RINGS, last))
    }

    @Test
    fun theBottomBarStandsOnTheTabRootsOnly() {
        for (d in everyDest) assertEquals(d.isRoot, ShellRules.showsBottomBar(d), "$d")
        assertTrue(ShellRules.showsBottomBar(Dest.Home) && ShellRules.showsBottomBar(Dest.Health(HealthSection.TAGS)))
        assertFalse(ShellRules.showsBottomBar(Dest.CountedWalk))
        assertFalse(ShellRules.showsBottomBar(Dest.RawSignal))
        // every pushed screen can still be left: back always stays inside the app from it
        for (d in everyDest.filterNot { it.isRoot }) assertTrue(BackStack.handlesBack(listOf(d.tab.root, d)), "$d")
        val shell = SourceTree.file("app/src/main/kotlin/dev/ringlab/app/screens/shell/AppShell.kt").readText()
        assertTrue("if (bar) RlBottomBar(" in shell)
    }

    @Test
    fun anOwnerActionsResultLineGoesWhenTheScreenChanges() {
        assertTrue(ShellRules.clearsHealthNote(Dest.Health(HealthSection.TAGS), Dest.Health(HealthSection.CALENDAR)))
        assertTrue(ShellRules.clearsHealthNote(Dest.CountedWalk, Dest.Rings))
        assertFalse(ShellRules.clearsHealthNote(Dest.CountedWalk, Dest.CountedWalk))
        val shell = SourceTree.file("app/src/main/kotlin/dev/ringlab/app/screens/shell/AppShell.kt").readText()
        assertTrue("if (ShellRules.clearsHealthNote(top, next.last())) c.healthNote = \"\"" in shell)
    }

    @Test
    fun aStatusLineIsClearedWhenItsScreenIsLeft() {
        assertEquals(setOf(ShellEffect.CLEAR_HOME_NOTE), ShellRules.effects(Dest.Home, Dest.Rings))
        assertEquals(setOf(ShellEffect.CLEAR_HOME_NOTE), ShellRules.effects(Dest.Home, day))
        assertEquals(setOf(ShellEffect.CLEAR_DATA_STATUS), ShellRules.effects(Dest.Data, Dest.Rings))
        assertEquals(setOf(ShellEffect.CLEAR_DATA_STATUS, ShellEffect.REFRESH_HOME), ShellRules.effects(Dest.Data, Dest.Home))
        // the ring status stays while moving between the screens that show it, and goes when they are left
        for (a in ShellRules.RING_SCREENS) for (b in ShellRules.RING_SCREENS) {
            assertFalse(ShellEffect.CLEAR_RING_STATUS in ShellRules.effects(a, b), "$a -> $b")
        }
        for (a in ShellRules.RING_SCREENS) for (b in everyDest.filterNot { it in ShellRules.RING_SCREENS }) {
            assertTrue(ShellEffect.CLEAR_RING_STATUS in ShellRules.effects(a, b), "$a -> $b")
        }
        // a ring connected on the pick-a-ring screen jumps to Home: status cleared, Home read again (as in 0.6)
        assertEquals(setOf(ShellEffect.CLEAR_RING_STATUS, ShellEffect.REFRESH_HOME), ShellRules.effects(Dest.PickRing, Dest.Home))
        for (d in everyDest) assertEquals(emptySet(), ShellRules.effects(d, d), "$d to itself")
    }

    @Test
    fun leavingTheRawSignalScreenAlwaysStopsItsStream() {
        for (to in everyDest.filterNot { it == Dest.RawSignal }) {
            assertTrue(ShellEffect.LEAVE_RAW_SIGNAL in ShellRules.effects(Dest.RawSignal, to), "raw -> $to")
        }
        // by every way out: back, a tab tap, the jump to Home
        val s = listOf(Dest.Live, Dest.RawSignal)
        assertTrue(ShellEffect.LEAVE_RAW_SIGNAL in ShellRules.effects(s.last(), BackStack.back(s)!!.last()))
        for (tab in Tab.entries) {
            assertTrue(ShellEffect.LEAVE_RAW_SIGNAL in ShellRules.effects(s.last(), BackStack.selectTab(s, tab).last()), "$tab")
        }
        assertTrue(ShellEffect.LEAVE_RAW_SIGNAL in ShellRules.effects(s.last(), BackStack.go(s, Dest.Home).last()))
        // and from nowhere else
        for (from in everyDest.filterNot { it == Dest.RawSignal }) for (to in everyDest) {
            assertFalse(ShellEffect.LEAVE_RAW_SIGNAL in ShellRules.effects(from, to), "$from -> $to")
        }
    }

    @Test
    fun enteringHomeReadsItAgain() {
        for (from in everyDest.filterNot { it == Dest.Home }) {
            assertTrue(ShellEffect.REFRESH_HOME in ShellRules.effects(from, Dest.Home), "$from")
        }
        assertTrue(ShellEffect.REFRESH_HOME in ShellRules.effects(null, Dest.Home))
        assertFalse(ShellEffect.REFRESH_HOME in ShellRules.effects(Dest.Home, Dest.Live))
    }

    @Test
    fun theGateIsThePermissionFirstThenBluetoothOnlyWithoutALink() {
        assertEquals(ConnectionGate.Kind.PERMISSION, ShellRules.gateKind(granted = false, bluetoothOn = true, connected = false, connecting = false))
        assertEquals(ConnectionGate.Kind.PERMISSION, ShellRules.gateKind(granted = false, bluetoothOn = false, connected = true, connecting = false))
        assertEquals(ConnectionGate.Kind.BLUETOOTH_OFF, ShellRules.gateKind(granted = true, bluetoothOn = false, connected = false, connecting = false))
        assertNull(ShellRules.gateKind(granted = true, bluetoothOn = false, connected = true, connecting = false))
        assertNull(ShellRules.gateKind(granted = true, bluetoothOn = false, connected = false, connecting = true))
        assertNull(ShellRules.gateKind(granted = true, bluetoothOn = true, connected = false, connecting = false))
    }

    @Test
    fun theFirstRunShowsOnlyWithoutARingAndBeforeItWasFinished() {
        assertTrue(ShellRules.showOnboarding(ringKnown = false, onboardingDone = false))
        assertFalse(ShellRules.showOnboarding(ringKnown = true, onboardingDone = false))
        assertFalse(ShellRules.showOnboarding(ringKnown = false, onboardingDone = true))
        assertFalse(ShellRules.showOnboarding(ringKnown = true, onboardingDone = true))
    }

    @Test
    fun theScreenStaysOnWhileSomethingRunsAndHomeIsRequestedOnce() {
        assertFalse(ShellRules.keepScreenOn(syncing = false, liveRunning = false, rawRunning = false, measuring = false))
        assertTrue(ShellRules.keepScreenOn(syncing = true, liveRunning = false, rawRunning = false, measuring = false))
        assertTrue(ShellRules.keepScreenOn(syncing = false, liveRunning = true, rawRunning = false, measuring = false))
        assertTrue(ShellRules.keepScreenOn(syncing = false, liveRunning = false, rawRunning = true, measuring = false))
        assertTrue(ShellRules.keepScreenOn(syncing = false, liveRunning = false, rawRunning = false, measuring = true))
        assertTrue(ShellRules.homeRequested(requests = 1, seen = 0))
        assertFalse(ShellRules.homeRequested(requests = 1, seen = 1), "a rotation does not jump to Home again")
        assertFalse(ShellRules.homeRequested(requests = 0, seen = 3), "a new process starts counting again")
        assertFalse(ShellRules.homeRequested(requests = 0, seen = 0))
    }

    @Test
    fun theShellsOwnSentencePassesTheLint() {
        assertEquals("Could not open the Bluetooth settings.", Said.said(ShellRules.BLUETOOTH_SETTINGS_FAILED))
    }

    /** Source checks of the wiring that needs an Android context (as WiringGuardTest does for the controller). */
    @Test
    fun theShellKeepsEveryBehaviourOfTheOldApp() {
        val base = "app/src/main/kotlin/dev/ringlab/app"
        val shell = SourceTree.file("$base/screens/shell/AppShell.kt").readText().replace("\r", "")
        val main = SourceTree.file("$base/MainActivity.kt").readText().replace("\r", "")
        assertTrue("RingLabTheme {" in main && "AppShell(controller)" in main && "enableEdgeToEdge()" in main)
        assertTrue("onAppStarted()" in main && "if (!isChangingConfigurations) RingController.get(this).onAppStopped()" in main)
        // auto-connect on start, only when permitted, Bluetooth on and a ring remembered
        assertTrue("LaunchedEffect(granted, bluetoothOn, c.appStarts)" in shell)
        assertTrue("if (granted && bluetoothOn && c.lastRing != null) c.autoConnect()" in shell)
        assertEquals(1, Regex("""c\.autoConnect\(\)""").findAll(shell).count())
        // permission and Bluetooth are checked again when the app comes back
        assertTrue(Regex("""LaunchedEffect\(c\.appStarts\) \{\s*granted = hasPermissions\(context\)\s*bluetoothOn = c\.bluetoothOn\(\)""").containsMatchIn(shell))
        // the effects are applied in one place
        for (line in listOf(
            "ShellEffect.CLEAR_HOME_NOTE -> c.homeNote = \"\"", "ShellEffect.CLEAR_RING_STATUS -> c.ringStatus = \"\"",
            "ShellEffect.CLEAR_DATA_STATUS -> c.dataStatus = \"\"", "ShellEffect.LEAVE_RAW_SIGNAL -> c.leaveSensors()",
            "ShellEffect.REFRESH_HOME -> c.refreshHome()",
        )) assertTrue(line in shell, line)
        assertEquals(1, Regex("""c\.leaveSensors\(\)""").findAll(shell).count())
        // the jump to Home after a connection, not during the first run
        assertTrue("LaunchedEffect(c.homeRequests)" in shell && "!onboarding) show(BackStack.go(stack, Dest.Home))" in shell)
        // the screen stays on
        assertTrue("ShellRules.keepScreenOn(c.syncing, liveState.running, rawState.running, measureState.running != null)" in shell)
        assertTrue("view.keepScreenOn = keepOn" in shell && "onDispose { view.keepScreenOn = false }" in shell)
        // the first run ends only through onDone, and its status line does not follow the user out
        assertEquals(1, Regex("""onboarding = false""").findAll(shell).count())
        assertTrue(Regex("""onDone = \{[^}]*c\.ringStatus = ""[^}]*onboarding = false""").containsMatchIn(shell))
        // the shell starts nothing on the ring by itself: the only controller calls are the ones above
        val calls = Regex("""\bc\.(\w+)\(""").findAll(shell).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("bluetoothOn", "autoConnect", "leaveSensors", "refreshHome"), calls)
        // every destination has a screen
        for (name in listOf(
            "HomeScreen(c, nav, gate)", "HealthScreen(c, nav, dest.section)", "DayDetailScreen(c, nav, dest.day)",
            "MetricTrendScreen(c, nav, dest.metric)", "LimitsScreen(c, nav)", "GesturesTabScreen(c, nav)", "LiveScreen(c, nav, gate)",
            "RawSignalScreen(c, nav, gate)", "RingsScreen(c, nav, gate, onBluetoothOff)", "RingDetailScreen(c, nav)",
            "PickRingScreen(c, nav, gate, onBluetoothOff)", "SettingsScreen(c, nav)", "DataScreen(c, nav)", "DeveloperScreen(c, nav)",
            "CountedWalkScreen(c, nav)", "ReferencesScreen(c, nav)", "ProfileScreen(c, nav)", "ResetUsualScreen(c, nav)",
            "TrustLegendScreen(nav)", "OnboardingFlow(c, gate, onDone",
        )) assertTrue(name in shell, "$name is not wired")
    }

    /** Every screen without an artboard is reachable by a link somewhere, not only by its route. */
    @Test
    fun everyPushedScreenHasALinkToIt() {
        val base = "app/src/main/kotlin/dev/ringlab/app"
        val sources = (SourceTree.kotlinFiles("$base/screens") + SourceTree.kotlinFiles("$base/gesture/ui"))
            .filterNot { it.name == "AppShell.kt" }.joinToString("\n") { it.readText() }
        for (name in listOf(
            "DayDetail(", "MetricTrend(", "Limits", "RawSignal", "RingDetail", "PickRing", "Settings", "Data", "Developer",
            "CountedWalk", "References", "Profile", "ResetUsual", "TrustLegend",
        )) {
            assertTrue(Regex("""nav\.go\(Dest\.""" + Regex.escape(name)).containsMatchIn(sources), "no screen links to Dest.$name")
        }
        assertTrue("nav.go(Dest.Health(HealthSection.entries[it]))" in sources, "the Health chips")
    }
}
