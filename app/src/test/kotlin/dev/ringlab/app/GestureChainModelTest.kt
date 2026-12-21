package dev.ringlab.app

import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.app.design.ChainLinkState
import dev.ringlab.app.design.ChainNodeState
import dev.ringlab.app.gesture.Engine
import dev.ringlab.app.gesture.GestureSettings
import dev.ringlab.app.gesture.QuietHours
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.gesture.engine.ActionIds
import dev.ringlab.app.gesture.engine.GestureFaults
import dev.ringlab.app.gesture.engine.GesturePhase
import dev.ringlab.app.gesture.engine.GestureUiState
import dev.ringlab.app.gesture.engine.Resolver
import dev.ringlab.app.gesture.engine.TapModes
import dev.ringlab.app.gesture.ui.GestureChainIcon
import dev.ringlab.app.gesture.ui.GestureChainModel
import dev.ringlab.app.gesture.ui.GestureChainState
import dev.ringlab.app.gesture.ui.GestureEventText
import dev.ringlab.app.gesture.ui.GestureRequirementText
import dev.ringlab.app.gesture.ui.statusLine
import dev.ringlab.app.ui.Said.said
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The status hero follows the engine state, the chain shows
 * where it breaks, and a tap is never shown as working when the engine does not say so. Texts pass the claims lint.
 */
class GestureChainModelTest {
    private val on = GestureSettings(enabled = true)
    private val label = "Skip to next song"

    private fun ui(
        phase: String,
        armedMode: Int? = null,
        faults: Set<String> = emptySet(),
        unmet: Set<Requirement> = emptySet(),
    ) = GestureUiState(phase, armedMode, null, 0, null, faults, unmet)

    private fun chain(u: GestureUiState, s: GestureSettings = on, ring: String? = "R09", action: String? = label) =
        GestureChainModel.build(u, s, ring, action).also { c ->
            said(c.word)
            said(c.sentence)
            said(c.engineLine)
            c.nodes.forEach { said(it.label); said(it.sub) }
            assertEquals(3, c.nodes.size)
            assertEquals(2, c.links.size)
            assertEquals(listOf("Ring", "Phone", "Action"), c.nodes.map { it.label })
            assertEquals(statusLine(u, s), c.engineLine, "the engine's own line is passed on unchanged")
        }

    private fun states(c: dev.ringlab.app.gesture.ui.GestureChain) = c.nodes.map { it.state }

    @Test
    fun everyStateHasItsWord() {
        assertEquals(
            listOf("Off", "Needs setup", "Waiting for ring", "Setting up", "Armed", "Not armed", "Paused", "Not supported on this ring"),
            GestureChainState.entries.map { said(it.word) },
        )
    }

    @Test
    fun offIsNeitherBrokenNorArmed() {
        val c = chain(ui(GesturePhase.OFF), GestureSettings(enabled = false))
        assertEquals(GestureChainState.OFF, c.state)
        assertEquals("Off", c.word)
        assertEquals(GestureChainIcon.OFF, c.icon)
        assertEquals("Gestures are switched off. RingLab does nothing when you tap the ring.", c.sentence)
        assertEquals(List(3) { ChainNodeState.WAITING }, states(c))
        assertEquals(listOf(ChainLinkState.DOTTED, ChainLinkState.DOTTED), c.links)
        assertEquals(listOf("R09", "gestures off", label), c.nodes.map { it.sub })
        assertEquals("no ring yet", chain(ui(GesturePhase.OFF), GestureSettings(enabled = false), ring = null).nodes[0].sub)
    }

    @Test
    fun needsSetupNamesTheBlockingItemsAndBreaksAtThePhone() {
        val c = chain(ui(GesturePhase.NEEDS_SETUP, unmet = setOf(Requirement.ACCESSIBILITY, Requirement.BLUETOOTH, Requirement.NOTIFICATIONS)))
        assertEquals(GestureChainState.NEEDS_SETUP, c.state)
        assertEquals("Needs setup", c.word)
        assertEquals(GestureChainIcon.ERROR, c.icon)
        // notifications never block the engine: they are in the checklist, not in this count
        assertEquals("2 things missing on this phone: Bluetooth permission, Accessibility service. A tap does nothing until then.", c.sentence)
        assertEquals(ChainNodeState.BROKEN, c.nodes[1].state)
        assertEquals("2 things missing", c.nodes[1].sub)
        assertEquals(ChainNodeState.BROKEN, c.nodes[2].state)
        assertEquals("cannot fire", c.nodes[2].sub)
        assertEquals(listOf(ChainLinkState.DASHED, ChainLinkState.DASHED), c.links)

        val one = chain(ui(GesturePhase.NEEDS_SETUP, unmet = setOf(Requirement.SERVICE)))
        assertEquals("1 thing missing on this phone: background connection. A tap does nothing until then.", one.sentence)
        assertEquals("1 thing missing", one.nodes[1].sub)

        val unknown = chain(ui(GesturePhase.NEEDS_SETUP))
        assertEquals("Something is missing on this phone. See \"Needed on this phone\" below.", unknown.sentence)
        assertEquals(ChainNodeState.BROKEN, unknown.nodes[1].state)
    }

    @Test
    fun waitingForTheRingBreaksAtTheRing() {
        val c = chain(ui(GesturePhase.WAIT_LINK))
        assertEquals(GestureChainState.WAITING_FOR_RING, c.state)
        assertEquals("Waiting for ring", c.word)
        assertEquals(GestureChainIcon.WAIT, c.icon)
        assertEquals(listOf(ChainNodeState.BROKEN, ChainNodeState.OK, ChainNodeState.WAITING), states(c))
        assertEquals("R09 · not connected", c.nodes[0].sub)
        assertEquals(listOf(ChainLinkState.DASHED, ChainLinkState.DOTTED), c.links)
        assertEquals("not connected", chain(ui(GesturePhase.WAIT_LINK), ring = " ").nodes[0].sub)
    }

    @Test
    fun settingUpAndTheRingThatDoesNotAnswer() {
        val c = chain(ui(GesturePhase.VERIFY))
        assertEquals(GestureChainState.SETTING_UP, c.state)
        assertEquals("Setting up", c.word)
        assertEquals(GestureChainIcon.WAIT, c.icon)
        assertEquals(listOf(ChainNodeState.WAITING, ChainNodeState.OK, ChainNodeState.WAITING), states(c))
        assertEquals(listOf(ChainLinkState.DOTTED, ChainLinkState.DOTTED), c.links)

        val fault = chain(ui(GesturePhase.VERIFY, faults = setOf(GestureFaults.FAULT_RING)))
        assertEquals(GestureChainState.SETTING_UP, fault.state)
        assertEquals(GestureChainIcon.ERROR, fault.icon)
        assertEquals(ChainNodeState.BROKEN, fault.nodes[0].state)
        assertEquals("R09 · did not answer", fault.nodes[0].sub)
        assertEquals(ChainLinkState.DASHED, fault.links[0])
        assertTrue("did not answer" in fault.sentence)
    }

    @Test
    fun armedSaysWhatATapDoesWithTheRealLabel() {
        val c = chain(ui(GesturePhase.ARMED, armedMode = TapModes.APP_10))
        assertEquals(GestureChainState.ARMED, c.state)
        assertEquals("Armed", c.word)
        assertEquals(GestureChainIcon.CHECK, c.icon)
        assertEquals("A tap on R09 does: Skip to next song.", c.sentence)
        assertEquals("Armed (mode 10)", c.engineLine)
        assertEquals(List(3) { ChainNodeState.OK }, states(c))
        assertEquals(listOf("R09 · taps on", "ready", label), c.nodes.map { it.sub })
        assertEquals(listOf(ChainLinkState.SOLID, ChainLinkState.SOLID), c.links)

        assertEquals("A tap on the ring does: Skip to next song.", chain(ui(GesturePhase.ARMED, armedMode = TapModes.APP_7), ring = null).sentence)
        assertEquals("taps on", chain(ui(GesturePhase.ARMED, armedMode = TapModes.APP_7), ring = null).nodes[0].sub)
    }

    @Test
    fun armedVariants() {
        val charging = chain(ui(GesturePhase.ARMED, armedMode = TapModes.APP_10, faults = setOf(GestureFaults.CHARGING)))
        assertEquals("A tap on R09 does: Skip to next song. The ring is charging.", charging.sentence)
        assertEquals("Armed (mode 10) · Charging", charging.engineLine)

        // a soft item is open: still armed, and the phone node says there is something to check
        val soft = chain(ui(GesturePhase.ARMED, armedMode = TapModes.APP_10, unmet = setOf(Requirement.BATTERY_UNRESTRICTED)))
        assertEquals(GestureChainState.ARMED, soft.state)
        assertEquals(ChainNodeState.OK, soft.nodes[1].state)
        assertEquals("ready · 1 thing to check", soft.nodes[1].sub)

        val camera = chain(ui(GesturePhase.ARMED, armedMode = TapModes.HID_VOLUME_DOWN), action = "Take photo (my camera app)")
        assertEquals("A tap on R09 presses the camera shutter: the ring sends Volume Down itself.", camera.sentence)
        assertEquals("camera shutter", camera.nodes[2].sub)
        assertEquals("Armed (camera shutter, mode 5)", camera.engineLine)

        val ringOnly = chain(ui(GesturePhase.ARMED, armedMode = TapModes.HID_NEXT), on.copy(engine = Engine.RING_ONLY))
        assertEquals("A tap on R09 does: Skip to next song. The ring sends the key itself.", ringOnly.sentence)
        assertEquals("Armed (ring only, mode 1)", ringOnly.engineLine)

        // armed without a bound action: the chain breaks at the action, it is not drawn as working
        val unbound = chain(ui(GesturePhase.ARMED, armedMode = TapModes.APP_10), action = null)
        assertEquals("A tap on R09 reaches the phone, but no action is set.", unbound.sentence)
        assertEquals(ChainNodeState.BROKEN, unbound.nodes[2].state)
        assertEquals("no action set", unbound.nodes[2].sub)
        assertEquals(ChainLinkState.DASHED, unbound.links[1])
    }

    @Test
    fun armedPhaseWithTheTapModeOffIsNotArmed() {
        val c = chain(ui(GesturePhase.ARMED, armedMode = TapModes.OFF))
        assertEquals(GestureChainState.NOT_ARMED, c.state)
        assertEquals("Not armed", c.word)
        assertEquals(GestureChainIcon.ERROR, c.icon)
        assertEquals(listOf(ChainNodeState.BROKEN, ChainNodeState.OK, ChainNodeState.BROKEN), states(c))
        assertEquals("R09 · taps off", c.nodes[0].sub)
        assertEquals(listOf(ChainLinkState.DASHED, ChainLinkState.DASHED), c.links)
        assertEquals("Not armed", c.engineLine)

        val ringOnly = chain(ui(GesturePhase.ARMED, armedMode = TapModes.OFF, faults = setOf(GestureFaults.RING_ONLY_UNSUPPORTED)), on.copy(engine = Engine.RING_ONLY))
        assertEquals(GestureChainState.NOT_ARMED, ringOnly.state)
        assertEquals("Ring only cannot do this action. Pick another action, or the App engine under Advanced.", ringOnly.sentence)
        assertEquals("Ring only: this action is not supported", ringOnly.engineLine)
    }

    @Test
    fun pausedForQuietHoursKeepsTheRingAndDotsTheRest() {
        val s = on.copy(quietHours = QuietHours(22 * 60, 7 * 60))
        val c = chain(ui(GesturePhase.PAUSED, armedMode = TapModes.APP_10), s)
        assertEquals(GestureChainState.PAUSED, c.state)
        assertEquals("Paused", c.word)
        assertEquals(GestureChainIcon.PAUSE, c.icon)
        assertEquals("Quiet hours until 07:00. Taps are ignored.", c.sentence)
        assertEquals("Paused (quiet hours)", c.engineLine)
        assertEquals(listOf(ChainNodeState.OK, ChainNodeState.WAITING, ChainNodeState.WAITING), states(c))
        assertEquals(listOf("R09 · connected", "quiet hours to 07:00", "waiting"), c.nodes.map { it.sub })
        assertEquals(listOf(ChainLinkState.SOLID, ChainLinkState.DOTTED), c.links)
        assertEquals("Paused. Taps are ignored.", chain(ui(GesturePhase.PAUSED)).sentence)
    }

    @Test
    fun anUnsupportedRingIsNeverShownAsPaused() {
        val c = chain(ui(GesturePhase.PAUSED, faults = setOf(GestureFaults.UNSUPPORTED_RING)), ring = "R12")
        assertEquals(GestureChainState.UNSUPPORTED_RING, c.state)
        assertEquals("Not supported on this ring", c.word)
        assertEquals(GestureChainIcon.BLOCK, c.icon)
        assertEquals("Gestures support only the R09 (RT09CR2) for now. A tap on this ring does nothing in RingLab.", c.sentence)
        assertEquals("Not armed: gestures support only the R09 (RT09CR2) for now", c.engineLine)
        assertEquals(listOf(ChainNodeState.BROKEN, ChainNodeState.WAITING, ChainNodeState.BROKEN), states(c))
        assertEquals("R12 · not supported", c.nodes[0].sub)
        assertEquals(listOf(ChainLinkState.DASHED, ChainLinkState.DASHED), c.links)
    }

    @Test
    fun onlyTheArmedStateDrawsAnUnbrokenChain() {
        val all = listOf(
            ui(GesturePhase.OFF), ui(GesturePhase.NEEDS_SETUP, unmet = setOf(Requirement.BLUETOOTH)), ui(GesturePhase.WAIT_LINK),
            ui(GesturePhase.VERIFY), ui(GesturePhase.VERIFY, faults = setOf(GestureFaults.FAULT_RING)),
            ui(GesturePhase.PAUSED), ui(GesturePhase.PAUSED, faults = setOf(GestureFaults.UNSUPPORTED_RING)),
            ui(GesturePhase.ARMED, armedMode = TapModes.OFF), ui("SOMETHING_NEW"),
            ui(GesturePhase.ARMED, armedMode = TapModes.APP_10), ui(GesturePhase.ARMED, armedMode = TapModes.HID_PLAY_PAUSE),
        )
        for (u in all) {
            val c = chain(u)
            val whole = c.links.all { it == ChainLinkState.SOLID } && c.nodes.all { it.state == ChainNodeState.OK }
            assertEquals(c.state == GestureChainState.ARMED, whole, "${u.phase} mode ${u.armedMode} ${u.faults}")
            assertEquals(c.state == GestureChainState.ARMED, c.icon == GestureChainIcon.CHECK, u.phase)
        }
        // a phase this screen does not know is never armed
        assertEquals(GestureChainState.SETTING_UP, chain(ui("SOMETHING_NEW")).state)
        assertEquals(GestureChainState.OFF, chain(ui("SOMETHING_NEW"), GestureSettings(enabled = false)).state)
    }

    @Test
    fun clockWrapsAroundTheDay() {
        assertEquals("00:00", GestureChainModel.clock(0))
        assertEquals("07:30", GestureChainModel.clock(450))
        assertEquals("23:30", GestureChainModel.clock(-30))
        assertEquals("00:30", GestureChainModel.clock(1470))
    }

    @Test
    fun requirementTextsAndButtons() {
        for (r in Requirement.entries) {
            said(GestureRequirementText.title(r))
            said(GestureRequirementText.short(r))
            said(GestureRequirementText.detail(r))
        }
        assertFalse(Requirement.SCREEN_ON_UNLOCKED in GestureRequirementText.ORDER, "a condition of the moment, not a setup step")
        assertEquals(Requirement.entries.toSet() - Requirement.SCREEN_ON_UNLOCKED, GestureRequirementText.ORDER.toSet())
        assertEquals("Fix", GestureRequirementText.action(Requirement.BATTERY_UNRESTRICTED))
        assertEquals("Fix", GestureRequirementText.action(Requirement.BLUETOOTH))
        assertEquals("Turn on", GestureRequirementText.action(Requirement.ACCESSIBILITY))
        assertEquals("Pair once", GestureRequirementText.action(Requirement.BOND_HID))
        assertNull(GestureRequirementText.action(Requirement.SERVICE), "the background connection starts by itself")
        // the accent button only where the engine cannot run without the item
        for (r in GestureRequirementText.ORDER) assertEquals(r !in Resolver.SOFT, GestureRequirementText.primary(r), r.name)
    }

    @Test
    fun checklistRowsMissingFirstThenTheMetRelevantOnes() {
        val relevant = setOf(Requirement.BLUETOOTH, Requirement.NOTIFICATIONS, Requirement.BATTERY_UNRESTRICTED, Requirement.SERVICE, Requirement.ACCESSIBILITY)
        val rows = GestureRequirementText.rows(setOf(Requirement.ACCESSIBILITY, Requirement.BATTERY_UNRESTRICTED), relevant)
        assertEquals(
            listOf(
                Requirement.BATTERY_UNRESTRICTED to false, Requirement.ACCESSIBILITY to false,
                Requirement.BLUETOOTH to true, Requirement.NOTIFICATIONS to true, Requirement.SERVICE to true,
            ),
            rows,
        )
        // an item that is not relevant to the settings is not listed as met
        assertFalse(rows.any { it.first == Requirement.CAMERA_PERMISSION })
        assertEquals(emptyList(), GestureRequirementText.rows(emptySet(), emptySet()))
    }

    private fun row(kind: String, gesture: String?, action: String?, result: String, t: String = "2026-12-11T08:02:13.000000Z") =
        GestureEventRow(null, t, kind, null, gesture, null, action, "app10", result, null)

    private val labels: (String) -> String? = { id -> if (id == ActionIds.MEDIA_NEXT) label else null }

    @Test
    fun recentTapsInWords() {
        fun text(r: GestureEventRow) = GestureEventText.text(r, labels)?.also { said(it.first) }
        assertEquals("tap → Skip to next song" to false, text(row("tap", "single", ActionIds.MEDIA_NEXT, "ok")))
        assertEquals("double tap → Skip to next song" to false, text(row("tap", "double", ActionIds.MEDIA_NEXT, "ok")))
        assertEquals("shake → some.action" to false, text(row("shake", "shake", "some.action", "ok")))
        assertEquals("tap ignored · quiet hours" to true, text(row("tap", "single", null, "skipped:quiet")))
        assertEquals("tap ignored · walking" to true, text(row("tap", "single", null, "skipped:walking")))
        assertEquals("tap ignored · screen off" to true, text(row("tap", "single", null, "skipped:screen_off")))
        assertEquals("tap ignored · no action set" to true, text(row("tap", "single", null, "skipped:unbound")))
        assertEquals("tap ignored · too soon after the last one" to true, text(row("tap", "single", ActionIds.MEDIA_NEXT, "skipped:rate_limit")))
        assertEquals("tap ignored · phone locked" to true, text(row("tap", "single", ActionIds.FEED_NEXT, "skipped:locked")))
        assertEquals("shake ignored · shake is off" to true, text(row("shake", "shake", null, "skipped:shake_off")))
        assertEquals("tap ignored · not camera app" to true, text(row("tap", "single", null, "skipped:not_camera_app")))
        assertEquals("tap · the ring sent the key itself" to true, text(row("tap", "single", null, "skipped:ring_only")))
        assertEquals("tap → Skip to next song · failed: media key" to false, text(row("tap", "single", ActionIds.MEDIA_NEXT, "failed:media_key")))
        // system notes and unknown pushes are not taps: they stay in the full event log
        assertNull(text(row("system", null, null, "note:armed_app10_link")))
        assertNull(text(row("other", null, null, "note:subtype_3_arg_0")))
        said(GestureEventText.EMPTY)
    }

    @Test
    fun recentTapsTimesAreLocalAndOnlyTapsAreListed() {
        val zone = ZoneId.of("Europe/Berlin")
        val now = LocalDateTime.of(2026, 12, 11, 10, 0)
        assertEquals("09:02", GestureEventText.time("2026-12-11T08:02:13.000000Z", zone, now))
        assertEquals("Thu 23:14", GestureEventText.time("2026-12-10T22:14:00Z", zone, now))
        assertEquals("not a time", GestureEventText.time("not a time", zone, now))

        val events = listOf(
            row("tap", "single", ActionIds.MEDIA_NEXT, "ok"),
            row("system", null, null, "note:armed_app10_link"),
            row("tap", "single", null, "skipped:walking", t = "2026-12-11T07:47:00Z"),
            row("tap", "single", null, "skipped:quiet", t = "2026-12-10T22:14:00Z"),
        )
        val rows = GestureEventText.rows(events, zone, now, label = labels)
        assertEquals(listOf("09:02", "08:47", "Thu 23:14"), rows.map { it.time })
        assertEquals(listOf("tap → Skip to next song", "tap ignored · walking", "tap ignored · quiet hours"), rows.map { it.text })
        assertEquals(listOf(false, true, true), rows.map { it.quiet })
        assertEquals(2, GestureEventText.rows(events, zone, now, limit = 2, label = labels).size)
        assertEquals(emptyList(), GestureEventText.rows(emptyList(), zone, now, label = labels))
    }
}
