package dev.ringlab.app.shots

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.RingLabTheme
import dev.ringlab.app.nav.HealthSection
import dev.ringlab.app.nav.Tab
import dev.ringlab.app.screens.shell.AppShell
import dev.ringlab.app.screens.shell.tabSwipe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * v0.13: the tab swipe on the real [AppShell] (Robolectric, synthetic ring remembered, no permission granted,
 * so nothing connects), and the touch rules of [tabSwipe] on a small test screen. Runs with the screenshot harness
 * (-Pringlab.shots=true, docs/development.md), as every Robolectric test of this project does.
 * Direction = the finger's travel. Since v0.14.2: left (right to left) = forward,
 * right (left to right) = back, and every swipe moves exactly one dock tab, so the dock's highlight follows each swipe.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h900dp-notnight-420dpi")
class TabSwipeShellTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private var ac: ActivityController<ComponentActivity>? = null

    @After
    fun close() {
        ac?.pause()?.stop()?.destroy()
        idleMain()
    }

    private fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

    private fun settle(ms: Long = 1500) {
        var t = 0L
        while (t < ms) {
            rule.mainClock.advanceTimeBy(100)
            rule.waitForIdle()
            idleMain()
            t += 100
        }
    }

    private fun open(content: @androidx.compose.runtime.Composable () -> Unit) {
        val a = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        ac = a
        a.get().setContent { RingLabTheme { content() } }
        rule.mainClock.autoAdvance = false
        settle()
    }

    private fun openShell(): RingController {
        val app = RuntimeEnvironment.getApplication()
        SyntheticWorld.rememberRing(app)
        SyntheticWorld.onboardingDone(app)
        val c = Controllers.fresh(app)
        open { AppShell(c) }
        return c
    }

    /** A swipe over 40 % of the width in 200 ms, in the middle of the screen; [dir] +1 = right, -1 = left. */
    private fun swipeTab(dir: Int) {
        rule.onRoot().performTouchInput {
            val y = height * 0.45f
            val from = if (dir > 0) width * 0.3f else width * 0.7f
            swipe(Offset(from, y), Offset(from + dir * width * 0.4f, y), durationMillis = 200)
        }
        settle()
    }

    private fun selectedTexts(): List<String> = rule.onAllNodes(isSelected()).fetchSemanticsNodes()
        .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } }

    /** The dock's selected tab, or null when the dock is hidden (a deeper screen). */
    private fun dock(): String? = selectedTexts().firstOrNull { t -> Tab.entries.any { it.label == t } }

    private fun section(): String? = selectedTexts().firstOrNull { t -> HealthSection.entries.any { it.label == t } }

    private fun tapDock(tab: Tab) {
        rule.onNode(hasText(tab.label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        settle()
    }

    @Test
    fun leftSwipesGoForwardOneDockTabAtATimeAndStopAtRings() {
        openShell()
        assertEquals("Home", dock())
        val order = Tab.entries.map { it.label }
        // Each swipe moves the dock's highlight exactly one tab to the right, Health included (no section steps).
        for (i in 1 until order.size) {
            swipeTab(-1)
            assertEquals("swipe $i: the dock highlight moved one tab", order[i], dock())
        }
        swipeTab(-1)
        assertEquals("no wrap-around", "Rings", dock())
    }

    @Test
    fun rightSwipesGoBackOneDockTabAtATimeAndStopAtHome() {
        openShell()
        swipeTab(+1)
        assertEquals("a right swipe on Home does nothing", "Home", dock())
        tapDock(Tab.RINGS)
        val order = Tab.entries.map { it.label }
        for (i in order.size - 2 downTo 0) {
            swipeTab(+1)
            assertEquals("the dock highlight moved one tab back", order[i], dock())
        }
        // Health comes back on the section it was last on (Calendar), as a dock tap does.
        swipeTab(-1)
        assertEquals("Health", dock())
        assertEquals("Calendar", section())
    }

    /**
     * v0.13.1: a thumb swipe arcs, about 30 degrees, and starts on a card.
     * Home scrolls up and down, and that scroll took any drag that drifted 8 dp vertically before the tab swipe
     * had decided. The swipe must still change the tab, and the card must not open.
     */
    @Test
    fun aSlantedThumbSwipeOverACardStillChangesTheTab() {
        openShell()
        for (y in listOf(0.25f, 0.45f, 0.65f)) {
            if (dock() != "Home") tapDock(Tab.HOME)
            rule.onRoot().performTouchInput {
                val from = Offset(width * 0.25f, height * y)
                // 45 % of the width to the left, rising at about 31 degrees (dy = 0.6 dx), like a right thumb.
                val start = Offset(width * 0.75f, from.y)
                swipe(start, Offset(start.x - width * 0.45f, start.y - width * 0.45f * 0.6f), durationMillis = 220)
            }
            settle()
            assertEquals("a slanted left swipe started at ${(y * 100).toInt()} % of the height", "Health", dock())
        }
        tapDock(Tab.RINGS)
        rule.onRoot().performTouchInput {
            val from = Offset(width * 0.25f, height * 0.5f)
            swipe(from, Offset(from.x + width * 0.45f, from.y + width * 0.45f * 0.6f), durationMillis = 220)
        }
        settle()
        assertEquals("a slanted right swipe goes back too", "Live", dock())
    }

    @Test
    fun verticalSwipesAndTapsStayWithTheScreen() {
        openShell()
        rule.onRoot().performTouchInput { swipeUp() }
        settle()
        assertEquals("Home", dock())
        rule.onRoot().performTouchInput { swipeDown() }
        settle()
        assertEquals("Home", dock())
        // The dock taps still work.
        tapDock(Tab.LIVE)
        assertEquals("Live", dock())
    }

    @Test
    fun aDeeperScreenGoesBackOnARightSwipeAndIgnoresALeftSwipe() {
        openShell()
        tapDock(Tab.RINGS)
        // The Settings row of Rings ("Settings" and its line merged into one tappable row): its tap action is run directly.
        val row = rule.onAllNodes(hasText("Settings", substring = true) and hasClickAction()).fetchSemanticsNodes().first()
        rule.runOnUiThread { row.config[SemanticsActions.OnClick].action!!.invoke() }
        settle()
        assertEquals("a deeper screen has no dock", null, dock())
        assertTrue(rule.onAllNodes(hasContentDescription("Back")).fetchSemanticsNodes().isNotEmpty())
        swipeTab(-1)
        assertEquals("no tab jump from a deeper screen", null, dock())
        assertTrue(rule.onAllNodes(hasContentDescription("Back")).fetchSemanticsNodes().isNotEmpty())
        swipeTab(+1)
        assertEquals("back one level: the Rings main screen", "Rings", dock())
        swipeTab(+1)
        assertEquals("then the previous tab", "Live", dock())
    }

    // ------------------------------------------------------------------ the touch rules on a test screen

    private var ends = mutableListOf<Float>()

    private fun openProbe(edge: Float = 0f) {
        ends = mutableListOf()
        open {
            Column(
                Modifier
                    .fillMaxSize()
                    .tabSwipe(
                        enabled = { true },
                        edgeLeft = { edge },
                        edgeRight = { edge },
                        onDrag = {},
                        onEnd = { dx, _ -> ends += dx },
                        onCancel = {},
                    ),
            ) {
                // A row that scrolls sideways: its swipes stay with it.
                Row(Modifier.fillMaxWidth().height(200.dp).testTag("hscroll").horizontalScroll(rememberScrollState())) {
                    Box(Modifier.width(2000.dp).height(200.dp).background(Color.Gray)) { Text("wide") }
                }
                // A list that scrolls up and down.
                Column(Modifier.fillMaxWidth().height(600.dp).testTag("list").verticalScroll(rememberScrollState())) {
                    repeat(60) { Text("Row $it", Modifier.height(40.dp)) }
                }
            }
        }
    }

    /** v0.13.1: the tab swipe decides first, so a sideways swipe changes the tab even over a sideways scroller or a card. */
    @Test
    fun theTabSwipeWinsOverWhatIsUnderTheFinger() {
        openProbe()
        rule.onNodeWithTag("hscroll").performTouchInput { swipeLeft() }
        settle(300)
        assertEquals(1, ends.size)
        assertTrue("a left swipe travels right to left", ends[0] < 0f)
        rule.onNodeWithTag("list").performTouchInput {
            // Slanted about 31 degrees, mostly sideways: a tab swipe, not a scroll.
            swipe(Offset(width * 0.2f, centerY), Offset(width * 0.7f, centerY - width * 0.3f), 200)
        }
        settle(300)
        assertEquals(2, ends.size)
        assertTrue("a right swipe travels left to right", ends[1] > 0f)
    }

    @Test
    fun verticalScrollingIsNotClaimed() {
        openProbe()
        rule.onNodeWithTag("list").performTouchInput { swipeUp() }
        settle(300)
        rule.onNodeWithTag("list").performTouchInput {
            // Slanted, mostly down: still a scroll.
            swipe(Offset(width * 0.4f, height * 0.2f), Offset(width * 0.55f, height * 0.8f), 200)
        }
        settle(300)
        assertEquals(emptyList<Float>(), ends)
    }

    @Test
    fun swipesFromTheSystemGestureEdgesAreLeftToAndroid() {
        openProbe(edge = 80f)
        rule.onNodeWithTag("list").performTouchInput {
            swipe(Offset(10f, centerY), Offset(width * 0.6f, centerY), 200)
        }
        settle(300)
        assertEquals(emptyList<Float>(), ends)
        rule.onNodeWithTag("list").performTouchInput {
            swipe(Offset(width * 0.3f, centerY), Offset(width * 0.8f, centerY), 200)
        }
        settle(300)
        assertEquals(1, ends.size)
        assertTrue("a right swipe travels left to right", ends[0] > 0f)
    }
}
