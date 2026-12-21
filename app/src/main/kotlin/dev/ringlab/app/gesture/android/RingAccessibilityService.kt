package dev.ringlab.app.gesture.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import dev.ringlab.app.gesture.engine.ForegroundAppTracker
import dev.ringlab.app.gesture.engine.Stroke
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** What the gesture actions need from the bound accessibility service. */
interface GesturePerformer {
    /** Performs [stroke]; true when the system completed the gesture. */
    suspend fun swipe(stroke: Stroke): Boolean

    /** Starts an activity with the service's own context (background-launch exemption). */
    fun launch(intent: Intent): Boolean
}

/**
 * Process-wide holder of the accessibility side: the
 * filtered, debounced foreground app and the performer, which is null while
 * the service is unbound.
 */
object GestureAccessibility {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ignored: Set<String> = emptySet()

    val tracker = ForegroundAppTracker(scope, { ignored })

    private val connectedFlow = MutableStateFlow(false)

    /** True while RingAccessibilityService is bound. */
    val connected: StateFlow<Boolean> = connectedFlow.asStateFlow()

    @Volatile
    var performer: GesturePerformer? = null
        private set

    internal fun attach(p: GesturePerformer, ignoredPackages: Set<String>) {
        ignored = ignoredPackages
        performer = p
        connectedFlow.value = true
    }

    internal fun detach(p: GesturePerformer) {
        if (performer !== p) return
        performer = null
        connectedFlow.value = false
        tracker.clear()
    }

    /** True when the user enabled our service in the system settings (bound or not yet). */
    fun isEnabledInSettings(context: Context): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val me = "${context.packageName}/${RingAccessibilityService::class.java.name}"
        val short = "${context.packageName}/.gesture.android.RingAccessibilityService"
        return enabled.split(':').any { it.equals(me, ignoreCase = true) || it.equals(short, ignoreCase = true) }
    }
}

/**
 * "RingLab gestures" accessibility service (config: res/xml/ring_accessibility.xml).
 * It only listens to TYPE_WINDOW_STATE_CHANGED (which app is in front) and
 * performs swipes; it never reads window content.
 */
class RingAccessibilityService : AccessibilityService(), GesturePerformer {

    override fun onServiceConnected() {
        super.onServiceConnected()
        GestureAccessibility.attach(this, ignoredPackages())
    }

    private fun ignoredPackages(): Set<String> {
        // Our own package is NOT ignored (fix): RingLab in front must replace a camera app,
        // or the ring would stay in HID Vol- mode while "Try it" is open. RingLab shows no
        // windows over other apps, so it cannot cause the 5 -> 10 -> 5 flap the filter prevents.
        val out = mutableSetOf(ForegroundAppTracker.SYSTEM_UI)
        try {
            val imm = getSystemService(InputMethodManager::class.java)
            imm?.enabledInputMethodList?.forEach { out += it.packageName }
        } catch (_: Exception) {
            // best effort
        }
        return out
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        GestureAccessibility.tracker.onWindowEvent(event.packageName?.toString())
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        GestureAccessibility.detach(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        GestureAccessibility.detach(this)
        super.onDestroy()
    }

    private fun screenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            val b = wm?.currentWindowMetrics?.bounds
            if (b != null && b.width() > 0 && b.height() > 0) return b.width() to b.height()
        }
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    override suspend fun swipe(stroke: Stroke): Boolean {
        val (w, h) = screenSize()
        val path = Path().apply {
            moveTo(stroke.fromX * w, stroke.fromY * h)
            lineTo(stroke.toX * w, stroke.toY * h)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, stroke.durationMs))
            .build()
        return suspendCancellableCoroutine { cont ->
            val sent = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!sent && cont.isActive) cont.resume(false)
        }
    }

    override fun launch(intent: Intent): Boolean = try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Exception) {
        false
    }
}
