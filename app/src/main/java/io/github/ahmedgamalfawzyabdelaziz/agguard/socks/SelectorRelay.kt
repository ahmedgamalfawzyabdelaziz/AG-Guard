package io.github.ahmedgamalfawzyabdelaziz.agguard.socks

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single-threaded NIO relay for plain (non-MITM) connections.
 *
 * Why: v0.4.3 device diagnostics (heavy use, ~9h) still saturated the
 * 192-connection cap (2877 dropped attempts) despite 5-minute idle
 * reaping. The connections were not dead — a phone full of apps holds
 * hundreds of keep-alive/trickle connections, and thread-per-direction
 * relaying (2 threads + 30s soTimeout wakeups per connection) makes the
 * cap, not the traffic, the limit. Two cap raises failed; the thread
 * model was the real ceiling. One selector thread now relays every
 * plain connection: an idle connection costs a socket, no thread, no
 * wakeups (the selector blocks until I/O, a registration, or the
 * nearest idle deadline). MITM connections keep the threaded
 * [StreamRelay] because SSLEngine streams are blocking by design, and
 * they are few.
 */
class SelectorRelay(
    // Kept for call-site compatibility; the select timeout is now
    // derived from the nearest idle deadline (see selectTimeoutMs).
    @Suppress("unused") private val sweepMs: Long = SWEEP_MS,
    // Test seams (production defaults are the real select and the
    // real backoff): a failing selector cannot be produced on
    // demand with real sockets, and recovery must be proven, not
    // assumed -- including that a manual stop never revives it.
    // log stays last: the production call site passes it as a
    // trailing lambda.
    internal val selectAction: (Selector, Long) -> Int =
        { sel, timeout -> sel.select(timeout) },
    internal val selectBackoffBaseMs: Long = 100L,
    private val log: (String) -> Unit = {},
) {

    private class Direction(val src: SocketChannel, val dst: SocketChannel) {
        val pending = ArrayDeque<ByteBuffer>()
        var pendingBytes = 0
        var readClosed = false
        var writeShutdown = false
    }

    // One 64KB scratch for the selector thread, shared by every
    // connection/direction. The common case writes straight from it
    // to the destination with no copy and no allocation; only the
    // unwritten remainder of a partial write is copied out.
    private val scratch: ByteBuffer = ByteBuffer.allocate(BUFFER_SIZE)

    private class Connection(
        val client: SocketChannel,
        val upstream: SocketChannel,
        val idleTimeoutMs: Long,
        val onClose: () -> Unit,
    ) {
        val toUpstream = Direction(client, upstream)
        val toClient = Direction(upstream, client)
        var lastActivityMs = System.currentTimeMillis()
        var closed = false
    }

    private val running = AtomicBoolean(false)
    private val pendingRegistrations = ConcurrentLinkedQueue<Connection>()
    private val connections = HashSet<Connection>() // selector thread only
    @Volatile private var selector: Selector? = null
    @Volatile private var loopThread: Thread? = null

    fun start() {
        check(running.compareAndSet(false, true)) { "SelectorRelay already running" }
        val sel = Selector.open()
        selector = sel
        loopThread = Thread({ loop(sel) }, "socks-selector")
            .apply { isDaemon = true; start() }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        selector?.wakeup()
        // Loop exits and closes everything; also close the selector so a
        // blocked select() returns even if wakeup raced. Interrupt so
        // a recovery backoff sleep ends at once instead of holding
        // connections for its remainder. running stays false, so
        // nothing in the recovery path can revive a manual stop.
        runCatching { selector?.close() }
        loopThread?.interrupt()
    }

    /**
     * Hands a connected pair to the selector. [prefixToUpstream] (peeked
     * ClientHello / pipelined bytes) is queued before anything read from
     * the client. [onClose] runs exactly once when the connection ends.
     * Channels must be connected; they are switched to non-blocking.
     */
    fun register(
        client: SocketChannel,
        upstream: SocketChannel,
        prefixToUpstream: ByteArray,
        idleTimeoutMs: Long,
        onClose: () -> Unit,
    ) {
        val conn = Connection(client, upstream, idleTimeoutMs, onClose)
        if (prefixToUpstream.isNotEmpty()) {
            conn.toUpstream.pending.add(ByteBuffer.wrap(prefixToUpstream))
            conn.toUpstream.pendingBytes += prefixToUpstream.size
        }
        if (!running.get()) {
            closeConnection(conn)
            return
        }
        pendingRegistrations.add(conn)
        // The loop may have stopped (failure limit) between the check
        // above and the add; do not strand the connection in the queue.
        if (!running.get() && pendingRegistrations.remove(conn)) {
            closeConnection(conn)
            return
        }
        selector?.wakeup()
    }

    /**
     * Milliseconds until the nearest idle deadline, or 0 (block
     * indefinitely) when there is nothing to reap: zero connections,
     * or none with an idle timeout. Registrations and stop() wake
     * the selector explicitly, so blocking is safe.
     */
    private fun selectTimeoutMs(): Long {
        val now = System.currentTimeMillis()
        var nearest = Long.MAX_VALUE
        for (conn in connections) {
            if (conn.idleTimeoutMs > 0) {
                val deadline = conn.lastActivityMs + conn.idleTimeoutMs
                if (deadline < nearest) nearest = deadline
            }
        }
        if (nearest == Long.MAX_VALUE) return 0L
        return maxOf(1L, nearest - now)
    }

    private fun loop(initialSelector: Selector) {
        var sel = initialSelector
        var selectFailures = 0
        // Consecutive selector restarts without a successful select
        // between them; drives the recovery backoff and resets on
        // the first select that works again.
        var restartStreak = 0
        var recoveryLogPending = false
        var recoverySelects = 0
        try {
            while (running.get()) {
                drainRegistrations(sel)
                try {
                    selectAction(sel, selectTimeoutMs())
                    selectFailures = 0
                    if (recoveryLogPending) {
                        // The first select after a restart returns
                        // at once on the restart's own wakeup, so it
                        // proves nothing: only a second successful
                        // select (real readiness or a real timeout)
                        // resets the streak and logs recovery. A
                        // selector that only ever answers wakeups
                        // keeps escalating its restart backoff.
                        recoverySelects++
                        if (recoverySelects >= 2) {
                            recoveryLogPending = false
                            restartStreak = 0
                            log(
                                "SelectorRelay recovered after selector " +
                                    "restart (${connections.size} connections kept)",
                            )
                        }
                    }
                } catch (e: Exception) {
                    if (!running.get()) break
                    // Back off instead of spinning on a broken
                    // selector. After a bounded failure streak,
                    // restart the selector itself and re-register
                    // every live connection on it: the old behaviour
                    // stopped the relay for good at this point, so
                    // plain-path traffic stayed dead until the user
                    // toggled filtering off and on. Recovery is
                    // rate-bounded (failure backoffs plus an
                    // escalating restart backoff capped at 30s), so
                    // a permanently broken selector costs a few
                    // wakeups a minute, never a hot loop. Aggregate
                    // log lines only, no addresses.
                    selectFailures++
                    if (selectFailures >= MAX_SELECT_FAILURES) {
                        log(
                            "SelectorRelay select failed " +
                                "${selectFailures}x, restarting " +
                                "selector: ${e.javaClass.simpleName}",
                        )
                        val restarted = restartWithBackoff(sel, restartStreak)
                            ?: break // manual stop during recovery
                        sel = restarted
                        selectFailures = 0
                        restartStreak++
                        recoveryLogPending = true
                        recoverySelects = 0
                        continue
                    }
                    if (!sleepWhileRunning(
                            selectBackoffMs(selectFailures, selectBackoffBaseMs),
                        )
                    ) {
                        break
                    }
                    continue
                }
                val keys = sel.selectedKeys().iterator()
                while (keys.hasNext()) {
                    val key = keys.next()
                    keys.remove()
                    val conn = key.attachment() as? Connection ?: continue
                    if (conn.closed) continue
                    try {
                        if (key.isValid && key.isReadable) {
                            readDirection(conn, if (key.channel() === conn.client) conn.toUpstream else conn.toClient)
                        }
                        if (!conn.closed && key.isValid && key.isWritable) {
                            writeDirection(conn, if (key.channel() === conn.client) conn.toClient else conn.toUpstream)
                        }
                    } catch (_: Exception) {
                        // QC: one bad connection must never kill the
                        // selector loop for every other connection.
                        closeConnection(conn)
                        continue
                    }
                    if (!conn.closed) runCatching { updateInterests(conn) }
                }
                runCatching { sweepIdle() }
            }
        } catch (e: Exception) {
            if (running.get()) {
                log("SelectorRelay loop ended: ${e.javaClass.simpleName}")
            }
        } finally {
            connections.toList().forEach { closeConnection(it) }
            connections.clear()
            while (true) {
                val conn = pendingRegistrations.poll() ?: break
                closeConnection(conn)
            }
            runCatching { sel.close() }
        }
    }

    /**
     * Restarts the selector, waiting out the escalating recovery
     * backoff first when a previous restart did not hold, and
     * retrying (bounded rate) if a fresh selector cannot even be
     * opened. Returns the new selector, or null when a manual stop
     * arrived during recovery -- the caller then exits for good.
     */
    private fun restartWithBackoff(old: Selector, restartStreak: Int): Selector? {
        if (restartStreak > 0 && !sleepWhileRunning(
                restartBackoffMs(restartStreak - 1, selectBackoffBaseMs * 10),
            )
        ) {
            return null
        }
        var attempts = 0
        while (running.get()) {
            val restarted = restartSelector(old)
            if (restarted != null) return restarted
            attempts++
            if (attempts == 1 || attempts % 20 == 0) {
                log(
                    "SelectorRelay selector restart failed " +
                        "${attempts}x, retrying with backoff",
                )
            }
            if (!sleepWhileRunning(
                    restartBackoffMs(attempts - 1, selectBackoffBaseMs * 10),
                )
            ) {
                return null
            }
        }
        return null
    }

    /**
     * Opens a fresh selector and re-registers every live connection
     * on it (pending bytes and half-close state ride along in the
     * Connection objects), then closes the broken one. A connection
     * whose channels refuse re-registration is closed alone; the
     * rest keep relaying. Null only when no selector can be opened.
     */
    private fun restartSelector(old: Selector): Selector? {
        // Close the broken selector first: if the failure is file
        // descriptor pressure, opening the replacement while the
        // old one still holds its descriptors can never succeed.
        // Channels stay open and re-register below.
        runCatching { old.close() }
        val fresh = try {
            Selector.open()
        } catch (_: Exception) {
            return null
        }
        selector = fresh
        for (conn in connections.toList()) {
            try {
                conn.client.register(fresh, SelectionKey.OP_READ, conn)
                conn.upstream.register(fresh, SelectionKey.OP_READ, conn)
                updateInterests(conn)
            } catch (_: Exception) {
                closeConnection(conn)
            }
        }
        // Wake the fresh selector once: its first select then
        // returns immediately instead of sleeping until the next
        // event, so recovery is logged and the restart streak
        // resets right away rather than at some later traffic.
        runCatching { fresh.wakeup() }
        return fresh
    }

    /** Sleeps [ms]; false when a manual stop ended the wait. */
    private fun sleepWhileRunning(ms: Long): Boolean {
        if (ms <= 0) return running.get()
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            // stop() interrupts; the running check decides.
        }
        return running.get()
    }

    private fun drainRegistrations(sel: Selector) {
        while (true) {
            val conn = pendingRegistrations.poll() ?: return
            try {
                conn.client.configureBlocking(false)
                conn.upstream.configureBlocking(false)
                conn.client.register(sel, SelectionKey.OP_READ, conn)
                conn.upstream.register(sel, SelectionKey.OP_READ, conn)
                connections.add(conn)
                updateInterests(conn)
            } catch (_: Exception) {
                closeConnection(conn)
            }
        }
    }

    private fun readDirection(conn: Connection, dir: Direction) {
        // Bounded loop: one greedy connection must not starve the
        // rest. 4 x 64KB bounds one event to the same 256KB the old
        // 16 x 16KB did, with a quarter of the syscalls.
        repeat(MAX_READS_PER_EVENT) {
            if (dir.pendingBytes >= MAX_PENDING_BYTES) return
            scratch.clear()
            // Never queue past the backpressure bound.
            scratch.limit(minOf(BUFFER_SIZE, MAX_PENDING_BYTES - dir.pendingBytes))
            val read = dir.src.read(scratch)
            if (read < 0) {
                dir.readClosed = true
                maybeShutdownWrite(dir)
                checkFinished(conn)
                return
            }
            if (read == 0) return
            conn.lastActivityMs = System.currentTimeMillis()
            scratch.flip()
            if (dir.pending.isEmpty()) {
                // Common case: write straight from scratch, no copy.
                // (Only when nothing is queued, so bytes can never
                // overtake an earlier pending chunk.)
                val written = dir.dst.write(scratch)
                if (written > 0) conn.lastActivityMs = System.currentTimeMillis()
                if (!scratch.hasRemaining()) return@repeat
                // Partial write: copy only the remainder out, since
                // scratch is reused by the next read.
                val rest = ByteBuffer.allocate(scratch.remaining())
                rest.put(scratch)
                rest.flip()
                dir.pending.add(rest)
                dir.pendingBytes += rest.remaining()
            } else {
                val chunk = ByteBuffer.allocate(read)
                chunk.put(scratch)
                chunk.flip()
                dir.pending.add(chunk)
                dir.pendingBytes += read
            }
            writeDirection(conn, dir)
            if (conn.closed) return
        }
    }

    private fun writeDirection(conn: Connection, dir: Direction) {
        while (dir.pending.isNotEmpty()) {
            // Gathering write when several chunks are queued: one
            // syscall for a bounded window of them. Buffer positions
            // advance in place, so a partial write leaves the
            // remainder queued exactly where it stopped, in order.
            // The window is capped: a trickle of tiny chunks against
            // a blocked destination can queue thousands of buffers,
            // and copying the whole deque into an array on every
            // write attempt (one per read) made that O(n^2).
            val offered: Int
            val written: Int
            if (dir.pending.size == 1) {
                offered = dir.pending.peek().remaining()
                written = dir.dst.write(dir.pending.peek())
            } else {
                val window = gatheringWindow(dir.pending, MAX_GATHER_BUFFERS)
                offered = window.sumOf { it.remaining() }
                written = dir.dst.write(window).toInt()
            }
            dir.pendingBytes -= written
            if (written > 0) conn.lastActivityMs = System.currentTimeMillis()
            while (dir.pending.peek()?.hasRemaining() == false) {
                dir.pending.poll()
            }
            // Partial (or zero) write of what was offered: the
            // socket is full; OP_WRITE will wake us when it drains.
            // Never spin. A fully written window loops for the next
            // one, so backpressure accounting is unchanged.
            if (written < offered) break
        }
        maybeShutdownWrite(dir)
        checkFinished(conn)
    }

    private fun maybeShutdownWrite(dir: Direction) {
        if (dir.readClosed && dir.pending.isEmpty() && !dir.writeShutdown) {
            dir.writeShutdown = true
            runCatching { dir.dst.socket().shutdownOutput() }
        }
    }

    private fun checkFinished(conn: Connection) {
        if (conn.toUpstream.readClosed && conn.toClient.readClosed &&
            conn.toUpstream.pending.isEmpty() && conn.toClient.pending.isEmpty()
        ) {
            closeConnection(conn)
        }
    }

    private fun updateInterests(conn: Connection) {
        setInterest(conn.client, conn, conn.toUpstream, conn.toClient)
        setInterest(conn.upstream, conn, conn.toClient, conn.toUpstream)
    }

    private fun setInterest(
        channel: SocketChannel,
        conn: Connection,
        readDir: Direction,
        writeDir: Direction,
    ) {
        val key = channel.keyFor(selector) ?: return
        if (!key.isValid) return
        var ops = 0
        if (!readDir.readClosed && readDir.pendingBytes < MAX_PENDING_BYTES) {
            ops = ops or SelectionKey.OP_READ
        }
        if (writeDir.pending.isNotEmpty()) ops = ops or SelectionKey.OP_WRITE
        // Half-closed with nothing to write: no ops, but the other
        // direction still drives the connection; idle sweep reaps it.
        runCatching { key.interestOps(ops) }
    }

    private fun sweepIdle() {
        val now = System.currentTimeMillis()
        val iterator = connections.iterator()
        while (iterator.hasNext()) {
            val conn = iterator.next()
            if (conn.idleTimeoutMs > 0 && now - conn.lastActivityMs >= conn.idleTimeoutMs) {
                iterator.remove()
                closeConnection(conn, alreadyRemoved = true)
            }
        }
    }

    private fun closeConnection(conn: Connection, alreadyRemoved: Boolean = false) {
        if (conn.closed) return
        conn.closed = true
        if (!alreadyRemoved) connections.remove(conn)
        runCatching { conn.client.close() }
        runCatching { conn.upstream.close() }
        runCatching { conn.onClose() }
    }

    companion object {
        /**
         * First [max] queued buffers, in queue order, as the array
         * one gathering write offers. Bounded so building it stays
         * O(max) however many tiny chunks are queued behind it.
         */
        internal fun gatheringWindow(
            pending: ArrayDeque<ByteBuffer>,
            max: Int,
        ): Array<ByteBuffer> {
            val window = ArrayList<ByteBuffer>(minOf(max, pending.size))
            for (buffer in pending) {
                if (window.size >= max) break
                window.add(buffer)
            }
            return window.toTypedArray()
        }

        /**
         * Select-failure backoff: base, doubling per consecutive
         * failure, capped at 10x base (100ms..1s in production).
         * The counter resets on the first successful select.
         */
        internal fun selectBackoffMs(failures: Int, baseMs: Long): Long =
            minOf(baseMs * 10, baseMs shl (failures - 1).coerceIn(0, 10))

        /**
         * Selector-restart backoff: base, doubling per consecutive
         * restart that did not hold, capped at 30s in production
         * (base 1s). Bounds recovery wakeups when the selector is
         * permanently broken; resets after a successful select.
         */
        internal fun restartBackoffMs(streak: Int, baseMs: Long): Long =
            minOf(30_000L, baseMs shl streak.coerceIn(0, 10))

        private const val BUFFER_SIZE = 64 * 1024
        private const val MAX_PENDING_BYTES = 256 * 1024
        private const val MAX_GATHER_BUFFERS = 32
        private const val MAX_READS_PER_EVENT = 4
        private const val SWEEP_MS = 30_000L
        private const val MAX_SELECT_FAILURES = 10
    }
}
