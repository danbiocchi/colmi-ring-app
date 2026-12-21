package dev.ringlab.app.service

import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.app.data.RingExtraStore
import dev.ringlab.app.gesture.GestureEventSink

/**
 * [GestureEventSink] over [RingExtraStore].
 *
 * - [record]: a gesture_events row; a row without a device id gets the current one
 *   (it stays null while no ring is known; the column is nullable).
 * - [settingsChanged]: a settings_log row (kind `app_gestures`, action `write`). Its
 *   device_id is NOT NULL, so while no ring is known the newest JSON is kept and written
 *   by [deviceKnown] at the next connect.
 *
 * [io] runs the store write off the main thread in the app (inline in tests). A failing
 * write is reported through [onError] and never reaches the engine.
 */
class GestureEventSinkImpl(
    private val extra: RingExtraStore,
    private val deviceId: () -> Long?,
    private val nowUtc: () -> String,
    private val io: (() -> Unit) -> Unit = { it() },
    private val onError: (String) -> Unit = {},
) : GestureEventSink {
    companion object {
        const val SETTINGS_KIND = "app_gestures"
    }

    /** The newest settings JSON not yet written because no device was known. */
    var pendingSettings: String? = null
        private set

    override fun record(row: GestureEventRow) {
        val withDevice = if (row.deviceId == null) row.copy(deviceId = deviceId()) else row
        io { safely("gesture event") { extra.addGestureEvent(withDevice) } }
    }

    override fun settingsChanged(json: String) {
        val id = deviceId()
        if (id == null) {
            pendingSettings = json
            return
        }
        pendingSettings = null
        write(id, json)
    }

    /** A ring is connected (its device id is known): write the settings change kept meanwhile. */
    fun deviceKnown(id: Long) {
        val json = pendingSettings ?: return
        pendingSettings = null
        write(id, json)
    }

    private fun write(id: Long, json: String) {
        val t = nowUtc()
        io { safely("gesture settings") { extra.logSettingSnapshot(id, t, SETTINGS_KIND, "write", json, null) } }
    }

    private inline fun safely(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            onError("could not store the $what: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
