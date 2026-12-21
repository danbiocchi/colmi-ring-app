package dev.ringlab.app.design.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType

/** The words of the toggle. Pure, so a JVM test can pin them. */
object WhyWords {
    const val WHY = "Why?"
    const val SHOW_WHY = "show why"
    const val HIDE = "Hide"
    const val SHOW = "Show"
    const val COLLAPSED = "collapsed"
    const val EXPANDED = "expanded"

    fun clickLabel(open: Boolean): String = if (open) HIDE else SHOW_WHY
    fun state(open: Boolean): String = if (open) EXPANDED else COLLAPSED
}

/**
 * The tap target of a [Why]: the label, a 16 dp chevron and a 48 dp target. [open] = the chevron points up.
 * Accent ink outside a hero, the glow inside one (accentInk is remapped by the hero scope).
 */
@Composable
fun WhyToggle(
    label: String,
    open: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color? = null,
    style: TextStyle = RlType.secondary,
    /**
     * True right after a line of text: the toggle keeps the text's height, so the line does not grow to
     * 48 dp. Compose still widens the touch area of a small clickable to the 48 dp minimum.
     */
    compact: Boolean = false,
) {
    val c = Rl.colors
    val tint = color ?: c.accentInk
    Row(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClickLabel = WhyWords.clickLabel(open), onClick = onToggle)
            .semantics(mergeDescendants = true) {
                stateDescription = WhyWords.state(open)
                onClick(label = WhyWords.clickLabel(open)) { onToggle(); true }
            }
            .then(if (compact) Modifier.padding(vertical = 2.dp) else Modifier.heightIn(min = RlDimens.touchTarget))
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, style = style.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.W600), color = tint)
        Icon(
            if (open) RlIcons.ExpandLess else RlIcons.ExpandMore,
            contentDescription = null, tint = tint, modifier = Modifier.size(16.dp),
        )
    }
}

/**
 * "Why?": collapsed it shows only its label; tapped, [content] shows in place under it (body, ink2).
 * No navigation, no dialog, no animation. The state is kept with rememberSaveable, so it survives rotation and fold
 * changes, and it always starts collapsed. Collapsed content is not composed: it is not in the semantics tree.
 */
@Composable
fun Why(label: String = WhyWords.WHY, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        WhyToggle(label, open, onToggle = { open = !open })
        if (open) {
            Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
        }
    }
}

/** The detail text inside an opened [Why]: body size, ink2. */
@Composable
fun WhyText(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, style = RlType.body, color = Rl.colors.ink2)
}

/**
 * A short face with its detail behind a tap: "[short] Why?" on one line when it fits (a FlowRow), the toggle on its
 * own line when it does not. The detail (for example a fixed text, word for word) shows under both.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShortWithWhy(
    short: String,
    detail: String,
    modifier: Modifier = Modifier,
    label: String = WhyWords.WHY,
    style: TextStyle = RlType.secondary,
    color: Color? = null,
) {
    ShortWithWhyContent(short, modifier, label, style, color) { WhyText(detail) }
}

/** As [ShortWithWhy] with any content behind the tap (several paragraphs, a list). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShortWithWhyContent(
    short: String,
    modifier: Modifier = Modifier,
    label: String = WhyWords.WHY,
    style: TextStyle = RlType.secondary,
    color: Color? = null,
    content: @Composable () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        FlowRow(verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
            if (short.isNotEmpty()) {
                Text(short, style = style, color = color ?: Rl.colors.ink2, modifier = Modifier.padding(end = 6.dp))
            }
            WhyToggle(label, open, onToggle = { open = !open }, compact = short.isNotEmpty())
        }
        if (open) {
            Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
        }
    }
}
