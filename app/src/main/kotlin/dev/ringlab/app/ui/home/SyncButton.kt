package dev.ringlab.app.ui.home

/** v0.10: what the sync button at the top right of Home and Rings shows. */
enum class SyncButtonKind { IDLE, SYNCING, DONE, FAILED, DISABLED }

/** The state of the sync button: its picture, whether a tap starts a sync, and the words read out for it. */
data class SyncButton(val kind: SyncButtonKind, val enabled: Boolean, val description: String)

/**
 * v0.10: the state of the header sync button. Pure.
 *
 * The button does exactly what "Sync now" did in v0.9 (RingController.sync, no new behaviour): v0.9 showed "Sync now"
 * only while a ring was connected and enabled it while the controller was not busy, so the button is enabled on the
 * same condition, `connected && !busy`. Its picture tells the state at a glance; the words say it for screen readers,
 * including why it is off.
 */
object SyncButtons {
    const val SYNC_NOW = "Sync now"
    const val SYNC_RUNNING = "Sync running"
    const val NO_RING = "Sync now: no ring connected"
    const val BUSY = "Sync now: the ring is busy"
    const val FAILED = "Sync now. The last sync failed"
    const val DONE = "Sync now. Synced today"
    /** v0.12: the remembered ring is released; the button stays grey until Connect. */
    const val RELEASED = "Sync now: ring released"

    /** True when a tap may start a sync: the v0.9 "Sync now" condition (shown when connected, enabled when not busy). */
    fun enabled(connected: Boolean, busy: Boolean): Boolean = connected && !busy

    fun of(connected: Boolean, syncing: Boolean, busy: Boolean, glyph: HomeTexts.SyncGlyph, released: Boolean = false): SyncButton {
        val enabled = enabled(connected, busy) && !released
        return when {
            syncing -> SyncButton(SyncButtonKind.SYNCING, enabled, SYNC_RUNNING)
            released -> SyncButton(SyncButtonKind.DISABLED, false, RELEASED)
            !connected -> SyncButton(SyncButtonKind.DISABLED, false, NO_RING)
            busy -> SyncButton(SyncButtonKind.DISABLED, false, BUSY)
            glyph == HomeTexts.SyncGlyph.FAILED -> SyncButton(SyncButtonKind.FAILED, enabled, FAILED)
            glyph == HomeTexts.SyncGlyph.SYNCED -> SyncButton(SyncButtonKind.DONE, enabled, DONE)
            else -> SyncButton(SyncButtonKind.IDLE, enabled, SYNC_NOW)
        }
    }
}
