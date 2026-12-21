package dev.ringlab.app.gesture.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The foreground app, filtered and debounced.
 * Pure; the accessibility service feeds it with the package of each
 * TYPE_WINDOW_STATE_CHANGED event.
 *
 * TYPE_WINDOW_STATE_CHANGED also fires for the notification shade, the
 * keyboard, dialogs and our own windows. Without filtering, pulling down the
 * shade in the camera app would flip the ring 5 -> 10 -> 5. So:
 * - events from [ignored] packages (system UI, the enabled input methods, our
 *   own package) are dropped;
 * - a new package is published only after it has stayed in front for
 *   [stableMs]; going back to the published one inside that time cancels the
 *   change, so a flap never reaches the engine.
 */
class ForegroundAppTracker(
    private val scope: CoroutineScope,
    private val ignored: () -> Set<String>,
    private val stableMs: Long = STABLE_MS,
) {
    companion object {
        const val STABLE_MS = 500L
        const val SYSTEM_UI = "com.android.systemui"
    }

    private val mutable = MutableStateFlow<String?>(null)
    val current: StateFlow<String?> get() = mutable

    private var candidate: String? = null
    private var job: Job? = null

    fun onWindowEvent(pkg: String?) {
        if (pkg.isNullOrBlank()) return
        if (pkg == SYSTEM_UI || pkg in ignored()) return
        if (pkg == mutable.value) {
            // Back to the published app before the new one settled: no change at all.
            job?.cancel()
            job = null
            candidate = null
            return
        }
        if (pkg == candidate && job?.isActive == true) return
        candidate = pkg
        job?.cancel()
        job = scope.launch {
            delay(stableMs)
            mutable.value = pkg
            candidate = null
        }
    }

    /** The accessibility service went away: nobody knows the foreground app any more. */
    fun clear() {
        job?.cancel()
        job = null
        candidate = null
        mutable.value = null
    }
}
