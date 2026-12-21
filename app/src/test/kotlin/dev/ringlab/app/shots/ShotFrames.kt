package dev.ringlab.app.shots

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.components.RlBottomBar
import dev.ringlab.app.design.components.RlDockFrame
import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.NoNav
import dev.ringlab.app.screens.onboarding.OnboardingFlow
import dev.ringlab.app.screens.shell.Screen
import dev.ringlab.app.screens.shell.ShellRules

/**
 * The shell's frame around one destination, as AppShell lays it out (v0.10: the screen fills the window and the
 * floating dock stands over it on the five tab roots only), drawn through AppShell's own [Screen] dispatch and the
 * same [RlDockFrame]. Navigation is [NoNav]: a tap goes nowhere. Robolectric has no system bars, so the inset padding
 * of AppShell is zero here as well.
 */
@Composable
fun ShellFrame(c: RingController, dest: Dest, gate: ConnectionGate?) {
    val bar = ShellRules.showsBottomBar(dest)
    RlDockFrame(
        docked = bar,
        dock = { if (bar) RlBottomBar(selected = dest.tab, onSelect = {}) },
        modifier = Modifier.background(Rl.colors.bg),
    ) {
        Box(Modifier.fillMaxSize()) { Screen(c, dest, NoNav, gate) {} }
    }
}

/** The first run as AppShell shows it (a full-screen box on the background colour). */
@Composable
fun OnboardingFrame(c: RingController, gate: ConnectionGate?) {
    Box(Modifier.fillMaxSize().background(Rl.colors.bg)) { OnboardingFlow(c, gate, onDone = {}) }
}

/** A gate card's buttons do nothing in the harness. */
fun gateOf(kind: ConnectionGate.Kind?, note: String = ""): ConnectionGate? = kind?.let { ConnectionGate(it, {}, {}, {}, note) }

/** Creates a fresh controller (the process-wide singleton is dropped first) on the Robolectric application. */
object Controllers {
    fun fresh(context: Context): RingController {
        val field = RingController::class.java.getDeclaredField("instance")
        field.isAccessible = true
        field.set(null, null)
        return RingController.get(context)
    }
}
