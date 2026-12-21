package dev.ringlab.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.ringlab.app.MainActivity
import dev.ringlab.app.R
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toJavaLocalDateTime
import java.time.ZoneId

/** Notification channels and ids of the app. */
object RingNotifications {
    const val CHANNEL_RING = "ring"
    const val CHANNEL_REMINDERS = "reminders"
    const val ID_SERVICE = 0x5249
    const val ID_REMINDER = 0x5250
    const val ID_RESUME = 0x5251

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RING, context.getString(R.string.channel_ring), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.channel_ring_description)
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_REMINDERS, context.getString(R.string.channel_reminders), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    fun openAppIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun mayPost(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** A plain (not ongoing) notification that opens the app. Silently skipped without permission. */
    @SuppressLint("MissingPermission") // checked in mayPost
    fun postSimple(context: Context, id: Int, channel: String, title: String, text: String) {
        ensureChannels(context)
        if (!mayPost(context)) return
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, n)
        } catch (_: SecurityException) {
        }
    }
}

/**
 * [SyncAlarms] over AlarmManager: inexact `setAndAllowWhileIdle(RTC_WAKEUP)` alarms (no
 * SCHEDULE_EXACT_ALARM needed) whose PendingIntents target the non-exported receivers.
 */
class AndroidSyncAlarms(context: Context) : SyncAlarms {
    private val app = context.applicationContext

    override fun setSyncAlarm(atLocal: LocalDateTime?) = set(1, SyncAlarmReceiver::class.java, atLocal)

    override fun setReminder(atLocal: LocalDateTime?) = set(2, ReminderReceiver::class.java, atLocal)

    private fun set(code: Int, receiver: Class<*>, atLocal: LocalDateTime?) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            app, code, Intent(app, receiver), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        try {
            if (atLocal == null) {
                am.cancel(pi)
            } else {
                val ms = atLocal.toJavaLocalDateTime().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
            }
        } catch (_: Exception) {
            // best effort: the decision is re-evaluated on every push and screen-on anyway
        }
    }
}
