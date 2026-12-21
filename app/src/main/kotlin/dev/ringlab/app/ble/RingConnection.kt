package dev.ringlab.app.ble

import dev.ringlab.app.gesture.ShakeResult
import dev.ringlab.core.BatteryInfo
import dev.ringlab.core.BigDataAssembler
import dev.ringlab.core.Capabilities
import dev.ringlab.core.DeviceStatus
import dev.ringlab.core.FirmwareRules
import dev.ringlab.core.FirmwareVersionCollector
import dev.ringlab.core.Goals
import dev.ringlab.core.HistoryCollector
import dev.ringlab.core.LiveHr
import dev.ringlab.core.Measure
import dev.ringlab.core.MeasureKind
import dev.ringlab.core.Profile
import dev.ringlab.core.Protocol
import dev.ringlab.core.RawSample
import dev.ringlab.core.RingPush
import dev.ringlab.core.SettingKind
import dev.ringlab.core.SettingState
import dev.ringlab.core.SportCommand
import dev.ringlab.core.TapModeState
import dev.ringlab.core.TodayTotals
import dev.ringlab.core.UnsafeOpcodeException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDateTime
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * One connection to one ring: a port of RingSession in tools/ringlab/ringlab/ble.py.
 * No Android classes; the GATT work is behind [RingLink].
 *
 * SAFETY: bytes reach a ring through exactly two functions here:
 *   [writeV1]  16-byte commands; refuses anything Protocol.isPermittedV1() rejects
 *   [writeV2]  big-data requests; refuses anything Protocol.isPermittedV2() rejects
 * Do not add another write path. [liveHeartRate], [rawStream] and [measure] send their
 * packets through [writeV1] too, and every one of them comes from a Protocol builder.
 *
 * Threading: everything here, and the [RingLink.Listener] callbacks, must run
 * on ONE thread (the app uses the main thread).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RingConnection(
    private val link: RingLink,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val settleDelayMs: Long = SETTLE_DELAY_MS,
    private val handshakeTimeoutMs: Long = HANDSHAKE_TIMEOUT_MS,
    private val drainQuietMs: Long = DRAIN_QUIET_MS,
) : RingLink.Listener {
    companion object {
        const val SETTLE_DELAY_MS = 2000L // wait after enabling notifications, before the introduction
        const val HANDSHAKE_TIMEOUT_MS = 1000L // no reply to the introduction is documented
        const val DRAIN_QUIET_MS = 300L // before a history request: nothing received for this long
        const val DRAIN_ROUNDS = 10 // ... but give up waiting for quiet after this many rounds
        const val UNSOLICITED_KEPT = 200

        // Live heart rate (the same numbers as ble.py)
        const val LIVE_FIRST_TIMEOUT_MS = 10_000L // no packet at all this long after a start: that method is not working
        const val LIVE_KEEPALIVE_PACKETS = 30 // send "continue" after this many received packets (as Gadgetbridge does)
        const val LIVE_KEEPALIVE_MS = 20_000L // ... and at least this often (the ring stops by itself after ~60 s)
        const val LIVE_FALLBACK_PAUSE_MS = 300L // between stopping one method and starting the other
        const val LIVE_STALL_MS = 15_000L // packets were arriving, then none for this long: the stream died, start it again
        /**
         * Firmware 1.0, `69 01` only: a session ends by itself after its values (about tick 60) or with status 03.
         * Silence this long after packets means it closed: start again at once (continuous heart rate).
         */
        const val LIVE_V1_STALL_MS = 3_000L
        /** Firmware 1.0: the short pause before a closed `69 01` session is started again. */
        const val LIVE_V1_RESTART_PAUSE_MS = 200L
        /**
         * Firmware 1.0: the ends of a measurement that came to its result (a value, or status 03 "no value"). Any other
         * end (timeout, no reply, refused, disconnected, stopped) abandoned the session: 6a 01 follows its own stop.
         */
        val ENDED_BY_RING: Set<String> = setOf("value", "single value", "no value")
        const val LIVE_STOP_RETRY_PAUSE_MS = 200L // a stop packet that could not be written is tried once more after this

        // A stop / off packet (6a .., 1e 02, a1 05, a1 02) is written without response. Closing the
        // link right after it may drop it, and the ring would then keep measuring with its
        // LEDs on. close() waits until this long after the last one. (ble.py STOP_FLUSH_PAUSE)
        const val STOP_FLUSH_PAUSE_MS = 300L
        const val STOP_RETRY_PAUSE_MS = 200L // a stop / off packet that could not be written is tried once more after this

        // Raw sensor stream (the same numbers as ble.py)
        const val RAW_FIRST_TIMEOUT_MS = 10_000L // no a1 packet at all this long after "on": raw mode is not working
        const val RAW_OFF_GAP_MS = 200L // between the packets of the off sequence (a1 05, a1 05, a1 02)
        const val RAW_OFF_SETTLE_MS = 500L // after the off: packets that were already on their way
        const val RAW_OFF_CHECK_MS = 1_500L // ... then listen this long to see whether the ring really stopped

        // On-demand measurements (the same numbers as ble.py)
        const val MEASURE_FIRST_TIMEOUT_MS = 20_000L // no 69 packet at all this long after the start: not working
        const val MEASURE_KEEPALIVE_MS = 10_000L // 69 <type> 03 at least this often ...
        const val MEASURE_KEEPALIVE_PACKETS = 10 // ... and after this many packets (about one a second)
        const val MEASURE_HOLD = 3 // the same plausible value in this many consecutive packets = the result
        const val MEASURE_SETTLE_MS = 5_000L // a plausible value, then silence this long = the result (HRV sends ONE)

        // Replies of the new single-frame reads and writes ("V1 single reply")
        const val SINGLE_REPLY_TIMEOUT_MS = 3_000L
        const val GESTURE_REPLY_TIMEOUT_MS = 1_000L // 3b and 02
        const val MULTI_TOTAL_TIMEOUT_MS = 10_000L // V1 multi-frame (93)
        const val MULTI_IDLE_TIMEOUT_MS = 3_000L
        const val LINK_SPEED_SETTLE_MS = 200L // c3 has no reply: write it, then wait this long
        const val MTU_RESEND_PAUSE_MS = 500L // before the one re-send of 01 when 2f was too small
        const val MTU_RESEND_MIN = 185 // re-send 01 only for 185 <= MTU <= 255 ...
        const val MTU_RESEND_MAX = 255 // ... above that the ring truncates MTU - 3 to a byte; it cannot help

        /** Default time allowed for one measurement (ble.py MEASURE_TIMEOUTS). */
        fun measureTimeoutMs(kind: MeasureKind): Long = if (kind == MeasureKind.HRV) 150_000L else 90_000L

        /** Handed out by [nextOrStop] when the caller's stop signal fired. Compared by identity. */
        private val STOP_REQUESTED = ByteArray(0)
    }

    val address: String get() = link.address
    val name: String? get() = link.name
    val hardware: String? get() = link.hardware
    val firmware: String? get() = link.firmware
    val model: String?
        get() = RingNames.modelFromHardware(hardware) ?: RingNames.modelFromName(name)

    /** True if big-data requests can be sent (write characteristic present, its notifications on). */
    var hasBigData: Boolean = false
        private set

    /** The negotiated ATT MTU, when the link knows it. */
    val mtu: Int? get() = link.mtu

    /**
     * The ring's `2f n` (sent before its reply to `01`): the byte it keeps of MTU - 3,
     * i.e. the chunk size of its big-data replies. Null until the first `2f` arrived.
     */
    var payloadSize: Int? = null
        private set

    /**
     * Big-data (DE5B) requests may be sent: the characteristic is there and the ring's
     * chunk size is large enough that no single reply frame is cut.
     */
    val bulkOk: Boolean get() = hasBigData && (payloadSize ?: 0) >= Protocol.PAYLOAD_SIZE_BULK_MIN

    /** Why [bulkOk] is false, in words for the sync report; null when it is true. */
    val bulkProblem: String?
        get() {
            if (!hasBigData) return "this ring has no big-data characteristic"
            val n = payloadSize ?: return "the ring has not sent its packet size (2f) yet"
            if (n >= Protocol.PAYLOAD_SIZE_BULK_MIN) return null
            val m = mtu
            val size = "payload size 0x${Protocol.toHex(byteArrayOf(n.toByte()))}"
            return if (m != null && m > MTU_RESEND_MAX) {
                "MTU $m >= 256: the ring truncates it ($size); DE5B disabled"
            } else {
                "$size < 0xb6 (MTU ${m ?: "?"}); DE5B disabled"
            }
        }

    /**
     * Every push: a V1 notification for which Protocol.parsePush
     * is not null. Called on the receiving thread, after the raw hook and before any
     * waiting request sees the packet. A push never answers a request or feeds a
     * collector; it is also kept in [unsolicited].
     */
    var onPush: ((RingPush) -> Unit)? = null

    /** True when the last [bigDataExchange] ended on its end marker or a status frame. */
    var lastExchangeComplete: Boolean = false
        private set

    /** Received packets / frames that answered no request (newest [UNSOLICITED_KEPT]). */
    val unsolicited: MutableList<ByteArray> = mutableListOf()

    /** Storage mirror: every packet sent and received, (direction "tx"/"rx", char uuid, data). */
    var onRaw: ((String, String, ByteArray) -> Unit)? = null

    /** Same traffic again, for the on-screen log. Kept separate so a sync can swap [onRaw]. */
    var onTraffic: ((String, String, ByteArray) -> Unit)? = null

    /** Plain-text notes about the connection (what the Python tool writes as capture events). */
    var onEvent: ((String) -> Unit)? = null

    /** Called once when the link is lost or closed. */
    var onGone: (() -> Unit)? = null

    /**
     * Called for every a1 packet that arrives while NO raw session is on and more
     * than [RAW_OFF_SETTLE_MS] after the last off packet: the ring is still (or
     * again) streaming raw data. The owner must then start nothing else on it.
     */
    var onStrayRaw: (() -> Unit)? = null

    /** How many such packets arrived on this connection. */
    var strayRawPackets: Int = 0
        private set

    var lastCollectPackets: Int = 0 // reply packets fed to the collector by the last collect()
        private set
    var lastCollectRefused: Boolean = false // the last collect() was ended by an error reply
        private set

    val isDisconnected: Boolean get() = gone.isCompleted

    private val gone = CompletableDeferred<Unit>()
    private var waiting: Pair<(ByteArray) -> Boolean, CompletableDeferred<ByteArray>>? = null // (is it the reply?, reply)
    private var collecting: Pair<Int, Channel<ByteArray>>? = null // (reply opcode, packets)
    private var frames: Pair<Set<Int>, Channel<ByteArray>>? = null // (accepted big-data types, whole frames)
    private var sportPushes = 0 // 78 pushes seen; a 77 01 answered by a 78 only = refused (charging)
    private var live: Channel<ByteArray>? = null // live heart-rate / measurement packets, while such a session runs
    private var raw: Channel<ByteArray>? = null // raw-stream packets (a1 ..), while a raw session runs
    private var stopWrittenAt: TimeMark? = null // when the last stop / off packet was written
    private var rawOffAt: TimeMark? = null // when the last raw stop / off packet (a1 05 / a1 02) was written
    private val assembler = BigDataAssembler()
    private var rxCount = 0L
    private val requestLock = Mutex()

    private fun event(note: String) {
        onEvent?.invoke(note)
    }

    // -- start / close --

    /**
     * Take over the open link: refuse a ring without the command
     * characteristic, wait for it to settle, send the introduction.
     * On any failure the link is closed before the exception leaves.
     */
    suspend fun start() {
        link.listener = this
        try {
            if (!link.hasCommandWrite) {
                if (link.hasBigDataWrite) {
                    // Some R09 units reportedly take 16-byte commands on the big-data
                    // characteristic. Not verified, and the safety rule is
                    // that only the three big-data requests go there. So: refuse.
                    event("V1 write characteristic missing; refusing to send commands on V2")
                    throw RingError(
                        "$address has only the big-data service, not the command characteristic " +
                            "(6e400002). ringlab does not send commands on the big-data characteristic."
                    )
                }
                throw RingError("$address has no ring command characteristic. Is it really a Colmi ring?")
            }
            hasBigData = link.hasBigDataWrite && Protocol.CHAR_NOTIFY_V2 in link.notifyChars
            event("notifications on: " + link.notifyChars.joinToString(", ").ifEmpty { "none" })
            delay(settleDelayMs)
            // Introduction: some rings ignore everything until they get this.
            request(Protocol.phoneNameRequest(), Protocol.OP_PHONE_NAME, handshakeTimeoutMs)
        } catch (t: Throwable) {
            withContext(NonCancellable) { close() }
            throw t
        }
    }

    suspend fun close() {
        letStopGoOut()
        markGone() // first, so the link's own "disconnected" callback is not reported as a lost connection
        try {
            link.close()
        } catch (e: Exception) {
            event("disconnect failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun markGone() {
        if (gone.complete(Unit)) onGone?.invoke()
    }

    /**
     * Commands are written without response, so a stop / off packet written just
     * before the link is closed may never leave the phone. If one was written less
     * than [STOP_FLUSH_PAUSE_MS] ago, wait out the rest before closing.
     */
    private suspend fun letStopGoOut() {
        val written = stopWrittenAt
        stopWrittenAt = null
        if (written == null || gone.isCompleted) return
        val wait = STOP_FLUSH_PAUSE_MS - written.elapsedNow().inWholeMilliseconds
        if (wait > 0) {
            event("waiting $wait ms so the stop packet goes out before disconnecting")
            withContext(NonCancellable) { delay(wait) }
        }
    }

    // -- receive --

    override fun onDisconnected() {
        if (!gone.isCompleted) event("connection lost")
        markGone()
    }

    override fun onNotification(charUuid: String, data: ByteArray) {
        // Store first, parse after.
        hook("rx", charUuid, data)
        rxCount++
        if (charUuid == Protocol.CHAR_NOTIFY_V2) {
            val startsFrame = data.isNotEmpty() && (data[0].toInt() and 0xFF) == Protocol.OP_BIGDATA
            if (assembler.pending || startsFrame) {
                onBigData(data)
            } else {
                // Not a V1 packet: never matched against a request, never read as an error reply.
                event("big-data notification outside a frame (${data.size} bytes) kept as unsolicited")
                keepUnsolicited(data)
            }
            return
        }
        if (isPacketSize(data)) payloadSize = data[1].toInt() and 0xFF
        val push = try {
            Protocol.parsePush(data)
        } catch (e: Exception) { // a decoder bug must not stop the transport
            event("push decode failed: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
        if (push != null) {
            if (push is RingPush.Sport) sportPushes++
            keepUnsolicited(data)
            try {
                onPush?.invoke(push)
            } catch (e: Exception) {
                event("push hook failed: ${e.javaClass.simpleName}: ${e.message}")
            }
            return
        }
        val w = waiting
        val c = collecting
        if (w != null && !w.second.isCompleted && w.first(data)) {
            w.second.complete(data)
        } else if (c != null && answers(data, c.first)) {
            c.second.trySend(data)
        } else if (live != null && isLivePacket(data)) {
            live?.trySend(data)
        } else if (raw != null && isRawPacket(data)) {
            raw?.trySend(data)
        } else {
            if (isRawPacket(data) && !isRawRefusal(data)) strayRaw()
            keepUnsolicited(data)
        }
    }

    /** A raw-stream packet although no raw session is on. Packets that were on their way at the off do not count. */
    private fun strayRaw() {
        val off = rawOffAt
        if (off != null && off.elapsedNow().inWholeMilliseconds < RAW_OFF_SETTLE_MS) return
        strayRawPackets++
        if (strayRawPackets == 1) event("raw packets are arriving although no raw stream is on")
        try {
            onStrayRaw?.invoke()
        } catch (e: Exception) {
            event("stray raw hook failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** One notification of a big-data reply: join fragments, hand over whole frames. */
    private fun onBigData(fragment: ByteArray) {
        val frame = assembler.feed(fragment)
        for (warning in assembler.warnings) event("big data: $warning")
        assembler.warnings.clear()
        if (frame == null) return
        val type = frame[1].toInt() and 0xFF
        val f = frames
        if (f != null && type in f.first) {
            f.second.trySend(frame)
        } else {
            event("big-data frame type 0x${type.toString(16).padStart(2, '0')} was not asked for; kept as unsolicited")
            keepUnsolicited(frame)
        }
    }

    private fun keepUnsolicited(data: ByteArray) {
        unsolicited.add(data)
        if (unsolicited.size > UNSOLICITED_KEPT) unsolicited.removeAt(0)
    }

    private fun hook(direction: String, charUuid: String, data: ByteArray) {
        for (target in listOf(onRaw, onTraffic)) {
            try {
                target?.invoke(direction, charUuid, data)
            } catch (e: Exception) { // a failing mirror must not stop the transport
                event("raw hook failed: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    // -- send --

    /** THE ONLY PLACE 16-BYTE COMMANDS ARE WRITTEN TO A RING. Re-checks the allowlist. */
    private suspend fun writeV1(packet: ByteArray) {
        require(packet.size == Protocol.PACKET_LEN) { "refusing to send: not a 16-byte packet" }
        val bytes = packet.copyOf()
        if ((bytes[0].toInt() and 0xFF) in Protocol.ALLOWED_OPCODES && !Protocol.verifyPacket(bytes)) {
            throw IllegalArgumentException("refusing to send: bad checksum")
        }
        if (!Protocol.isPermittedV1(bytes)) {
            event("refused to send ${Protocol.toHex(bytes)} (not a permitted command)")
            throw UnsafeOpcodeException("${Protocol.toHex(bytes)} is not a permitted command; refusing to send")
        }
        if (!link.hasCommandWrite) throw RingError("not connected")
        if (gone.isCompleted) throw RingError(DISCONNECTED_MESSAGE)
        if (assembler.pending) {
            event("dropped an unfinished big-data frame before sending a new request")
            assembler.reset()
        }
        hook("tx", Protocol.CHAR_WRITE_V1, bytes)
        link.writeCommand(bytes)
        val op = bytes[0].toInt() and 0xFF
        val sub = bytes[1].toInt() and 0xFF
        // a1 05 (the real raw stop) and a1 02 (the old off) both end a raw session
        val rawStopHead = op == Protocol.OP_RAW && (sub == 0x02 || sub == 0x05)
        // (fix) shake off 02 06, tap mode off 3b 02 01 00 and workout stop 77 04 also switch a
        // sensor path off: close() waits STOP_FLUSH_PAUSE_MS after them as well.
        val offHead = (op == 0x02 && sub == 0x06) ||
            (op == 0x3b && sub == 0x02 && (bytes[2].toInt() and 0xFF) == 0x01 && bytes[3].toInt() == 0) ||
            (op == 0x77 && sub == 0x04)
        val stopHead = (op == Protocol.OP_LIVE_HR && sub == 0x02) || rawStopHead || offHead
        if (op == Protocol.OP_MEASURE_STOP || stopHead) stopWrittenAt = timeSource.markNow()
        if (rawStopHead) rawOffAt = timeSource.markNow()
    }

    /** THE ONLY PLACE BIG-DATA REQUESTS ARE WRITTEN TO A RING. Three byte strings pass. */
    private suspend fun writeV2(data: ByteArray) {
        val bytes = data.copyOf()
        if (!Protocol.isPermittedV2(bytes)) {
            event("refused to send big-data request ${Protocol.toHex(bytes)} (not permitted)")
            throw UnsafeOpcodeException("${Protocol.toHex(bytes)} is not a permitted big-data request; refusing to send")
        }
        if (!hasBigData) throw RingError("this ring has no big-data characteristic")
        if (gone.isCompleted) throw RingError(DISCONNECTED_MESSAGE)
        hook("tx", Protocol.CHAR_WRITE_V2, bytes)
        link.writeBigData(bytes)
    }

    /** Run a guarded write; turn transport failures into RingError. */
    private suspend fun send(write: suspend () -> Unit) {
        try {
            write()
        } catch (e: IllegalArgumentException) { // includes UnsafeOpcodeException
            throw e
        } catch (e: RingError) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            event("write failed: ${e.javaClass.simpleName}: ${e.message}")
            if (gone.isCompleted) throw RingError(DISCONNECTED_MESSAGE)
            throw RingError("Error talking to $address: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Let stale packets from the previous request arrive: wait until nothing came for one quiet period. */
    private suspend fun quiet() {
        repeat(DRAIN_ROUNDS) {
            val seen = rxCount
            delay(drainQuietMs)
            if (rxCount == seen) return
        }
    }

    /**
     * Next item of [channel] within [waitMs], or null on timeout. Throws
     * RingError at once if the ring disconnects while waiting, so a dropped
     * link is not sat out as a timeout and reported as "no answer".
     */
    private suspend fun next(channel: Channel<ByteArray>, waitMs: Long): ByteArray? {
        channel.tryReceive().getOrNull()?.let { return it }
        if (gone.isCompleted) throw RingError(DISCONNECTED_MESSAGE)
        if (waitMs <= 0) return null
        return select {
            channel.onReceive { it }
            gone.onAwait {
                event("the ring disconnected during a request")
                throw RingError(DISCONNECTED_MESSAGE)
            }
            onTimeout(waitMs) { null }
        }
    }

    /**
     * Send a packet and wait for its reply (or its error reply).
     *
     * Returns null on timeout: the ring sometimes never answers. Unsolicited
     * packets (0x73, 0x2f, ...) are kept in [unsolicited] and never end the wait.
     * Throws RingError if the ring disconnects.
     */
    suspend fun request(packet: ByteArray, replyOpcode: Int, timeoutMs: Long = 5000): ByteArray? =
        requestWhere(packet, timeoutMs) { answers(it, replyOpcode) }

    /**
     * [request] with an exact reply rule: only a packet for which [isReply] says true
     * ends the wait (a late `3b 01 01` read reply must not satisfy
     * a pending `3b 02 01` write, and so on). Pushes never reach [isReply].
     */
    suspend fun requestWhere(packet: ByteArray, timeoutMs: Long, isReply: (ByteArray) -> Boolean): ByteArray? =
        requestLock.withLock {
            val reply = CompletableDeferred<ByteArray>()
            waiting = isReply to reply
            try {
                send { writeV1(packet) }
                select {
                    reply.onAwait { it }
                    gone.onAwait {
                        event("the ring disconnected during a request")
                        throw RingError(DISCONNECTED_MESSAGE)
                    }
                    onTimeout(timeoutMs) {
                        event("no reply to opcode 0x${Protocol.toHex(packet.copyOf(1))} within $timeoutMs ms")
                        null
                    }
                }
            } finally {
                waiting = null
            }
        }

    /**
     * Send one request and feed every 16-byte reply with [replyOpcode] to
     * collector.feed() until collector.done, or nothing matching arrives for
     * [idleTimeoutMs], or [timeoutMs] passes overall, or the ring sends an
     * error reply. Returns collector.done.
     *
     * Before sending it waits for a quiet moment so stale packets from the
     * previous request are not fed. Packets with another opcode (73, 2f, ...)
     * are kept in [unsolicited], never fed. [lastCollectPackets] says how many
     * packets were fed and [lastCollectRefused] whether an error reply ended
     * the wait. Throws RingError if the ring disconnects.
     */
    suspend fun collect(
        packet: ByteArray,
        replyOpcode: Int,
        collector: HistoryCollector,
        timeoutMs: Long = 30_000,
        idleTimeoutMs: Long = 8_000,
    ): Boolean = requestLock.withLock {
        quiet()
        val queue = Channel<ByteArray>(Channel.UNLIMITED)
        lastCollectPackets = 0
        lastCollectRefused = false
        collecting = replyOpcode to queue
        try {
            send { writeV1(packet) }
            val started = timeSource.markNow()
            while (!collector.done) {
                val left = timeoutMs - started.elapsedNow().inWholeMilliseconds
                val reply = next(queue, minOf(idleTimeoutMs, left))
                if (reply == null) {
                    event("reply to opcode 0x${Protocol.toHex(packet.copyOf(1))} stopped after $lastCollectPackets packets")
                    break
                }
                if (Protocol.isErrorReply(reply)) {
                    event("error reply to opcode 0x${Protocol.toHex(packet.copyOf(1))}")
                    lastCollectRefused = true
                    break
                }
                lastCollectPackets++
                collector.feed(reply)
            }
            collector.done
        } finally {
            collecting = null
        }
    }

    /**
     * Send one big-data request and return up to [count] whole frames of
     * [expectType] (header + payload each). The first frame must be complete
     * within [firstTimeoutMs] (default: [timeoutMs]), but while pieces of a
     * frame are still arriving the wait goes on, up to [timeoutMs] overall.
     * Each further frame must follow within [idleTimeoutMs]. Frames of another
     * type are kept in [unsolicited]. The CRC is NOT checked here.
     * Throws RingError if the ring disconnects.
     *
     * The older form of [bigDataExchange]: no end marker except a status frame.
     */
    suspend fun bigDataFrames(
        data: ByteArray,
        expectType: Int,
        count: Int = 1,
        timeoutMs: Long = 30_000,
        idleTimeoutMs: Long = 5_000,
        firstTimeoutMs: Long? = null,
    ): List<ByteArray> = bigDataExchange(
        data, setOf(expectType), isLast = { false }, maxFrames = count,
        timeoutMs = timeoutMs, idleTimeoutMs = idleTimeoutMs, firstTimeoutMs = firstTimeoutMs ?: timeoutMs,
    )

    /**
     * One big-data exchange: send [request] and return
     * the whole frames (header + payload) whose type is in [accept] or is the
     * request's own command, in arrival order, until
     *  - [isLast] says true for a frame (the request's end marker), or
     *  - a status frame of the request command arrives (`bc <cmd> 01 00 <crc> <s>`;
     *    it always ends the exchange, whatever [isLast] says), or
     *  - [maxFrames] frames arrived, or
     *  - the first frame is not complete within [firstTimeoutMs] / a later one within
     *    [idleTimeoutMs]. While pieces of a frame are still arriving the wait goes on,
     *    up to [timeoutMs] overall.
     * [lastExchangeComplete] says whether it ended on an end marker or a status frame.
     *
     * One request at a time: under the request lock, after a quiet moment, never
     * while a frame is half assembled (an unfinished one is dropped first). [accept]
     * is also the assembler's set of types that may restart a frame mid-way, so a
     * continuation fragment that happens to look like a header of an unrelated type
     * cannot cut a long reply. [isLast] is called once per accepted frame that is not
     * a status frame. The CRC is NOT checked here. Throws RingError if the ring
     * disconnects, UnsafeOpcodeException for a request that is not permitted.
     */
    suspend fun bigDataExchange(
        request: ByteArray,
        accept: Set<Int>,
        isLast: (ByteArray) -> Boolean,
        maxFrames: Int = 8,
        timeoutMs: Long = 30_000,
        idleTimeoutMs: Long = 5_000,
        firstTimeoutMs: Long = 10_000,
    ): List<ByteArray> = requestLock.withLock {
        val command = if (request.size >= 2) request[1].toInt() and 0xFF else -1
        val types = accept + command
        lastExchangeComplete = false
        quiet()
        if (assembler.pending) event("dropped an unfinished big-data frame before sending a new request")
        assembler.reset()
        val queue = Channel<ByteArray>(Channel.UNLIMITED)
        val got = mutableListOf<ByteArray>()
        frames = types to queue
        assembler.expected = types
        try {
            send { writeV2(request) }
            val started = timeSource.markNow()
            while (got.size < maxFrames) {
                val left = timeoutMs - started.elapsedNow().inWholeMilliseconds
                val wait = minOf(left, if (got.isEmpty()) firstTimeoutMs else idleTimeoutMs)
                val seen = rxCount
                val frame = next(queue, wait)
                if (frame != null) {
                    got.add(frame)
                    if (isBigDataStatus(frame, command)) {
                        event("big-data 0x${h2(command)}: status frame ${Protocol.toHex(frame)}")
                        lastExchangeComplete = true
                        break
                    }
                    if (isLast(frame)) {
                        lastExchangeComplete = true
                        break
                    }
                    continue
                }
                val stillComing = assembler.pending && rxCount != seen &&
                    started.elapsedNow().inWholeMilliseconds < timeoutMs
                if (stillComing) continue // a frame is still coming in piece by piece
                event("big-data 0x${h2(command)}: got ${got.size} frames, no end marker")
                break
            }
            got
        } finally {
            frames = null
            assembler.expected = null
        }
    }

    // -- live heart rate --

    /**
     * Stream live heart rate for at most [maxMs] in total: a port of
     * live_heart_rate() in ble.py.
     *
     * method "1e": real-time stream (1e 01 start, 1e 03 keep-alive, 1e 02 stop).
     * method "69": measurement session (69 01 01, 69 01 03, 6a 01 00 00).
     * method "auto": "1e" first; if the ring answers it with an error reply or
     * sends no 1e packet at all within [firstTimeoutMs], stop it and use "69".
     *
     * [onMethod] is called when a method is started. [onReading] is called for
     * every packet, including bpm 0 (no value yet) and "69" packets with an
     * error flag. The keep-alive is sent after every [keepalivePackets]
     * packets and at least every [keepaliveMs].
     *
     * A stream that dies: if packets were arriving and then none comes for
     * [stallMs] (zeros count as packets), the method is stopped and started
     * again ([onMethod] is called again). If the restarted method sends
     * nothing within [firstTimeoutMs] it counts as "no data", and "auto" goes
     * on to the next method.
     *
     * The stop packet of whichever method was started is ALWAYS sent before
     * this returns or throws (an exception in [onReading], cancellation, a
     * failed write), as long as the ring is still connected. If the ring
     * disconnects, the session ends early with ended == "disconnected" and
     * nothing more is sent.
     *
     * One thing at a time: the request lock is held throughout, so no other
     * request (battery, sync, settings) can run until the stop has been sent.
     * To run one, cancel the coroutine this runs in and wait for it to finish.
     */
    suspend fun liveHeartRate(
        maxMs: Long,
        method: String = "auto",
        firstTimeoutMs: Long = LIVE_FIRST_TIMEOUT_MS,
        keepalivePackets: Int = LIVE_KEEPALIVE_PACKETS,
        keepaliveMs: Long = LIVE_KEEPALIVE_MS,
        fallbackPauseMs: Long = LIVE_FALLBACK_PAUSE_MS,
        stallMs: Long = LIVE_STALL_MS,
        onMethod: ((String) -> Unit)? = null,
        onReading: ((LiveHr) -> Unit)? = null,
    ): LiveResult {
        if (method != "auto") Protocol.liveHrStart(method) // throws IllegalArgumentException for an unknown method
        require(maxMs > 0) { "maxMs must be more than 0, got $maxMs" }
        val methods = if (method == "auto") Protocol.LIVE_HR_METHODS else listOf(method)
        val result = LiveResult()
        // Firmware 1.0: over `69 01` the keep-alive is ignored (so none is sent), status 03
        // means "no value" and the ring closes the session itself. The `1e` path and older firmware are unchanged.
        val v1 = FirmwareRules.isV1(firmware)

        /** One method from start to stop. Returns "completed", "refused", "no data", "stalled" or (1.0, 69) "closed". */
        suspend fun runOne(name: String, queue: Channel<ByteArray>, elapsed: () -> Long): String {
            val opcode = if (name == "1e") Protocol.OP_LIVE_HR else Protocol.OP_MEASURE
            val v1Session = v1 && name == "69"
            // 1.0: the short close rule is only for a round that really ran (a status-0 frame). A round that only got
            // "not worn" (status 01) or "temporary" (02) frames closes at once on 1.0; it backs off as on older
            // firmware, so a ring off the finger or on the charger is not restarted every few seconds.
            var progressed = false
            fun stallLimit(): Long = if (v1Session && progressed) minOf(stallMs, LIVE_V1_STALL_MS) else stallMs
            if (result.tried.lastOrNull() != name) result.tried.add(name)
            try {
                // from here on a stop is owed, even if the start write itself fails
                send { writeV1(Protocol.liveHrStart(name)) }
                event("live heart rate: started method $name")
                onMethod?.invoke(name)
                val begun = elapsed()
                var lastKeepalive = begun
                var lastPacket = begun
                var received = 0
                var sinceKeepalive = 0
                while (true) {
                    val now = elapsed()
                    if (now >= maxMs) return "completed"
                    var limit = if (v1Session) maxMs else minOf(maxMs, lastKeepalive + keepaliveMs)
                    limit = minOf(limit, if (received == 0) begun + firstTimeoutMs else lastPacket + stallLimit())
                    val packet = next(queue, maxOf(limit - now, 1))
                    if (packet == null) {
                        val later = elapsed()
                        if (received == 0 && later >= begun + firstTimeoutMs) {
                            event("live heart rate: method $name sent nothing in $firstTimeoutMs ms")
                            return "no data"
                        }
                        if (received > 0 && later < maxMs && later >= lastPacket + stallLimit()) {
                            if (v1Session && progressed) {
                                event("live heart rate: the 1.0 session closed (silent for ${stallLimit()} ms)")
                                return "closed"
                            }
                            event("live heart rate: method $name went silent for $stallMs ms")
                            return "stalled"
                        }
                        if (!v1Session && later < maxMs && later >= lastKeepalive + keepaliveMs) {
                            send { writeV1(Protocol.liveHrContinue(name)) }
                            lastKeepalive = later
                            sinceKeepalive = 0
                        }
                        continue
                    }
                    if (Protocol.isErrorReply(packet)) {
                        if ((packet[0].toInt() and 0x7F) != opcode) continue // a late error reply to the method already stopped
                        result.errorReplies.add(Protocol.toHex(packet))
                        event("live heart rate: error reply to method $name")
                        return "refused"
                    }
                    val hr = Protocol.parseLiveHr(packet)
                    if (hr == null || hr.method != name) continue
                    received++
                    lastPacket = elapsed()
                    sinceKeepalive++
                    result.method = name
                    result.packets++
                    if (hr.valid) result.valid++
                    if (hr.error == 0) progressed = true
                    onReading?.invoke(hr)
                    if (v1Session && hr.error == FirmwareRules.STATUS_NO_VALUE) {
                        // 69 01 03 00: no value; the ring closes the session itself next tick.
                        result.noValues++
                        event("live heart rate: no value (status 03); the session ends")
                        return "closed"
                    }
                    if (!v1Session && sinceKeepalive >= keepalivePackets) {
                        send { writeV1(Protocol.liveHrContinue(name)) }
                        lastKeepalive = elapsed()
                        sinceKeepalive = 0
                    }
                }
            } finally {
                withContext(NonCancellable) { liveStop(name) }
            }
        }

        requestLock.withLock {
            quiet()
            val queue = Channel<ByteArray>(Channel.UNLIMITED)
            live = queue
            val started = timeSource.markNow()
            val elapsed = { started.elapsedNow().inWholeMilliseconds }
            try {
                for ((index, name) in methods.withIndex()) {
                    if (index > 0) delay(fallbackPauseMs)
                    while (true) {
                        result.ended = runOne(name, queue, elapsed)
                        if (result.ended != "stalled" && result.ended != "closed") break
                        // The stream died mid-session, or (1.0) the session closed by itself (runOne has sent its
                        // stop): start it again; at once after a 1.0 close.
                        delay(if (result.ended == "closed") LIVE_V1_RESTART_PAUSE_MS else fallbackPauseMs)
                        if (elapsed() >= maxMs) {
                            result.ended = "completed"
                            break
                        }
                        result.restarts++
                    }
                    if (result.ended == "completed") break
                }
            } catch (e: RingError) {
                if (!gone.isCompleted) throw e
                result.ended = "disconnected"
            } finally {
                live = null
            }
        }
        return result
    }

    /** Send the stop packet of a live method if the ring is still connected. Never throws. */
    private suspend fun liveStop(method: String) {
        if (gone.isCompleted) {
            event("live heart rate: no stop sent for method $method (not connected)")
            return
        }
        for (attempt in 1..2) {
            try {
                writeV1(Protocol.liveHrStop(method))
                event("live heart rate: stopped method $method")
                return
            } catch (e: Exception) {
                event("live heart rate: stop for method $method failed: ${e.javaClass.simpleName}: ${e.message}")
            }
            if (attempt == 2 || gone.isCompleted) return
            // Once more: the ring would otherwise keep measuring until its own timeout.
            // (The caller runs this NonCancellable, so the pause is not cut short.)
            delay(LIVE_STOP_RETRY_PAUSE_MS)
        }
    }

    // -- shared by the raw stream and the measurements --

    /** [next], or [STOP_REQUESTED] as soon as [stop] completes. */
    private suspend fun nextOrStop(channel: Channel<ByteArray>, waitMs: Long, stop: CompletableDeferred<Unit>?): ByteArray? {
        if (stop == null) return next(channel, waitMs)
        channel.tryReceive().getOrNull()?.let { return it }
        if (gone.isCompleted) throw RingError(DISCONNECTED_MESSAGE)
        if (stop.isCompleted) return STOP_REQUESTED
        if (waitMs <= 0) return null
        return select {
            channel.onReceive { it }
            gone.onAwait {
                event("the ring disconnected during a request")
                throw RingError(DISCONNECTED_MESSAGE)
            }
            stop.onAwait { STOP_REQUESTED }
            onTimeout(waitMs) { null }
        }
    }

    /**
     * Write a stop / off packet if the ring is still connected; one retry after
     * [STOP_RETRY_PAUSE_MS] if the write fails. Never throws. True if it was written.
     * Run it NonCancellable, so the pause is not cut short.
     */
    private suspend fun writeStop(packet: ByteArray, what: String): Boolean {
        for (attempt in 1..2) {
            if (gone.isCompleted) {
                event("$what: not sent (not connected)")
                return false
            }
            try {
                writeV1(packet)
                event("$what: sent")
                return true
            } catch (e: Exception) {
                event("$what: write failed: ${e.javaClass.simpleName}: ${e.message}")
            }
            // once more: the ring would otherwise keep its LEDs on / keep measuring
            if (attempt == 1) delay(STOP_RETRY_PAUSE_MS)
        }
        return false
    }

    // -- raw sensor stream --

    /**
     * Stream raw sensor packets (a1 01 SpO2 channel, a1 02 PPG, a1 03
     * accelerometer, anything else as "unknown") for at most [maxMs]: a port of
     * raw_stream() in ble.py.
     *
     * on = a1 04 04 ([shortForm]: a1 04). The stream needs no keep-alive. Stock
     * firmware sends ONE packet of each kind per second. [onSample] is called for
     * every a1 packet. If none arrives within [firstTimeoutMs] the session ends
     * with "no data"; an `a1 ee` or `a1 ff` reply ends it with "refused".
     *
     * off = the off sequence a1 05, a1 05, a1 02, [offGapMs] apart, ALWAYS before
     * this returns or throws (an exception in [onSample], cancellation, a failed
     * write), as long as the ring is still connected; each write is tried once
     * more if it fails. (a1 02 alone leaves the sensor and its LEDs on: only a1 05
     * releases it. a1 02 is kept for older firmware.) After an end that was not a
     * cancellation the ring is then listened to for [offCheckMs]: if a1 packets
     * keep coming, the whole off sequence is sent ONCE more and the ring listened
     * to again; result.stillStreaming says whether they kept coming after that
     * (0 skips the check).
     *
     * [withHr] is the EXPERIMENT (never tested on a ring): start the 1e live
     * heart-rate stream first, then raw on, to learn whether the ring runs both.
     * 1e packets go to [onHr], 1e 03 is sent as in [liveHeartRate], and both are
     * stopped at the end (raw off first, then 1e 02).
     *
     * [stop]: complete it to end the session in an orderly way ("stopped"): unlike
     * a cancellation, the check after the off still runs.
     *
     * One thing at a time: the request lock is held throughout, so a measurement,
     * a live session or a sync request cannot run alongside.
     */
    suspend fun rawStream(
        maxMs: Long,
        shortForm: Boolean = false,
        withHr: Boolean = false,
        firstTimeoutMs: Long = RAW_FIRST_TIMEOUT_MS,
        offGapMs: Long = RAW_OFF_GAP_MS,
        offSettleMs: Long = RAW_OFF_SETTLE_MS,
        offCheckMs: Long = RAW_OFF_CHECK_MS,
        keepalivePackets: Int = LIVE_KEEPALIVE_PACKETS,
        keepaliveMs: Long = LIVE_KEEPALIVE_MS,
        stop: CompletableDeferred<Unit>? = null,
        onStarted: (() -> Unit)? = null,
        onHr: ((LiveHr, Long) -> Unit)? = null,
        onSample: ((RawSample, Long) -> Unit)? = null,
    ): RawResult {
        require(maxMs > 0) { "maxMs must be more than 0, got $maxMs" }
        val onPacket = Protocol.rawOn(shortForm)
        val result = RawResult(shortForm, withHr)

        suspend fun body(queue: Channel<ByteArray>, elapsed: () -> Long): String {
            val begun = elapsed()
            var lastKeepalive = begun
            var sinceKeepalive = 0
            while (true) {
                val now = elapsed()
                if (now >= maxMs) return "completed"
                var limit = maxMs
                if (result.packets == 0) limit = minOf(limit, begun + firstTimeoutMs)
                if (withHr) limit = minOf(limit, lastKeepalive + keepaliveMs)
                val packet = nextOrStop(queue, maxOf(limit - now, 1), stop)
                if (packet === STOP_REQUESTED) return "stopped"
                if (packet == null) {
                    val later = elapsed()
                    if (result.packets == 0 && later >= begun + firstTimeoutMs) {
                        event("raw stream: nothing arrived in $firstTimeoutMs ms")
                        return "no data"
                    }
                    if (withHr && later < maxMs && later >= lastKeepalive + keepaliveMs) {
                        send { writeV1(Protocol.liveHrContinue("1e")) }
                        lastKeepalive = later
                        sinceKeepalive = 0
                    }
                    continue
                }
                val at = elapsed()
                if (isRawPacket(packet)) {
                    if (isRawRefusal(packet)) { // a1 ee, or a1 ff (charging / unknown sub-command)
                        result.errorReplies.add(Protocol.toHex(packet))
                        event("raw stream: error reply")
                        return "refused"
                    }
                    val sample = Protocol.parseRaw(packet) ?: continue
                    result.count(sample.kind, at)
                    onSample?.invoke(sample, at)
                    continue
                }
                if (!withHr) continue
                if (Protocol.isErrorReply(packet)) {
                    result.hrErrorReplies.add(Protocol.toHex(packet))
                    continue
                }
                val hr = Protocol.parseLiveHr(packet)
                if (hr == null || hr.method != "1e") continue
                result.countHr(hr.valid, at)
                sinceKeepalive++
                onHr?.invoke(hr, at)
                if (sinceKeepalive >= keepalivePackets) {
                    send { writeV1(Protocol.liveHrContinue("1e")) }
                    lastKeepalive = elapsed()
                    sinceKeepalive = 0
                }
            }
        }

        requestLock.withLock {
            quiet()
            val queue = Channel<ByteArray>(Channel.UNLIMITED)
            raw = queue
            if (withHr) live = queue
            val started = timeSource.markNow()
            val elapsed = { started.elapsedNow().inWholeMilliseconds }
            var rawOwed = false
            var hrOwed = false
            try {
                try {
                    if (withHr) {
                        hrOwed = true // from here on a stop is owed, even if the start write fails
                        send { writeV1(Protocol.liveHrStart("1e")) }
                        event("raw stream: live heart rate (1e) started first [experiment]")
                    }
                    rawOwed = true
                    send { writeV1(onPacket) }
                    event("raw stream: on")
                    onStarted?.invoke()
                    result.ended = body(queue, elapsed)
                } catch (e: RingError) {
                    if (!gone.isCompleted) throw e
                    result.ended = "disconnected"
                } finally {
                    withContext(NonCancellable) {
                        try {
                            if (rawOwed) rawOff(offGapMs)
                        } finally {
                            if (hrOwed) liveStop("1e")
                        }
                    }
                }
                if (result.ended != "disconnected" && offCheckMs > 0) {
                    var still = rawStillStreaming(queue, offSettleMs, offCheckMs)
                    if (still == true && !gone.isCompleted) {
                        // do not rely on a disconnect to end it: send the whole off sequence once more
                        event("raw stream: sending the off sequence once more")
                        withContext(NonCancellable) { rawOff(offGapMs) }
                        still = if (gone.isCompleted) null else rawStillStreaming(queue, offSettleMs, offCheckMs)
                    }
                    result.stillStreaming = still
                }
            } finally {
                raw = null
                if (withHr) live = null
            }
        }
        return result
    }

    /**
     * The raw off sequence: a1 05, a1 05, then a1 02 once (older firmware), [gapMs]
     * apart, if the ring is still connected. Never throws. Run it NonCancellable.
     */
    private suspend fun rawOff(gapMs: Long) {
        val sequence = listOf(
            Protocol.rawStop() to "raw stream stop a1 05 (1 of 2)",
            Protocol.rawStop() to "raw stream stop a1 05 (2 of 2)",
            Protocol.rawOff() to "raw stream off a1 02",
        )
        for ((index, step) in sequence.withIndex()) {
            writeStop(step.first, step.second)
            if (gone.isCompleted) return
            if (index < sequence.lastIndex) delay(gapMs)
        }
    }

    /**
     * The raw off sequence (a1 05, a1 05, a1 02) outside a raw session: for a ring
     * that sends raw packets although no raw session is on. Never throws, and is
     * not cut short by cancellation.
     */
    suspend fun rawOffAgain() {
        event("raw packets outside a raw session: sending the off sequence")
        withContext(NonCancellable) { rawOff(RAW_OFF_GAP_MS) }
    }

    /**
     * Right after connecting, before anything else: one a1 05, written without
     * response, so a ring left in raw mode (an older app version, a crash) releases
     * its sensor. Harmless when raw mode is not on. Never throws.
     */
    suspend fun rawCleanup() {
        if (gone.isCompleted) return
        try {
            writeV1(Protocol.rawStop())
            event("raw sensor clean-up (a1 05) sent")
        } catch (e: Exception) {
            event("raw sensor clean-up (a1 05) failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * "Switch sensors off": every stop this app knows, one after the other,
     * [gapMs] apart: a1 05, a1 05, a1 02, 1e 02, 6a 03 / 08 / 0a 00 00, and
     * 6a 0b 00 00 only with [temperature] (an R09). Holds the request lock, so
     * nothing else is sent in between. Never throws (each write is tried once more).
     */
    suspend fun sensorsOff(temperature: Boolean, gapMs: Long = RAW_OFF_GAP_MS) {
        requestLock.withLock {
            withContext(NonCancellable) {
                rawOff(gapMs)
                val rest = mutableListOf(Protocol.liveHrStop("1e") to "live heart rate stop 1e 02")
                for (kind in listOf(MeasureKind.SPO2, MeasureKind.STRESS, MeasureKind.HRV)) {
                    rest.add(Protocol.measureStop(kind) to "measure ${kind.key} stop")
                }
                if (temperature) rest.add(Protocol.measureStop(MeasureKind.TEMPERATURE) to "measure temperature stop")
                for ((packet, what) in rest) {
                    if (gone.isCompleted) break
                    delay(gapMs)
                    writeStop(packet, what)
                }
            }
        }
    }

    /** After the off: true if a1 packets are still arriving. Null if the ring went away. */
    private suspend fun rawStillStreaming(queue: Channel<ByteArray>, settleMs: Long, checkMs: Long): Boolean? {
        delay(settleMs)
        while (queue.tryReceive().isSuccess) Unit
        val began = timeSource.markNow()
        try {
            while (true) {
                val left = checkMs - began.elapsedNow().inWholeMilliseconds
                val packet = next(queue, left) ?: return false
                if (isRawPacket(packet) && !isRawRefusal(packet)) {
                    event("raw stream: packets are STILL arriving after the off sequence")
                    return true
                }
            }
        } catch (e: RingError) {
            return null
        }
    }

    // -- on-demand measurements --

    /**
     * One on-demand measurement (SpO2, stress, HRV or temperature): a port of
     * measure() in ble.py.
     *
     * start 69 <type> 01, keep-alive 69 <type> 03 (every [keepaliveMs] and after
     * every [keepalivePackets] replies; never into the silence after a value, and
     * one packet late if it falls due on a value), stop 6a <type> 00 00. Replies
     * are 69 <type> <err> <value>, about one a second, value 0 = still measuring
     * (SpO2 sends ~50 of those first, HRV on an R09 ~114).
     *
     * It ends when
     *   - the same plausible value arrived in [hold] consecutive packets ("value"),
     *   - a plausible value arrived and the ring then sent nothing for [settleMs]
     *     ("single value": HRV sends one value and stops),
     *   - [timeoutMs] passed (default 90 s, HRV 150 s). The last plausible value
     *     seen, if any, is still returned, with confirmed false,
     *   - no reply at all came within [firstTimeoutMs] ("no data"), the ring
     *     answered with an error reply ("refused"), or it disconnected.
     *
     * [onPacket] is called for every reply. The stop packet is ALWAYS sent before
     * this returns or throws, as long as the ring is still connected, with one
     * retry if the write fails. The request lock is held throughout: nothing
     * else runs alongside.
     *
     * NOT checked here: whether the ring has the sensor. The caller must not ask
     * a ring that is not an R09 for TEMPERATURE (see MeasureSession).
     */
    suspend fun measure(
        kind: MeasureKind,
        timeoutMs: Long = measureTimeoutMs(kind),
        firstTimeoutMs: Long = MEASURE_FIRST_TIMEOUT_MS,
        keepaliveMs: Long = MEASURE_KEEPALIVE_MS,
        keepalivePackets: Int = MEASURE_KEEPALIVE_PACKETS,
        settleMs: Long = MEASURE_SETTLE_MS,
        hold: Int = MEASURE_HOLD,
        onPacket: ((MeasureSample) -> Unit)? = null,
    ): MeasureResult {
        val start = Protocol.measureStart(kind)
        require(timeoutMs > 0) { "timeoutMs must be more than 0, got $timeoutMs" }
        val result = MeasureResult(kind)
        // Firmware 1.0: the keep-alive is ignored (none is sent), status 03 is "no value"
        // (end at once), and 6a 01 follows the stop (sensor user 1). Older firmware: unchanged.
        val v1 = FirmwareRules.isV1(firmware)

        suspend fun body(queue: Channel<ByteArray>, elapsed: () -> Long): String {
            val begun = elapsed()
            var lastKeepalive = begun
            var lastPacket = begun
            var sinceKeepalive = 0
            var run = 0
            var heldBack = false // a keep-alive that was due when a value arrived, put off by one packet
            while (true) {
                val now = elapsed()
                if (now >= timeoutMs) return "timeout"
                // While a plausible value is pending (run > 0) the keep-alive timer is
                // off: the ring may have delivered its ONE result and gone quiet (HRV),
                // and a continue sent then could start the measurement again.
                var limit = timeoutMs
                if (run == 0 && !v1) limit = minOf(limit, lastKeepalive + keepaliveMs)
                if (result.samples.isEmpty()) {
                    limit = minOf(limit, begun + firstTimeoutMs)
                } else if (run > 0) {
                    limit = minOf(limit, lastPacket + settleMs)
                }
                val packet = next(queue, maxOf(limit - now, 1))
                if (packet == null) {
                    val later = elapsed()
                    if (result.samples.isEmpty() && later >= begun + firstTimeoutMs) {
                        event("measure ${kind.key}: no reply in $firstTimeoutMs ms")
                        return "no data"
                    }
                    if (run > 0 && later >= lastPacket + settleMs) return "single value"
                    if (!v1 && run == 0 && later < timeoutMs && later >= lastKeepalive + keepaliveMs) {
                        send { writeV1(Protocol.measureContinue(kind)) }
                        lastKeepalive = later
                        sinceKeepalive = 0
                    }
                    continue
                }
                if (Protocol.isErrorReply(packet)) {
                    if ((packet[0].toInt() and 0x7F) != Protocol.OP_MEASURE) continue
                    result.errorReplies.add(Protocol.toHex(packet))
                    event("measure ${kind.key}: error reply")
                    return "refused"
                }
                val reply = Protocol.parseMeasure(packet)
                if (reply == null || reply.kind != kind) continue // a heart-rate packet or another type: not ours
                val at = elapsed()
                lastPacket = at
                val sample = MeasureSample(reply, at)
                result.samples.add(sample)
                if (v1 && reply.error == FirmwareRules.STATUS_NO_VALUE) {
                    onPacket?.invoke(sample)
                    event("measure ${kind.key}: no value (status 03)")
                    return "no value"
                }
                sinceKeepalive++
                if (reply.plausible) {
                    run = if (reply.value == result.raw && run > 0) run + 1 else 1
                    result.raw = reply.value
                    result.value = Protocol.measureValue(kind, reply.value)
                } else {
                    run = 0
                }
                onPacket?.invoke(sample)
                if (run >= hold) {
                    result.confirmed = true
                    return "value"
                }
                if (!v1 && (sinceKeepalive >= keepalivePackets || (run > 0 && at >= lastKeepalive + keepaliveMs))) {
                    if (run > 0 && !heldBack) {
                        // This may be the ring's one and only value. Wait for one more
                        // packet: if the ring is still sending, the keep-alive goes out then.
                        heldBack = true
                    } else {
                        send { writeV1(Protocol.measureContinue(kind)) }
                        lastKeepalive = elapsed()
                        sinceKeepalive = 0
                        heldBack = false
                    }
                }
            }
        }

        requestLock.withLock {
            quiet()
            val queue = Channel<ByteArray>(Channel.UNLIMITED)
            live = queue
            val started = timeSource.markNow()
            val elapsed = { started.elapsedNow().inWholeMilliseconds }
            try {
                try {
                    // from here on a stop is owed, even if the start write itself fails
                    send { writeV1(start) }
                    event("measure ${kind.key}: started")
                    result.ended = body(queue, elapsed)
                } catch (e: RingError) {
                    if (!gone.isCompleted) throw e
                    result.ended = "disconnected"
                } finally {
                    withContext(NonCancellable) {
                        writeStop(Protocol.measureStop(kind), "measure ${kind.key} stop")
                        // 1.0, a session the app abandoned (timed out, no reply, refused, cut short): release sensor
                        // user 1 too; 6a 01 is on the allow-list. A session
                        // that ended by itself (a value, or status 03) needs no second stop.
                        if (v1 && kind.type != Protocol.MEASURE_TYPE_HR && result.ended !in ENDED_BY_RING) {
                            writeStop(Protocol.liveHrStop("69"), "sensor user 1 stop (6a 01)")
                        }
                    }
                }
            } finally {
                live = null
            }
        }
        return result
    }

    // -- high level --

    /** Read one measurement setting. Null if the ring does not answer (or answers oddly). */
    suspend fun readSetting(kind: SettingKind, timeoutMs: Long = 5000): SettingState? {
        val packet = Protocol.settingReadRequest(kind)
        val reply = requestWhere(packet, timeoutMs, replyTo(kind.opcode, *settingHead(kind, read = true)))
        if (reply == null || Protocol.isErrorReply(reply)) return null
        return try {
            Protocol.parseSettingReply(reply)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /**
     * Write one measurement setting; true when the ring acknowledged it (its write
     * echo, never a late read reply). [intervalMinutes] is for HR only.
     */
    suspend fun writeSetting(
        kind: SettingKind,
        enabled: Boolean,
        intervalMinutes: Int? = null,
        timeoutMs: Long = SINGLE_REPLY_TIMEOUT_MS,
    ): Boolean {
        val packet = Protocol.settingWriteRequest(kind, enabled, intervalMinutes)
        val reply = requestWhere(packet, timeoutMs, replyTo(kind.opcode, *settingHead(kind, read = false)))
        return reply != null && !Protocol.isErrorReply(reply)
    }

    suspend fun readGoals(timeoutMs: Long = 5000): Goals? {
        val reply = requestWhere(Protocol.goalsReadRequest(), timeoutMs, replyTo(Protocol.OP_GOALS, 0x01))
        if (reply == null || Protocol.isErrorReply(reply)) return null
        return Protocol.parseGoals(reply)
    }

    /** `21 02`: true when the ring echoed the write. The allow-list bounds apply. */
    suspend fun writeGoals(g: Goals, timeoutMs: Long = SINGLE_REPLY_TIMEOUT_MS): Boolean {
        val reply = requestWhere(Protocol.goalsWriteRequest(g), timeoutMs, replyTo(Protocol.OP_GOALS, 0x02))
        return reply != null && !Protocol.isErrorReply(reply)
    }

    /** `0a 01`: time format, units and the body profile. */
    suspend fun readProfile(timeoutMs: Long = SINGLE_REPLY_TIMEOUT_MS): Profile? {
        val reply = requestWhere(Protocol.profileReadRequest(), timeoutMs, replyTo(Protocol.OP_PROFILE, 0x01))
        if (reply == null || Protocol.isErrorReply(reply)) return null
        return Protocol.parseProfile(reply)
    }

    /** `0a 02`: true when the ring answered `0a 02 ..`. */
    suspend fun writeProfile(p: Profile, timeoutMs: Long = SINGLE_REPLY_TIMEOUT_MS): Boolean {
        val reply = requestWhere(Protocol.profileWriteRequest(p), timeoutMs, replyTo(Protocol.OP_PROFILE, 0x02))
        return reply != null && !Protocol.isErrorReply(reply)
    }

    /** `3b 01 01`: the tap mode. Only a reply `3b 01 01 ..` counts (never a write echo). Null = no reply. */
    suspend fun readTapMode(timeoutMs: Long = GESTURE_REPLY_TIMEOUT_MS): TapModeState? {
        val reply = requestWhere(Protocol.tapModeReadRequest(), timeoutMs, replyTo(Protocol.OP_GESTURE, 0x01, 0x01))
        if (reply == null || Protocol.isErrorReply(reply)) return null
        return Protocol.parseTapMode(reply)
    }

    /**
     * `3b 02 01 <mode> 00`: true when the echo `3b 02 01 <mode>` came back. A late
     * read reply (`3b 01 01 ..`) or the echo of another mode does not count. One
     * attempt; the caller (the gesture engine) owns the retries.
     */
    suspend fun writeTapMode(mode: Int, timeoutMs: Long = GESTURE_REPLY_TIMEOUT_MS): Boolean {
        val packet = Protocol.tapModeWriteRequest(mode)
        val reply = requestWhere(packet, timeoutMs, replyTo(Protocol.OP_GESTURE, 0x02, 0x01, mode and 0xFF))
        return reply != null && !Protocol.isErrorReply(reply)
    }

    /**
     * `02 04` / `02 06`: shake-for-photo on / off. The ring answers `02 00`; it does not
     * answer while charging ([ShakeResult.NO_REPLY]). The shake push `02 02` never
     * counts as the answer.
     */
    suspend fun setShake(on: Boolean, timeoutMs: Long = GESTURE_REPLY_TIMEOUT_MS): ShakeResult {
        val reply = requestWhere(Protocol.shakeRequest(on), timeoutMs) { answers(it, Protocol.OP_SHAKE) }
            ?: return ShakeResult.NO_REPLY
        return if (Protocol.isErrorReply(reply)) ShakeResult.REFUSED else ShakeResult.OK
    }

    /** `a0`: hardware status (battery millivolts and the rest). */
    suspend fun hwStatus(timeoutMs: Long = SINGLE_REPLY_TIMEOUT_MS): DeviceStatus? {
        val reply = request(Protocol.hwStatusRequest(), Protocol.OP_HW_STATUS, timeoutMs) ?: return null
        return Protocol.parseHwStatus(reply)
    }

    /** `48`: today's running totals. */
    suspend fun todayTotals(timeoutMs: Long = SINGLE_REPLY_TIMEOUT_MS): TodayTotals? {
        val reply = request(Protocol.todayTotalsRequest(), Protocol.OP_TODAY, timeoutMs)
        if (reply == null || Protocol.isErrorReply(reply)) return null
        return Protocol.parseTodayTotals(reply)
    }

    /** `93`: the firmware version string (an ack, then the string). Null if it did not come. */
    suspend fun firmwareVersion(
        timeoutMs: Long = MULTI_TOTAL_TIMEOUT_MS,
        idleTimeoutMs: Long = MULTI_IDLE_TIMEOUT_MS,
    ): String? {
        val collector = FirmwareVersionCollector()
        collect(Protocol.firmwareVersionRequest(), Protocol.OP_FW_VERSION, collector, timeoutMs, idleTimeoutMs)
        return collector.version
    }

    /** `9e`: the model string the ring reports (zero-padded ASCII). */
    suspend fun modelString(timeoutMs: Long = SINGLE_REPLY_TIMEOUT_MS): String? {
        val reply = request(Protocol.modelRequest(), Protocol.OP_MODEL, timeoutMs) ?: return null
        if ((reply[0].toInt() and 0xFF) != Protocol.OP_MODEL) return null
        return Protocol.parseAscii(reply, 1).ifEmpty { null }
    }

    /** `3c`: the fixed feature bitmap, as the whole reply packet. */
    suspend fun features(timeoutMs: Long = SINGLE_REPLY_TIMEOUT_MS): ByteArray? {
        val reply = request(Protocol.featuresRequest(), Protocol.OP_FEATURES, timeoutMs)
        if (reply == null || Protocol.isErrorReply(reply)) return null
        return reply
    }

    /**
     * `c3 01` (fast link) / `c3 02` (normal). The ring sends no reply: write it under
     * the request lock, then wait [settleMs]. Only `c3 01 00` / `c3 02 00` exist
     * (a non-zero byte 2 disconnects; the allow-list refuses it).
     */
    suspend fun linkSpeed(fast: Boolean, settleMs: Long = LINK_SPEED_SETTLE_MS) {
        requestLock.withLock {
            send { writeV1(Protocol.linkSpeedRequest(fast)) }
            event("link speed ${if (fast) "fast (c3 01)" else "normal (c3 02)"} requested")
            delay(settleMs)
        }
    }

    /**
     * One `77` sport command. Only `77 <same sub> ..` or the "no session" form `77 00`
     * answers it. A START that gets no `77` reply while `78` status pushes arrive was
     * refused because the ring is charging.
     */
    suspend fun sport(cmd: SportCommand, type: Int = 0, timeoutMs: Long = SINGLE_REPLY_TIMEOUT_MS): SportReply {
        val packet = Protocol.sportRequest(cmd, type)
        val pushesBefore = sportPushes
        val reply = requestWhere(packet, timeoutMs) { p ->
            answers(p, Protocol.OP_SPORT) &&
                (Protocol.isErrorReply(p) || (p[1].toInt() and 0xFF).let { it == cmd.sub || it == 0 })
        }
        if (reply == null) {
            val charging = cmd == SportCommand.START && sportPushes > pushesBefore
            return SportReply(cmd, answered = false, sessionExists = false, startRaw = null, refusedCharging = charging, rawHex = null)
        }
        if (Protocol.isErrorReply(reply)) {
            return SportReply(
                cmd, answered = true, sessionExists = false, startRaw = null, refusedCharging = false,
                rawHex = Protocol.toHex(reply),
            )
        }
        val sub = reply[1].toInt() and 0xFF
        val withTime = sub == cmd.sub && (cmd == SportCommand.START || cmd == SportCommand.QUERY)
        val start = if (withTime) {
            (0 until 4).fold(0L) { acc, i -> acc or ((reply[3 + i].toLong() and 0xFF) shl (8 * i)) }
        } else {
            null
        }
        return SportReply(
            cmd, answered = true, sessionExists = sub != 0, startRaw = start, refusedCharging = false,
            rawHex = Protocol.toHex(reply),
        )
    }

    suspend fun battery(): BatteryInfo? {
        val reply = request(Protocol.batteryRequest(), Protocol.OP_BATTERY)
        if (reply == null || Protocol.isErrorReply(reply)) return null
        return Protocol.parseBattery(reply)
    }

    /** Set the ring clock to LOCAL wall-clock time; the reply is the capability bitmap. */
    suspend fun setTime(now: LocalDateTime): Capabilities? {
        event("set-time local=$now")
        val reply = request(Protocol.setTimeRequest(now), Protocol.OP_SET_TIME)
        if (reply == null || Protocol.isErrorReply(reply)) return null
        return Protocol.parseSetTimeReply(reply)
    }

    /**
     * [setTime], then the big-data gate: the ring's `2f`
     * (sent before the reply) sets [payloadSize]. If it is below 0xb6 and the MTU is
     * 185..255, wait [resendPauseMs] and send `01` once more (idempotent within the same
     * 15-minute slot), then re-check. With an MTU of 256 or more a re-send cannot help
     * (the ring keeps only the low byte of MTU - 3) and is skipped; [bulkProblem] says so.
     */
    suspend fun setTimeAndCheckBulk(now: LocalDateTime, resendPauseMs: Long = MTU_RESEND_PAUSE_MS): Capabilities? {
        val caps = setTime(now)
        val n = payloadSize
        val m = mtu
        val small = n == null || n < Protocol.PAYLOAD_SIZE_BULK_MIN
        if (hasBigData && small && m != null && m in MTU_RESEND_MIN..MTU_RESEND_MAX) {
            event("packet size ${n ?: "none"} is too small for big data at MTU $m; sending 01 once more")
            delay(resendPauseMs)
            return setTime(now) ?: caps
        }
        bulkProblem?.let { event("big data off: $it") }
        return caps
    }

    /** Flash the LED. The docs list no reply; anything that does arrive is logged. */
    suspend fun find() {
        request(Protocol.findDeviceRequest(), Protocol.OP_FIND_DEVICE, timeoutMs = 1000)
    }
}

/**
 * What one `77` command got back. [answered]: a `77` reply (or error reply) came.
 * [sessionExists]: the reply was `77 <sub>`, not `77 00` ("no session"). [startRaw]:
 * the session start (UTC+8 epoch) from the START / QUERY reply. [refusedCharging]:
 * a START answered only by `78` pushes (the ring is charging).
 */
data class SportReply(
    val command: SportCommand,
    val answered: Boolean,
    val sessionExists: Boolean,
    val startRaw: Long?,
    val refusedCharging: Boolean,
    val rawHex: String?,
)

/** What [RingConnection.liveHeartRate] did. */
class LiveResult {
    /** The method that delivered packets ("1e" / "69"); null if neither did. */
    var method: String? = null

    /** Methods started, in order. */
    val tried: MutableList<String> = mutableListOf()

    /** Packets received, zeros and errors included. */
    var packets: Int = 0

    /** Packets that carried a real value (non-zero bpm, no error). */
    var valid: Int = 0

    /** Hex of each error reply (9e ee .. / e9 ee ..). */
    val errorReplies: MutableList<String> = mutableListOf()

    /** "completed" (the time was up) | "disconnected" | "refused" | "no data" */
    var ended: String = "completed"

    /** Times a method was started again because its stream had gone silent (or, on firmware 1.0, had closed). */
    var restarts: Int = 0

    /** Firmware 1.0, `69 01`: sessions that ended with status 03 ("no value"). */
    var noValues: Int = 0
}

/** Packets per second from a count and its first / last arrival: (n - 1) / (last - first). Null below two packets. */
fun packetRate(count: Int, firstMs: Long, lastMs: Long): Double? =
    if (count < 2 || lastMs <= firstMs) null else (count - 1) * 1000.0 / (lastMs - firstMs)

/** What [RingConnection.rawStream] did. Times are milliseconds since the session started. */
class RawResult(val shortForm: Boolean = false, val withHr: Boolean = false) {
    /** a1 packets received while the stream was on, per kind ("spo2", "ppg", "accel", "unknown"). */
    val counts: MutableMap<String, Int> = linkedMapOf()
    private val firstAt = HashMap<String, Long>()
    private val lastAt = HashMap<String, Long>()
    private var firstAny = 0L
    private var lastAny = 0L

    /** Every a1 packet, all kinds. */
    var packets: Int = 0
        private set

    /** "completed" (the time was up) | "stopped" | "disconnected" | "refused" | "no data" */
    var ended: String = "completed"

    /** Hex of an a1 ee .. / a1 ff .. reply, if the ring refused. */
    val errorReplies: MutableList<String> = mutableListOf()

    /**
     * After the off sequence (sent a second time if needed): true = a1 packets
     * kept arriving, false = it went quiet, null = not checked.
     */
    var stillStreaming: Boolean? = null

    /** withHr only: the 1e packets that arrived alongside, and how many carried a real value. */
    var hrPackets: Int = 0
        private set
    var hrValid: Int = 0
        private set
    private var hrFirst = 0L
    private var hrLast = 0L
    val hrErrorReplies: MutableList<String> = mutableListOf()

    internal fun count(kind: String, atMs: Long) {
        if (packets == 0) firstAny = atMs
        lastAny = atMs
        packets++
        if (kind !in counts) firstAt[kind] = atMs
        lastAt[kind] = atMs
        counts[kind] = (counts[kind] ?: 0) + 1
    }

    internal fun countHr(valid: Boolean, atMs: Long) {
        if (hrPackets == 0) hrFirst = atMs
        hrLast = atMs
        hrPackets++
        if (valid) hrValid++
    }

    /** Observed packets per second of one kind; null below two packets. */
    fun rate(kind: String): Double? = packetRate(counts[kind] ?: 0, firstAt[kind] ?: 0, lastAt[kind] ?: 0)

    /** Observed a1 packets per second, all kinds together. */
    val rawRate: Double? get() = packetRate(packets, firstAny, lastAny)

    val hrRate: Double? get() = packetRate(hrPackets, hrFirst, hrLast)
}

/** One measurement reply, as handed to onPacket. */
data class MeasureSample(val measure: Measure, val elapsedMs: Long)

/** What [RingConnection.measure] did. */
class MeasureResult(val kind: MeasureKind) {
    /** The result in display units (% / ms / degrees C); null if there was none. */
    var value: Double? = null

    /** ... and as the byte the ring sent. */
    var raw: Int? = null

    /** True: the value was held for MEASURE_HOLD consecutive packets. */
    var confirmed: Boolean = false

    /**
     * "value" (held), "single value" (a value, then the ring went quiet), "timeout",
     * "no data" (no reply at all), "refused" (error reply), "disconnected",
     * "no value" (firmware 1.0: status 03, the ring could not measure)
     */
    var ended: String = "timeout"

    /** Every reply, zeros and errors included. */
    val samples: MutableList<MeasureSample> = mutableListOf()
    val errorReplies: MutableList<String> = mutableListOf()

    /** Replies that said "still measuring" (value 0, no error flag). */
    val zeroFrames: Int get() = samples.count { it.measure.value == 0 && it.measure.error == 0 }

    val firstValueMs: Long? get() = samples.firstOrNull { it.measure.plausible }?.elapsedMs

    /** Every non-zero u16 at bytes 6..7 (the unreplicated inter-beat-interval report). */
    val ibiValues: List<Int> get() = samples.map { it.measure.ibiMs }.filter { it != 0 }

    /** True if [value] is a result the ring settled on (not just the last thing seen at a timeout). */
    val final: Boolean get() = value != null && (ended == "value" || ended == "single value")
}

/** A raw-stream packet (a1 ..), the `a1 ee` / `a1 ff` refusals included. */
internal fun isRawPacket(packet: ByteArray): Boolean =
    packet.size == Protocol.PACKET_LEN && (packet[0].toInt() and 0xFF) == Protocol.OP_RAW

/**
 * The ring's refusal of an a1 command: `a1 ee`, or `a1 ff` (what RT09CR2 firmware
 * answers while charging or for an unknown sub-command). Not a sample, not a stray packet.
 */
internal fun isRawRefusal(packet: ByteArray): Boolean {
    if (!isRawPacket(packet)) return false
    val sub = packet[1].toInt() and 0xFF
    return sub == 0xEE || sub == 0xFF
}

/** A packet for the live session: a 1e / 69 reading, or the error reply to one (9e ee / e9 ee). */
internal fun isLivePacket(packet: ByteArray): Boolean {
    if (packet.size != Protocol.PACKET_LEN) return false
    val first = packet[0].toInt() and 0xFF
    val opcode = if (Protocol.isErrorReply(packet)) first and 0x7F else first
    return opcode == Protocol.OP_LIVE_HR || opcode == Protocol.OP_MEASURE
}

/**
 * Only a 16-byte packet can be a reply: the reply opcode itself, or its error reply.
 * Opcode 02 (shake) is answered by `02 00` only: `02 02` is the shake push.
 */
internal fun answers(packet: ByteArray, replyOpcode: Int): Boolean {
    if (packet.size != Protocol.PACKET_LEN) return false
    val op = packet[0].toInt() and 0xFF
    if (op == replyOpcode) {
        return replyOpcode != Protocol.OP_SHAKE || packet[1].toInt() == 0x00
    }
    return Protocol.isErrorReply(packet) && (op and 0x7F) == replyOpcode
}

/** The exact reply rule: opcode [op] followed by the bytes [head] from index 1, or the error reply of [op]. */
internal fun replyTo(op: Int, vararg head: Int): (ByteArray) -> Boolean = { p ->
    p.size == Protocol.PACKET_LEN && (
        ((p[0].toInt() and 0xFF) == op && head.indices.all { (p[1 + it].toInt() and 0xFF) == head[it] }) ||
            (Protocol.isErrorReply(p) && (p[0].toInt() and 0x7F) == op)
        )
}

/** The bytes after the opcode that a setting's read reply / write echo starts with. */
internal fun settingHead(kind: SettingKind, read: Boolean): IntArray {
    val sub = if (read) 0x01 else 0x02
    return if (kind == SettingKind.TEMPERATURE) intArrayOf(0x03, sub) else intArrayOf(sub)
}

/** `2f n`: the ring's packet size, with a valid checksum. */
internal fun isPacketSize(packet: ByteArray): Boolean =
    packet.size == Protocol.PACKET_LEN && (packet[0].toInt() and 0xFF) == Protocol.OP_PACKET_SIZE &&
        Protocol.verifyPacket(packet)

/**
 * A big-data status frame of [command]: `bc <command> 01 00 <crc> <s>` (one payload
 * byte, CRC right). The `12 d` "no record" answer has the same shape (payload = d).
 */
fun isBigDataStatus(frame: ByteArray, command: Int): Boolean =
    frame.size == Protocol.BIGDATA_HEADER_LEN + 1 && (frame[0].toInt() and 0xFF) == Protocol.OP_BIGDATA &&
        (frame[1].toInt() and 0xFF) == command && frame[2].toInt() == 1 && frame[3].toInt() == 0 &&
        Protocol.bigDataCrcOk(frame)

private fun h2(value: Int): String = value.toString(16).padStart(2, '0')
