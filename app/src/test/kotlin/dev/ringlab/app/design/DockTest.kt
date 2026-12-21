package dev.ringlab.app.design

import dev.ringlab.app.ui.SourceTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** v0.10: the floating dock leaves room under the content, and the no-data pattern fits its space. */
class DockTest {
    private val base = "app/src/main/kotlin/dev/ringlab/app"

    @Test
    fun theContentKeepsTheDockHeightItsMarginTheGestureBarAndAGapFree() {
        val dock = 64f
        val margin = RlDimens.dockMarginBottom.value
        val gap = RlDimens.dockGap.value
        assertEquals(dock + margin + 0f + gap, RlGeometry.dockClearance(dock, margin, 0f, gap, docked = true))
        // with a 24 dp gesture bar, and a taller dock at a large font
        assertEquals(dock + margin + 24f + gap, RlGeometry.dockClearance(dock, margin, 24f, gap, docked = true))
        assertEquals(84f + margin + 24f + gap, RlGeometry.dockClearance(84f, margin, 24f, gap, docked = true))
        for (h in listOf(56f, 64f, 90f)) for (inset in listOf(0f, 16f, 48f)) {
            val clear = RlGeometry.dockClearance(h, margin, inset, gap, docked = true)
            assertTrue(clear > h + margin + inset, "the last item ends above the dock: $clear for $h + $inset")
        }
        // a pushed screen has no dock and keeps no extra space
        assertEquals(0f, RlGeometry.dockClearance(64f, margin, 24f, gap, docked = false))
        // never less than the margin and gap, even before the dock was measured
        assertTrue(RlGeometry.dockClearance(-1f, margin, -5f, gap, docked = true) >= margin + gap)
    }

    @Test
    fun theDockFloatsInsetAndTheScreensUseItsClearance() {
        assertTrue(RlDimens.dockMarginH.value >= 12f && RlDimens.dockMarginBottom.value >= 8f)
        assertTrue(RlDimens.dockMinHeight >= RlDimens.touchTarget)
        val scaffold = SourceTree.file("$base/design/components/Scaffold.kt").readText()
        assertTrue("bottom = RlDimens.screenPadBottom + LocalDockClearance.current" in scaffold, "RlScaffold pads its end by the clearance")
        assertTrue("CompositionLocalProvider(LocalDockClearance provides clearance)" in scaffold)
        assertTrue("RoundedCornerShape(percent = 50)" in scaffold, "the dock is a pill")
        val shell = SourceTree.file("$base/screens/shell/AppShell.kt").readText()
        assertTrue("RlDockFrame(" in shell && "docked = bar," in shell)
        // the five tab roots use RlScaffold (which reads the clearance); a lazy list screen is a pushed screen (no dock)
        for (root in listOf("home/HomeScreen.kt", "health/HealthScreen.kt", "gestures/GesturesTabScreen.kt", "live/LiveScreen.kt", "rings/RingsScreen.kt")) {
            val text = SourceTree.file("$base/screens/$root").readText()
            assertTrue("RlScaffold(" in text && "scroll = false" !in text, root)
        }
    }

    @Test
    fun theNoDataPatternCountsWholeGlyphsOnly() {
        assertEquals(1, RlGeometry.patternCount(5f, 12f, 22.8f))
        assertEquals(1, RlGeometry.patternCount(12f, 12f, 22.8f))
        assertEquals(2, RlGeometry.patternCount(12f + 22.8f, 12f, 22.8f))
        assertEquals(4, RlGeometry.patternCount(100f, 12f, 22.8f))
        assertEquals(1, RlGeometry.patternCount(100f, 12f, 0f))
    }
}
