package dev.ringlab.app.screens.gestures

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.NoteCard
import dev.ringlab.app.design.NoteKind
import dev.ringlab.app.gesture.camera.RingCameraActivity
import dev.ringlab.app.gesture.ui.GesturesContent
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.ui.StatusKind
import dev.ringlab.app.ui.StatusKinds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Gestures tab: the gestures screen wired to the controller, with the notes of
 * the background connection and of the pairing above it. The stored events are read on Dispatchers.IO.
 */

@Composable
fun GesturesTabScreen(c: RingController, @Suppress("UNUSED_PARAMETER") nav: Nav) {
    val context = LocalContext.current
    RlScaffold(title = "Gestures") {
        // The same texts; no new actions (wording and visuals only). Only the background note is a
        // warning (with a title, so the icon shows); the pairing line is framed by what it says, so a
        // success or a progress step never looks like a warning.
        if (c.serviceNote.isNotEmpty()) {
            // The warn icon next to the note, which is the card's head in strong text (a
            // separate title would repeat "background connection"). The note's words are unchanged.
            NoteCard(NoteKind.WARN, head = c.serviceNote)
        }
        if (c.pairText.isNotEmpty()) {
            if (StatusKinds.classify(c.pairText) == StatusKind.ALERT) {
                NoteCard(NoteKind.ALERT, title = StatusKinds.title(c.pairText)) {
                    StatusKinds.displayBody(c.pairText).takeIf { it.isNotEmpty() }?.let { Secondary(it) }
                }
            } else {
                RlCard { Secondary(c.pairText) }
            }
        }
        GesturesContent(
            engine = c.gestures,
            registry = c.gestureRegistry,
            settings = c.gestureStore,
            onOpenCamera = {
                try {
                    context.startActivity(RingCameraActivity.intent(context, shoot = false))
                } catch (e: Exception) {
                    c.pairText = "Could not open the camera: ${e.message}"
                }
            },
            onPair = { c.pairHid() },
            onResumeRefresh = { c.phoneState.refresh() },
            loadEvents = { n -> withContext(Dispatchers.IO) { c.store.recentGestureEvents(n) } },
            ringLabel = c.ringName ?: c.lastRing?.name,
        )
    }
}
