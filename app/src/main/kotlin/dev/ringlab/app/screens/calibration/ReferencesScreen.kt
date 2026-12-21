package dev.ringlab.app.screens.calibration

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.CardRow
import dev.ringlab.app.design.components.EmptyStateCard
import dev.ringlab.app.design.components.FilterChips
import dev.ringlab.app.design.components.MonoBlock
import dev.ringlab.app.design.components.MonoMeta
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.QuietCard
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.RlTextField
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.ShortWithWhy
import dev.ringlab.app.design.components.TextLink
import dev.ringlab.app.design.components.ValidationBadge
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.common.rememberModel
import dev.ringlab.app.ui.ReferenceInput
import dev.ringlab.app.ui.ScienceText
import dev.ringlab.app.ui.calibration.ReferencesModel
import dev.ringlab.app.ui.calibration.ReferencesView
import java.time.LocalDate

/**
 * Reference readings: a typed entry, CSV import, the stored entries per device
 * with remove, and the comparisons as validation cards. Everything stays on this phone; nothing is sent to the ring.
 */
@Composable
fun ReferencesScreen(c: RingController, nav: Nav) {
    val view by rememberModel(c, c.healthNote) { ReferencesModel.build(it) }
    var acted by rememberSaveable { mutableStateOf(false) }

    RlScaffold(title = "Reference readings", onBack = nav::back) {
        EntryForm(c, view) { acted = true }
        CsvImport(c) { acted = true }

        if (acted && c.healthNote.isNotEmpty()) {
            QuietCard {
                Overline("Result")
                Text(c.healthNote, style = RlType.body, color = Rl.colors.ink)
            }
        }

        Entries(c, view) { acted = true }
        Comparisons(view)
    }
}

@Composable
private fun EntryForm(c: RingController, view: ReferencesView?, onAction: () -> Unit) {
    val hasTemperature = view?.hasTemperature == true
    // Saved state: a half-typed entry and a pasted CSV survive a rotation.
    var device by rememberSaveable { mutableStateOf("") }
    var deviceTyped by rememberSaveable { mutableStateOf(false) }
    // The name of a device that already has entries is offered once the stored entries are read.
    val known = view?.devices?.firstOrNull()
    LaunchedEffect(known) { if (!deviceTyped && device.isBlank() && known != null) device = known }
    var kind by rememberSaveable { mutableStateOf(ReferencesModel.DEFAULT_KIND) }
    var metric by rememberSaveable { mutableStateOf(ReferencesModel.DEFAULT_METRIC) }
    var refDay by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var refValue by rememberSaveable { mutableStateOf("") }

    val metrics = ReferenceInput.metrics(hasTemperature)
    // The context is the one that pairs for the metric (night metrics: night; steps: day; HRV: morning).
    val context = ReferenceInput.context(metric, ReferencesModel.DEFAULT_CONTEXT)
    val rd = ReferencesModel.day(refDay)
    val (rv, refWhy) = ReferenceInput.check(metric, refValue)
    val refReason = ReferencesModel.formReason(device, refDay, refValue, refWhy)

    RlCard(spacing = 10.dp) {
        Overline("New entry")
        Secondary(ReferencesModel.INTRO)
        RlTextField(device, { device = it; deviceTyped = true }, label = "device name")
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Field labels in sans.
            Secondary("Kind")
            FilterChips(
                options = ReferencesModel.KINDS.map { ReferencesModel.kindLabel(it) },
                selected = ReferencesModel.KINDS.indexOf(kind),
                onSelect = { kind = ReferencesModel.KINDS[it] },
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Secondary("Metric")
            FilterChips(
                options = metrics.map { ReferencesModel.metricLabel(it) },
                selected = metrics.indexOf(metric),
                onSelect = { metric = metrics[it] },
            )
        }
        Secondary(ReferenceInput.hint(metric))
        Secondary(ReferencesModel.contextLine(metric))
        RlTextField(refDay, { refDay = it }, label = "night (date)", error = ReferencesModel.NEED_DAY.takeIf { rd == null })
        // Text keypad: clock times are typed as 23:30.
        RlTextField(refValue, { refValue = it }, label = "value", error = refWhy.takeIf { refValue.isNotBlank() })
        PrimaryButton(
            "Save entry",
            onClick = {
                if (rd != null && rv != null) {
                    c.addReference(device.trim(), kind, metric, rd, context, refValue)
                    onAction()
                }
            },
            enabled = ReferencesModel.canSave(device, refDay, rv),
        )
        if (refReason != null) Secondary(refReason, color = Rl.colors.ink)
        if (hasTemperature) ShortWithWhy(ReferencesModel.tempLoggerNote(), ReferencesModel.tempLoggerDetail())
    }
}

@Composable
private fun CsvImport(c: RingController, onAction: () -> Unit) {
    var csv by rememberSaveable { mutableStateOf("") }
    RlCard(spacing = 10.dp) {
        Overline("Import")
        RlTextField(csv, { csv = it }, label = ReferenceInput.CSV_LABEL, singleLine = false)
        MonoBlock(ReferenceInput.CSV_EXAMPLE, color = Rl.colors.ink2)
        PrimaryButton("Import CSV", onClick = { c.importReferenceCsv(csv); onAction() }, enabled = csv.isNotBlank())
    }
}

@Composable
private fun Entries(c: RingController, view: ReferencesView?, onAction: () -> Unit) {
    Overline("Stored entries")
    when {
        view == null -> QuietCard { Secondary(ReferencesModel.NOT_READ) }
        view.groups.isEmpty() -> EmptyStateCard(null, ReferencesModel.NO_ENTRIES_TITLE, ReferencesModel.NO_ENTRIES_BODY)
        else -> for (group in view.groups) {
            RlCard(spacing = 0.dp) {
                Text(group.device, style = RlType.titleCardSmall, color = Rl.colors.ink)
                MonoMeta(group.count, Modifier.padding(top = 2.dp, bottom = 8.dp))
                for (e in group.entries) {
                    CardRow {
                        Column(Modifier.weight(1f)) {
                            Text(e.text, style = RlType.bodyStrong, color = Rl.colors.ink)
                            if (e.sub.isNotEmpty()) Secondary(e.sub)
                        }
                        TextLink("Remove", onClick = { c.removeReference(e.id); onAction() })
                    }
                }
            }
        }
    }
}

@Composable
private fun Comparisons(view: ReferencesView?) {
    if (view == null) return
    Overline("Comparisons")
    for (card in view.comparisons) {
        RlCard {
            // The card is the comparison: its sentence stands in it as text, not as a second box inside the card.
            Text(card.title, style = RlType.titleCardSmall, color = Rl.colors.ink)
            Text(card.text, style = RlType.secondary, color = Rl.colors.ink)
            MonoMeta(card.tag)
        }
    }
    if (view.notValidated.isNotEmpty()) {
        // The one validation mark at the head, then the metrics in one line.
        RlCard {
            ValidationBadge(ScienceText.NOT_VALIDATED, validated = false)
            Text(ReferencesModel.noComparison(view.notValidated), style = RlType.body, color = Rl.colors.ink)
        }
    }
}
