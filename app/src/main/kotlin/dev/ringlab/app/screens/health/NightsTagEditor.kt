package dev.ringlab.app.screens.health

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.MonoMeta
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlDivider
import dev.ringlab.app.design.components.RlTextField
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.StressDigits
import dev.ringlab.app.design.components.TagChip
import dev.ringlab.app.ui.TagInput
import dev.ringlab.app.ui.nights.TagValueKind
import dev.ringlab.app.ui.nights.TagsModel
import dev.ringlab.core.science.TagNames
import java.time.LocalDate

/**
 * The tags of the night that ends on [day] (and the Tags chip). One tap per tag; a filled tag is removed by a tap.
 * The filled state comes from the stored tags: the published Health view holds the last 35 nights, an older night is
 * read from the database when the day changes. Alcohol, vaccination and felt stress take a value, checked before saving.
 * [onChanged] is called after every save or removal so the caller can rebuild what depends on the tags.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NightsTagCard(c: RingController, day: LocalDate, onChanged: () -> Unit = {}) {
    val colors = Rl.colors
    val h = c.health
    // A night outside the view's 35 nights (or any night before the view is built) is read on IO.
    val inView = h.ready && TagsModel.inView(day, h.night)
    var loaded by remember { mutableStateOf<Pair<LocalDate, List<Pair<String, Double?>>>?>(null) }
    LaunchedEffect(day, h) {
        if (!inView) c.loadTags(day) { tags -> loaded = day to tags }
    }
    val stored: List<Pair<String, Double?>> = when {
        inView -> h.tagsByDay[day].orEmpty()
        else -> loaded?.takeIf { it.first == day }?.second.orEmpty()
    }
    val m = TagsModel.editor(day, stored)

    // The tag whose value field is open (alcohol, vaccination, other), with what was typed.
    // Saved state: a half-typed value survives a rotation.
    var pending by rememberSaveable(day) { mutableStateOf<String?>(null) }
    var value by rememberSaveable(day) { mutableStateOf("") }
    var note by rememberSaveable(day) { mutableStateOf("") }
    var refusal by rememberSaveable(day) { mutableStateOf("") }

    fun save(tag: String, value: String, note: String) {
        val (v, why) = TagInput.check(tag, value)
        if (why != null) {
            refusal = TagsModel.refusal(why)
            return
        }
        c.setTag(day, tag, v, note.ifBlank { null })
        pending = null
        refusal = ""
        onChanged()
    }

    RlCard(spacing = 10.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(m.title, style = RlType.titleCard, color = colors.ink)
            if (m.hint.isNotEmpty()) Secondary(m.hint)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (chip in m.chips) {
                TagChip(
                    label = chip.label,
                    on = chip.on,
                    // The chip whose value field is open is outlined.
                    editing = chip.tag == pending && !chip.on,
                    onToggle = {
                        val tag = chip.tag
                        when {
                            chip.on -> {
                                c.removeTag(day, tag)
                                if (pending == tag) pending = null
                                refusal = ""
                                onChanged()
                            }
                            chip.kind == TagValueKind.NONE -> save(tag, "", "")
                            else -> {
                                pending = if (pending == tag) null else tag
                                value = ""
                                note = ""
                                refusal = ""
                            }
                        }
                    },
                )
            }
        }
        val open = m.chips.firstOrNull { it.tag == pending && !it.on }
        if (open != null) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // The field sits right under the chips, titled with the tag it belongs to.
                Text(TagsModel.fieldTitle(open.kind, open.label), style = RlType.bodyStrong, color = colors.ink)
                if (open.kind == TagValueKind.NOTE) {
                    RlTextField(note, { note = it }, label = open.fieldLabel.orEmpty())
                } else {
                    RlTextField(
                        value, { value = it; refusal = "" }, label = open.fieldLabel.orEmpty(),
                        error = refusal.ifEmpty { null }, keyboardType = KeyboardType.Decimal,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton("Save", onClick = { save(open.tag, value, note) })
                    OutlineButton("Cancel", onClick = { pending = null; refusal = "" })
                }
            }
        } else if (refusal.isNotEmpty()) {
            Text(refusal, style = RlType.bodyStrong, color = colors.ink)
        }
        RlDivider()
        // The label stands above the five 44 dp digits: beside them it has no room on a narrow screen.
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(m.stressLabel, style = RlType.bodyStrong, color = colors.ink)
            StressDigits(
                selected = m.stress,
                onSelect = { digit ->
                    val tag = TagNames.FELT_STRESS
                    if (digit == null) {
                        c.removeTag(day, tag)
                        refusal = ""
                        onChanged()
                    } else {
                        save(tag, TagsModel.stressText(digit), "")
                    }
                },
            )
        }
        // The rule in short; the full rule stays one tap away.
        ShortWithWhy(TagsModel.RULE_SHORT, "${m.keptOutNote} ${m.carryOverNote} ${TagsModel.REMOVE_HINT}")
    }
}
