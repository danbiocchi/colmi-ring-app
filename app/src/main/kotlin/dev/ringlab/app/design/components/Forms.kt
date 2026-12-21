package dev.ringlab.app.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlType

/** The text field of the forms (reference readings, profile, counted steps). [error] = the checked input's own words. */
@Composable
fun RlTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    error: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
    enabled: Boolean = true,
) {
    val c = Rl.colors
    val under = error ?: supporting
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(label) },
        isError = error != null,
        supportingText = if (under != null) {
            { Text(under, style = RlType.secondarySmall) }
        } else {
            null
        },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        singleLine = singleLine,
        textStyle = RlType.body.copy(color = c.ink),
        shape = RoundedCornerShape(12.dp),
    )
}

/** A confirmation dialog in the app's look. [content] holds what will happen (for example the exact packets). */
@Composable
fun RlDialog(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    dismissLabel: String,
    onDismiss: () -> Unit,
    confirmEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Rl.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = RlType.headline, color = c.ink) },
        // Scrolls: in landscape or with large fonts everything that will be sent stays reachable above the buttons.
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp), content = content) },
        confirmButton = { PrimaryButton(confirmLabel, onConfirm, enabled = confirmEnabled) },
        dismissButton = { OutlineButton(dismissLabel, onDismiss) },
        containerColor = c.surface,
        titleContentColor = c.ink,
        textContentColor = c.ink,
        shape = RoundedCornerShape(RlDimens.heroRadius),
    )
}
