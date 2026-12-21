package dev.ringlab.app.nav

/** What stands in the way of Bluetooth, with the actions to remove it; null = nothing. */
class ConnectionGate(
    val kind: Kind,
    val onGrant: () -> Unit,
    val onBluetoothSettings: () -> Unit,
    val onCheckAgain: () -> Unit,
    /** What went wrong with the last button press ("Could not open the Bluetooth settings."); shown inside the card. */
    val note: String = "",
) {
    enum class Kind { PERMISSION, BLUETOOTH_OFF }
}
