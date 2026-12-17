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
 * plain connection: an idle connection costs a socket and two small
 * buffers, no thread, no wakeups (the selector blocks; a 30s sweep
 * only reaps idle connections). MITM connections keep the threaded
 * [StreamRelay] because SSLEngine streams are blocking by design, and
 * they are few.
 */
class SelectorRelay(
    private val sweepMs: Long = SWEEP_MS,
    private val log: (String) -> Unit = {},
) {

    private class Direction(val src: SocketChannel, val dst: SocketChannel) {
        val pending = ArrayDeque<ByteBuffer>()
        var pendingBytes = 0
        var readClosed = false
        var writeShutdown = false
        val buffer: ByteBuffer = ByteBuffer.allocate(BUFFER_SIZE)
    }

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

    fun start() {
        check(running.compareAndSet(false, true)) { "SelectorRelay already running" }
        val sel = Selector.open()
        selector = sel
        Thread({ loop(sel) }, "socks-selector").apply { isDaemon = true }.start()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        selector?.wakeup()
        // Loop exits and closes everything; also close the selector so a
        // blocked select() returns even if wakeup raced.
        runCatching { selector?.close() }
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
        selector?.wakeup()
    }

    private fun loop(sel: Selector) {
        try {
            while (running.get()) {
                try {
                    sel.select(sweepMs)
                } catch (e: Exception) {
                    if (!running.get()) break
                    log("SelectorRelay select failed, continuing: ${e.javaClass.simpleName}")
                    continue
                }
                drainRegistrations(sel)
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
            if (running.get()) log("SelectorRelay loop ended: ${e.message}")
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
        // Bounded loop: one greedy connection must not starve the rest.
        repeat(MAX_READS_PER_EVENT) {
            if (dir.pendingBytes >= MAX_PENDING_BYTES) return
            dir.buffer.clear()
            val read = dir.src.read(dir.buffer)
            if (read < 0) {
                dir.readClosed = true
                maybeShutdownWrite(dir)
                checkFinished(conn)
                return
            }
            if (read == 0) return
            conn.lastActivityMs = System.currentTimeMillis()
            dir.buffer.flip()
            // Copy out: buffer is reused for the next read.
            val chunk = ByteBuffer.allocate(read)
            chunk.put(dir.buffer)
            chunk.flip()
            dir.pending.add(chunk)
            dir.pendingBytes += read
            // Try to flush immediately; the common case never queues.
            writeDirection(conn, dir)
            if (conn.closed) return
        }
    }

    private fun writeDirection(conn: Connection, dir: Direction) {
        while (true) {
            val head = dir.pending.peek() ?: break
            val before = head.remaining()
            val written = dir.dst.write(head)
            dir.pendingBytes -= written
            if (written > 0) conn.lastActivityMs = System.currentTimeMillis()
            if (head.hasRemaining()) {
                if (written == 0 || before == written) break
                // Partial write: keep going until the socket fills.
                if (written < before) break
            } else {
                dir.pending.poll()
            }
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
        private const val BUFFER_SIZE = 16 * 1024
        private const val MAX_PENDING_BYTES = 256 * 1024
        private const val MAX_READS_PER_EVENT = 16
        private const val SWEEP_MS = 30_000L
    }
}
