package dev.ringlab.app.screens.calibration

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.FilterChips
import dev.ringlab.app.design.components.MonoMeta
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.QuietCard
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.RlTextField
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.TagChip
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.rememberModel
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.calibration.ProfileModel

/**
 * Profile for the energy estimate and the free weekdays. Stored on this phone
 * only; nothing is sent to the ring.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(c: RingController, nav: Nav) {
    val view by rememberModel(c, c.healthNote) { ProfileModel.build(it) }
    var acted by rememberSaveable { mutableStateOf(false) }
    // Nothing can be saved before the stored values were read: a default must never overwrite what is stored.
    val read = view != null

    RlScaffold(title = "Profile and free days", onBack = nav::back) {
        val p = view?.profile
        // Saved state: what was typed survives a rotation. The fields follow the stored profile until the user types.
        var edited by rememberSaveable { mutableStateOf(false) }
        var male by rememberSaveable { mutableStateOf(true) }
        var birth by rememberSaveable { mutableStateOf("") }
        var cm by rememberSaveable { mutableStateOf("") }
        var kg by rememberSaveable { mutableStateOf("") }
        LaunchedEffect(p) {
            if (!edited && p != null) {
                male = p.sexMale
                birth = p.birthYear.toString()
                cm = p.heightCm.toString()
                kg = ProfileModel.weight(p.weightKg)
            }
        }
        val typed = ProfileModel.parse(male, birth, cm, kg)

        RlCard(spacing = 10.dp) {
            Overline(ProfileModel.PROFILE_TITLE)
            Secondary(ScienceText.PROFILE_NOTE)
            if (view != null && p == null) Secondary(ProfileModel.NO_PROFILE)
            if (!read) Secondary(ProfileModel.NOT_READ)
            FilterChips(options = listOf("male", "female"), selected = if (male) 0 else 1, onSelect = { male = it == 0; edited = true })
            RlTextField(birth, { birth = it; edited = true }, label = "birth year", keyboardType = KeyboardType.Number, enabled = read)
            RlTextField(cm, { cm = it; edited = true }, label = "height (cm)", keyboardType = KeyboardType.Number, enabled = read)
            RlTextField(kg, { kg = it; edited = true }, label = "weight (kg)", keyboardType = KeyboardType.Decimal, enabled = read)
            PrimaryButton(
                "Save profile", onClick = { if (typed != null) { c.setProfile(typed); acted = true; edited = false } },
                enabled = read && typed != null,
            )
            if (read) ProfileModel.reason(male, birth, cm, kg)?.let { Secondary(it, color = Rl.colors.ink) }
        }

        val stored = view?.freeWeekdays
        var freeEdited by rememberSaveable { mutableStateOf(false) }
        var freeText by rememberSaveable { mutableStateOf(ProfileModel.encodeDays(setOf(6, 7))) }
        LaunchedEffect(stored) { if (!freeEdited && stored != null) freeText = ProfileModel.encodeDays(stored) }
        val free = ProfileModel.decodeDays(freeText)
        RlCard(spacing = 10.dp) {
            Overline(ProfileModel.FREE_TITLE)
            Secondary(ProfileModel.FREE_BODY)
            // The day chips wrap; no chosen day is off screen.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((iso, name) in ProfileModel.WEEKDAYS) {
                    TagChip(
                        name, on = iso in free, enabled = read,
                        onToggle = { freeText = ProfileModel.encodeDays(ProfileModel.toggled(free, iso, it)); freeEdited = true },
                    )
                }
            }
            // Until the stored days were read nothing is shown as chosen and nothing can be saved.
            Secondary(if (read) "Free: ${ProfileModel.freeText(free)}" else ProfileModel.NOT_READ)
            PrimaryButton("Save free days", onClick = { c.setFreeWeekdays(free); acted = true; freeEdited = false }, enabled = read)
        }

        if (acted && c.healthNote.isNotEmpty()) {
            QuietCard {
                Overline("Result")
                Text(c.healthNote, style = RlType.body, color = Rl.colors.ink)
            }
        }
    }
}
