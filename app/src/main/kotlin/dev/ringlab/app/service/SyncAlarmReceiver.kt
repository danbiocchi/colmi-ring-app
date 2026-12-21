package dev.ringlab.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.ringlab.app.RingController

/**
 * The keep-connected sync alarm. Non-exported; only our own
 * PendingIntent reaches it. It decides nothing itself: the running controller re-evaluates
 * `nextSyncDecision` against the real time now.
 */
class SyncAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (!RingService.running.value) return // not keep-connected (any more): nothing to do
        RingController.get(context).onSyncAlarm()
    }
}
