package io.github.ahmedgamalfawzyabdelaziz.agguard.socks

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicLong

/**
 * Bidirectional stream relay shared by the plain SOCKS path and the HTTPS
 * MITM path. One direction runs on the calling thread, the other on
 * [executor] (the SOCKS server's existing pool — no new threads are created
 * per connection beyond that pool's). Buffers are bounded; there is no
 * polling: both directions block on reads.
 */
object StreamRelay {

    private const val BUFFER_SIZE = 16 * 1024

    /**
     * Socket read timeout callers set so an idle relay wakes up and can
     * check [relay]'s idle limit. v0.4.2 device diagnostics: the
     * 128-connection cap saturated twice in one morning (500+ dropped
     * attempts) because idle/half-closed connections held their slot for
     * up to hev's 1h TCP timeout — relay sockets had soTimeout=0.
     */
    const val IDLE_CHECK_MS = 30_000

    /** Idle limit for ordinary connections; apps reconnect transparently. */
    const val IDLE_TIMEOUT_MS = 300_000L

    /** Idle limit for push hosts (FCM): notifications must never be cut. */
    const val PUSH_IDLE_TIMEOUT_MS = 3_600_000L

    // One buffer per relay thread, reused across connections: a fresh
    // 16KB allocation per direction per connection was pure GC churn on
    // the hot path. Threads are pool threads, so this stays bounded.
    private val buffers = ThreadLocal.withInitial { ByteArray(BUFFER_SIZE) }

    /**
     * Relays until both directions end. [prefixToUpstream] (bytes already
     * read from the client, e.g. a peeked ClientHello or an inspected HTTP
     * request head) is written upstream first. [closeClientOutput] /
     * [closeUpstreamOutput] perform the half-close for each side
     * (Socket.shutdownOutput, TLS close_notify, ...) once the opposite
     * direction finishes.
     */
    fun relay(
        clientInput: InputStream,
        clientOutput: OutputStream,
        upstreamInput: InputStream,
        upstreamOutput: OutputStream,
        prefixToUpstream: ByteArray,
        executor: ExecutorService,
        closeClientOutput: () -> Unit,
        closeUpstreamOutput: () -> Unit,
        idleTimeoutMs: Long = IDLE_TIMEOUT_MS,
    ) {
        // Shared across both directions: activity either way keeps the
        // connection alive; only true idle (no bytes both ways for
        // idleTimeoutMs) is reaped, freeing its connection-cap slot.
        val lastActivityMs = AtomicLong(System.currentTimeMillis())
        // When one direction ends, the other gets a short grace to drain
        // instead of holding the connection (and its cap slot) until the
        // idle limit: half-closed MITM connections were part of the
        // v0.4.3 saturation picture.
        val peerDoneAtMs = AtomicLong(0)
        if (prefixToUpstream.isNotEmpty()) {
            upstreamOutput.write(prefixToUpstream)
            upstreamOutput.flush()
        }
        val downloader = try {
            executor.submit {
                copyStream(upstreamInput, clientOutput, lastActivityMs, idleTimeoutMs, peerDoneAtMs)
                peerDoneAtMs.compareAndSet(0, System.currentTimeMillis())
                runCatching { closeClientOutput() }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Pool saturation must never crash the process (v0.4.0 device
            // crash). End this one connection gracefully instead.
            runCatching { closeClientOutput() }
            runCatching { closeUpstreamOutput() }
            return
        }
        copyStream(clientInput, upstreamOutput, lastActivityMs, idleTimeoutMs, peerDoneAtMs)
        peerDoneAtMs.compareAndSet(0, System.currentTimeMillis())
        runCatching { closeUpstreamOutput() }
        runCatching { downloader.get() }
    }

    fun copyStream(
        input: InputStream,
        output: OutputStream,
        lastActivityMs: AtomicLong = AtomicLong(System.currentTimeMillis()),
        idleTimeoutMs: Long = IDLE_TIMEOUT_MS,
        peerDoneAtMs: AtomicLong = AtomicLong(0),
    ) {
        val buffer = buffers.get()!!
        try {
            while (true) {
                val read = try {
                    input.read(buffer)
                } catch (_: SocketTimeoutException) {
                    // Read timed out (caller set soTimeout=IDLE_CHECK_MS):
                    // end only if BOTH directions have been idle too long.
                    val now = System.currentTimeMillis()
                    if (isIdle(lastActivityMs.get(), now, idleTimeoutMs) ||
                        isPeerDonePastGrace(peerDoneAtMs.get(), now)
                    ) {
                        break
                    }
                    continue
                }
                if (read < 0) break
                lastActivityMs.set(System.currentTimeMillis())
                output.write(buffer, 0, read)
                output.flush()
            }
        } catch (_: IOException) {
            // Peer went away; the other direction ends via socket close.
        }
    }

    internal fun isIdle(lastActivityMs: Long, nowMs: Long, idleTimeoutMs: Long): Boolean =
        idleTimeoutMs > 0 && nowMs - lastActivityMs >= idleTimeoutMs

    /** Grace for the surviving direction after its peer ended. */
    const val PEER_DONE_GRACE_MS = 10_000L

    internal fun isPeerDonePastGrace(peerDoneAtMs: Long, nowMs: Long): Boolean =
        peerDoneAtMs > 0 && nowMs - peerDoneAtMs >= PEER_DONE_GRACE_MS
}
