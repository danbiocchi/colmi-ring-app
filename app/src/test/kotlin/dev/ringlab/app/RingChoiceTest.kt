@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.ringlab.app

import dev.ringlab.app.service.ChoiceTexts
import dev.ringlab.app.service.ReconnectLoop
import dev.ringlab.app.service.ReleaseFlagStore
import dev.ringlab.app.service.ReleasedRings
import dev.ringlab.app.service.RingChoice
import dev.ringlab.app.service.RingChoiceStore
import dev.ringlab.app.service.RingChoices
import dev.ringlab.app.service.RingRelease
import dev.ringlab.app.ui.SourceTree
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * v0.13: the failed-pick hold, the fresh name and this phone's never-connect list. The rules are
 * pure (service/RingChoice.kt); the controller's wiring is pinned by ui/RingChoiceWiringTest (source checks: the
 * controller needs an Android context). Synthetic addresses only.
 */
class RingChoiceTest {
    private val own = "AA:BB:CC:DD:E0:01"
    private val other = "AA:BB:CC:DD:E0:02"
    private val third = "AA:BB:CC:DD:E0:03"

    /** The prefs file as a map: a new [RingChoices] on it = a new process reading the file at start. */
    private class MemoryChoices(var never: Set<String> = emptySet(), var hold: String? = null) : RingChoiceStore {
        var saves = 0
        override fun loadNever(): Set<String> = never
        override fun saveNever(never: Set<String>) {
            this.never = never.toSet()
            saves++
        }
        override fun loadHold(): String? = hold
        override fun saveHold(hold: String?) {
            this.hold = hold
            saves++
        }
    }

    private class MemoryFlags(var remembered: String?, var never: Set<String> = emptySet(), var hold: String? = null) : ReleaseFlagStore {
        var saved: Set<String> = emptySet()
        override fun load(): Set<String> = saved
        override fun save(released: Set<String>) {
            saved = released
        }
        override fun rememberedAddress(): String? = remembered
        override fun neverConnect(): Set<String> = never
        override fun pickHold(): String? = hold
    }

    /**
     * The controller's ring state, reduced to what these rules decide, with the same calls RingController makes (the wiring
     * test pins that the controller makes them): a pick, Connect, app open, a background attempt.
     */
    private class Phone(val store: MemoryChoices = MemoryChoices(), val flags: MemoryFlags = MemoryFlags(null)) {
        var choices = RingChoices(store)
        var released = ReleasedRings(flags)
        var remembered: String? = flags.remembered
        var userDisconnected = false
        /** A pick is under way (RingController.picking): the stored hold is not shown or used for the service. */
        var picking = false
        val opened = mutableListOf<String>()
        var status = ""

        val rememberedReleased: Boolean
            get() = RingRelease.isReleased(released.flags, remembered) || RingChoice.isNever(choices.never, remembered)

        /** RingController.pickHeld. */
        val held: Boolean get() = choices.isHeld(remembered) && !picking

        fun mayReachByItself(): Boolean =
            RingChoice.mayReachByItself(rememberedReleased, userDisconnected, held)

        /** RingController.updateService's decision and note. */
        fun serviceWanted(gestures: Boolean = true, stay: Boolean = true): Boolean =
            RingChoice.serviceWanted(gestures, stay, rememberedReleased, held)

        fun serviceNote(gestures: Boolean = true, stay: Boolean = true): String =
            if (serviceWanted(gestures, stay)) "" else RingChoice.serviceNote(
                RingRelease.serviceWanted(gestures, stay, released = false), rememberedReleased,
                RingChoice.isNever(choices.never, remembered), held,
            )

        /** openRing's gates in order: released, then never / held. True = the link would be opened. */
        private fun open(address: String, reachable: Boolean): Boolean {
            if (!RingRelease.mayOpen(RingRelease.isReleased(released.flags, address))) return false
            RingChoice.refusal(choices.never, choices.hold, address, address)?.let {
                status = it
                return false
            }
            opened += address
            return reachable
        }

        /** RingController.connect(FoundRing). [killed]: the process dies while the link is being opened (no finally). */
        fun pick(address: String, reachable: Boolean, cancelled: Boolean = false, killed: Boolean = false) {
            if (RingChoice.isNever(choices.never, address)) {
                status = ChoiceTexts.notUsed(address)
                return
            }
            userDisconnected = false
            picking = true
            choices.setHold(RingChoice.holdDuringPick(address, remembered))
            released.update(RingRelease.clearedByUser(released.flags, address))
            if (killed) {
                open(address, reachable)
                return
            }
            val ok = !cancelled && open(address, reachable)
            if (ok) {
                remembered = address
                flags.remembered = address
                choices.setHold(null)
                released.update(RingRelease.remembered(released.flags, address))
            } else {
                choices.setHold(RingChoice.holdAfterPick(ok, remembered))
                status = if (cancelled) "Connecting was cancelled." else ChoiceTexts.couldNotConnect(address, address, "")
            }
            picking = false
        }

        /** Connect on Home / Ring details (reconnect(byUser = true)). */
        fun connectButton(reachable: Boolean): Boolean {
            val r = remembered ?: return false
            if (RingChoice.isNever(choices.never, r)) {
                status = ChoiceTexts.notUsed(r)
                return false
            }
            userDisconnected = false
            choices.setHold(null)
            released.update(RingRelease.clearedByUser(released.flags, r))
            return open(r, reachable)
        }

        /** Every automatic path: app open, the reconnect rounds, the loop attempt, Bluetooth on, screen on, service start. */
        fun automatic(reachable: Boolean = true): Boolean {
            val r = remembered ?: return false
            if (!mayReachByItself()) return false
            return open(r, reachable)
        }

        /** A new process on the same files. */
        fun restart(): Phone = Phone(store, flags).also { it.remembered = remembered }
    }

    // ---------------------------------------------------------------- no silent fallback after a failed pick

    @Test
    fun aFailedPickStaysDisconnectedAndNeverFallsBackToTheOldRing() {
        val phone = Phone(flags = MemoryFlags(own))
        assertTrue(phone.automatic(), "before: the remembered ring connects by itself (app open)")
        phone.opened.clear()
        // The user picks the other ring; it is too far (GATT 147, then 133).
        phone.pick(other, reachable = false)
        assertEquals(listOf(other), phone.opened, "only the picked ring was tried")
        assertTrue(phone.status.startsWith("Could not connect to $other"))
        assertEquals(own, phone.remembered, "the old ring stays remembered")
        assertTrue(phone.choices.isHeld(own), "but it is held")
        assertFalse(phone.mayReachByItself())
        repeat(5) { assertFalse(phone.automatic()) } // app open, loop, Bluetooth on, screen on, service start
        // Picked again, fails again: still nothing else.
        phone.pick(other, reachable = false)
        assertFalse(phone.automatic())
        assertEquals(listOf(other, other), phone.opened, "the old ring was never opened by itself")
    }

    @Test
    fun theHoldSurvivesAProcessRestart() {
        val phone = Phone(flags = MemoryFlags(own))
        phone.pick(other, reachable = false)
        val again = phone.restart()
        assertTrue(again.choices.isHeld(own))
        assertFalse(again.automatic(), "app open after a restart does not reconnect the old ring")
        assertTrue(again.opened.isEmpty())
    }

    @Test
    fun connectOrANewPickEndsTheHold() {
        val phone = Phone(flags = MemoryFlags(own))
        phone.pick(other, reachable = false)
        // Connect on Home: the old ring, by the user's own tap.
        assertTrue(phone.connectButton(reachable = true))
        assertFalse(phone.choices.isHeld(own))
        assertTrue(phone.mayReachByItself(), "back to normal")
        assertNull(phone.store.hold, "the stored hold is gone too")

        val second = Phone(flags = MemoryFlags(own))
        second.pick(other, reachable = false)
        second.pick(other, reachable = true)
        assertEquals(other, second.remembered, "the new ring is the remembered one")
        assertFalse(second.choices.isHeld(own) || second.choices.isHeld(other))
        assertTrue(second.automatic(), "and it is the one that reconnects by itself")
        assertEquals(other, second.opened.last())
    }

    @Test
    fun aCancelledPickAndAFailedPickOfTheSameRingHoldToo() {
        val cancelled = Phone(flags = MemoryFlags(own))
        cancelled.pick(other, reachable = true, cancelled = true)
        assertTrue(cancelled.choices.isHeld(own))
        assertFalse(cancelled.automatic())

        val same = Phone(flags = MemoryFlags(own))
        same.pick(own, reachable = false)
        assertTrue(same.choices.isHeld(own), "picking the remembered ring itself and failing: stay disconnected too")
        assertFalse(same.automatic())
    }

    @Test
    fun aFirstPickThatFailsHoldsNothing() {
        val phone = Phone()
        phone.pick(other, reachable = false)
        assertNull(phone.choices.hold)
        assertNull(phone.remembered)
        assertFalse(phone.automatic(), "no remembered ring: nothing to reach")
    }

    @Test
    fun reviewFix4AProcessKilledDuringAPickStillHoldsTheOldRing() {
        val phone = Phone(flags = MemoryFlags(own))
        phone.pick(other, reachable = true, killed = true)
        // While the pick runs, the old ring is held in the file only: the screens and the service do not show it held.
        assertTrue(phone.picking)
        assertEquals(own, phone.store.hold, "stored when the pick starts")
        assertFalse(phone.held)
        assertTrue(phone.serviceWanted(), "the service is not stopped by a pick under way")
        assertEquals(listOf(other), phone.opened, "the picked ring is not refused by the hold")
        // The process dies here (low memory, swiped away). The next start: the old ring does not connect by itself.
        val again = phone.restart()
        assertTrue(again.held)
        repeat(3) { assertFalse(again.automatic()) }
        assertTrue(again.opened.isEmpty())
        assertFalse(again.serviceWanted())
        // Connect is the user acting: back to normal.
        assertTrue(again.connectButton(reachable = true))
        assertNull(again.store.hold)
    }

    @Test
    fun reviewFix4KilledWhilePickingTheRememberedRingItselfHoldsNothing() {
        val phone = Phone(flags = MemoryFlags(own))
        phone.pick(own, reachable = true, killed = true)
        assertNull(phone.store.hold, "it is the ring the user asked for")
        val again = phone.restart()
        assertTrue(again.automatic(), "the next start connects the ring the user picked")
        assertEquals(listOf(own), again.opened)
    }

    @Test
    fun reviewFix4AFinishedPickLeavesNoHoldOrTheFailedOne() {
        val ok = Phone(flags = MemoryFlags(own))
        ok.pick(other, reachable = true)
        assertNull(ok.store.hold, "the pick-start hold is cleared on success")
        assertFalse(ok.picking)
        val failed = Phone(flags = MemoryFlags(own))
        failed.pick(other, reachable = false)
        assertEquals(own, failed.store.hold)
        assertTrue(failed.held)
    }

    @Test
    fun reviewFix3TheServiceStopsWhileHeldAndSaysWhy() {
        val phone = Phone(flags = MemoryFlags(own))
        assertTrue(phone.serviceWanted())
        phone.pick(other, reachable = false)
        assertFalse(phone.serviceWanted(), "held: no service that would say \"waiting for it\"")
        assertEquals(ChoiceTexts.HELD, phone.serviceNote())
        assertEquals("", phone.serviceNote(gestures = false, stay = false), "not wanted anyway: no note")
        // The boot receiver (unchanged) skips the start while the stored hold names the remembered ring.
        val boot = ReleasedRings(MemoryFlags(own, hold = phone.store.hold))
        assertTrue(boot.rememberedReleased)
        assertFalse(RingRelease.startAtBoot(gesturesEnabled = true, stayConnected = true, released = boot.rememberedReleased))
        assertFalse(ReleasedRings(MemoryFlags(own, hold = other)).rememberedReleased, "a hold of another ring: boot as before")
        assertFalse(ReleasedRings(MemoryFlags(own, hold = null)).rememberedReleased)
        // Connect brings it back.
        assertTrue(phone.connectButton(reachable = true))
        assertTrue(phone.serviceWanted())
        assertEquals("", phone.serviceNote())
    }

    @Test
    fun reviewFix3TheServiceRulesAndNoteOrder() {
        assertTrue(RingChoice.serviceWanted(gesturesEnabled = true, stayConnected = false, released = false, held = false))
        assertFalse(RingChoice.serviceWanted(gesturesEnabled = true, stayConnected = true, released = false, held = true))
        assertFalse(RingChoice.serviceWanted(gesturesEnabled = true, stayConnected = true, released = true, held = false))
        assertFalse(RingChoice.serviceWanted(gesturesEnabled = false, stayConnected = false, released = false, held = false))
        assertEquals(ChoiceTexts.SERVICE_OFF, RingChoice.serviceNote(wanted = true, released = true, neverHere = true, held = true))
        assertEquals(dev.ringlab.app.service.ReleaseTexts.SERVICE_OFF, RingChoice.serviceNote(wanted = true, released = true, neverHere = false, held = true))
        assertEquals(ChoiceTexts.HELD, RingChoice.serviceNote(wanted = true, released = false, neverHere = false, held = true))
        assertEquals("", RingChoice.serviceNote(wanted = true, released = false, neverHere = false, held = false))
        assertEquals("", RingChoice.serviceNote(wanted = false, released = true, neverHere = true, held = true))
    }

    @Test
    fun theHoldRules() {
        // The hold stored when a pick starts.
        assertEquals(own, RingChoice.holdDuringPick(other, own.lowercase()))
        assertNull(RingChoice.holdDuringPick(own.lowercase(), own), "picking the remembered ring itself holds nothing")
        assertNull(RingChoice.holdDuringPick(other, null))
        assertNull(RingChoice.refusal(emptySet(), RingChoice.holdDuringPick(other, own), other, "x"), "the picked ring still opens")
        assertNull(RingChoice.holdAfterPick(ok = true, remembered = own))
        assertEquals(own, RingChoice.holdAfterPick(ok = false, remembered = own.lowercase()))
        assertNull(RingChoice.holdAfterPick(ok = false, remembered = null))
        assertTrue(RingChoice.isHeld(own.lowercase(), own))
        assertFalse(RingChoice.isHeld(own, other))
        assertFalse(RingChoice.isHeld(null, own))
        assertFalse(RingChoice.isHeld(own, null))
        // The automatic gate: released, Cancel (in memory) and the hold each block it.
        assertTrue(RingChoice.mayReachByItself(released = false, userDisconnected = false, held = false))
        assertFalse(RingChoice.mayReachByItself(released = true, userDisconnected = false, held = false))
        assertFalse(RingChoice.mayReachByItself(released = false, userDisconnected = true, held = false))
        assertFalse(RingChoice.mayReachByItself(released = false, userDisconnected = false, held = true))
        // openRing's gate: the held ring is refused, another ring is not.
        assertEquals(ChoiceTexts.HELD, RingChoice.refusal(emptySet(), own, own.lowercase(), "x"))
        assertNull(RingChoice.refusal(emptySet(), own, other, "x"))
        assertNull(RingChoice.refusal(emptySet(), null, own, "x"))
    }

    @Test
    fun theReconnectLoopDoesNotReachTheOldRingAfterAFailedPick() = runTest {
        val phone = Phone(flags = MemoryFlags(own))
        phone.pick(other, reachable = false)
        phone.opened.clear()
        // The keep-connected loop's attempt (persistentAttempt): `if (connecting || !mayReachByItself()) return false`.
        val loop = ReconnectLoop(backgroundScope, attempt = { phone.automatic() }, awaitGone = {})
        loop.start()
        delay(3_600_000L) // an hour of retries
        assertTrue(loop.attempts > 0)
        assertTrue(phone.opened.isEmpty(), "no attempt opened any ring")
        loop.stop()
    }

    @Test
    fun theFailureWordsNameTheRingOnce() {
        val a = "AA:BB:CC:DD:E0:02"
        assertEquals(
            "Could not connect to Alex's R09 (Android GATT status 147).",
            ChoiceTexts.couldNotConnect("Alex's R09", a, "Could not connect to $a (Android GATT status 147)."),
        )
        assertEquals(
            "Could not connect to R09 (Android error 133, twice). Wake the ring.",
            ChoiceTexts.couldNotConnect("R09", a, "Could not connect to $a (Android error 133, twice). Wake the ring."),
        )
        assertEquals(
            "Could not connect to R09. Is it on the charger?",
            ChoiceTexts.couldNotConnect("R09", a, "Could not connect to $a. Is it on the charger?"),
        )
        assertEquals("Could not connect to R09. Error talking to x: boom", ChoiceTexts.couldNotConnect("R09", a, "Error talking to x: boom"))
        assertEquals("Could not connect to R09.", ChoiceTexts.couldNotConnect("R09", a, ""))
        // The note's title is the ring's name with the reason in brackets (StatusKinds frames it as an alert).
        val words = ChoiceTexts.couldNotConnect("Alex's R09", a, "Could not connect to $a (Android GATT status 147).")
        assertEquals(dev.ringlab.app.ui.StatusKind.ALERT, dev.ringlab.app.ui.StatusKinds.classify(words))
        assertEquals("Could not connect to Alex's R09 (Android GATT status 147)", dev.ringlab.app.ui.StatusKinds.title(words))
        assertEquals("R09_TEST · not connected", ChoiceTexts.notConnected("R09_TEST"))
    }

    @Test
    fun theConnectButtonSaysConnectWhileHeld() {
        val h = dev.ringlab.app.ui.home.HomeTexts
        assertEquals("Try again", h.connectLabel("Could not connect to X."))
        assertEquals("Connect", h.connectLabel("Could not connect to X.", held = true), "it connects the remembered ring, not X")
        assertEquals("Connect", h.connectLabel(""))
    }

    // ---------------------------------------------------------------- the name

    @Test
    fun theFreshNameComesFromTheBestCurrentSource() {
        // From a scan: the scan record's name wins.
        assertEquals("Alex's R09", RingChoice.freshName("Alex's R09", "COLMI Ring 2", "COLMI Ring 2"))
        // Direct / background connect: Android's device name, else the saved one.
        assertEquals("Alex's R09", RingChoice.freshName(null, "Alex's R09", "COLMI Ring 2"))
        assertEquals("COLMI Ring 2", RingChoice.freshName(null, null, "COLMI Ring 2"))
        assertEquals("COLMI Ring 2", RingChoice.freshName(" ", "", "COLMI Ring 2"), "blank names do not count")
        assertNull(RingChoice.freshName(null, null, null))
        // The name never decides the ring: the model guess for the picker still works with the new name.
        assertEquals("COLMI", dev.ringlab.app.ble.RingNames.modelFromName("Alex's R09"))
    }

    // ---------------------------------------------------------------- never connect on this phone

    @Test
    fun theNeverListIsPerRingAndIgnoresCase() {
        val never = RingChoice.neverUse(emptySet(), other.lowercase())
        assertEquals(setOf(other), never, "stored upper case")
        assertTrue(RingChoice.isNever(never, other))
        assertTrue(RingChoice.isNever(never, " ${other.lowercase()} "))
        assertFalse(RingChoice.isNever(never, own))
        assertFalse(RingChoice.isNever(never, null))
        assertFalse(RingChoice.pickable(never, other))
        assertTrue(RingChoice.pickable(never, own))
        assertEquals(emptySet(), RingChoice.allowAgain(never, other.lowercase()))
        assertEquals(setOf(other, third), RingChoice.normalise(listOf(" ${other.lowercase()}", third, "", null, "  ")))
    }

    @Test
    fun aNeverRingIsNeverOpenedByAnyPath() {
        val store = MemoryChoices(never = setOf(other))
        val phone = Phone(store, MemoryFlags(own))
        // Pick ring: refused before anything (the row is greyed too).
        phone.pick(other, reachable = true)
        assertEquals(ChoiceTexts.notUsed(other), phone.status)
        assertTrue(phone.opened.isEmpty())
        assertFalse(phone.choices.isHeld(own), "a refused tap is not a failed pick")
        // openRing's last gate refuses it whatever the caller.
        assertEquals(ChoiceTexts.notUsed("x"), RingChoice.refusal(setOf(other), null, other.lowercase(), "x"))
        // The user's own ring is not touched by the list.
        assertTrue(phone.automatic())
        assertEquals(listOf(own), phone.opened)
    }

    @Test
    fun aRememberedRingOnTheListCountsAsReleasedAndConnectRefusesIt() {
        val phone = Phone(MemoryChoices(never = setOf(own)), MemoryFlags(own))
        assertTrue(phone.rememberedReleased)
        assertFalse(phone.mayReachByItself())
        assertFalse(phone.automatic())
        assertFalse(phone.connectButton(reachable = true), "Connect does not take it off the list")
        assertEquals(ChoiceTexts.notUsed(own), phone.status)
        assertTrue(phone.opened.isEmpty())
        // The keep-connected service and the boot start see it as released.
        assertFalse(RingRelease.serviceWanted(gesturesEnabled = true, stayConnected = true, released = phone.rememberedReleased))
        // "Allow again" makes it a normal ring.
        phone.choices.setNever(RingChoice.allowAgain(phone.choices.never, own))
        assertTrue(phone.connectButton(reachable = true))
    }

    @Test
    fun theBootReceiverSkipsTheServiceForARememberedRingOnTheList() {
        val flags = MemoryFlags(remembered = own.lowercase(), never = setOf(" ${own.lowercase()}"))
        assertTrue(ReleasedRings(flags).rememberedReleased)
        assertFalse(RingRelease.startAtBoot(gesturesEnabled = true, stayConnected = true, released = ReleasedRings(flags).rememberedReleased))
        assertFalse(ReleasedRings(MemoryFlags(own, never = setOf(other))).rememberedReleased, "another ring on the list: boot as before")
        assertFalse(ReleasedRings(MemoryFlags(null, never = setOf(other))).rememberedReleased)
    }

    @Test
    fun theListAndTheHoldArePersistedAndReadAtStart() {
        val store = MemoryChoices()
        val first = RingChoices(store)
        assertTrue(first.setNever(setOf(other.lowercase())))
        assertFalse(first.setNever(setOf(other)), "an unchanged list is not written again")
        assertTrue(first.setHold(own.lowercase()))
        assertFalse(first.setHold(own))
        assertEquals(2, store.saves)
        assertEquals(setOf(other), store.never)
        assertEquals(own, store.hold)
        // A new process reads both.
        val next = RingChoices(store)
        assertTrue(next.isNever(other))
        assertTrue(next.isHeld(own))
        assertTrue(next.setHold(null))
        assertNull(store.hold)
        assertTrue(next.setNever(emptySet()))
        assertFalse(RingChoices(store).isNever(other))
    }

    @Test
    fun theOnChangeCallbackMirrorsBoth() {
        var seen: Pair<Set<String>, String?>? = null
        val choices = RingChoices(MemoryChoices()) { never, hold -> seen = never to hold }
        choices.setNever(setOf(other))
        assertEquals(setOf(other) to null, seen)
        choices.setHold(own)
        assertEquals(setOf(other) to own, seen)
    }

    // ---------------------------------------------------------------- the seeding format

    /**
     * An install is seeded by writing the app's prefs file (shared_prefs/ringlab.xml) over adb run-as while the
     * app is stopped. Android writes and reads that file in its map-XML form (XmlUtils.writeMapXml / readMapXml):
     * `<set name="...">` holding `<string>` items for a string set, `<string name="...">` for a string. This reads an
     * example file the way Android does and checks the app honours it.
     */
    private fun readMapXml(xml: String): Map<String, Any> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        val root = doc.documentElement
        assertEquals("map", root.tagName)
        val out = LinkedHashMap<String, Any>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val e = children.item(i) as? Element ?: continue
            val name = e.getAttribute("name")
            when (e.tagName) {
                "string" -> out[name] = e.textContent
                "set" -> {
                    val items = e.getElementsByTagName("string")
                    out[name] = (0 until items.length).map { items.item(it).textContent }.toSet()
                }
                else -> out[name] = e.getAttribute("value")
            }
        }
        return out
    }

    /** The hand-off's seed example (synthetic addresses), kept as a test resource. */
    private val example by lazy {
        requireNotNull(javaClass.getResourceAsStream("/never-connect-seed-example.xml")) { "never-connect-seed-example.xml is missing" }
            .use { it.readBytes().decodeToString() }
    }

    @Test
    fun aSeededPrefsFileIsHonoured() {
        val map = readMapXml(example)
        @Suppress("UNCHECKED_CAST")
        val seeded = map[RingChoice.PREF_NEVER] as Set<String>
        // The store reads exactly getStringSet(PREF_NEVER) from that file (pinned by RingChoiceWiringTest).
        val phone = Phone(MemoryChoices(never = seeded), MemoryFlags(map[RingRelease.PREF_LAST_ADDRESS] as String))
        assertEquals(own, phone.remembered)
        assertTrue(phone.choices.isNever(other))
        phone.pick(other, reachable = true)
        assertTrue(phone.opened.isEmpty(), "the seeded ring is never opened")
        assertTrue(phone.automatic(), "the owner's remembered ring is used as before")
        // The file, key and form to write when seeding.
        assertEquals("ringlab", RingChoice.PREFS)
        assertEquals("never_connect_rings", RingChoice.PREF_NEVER)
        assertTrue("<set name=\"never_connect_rings\">" in example)
    }

    @Test
    fun aHandWrittenSeedInLowerCaseOrWithSpacesIsHonouredToo() {
        val xml = """
            <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <map>
                <set name="never_connect_rings">
                    <string> ${other.lowercase()} </string>
                    <string>$third</string>
                </set>
            </map>
        """.trimIndent()
        @Suppress("UNCHECKED_CAST")
        val seeded = readMapXml(xml)[RingChoice.PREF_NEVER] as Set<String>
        val choices = RingChoices(MemoryChoices(never = seeded))
        assertEquals(setOf(other, third), choices.never)
        assertTrue(choices.isNever(other) && choices.isNever(third))
    }
}
