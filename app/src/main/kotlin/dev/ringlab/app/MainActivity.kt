package dev.ringlab.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.ringlab.app.design.RingLabTheme
import dev.ringlab.app.screens.shell.AppShell

/**
 * The one Activity. Everything on screen is the v0.7 shell ([AppShell]) inside the RingLab theme, which follows the
 * system's light or dark setting. Drawn edge to edge; the shell pads for the system bars.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Transparent system bars whose icons follow the system's light or dark setting, as the theme does.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val controller = RingController.get(this)
        setContent {
            RingLabTheme {
                AppShell(controller)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        RingController.get(this).onAppStarted()
    }

    override fun onStop() {
        super.onStop()
        // Not for a rotation: the Activity comes straight back.
        if (!isChangingConfigurations) RingController.get(this).onAppStopped()
    }
}
