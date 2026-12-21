package dev.ringlab.app.gesture.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.ringlab.app.R
import dev.ringlab.app.gesture.ActionContext
import dev.ringlab.app.gesture.ActionResult
import dev.ringlab.app.gesture.actions.GesturePlatform
import dev.ringlab.app.gesture.camera.RingCameraActivity
import dev.ringlab.app.gesture.engine.Stroke

/** Android side of the v1 actions. */
class AndroidGesturePlatform private constructor(private val app: Context) : GesturePlatform {
    companion object {
        const val CHANNEL_ID = "gestures"
        private const val NOTIFY_OPEN_CAMERA = 0x6E57
        private const val CAMERA_CACHE_MS = 10 * 60_000L

        @Volatile
        private var instance: AndroidGesturePlatform? = null

        fun get(context: Context): AndroidGesturePlatform =
            instance ?: synchronized(this) {
                instance ?: AndroidGesturePlatform(context.applicationContext).also { instance = it }
            }

        /** Packages answering the still-image camera intents (needs the manifest `<queries>` entries). */
        fun queryCameraPackages(context: Context): Set<String> {
            val pm = context.packageManager
            val out = mutableSetOf<String>()
            for (action in listOf(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA, MediaStore.ACTION_IMAGE_CAPTURE)) {
                try {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(Intent(action), PackageManager.MATCH_DEFAULT_ONLY)
                        .forEach { out += it.activityInfo.packageName }
                } catch (_: Exception) {
                    // best effort
                }
            }
            out -= context.packageName
            return out
        }

        fun screenOnUnlocked(context: Context): Boolean {
            val pm = context.getSystemService(PowerManager::class.java)
            val km = context.getSystemService(KeyguardManager::class.java)
            return (pm?.isInteractive ?: false) && !(km?.isKeyguardLocked ?: true)
        }
    }

    private var cameraCache: Set<String> = emptySet()
    private var cameraCacheAt = Long.MIN_VALUE / 2

    override fun mediaKey(keyCode: Int): Boolean = try {
        val am = app.getSystemService(AudioManager::class.java) ?: return false
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0))
        true
    } catch (_: Exception) {
        false
    }

    override suspend fun swipe(stroke: Stroke): ActionResult {
        val p = GestureAccessibility.performer ?: return ActionResult.Skipped("a11y_off")
        return if (p.swipe(stroke)) ActionResult.Ok else ActionResult.Failed("gesture_cancelled")
    }

    @Synchronized
    override fun cameraPackages(): Set<String> {
        val now = SystemClock.elapsedRealtime()
        if (now - cameraCacheAt > CAMERA_CACHE_MS || cameraCache.isEmpty()) {
            cameraCache = queryCameraPackages(app)
            cameraCacheAt = now
        }
        return cameraCache
    }

    override suspend fun shootRingLab(ctx: ActionContext): ActionResult {
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return ActionResult.Skipped("no_camera_permission")
        }
        RingCameraActivity.resumed?.let { activity ->
            return if (activity.shoot()) ActionResult.Ok else ActionResult.Failed("camera_not_ready")
        }
        if (!screenOnUnlocked(app)) return ActionResult.Skipped("locked")
        val intent = RingCameraActivity.intent(app, shoot = true)
        val performer = GestureAccessibility.performer
        if (performer != null) {
            return if (performer.launch(intent)) ActionResult.Ok else ActionResult.Failed("launch")
        }
        postOpenCamera()
        return ActionResult.Skipped("needs_a11y")
    }

    @SuppressLint("MissingPermission") // checked below
    private fun postOpenCamera() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = app.getSystemService(NotificationManager::class.java)
                if (nm?.getNotificationChannel(CHANNEL_ID) == null) {
                    nm?.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_ID,
                            app.getString(R.string.gestures_channel_name),
                            NotificationManager.IMPORTANCE_HIGH,
                        ),
                    )
                }
            }
            val pi = PendingIntent.getActivity(
                app,
                0,
                RingCameraActivity.intent(app, shoot = false).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(app.getString(R.string.gestures_open_camera_title))
                .setContentText(app.getString(R.string.gestures_open_camera_text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            NotificationManagerCompat.from(app).notify(NOTIFY_OPEN_CAMERA, n)
        } catch (_: Exception) {
            // best effort
        }
    }
}
