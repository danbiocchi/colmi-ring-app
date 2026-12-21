package dev.ringlab.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * v0.13: the controller, the boot receiver and the screens need Android, so (as ReleaseWiringTest does) these are
 * source checks of the wiring; the rules themselves are tested in RingChoiceTest.
 */
class RingChoiceWiringTest {
    private fun src(path: String) = SourceTree.file(path).readText().replace("\r", "")
    private val base = "app/src/main/kotlin/dev/ringlab/app"
    private val controller by lazy { src("$base/RingController.kt") }
    private val choice by lazy { src("$base/service/RingChoice.kt") }
    private val release by lazy { src("$base/service/RingRelease.kt") }
    private val boot by lazy { src("$base/service/BootReceiver.kt") }
    private val pick by lazy { src("$base/screens/rings/PickRingScreen.kt") }
    private val onboarding by lazy { src("$base/screens/onboarding/OnboardingFlow.kt") }
    private val settings by lazy { src("$base/screens/rings/SettingsScreen.kt") }
    private val home by lazy { src("$base/screens/home/HomeScreen.kt") }
    private val rings by lazy { src("$base/screens/rings/RingsScreen.kt") }
    private val detail by lazy { src("$base/screens/rings/RingDetailScreen.kt") }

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
    fun theListAndTheHoldAreReadAtStartFromTheRinglabPrefsFile() {
        assertTrue("RingChoices(SharedPrefsRingChoices(appContext))" in controller)
        assertTrue("const val PREFS = RingRelease.PREFS" in choice)
        assertTrue("const val PREFS = \"ringlab\"" in release)
        assertTrue("const val PREF_NEVER = \"never_connect_rings\"" in choice)
        assertTrue("const val PREF_PICK_HOLD = \"pick_failed_hold\"" in choice)
        val prefs = body(choice, "class SharedPrefsRingChoices(")
        assertTrue("context.getSharedPreferences(RingChoice.PREFS, Context.MODE_PRIVATE)" in prefs)
        assertTrue("prefs.getStringSet(RingChoice.PREF_NEVER, null)" in prefs)
        assertTrue("putStringSet(RingChoice.PREF_NEVER, copy)" in prefs)
        assertTrue(".commit()" in prefs && "writer.execute" in prefs, "written off the main thread, in order")
    }

    @Test
    fun theRememberedRingOnTheListCountsAsReleasedAndTheHoldBlocksEveryAutomaticPath() {
        assertTrue("val released: Boolean get() = RingRelease.isReleased(releasedRings, lastRing?.address) || rememberedNeverHere" in controller)
        assertTrue("private fun mayReachByItself(): Boolean = RingChoice.mayReachByItself(released, userDisconnected, pickHeld)" in controller)
        assertTrue("val pickHeld: Boolean get() = RingChoice.isHeld(pickHold, lastRing?.address)" in controller)
        // Every automatic path asks mayReachByItself (pinned one by one in ReleaseWiringTest); none asks the old gate.
        assertEquals(0, Regex("""RingRelease\.mayReachByItself\(""").findAll(controller).count())
    }

    @Test
    fun openRingRefusesANeverRingAndTheHeldRingBeforeAnyGattCall() {
        val open = body(controller, "private suspend fun openRing(")
        val gate = open.indexOf("RingChoice.refusal(neverRings, pickHold, device.address, name ?: device.address)")
        assertTrue(gate >= 0)
        assertTrue(open.indexOf("RingRelease.mayOpen(") < gate)
        assertTrue(gate < open.indexOf("AndroidRingLink.open("))
        // Added to the list while connecting: stopped before the clock packet.
        val late = open.indexOf("if (RingChoice.isNever(neverRings, address)) throw CancellationException(")
        assertTrue(late in 0 until open.indexOf("connection = c"))
        assertTrue(late < open.indexOf("c.setTimeAndCheckBulk("))
    }

    @Test
    fun aFailedPickHoldsTheOldRingBeforeTheLoopCouldRestart() {
        val connect = body(controller, "fun connect(ring: FoundRing)")
        assertTrue(connect.indexOf("if (RingChoice.isNever(neverRings, ring.address))") < connect.indexOf("stopScan()"), "a never ring: nothing starts")
        // The hold is stored when the pick starts (a process killed mid-pick still holds the old ring);
        // the picked ring is never the held one, so it still opens.
        val start = connect.indexOf("choices.setHold(RingChoice.holdDuringPick(ring.address, lastRing?.address))")
        assertTrue(start in 0 until connect.indexOf("connectJob = scope.launch"))
        assertTrue(connect.indexOf("picking = true") in 0 until start)
        assertTrue("choices.setHold(null)" !in connect, "the old ring is never left unheld during a pick")
        val fin = connect.substringAfter("} finally {")
        val hold = fin.indexOf("choices.setHold(RingChoice.holdAfterPick(ok, lastRing?.address))")
        assertTrue(hold >= 0)
        assertTrue(hold < fin.indexOf("if (persistent && mayReachByItself()) reconnectLoop.start()"), "the hold is set before the loop is asked")
        assertTrue("ChoiceTexts.couldNotConnect(label, ring.address, failure)" in fin, "the app says which ring failed and why")
        assertTrue("showRemembered()" in fin, "the screens show the remembered ring again, not the failed one")
        // Held now, so the keep-connected service stops; "picking" ends before the loop line is asked.
        assertTrue(fin.indexOf("picking = false") in hold until fin.indexOf("if (persistent && mayReachByItself()) reconnectLoop.start()"))
        assertTrue("if (!ok) updateService()" in fin)
        assertTrue("{ failure = it }" in connect)
    }

    @Test
    fun reviewFix1AFailedPickForgetsTheFailedRingsRowAndFirmware() {
        val shown = body(controller, "private fun showRemembered(")
        for (line in listOf("deviceId = null", "hardware = null", "firmware = null", "battery = null", "capabilities = null")) {
            assertTrue(line in shown, line)
            assertTrue(shown.indexOf(line) < shown.indexOf("refreshHome()"), "$line before Home is read again")
        }
        // refreshHome and the sync plan then find the remembered ring's row by its address (off the main thread).
        val home = body(controller, "fun refreshHome(")
        assertTrue("val address = connection?.address ?: lastRing?.address" in home)
        assertTrue("withContext(Dispatchers.IO)" in home && "known ?: store.devices().firstOrNull { it.address.equals(address, ignoreCase = true) }?.id" in home)
        assertTrue("val id = deviceId ?: lastRing?.address?.let" in body(controller, "private suspend fun readLastSyncs("))
    }

    @Test
    fun reviewFix3And4TheHoldStopsTheServiceAndIsNotShownDuringAPick() {
        assertTrue("val pickHeld: Boolean get() = RingChoice.isHeld(pickHold, lastRing?.address) && !picking" in controller)
        assertTrue("RingChoice.serviceWanted(gesturesOn, stayConnected, released, pickHeld)" in body(controller, "fun updateService("))
        assertTrue("if (released || pickHeld) updateService()" in body(controller, "fun onServiceStarted("))
        // Connect brings the service back after a hold, as after Release ring.
        val reconnect = body(controller, "fun reconnect(byUser: Boolean = true)")
        assertTrue(reconnect.indexOf("wasReleased = released || pickHeld") in 0 until reconnect.indexOf("choices.setHold(null)"))
        // A successful pick after a hold brings it back too (the stored hold is read: "picking" hides pickHeld).
        val remember = body(controller, "private fun rememberRing(")
        assertTrue(remember.indexOf("val wasReleased = released || RingChoice.isHeld(pickHold, lastRing?.address)") in 0 until remember.indexOf("lastRing = SavedRing("))
        // The boot receiver (unchanged) skips the start while held: rememberedReleased reads the stored hold.
        assertTrue("RingChoice.isHeld(store.pickHold(), it)" in release)
        assertTrue("override fun pickHold(): String? = prefs.getString(RingChoice.PREF_PICK_HOLD, null)" in release)
    }

    @Test
    fun connectEndsTheHoldAndRefusesANeverRing() {
        val reconnect = body(controller, "fun reconnect(byUser: Boolean = true)")
        assertTrue(reconnect.indexOf("if (RingChoice.isNever(neverRings, ring.address))") < reconnect.indexOf("if (byUser) {\n            userDisconnected = false"))
        assertTrue("choices.setHold(null)" in reconnect)
        assertTrue("choices.setHold(null)" in body(controller, "private fun rememberRing("), "a successful connect clears it too")
    }

    @Test
    fun everyConnectRefreshesTheName() {
        // The three openRing calls of the automatic paths use the best current name; Pick ring passes the scan's name.
        assertEquals(3, Regex("""openRing\([^\n]*RingChoice\.freshName\(""").findAll(controller).count())
        assertTrue("RingChoice.freshName(null, deviceName(direct), ring.name)" in controller)
        assertTrue("RingChoice.freshName(seen.name, null, ring.name)" in controller)
        assertTrue("RingChoice.freshName(null, deviceName(device), ring.name)" in body(controller, "private suspend fun persistentAttempt("))
        assertTrue("openRing(ring.device, ring.name," in body(controller, "fun connect(ring: FoundRing)"))
        val name = controller.substringAfter("private fun deviceName(").substringBefore("\n\n")
        assertTrue("device.name" in name && "catch (e: SecurityException)" in name)
        // That name becomes the link's name, then the remembered name and the store's device row.
        val open = body(controller, "private suspend fun openRing(")
        assertTrue("rememberRing(c.address, c.name)" in open)
        assertTrue("val name0 = c.name" in open && "store.upsertDevice(address, name0," in open)
        assertTrue("name = COALESCE(?, name)" in src("$base/data/SqliteStore.kt"), "the stored row takes the new name")
    }

    @Test
    fun neverUseEndsOnlyThatRingsLink() {
        val never = body(controller, "fun neverUseHere(")
        assertTrue(never.indexOf("choices.setNever(RingChoice.neverUse(neverRings, address))") < never.indexOf("endConnection("))
        assertTrue("(connected || connecting) && ringAddress?.let(RingChoice::key) == k" in never, "another connected ring stays")
        assertTrue("updateService()" in never && "scheduler.evaluate(" in never)
        assertTrue("choices.setNever(RingChoice.allowAgain(neverRings, address))" in body(controller, "fun allowAgainHere("))
    }

    @Test
    fun theBootStartSkipsARememberedRingOnTheList() {
        // BootReceiver is unchanged; the never list is read inside rememberedReleased.
        assertTrue("ReleasedRings(SharedPrefsReleaseFlags(context)).rememberedReleased" in boot)
        assertTrue("RingChoice.isNever(RingChoice.normalise(store.neverConnect()), it)" in release)
        assertTrue("override fun neverConnect(): Set<String> = RingChoice.normalise(prefs.getStringSet(RingChoice.PREF_NEVER, null))" in release)
    }

    @Test
    fun theScreens() {
        // Pick ring: greyed, not tappable, the per-row action behind a confirm.
        assertTrue("val never = c.isNeverHere(ring.address)" in pick)
        assertTrue("enabled = !never" in pick)
        assertTrue("if (never) ChoiceTexts.NOT_USED" in pick)
        assertTrue("TextLink(ChoiceTexts.NEVER_USE, onClick = { neverAsk = ring }" in pick)
        val dialog = pick.substringAfter("neverAsk?.let").substringBefore("RlScaffold(")
        assertTrue("RlDialog(" in dialog && "c.neverUseHere(ring.address, ring.name)" in dialog)
        assertTrue("ChoiceTexts.notConnected(held.label)" in pick)
        assertTrue("enabled = !never" in onboarding)
        // Settings: the list with "Allow again" behind a confirm.
        assertTrue("NotUsedHereCard(c)" in settings)
        val card = body(settings, "private fun NotUsedHereCard(")
        assertTrue("c.neverRings" in card && "ChoiceTexts.ALLOW_AGAIN" in card)
        assertTrue(card.indexOf("RlDialog(") < card.indexOf("c.allowAgainHere(address)"))
        // Home and Rings after a failed pick: the remembered ring's line, and Connect (not "Try again").
        val controls = body(home, "private fun ConnectionControls(")
        assertTrue("if (c.pickHeld) Text(ChoiceTexts.notConnected(" in controls)
        assertTrue("HomeTexts.connectLabel(c.homeStage, held = c.pickHeld)" in controls)
        assertTrue("c.pickHeld" in rings && "ChoiceTexts.notConnected(ring.label)" in rings)
        // A remembered ring on the list: no Connect.
        assertTrue("!c.rememberedNeverHere" in rings && "!c.rememberedNeverHere" in detail)
        assertTrue("if (c.rememberedNeverHere)" in body(home, "private fun ReleasedBlock("))
        // Live and Raw signal say "not used on this phone" and offer no Connect for it either.
        val live = src("$base/screens/live/LiveScreen.kt")
        assertTrue("if (c.rememberedNeverHere && !c.connected && !c.connecting) ChoiceTexts.notUsed(" in live)
        assertTrue("c.lastRing != null && !c.rememberedNeverHere -> PrimaryButton(\"Connect\"" in live)
        val raw = src("$base/screens/live/RawSignalScreen.kt")
        assertTrue("if (c.rememberedNeverHere && !c.connecting) {" in raw && "ChoiceTexts.notUsed(" in raw)
        assertTrue("if (c.released && !c.connecting && !c.rememberedNeverHere) {" in raw)
    }
}
