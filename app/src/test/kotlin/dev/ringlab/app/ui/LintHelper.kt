package dev.ringlab.app.ui

import dev.ringlab.core.science.ClaimsLint
import kotlin.test.fail

/**
 * The one shared helper every text assertion in ScienceTextTest and HealthModelTest goes through:
 * a sentence assembled at run time must pass ClaimsLint.check with no hit.
 */
object Said {
    val all = mutableListOf<String>()

    /** Lints [text] and returns it, so `assertEquals(expected, said(...))` checks both. */
    fun said(text: String): String {
        all += text
        val hits = ClaimsLint.check(text)
        if (hits.isNotEmpty()) fail("claims lint hit ${hits.map { it.term }} in: $text")
        return text
    }

    fun saidOrNull(text: String?): String? = text?.let { said(it) }

    fun saidAll(texts: List<String>): List<String> = texts.map { said(it) }
}
