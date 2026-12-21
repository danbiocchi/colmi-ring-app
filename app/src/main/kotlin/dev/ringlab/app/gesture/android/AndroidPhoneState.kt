package dev.ringlab.app.gesture.android

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.InputDevice
import androidx.core.content.ContextCompat
import dev.ringlab.app.gesture.PhoneState
import dev.ringlab.app.gesture.Requirement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The phone side of the gesture engine.
 *
 * Must live as long as RingService (it creates it in onCreate and calls
 * [close] in onDestroy): SCREEN_ON cannot be received by a manifest receiver.
 * The foreground app comes from the accessibility service, already filtered
 * (system UI, input methods, our own package) and debounced (500 ms).
 *
 * @param serviceRunning true while RingService runs (the SERVICE requirement).
 * @param ringAddress the stored ring address (BOND_HID); null when unknown.
 * @param ringName the ring's GATT name (its HID InputDevice has the same name).
 */
class AndroidPhoneState(
    context: Context,
    private val scope: CoroutineScope,
    private val serviceRunning: StateFlow<Boolean>,
    private val ringAddress: () -> String? = { null },
    private val ringName: () -> String? = { null },
) : PhoneState {
    private val app = context.applicationContext

    override val foregroundPkg: StateFlow<String?> = GestureAccessibility.tracker.current

    override val screenOnUnlocked: Boolean get() = AndroidGesturePlatform.screenOnUnlocked(app)

    private val unmet = MutableStateFlow(compute())
    override val unmetRequirements: StateFlow<Set<Requirement>> = unmet.asStateFlow()

    private val screenOn = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    override val screenOnEvents: SharedFlow<Unit> = screenOn.asSharedFlow()

    private val screenOff = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    override val screenOffEvents: SharedFlow<Unit> = screenOff.asSharedFlow()

    override val hidInputPresent: Boolean get() = findRingInputDevice() != null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    refresh()
                    screenOn.tryEmit(Unit)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    refresh()
                    screenOff.tryEmit(Unit)
                }
                else -> refresh()
            }
        }
    }

    private val inputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refresh()
        override fun onInputDeviceRemoved(deviceId: Int) = refresh()
        override fun onInputDeviceChanged(deviceId: Int) = Unit
    }

    init {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            app.getSystemService(InputManager::class.java)?.registerInputDeviceListener(inputListener, Handler(Looper.getMainLooper()))
        } catch (_: Exception) {
            // best effort
        }
        scope.launch { serviceRunning.collect { refresh() } }
        scope.launch { GestureAccessibility.connected.collect { refresh() } }
    }

    /** Re-reads every requirement (the Gestures screen calls this on resume). */
    fun refresh() {
        unmet.value = compute()
    }

    fun close() {
        try {
            app.unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
        try {
            app.getSystemService(InputManager::class.java)?.unregisterInputDeviceListener(inputListener)
        } catch (_: Exception) {
        }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED

    private fun compute(): Set<Requirement> {
        val out = mutableSetOf<Requirement>()
        if (Build.VERSION.SDK_INT >= 31 && !granted(Manifest.permission.BLUETOOTH_CONNECT)) out += Requirement.BLUETOOTH
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) out += Requirement.NOTIFICATIONS
        val pm = app.getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isIgnoringBatteryOptimizations(app.packageName)) out += Requirement.BATTERY_UNRESTRICTED
        if (!serviceRunning.value) out += Requirement.SERVICE
        if (!GestureAccessibility.connected.value) out += Requirement.ACCESSIBILITY
        if (!granted(Manifest.permission.CAMERA)) out += Requirement.CAMERA_PERMISSION
        if (!ringBonded()) out += Requirement.BOND_HID
        return out
    }

    @SuppressLint("MissingPermission") // BLUETOOTH_CONNECT is checked first
    private fun ringBonded(): Boolean {
        val address = ringAddress() ?: return false
        if (Build.VERSION.SDK_INT >= 31 && !granted(Manifest.permission.BLUETOOTH_CONNECT)) return false
        return try {
            val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return false
            adapter.bondedDevices?.any { it.address.equals(address, ignoreCase = true) } == true
        } catch (_: Exception) {
            false
        }
    }

    /** The ring's HID InputDevice, if Android's HID host has it now (camera.phone). */
    fun findRingInputDevice(): InputDevice? = findInputDevice(app, ringName())
}

/**
 * True when an InputDevice name belongs to the ring named [ring]. The kernel's
 * hid-multitouch driver splits the ring's touch-digitizer + consumer report map
 * into nodes named "<ring> Touchscreen" and "<ring> Consumer Control" (older
 * kernels suffix only one of them), so an exact match is not enough.
 */
fun ringInputName(deviceName: String?, ring: String?): Boolean {
    if (deviceName.isNullOrBlank() || ring.isNullOrBlank()) return false
    return deviceName == ring || deviceName.startsWith("$ring ")
}

/** Every InputDevice that belongs to the ring named [name] (see [ringInputName]). */
fun findInputDevices(context: Context, name: String?): List<InputDevice> {
    if (name.isNullOrBlank()) return emptyList()
    return try {
        val im = context.getSystemService(InputManager::class.java) ?: return emptyList()
        im.inputDeviceIds.asSequence().mapNotNull { im.getInputDevice(it) }
            .filter { !it.isVirtual && ringInputName(it.name, name) }.toList()
    } catch (_: Exception) {
        emptyList()
    }
}

/** The first InputDevice of the ring named [name], or null. */
fun findInputDevice(context: Context, name: String?): InputDevice? = findInputDevices(context, name).firstOrNull()
