package dev.ringlab.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.ringlab.app.gesture.android.SharedPrefsGestureSettingsStore
import dev.ringlab.app.settings.AppSettings

/**
 * Restarts RingService after a reboot when keep-connected was on.
 * `connectedDevice` may be started from BOOT_COMPLETED (Android 15 forbids only dataSync,
 * camera, mediaPlayback, phoneCall, mediaProjection and microphone there).
 *
 * Exported because the system delivers BOOT_COMPLETED; the action is checked, and an
 * explicit intent from elsewhere can at most start a service the user already wanted.
 *
 * v0.12: not when the remembered ring is released ("Release ring"): the app does not reach it by itself until the
 * user taps Connect ([RingRelease.startAtBoot]).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val gestures = SharedPrefsGestureSettingsStore(context).load().enabled
        val stay = AppSettings(context).stayConnected
        val released = ReleasedRings(SharedPrefsReleaseFlags(context)).rememberedReleased
        if (!RingRelease.startAtBoot(gestures, stay, released)) return
        RingService.start(context, gestures, stay)
    }
}
