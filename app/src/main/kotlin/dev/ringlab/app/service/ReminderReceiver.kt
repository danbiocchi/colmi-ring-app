package dev.ringlab.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.ringlab.app.RingController

/**
 * The 20:00 "Open RingLab to sync" reminder. Non-exported. Not a BLE
 * operation: it only checks that no sync succeeded today and posts a notification.
 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pending = goAsync()
        RingController.get(context).onReminderAlarm { pending.finish() }
    }
}
