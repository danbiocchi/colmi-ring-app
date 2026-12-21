package dev.ringlab.core.science.signal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CaptureCheckTest {
    /** [seconds] of samples at [hz]; counter modulo 256 starting at [seq0]; null counter when [counter] is false. */
    private fun session(seconds: Double, hz: Double = 25.0, counter: Boolean = true, seq0: Int = 200,
                        drop: Set<Int> = emptySet(), pauseAt: Int? = null, pauseMs: Long = 0): CaptureSession {
        val n = (seconds * hz).toInt() + 1
        val keep = (0 until n).filter { it !in drop }
        val arrival = LongArray(keep.size) { i ->
            val k = keep[i]
            (k * 1000.0 / hz).toLong() + 1_000_000L + (if (pauseAt != null && k >= pauseAt) pauseMs else 0L)
        }
        val seq = if (counter) IntArray(keep.size) { (seq0 + keep[it]) % 256 } else null
        return CaptureSession(arrival, seq)
    }

    @Test
    fun complete25HzWithCounterPasses() {
        val c = CaptureChecker.check(session(310.0))
        assertTrue(c.passed, c.reason)
        assertEquals(0, c.missing)
        assertEquals(25.0, c.rateHz, 0.01)
        assertEquals(310.0, c.seconds, 0.05)
        assertEquals(CaptureChecker.R_PASSED, c.reason)
        assertEquals(7751, c.received)
    }

    @Test
    fun oneDroppedCounterValueFails() {
        val c = CaptureChecker.check(session(310.0, drop = setOf(1000)))
        assertFalse(c.passed)
        assertEquals(1, c.missing)
        assertEquals("1 sample missing", c.reason)
    }

    @Test
    fun oneHertzFailsWithTheFixedReason() {
        val c = CaptureChecker.check(session(600.0, hz = 1.0, counter = false))
        assertFalse(c.passed)
        assertEquals("about 1 samples per second: too slow for beat timing (25 per second needed)", c.reason)
        assertNull(c.missing)
        assertEquals(1.0, c.rateHz, 0.01)
    }

    @Test
    fun noCounterCannotPass() {
        val c = CaptureChecker.check(session(400.0, counter = false))
        assertFalse(c.passed)
        assertEquals(CaptureChecker.R_NO_COUNTER, c.reason)
    }

    @Test
    fun otherFailures() {
        assertEquals(CaptureChecker.R_SHORT, CaptureChecker.check(session(299.0)).reason)
        val fast = CaptureChecker.check(session(310.0, hz = 26.0))
        assertFalse(fast.passed)
        assertTrue(fast.reason.startsWith("about 26.0 samples per second"), fast.reason)
        assertTrue(CaptureChecker.check(session(310.0, hz = 25.4)).passed)
        val paused = CaptureChecker.check(session(310.0, pauseAt = 4000, pauseMs = 2500))
        assertFalse(paused.passed)
        assertEquals(CaptureChecker.R_GAP, paused.reason)
        assertEquals(CaptureChecker.R_TOO_FEW, CaptureChecker.check(CaptureSession(longArrayOf(5), intArrayOf(0))).reason)
        // a repeated counter value counts as a lost wrap: fails
        val dup = session(310.0)
        val seq = dup.seq!!.copyOf(); seq[500] = seq[499]
        assertFalse(CaptureChecker.check(CaptureSession(dup.arrivalMs, seq)).passed)
        // counter wraps at 256 without loss
        assertTrue(CaptureChecker.check(session(310.0, seq0 = 255)).passed)
    }

    @Test
    fun gateNeedsThreeSessionsAndThirtyMinutes() {
        val ten = CaptureChecker.check(session(600.0))
        val five = CaptureChecker.check(session(300.0))
        val failed = CaptureChecker.check(session(900.0, counter = false))
        assertTrue(ten.passed && five.passed)
        assertTrue(CaptureChecker.gate(listOf(ten, ten, ten)))
        assertFalse(CaptureChecker.gate(listOf(ten, ten)))
        assertFalse(CaptureChecker.gate(listOf(ten, five, five)))   // 20 minutes
        assertTrue(CaptureChecker.gate(listOf(ten, ten, five, five)))
        assertFalse(CaptureChecker.gate(listOf(ten, ten, failed, failed)))
        assertFalse(CaptureChecker.gate(emptyList()))
    }
}
