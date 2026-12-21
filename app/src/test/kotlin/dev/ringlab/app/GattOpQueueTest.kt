@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.ble.GattOpException
import dev.ringlab.app.ble.GattOpQueue
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GattOpQueueTest {
    @Test
    fun operationsRunStrictlyOneAtATimeInArrivalOrder() = runTest {
        val log = mutableListOf<String>()
        val queue = GattOpQueue()
        for (name in listOf("a", "b", "c")) {
            launch {
                val result = queue.run(name, 1000) { log.add("start $name"); true }
                log.add("done $name status ${result.status}")
            }
        }
        runCurrent()
        // Only the first one was started; the others wait although nothing blocks the thread.
        assertEquals(listOf("start a"), log)
        assertEquals("a", queue.currentKey)

        assertTrue(queue.complete("a", 0))
        runCurrent()
        assertEquals(listOf("start a", "done a status 0", "start b"), log)

        assertTrue(queue.complete("b", 7))
        runCurrent()
        assertTrue(queue.complete("c", 0))
        runCurrent()
        assertEquals(
            listOf("start a", "done a status 0", "start b", "done b status 7", "start c", "done c status 0"),
            log,
        )
        assertNull(queue.currentKey)
    }

    @Test
    fun resultCarriesStatusAndValue() = runTest {
        val queue = GattOpQueue()
        val result = async { queue.run("read:x", 1000) { true } }
        runCurrent()
        queue.complete("read:x", 0, byteArrayOf(1, 2, 3))
        assertEquals(0, result.await().status)
        assertContentEquals(byteArrayOf(1, 2, 3), result.await().value)
    }

    @Test
    fun anOperationWithoutCallbackTimesOutAndClosesTheQueue() = runTest {
        val queue = GattOpQueue()
        val started = mutableListOf<String>()
        val first = async { runCatching { queue.run("write:x", 5000) { started.add("first"); true } } }
        val second = async { runCatching { queue.run("read:y", 5000) { started.add("second"); true } } }
        runCurrent()
        assertEquals(listOf("first"), started)

        testScheduler.advanceTimeBy(4999)
        runCurrent()
        assertEquals(listOf("first"), started) // still holding the queue
        assertFalse(queue.isClosed)

        testScheduler.advanceTimeBy(2)
        runCurrent()
        val failure = first.await().exceptionOrNull()
        assertTrue(failure is GattOpException)
        assertTrue(failure.timedOut)
        assertTrue("no callback within 5000 ms" in failure.message!!)

        // The link can no longer be trusted: the waiting operation is never started,
        // it fails at once, and so does anything later.
        assertTrue(queue.isClosed)
        assertTrue(second.await().exceptionOrNull() is GattOpException)
        assertEquals(5001L, testScheduler.currentTime)
        assertFailsWith<GattOpException> { queue.run("write:x", 5000) { started.add("third"); true } }
        assertEquals(listOf("first"), started)
    }

    @Test
    fun aLateCallbackOfATimedOutWriteCannotAcknowledgeALaterWrite() = runTest {
        // All command writes share one key. Without the close, the late callback of
        // write 1 would be taken for the acknowledgement of write 2.
        val queue = GattOpQueue()
        var starts = 0
        assertFailsWith<GattOpException> { queue.run("write:6e400002", 5000) { starts++; true } }
        val second = async { runCatching { queue.run("write:6e400002", 5000) { starts++; true } } }
        runCurrent()
        assertFalse(queue.complete("write:6e400002", 0)) // the late callback of write 1
        assertTrue(second.await().isFailure)
        assertEquals(1, starts) // write 2 was never handed to Android
    }

    @Test
    fun aTimeoutOfTheOptionalMtuRequestLeavesTheQueueUsable() = runTest {
        val queue = GattOpQueue()
        val failure = assertFailsWith<GattOpException> { queue.run("mtu", 5000, timeoutClosesQueue = false) { true } }
        assertTrue(failure.timedOut)
        assertFalse(queue.isClosed)

        val next = async { queue.run("discover", 5000) { true } }
        runCurrent()
        assertFalse(queue.complete("mtu", 0)) // the late MTU callback is ignored
        assertTrue(queue.complete("discover", 0))
        assertEquals(0, next.await().status)
    }

    @Test
    fun aRefusedStartIsNotATimeout() = runTest {
        val queue = GattOpQueue()
        assertFalse(assertFailsWith<GattOpException> { queue.run("write:x", 5000) { false } }.timedOut)
        assertFalse(queue.isClosed)
    }

    @Test
    fun aRefusedStartFailsAtOnceAndFreesTheQueue() = runTest {
        val queue = GattOpQueue()
        val failure = assertFailsWith<GattOpException> { queue.run("write:x", 5000) { false } }
        assertTrue("refused" in failure.message!!)
        assertEquals(0L, testScheduler.currentTime)
        assertNull(queue.currentKey)

        val next = async { queue.run("write:x", 5000) { true } }
        runCurrent()
        queue.complete("write:x", 0)
        assertEquals(0, next.await().status)
    }

    @Test
    fun callbacksNobodyWaitsForAreIgnored() = runTest {
        val notes = mutableListOf<String>()
        val queue = GattOpQueue { notes.add(it) }
        assertFalse(queue.complete("write:x", 0)) // nothing in flight

        val op = async { queue.run("write:x", 5000) { true } }
        runCurrent()
        assertFalse(queue.complete("read:y", 0)) // another operation's callback
        assertFalse(op.isCompleted)
        assertTrue(queue.complete("write:x", 0))
        assertFalse(queue.complete("write:x", 0)) // a duplicate
        op.await()
        assertEquals(3, notes.size)
    }

    @Test
    fun aCallbackThatComesAfterTheTimeoutDoesNotLeakIntoAnIdleQueue() = runTest {
        val queue = GattOpQueue()
        assertFailsWith<GattOpException> { queue.run("write:x", 100, timeoutClosesQueue = false) { true } }
        assertFalse(queue.complete("write:x", 0))
        assertNull(queue.currentKey)
    }

    @Test
    fun closeFailsTheOperationInFlightTheWaitingOnesAndLaterOnes() = runTest {
        val queue = GattOpQueue()
        val started = mutableListOf<String>()
        val inFlight = async { runCatching { queue.run("a", 5000) { started.add("a"); true } } }
        val waiting = async { runCatching { queue.run("b", 5000) { started.add("b"); true } } }
        runCurrent()
        launch {
            delay(100)
            queue.close("The ring disconnected.")
        }
        advanceUntilIdle()
        assertEquals("The ring disconnected.", inFlight.await().exceptionOrNull()?.message)
        assertEquals("The ring disconnected.", waiting.await().exceptionOrNull()?.message)
        assertEquals(listOf("a"), started) // the waiting one was never started
        assertEquals(100L, testScheduler.currentTime) // nobody sat out a timeout

        assertFailsWith<GattOpException> { queue.run("c", 5000) { started.add("c"); true } }
        assertEquals(listOf("a"), started)
    }
}
