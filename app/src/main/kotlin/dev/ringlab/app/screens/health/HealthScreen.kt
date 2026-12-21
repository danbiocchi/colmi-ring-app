package dev.ringlab.app.screens.health

import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.RlDimens
import androidx.compose.material3.Icon
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.SegmentedTabs
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.QuietCard
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.HealthSection
import dev.ringlab.app.nav.Nav

/**
 * The Health tab: the title, the chips Calendar · Trends · Activation · Tags and the chosen section. Refresh runs a
 * science pass over the last 16 days first, so data stored since the last sync is worked out, then every screen model
 * is rebuilt. Nothing here calls the science engine or the ring.
 */
@Composable
fun HealthScreen(c: RingController, nav: Nav, section: HealthSection) {
    // The published Health view (tags of the last 35 nights, locked lines, switches) is rebuilt when the tab opens.
    LaunchedEffect(Unit) { c.refreshHealth() }
    RlScaffold(
        title = "Health",
        actions = {
            // The title stands alone; Refresh is a 44 dp icon button.
            Box(
                Modifier.size(RlDimens.touchTarget).clip(CircleShape).clickable(role = Role.Button) { c.recomputeAndRefreshHealth() },
                contentAlignment = Alignment.Center,
            ) { Icon(RlIcons.Recompute, contentDescription = "Refresh", tint = Rl.colors.ink2, modifier = Modifier.size(22.dp)) }
        },
    ) {
        // One segmented row that never wraps, same sections and the same navigation.
        SegmentedTabs(
            options = HealthSection.entries.map { it.label },
            selected = section.ordinal,
            onSelect = { nav.go(Dest.Health(HealthSection.entries[it])) },
        )
        // The result of the newest user action ("Tag saved: …").
        if (c.healthNote.isNotEmpty()) NightsActionNote(c.healthNote)
        when (section) {
            HealthSection.CALENDAR -> CalendarTab(c, nav)
            HealthSection.TRENDS -> TrendsTab(c, nav)
            HealthSection.ACTIVATION -> ActivationTab(c, nav)
            HealthSection.TAGS -> TagsTab(c, nav)
        }
    }
}

/** The line a user action answers with, in a quiet card. */
@Composable
internal fun NightsActionNote(text: String) {
    QuietCard { Text(text, style = RlType.secondary, color = Rl.colors.ink) }
}
