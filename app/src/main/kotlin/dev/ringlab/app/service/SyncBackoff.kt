package dev.ringlab.app.service

/**
 * v0.14: the pause after a sync that did not succeed.
 *
 * What happened: Android's Bluetooth stack died. Every GATT write then threw at once
 * (`android.os.DeadObjectException`), but the link never reported a disconnect, so the app still counted as connected.
 * In keep-connected mode the end of every sync asks [SyncScheduler.evaluate] again ("sync end"). A failed sync does not
 * move the last successful sync, so the sync was still due, the ring still looked free, and the next sync started at
 * once: about 20 sync runs per second for hours, each one a sync_runs row plus its 01 packet.
 *
 * Now: after a sync that did not succeed, the scheduler starts no sync by itself until [pauseAfter] has passed
 * (1, 5, then every 15 min); a successful sync resets it. A sync the user starts by hand is not held back.
 * A sync that ended but did not store its sync time ([syncSucceeded]) counts as not succeeded too.
 * And when a sync fails because the Bluetooth stack is gone ([isDeadBluetoothStack]), the app closes that link, so
 * the reconnect loop's own backoff (5 s, 30 s, 2 min, 10 min) takes over. Pure; no Android classes.
 */
object SyncBackoff {
    /** Pauses after 1, 2, 3 and more syncs in a row that did not succeed. The last one repeats. */
    val PAUSES_MS: List<Long> = listOf(60_000L, 5 * 60_000L, SyncScheduler.BUSY_RETRY_MIN * 60_000L)

    /** The pause after the [failuresInARow]-th failed sync in a row (1 = the first). */
    fun pauseAfter(failuresInARow: Int, pauses: List<Long> = PAUSES_MS): Long =
        if (failuresInARow <= 0) 0L else pauses[minOf(failuresInARow, pauses.size) - 1]

    /** The text Android's binder gives when the Bluetooth process is gone (the cause of the storm). */
    const val DEAD_STACK_MARK = "DeadObjectException"

    /**
     * What Android code that uses RemoteException.rethrowFromSystemServer() reports for the same dead
     * binder (android.os.DeadSystemException).
     */
    const val DEAD_SYSTEM_MARK = "DeadSystemException"

    /** True when a sync's abort text says the Bluetooth stack itself is gone: this link can never work again. */
    fun isDeadBluetoothStack(abortText: String?): Boolean =
        abortText != null && (DEAD_STACK_MARK in abortText || DEAD_SYSTEM_MARK in abortText)

    /**
     * What [SyncScheduler.syncEnded] is told. A sync counts as a success only when it was not cut
     * short AND it stored its sync time. A sync that ended normally but left a history type incomplete ("no answer",
     * big data skipped, the date changed) leaves the same sync due; counted as a success, its own "sync end" evaluate
     * would start it again at once, one whole sync (and one sync_runs row) after another. Counted as a failure, the
     * pause (1, 5, then every 15 min) holds it to a few an hour.
     */
    fun syncSucceeded(report: dev.ringlab.app.sync.SyncReport): Boolean = report.aborted == null && report.syncTimeAdvanced
}

/**
 * v0.14: after a sync that failed because the Bluetooth stack is gone ([SyncBackoff.isDeadBluetoothStack] on its abort
 * text), close [c] (it never reports a disconnect by itself), so the app stops counting it as connected and the
 * reconnect loop's backoff takes over. Closing sends nothing to the ring. True when it closed the link.
 */
suspend fun closeIfBluetoothStackDead(c: dev.ringlab.app.ble.RingConnection, abortText: String?): Boolean {
    if (!SyncBackoff.isDeadBluetoothStack(abortText) || c.isDisconnected) return false
    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { c.close() }
    return true
}
