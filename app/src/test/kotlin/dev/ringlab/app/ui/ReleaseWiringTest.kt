package dev.ringlab.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * v0.12 "Release ring": every path that can open a connection asks the released gate. RingController, the boot
 * receiver and the screens need Android, so (as ControllerFixesGuardTest does) these are source checks of the wiring;
 * the gates themselves are tested in ReleaseRingTest.
 */
class ReleaseWiringTest {
    private fun src(path: String) = SourceTree.file(path).readText().replace("\r", "")
    private val base = "app/src/main/kotlin/dev/ringlab/app"
    private val controller by lazy { src("$base/RingController.kt") }
    private val boot by lazy { src("$base/service/BootReceiver.kt") }
    private val alarm by lazy { src("$base/service/SyncAlarmReceiver.kt") }
    private val shell by lazy { src("$base/screens/shell/AppShell.kt") }
    private val home by lazy { src("$base/screens/home/HomeScreen.kt") }
    private val detail by lazy { src("$base/screens/rings/RingDetailScreen.kt") }
    private val rings by lazy { src("$base/screens/rings/RingsScreen.kt") }
    private val liveScreen by lazy { src("$base/screens/live/LiveScreen.kt") }
    private val rawScreen by lazy { src("$base/screens/live/RawSignalScreen.kt") }
    private val release by lazy { src("$base/service/RingRelease.kt") }
    private val activitiesSrc by lazy { src("$base/sensors/RingActivities.kt") }

    /** The body of [signature] up to its matching closing brace. */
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
    fun theFlagIsStoredAndReadAtStart() {
        assertTrue("ReleasedRings(SharedPrefsReleaseFlags(appContext))" in controller)
        assertTrue("val released: Boolean get() = RingRelease.isReleased(releasedRings, lastRing?.address)" in controller)
        // v0.13: the same gate, with the stored hold after a failed pick added to the in-memory Cancel.
        assertTrue("private fun mayReachByItself(): Boolean = RingChoice.mayReachByItself(released, userDisconnected, pickHeld)" in controller)
    }

    @Test
    fun openRingItselfRefusesAReleasedRing() {
        val open = body(controller, "private suspend fun openRing(")
        val gate = open.indexOf("RingRelease.mayOpen(RingRelease.isReleased(releasedRings, device.address))")
        assertTrue(gate >= 0, "the last gate is in openRing")
        assertTrue(gate < open.indexOf("AndroidRingLink.open("), "before any GATT call")
        // openRing is called only by the user's connect, the reconnect rounds and the persistent attempt.
        assertEquals(4, Regex("""\bopenRing\(""").findAll(controller).count() - 1)
        assertEquals(1, Regex("""AndroidRingLink\.open\(""").findAll(controller).count())
    }

    @Test
    fun appOpenAndTheReconnectRoundsAreGated() {
        assertTrue("if (!mayReachByItself() || connected || connecting) return" in body(controller, "fun autoConnect("))
        assertTrue("if (granted && bluetoothOn && c.lastRing != null) c.autoConnect()" in shell)
        val reconnect = body(controller, "fun reconnect(byUser: Boolean = true)")
        assertTrue("} else if (!mayReachByItself()) {\n            return\n        }" in reconnect, "an automatic round never starts while released")
        // The rounds' own scan (scanFor) runs only inside reconnect.
        assertEquals(2, Regex("""\bscanFor\(""").findAll(controller).count())
    }

    @Test
    fun theKeepConnectedLoopNeverStartsOrRetriesWhileReleased() {
        // Every start of the loop asks the gate.
        val starts = controller.lines().filter { "reconnectLoop.start()" in it }
        assertEquals(3, starts.size, starts.joinToString("\n"))
        for (line in starts) assertTrue("mayReachByItself()" in line, line)
        val attempt = body(controller, "private suspend fun persistentAttempt(")
        assertTrue("if (connecting || !mayReachByItself()) return false" in attempt)
        // Bluetooth back on, the screen-on retry.
        assertTrue("if (!persistent || lastRing == null || !mayReachByItself()) return" in controller)
        assertTrue(controller.lines().filter { "reconnectLoop.retryNowIfWaiting()" in it }.all { "mayReachByItself()" in it })
        assertTrue("if (lastRing != null && mayReachByItself()) reconnectLoop.start()" in body(controller, "fun onServiceStarted("))
        assertTrue("if (released || pickHeld) updateService()" in body(controller, "fun onServiceStarted("), "a sticky restart stops again")
    }

    @Test
    fun theServiceAndTheBootStartAreGated() {
        val update = body(controller, "fun updateService(")
        // v0.13: RingChoice.serviceWanted = RingRelease.serviceWanted(.., released || held).
        assertTrue("RingChoice.serviceWanted(gesturesOn, stayConnected, released, pickHeld)" in update)
        assertFalse("ServicePolicy.keepConnected(" in controller, "every start decision goes through the released gate")
        assertTrue("ReleasedRings(SharedPrefsReleaseFlags(context)).rememberedReleased" in boot)
        assertTrue("if (!RingRelease.startAtBoot(gestures, stay, released)) return" in boot)
        assertTrue(boot.indexOf("startAtBoot") < boot.indexOf("RingService.start("))
    }

    @Test
    fun theSyncTimersAlarmsPushesAndTheForegroundSyncAreGated() {
        assertTrue("released = { released }," in controller, "the scheduler gets the gate")
        assertTrue("!busy && !connecting && !released &&" in controller, "canSyncNow")
        // The alarm only asks the scheduler to evaluate (which runs nothing and cancels its alarms while released).
        assertTrue("RingController.get(context).onSyncAlarm()" in alarm)
        assertTrue("scheduler.evaluate(\"alarm\")" in body(controller, "fun onSyncAlarm("))
        assertTrue("if (!persistent && !released && reminderAt(" in body(controller, "fun onReminderAlarm("))
        val fetch = body(controller, "private fun requestFetch(")
        assertTrue("if (fetchJobs[kind]?.isActive == true || released) return" in fetch)
        assertEquals(2, Regex("""if \(!connected \|\| released\) return@launch""").findAll(fetch).count())
        assertTrue("if (!foreground || !connected || released) return" in body(controller, "private suspend fun foregroundSync("))
        assertTrue("foreground && liveWanted && connected && !released" in controller, "live never starts by itself")
        assertTrue("if (released) {\n            ringStatus = ReleaseTexts.ACTIONS_OFF" in body(controller, "private fun action("))
    }

    @Test
    fun releaseEndsWhatRunsExactlyAsDisconnectAndStoresTheFlagFirst() {
        val release = body(controller, "fun release()")
        val stored = release.indexOf("setReleased(RingRelease.release(releasedRings, ringAddress, lastRing?.address))")
        assertTrue(stored >= 0)
        assertTrue(stored < release.indexOf("endConnection(words, ReleaseTexts.STATUS)"), "the flag is stored before the link goes")
        assertTrue("updateService()" in release, "the keep-connected service stops")
        assertTrue("scheduler.evaluate(\"released\")" in release, "the alarms and the reminder are cancelled")
        assertTrue("fun disconnect() = endConnection(\"Disconnected.\")" in controller, "Disconnect and Release share one ending")
        val end = body(controller, "private fun endConnection(")
        assertTrue("userDisconnected = true" in end && "reconnectLoop.stop()" in end)
        // A connect under way is cancelled (openRing closes the link); otherwise the stop packets, then the link closes.
        assertTrue("pending.cancel()" in end)
        assertTrue("endRingConnection(activities, c, words)" in end)
    }

    @Test
    fun connectAndPickingARingClearTheFlag() {
        val reconnect = body(controller, "fun reconnect(byUser: Boolean = true)")
        assertTrue("setReleased(RingRelease.clearedByUser(releasedRings, ring.address))" in reconnect)
        assertTrue("if (wasReleased) updateService()" in reconnect)
        val pick = body(controller, "fun connect(ring: FoundRing)")
        assertTrue("setReleased(RingRelease.clearedByUser(releasedRings, ring.address))" in pick)
        assertTrue("setReleased(RingRelease.remembered(releasedRings, address))" in body(controller, "private fun rememberRing("))
    }

    @Test
    fun theScreensOfferReleaseAndConnect() {
        assertFalse("\"Disconnect\"" in detail, "Release ring replaces Disconnect")
        assertTrue("if (c.connecting || c.releaseOffered) OutlineButton(ReleaseTexts.RELEASE, onClick = { c.release() })" in detail)
        assertTrue("PrimaryButton(ReleaseTexts.CONNECT, onClick = { c.reconnect() })" in detail)
        assertTrue("RingRelease.blockedReason(c.released)" in detail)
        // Home: the pause badge, the greyed sync button, the released card with Connect, Release while connecting.
        assertTrue("released = c.released," in home)
        assertTrue("released = c.released)," in home)
        assertTrue("PrimaryButton(ReleaseTexts.CONNECT, onClick = { c.reconnect() }" in home)
        assertTrue("Text(ReleaseTexts.RELEASED_LINE" in home)
        assertTrue("OutlineButton(ReleaseTexts.RELEASE, onClick = { c.release() }" in body(home, "private fun ConnectionControls("))
        // Rings: the same badge and sync button, Release in the hero.
        assertTrue("released = c.released" in rings)
        assertEquals(3, Regex("""ReleaseTexts\.RELEASE, onClick = \{ c\.release\(\) \}""").findAll(rings).count())
        // Live and the spot checks say why they are off.
        assertTrue("RingRelease.blockedReason(c.released" in liveScreen)
        assertTrue("RingRelease.blockedReason(c.released" in rawScreen)
        assertEquals(3, Regex("""RingRelease\.blockedReason\(released\) \?: "Not connected to a ring\."""").findAll(controller).count())
    }

    // ---------------------------------------------------------------- fixes

    @Test
    fun fix1ReleaseCutsARunningActionInsteadOfWaitingForIt() {
        // The cut: while an exclusive block (a sync) runs, the link is closed at once; the watch lasts until the close.
        val end = body(release, "suspend fun endRingConnection(")
        assertTrue("activities.cuttableRuns.first { it }" in end)
        assertTrue(end.indexOf("val cut = launch") < end.indexOf("activities.stopAll(reason)"))
        assertTrue("cut.cancel()" in end.substringAfter("finally"))
        // cuttableRuns is set exactly around the block, after the other activities' stops went out.
        val excl = body(activitiesSrc, "suspend fun <T> exclusive(")
        assertTrue(excl.indexOf("stopEverything(reason)") < excl.indexOf("mutableCuttableRuns.value = cuttable"))
        assertTrue(excl.indexOf("mutableCuttableRuns.value = cuttable") < excl.indexOf("block()"))
        assertTrue("mutableCuttableRuns.value = false" in excl.substringAfter("finally"))
        assertEquals(1, Regex("""mutableCuttableRuns\.value = cuttable""").findAll(activitiesSrc).count(), "only exclusive sets it")
        // Only reads are cuttable: the sync, the data fetch, Read settings, the probe. Never a write or a gesture write.
        assertEquals(4, Regex("""cutOnRelease = true|cuttable = true""").findAll(controller).count())
        for (sig in listOf("private fun startSync(", "fun readSettings()", "fun probeNewReads()")) {
            assertTrue("cutOnRelease = true" in controller.substringAfter(sig).substringBefore("\n"), sig)
        }
        assertTrue("activities.exclusive(c, \"Paused for: data fetch\", cuttable = true)" in controller)
        assertFalse("cuttable" in src("$base/service/GestureRingAdapter.kt"), "gesture writes are waited for")
    }

    @Test
    fun fix2TheReleasedTextsSayWhenTheRingIsPairedAsAnInputDevice() {
        assertTrue("ReleaseTexts.limits(RingRelease.pairedAsInput(unmet))" in body(home, "private fun ReleasedBlock("))
        assertTrue("ReleaseTexts.limits(RingRelease.pairedAsInput(unmet))" in detail)
        assertFalse("ReleaseTexts.LIMITS," in home + detail + rings, "no screen shows the limits without the paired line")
    }

    @Test
    fun fix4PickingANewRingBringsTheServiceBackWhenTheOldOneWasReleased() {
        val remember = body(controller, "private fun rememberRing(")
        assertTrue(remember.indexOf("val wasReleased = released") < remember.indexOf("lastRing = SavedRing(address, name)"))
        assertTrue(remember.indexOf("setReleased(RingRelease.remembered(") < remember.indexOf("if (wasReleased && !released) updateService()"))
    }

    @Test
    fun fix5TheServiceNoteSaysWhyItIsOffWhileReleased() {
        val update = body(controller, "fun updateService(")
        // v0.13: RingChoice.serviceNote gives the released note first after the never list (RingChoiceTest pins the order).
        assertTrue("RingRelease.serviceWanted(gesturesOn, stayConnected, released = false), released, rememberedNeverHere, pickHeld," in update)
        assertTrue("serviceNote = RingChoice.serviceNote(" in update)
    }

    @Test
    fun fix6NothingGoesOutAfterTheCleanUpStepWhenTheConnectWasCancelledOrReleased() {
        val open = body(controller, "private suspend fun openRing(")
        val cleanup = open.indexOf("c.rawCleanup()")
        val active = open.indexOf("currentCoroutineContext().ensureActive()")
        val gate = open.indexOf("if (RingRelease.isReleased(releasedRings, address)) throw CancellationException(")
        assertTrue(cleanup in 0 until active && active < gate)
        assertTrue(gate < open.indexOf("connection = c"))
        assertTrue(gate < open.indexOf("c.setTimeAndCheckBulk("), "before the 01 clock packet")
    }

    @Test
    fun fix10And15TheWordsAfterAReleaseSayReleased() {
        val open = body(controller, "private suspend fun openRing(")
        assertTrue("if (RingRelease.isReleased(releasedRings, device.address)) ReleaseTexts.status(workoutMayRun) else \"Connecting was cancelled.\"" in open)
        assertTrue("if (cancelled) homeStage = if (released) ReleaseTexts.STATUS else \"\"" in controller)
        val rel = body(controller, "fun release()")
        assertTrue("ReleaseTexts.status(" in rel && "workoutMayRun" in rel)
    }

    @Test
    fun fix11RawSignalHasTheConnectItsLineAsksFor() {
        assertTrue("PrimaryButton(dev.ringlab.app.service.ReleaseTexts.CONNECT, onClick = { c.reconnect() })" in rawScreen)
    }

    @Test
    fun fix12And13RingDetailsLabelsTheLimitsAndDoesNotClaimTheRingWasAsked() {
        assertTrue("ShortWithWhy(\"\", limits, label = ReleaseTexts.LIMITS_LABEL)" in detail, "the released line")
        assertTrue("ShortWithWhy(\"\", limits, label = ReleaseTexts.LIMITS_SHORT_LABEL)" in detail, "under Release ring")
        assertFalse("ShortWithWhy(\"\", ReleaseTexts.LIMITS)" in detail)
        assertTrue("connected = c.connected," in detail)
    }
}
