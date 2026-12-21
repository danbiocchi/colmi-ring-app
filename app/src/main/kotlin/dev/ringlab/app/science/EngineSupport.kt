package dev.ringlab.app.science

import dev.ringlab.core.science.EpochDay
import dev.ringlab.core.science.LocalMin
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/*
 * Small pure helpers of the science engine: time conversion between the store's
 * UTC text, the local time line of :core (LocalMin, EpochDay) and ISO day text, plus a flat JSON codec
 * for the detail / payload / evidence columns. No store access, no Android classes.
 */

internal object EngineTime {
    private val SECONDS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")

    /** Epoch seconds of stored UTC text ("2026-11-30T18:04:05Z" or with a fraction). Fast path without a formatter. */
    fun epochSecond(utc: String): Long {
        if (utc.length >= 19 && utc[4] == '-' && utc[7] == '-' && utc[10] == 'T' && utc[13] == ':' && utc[16] == ':') {
            val y = utc.substring(0, 4).toInt()
            val mo = utc.substring(5, 7).toInt()
            val d = utc.substring(8, 10).toInt()
            val h = utc.substring(11, 13).toInt()
            val mi = utc.substring(14, 16).toInt()
            val s = utc.substring(17, 19).toInt()
            return LocalDate.of(y, mo, d).toEpochDay() * 86_400L + h * 3600L + mi * 60L + s
        }
        return Instant.parse(utc).epochSecond
    }

    /** Local minute of a stored row: its UTC time plus its own stored offset. */
    fun localMin(utc: String, offsetMin: Int): LocalMin = Math.floorDiv(epochSecond(utc), 60L) + offsetMin

    /** Local minute of a UTC time with the zone's offset at that instant (rows that carry no offset). */
    fun localMin(utc: String, zone: ZoneId): LocalMin {
        val sec = epochSecond(utc)
        val off = zone.rules.getOffset(Instant.ofEpochSecond(sec)).totalSeconds
        return Math.floorDiv(sec + off, 60L)
    }

    /** UTC text of a local minute in [zone] (a skipped hour is read with the offset before the change, as UtcTime does). */
    fun utcOf(local: LocalMin, zone: ZoneId): String {
        val ldt = LocalDateTime.ofEpochSecond(local * 60L, 0, ZoneOffset.UTC)
        val instant = ldt.atZone(zone).toInstant()
        return SECONDS.format(LocalDateTime.ofInstant(instant, ZoneOffset.UTC))
    }

    /** UTC text of an instant given as epoch seconds. */
    fun utcOfEpochSecond(sec: Long): String = SECONDS.format(LocalDateTime.ofEpochSecond(sec, 0, ZoneOffset.UTC))

    fun iso(day: EpochDay): String = LocalDate.ofEpochDay(day).toString()
    fun epochDay(iso: String): EpochDay = LocalDate.parse(iso).toEpochDay()
    fun epochDay(d: LocalDate): EpochDay = d.toEpochDay()
    fun date(day: EpochDay): LocalDate = LocalDate.ofEpochDay(day)

    /** "HH:mm" of a local minute. */
    fun hhmm(local: LocalMin): String {
        val m = Math.floorMod(local, 1440L).toInt()
        return "%02d:%02d".format(m / 60, m % 60)
    }

    /** Minutes from local midnight of [day] (negative = the evening before). */
    fun minutesFrom(day: EpochDay, local: LocalMin): Long = local - day * 1440L
}

/**
 * Flat JSON objects for the detail_json / payload_json / evidence_json columns: string, number, boolean and null
 * values only. Decoding gives every value as text (null stays null). Locale-free.
 */
internal object FlatJson {
    fun encode(map: Map<String, Any?>): String = buildString {
        append('{')
        var first = true
        for ((k, v) in map) {
            if (!first) append(',')
            first = false
            str(k)
            append(':')
            when (v) {
                null -> append("null")
                is Boolean -> append(v.toString())
                is Int, is Long -> append(v.toString())
                is Double -> if (v.isNaN() || v.isInfinite()) append("null") else append(num(v))
                is Float -> if (v.isNaN() || v.isInfinite()) append("null") else append(num(v.toDouble()))
                is Number -> append(v.toString())
                else -> str(v.toString())
            }
        }
        append('}')
    }

    private fun num(v: Double): String = if (v == Math.rint(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()

    private fun StringBuilder.str(s: String) {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    fun decode(text: String?): Map<String, String?> {
        if (text.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String?>()
        var i = 0
        fun ws() { while (i < text.length && text[i].isWhitespace()) i++ }
        fun readString(): String {
            require(text[i] == '"') { "string expected at $i" }
            i++
            val sb = StringBuilder()
            while (i < text.length && text[i] != '"') {
                val c = text[i]
                if (c == '\\') {
                    i++
                    when (val e = text[i]) {
                        'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                        'u' -> { sb.append(text.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }
                        else -> sb.append(e)
                    }
                } else sb.append(c)
                i++
            }
            i++ // closing quote
            return sb.toString()
        }
        ws()
        require(i < text.length && text[i] == '{') { "object expected" }
        i++
        ws()
        if (i < text.length && text[i] == '}') return out
        while (i < text.length) {
            ws()
            val key = readString()
            ws()
            require(text[i] == ':') { "colon expected at $i" }
            i++
            ws()
            val value: String? = if (text[i] == '"') readString() else {
                val start = i
                while (i < text.length && text[i] != ',' && text[i] != '}' && !text[i].isWhitespace()) i++
                text.substring(start, i).let { if (it == "null") null else it }
            }
            out[key] = value
            ws()
            if (i < text.length && text[i] == ',') { i++; continue }
            break
        }
        return out
    }
}

internal fun Map<String, String?>.dbl(key: String): Double? = this[key]?.toDoubleOrNull()
internal fun Map<String, String?>.int(key: String): Int? = this[key]?.toDoubleOrNull()?.toInt()
internal fun Map<String, String?>.bool(key: String): Boolean = this[key] == "true"
