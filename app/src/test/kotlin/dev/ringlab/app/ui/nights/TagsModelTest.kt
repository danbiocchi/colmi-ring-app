package dev.ringlab.app.ui.nights

import dev.ringlab.app.science.TagEffectView
import dev.ringlab.app.ui.FakeScience
import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.Said.said
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.SourceTree
import dev.ringlab.app.ui.TagInput
import dev.ringlab.app.ui.nights.NightsFixture.night
import dev.ringlab.app.ui.nights.NightsFixture.today
import dev.ringlab.core.science.Metrics
import dev.ringlab.core.science.TagNames
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The v0.7 look of the tags screen: the tags of a night, their values and their effects. */
class TagsModelTest {
    @Test
    fun everyTagIsOfferedAndTheStoredOnesAreFilled() {
        val m = TagsModel.editor(today, listOf("alcohol" to 3.0, "vaccination" to 2.0, "travel" to null, "felt_stress" to 4.0))
        saidAll(m.allText())
        assertEquals(TagNames.ALL - TagNames.FELT_STRESS, m.chips.map { it.tag }, "every tag, felt stress as digits")
        assertEquals(
            listOf(
                "Alcohol (3 drinks)", "Illness", "Vaccination (dose 2)", "Travel", "Hot room", "Hard training", "Late meal",
                "Late caffeine", "Short sleep", "Period", "Other",
            ),
            m.chips.map { it.label },
        )
        assertEquals(setOf("alcohol", "vaccination", "travel"), m.chips.filter { it.on }.map { it.tag }.toSet())
        assertEquals(4, m.stress)
        assertEquals("Felt stress", m.stressLabel)
        assertEquals("Tags", m.title)
        assertEquals("", m.hint)
        assertEquals(TagNames.EXCLUDE_FROM_BASELINE, m.chips.filter { it.keptOut }.map { it.tag }.toSet())
        assertEquals(TagNames.CARRY_OVER, m.chips.filter { it.carryOver }.map { it.tag }.toSet())
    }

    @Test
    fun anEmptyNightHasNoFilledTag() {
        val m = TagsModel.editor(today, emptyList())
        assertTrue(m.chips.none { it.on })
        assertNull(m.stress)
        assertEquals("Alcohol", m.chips.first().label)
    }

    @Test
    fun theValueFieldsOfAlcoholVaccinationAndOther() {
        assertEquals(TagValueKind.DRINKS, TagsModel.kind(TagNames.ALCOHOL))
        assertEquals(TagValueKind.DOSE, TagsModel.kind(TagNames.VACCINATION))
        assertEquals(TagValueKind.STRESS, TagsModel.kind(TagNames.FELT_STRESS))
        assertEquals(TagValueKind.NOTE, TagsModel.kind(TagNames.OTHER))
        for (t in TagNames.ALL - setOf(TagNames.ALCOHOL, TagNames.VACCINATION, TagNames.FELT_STRESS, TagNames.OTHER)) {
            assertEquals(TagValueKind.NONE, TagsModel.kind(t), t)
        }
        // The tags that take a number are exactly the ones the checked input knows.
        assertEquals(TagInput.WITH_VALUE, TagNames.ALL.filter { TagsModel.kind(it) in setOf(TagValueKind.DRINKS, TagValueKind.DOSE, TagValueKind.STRESS) }.toSet())
        assertEquals("optional", said(TagsModel.fieldLabel(TagValueKind.DRINKS)!!))
        // The field's one title names the tag and the question.
        assertEquals("Alcohol: how many drinks?", said(TagsModel.fieldTitle(TagValueKind.DRINKS, "Alcohol")))
        assertEquals("1 or 2, optional", said(TagsModel.fieldLabel(TagValueKind.DOSE)!!))
        assertEquals("optional", said(TagsModel.fieldLabel(TagValueKind.NOTE)!!))
        assertNull(TagsModel.fieldLabel(TagValueKind.NONE))
        assertNull(TagsModel.fieldLabel(TagValueKind.STRESS))
    }

    @Test
    fun aStressDigitPassesTheCheckedInputAndABadValueIsRefused() {
        for (d in 1..5) assertEquals(d.toDouble() to null, TagInput.check(TagNames.FELT_STRESS, TagsModel.stressText(d)))
        val (v, why) = TagInput.check(TagNames.ALCOHOL, "40")
        assertNull(v)
        assertEquals("Not saved: Drinks: type 0 to 30.", said(TagsModel.refusal(why!!)))
        assertNull(TagsModel.stress(listOf("felt_stress" to null)))
        assertNull(TagsModel.stress(listOf("felt_stress" to 7.0)))
        assertEquals(1, TagsModel.stress(listOf("alcohol" to 2.0, "felt_stress" to 1.0)))
    }

    @Test
    fun theKeptOutAndCarryOverNotes() {
        assertEquals("Alcohol, illness, vaccination, travel and hot room: ${ScienceText.KEPT_OUT_NOTE}.", said(TagsModel.KEPT_OUT))
        assertEquals("Illness and vaccination: ${ScienceText.CARRY_OVER_NOTE}.", said(TagsModel.CARRY_OVER))
        assertEquals("Tap a filled tag to remove it.", said(TagsModel.REMOVE_HINT))
    }

    @Test
    fun theViewHoldsTheLast35Nights() {
        assertTrue(TagsModel.inView(today, today))
        assertTrue(TagsModel.inView(today.minusDays(34), today))
        assertFalse(TagsModel.inView(today.minusDays(35), today))
        assertFalse(TagsModel.inView(today.plusDays(1), today))
        assertFalse(TagsModel.inView(today, null))
        assertEquals(35, HealthModel.CALENDAR_DAYS)
    }

    @Test
    fun onlyReportableEffectsAreShownWithRangeAndCounts() {
        val alcohol = TagEffectView("alcohol", Metrics.RHR, 6, 31, 3.2, 2.1, 4.9, true)
        val travel = TagEffectView("travel", Metrics.RHR, 5, 31, 1.0, -1.0, 3.0, false)
        val some = TagsModel.effects(listOf(alcohol, travel))
        saidAll(some.allText())
        assertEquals("Tag effects", some.title)
        assertEquals(listOf(ScienceText.tagEffect(alcohol)), some.lines)
        assertEquals("1 of 2 comparisons shown. The other tags show no clear effect yet.", some.footer)

        val all = TagsModel.effects(listOf(alcohol))
        assertEquals("1 of 1 comparisons shown.", said(all.footer))

        val none = TagsModel.effects(listOf(travel))
        assertTrue(none.lines.isEmpty())
        assertEquals("No clear effect yet (1 tag pair checked).", said(none.footer))

        val empty = TagsModel.effects(emptyList())
        assertEquals("Comparisons start once your usual exists. Keep tagging.", said(empty.footer))

        val f = FakeScience(nightOf = { night(it) }, effects = listOf(alcohol, travel))
        assertEquals(some, TagsModel.effects(f, 1))
    }

    /** The screens keep the checked inputs and never call the engine (the texts the integration guard tests look for). */
    @Test
    fun theScreensUseTheCheckedInputsAndTheStoredTags() {
        val dir = "app/src/main/kotlin/dev/ringlab/app/screens/health"
        val editor = SourceTree.file("$dir/NightsTagEditor.kt").readText()
        assertTrue("TagInput.check(tag, value)" in editor)
        assertTrue("h.tagsByDay[day]" in editor && "c.loadTags(day)" in editor)
        assertTrue("c.setTag(day, tag, v, note.ifBlank { null })" in editor && "c.removeTag(day, tag)" in editor)
        val health = SourceTree.file("$dir/HealthScreen.kt").readText()
        assertTrue("c.recomputeAndRefreshHealth()" in health)
        assertTrue("TrendsTab(c, nav)" in health)
        assertTrue("c.setExperimental(s.feature, it)" in SourceTree.file("$dir/ActivationTab.kt").readText())
        for (name in listOf("HealthScreen", "CalendarTab", "ActivationTab", "TagsTab", "DayDetailScreen", "NightsTagEditor")) {
            val text = SourceTree.file("$dir/$name.kt").readText()
            assertFalse(Regex("""\bc\.science\b|\bscience\.\w+\(""").containsMatchIn(text), "$name calls the engine")
        }
    }
}
