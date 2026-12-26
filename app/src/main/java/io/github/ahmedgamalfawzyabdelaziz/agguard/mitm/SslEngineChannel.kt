package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLException

/**
 * Server-side TLS termination over an existing socket's streams, using an
 * [SSLEngine] instead of a layered SSLSocket.
 *
 * Why not `SSLSocketFactory.createSocket(socket, consumedStream, autoClose)`?
 * That overload is exactly designed for replaying a peeked ClientHello, but
 * Android's Conscrypt does not implement it (it throws
 * [UnsupportedOperationException]); only the hostname variant exists.
 * SSLEngine is supported everywhere and lets us feed the peeked prefix in as
 * the first network bytes.
 *
 * Threading model: one reader thread calls [readPlaintext], one writer
 * thread calls [writePlaintext] (the usual relay pair). Buffer ownership is
 * split by direction (network-in/application-in belong to the reader,
 * network-out to the writer); the engine itself is only touched under a
 * lock, and network writes are serialized so post-handshake records
 * generated on the read side (session tickets, KeyUpdate responses) cannot
 * interleave with application data from the writer. [handshake] runs on a
 * single thread before relaying starts.
 *
 * The caller owns the socket: timeouts are set on it directly, and closing
 * the socket is the caller's job. [close] only sends close_notify.
 */
class SslEngineChannel(
    private val engine: SSLEngine,
    private val networkInput: InputStream,
    private val networkOutput: OutputStream,
    initialNetworkBytes: ByteArray,
) {
    private val engineLock = Any()
    private val outputLock = Any()

    // Invariant between calls: netIn and appIn are in read mode
    // (position..limit = unconsumed bytes). Reader-thread only.
    private var netIn: ByteBuffer = ByteBuffer.allocate(
        maxOf(engine.session.packetBufferSize, initialNetworkBytes.size),
    ).apply {
        put(initialNetworkBytes)
        flip()
    }
    private var appIn: ByteBuffer = ByteBuffer.allocate(
        engine.session.applicationBufferSize,
    ).apply { flip() } // empty, read mode

    // Writer-thread only (plus handshake / post-handshake wraps, which take
    // outputLock), always in write mode between calls.
    private var netOut: ByteBuffer = ByteBuffer.allocate(engine.session.packetBufferSize)

    @Volatile
    private var closeReceived = false

    @Volatile
    private var closed = false

    // Bounded handshake trace (status transitions only, no hosts or
    // payload) so a handshake failure can be diagnosed from the
    // shareable diagnostics log instead of guessing.
    private val traceEvents = ArrayDeque<String>()

    private fun trace(event: String) {
        synchronized(traceEvents) {
            traceEvents.addLast(event)
            while (traceEvents.size > 32) traceEvents.removeFirst()
        }
    }

    fun traceSnapshot(): String =
        synchronized(traceEvents) { traceEvents.joinToString(" ") }

    /**
     * Runs the TLS handshake to completion, consuming the initial prefix
     * first. Throws [SSLException] / [IOException] on failure (including
     * the client rejecting our certificate, e.g. pinning or user CAs not
     * trusted by that app). Application data that arrives pipelined with
     * the handshake is buffered for [readPlaintext], never dropped.
     */
    fun handshake() {
        engine.beginHandshake()
        // Drive the handshake from the HandshakeStatus returned by each
        // wrap/unwrap result, never by polling engine.handshakeStatus:
        // NEED_UNWRAP_AGAIN (TLS 1.3, engine-buffered handshake data) is
        // only reported in results -- getHandshakeStatus() reports
        // NEED_UNWRAP instead, and acting on that by reading the network
        // deadlocks (the client waits for our flight, we wait for the
        // client) until the socket timeout. NEED_UNWRAP_AGAIN also does
        // not exist in Android's HandshakeStatus enum, so it is matched
        // by name throughout this class.
        var status = engine.handshakeStatus
        while (status != SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING &&
            status != SSLEngineResult.HandshakeStatus.FINISHED
        ) {
            status = when {
                status == SSLEngineResult.HandshakeStatus.NEED_WRAP ->
                    wrapEmpty()
                status == SSLEngineResult.HandshakeStatus.NEED_UNWRAP ||
                    status.name == "NEED_UNWRAP_AGAIN" ->
                    unwrapOnce(
                        throwOnEof = true,
                        unwrapBufferedFirst = status.name == "NEED_UNWRAP_AGAIN",
                    ) ?: throw SSLException("EOF during TLS handshake")
                status == SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                    runDelegatedTasks()
                    engine.handshakeStatus
                }
                else -> return
            }
        }
    }

    /**
     * Reads decrypted application data. Returns the number of bytes copied
     * into [buffer], or -1 on close_notify / network EOF. Blocks on the
     * network stream; socket timeouts propagate as
     * [java.net.SocketTimeoutException] with channel state intact.
     */
    fun readPlaintext(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            if (appIn.hasRemaining()) {
                val count = minOf(length, appIn.remaining())
                appIn.get(buffer, offset, count)
                return count
            }
            if (closeReceived) return -1
            if (unwrapOnce(throwOnEof = false) == null) {
                // Network EOF with nothing decrypted pending.
                return -1
            }
        }
    }

    /**
     * Encrypts and writes application data, flushing to the network.
     *
     * Large writes (downloads) grow [netOut] lazily to 80KB once and
     * accumulate several TLS records before one flush, instead of a
     * socket write + flush per ~16KB record. Small writes keep the
     * packet-sized buffer and behave exactly as before. The flush at
     * the end of the call always happens, so nothing is held back
     * waiting for more data.
     */
    fun writePlaintext(buffer: ByteArray, offset: Int, length: Int) {
        val source = ByteBuffer.wrap(buffer, offset, length)
        synchronized(outputLock) {
            if (length > LARGE_WRITE_BYTES &&
                netOut.capacity() < LARGE_NET_OUT_BYTES
            ) {
                // Between calls netOut is empty (write mode, flushed),
                // so replacing it drops nothing.
                netOut = ByteBuffer.allocate(LARGE_NET_OUT_BYTES)
            }
            netOut.clear()
            try {
                while (source.hasRemaining()) {
                    if (netOut.position() > 0 &&
                        netOut.remaining() < engine.session.packetBufferSize
                    ) {
                        // Not room for another full record: flush the
                        // accumulated ones and keep encrypting.
                        flushNetOut()
                    }
                    val result = synchronized(engineLock) {
                        engine.wrap(source, netOut)
                    }
                    when (result.status) {
                        SSLEngineResult.Status.OK -> Unit // accumulate
                        SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                            if (netOut.position() > 0) {
                                // Flush what accumulated, then retry the
                                // same source bytes into the empty buffer.
                                flushNetOut()
                            } else {
                                // One record alone exceeds the buffer.
                                growNetOut()
                            }
                        }
                        SSLEngineResult.Status.CLOSED -> {
                            flushNetOut()
                            throw SSLException("TLS engine closed while writing")
                        }
                        SSLEngineResult.Status.BUFFER_UNDERFLOW ->
                            throw SSLException("Unexpected BUFFER_UNDERFLOW on wrap")
                    }
                    if (result.bytesConsumed() == 0 && result.bytesProduced() == 0 &&
                        result.status == SSLEngineResult.Status.OK
                    ) {
                        // Flush first: driveUnwrapAgain/wrapFlight reuse
                        // netOut, and the peer should not wait on us.
                        flushNetOut()
                        if (result.handshakeStatus.name == "NEED_UNWRAP_AGAIN") {
                            // TLS 1.3 post-handshake data buffered inside
                            // the engine must be unwrapped before wrap can
                            // progress. The reader may be blocked on the
                            // network, so drive one empty unwrap here
                            // instead of spinning forever.
                            driveUnwrapAgain()
                        } else {
                            // No progress: pending post-handshake data was
                            // flushed (or the engine needs inbound data the
                            // reader owns). Avoid spinning; the next wrap
                            // will make progress once the reader processes
                            // inbound records.
                            Thread.yield()
                        }
                        netOut.clear()
                    }
                }
            } finally {
                flushNetOut()
            }
        }
    }

    /** Sends close_notify (best effort, idempotent). Does not close streams. */
    fun close() {
        synchronized(outputLock) {
            if (closed) return
            closed = true
            try {
                synchronized(engineLock) { engine.closeOutbound() }
                // Wrap until the engine reports the close_notify is out;
                // bounded so a stuck engine cannot hang the relay teardown.
                // On TLS 1.3 the first wrap after closeOutbound() may
                // produce nothing and report NEED_UNWRAP_AGAIN (post-
                // handshake data buffered inside the engine); that data
                // must be unwrapped before close_notify is generated, or
                // the peer never sees EOF and both sides deadlock.
                repeat(16) {
                    netOut.clear()
                    val result = synchronized(engineLock) {
                        engine.wrap(EMPTY_BUFFER.duplicate(), netOut)
                    }
                    flushNetOut()
                    if (result.status == SSLEngineResult.Status.CLOSED ||
                        synchronized(engineLock) { engine.isOutboundDone }
                    ) {
                        return
                    }
                    if (result.handshakeStatus.name == "NEED_UNWRAP_AGAIN") {
                        driveUnwrapAgain()
                    } else if (result.bytesProduced() == 0) {
                        // Engine is waiting for the peer's close_notify;
                        // the caller half-closes the socket, which gives
                        // the peer its EOF.
                        return
                    }
                }
            } catch (_: Exception) {
                // Peer already gone; teardown continues with socket close.
            }
        }
    }

    // -------------------------------------------------------------- internals

    /**
     * One unwrap step: decrypts from netIn into appIn, reading more network
     * bytes when the buffered record is incomplete, and driving any
     * NEED_TASK / NEED_WRAP / NEED_UNWRAP_AGAIN the result reports.
     * Returns the last result's handshake status, or null only on network
     * EOF when [throwOnEof] is false.
     */
    private fun unwrapOnce(
        throwOnEof: Boolean,
        unwrapBufferedFirst: Boolean = false,
    ): SSLEngineResult.HandshakeStatus? {
        // An empty-source unwrap is only safe when a previous result
        // reported NEED_UNWRAP_AGAIN (the engine holds a complete record
        // internally: application data pipelined with the client Finished,
        // a session ticket, close_notify). Blindly unwrapping empty
        // mid-handshake makes the JDK engine throw SSLHandshakeException
        // instead of reporting BUFFER_UNDERFLOW. Within this call, the
        // NEED_UNWRAP_AGAIN / BUFFER_OVERFLOW branches below re-arm
        // tryBuffered based on actual results.
        var tryBuffered = unwrapBufferedFirst
        var noProgressUnwrapAgain = 0
        while (true) {
            if (!netIn.hasRemaining() && !tryBuffered) {
                if (!readNetwork()) {
                    if (throwOnEof) throw SSLException("EOF during TLS handshake")
                    closeReceived = true
                    return null
                }
                continue
            }
            tryBuffered = false
            appIn.compact() // write mode, pending plaintext preserved at front
            val result = try {
                synchronized(engineLock) { engine.unwrap(netIn, appIn) }
            } finally {
                appIn.flip() // back to read mode whatever happened
            }
            trace(
                "unwrap:${result.status}/${result.handshakeStatus}" +
                    "/c${result.bytesConsumed()}/p${result.bytesProduced()}",
            )
            when (result.status) {
                SSLEngineResult.Status.OK,
                SSLEngineResult.Status.CLOSED,
                -> {
                    if (result.status == SSLEngineResult.Status.CLOSED ||
                        synchronized(engineLock) { engine.isInboundDone }
                    ) {
                        closeReceived = true
                    }
                    val progressed =
                        result.bytesConsumed() > 0 || result.bytesProduced() > 0
                    var status = result.handshakeStatus
                    // Drive result-reported states before returning: the
                    // caller (handshake loop / readPlaintext) must never
                    // have to poll engine.handshakeStatus, which does not
                    // report NEED_UNWRAP_AGAIN.
                    var guard = 0
                    while (guard++ < MAX_UNWRAP_AGAIN) {
                        status = when {
                            status ==
                                SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                                runDelegatedTasks()
                                engine.handshakeStatus
                            }
                            status ==
                                SSLEngineResult.HandshakeStatus.NEED_WRAP ->
                                wrapFlight()
                            else -> break
                        }
                    }
                    if (status.name == "NEED_UNWRAP_AGAIN" &&
                        (progressed || ++noProgressUnwrapAgain <= MAX_UNWRAP_AGAIN)
                    ) {
                        // More engine-buffered data to process; unwrap
                        // again without reading the network first.
                        if (progressed) noProgressUnwrapAgain = 0
                        tryBuffered = true
                        continue
                    }
                    if (!progressed &&
                        status != SSLEngineResult.HandshakeStatus.NEED_WRAP
                    ) {
                        // Incomplete record (or nothing buffered): need
                        // more network bytes.
                        if (!readNetwork()) {
                            if (throwOnEof) {
                                throw SSLException("EOF during TLS handshake")
                            }
                            closeReceived = true
                            return null
                        }
                        continue
                    }
                    return status
                }
                SSLEngineResult.Status.BUFFER_UNDERFLOW -> {
                    if (!readNetwork()) {
                        if (throwOnEof) throw SSLException("EOF during TLS handshake")
                        closeReceived = true
                        return null
                    }
                }
                SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                    growAppIn()
                    tryBuffered = true
                }
            }
        }
    }

    /**
     * Wraps empty-source records until the engine no longer reports
     * NEED_WRAP (a full handshake flight, session tickets, a KeyUpdate
     * response), flushing each record. Returns the last wrap result's
     * handshake status, which may be NEED_UNWRAP_AGAIN.
     */
    private fun wrapFlight(): SSLEngineResult.HandshakeStatus {
        var status = wrapEmpty()
        var guard = 0
        while (status == SSLEngineResult.HandshakeStatus.NEED_WRAP &&
            guard++ < MAX_UNWRAP_AGAIN
        ) {
            status = wrapEmpty()
        }
        return status
    }

    /**
     * Drives empty unwraps to release TLS 1.3 post-handshake data the
     * engine has buffered internally (NEED_UNWRAP_AGAIN), from the writer /
     * close path where the reader thread may be blocked on the network.
     * Only engine-internal data is processed -- no network bytes are
     * consumed and the reader's buffers are untouched. Any plaintext
     * produced here arrived after the response was already being
     * written/closed, so it is discarded with the closing connection.
     */
    private fun driveUnwrapAgain() {
        val scratch = ByteBuffer.allocate(engine.session.applicationBufferSize)
        var guard = 0
        while (guard++ < MAX_UNWRAP_AGAIN) {
            scratch.clear()
            val result = synchronized(engineLock) {
                engine.unwrap(EMPTY_BUFFER.duplicate(), scratch)
            }
            if (result.status == SSLEngineResult.Status.CLOSED ||
                synchronized(engineLock) { engine.isInboundDone }
            ) {
                closeReceived = true
            }
            var status = result.handshakeStatus
            if (status == SSLEngineResult.HandshakeStatus.NEED_TASK) {
                runDelegatedTasks()
                status = engine.handshakeStatus
            }
            if (status == SSLEngineResult.HandshakeStatus.NEED_WRAP) {
                status = wrapFlight()
            }
            if (status.name != "NEED_UNWRAP_AGAIN") return
        }
    }

    /**
     * Reads one chunk from the network into netIn (compacting first,
     * growing if a single record exceeds the buffer). Returns false on EOF.
     * Socket timeouts propagate with netIn restored to read mode.
     */
    private fun readNetwork(): Boolean {
        netIn.compact() // write mode
        try {
            if (!netIn.hasRemaining()) {
                val bigger = ByteBuffer.allocate(netIn.capacity() * 2)
                netIn.flip()
                bigger.put(netIn)
                netIn = bigger
            }
            val read = networkInput.read(
                netIn.array(),
                netIn.position(),
                netIn.remaining(),
            )
            if (read < 0) return false
            netIn.position(netIn.position() + read)
            return true
        } finally {
            netIn.flip() // read mode
        }
    }

    /** One empty-source wrap; returns the result's handshake status. */
    private fun wrapEmpty(): SSLEngineResult.HandshakeStatus {
        synchronized(outputLock) {
            while (true) {
                netOut.clear()
                val result = synchronized(engineLock) {
                    engine.wrap(EMPTY_BUFFER.duplicate(), netOut)
                }
                trace(
                    "wrap:${result.status}/${result.handshakeStatus}" +
                        "/c${result.bytesConsumed()}/p${result.bytesProduced()}",
                )
                when (result.status) {
                    SSLEngineResult.Status.OK -> {
                        flushNetOut()
                        return result.handshakeStatus
                    }
                    SSLEngineResult.Status.BUFFER_OVERFLOW -> growNetOut()
                    SSLEngineResult.Status.CLOSED -> {
                        flushNetOut()
                        return result.handshakeStatus
                    }
                    SSLEngineResult.Status.BUFFER_UNDERFLOW ->
                        return result.handshakeStatus
                }
            }
        }
    }

    /** Writes netOut (write mode) to the network and flushes. Caller holds outputLock. */
    private fun flushNetOut() {
        netOut.flip()
        if (netOut.hasRemaining()) {
            networkOutput.write(netOut.array(), netOut.position(), netOut.remaining())
            networkOutput.flush()
        }
        netOut.clear()
    }

    private fun growNetOut() {
        netOut = ByteBuffer.allocate(netOut.capacity() * 2)
    }

    private fun growAppIn() {
        // appIn is in read mode here; preserve pending plaintext.
        val bigger = ByteBuffer.allocate(appIn.capacity() * 2)
        bigger.put(appIn)
        bigger.flip()
        appIn = bigger
    }

    private fun runDelegatedTasks() {
        while (true) {
            val task = synchronized(engineLock) { engine.delegatedTask } ?: return
            task.run()
        }
    }

    private companion object {
        val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocate(0)

        // Bound on consecutive no-progress NEED_UNWRAP_AGAIN unwraps, so a
        // stuck engine falls back to reading the network instead of spinning.
        const val MAX_UNWRAP_AGAIN = 16

        // Writes above one TLS record grow netOut to hold 4 records
        // per flush; at or below it the packet-sized buffer is kept.
        // 80KB, not 64KB: four 16KB records of ciphertext plus their
        // per-record overhead exceed 64KB, which forced a second
        // socket write for the last record of every gathered write.
        const val LARGE_WRITE_BYTES = 16 * 1024
        const val LARGE_NET_OUT_BYTES = 80 * 1024
    }
}

/** [InputStream] view of an [SslEngineChannel], with a small plain buffer. */
class SslEngineInputStream(private val channel: SslEngineChannel) : InputStream() {
    private val buffer = ByteArray(8192)
    private var position = 0
    private var limit = 0

    override fun read(): Int {
        if (position >= limit) {
            limit = channel.readPlaintext(buffer, 0, buffer.size)
            position = 0
            if (limit < 0) return -1
        }
        return buffer[position++].toInt() and 0xFF
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position < limit) {
            val count = minOf(length, limit - position)
            System.arraycopy(buffer, position, bytes, offset, count)
            position += count
            return count
        }
        return channel.readPlaintext(bytes, offset, length)
    }
}

/** [OutputStream] view of an [SslEngineChannel]. */
class SslEngineOutputStream(private val channel: SslEngineChannel) : OutputStream() {
    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (length > 0) channel.writePlaintext(bytes, offset, length)
    }

    override fun flush() {
        // writePlaintext flushes at the end of every call.
    }

    override fun close() {
        channel.close()
    }
}
