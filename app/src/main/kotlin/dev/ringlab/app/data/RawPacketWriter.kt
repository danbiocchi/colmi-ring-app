package dev.ringlab.app.data

import dev.ringlab.core.Protocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One raw_packets row, stamped when the packet arrived (not when it is written). */
data class RawPacketRow(
    val deviceId: Long,
    val runId: Long?,
    val tUtc: String,
    val direction: String,
    val char: String?,
    val hex: String,
)

/**
 * The buffered addRaw. Packets are appended to a buffer, and the
 * buffer is written by [write] in one call (one transaction) on [scope]:
 * - [intervalMs] after the first packet of a batch, or
 * - as soon as it holds [maxRows] rows.
 *
 * [flush] writes what is buffered right now, on the caller's thread. The store calls it
 * from finishSync, exportTo and close; the app also calls it on every disconnect and when
 * the service is destroyed. A process kill can lose the last [intervalMs] of packets.
 *
 * Order is kept: batches are drained and written under one lock. A batch whose write
 * fails in the background is dropped and counted in [failedRows] (raw_packets is the
 * record, but a broken database must not grow this buffer without limit).
 */
class RawPacketWriter(
    private val scope: CoroutineScope,
    private val write: (List<RawPacketRow>) -> Unit,
    private val intervalMs: Long = FLUSH_INTERVAL_MS,
    private val maxRows: Int = FLUSH_ROWS,
    private val clock: () -> String = { UtcTime.now() },
) {
    companion object {
        const val FLUSH_INTERVAL_MS = 500L
        const val FLUSH_ROWS = 100
    }

    private val bufferLock = Any()
    private val writeLock = Any()
    private val buffer = ArrayList<RawPacketRow>()
    private var timer: Job? = null

    /** Rows dropped because a background write failed. */
    @Volatile
    var failedRows: Int = 0
        private set

    @Volatile
    var lastError: Throwable? = null
        private set

    val pending: Int
        get() = synchronized(bufferLock) { buffer.size }

    /** Buffer one packet, time-stamped now. [direction] is "tx" or "rx". */
    fun add(deviceId: Long, runId: Long?, direction: String, char: String?, data: ByteArray) {
        require(direction == "tx" || direction == "rx") { "direction must be 'tx' or 'rx', got $direction" }
        add(RawPacketRow(deviceId, runId, clock(), direction, char, Protocol.toHex(data)))
    }

    fun add(row: RawPacketRow) {
        var flushNow = false
        synchronized(bufferLock) {
            buffer.add(row)
            if (buffer.size >= maxRows) {
                timer?.cancel()
                timer = null
                flushNow = true
            } else if (timer == null) {
                timer = scope.launch {
                    delay(intervalMs)
                    flushQuietly()
                }
            }
        }
        if (flushNow) scope.launch { flushQuietly() }
    }

    /** Write everything buffered now, on this thread. Returns the rows written. A write error is thrown. */
    fun flush(): Int = drainAndWrite(quiet = false)

    private fun flushQuietly() {
        drainAndWrite(quiet = true)
    }

    private fun drainAndWrite(quiet: Boolean): Int = synchronized(writeLock) {
        val batch: List<RawPacketRow> = synchronized(bufferLock) {
            timer?.cancel()
            timer = null
            if (buffer.isEmpty()) emptyList() else ArrayList(buffer).also { buffer.clear() }
        }
        if (batch.isEmpty()) return@synchronized 0
        try {
            write(batch)
        } catch (e: Exception) {
            failedRows += batch.size
            lastError = e
            if (!quiet) throw e
            return@synchronized 0
        }
        batch.size
    }
}
