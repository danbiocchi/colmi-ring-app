package dev.ringlab.core.science

/** One lint finding. kind: "blocklist" | "never_say". */
data class LintHit(val term: String, val text: String, val kind: String)

/**
 * Claims lint rules. This file holds every banned term as a
 * literal, so the app's scan test excludes exactly this file by path.
 */
object ClaimsLint {
    const val KIND_BLOCKLIST = "blocklist"
    const val KIND_NEVER_SAY = "never_say"

    /** The base list of banned terms. */
    val BLOCKLIST_4_6: List<String> = listOf(
        "blood pressure", "BP", "mmHg", "blood sugar", "glucose level", "mg/dL", "mmol/L", "SpO2 normal", "fever",
        "diagnos", "detects COVID", "sleep apnea", "AHI", "AF", "atrial fibrillation", "ovulat", "fertile",
        "medical-grade", "clinically validated", "stress level", "sympathovagal",
    )

    /** Added terms; same matching and exemption. */
    val BLOCKLIST_ADDED: List<String> = listOf(
        "glucose", "hypertension", "apnea", "apnoea", "arrhythmia", "diabetes", "HbA1c", "pregnan", "contracepti",
        "body temperature", "core temperature", "insomnia", "cortisol", "infection detected",
        "COVID", "irregular heartbeat",
    )

    val BLOCKLIST: List<String> = BLOCKLIST_4_6 + BLOCKLIST_ADDED

    /** No exemption. */
    val NEVER_SAY: List<String> = listOf(
        "you are stressed", "you have a fever", "you may be getting sick", "your oxygen is normal", "you are ovulating",
        "low for your age", "your blood pressure", "calories burned", "burned", "eat back", "readiness score",
        "body battery", "sleep score", "sleep debt", "deep sleep", "light sleep", "rem sleep", "lf/hf",
        "normal oxygen", "healthy range",
        // added: close paraphrases
        "stressed", "getting sick", "recovery score", "stress score", "calorie budget", "budget", "burnt",
    )

    /** Never-say patterns (case-insensitive): paraphrases that exact phrases miss. */
    val NEVER_SAY_PATTERNS: List<Pair<String, Regex>> = listOf(
        "oxygen judged normal" to Regex("""\b(oxygen|spo2|saturation)\b(\W+\w+){0,3}?\W+(normal|fine|good|healthy|ok)\b""", RegexOption.IGNORE_CASE),
        "sleep stage duration" to Regex("""\b(deep|light|rem)\b\s*(sleep)?\s*[:=]?\s*\d""", RegexOption.IGNORE_CASE),
    )

    /** How many words before a term a negation marker may stand and still govern it. */
    const val NEGATION_WINDOW_WORDS = 6

    /** "not validated" and "no ring" are deliberately absent: the badge "Not validated on this ring" stands next to every metric. */
    val NEGATION_MARKERS: List<String> = listOf(
        "cannot", "can not", "can't", "not measurable", "does not measure", "never asks", "no ring can",
    )

    /** Blocklist terms matched case-sensitively as whole words. */
    val WHOLE_WORD_CASE_SENSITIVE: Set<String> = setOf("BP", "AHI", "AF")
    /** Never-say terms matched as whole words (case-insensitive). */
    val NEVER_SAY_WHOLE_WORD: Set<String> = setOf("burned", "burnt", "stressed", "budget")

    private val SENTENCE_BREAK = Regex("[.!?;\\r\\n]")
    private val VALUE_UNIT = Regex("\\d\\s?(mmHg|mg/dL|mmol/L|%)", RegexOption.IGNORE_CASE)
    private val VALUE_COLON = Regex(":\\s*[-+]?\\d")
    private val VALUE_RATIO = Regex("\\d+\\s*/\\s*\\d+")

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'
    private fun isHex(s: String): Boolean = s.isNotEmpty() && s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    /** Start positions of every match of [term] in [text]. */
    internal fun occurrences(text: String, term: String, caseSensitiveWord: Boolean, wholeWord: Boolean): List<Int> {
        val out = ArrayList<Int>()
        var from = 0
        while (true) {
            val i = text.indexOf(term, from, ignoreCase = !caseSensitiveWord)
            if (i < 0) break
            from = i + 1
            if (wholeWord || caseSensitiveWord) {
                val before = if (i > 0) text[i - 1] else ' '
                val afterIdx = i + term.length
                val after = if (afterIdx < text.length) text[afterIdx] else ' '
                if (isWordChar(before) || isWordChar(after)) continue
                if (caseSensitiveWord && isHex(term) && inHexContext(text, i, afterIdx)) continue
            }
            out.add(i)
        }
        return out
    }

    /** True when a whole-word hex-looking term (e.g. "AF") sits in a hex string: after "0x" or "#", or next to another hex byte. */
    private fun inHexContext(text: String, start: Int, end: Int): Boolean {
        if (start >= 2 && text.substring(start - 2, start).equals("0x", ignoreCase = true)) return true
        if (start >= 1 && text[start - 1] == '#') return true
        fun hexByteAt(from: Int, forward: Boolean): Boolean {
            // skip one separator, then expect exactly two hex digits bounded by non-word characters
            val sep = if (forward) from else from - 1
            if (sep !in text.indices || text[sep] !in " :-,") return false
            return if (forward) {
                val a = sep + 1
                a + 2 <= text.length && isHex(text.substring(a, a + 2)) && (a + 2 == text.length || !isWordChar(text[a + 2]))
            } else {
                val b = sep
                b - 2 >= 0 && isHex(text.substring(b - 2, b)) && (b - 3 < 0 || !isWordChar(text[b - 3]))
            }
        }
        return hexByteAt(end, true) || hexByteAt(start, false)
    }

    private fun sentenceStart(text: String, pos: Int): Int {
        var i = pos - 1
        while (i >= 0) {
            if (SENTENCE_BREAK.matches(text[i].toString())) return i + 1
            i--
        }
        return 0
    }

    /**
     * A negation marker that governs the term (in the same sentence, at most [NEGATION_WINDOW_WORDS] words before it),
     * and no value for the term after it. "If you cannot sleep, fever ..." is not exempt: "cannot" is too far away.
     */
    private fun exempt(text: String, pos: Int): Boolean {
        val sentence = text.substring(sentenceStart(text, pos), pos).lowercase()
        // the marker must stand in the same clause: a comma ends its reach ("If you cannot sleep, fever ...")
        val clause = sentence.substring(sentence.lastIndexOf(',') + 1)
        val words = clause.split(Regex("""[\s()]+""")).filter { it.isNotEmpty() }
        // the marker's own words (up to 3, "does not measure") may start before the window's last word
        val before = words.takeLast(NEGATION_WINDOW_WORDS + 2).joinToString(" ")
        val negated = NEGATION_MARKERS.any { before.contains(it) }
        if (!negated) return false
        val after = text.substring(pos)
        return !(VALUE_UNIT.containsMatchIn(after) || VALUE_COLON.containsMatchIn(after) || VALUE_RATIO.containsMatchIn(after))
    }

    /** All hits in one user-facing text. externalLabel = an `ext_` string labelling an imported value from a named device. */
    fun check(text: String, externalLabel: Boolean = false): List<LintHit> {
        val hits = ArrayList<LintHit>()
        for (term in BLOCKLIST) {
            val cs = term in WHOLE_WORD_CASE_SENSITIVE
            val occ = occurrences(text, term, caseSensitiveWord = cs, wholeWord = cs)
            if (occ.isEmpty() || externalLabel) continue
            if (occ.any { !exempt(text, it) }) hits.add(LintHit(term, text, KIND_BLOCKLIST))
        }
        for (term in NEVER_SAY) {
            val occ = occurrences(text, term, caseSensitiveWord = false, wholeWord = term in NEVER_SAY_WHOLE_WORD)
            if (occ.isNotEmpty()) hits.add(LintHit(term, text, KIND_NEVER_SAY))
        }
        for ((name, re) in NEVER_SAY_PATTERNS) {
            if (re.containsMatchIn(text)) hits.add(LintHit(name, text, KIND_NEVER_SAY))
        }
        return hits
    }

    // ------------------------------------------------------------------ Kotlin literal extractor

    /**
     * Every string literal in a Kotlin source, in order of their opening quote. A small lexer: comments (nested),
     * char literals, escapes, raw strings and templates are handled; a template expression becomes one space in the
     * outer literal and each literal nested inside it is returned on its own.
     */
    fun kotlinStringLiterals(source: String): List<String> {
        val out = ArrayList<String>()
        KotlinLexer(source, out).run()
        return out
    }

    private class KotlinLexer(val s: String, val out: MutableList<String>) {
        var i = 0

        fun run() {
            code(stopAtBrace = false)
        }

        /** Scan code; when [stopAtBrace], return after the '}' that closes the current template. */
        fun code(stopAtBrace: Boolean) {
            var depth = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '/' && peek(1) == '/' -> { while (i < s.length && s[i] != '\n') i++ }
                    c == '/' && peek(1) == '*' -> blockComment()
                    c == '\'' -> charLiteral()
                    c == '`' -> { i++; while (i < s.length && s[i] != '`' && s[i] != '\n') i++; i++ }
                    c == '"' -> string()
                    c == '{' -> { depth++; i++ }
                    c == '}' -> {
                        i++
                        if (stopAtBrace) { if (depth == 0) return else depth-- } else if (depth > 0) depth--
                    }
                    else -> i++
                }
            }
        }

        fun peek(k: Int): Char? = if (i + k < s.length) s[i + k] else null

        fun blockComment() {
            var depth = 0
            while (i < s.length) {
                if (s[i] == '/' && peek(1) == '*') { depth++; i += 2 }
                else if (s[i] == '*' && peek(1) == '/') { depth--; i += 2; if (depth == 0) return }
                else i++
            }
        }

        fun charLiteral() {
            i++ // opening '
            if (i < s.length && s[i] == '\\') {
                i += 2
                if (i - 1 < s.length && s[i - 1] == 'u') i += 4
            } else {
                i++
            }
            // closing quote (tolerate malformed input by scanning to the next quote on the line)
            while (i < s.length && s[i] != '\'' && s[i] != '\n') i++
            if (i < s.length && s[i] == '\'') i++
        }

        fun string() {
            val raw = s.startsWith("\"\"\"", i)
            i += if (raw) 3 else 1
            val slot = out.size
            out.add("")
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i]
                if (raw) {
                    if (s.startsWith("\"\"\"", i)) {
                        // a run of more than three quotes: the extra ones belong to the content
                        var j = i
                        while (j < s.length && s[j] == '"') j++
                        val extra = (j - i) - 3
                        repeat(extra) { sb.append('"') }
                        i = j
                        break
                    }
                } else {
                    if (c == '"') { i++; break }
                    if (c == '\n') break // unterminated: stay in sync at the line end
                    if (c == '\\') { escape(sb); continue }
                }
                if (c == '$' && i + 1 < s.length) {
                    val n = s[i + 1]
                    if (n == '{') {
                        i += 2
                        code(stopAtBrace = true)
                        sb.append(' ')
                        continue
                    }
                    if (n.isLetter() || n == '_') {
                        i++
                        while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                        sb.append(' ')
                        continue
                    }
                }
                sb.append(c)
                i++
            }
            out[slot] = sb.toString()
        }

        fun escape(sb: StringBuilder) {
            val e = peek(1)
            when (e) {
                'n' -> { sb.append('\n'); i += 2 }
                't' -> { sb.append('\t'); i += 2 }
                'r' -> { sb.append('\r'); i += 2 }
                'b' -> { sb.append('\b'); i += 2 }
                'u' -> {
                    val hex = if (i + 6 <= s.length) s.substring(i + 2, i + 6) else ""
                    val code = hex.toIntOrNull(16)
                    if (code != null) { sb.append(code.toChar()); i += 6 } else { sb.append('u'); i += 2 }
                }
                null -> i++
                else -> { sb.append(e); i += 2 }   // \" \\ \$ \'
            }
        }
    }

    // ------------------------------------------------------------------ Android XML strings

    private val COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val STRING = Regex("<string\\s+([^>]*?)(?<!/)>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
    private val ARRAY = Regex("<(string-array|plurals)\\s+([^>]*?)>(.*?)</\\1>", RegexOption.DOT_MATCHES_ALL)
    private val ITEM = Regex("<item(\\s+[^>]*?)?(?<!/)>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
    private val NAME = Regex("name\\s*=\\s*\"([^\"]*)\"")
    private val QUANTITY = Regex("quantity\\s*=\\s*\"([^\"]*)\"")
    private val CDATA = Regex("<!\\[CDATA\\[(.*?)]]>", RegexOption.DOT_MATCHES_ALL)
    private val TAG = Regex("<[^>]+>")

    /** `<string name="...">text</string>` entries, and the `<item>` texts of string arrays ("name[i]") and plurals ("name:quantity"). */
    fun xmlStrings(xml: String): List<Pair<String, String>> {
        val clean = COMMENT.replace(xml, "")
        val out = ArrayList<Pair<String, String>>()
        for (m in STRING.findAll(clean)) {
            val name = NAME.find(m.groupValues[1])?.groupValues?.get(1) ?: continue
            out.add(name to xmlText(m.groupValues[2]))
        }
        for (m in ARRAY.findAll(clean)) {
            val name = NAME.find(m.groupValues[2])?.groupValues?.get(1) ?: continue
            val plural = m.groupValues[1] == "plurals"
            ITEM.findAll(m.groupValues[3]).forEachIndexed { idx, item ->
                val label = if (plural) "$name:${QUANTITY.find(item.groupValues[1])?.groupValues?.get(1) ?: idx}" else "$name[$idx]"
                out.add(label to xmlText(item.groupValues[2]))
            }
        }
        return out
    }

    private fun xmlText(raw: String): String {
        var t = CDATA.replace(raw) { it.groupValues[1] }
        t = TAG.replace(t, "")
        t = t.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
            .replace("&#39;", "'").replace("&amp;", "&")
        t = t.replace("\\n", "\n").replace("\\'", "'").replace("\\\"", "\"").replace("\\@", "@").replace("\\?", "?")
        t = t.trim()
        if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) t = t.substring(1, t.length - 1)
        return t
    }
}
