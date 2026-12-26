package io.github.ahmedgamalfawzyabdelaziz.agguard.socks

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * SelectorRelay: hundreds of plain connections on one thread.
 * v0.4.3 saturated a 192 thread-relayed cap under real keep-alive
 * load; this proves the selector model holds far more, relays bytes
 * both ways, propagates half-close, and reaps idle connections.
 */
class SelectorRelayTest {

    private lateinit var relay: SelectorRelay
    private lateinit var echoChannel: ServerSocketChannel

    @Before
    fun setUp() {
        relay = SelectorRelay(sweepMs = 100)
        relay.start()
        echoChannel = ServerSocketChannel.open()
        echoChannel.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        thread(isDaemon = true) {
            while (echoChannel.isOpen) {
                val client = try {
                    echoChannel.accept()
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true) {
                    client.socket().use { socket ->
                        val input = socket.getInputStream()
                        val output = socket.getOutputStream()
                        val buffer = ByteArray(4096)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            output.flush()
                        }
                    }
                }
            }
        }
    }

    @After
    fun tearDown() {
        relay.stop()
        runCatching { echoChannel.close() }
    }

    private fun echoPort() = echoChannel.socket().localPort

    /** Opens a client socket whose traffic the relay forwards to echo. */
    private fun relayedClient(
        idleTimeoutMs: Long = 300_000,
        upstreamPort: Int = echoPort(),
        onClose: () -> Unit = {},
    ): Socket {
        val pair = ServerSocketChannel.open()
        pair.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val client = Socket("127.0.0.1", pair.socket().localPort)
        client.soTimeout = 15_000
        val accepted = pair.accept()
        pair.close()
        val upstream = SocketChannel.open()
        upstream.socket().connect(InetSocketAddress("127.0.0.1", upstreamPort), 5_000)
        relay.register(accepted, upstream, ByteArray(0), idleTimeoutMs, onClose)
        return client
    }

    private fun echoRoundTrip(socket: Socket, payload: String) {
        socket.getOutputStream().write(payload.toByteArray())
        socket.getOutputStream().flush()
        val buffer = ByteArray(payload.length)
        var read = 0
        while (read < buffer.size) {
            val n = socket.getInputStream().read(buffer, read, buffer.size - read)
            assertTrue(n > 0)
            read += n
        }
        assertEquals(payload, String(buffer))
    }

    @Test
    fun relaysBytesBothWaysWithPrefix() {
        val pair = ServerSocketChannel.open()
        pair.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val client = Socket("127.0.0.1", pair.socket().localPort)
        client.soTimeout = 10_000
        val accepted = pair.accept()
        pair.close()
        val upstream = SocketChannel.open()
        upstream.socket().connect(InetSocketAddress("127.0.0.1", echoPort()), 5_000)
        relay.register(accepted, upstream, "pre".toByteArray(), 300_000) {}
        // Prefix is echoed first, then live traffic.
        val buffer = ByteArray(3)
        var read = 0
        while (read < 3) {
            read += client.getInputStream().read(buffer, read, 3 - read)
        }
        assertEquals("pre", String(buffer))
        echoRoundTrip(client, "hello")
        client.close()
    }

    @Test
    fun threeHundredConcurrentConnectionsAllRelay() {
        val clients = (1..300).map { relayedClient() }
        try {
            clients.forEachIndexed { index, socket -> echoRoundTrip(socket, "msg-$index") }
        } finally {
            clients.forEach { runCatching { it.close() } }
        }
    }

    @Test
    fun halfClosePropagatesAndConnectionEnds() {
        val closed = CountDownLatch(1)
        val client = relayedClient(onClose = { closed.countDown() })
        echoRoundTrip(client, "ping")
        client.shutdownOutput()
        // Echo server sees EOF, closes; relay must end the connection.
        assertTrue(closed.await(10, TimeUnit.SECONDS))
        client.close()
    }

    @Test
    fun largePayloadIsByteExactBothWays() {
        val payload = ByteArray(1024 * 1024) { (it * 31 % 251).toByte() }
        val client = relayedClient()
        val writer = thread(isDaemon = true) {
            client.getOutputStream().write(payload)
            client.getOutputStream().flush()
        }
        val received = ByteArray(payload.size)
        var read = 0
        while (read < received.size) {
            val n = client.getInputStream().read(received, read, received.size - read)
            assertTrue(n > 0)
            read += n
        }
        writer.join(10_000)
        assertTrue(received.contentEquals(payload))
        client.close()
    }

    @Test
    fun halfCloseWithPendingBytesDeliversEverythingThenEof() {
        // Receiver that does not read at first: the relay queue fills
        // (partial writes, backpressure), then the client half-closes
        // with bytes still pending. Every byte must still arrive, in
        // order, followed by EOF.
        val payload = ByteArray(1024 * 1024) { (it * 17 % 241).toByte() }
        val server = java.net.ServerSocket(
            0, 50, InetAddress.getByName("127.0.0.1"),
        )
        // Small receive window so partial writes really happen.
        server.receiveBufferSize = 8192
        val closed = CountDownLatch(1)
        val client = relayedClient(
            upstreamPort = server.localPort,
            onClose = { closed.countDown() },
        )
        val accepted = server.accept()
        accepted.soTimeout = 15_000
        val writer = thread(isDaemon = true) {
            client.getOutputStream().write(payload)
            client.getOutputStream().flush()
            client.shutdownOutput()
        }
        // Let pending bytes pile up against the unread socket.
        Thread.sleep(700)
        val received = accepted.getInputStream().readBytes()
        assertTrue(received.contentEquals(payload))
        writer.join(10_000)
        accepted.close()
        server.close()
        assertTrue(closed.await(10, TimeUnit.SECONDS))
        client.close()
    }

    @Test
    fun gatheringWindowIsCappedAndKeepsQueueOrder() {
        // Thousands of tiny queued chunks must not make each write
        // attempt copy the whole queue: the window is the first 32
        // buffers, in order, and the rest stay queued untouched.
        val pending = java.util.ArrayDeque<java.nio.ByteBuffer>()
        val buffers = (0 until 5_000).map { index ->
            java.nio.ByteBuffer.wrap(byteArrayOf(index.toByte()))
        }
        buffers.forEach { pending.add(it) }
        val window = SelectorRelay.gatheringWindow(pending, 32)
        assertEquals(32, window.size)
        window.forEachIndexed { index, buffer ->
            assertTrue(buffer === buffers[index])
        }
        assertEquals(5_000, pending.size)
        // Fewer queued than the cap: all of them, still in order.
        val small = java.util.ArrayDeque(buffers.take(3))
        val smallWindow = SelectorRelay.gatheringWindow(small, 32)
        assertEquals(3, smallWindow.size)
        smallWindow.forEachIndexed { index, buffer ->
            assertTrue(buffer === buffers[index])
        }
    }

    @Test
    fun idleConnectionIsReaped() {
        val closed = CountDownLatch(1)
        val client = relayedClient(idleTimeoutMs = 1_000, onClose = { closed.countDown() })
        assertTrue(closed.await(10, TimeUnit.SECONDS))
        client.close()
    }
}
