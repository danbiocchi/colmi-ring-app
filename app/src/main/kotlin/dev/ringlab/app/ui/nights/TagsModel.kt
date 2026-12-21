package dev.ringlab.app.ui.nights

import dev.ringlab.app.science.ScienceFacade
import dev.ringlab.app.science.TagEffectView
import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.app.ui.TagInput
import dev.ringlab.core.science.TagNames
import java.time.LocalDate
import java.util.Locale

/** What a tag asks for when it is switched on. */
enum class TagValueKind { NONE, DRINKS, DOSE, STRESS, NOTE }

/** One tag of a night as a chip. */
data class TagChipModel(
    val tag: String,
    /** "Alcohol", or "Alcohol (3 drinks)" when the stored tag carries a value. */
    val label: String,
    val on: Boolean,
    val kind: TagValueKind,
    /** The label of the value field this tag opens; null when a tap saves it at once. */
    val fieldLabel: String?,
    val keptOut: Boolean,
    val carryOver: Boolean,
)

/** The tag editor of one night. */
data class TagEditorModel(
    val day: LocalDate,
    val title: String,
    /** Every tag except felt stress, in the order of TagNames.ALL. */
    val chips: List<TagChipModel>,
    val stressLabel: String,
    /** The stored felt stress 1..5; null when not set. */
    val stress: Int?,
    val keptOutNote: String,
    val carryOverNote: String,
    val hint: String,
) {
    fun allText(): List<String> = listOf(title, stressLabel, keptOutNote, carryOverNote, hint) +
        chips.flatMap { listOfNotNull(it.label, it.fieldLabel) }
}

/** "Your tags and their effects": only reportable comparisons, each with its range and counts. */
data class TagEffectsView(val title: String, val lines: List<String>, val footer: String) {
    fun allText(): List<String> = listOf(title, footer) + lines
}

/**
 * The tags of a night and what they did. Pure. Values are checked with [TagInput.check]
 * by the screen before anything is saved.
 */
object TagsModel {
    const val EDITABLE = ""
    /** The tag rule in short; [KEPT_OUT], [CARRY_OVER] and [REMOVE_HINT] stay behind "Why?". */
    const val RULE_SHORT = "Some tags keep the night out of your usual."
    const val STRESS_LABEL = "Felt stress"
    const val REMOVE_HINT = "Tap a filled tag to remove it."
    const val EFFECTS_TITLE = "Tag effects"

    fun kind(tag: String): TagValueKind = when (tag) {
        TagNames.ALCOHOL -> TagValueKind.DRINKS
        TagNames.VACCINATION -> TagValueKind.DOSE
        TagNames.FELT_STRESS -> TagValueKind.STRESS
        TagNames.OTHER -> TagValueKind.NOTE
        else -> TagValueKind.NONE
    }

    fun fieldLabel(kind: TagValueKind): String? = when (kind) {
        TagValueKind.DRINKS -> "optional"
        TagValueKind.DOSE -> "1 or 2, optional"
        TagValueKind.NOTE -> "optional"
        TagValueKind.NONE, TagValueKind.STRESS -> null
    }

    /** The one title of the value field, "Alcohol: how many drinks?". */
    fun fieldTitle(kind: TagValueKind, label: String): String = when (kind) {
        TagValueKind.DRINKS -> "$label: how many drinks?"
        TagValueKind.DOSE -> "$label: which dose?"
        TagValueKind.NOTE -> "$label: a note"
        TagValueKind.NONE, TagValueKind.STRESS -> label
    }

    /** "Hot room" */
    const val DATE_LABEL = "wake date, like 2026-12-04"
    const val DATE_BAD = "Type the date as year-month-day, for example 2026-12-04."
    const val DATE_FUTURE = "That day has not come yet."

    /** The typed wake date; null when it is not a date or lies after [today]. */
    fun typedDay(text: String, today: LocalDate): LocalDate? =
        runCatching { LocalDate.parse(text.trim()) }.getOrNull()?.takeIf { !it.isAfter(today) }

    /** Why the typed date cannot be opened; null when it can, or when nothing is typed. */
    fun typedDayError(text: String, today: LocalDate): String? {
        if (text.isBlank()) return null
        val day = runCatching { LocalDate.parse(text.trim()) }.getOrNull() ?: return DATE_BAD
        return if (day.isAfter(today)) DATE_FUTURE else null
    }

    fun label(tag: String): String = ScienceText.tagLabel(tag).replaceFirstChar { it.titlecase(Locale.ROOT) }

    private fun names(tags: Collection<String>): String {
        val l = TagNames.ALL.filter { it in tags }.map { ScienceText.tagLabel(it) }
        val joined = if (l.size <= 1) l.joinToString("") else l.dropLast(1).joinToString(", ") + " and " + l.last()
        return joined.replaceFirstChar { it.titlecase(Locale.ROOT) }
    }

    /** "Alcohol, illness, vaccination, travel and hot room: kept out of your usual." */
    val KEPT_OUT: String = "${names(TagNames.EXCLUDE_FROM_BASELINE)}: ${ScienceText.KEPT_OUT_NOTE}."

    /** "Illness and vaccination: the following nights are kept out too, until your values settle." */
    val CARRY_OVER: String = "${names(TagNames.CARRY_OVER)}: ${ScienceText.CARRY_OVER_NOTE}."

    /** True when [day] is one of the nights the published Health view holds the tags of (the last 35 up to [viewNight]). */
    fun inView(day: LocalDate, viewNight: LocalDate?): Boolean =
        viewNight != null && !day.isAfter(viewNight) && !day.isBefore(viewNight.minusDays(HealthModel.CALENDAR_DAYS - 1L))

    /** The editor of the night that ends on [day] from its stored tags (tag, value). */
    fun editor(day: LocalDate, stored: List<Pair<String, Double?>>): TagEditorModel {
        val byTag = stored.toMap()
        val chips = TagNames.ALL.filter { it != TagNames.FELT_STRESS }.map { tag ->
            val on = tag in byTag
            val kind = kind(tag)
            TagChipModel(
                tag = tag,
                label = (if (on) HealthModel.tagText(tag, byTag[tag]) else ScienceText.tagLabel(tag)).replaceFirstChar { it.titlecase(Locale.ROOT) },
                on = on,
                kind = kind,
                fieldLabel = fieldLabel(kind),
                keptOut = tag in TagNames.EXCLUDE_FROM_BASELINE,
                carryOver = tag in TagNames.CARRY_OVER,
            )
        }
        return TagEditorModel(
            day = day,
            title = "Tags",
            chips = chips,
            stressLabel = STRESS_LABEL,
            stress = stress(stored),
            keptOutNote = KEPT_OUT,
            carryOverNote = CARRY_OVER,
            hint = EDITABLE,
        )
    }

    /** The stored felt stress as a digit 1..5; null when not set or stored without a value. */
    fun stress(stored: List<Pair<String, Double?>>): Int? =
        stored.firstOrNull { it.first == TagNames.FELT_STRESS }?.second
            ?.takeIf { it == Math.rint(it) && it >= 1.0 && it <= 5.0 }?.toInt()

    /** The text the checked input takes for a tapped stress digit. */
    fun stressText(digit: Int): String = digit.toString()

    /** "Not saved: Drinks: type 0 to 30." */
    fun refusal(why: String): String = "Not saved: $why"

    fun build(src: ScreenSources): TagEffectsView = effects(src.science, src.deviceId)

    fun effects(f: ScienceFacade, deviceId: Long): TagEffectsView = effects(f.tagEffects(deviceId))

    /** Only what [ScienceText.tagEffect] reports; the rest is counted, never shown as a number. */
    fun effects(all: List<TagEffectView>): TagEffectsView {
        val shown = all.mapNotNull { ScienceText.tagEffect(it) }
        val footer = when {
            all.isEmpty() -> "Comparisons start once your usual exists. Keep tagging."
            shown.isEmpty() -> "No clear effect yet (${all.size} tag ${if (all.size == 1) "pair" else "pairs"} checked)."
            shown.size < all.size -> "${shown.size} of ${all.size} comparisons shown. The other tags show no clear effect yet."
            else -> "${shown.size} of ${all.size} comparisons shown."
        }
        return TagEffectsView(EFFECTS_TITLE, shown, footer)
    }
}
