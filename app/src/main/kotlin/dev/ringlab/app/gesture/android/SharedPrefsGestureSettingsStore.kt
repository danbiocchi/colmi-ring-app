package dev.ringlab.app.gesture.android

import android.content.Context
import dev.ringlab.app.gesture.GestureSettings
import dev.ringlab.app.gesture.GestureSettingsStore
import dev.ringlab.app.gesture.engine.GestureSettingsCodec

/**
 * Gesture settings in SharedPreferences `gestures`, key `v1`, as JSON.
 * The JSON is the same text that goes to settings_log. A
 * missing or broken value gives the defaults (gestures off).
 */
class SharedPrefsGestureSettingsStore(context: Context) : GestureSettingsStore {
    companion object {
        const val PREFS = "gestures"
        const val KEY = "v1"
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun load(): GestureSettings = GestureSettingsCodec.decode(prefs.getString(KEY, null))

    override fun save(s: GestureSettings) {
        prefs.edit().putString(KEY, GestureSettingsCodec.encode(s)).apply()
    }
}
