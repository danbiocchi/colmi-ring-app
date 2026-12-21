package dev.ringlab.app.settings

import android.content.Context
import dev.ringlab.app.sync.DesiredRingSettings
import dev.ringlab.core.Goals
import dev.ringlab.core.Profile

/**
 * The app's own settings, in SharedPreferences `ringlab_settings`:
 *  - [stayConnected]: keep the ring connected in the background (off by default;
 *    the service also runs whenever gestures are enabled);
 *  - [desired]: the settings the ring should hold; null = the user never chose
 *    anything, so a sync writes nothing;
 *  - [useFastLinkForFullSync]: `c3 01` during a FULL sync (off by default).
 */
class AppSettings(context: Context) {
    companion object {
        const val PREFS = "ringlab_settings"
        private const val KEY_STAY = "stay_connected"
        private const val KEY_FAST = "fast_link_full_sync"
        private const val KEY_DESIRED = "desired_v1"
        private const val KEY_REMINDER_DAY = "reminder_shown_day"
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var stayConnected: Boolean
        get() = prefs.getBoolean(KEY_STAY, false)
        set(value) = prefs.edit().putBoolean(KEY_STAY, value).apply()

    var useFastLinkForFullSync: Boolean
        get() = prefs.getBoolean(KEY_FAST, false)
        set(value) = prefs.edit().putBoolean(KEY_FAST, value).apply()

    /**
     * The desired ring settings of the ring at [address], kept PER RING:
     * a state confirmed for one ring is never written to another. The old global value
     * (`desired_v1`, one ring only so far) becomes the value of the first ring asked for.
     */
    fun desiredFor(address: String?): DesiredRingSettings? {
        if (address.isNullOrBlank()) return null
        val key = desiredKey(address)
        prefs.getString(key, null)?.let { return DesiredSettingsCodec.decode(it) }
        val legacy = prefs.getString(KEY_DESIRED, null) ?: return null
        prefs.edit().putString(key, legacy).remove(KEY_DESIRED).apply()
        return DesiredSettingsCodec.decode(legacy)
    }

    fun setDesired(address: String?, value: DesiredRingSettings?) {
        if (address.isNullOrBlank()) return
        prefs.edit().apply {
            if (value == null) remove(desiredKey(address)) else putString(desiredKey(address), DesiredSettingsCodec.encode(value))
        }.apply()
    }

    private fun desiredKey(address: String) = KEY_DESIRED + "_" + address.uppercase()

    /** The local date ("2026-12-04") the 20:00 reminder was last shown on, so it is shown once a day. */
    var reminderShownDay: String?
        get() = prefs.getString(KEY_REMINDER_DAY, null)
        set(value) = prefs.edit().putString(KEY_REMINDER_DAY, value).apply()
}

/**
 * [DesiredRingSettings] as one `key=value;key=value` line. Pure (no org.json, so it runs
 * in JVM tests). A missing or broken value decodes to null: nothing is written to the ring.
 * Goals and profile are only present when the user entered them.
 */
object DesiredSettingsCodec {
    fun encode(d: DesiredRingSettings): String {
        val parts = mutableListOf(
            "hr=${d.hrEnabled}", "hri=${d.hrInterval}", "spo2=${d.spo2}", "stress=${d.stress}",
            "hrv=${d.hrv}", "temp=${d.temperature}",
        )
        d.goals?.let { g ->
            parts += "goals=${g.steps},${g.calories},${g.distanceM},${g.sportMinutes},${g.sleepMinutes}"
        }
        d.profile?.let { p ->
            parts += "profile=${p.timeFormat},${p.units},${p.sex},${p.age},${p.heightCm},${p.weightKg}"
        }
        return parts.joinToString(";")
    }

    fun decode(text: String?): DesiredRingSettings? {
        if (text.isNullOrBlank()) return null
        return try {
            val map = text.split(';').filter { it.contains('=') }.associate {
                val i = it.indexOf('=')
                it.substring(0, i) to it.substring(i + 1)
            }
            fun bool(key: String): Boolean = when (map.getValue(key)) {
                "true" -> true
                "false" -> false
                else -> throw IllegalArgumentException(key)
            }
            fun ints(key: String, n: Int): List<Int>? =
                map[key]?.split(',')?.map { it.trim().toInt() }?.also { require(it.size == n) { key } }
            val goals = ints("goals", 5)?.let { Goals(it[0], it[1], it[2], it[3], it[4], "") }
            val profile = ints("profile", 6)?.let { Profile(it[0], it[1], it[2], it[3], it[4], it[5]) }
            DesiredRingSettings(
                hrEnabled = bool("hr"),
                hrInterval = map.getValue("hri").toInt(),
                spo2 = bool("spo2"),
                stress = bool("stress"),
                hrv = bool("hrv"),
                temperature = bool("temp"),
                goals = goals,
                profile = profile,
            )
        } catch (_: Exception) {
            null
        }
    }
}
