package dev.ringlab.app.ble

/**
 * Holds a link's callbacks while its owner is not ready yet (v0.9).
 *
 * While connecting, the controller waits for one store call between "notifications on" and
 * RingConnection.start(), which sets the real listener. The main thread is free during that
 * wait, so GATT callbacks run; with no listener they were dropped (no raw_packets row, no
 * push, a lost disconnect). Set as the link's listener for that wait, this keeps them, and
 * [handOver] gives them to the connection in arrival order.
 *
 * Main thread only, like the link's callbacks. Sends nothing to the ring.
 */
class HeldLinkCallbacks : RingLink.Listener {
    private val held = ArrayList<(RingLink.Listener) -> Unit>()

    /** Callbacks held so far. */
    val size: Int get() = held.size

    override fun onNotification(charUuid: String, data: ByteArray) {
        held.add { it.onNotification(charUuid, data) }
    }

    override fun onDisconnected() {
        held.add { it.onDisconnected() }
    }

    /**
     * Makes [target] the link's listener and gives it what was held, oldest first. Nothing runs
     * in between on this thread, so later callbacks reach [target] after these.
     */
    fun handOver(link: RingLink, target: RingLink.Listener) {
        link.listener = target
        val all = ArrayList(held)
        held.clear()
        for (call in all) call(target)
    }
}
