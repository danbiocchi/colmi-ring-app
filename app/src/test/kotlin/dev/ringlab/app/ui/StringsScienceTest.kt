package dev.ringlab.app.ui

import dev.ringlab.core.science.ClaimsLint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The fixed texts in strings_science.xml, the same as the ScienceText constants. */
class StringsScienceTest {
    private val strings: Map<String, String> by lazy {
        ClaimsLint.xmlStrings(SourceTree.file("app/src/main/res/values/strings_science.xml").readText(Charsets.UTF_8))
            .associate { (name, text) -> name to text.replace("\\'", "'") }
    }

    @Test
    fun everyCannotStringHoldsANegationMarker() {
        val cannot = strings.filterKeys { it.startsWith("cannot_") }
        assertEquals(
            setOf("cannot_bp_glucose", "cannot_spo2", "cannot_stages", "cannot_stress",
                // v0.11: the firmware 1.0 wording of three of them
                "cannot_spo2_v1", "cannot_stages_v1", "cannot_stress_v1"),
            cannot.keys,
        )
        for ((name, text) in cannot) {
            assertTrue(ClaimsLint.NEGATION_MARKERS.any { text.contains(it, ignoreCase = true) }, "$name has no negation marker: $text")
        }
    }

    @Test
    fun theXmlAndTheKotlinCopiesAreTheSame() {
        val expected = mapOf(
            "cannot_bp_glucose" to ScienceText.CANNOT_BP_GLUCOSE,
            "cannot_spo2" to ScienceText.CANNOT_SPO2,
            "cannot_stages" to ScienceText.CANNOT_STAGES,
            "cannot_stress" to ScienceText.CANNOT_STRESS,
            "vendor_banner" to ScienceText.VENDOR_BANNER,
            "unusual_explainer" to ScienceText.UNUSUAL_EXPLAINER,
            "steps_hand_note" to ScienceText.STEPS_HAND_NOTE,
            "not_validated" to ScienceText.NOT_VALIDATED,
            "steps_context" to ScienceText.STEPS_CONTEXT,
            "energy_note" to ScienceText.ENERGY_NOTE,
            "ring_measurements_note" to ScienceText.RING_NOTE,
            // v0.8 short pairs: each also a ScienceText constant, both copies the same.
            "not_validated_short" to ScienceText.NOT_VALIDATED_SHORT,
            "unusual_short" to ScienceText.UNUSUAL_SHORT,
            "unusual_causes_short" to ScienceText.UNUSUAL_CAUSES_SHORT,
            "vendor_short" to ScienceText.VENDOR_SHORT,
            "ring_note_short" to ScienceText.RING_NOTE_SHORT,
            "limits_bp_short" to ScienceText.LIMITS_BP_SHORT,
            "limits_spo2_short" to ScienceText.LIMITS_SPO2_SHORT,
            "limits_stages_short" to ScienceText.LIMITS_STAGES_SHORT,
            "limits_stress_short" to ScienceText.LIMITS_STRESS_SHORT,
            "raw_cannot_short" to ScienceText.RAW_CANNOT_SHORT,
            // v0.11: firmware 1.0
            "cannot_spo2_v1" to ScienceText.CANNOT_SPO2_V1,
            "cannot_stages_v1" to ScienceText.CANNOT_STAGES_V1,
            "cannot_stress_v1" to ScienceText.CANNOT_STRESS_V1,
            "vendor_banner_v1" to ScienceText.VENDOR_BANNER_V1,
            "ring_measurements_note_v1" to ScienceText.RING_NOTE_V1,
            "vendor_short_v1" to ScienceText.VENDOR_SHORT_V1,
            "ring_note_short_v1" to ScienceText.RING_NOTE_SHORT_V1,
        )
        assertEquals(expected, strings)
    }

    @Test
    fun theShortCannotTextsKeepANegationMarkerAndPassTheLint() {
        for (key in listOf("limits_bp_short", "limits_spo2_short", "limits_stages_short", "limits_stress_short", "raw_cannot_short")) {
            val text = strings.getValue(key)
            assertTrue(ClaimsLint.NEGATION_MARKERS.any { text.contains(it, ignoreCase = true) }, "$key has no negation marker: $text")
        }
        for ((name, text) in strings) assertTrue(ClaimsLint.check(text).isEmpty(), "$name: claims lint hit in $text")
    }

    @Test
    fun theExplainerGivesNoNumberAStudyDidNotReport() {
        val e = ScienceText.UNUSUAL_EXPLAINER
        assertTrue("1 ordinary day in 8" in e && "15 of 100" in e && "not validated on this ring" in e)
    }
}
