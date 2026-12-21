package dev.ringlab.app.screens.shell

import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.HealthSection
import dev.ringlab.app.nav.Tab
import dev.ringlab.app.ui.SourceTree
import java.time.LocalDate
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * v0.13: swipe between tabs. The direction is the finger's travel. Since v0.14.2 (reversed: the old direction felt
 * backwards): LEFT (right to left) = forward [F], RIGHT (left to right) = back [B], one dock tab per swipe. Pure decisions only; the Robolectric test of the real shell is in
 * shots/TabSwipeShellTest (it runs with the screenshot harness).
 */
class TabSwipeTest {
    private val F = SwipeDir.LEFT
    private val B = SwipeDir.RIGHT
    private val day = Dest.DayDetail(LocalDate.of(2026, 12, 4))
    private val pushed: List<Dest> = Dest.FIXED.filterNot { it.isRoot } + day + Dest.MetricTrend("rhr_night")

    private fun go(stack: List<Dest>, dir: SwipeDir, health: HealthSection = HealthSection.CALENDAR): List<Dest> =
        when (val a = TabSwipe.decide(stack, dir, health)) {
            is SwipeAction.Go -> a.next
            is SwipeAction.Shunt -> stack
        }

    @Test
    fun theDirectionIsTheFingersTravel() {
        assertEquals(SwipeDir.RIGHT, SwipeDir.of(120f), "finger moves left to right")
        assertEquals(SwipeDir.LEFT, SwipeDir.of(-120f), "finger moves right to left")
        assertNull(SwipeDir.of(0f))
        // The screen moves with the finger; a left swipe steps forward (+1), a right swipe back (-1).
        assertEquals(1f, SwipeDir.RIGHT.sign)
        assertEquals(-1f, SwipeDir.LEFT.sign)
        assertEquals(1, SwipeDir.LEFT.step)
        assertEquals(-1, SwipeDir.RIGHT.step)
    }

    @Test
    fun leftSwipesWalkForwardThroughTheDockOrderAndStopAtRings() {
        var s: List<Dest> = listOf(Dest.Home)
        val seen = mutableListOf(s.last())
        repeat(12) {
            s = go(s, F)
            if (s.last() != seen.last()) seen += s.last()
        }
        // One dock tab per swipe: Health is one step, on the section last shown (Calendar here).
        val expected = listOf(Dest.Home, Dest.Health(HealthSection.CALENDAR), Dest.Gestures, Dest.Live, Dest.Rings)
        assertEquals(expected, seen)
        assertEquals(listOf<Dest>(Dest.Rings), s, "no wrap-around to Home")
    }

    @Test
    fun rightSwipesWalkBackToHomeAndStopThere() {
        var s: List<Dest> = listOf(Dest.Rings)
        val seen = mutableListOf(s.last())
        repeat(12) {
            s = go(s, B, HealthSection.TAGS)
            if (s.last() != seen.last()) seen += s.last()
        }
        val expected = listOf(Dest.Rings, Dest.Live, Dest.Gestures, Dest.Health(HealthSection.TAGS), Dest.Home)
        assertEquals(expected, seen)
        assertEquals(listOf<Dest>(Dest.Home), s, "no wrap-around to Rings")
    }

    @Test
    fun eachMainTabGoesToItsNeighbour() {
        for (tab in Tab.entries) {
            if (tab == Tab.HEALTH) continue
            val s = listOf(tab.root)
            val right = TabSwipe.decide(s, F)
            val left = TabSwipe.decide(s, B)
            if (tab == Tab.RINGS) assertEquals(SwipeAction.Shunt(tick = true), right)
            else assertEquals(SwipeAction.Go(BackStack.selectTab(s, Tab.entries[tab.ordinal + 1]), SwipeKind.TAB), right, "$tab right")
            if (tab == Tab.HOME) assertEquals(SwipeAction.Shunt(tick = true), left)
            else assertEquals(SwipeAction.Go(BackStack.selectTab(s, Tab.entries[tab.ordinal - 1]), SwipeKind.TAB), left, "$tab left")
        }
    }

    @Test
    fun theEndsShuntWithATickAndChangeNothing() {
        assertEquals(SwipeAction.Shunt(tick = true), TabSwipe.decide(listOf(Dest.Home), B))
        assertEquals(SwipeAction.Shunt(tick = true), TabSwipe.decide(listOf(Dest.Rings), F))
        assertEquals(SwipeMotion.SHUNT, TabSwipe.motion(SwipeAction.Shunt(true), reduceMotion = false))
        // Reduce motion: no movement, only the tick.
        assertEquals(SwipeMotion.STILL, TabSwipe.motion(SwipeAction.Shunt(true), reduceMotion = true))
    }

    @Test
    fun everyHealthSectionSwipesStraightToTheNeighbourTabs() {
        // v0.14.2: no section steps, so the dock's highlight moves with every swipe.
        for (sec in HealthSection.entries) {
            val h = listOf<Dest>(Dest.Health(sec))
            assertEquals(SwipeAction.Go(listOf(Dest.Gestures), SwipeKind.TAB), TabSwipe.decide(h, F), "$sec forward")
            assertEquals(SwipeAction.Go(listOf(Dest.Home), SwipeKind.TAB), TabSwipe.decide(h, B), "$sec back")
        }
    }

    @Test
    fun arrivingAtHealthShowsTheLastShownSectionAsADockTapDoes() {
        for (last in HealthSection.entries) {
            assertEquals(listOf<Dest>(Dest.Health(last)), go(listOf(Dest.Home), F, last))
            assertEquals(listOf<Dest>(Dest.Health(last)), go(listOf(Dest.Gestures), B, last))
            assertEquals(BackStack.selectTab(listOf(Dest.Home), Tab.HEALTH, last), go(listOf(Dest.Home), F, last))
        }
    }

    @Test
    fun aRightSwipeOnADeeperScreenGoesBackOneLevelUntilTheMainScreen() {
        var s: List<Dest> = listOf(Dest.Health(HealthSection.TRENDS), Dest.MetricTrend("rhr_night"), day)
        assertTrue(TabSwipe.isDeeper(s))
        val back = TabSwipe.decide(s, B)
        assertEquals(SwipeAction.Go(listOf(Dest.Health(HealthSection.TRENDS), Dest.MetricTrend("rhr_night")), SwipeKind.BACK), back)
        s = go(s, B)
        s = go(s, B)
        assertEquals(listOf<Dest>(Dest.Health(HealthSection.TRENDS)), s, "repeated right swipes reach the tab's main screen")
        assertFalse(TabSwipe.isDeeper(s))
        // Then it is the main screen's rule: the previous dock tab.
        s = go(s, B)
        assertEquals(listOf<Dest>(Dest.Home), s)
    }

    @Test
    fun everyDeeperScreenGoesBackOnRightAndIgnoresLeft() {
        assertTrue(pushed.size >= 13, "pushed screens: $pushed")
        for (d in pushed) {
            for (root in listOf<Dest>(Dest.Home, d.tab.root, Dest.Health(HealthSection.TAGS))) {
                val s = BackStack.go(listOf(root), d)
                assertEquals(listOf(root, d), s)
                assertEquals(SwipeAction.Go(listOf(root), SwipeKind.BACK), TabSwipe.decide(s, B), "$d left")
                assertEquals(SwipeAction.Shunt(tick = false), TabSwipe.decide(s, F), "$d right: no tab jump")
            }
            // A deeper screen alone (never kept by the shell, but safe): back to its tab's main screen.
            assertEquals(SwipeAction.Go(listOf(d.tab.root), SwipeKind.BACK), TabSwipe.decide(listOf(d), B))
        }
        // The legend, Data, Pick ring and Ring details are among them.
        assertTrue(pushed.containsAll(listOf(Dest.TrustLegend, Dest.Data, Dest.PickRing, Dest.RingDetail, Dest.Settings)))
    }

    @Test
    fun aSwipeBackMatchesTheBackArrowOnDeeperScreens() {
        for (d in pushed) {
            val s = listOf<Dest>(Dest.Rings, d)
            assertEquals(BackStack.back(s), go(s, B))
        }
    }

    @Test
    fun reduceMotionSwitchesAtOnce() {
        val a = TabSwipe.decide(listOf(Dest.Home), F)
        assertIs<SwipeAction.Go>(a)
        assertEquals(SwipeMotion.SLIDE, TabSwipe.motion(a, reduceMotion = false))
        assertEquals(SwipeMotion.SWITCH, TabSwipe.motion(a, reduceMotion = true))
    }

    // ------------------------------------------------------------------ thresholds

    @Test
    fun onlyClearlyHorizontalDragsAreClaimed() {
        val slop = 8f
        assertNull(SwipeRules.axis(5f, 2f, slop), "inside the slop: not clear yet")
        assertEquals(SwipeAxis.HORIZONTAL, SwipeRules.axis(20f, 4f, slop))
        assertEquals(SwipeAxis.HORIZONTAL, SwipeRules.axis(-20f, 10f, slop))
        assertEquals(SwipeAxis.OTHER, SwipeRules.axis(2f, 12f, slop), "vertical scroll")
        // v0.13.1: an arced thumb swipe (about 31 degrees) is a tab swipe; 45 degrees is the limit.
        assertEquals(SwipeAxis.HORIZONTAL, SwipeRules.axis(20f, 12f, slop), "slanted but more sideways: a tab swipe")
        assertEquals(SwipeAxis.HORIZONTAL, SwipeRules.axis(-15f, 15f, slop), "exactly 45 degrees counts")
        assertEquals(SwipeAxis.OTHER, SwipeRules.axis(14f, 16f, slop), "more up or down than sideways: the screen's")
        assertNull(SwipeRules.axis(7f, 6f, slop), "slanted but inside the slop: wait")
    }

    @Test
    fun aReleaseCommitsWhenFarEnoughOrFlung() {
        val w = 411f
        assertEquals(96f, SwipeRules.commitDistance(w))
        assertEquals(60f, SwipeRules.commitDistance(200f), 0.01f, "30 % of a narrow window")
        assertEquals(SwipeDir.RIGHT, SwipeRules.commit(100f, 0f, w))
        assertEquals(SwipeDir.LEFT, SwipeRules.commit(-100f, 0f, w))
        assertNull(SwipeRules.commit(80f, 100f, w), "short and slow: springs back")
        assertEquals(SwipeDir.RIGHT, SwipeRules.commit(40f, 900f, w), "a quick fling")
        assertEquals(SwipeDir.LEFT, SwipeRules.commit(-40f, -900f, w))
        assertNull(SwipeRules.commit(20f, 900f, w), "a fling must travel at least 32 dp")
        assertNull(SwipeRules.commit(150f, -900f, w), "flung back against the travel: cancelled")
        assertNull(SwipeRules.commit(0f, 900f, w))
    }

    @Test
    fun theScreenFollowsTheFingerOrOnlyHintsAtAnEnd() {
        assertEquals(150f, SwipeRules.offset(150f, follows = true, shuntPx = 30f))
        assertEquals(-150f, SwipeRules.offset(-150f, follows = true, shuntPx = 30f))
        var last = 0f
        for (dx in listOf(5f, 20f, 60f, 200f, 2000f)) {
            val o = SwipeRules.offset(dx, follows = false, shuntPx = 30f)
            assertTrue(o > last && o <= 30f, "held back: $dx -> $o")
            assertEquals(-o, SwipeRules.offset(-dx, follows = false, shuntPx = 30f))
            last = o
        }
        assertTrue(abs(SwipeRules.offset(2000f, false, 30f) - 30f) < 0.01f)
        assertTrue(SwipeRules.SHUNT_DP in 8f..20f, "a few dp")
    }

    @Test
    fun touchesInTheSystemGestureEdgesStayAndroidsBack() {
        assertFalse(SwipeRules.startsInside(10f, 1080f, 60f, 60f))
        assertFalse(SwipeRules.startsInside(1050f, 1080f, 60f, 60f))
        assertTrue(SwipeRules.startsInside(60f, 1080f, 60f, 60f))
        assertTrue(SwipeRules.startsInside(540f, 1080f, 60f, 60f))
        assertTrue(SwipeRules.startsInside(0f, 1080f, 0f, 0f), "three-button navigation: no gesture edge")
    }

    // ------------------------------------------------------------------ wiring

    @Test
    fun theShellWiresTheSwipeAndKeepsTheDockAndTheBackGesture() {
        val base = "app/src/main/kotlin/dev/ringlab/app/screens/shell"
        val shell = SourceTree.file("$base/AppShell.kt").readText()
        assertTrue(".tabSwipe(" in shell)
        assertTrue("WindowInsets.systemGestures" in shell, "the system gesture edges are left to Android")
        assertTrue("TabSwipe.decide(stack, dir, healthSection)" in shell)
        assertTrue("TabSwipe.motion(action, animationsOff())" in shell, "reduce motion is read at each swipe")
        assertTrue("HapticFeedbackConstants.CLOCK_TICK" in shell && "action.tick" in shell)
        assertTrue("translationX = swipe.value" in shell)
        // Unchanged: the dock taps, the system back gesture, the dock frame.
        assertTrue("RlBottomBar(selected = top.tab, onSelect = { tab -> show(BackStack.selectTab(stack, tab, healthSection)) })" in shell)
        assertTrue("BackHandler(enabled = BackStack.handlesBack(stack)) { nav.back() }" in shell)
        assertTrue("RlDockFrame(" in shell && "docked = bar," in shell)
        // A swipe changes the stack through the same show() as a tap (effects, kept state, the last Health section).
        assertTrue("applySwipe by rememberUpdatedState { next: List<Dest> -> show(next) }" in shell)

        val gesture = SourceTree.file("$base/SwipeGesture.kt").readText()
        assertTrue("if (!mine && change.isConsumed) return@awaitEachGesture" in gesture, "a child that consumed the move keeps it")
        // v0.13.1: the swipe decides in the initial pass, before the screen's scroll and the card under the finger.
        assertTrue("awaitPointerEvent(PointerEventPass.Initial)" in gesture)
        assertTrue("awaitPointerEvent(PointerEventPass.Final)" in gesture, "a child that took the move first keeps it")
        assertTrue("SwipeRules.startsInside(" in gesture && "viewConfiguration.touchSlop" in gesture)
        assertTrue("ValueAnimator.areAnimatorsEnabled()" in gesture)
    }

    // ------------------------------------------------------------------ v0.13 fixes

    @Test
    fun reviewFix8ASwipeIsDroppedWhenTheStackChangedDuringTheSlide() {
        val home = BackStack.encode(listOf(Dest.Home))
        assertTrue(TabSwipe.stillCurrent(home, BackStack.encode(listOf(Dest.Home))))
        assertFalse(TabSwipe.stillCurrent(home, BackStack.encode(listOf(Dest.Rings))), "a dock tap during the slide wins")
        val shell = SourceTree.file("app/src/main/kotlin/dev/ringlab/app/screens/shell/AppShell.kt").readText().replace("\r", "")
        val end = shell.substringAfter("fun swipeEnd(").substringBefore("RlDockFrame(")
        val decided = end.indexOf("val decidedOn = saved")
        assertTrue(decided in 0 until end.indexOf("swipeBusy = true"), "the stack is noted at release")
        // Both ways of applying a swipe check it first.
        val slide = end.substringAfter("SwipeMotion.SLIDE ->").substringBefore("SwipeMotion.SWITCH ->")
        assertTrue(slide.indexOf("if (!TabSwipe.stillCurrent(decidedOn, saved))") in 0 until slide.indexOf("applySwipe("))
        val switch = end.substringAfter("SwipeMotion.SWITCH ->").substringBefore("SwipeMotion.SHUNT ->")
        assertTrue("if (TabSwipe.stillCurrent(decidedOn, saved)) applySwipe(" in switch)
        assertEquals(2, Regex("""applySwipe\(""").findAll(end).count())
    }

    @Test
    fun reviewFix6NoSwipeWhileTheKeyboardIsUp() {
        val shell = SourceTree.file("app/src/main/kotlin/dev/ringlab/app/screens/shell/AppShell.kt").readText()
        assertTrue("val imeUp by rememberUpdatedState(WindowInsets.ime.getBottom(density) > 0)" in shell)
        assertTrue("enabled = { !swipeBusy && swipeWidth > 0 && !imeUp }," in shell)
    }

    @Test
    fun v0131MonoBlocksWrapInsteadOfScrollingSideways() {
        val cards = SourceTree.file("app/src/main/kotlin/dev/ringlab/app/design/components/Cards.kt").readText()
        assertFalse(".horizontalScroll(" in cards, "no sideways scroll left to compete with the tab swipe")
        assertTrue("Text(text, style = RlType.monoBlock, color = color, softWrap = true)" in cards)
    }
}
