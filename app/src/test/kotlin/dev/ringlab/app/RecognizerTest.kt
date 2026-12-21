package dev.ringlab.app

import dev.ringlab.app.gesture.GestureKind
import dev.ringlab.app.gesture.QuietHours
import dev.ringlab.app.gesture.engine.ForegroundAppTracker
import dev.ringlab.app.gesture.engine.QuietHoursRule
import dev.ringlab.app.gesture.engine.RateLimiter
import dev.ringlab.app.gesture.engine.Recognizer
import dev.ringlab.app.gesture.engine.WalkingFilter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecognizerTest {
    @Test
    fun singleTapFiresAtOnceWithoutADoubleBinding() {
        val r = Recognizer()
        val out = r.onTap(1_000, "aa", doubleEnabled = false)
        assertEquals(listOf(GestureKind.TAP), out.map { it.kind })
        assertEquals(1_000, out[0].receivedAtMs)
        assertFalse(r.hasPending)
        assertNull(r.pendingDeadline())
    }

    @Test
    fun doubleTapInsideTheWindow() {
        val r = Recognizer()
        assertEquals(emptyList(), r.onTap(0, "a", true))
        assertEquals(Recognizer.DOUBLE_MAX_MS, r.pendingDeadline())
        val out = r.onTap(1_100, "b", true)
        assertEquals(listOf(GestureKind.DOUBLE_TAP), out.map { it.kind })
        assertFalse(r.hasPending)
    }

    @Test
    fun windowEdges() {
        // 900 ms is the earliest double, 2500 ms the latest.
        Recognizer().apply {
            onTap(0, "a", true)
            assertEquals(listOf(GestureKind.DOUBLE_TAP), onTap(Recognizer.DOUBLE_MIN_MS, "b", true).map { it.kind })
        }
        Recognizer().apply {
            onTap(0, "a", true)
            assertEquals(listOf(GestureKind.DOUBLE_TAP), onTap(Recognizer.DOUBLE_MAX_MS, "b", true).map { it.kind })
        }
        // Later than the window: the first was a single, the second is held.
        Recognizer().apply {
            onTap(0, "a", true)
            val out = onTap(Recognizer.DOUBLE_MAX_MS + 1, "b", true)
            assertEquals(listOf(GestureKind.TAP), out.map { it.kind })
            assertEquals(0, out[0].receivedAtMs)
            assertTrue(hasPending)
        }
    }

    @Test
    fun tapCloserThanTheMinimumIsADuplicate() {
        val r = Recognizer()
        r.onTap(0, "a", true)
        assertEquals(emptyList(), r.onTap(300, "dup", true))
        assertEquals(Recognizer.DOUBLE_MAX_MS, r.pendingDeadline()) // still the first knock's window
    }

    @Test
    fun heldSingleFlushesOnlyAfterTheWindowAndKeepsItsTime() {
        val r = Recognizer()
        r.onTap(500, "a", true)
        assertEquals(emptyList(), r.flush(500 + Recognizer.DOUBLE_MAX_MS - 1))
        val out = r.flush(500 + Recognizer.DOUBLE_MAX_MS)
        assertEquals(1, out.size)
        assertEquals(GestureKind.TAP, out[0].kind)
        assertEquals(500, out[0].receivedAtMs)
        assertFalse(r.hasPending)
    }

    @Test
    fun shakePassesThroughAndResetForgets() {
        val r = Recognizer()
        assertEquals(GestureKind.SHAKE, r.onShake(5, "s").kind)
        r.onTap(0, "a", true)
        r.reset()
        assertFalse(r.hasPending)
    }

    @Test
    fun walkingFilter() {
        val w = WalkingFilter()
        w.onSteps(100, 0) // baseline only
        assertFalse(w.walking(1_000))
        w.onSteps(110, 2_000)
        assertTrue(w.walking(2_500))
        assertTrue(w.walking(2_000 + WalkingFilter.WINDOW_MS))
        assertFalse(w.walking(2_001 + WalkingFilter.WINDOW_MS))
        w.onSteps(5, 10_000) // midnight reset: new baseline, not a step
        assertFalse(w.walking(10_500))
    }

    @Test
    fun rateLimiter() {
        val r = RateLimiter()
        assertTrue(r.allowed(0))
        r.took(0)
        assertFalse(r.allowed(799))
        assertTrue(r.allowed(800))
    }

    @Test
    fun quietHoursAcrossMidnightAndSameDay() {
        val night = QuietHours(22 * 60, 7 * 60)
        assertTrue(QuietHoursRule.isQuiet(night, 23 * 60))
        assertTrue(QuietHoursRule.isQuiet(night, 0))
        assertTrue(QuietHoursRule.isQuiet(night, 22 * 60))
        assertFalse(QuietHoursRule.isQuiet(night, 7 * 60))
        assertFalse(QuietHoursRule.isQuiet(night, 12 * 60))
        val lunch = QuietHours(12 * 60, 13 * 60)
        assertTrue(QuietHoursRule.isQuiet(lunch, 12 * 60 + 30))
        assertFalse(QuietHoursRule.isQuiet(lunch, 13 * 60))
        assertFalse(QuietHoursRule.isQuiet(QuietHours(600, 600), 600))
        assertFalse(QuietHoursRule.isQuiet(null, 600))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun foregroundTrackerFiltersAndDebounces() = runTest {
        val t = ForegroundAppTracker(backgroundScope, { setOf("dev.ringlab.app", "com.ime") })
        t.onWindowEvent("com.a")
        advanceTimeBy(499)
        runCurrent()
        assertNull(t.current.value)
        advanceTimeBy(2)
        runCurrent()
        assertEquals("com.a", t.current.value)
        // Ignored packages never publish.
        t.onWindowEvent(ForegroundAppTracker.SYSTEM_UI)
        t.onWindowEvent("com.ime")
        t.onWindowEvent("dev.ringlab.app")
        t.onWindowEvent(null)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("com.a", t.current.value)
        // a -> b -> a inside 500 ms: no change.
        t.onWindowEvent("com.b")
        advanceTimeBy(200)
        t.onWindowEvent("com.a")
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("com.a", t.current.value)
        // Repeated events of the candidate do not restart its timer.
        t.onWindowEvent("com.b")
        advanceTimeBy(300)
        t.onWindowEvent("com.b")
        advanceTimeBy(201)
        runCurrent()
        assertEquals("com.b", t.current.value)
        t.clear()
        assertNull(t.current.value)
    }
}
