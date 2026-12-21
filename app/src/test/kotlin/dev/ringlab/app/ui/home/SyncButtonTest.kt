package dev.ringlab.app.ui.home

import dev.ringlab.app.ui.SourceTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** v0.10: the sync button at the top right of Home and Rings, where it is obvious. */
class SyncButtonTest {
    private val base = "app/src/main/kotlin/dev/ringlab/app"
    private val idle = HomeTexts.SyncGlyph.STALE

    @Test
    fun connectedAndFreeTheButtonIsOnAndSaysSyncNow() {
        val b = SyncButtons.of(connected = true, syncing = false, busy = false, glyph = idle)
        assertEquals(SyncButtonKind.IDLE, b.kind)
        assertTrue(b.enabled)
        assertEquals("Sync now", b.description)
    }

    @Test
    fun noRingConnectedTheButtonIsOffAndSaysWhy() {
        for (glyph in HomeTexts.SyncGlyph.entries.filter { it != HomeTexts.SyncGlyph.SYNCING }) {
            val b = SyncButtons.of(connected = false, syncing = false, busy = false, glyph = glyph)
            assertEquals(SyncButtonKind.DISABLED, b.kind, "$glyph")
            assertFalse(b.enabled)
            assertEquals("Sync now: no ring connected", b.description)
        }
        val busy = SyncButtons.of(connected = true, syncing = false, busy = true, glyph = idle)
        assertEquals(SyncButtonKind.DISABLED, busy.kind)
        assertFalse(busy.enabled)
        assertEquals("Sync now: the ring is busy", busy.description)
    }

    @Test
    fun releasedTheButtonIsGreyAndSaysTheRingIsReleased() {
        // v0.12: released (the link may still be closing, or not up at all): grey, off, and the reason read out.
        for (connected in listOf(false, true)) for (glyph in HomeTexts.SyncGlyph.entries.filter { it != HomeTexts.SyncGlyph.SYNCING }) {
            val b = SyncButtons.of(connected = connected, syncing = false, busy = false, glyph = glyph, released = true)
            assertEquals(SyncButtonKind.DISABLED, b.kind)
            assertFalse(b.enabled)
            assertEquals("Sync now: ring released", b.description)
        }
        // A sync that runs at the moment of the release still shows as running until the link closes; it cannot be tapped.
        val ending = SyncButtons.of(connected = true, syncing = true, busy = true, glyph = HomeTexts.SyncGlyph.SYNCING, released = true)
        assertEquals(SyncButtonKind.SYNCING, ending.kind)
        assertFalse(ending.enabled)
    }

    @Test
    fun theReleasedCardLeadsHomeOnlyWhileReleasedAndNotConnected() {
        assertTrue(HomeTexts.releasedCard(released = true, connected = false, connecting = false, gateUp = false))
        assertFalse(HomeTexts.releasedCard(released = false, connected = false, connecting = false, gateUp = false))
        assertFalse(HomeTexts.releasedCard(released = true, connected = true, connecting = false, gateUp = false))
        assertFalse(HomeTexts.releasedCard(released = true, connected = false, connecting = true, gateUp = false))
        assertFalse(HomeTexts.releasedCard(released = true, connected = false, connecting = false, gateUp = true))
        assertEquals("Released", dev.ringlab.app.ui.rings.RingsModel.connectionWord(false, false, released = true))
        assertEquals("Connected", dev.ringlab.app.ui.rings.RingsModel.connectionWord(true, false, released = true))
        assertEquals("Not connected", dev.ringlab.app.ui.rings.RingsModel.connectionWord(false, false))
    }

    @Test
    fun aRunningSyncTurnsTheArrowsAndCannotBeStartedTwice() {
        val b = SyncButtons.of(connected = true, syncing = true, busy = true, glyph = HomeTexts.SyncGlyph.SYNCING)
        assertEquals(SyncButtonKind.SYNCING, b.kind)
        assertFalse(b.enabled)
        assertEquals("Sync running", b.description)
    }

    @Test
    fun aFailedSyncShowsTheWarnMarkAndCanBeTriedAgain() {
        val glyph = HomeTexts.syncGlyph(null, syncing = false, note = "Sync failed: the ring stopped answering.")
        assertEquals(HomeTexts.SyncGlyph.FAILED, glyph)
        val b = SyncButtons.of(connected = true, syncing = false, busy = false, glyph = glyph)
        assertEquals(SyncButtonKind.FAILED, b.kind)
        assertTrue(b.enabled)
        assertEquals("Sync now. The last sync failed", b.description)
    }

    @Test
    fun syncedTodayShowsTheCheck() {
        val sync = SyncCard("Synced 09:12", null, syncedToday = true, neverSynced = false)
        val b = SyncButtons.of(true, false, false, HomeTexts.syncGlyph(sync, syncing = false, note = ""))
        assertEquals(SyncButtonKind.DONE, b.kind)
        assertTrue(b.enabled)
    }

    @Test
    fun theButtonIsOnExactlyWhenV09sSyncNowWas() {
        // v0.9: `if (c.connected) TextLink("Sync now", onClick = { c.sync() }, enabled = !c.busy)`.
        for (connected in listOf(true, false)) for (busy in listOf(true, false)) for (syncing in listOf(true, false)) {
            for (glyph in HomeTexts.SyncGlyph.entries) {
                val v09 = connected && !busy
                assertEquals(v09, SyncButtons.of(connected, syncing, busy, glyph).enabled, "connected=$connected busy=$busy syncing=$syncing $glyph")
            }
        }
    }

    @Test
    fun homeAndRingsCallTheSameActionAsSyncNow() {
        // The one sync action of the app's Home is RingController.sync (no new behaviour): the header buttons call it
        // and nothing else, and Home has no second sync control left.
        val home = SourceTree.file("$base/screens/home/HomeScreen.kt").readText()
        val rings = SourceTree.file("$base/screens/rings/RingsScreen.kt").readText()
        for ((name, text) in listOf("Home" to home, "Rings" to rings)) {
            val at = text.indexOf("SyncIconButton(")
            assertTrue(at >= 0, "$name has the sync button")
            val call = text.substring(at, text.indexOf("onClick = { c.sync() }", at) + "onClick = { c.sync() }".length)
            assertTrue("SyncButtons.of(c.connected, c.syncing, c.busy," in call, "$name: the state comes from the controller")
            assertEquals(1, Regex("""\bc\.sync\(\)""").findAll(text).count(), "$name calls sync once")
        }
        assertFalse("TextLink(\"Sync now\"" in home, "the old link is replaced by the header button")
        // The button draws the state and passes the tap on unchanged.
        val button = SourceTree.file("$base/design/components/Connection.kt").readText()
        assertTrue(".clickable(enabled = on, role = Role.Button, onClickLabel = state.description, onClick = onClick)" in button)
    }
}
