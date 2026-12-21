package dev.ringlab.app.service

/**
 * The pure decisions behind RingService, kept apart from the
 * Android class so the JVM tests can pin them.
 */
object ServicePolicy {
    /** Android 12 (API 31): `connectedDevice` needs BLUETOOTH_CONNECT granted at startForeground time. */
    const val BLUETOOTH_CONNECT_FROM_SDK = 31

    enum class Start {
        /** Start (or keep) the foreground service. */
        START,

        /** Wanted, but BLUETOOTH_CONNECT is not granted: startForeground would throw. Show the checklist item. */
        MISSING_BLUETOOTH_PERMISSION,

        /** Not wanted: neither gestures nor "stay connected" are on. */
        NOT_WANTED,
    }

    /** keepConnected = gestures.enabled || settings.stayConnected (forced on while gestures are on, by design). */
    fun keepConnected(gesturesEnabled: Boolean, stayConnected: Boolean): Boolean = gesturesEnabled || stayConnected

    /** May startForeground(type connectedDevice) be called now? */
    fun mayStartForeground(sdkInt: Int, bluetoothConnectGranted: Boolean): Boolean =
        sdkInt < BLUETOOTH_CONNECT_FROM_SDK || bluetoothConnectGranted

    fun decide(gesturesEnabled: Boolean, stayConnected: Boolean, sdkInt: Int, bluetoothConnectGranted: Boolean): Start =
        when {
            !keepConnected(gesturesEnabled, stayConnected) -> Start.NOT_WANTED
            !mayStartForeground(sdkInt, bluetoothConnectGranted) -> Start.MISSING_BLUETOOTH_PERMISSION
            else -> Start.START
        }

    /** The ongoing notification's text. */
    fun notificationText(gesturesEnabled: Boolean, linkUp: Boolean, actionLabel: String?): String = when {
        !linkUp && gesturesEnabled -> "Ring not connected – gestures paused"
        !linkUp -> "Ring not connected – waiting for it"
        gesturesEnabled -> "Ring gestures on · ${actionLabel ?: "no action chosen"}"
        else -> "Ring connected in the background"
    }
}
