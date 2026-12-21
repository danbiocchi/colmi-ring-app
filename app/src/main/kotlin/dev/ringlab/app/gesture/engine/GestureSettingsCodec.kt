package dev.ringlab.app.gesture.engine

import dev.ringlab.app.gesture.Engine
import dev.ringlab.app.gesture.GestureBinding
import dev.ringlab.app.gesture.GestureKind
import dev.ringlab.app.gesture.GestureSettings
import dev.ringlab.app.gesture.QuietHours

/**
 * GestureSettings <-> JSON (SharedPreferences `gestures`,
 * key `v1`, and the settings_log value_json).
 *
 * Pure Kotlin (no org.json), so the engine and its tests run on the JVM.
 * Decoding never throws: a missing or broken field takes its default, an
 * unknown gesture or a binding without an action is dropped, and values
 * outside their range are replaced. A store that cannot be read at all gives
 * the defaults (gestures off).
 */
object GestureSettingsCodec {
    fun encode(s: GestureSettings): String {
        val sb = StringBuilder()
        sb.append('{')
        field(sb, "enabled", s.enabled.toString(), first = true)
        field(sb, "engine", str(s.engine.name))
        field(sb, "appEventMode", s.appEventMode.toString())
        sb.append(",\"bindings\":[")
        s.bindings.forEachIndexed { i, b ->
            if (i > 0) sb.append(',')
            sb.append('{')
            field(sb, "gesture", str(b.gesture.name), first = true)
            field(sb, "actionId", str(b.actionId))
            val pk = b.packages
            field(sb, "packages", if (pk == null) "null" else pk.sorted().joinToString(",", "[", "]") { str(it) })
            sb.append('}')
        }
        sb.append(']')
        field(sb, "shakeEnabled", s.shakeEnabled.toString())
        field(sb, "ignoreWhileWalking", s.ignoreWhileWalking.toString())
        field(sb, "onlyWhenScreenOn", s.onlyWhenScreenOn.toString())
        val q = s.quietHours
        field(sb, "quietHours", if (q == null) "null" else "{\"startMinute\":${q.startMinute},\"endMinute\":${q.endMinute}}")
        field(sb, "cameraPhoneAlwaysHid", s.cameraPhoneAlwaysHid.toString())
        field(sb, "lastArmedMode", s.lastArmedMode.toString())
        field(sb, "userDisarmed", s.userDisarmed.toString())
        field(sb, "shakeOnRing", s.shakeOnRing.toString())
        sb.append('}')
        return sb.toString()
    }

    fun decode(json: String?): GestureSettings {
        val d = GestureSettings()
        if (json.isNullOrBlank()) return d
        val root = try {
            MiniJson(json).parse() as? Map<*, *>
        } catch (_: Exception) {
            null
        } ?: return d

        fun bool(key: String, def: Boolean): Boolean = root[key] as? Boolean ?: def
        fun int(key: String, def: Int): Int = (root[key] as? Number)?.toInt() ?: def

        val engine = (root["engine"] as? String)?.let { n -> Engine.entries.firstOrNull { it.name == n } } ?: d.engine
        val bindings = (root["bindings"] as? List<*>)?.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            val g = (m["gesture"] as? String)?.let { n -> GestureKind.entries.firstOrNull { it.name == n } }
                ?: return@mapNotNull null
            val id = (m["actionId"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val pk = (m["packages"] as? List<*>)?.filterIsInstance<String>()?.toSet()
            GestureBinding(g, id, pk)
        } ?: d.bindings
        val quiet = (root["quietHours"] as? Map<*, *>)?.let { m ->
            val s = (m["startMinute"] as? Number)?.toInt()
            val e = (m["endMinute"] as? Number)?.toInt()
            if (s != null && e != null && s in 0 until 1440 && e in 0 until 1440) QuietHours(s, e) else null
        }
        val armed = int("lastArmedMode", d.lastArmedMode)
        return GestureSettings(
            enabled = bool("enabled", d.enabled),
            engine = engine,
            appEventMode = TapModes.appEventMode(int("appEventMode", d.appEventMode)),
            bindings = bindings,
            shakeEnabled = bool("shakeEnabled", d.shakeEnabled),
            ignoreWhileWalking = bool("ignoreWhileWalking", d.ignoreWhileWalking),
            onlyWhenScreenOn = bool("onlyWhenScreenOn", d.onlyWhenScreenOn),
            quietHours = quiet,
            cameraPhoneAlwaysHid = bool("cameraPhoneAlwaysHid", d.cameraPhoneAlwaysHid),
            lastArmedMode = if (armed in TapModes.ALLOWED) armed else TapModes.OFF,
            userDisarmed = bool("userDisarmed", d.userDisarmed),
            shakeOnRing = bool("shakeOnRing", d.shakeOnRing),
        )
    }

    private fun field(sb: StringBuilder, key: String, value: String, first: Boolean = false) {
        if (!first) sb.append(',')
        sb.append(str(key)).append(':').append(value)
    }

    private fun str(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 -> sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }
}

/** A small strict JSON reader: objects, arrays, strings, numbers, true/false/null. Throws on bad input. */
internal class MiniJson(private val s: String) {
    private var i = 0

    fun parse(): Any? {
        val v = value()
        ws()
        if (i != s.length) error("trailing data at $i")
        return v
    }

    private fun ws() {
        while (i < s.length && s[i].isWhitespace()) i++
    }

    private fun value(): Any? {
        ws()
        if (i >= s.length) error("unexpected end")
        return when (val c = s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> string()
            't' -> lit("true", true)
            'f' -> lit("false", false)
            'n' -> lit("null", null)
            else -> if (c == '-' || c.isDigit()) num() else error("unexpected '$c' at $i")
        }
    }

    private fun lit(word: String, v: Any?): Any? {
        if (!s.startsWith(word, i)) error("bad literal at $i")
        i += word.length
        return v
    }

    private fun num(): Number {
        val start = i
        if (s[i] == '-') i++
        while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
        val t = s.substring(start, i)
        return t.toLongOrNull() ?: t.toDoubleOrNull() ?: error("bad number '$t'")
    }

    private fun string(): String {
        i++ // opening quote
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) error("unterminated string")
            val c = s[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= s.length) error("bad escape")
                    when (val e = s[i++]) {
                        '"', '\\', '/' -> sb.append(e)
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'u' -> {
                            if (i + 4 > s.length) error("bad unicode escape")
                            sb.append(s.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> error("bad escape '$e'")
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    private fun arr(): List<Any?> {
        i++
        val out = mutableListOf<Any?>()
        ws()
        if (i < s.length && s[i] == ']') {
            i++
            return out
        }
        while (true) {
            out += value()
            ws()
            if (i >= s.length) error("unterminated array")
            when (s[i++]) {
                ',' -> continue
                ']' -> return out
                else -> error("bad array at ${i - 1}")
            }
        }
    }

    private fun obj(): Map<String, Any?> {
        i++
        val out = LinkedHashMap<String, Any?>()
        ws()
        if (i < s.length && s[i] == '}') {
            i++
            return out
        }
        while (true) {
            ws()
            if (i >= s.length || s[i] != '"') error("expected key at $i")
            val k = string()
            ws()
            if (i >= s.length || s[i++] != ':') error("expected ':'")
            out[k] = value()
            ws()
            if (i >= s.length) error("unterminated object")
            when (s[i++]) {
                ',' -> continue
                '}' -> return out
                else -> error("bad object at ${i - 1}")
            }
        }
    }
}
