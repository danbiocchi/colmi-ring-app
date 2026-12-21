package dev.ringlab.app.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.ringlab.app.R
import dev.ringlab.app.RingController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The keep-connected foreground service, type `connectedDevice`.
 *
 * It runs while keepConnected = gestures.enabled || settings.stayConnected. It owns no
 * ring logic: it switches the process-wide [RingController] into persistent mode (autoConnect
 * reconnects, the sync timers) and shows the ongoing notification with [Pause gestures] and
 * [Re-arm].
 *
 * Android 14+ / targetSdk 36 rules:
 *  - startForeground(connectedDevice) throws unless BLUETOOTH_CONNECT is granted (API 31+):
 *    [start] checks it first and does not start the service without it;
 *  - startForeground is called first thing in onStartCommand, before any BLE work;
 *  - a START_STICKY restart is a background start that some builds refuse:
 *    ForegroundServiceStartNotAllowedException is caught, the service stops itself and a
 *    normal "Tap to resume ring gestures" notification is posted.
 */
class RingService : Service() {
    companion object {
        const val ACTION_PAUSE_GESTURES = "dev.ringlab.app.action.PAUSE_GESTURES"
        const val ACTION_REARM = "dev.ringlab.app.action.REARM"

        private val runningFlow = MutableStateFlow(false)

        /** True while the service runs (the gesture SERVICE requirement; the alarm receivers). */
        val running: StateFlow<Boolean> = runningFlow.asStateFlow()

        private fun bluetoothGranted(context: Context): Boolean =
            Build.VERSION.SDK_INT < 31 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

        /**
         * Start the service if keepConnected is on and BLUETOOTH_CONNECT is granted. Call it only
         * from the foreground (the toggle, app start) or BOOT_COMPLETED. Returns the decision.
         */
        fun start(context: Context, gesturesEnabled: Boolean, stayConnected: Boolean): ServicePolicy.Start {
            val decision = ServicePolicy.decide(gesturesEnabled, stayConnected, Build.VERSION.SDK_INT, bluetoothGranted(context))
            if (decision != ServicePolicy.Start.START) return decision
            try {
                ContextCompat.startForegroundService(context, Intent(context, RingService::class.java))
            } catch (e: Exception) {
                // e.g. ForegroundServiceStartNotAllowedException from a background context
                return ServicePolicy.Start.NOT_WANTED
            }
            return decision
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RingService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: RingController
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        RingNotifications.ensureChannels(this)
        controller = RingController.get(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foreground && !promote()) return START_NOT_STICKY
        when (intent?.action) {
            ACTION_PAUSE_GESTURES -> controller.pauseGestures()
            ACTION_REARM -> controller.rearmGestures()
        }
        if (!runningFlow.value) {
            runningFlow.value = true
            controller.onServiceStarted()
            watchNotification()
        }
        return START_STICKY
    }

    /** startForeground(connectedDevice), or stop with the "tap to resume" notification. */
    private fun promote(): Boolean {
        if (!ServicePolicy.mayStartForeground(Build.VERSION.SDK_INT, bluetoothGranted(this))) {
            giveUp()
            return false
        }
        try {
            ServiceCompat.startForeground(
                this, RingNotifications.ID_SERVICE, buildNotification(controller.serviceNotificationText()),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
            foreground = true
            return true
        } catch (e: Exception) {
            val notAllowed = Build.VERSION.SDK_INT >= 31 && e is ForegroundServiceStartNotAllowedException
            if (!notAllowed && e !is SecurityException) throw e
            giveUp()
            return false
        }
    }

    private fun giveUp() {
        RingNotifications.postSimple(
            this, RingNotifications.ID_RESUME, RingNotifications.CHANNEL_RING,
            getString(R.string.resume_title), getString(R.string.resume_text),
        )
        stopSelf()
    }

    private fun watchNotification() {
        scope.launch {
            combine(controller.linkUp, controller.gestureSettings) { up, s -> up to s }
                .distinctUntilChanged()
                .collect { update() }
        }
    }

    private fun update() {
        if (!foreground) return
        try {
            NotificationManagerCompat.from(this)
                .notify(RingNotifications.ID_SERVICE, buildNotification(controller.serviceNotificationText()))
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted: the service runs on without a visible notification
        }
    }

    private fun action(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, RingService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun buildNotification(text: String): Notification {
        val b = NotificationCompat.Builder(this, RingNotifications.CHANNEL_RING)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(RingNotifications.openAppIntent(this))
        if (controller.gestureSettings.value.enabled) {
            b.addAction(0, getString(R.string.action_pause_gestures), action(ACTION_PAUSE_GESTURES, 10))
            b.addAction(0, getString(R.string.action_rearm), action(ACTION_REARM, 11))
        }
        return b.build()
    }

    override fun onDestroy() {
        scope.cancel()
        if (runningFlow.value) {
            runningFlow.value = false
            controller.onServiceStopped()
        }
        // Buffered raw packets are written now, on IO: the main thread
        // must not wait on the store lock (v0.9). The store itself stays open: it
        // belongs to the process-wide controller, which the screens may still use.
        controller.flushRawOffMain()
        super.onDestroy()
    }
}
