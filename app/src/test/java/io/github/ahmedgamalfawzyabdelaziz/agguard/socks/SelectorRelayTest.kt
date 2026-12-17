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
    private fun relayedClient(idleTimeoutMs: Long = 300_000, onClose: () -> Unit = {}): Socket {
        val pair = ServerSocketChannel.open()
        pair.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val client = Socket("127.0.0.1", pair.socket().localPort)
        client.soTimeout = 10_000
        val accepted = pair.accept()
        pair.close()
        val upstream = SocketChannel.open()
        upstream.socket().connect(InetSocketAddress("127.0.0.1", echoPort()), 5_000)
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
    fun idleConnectionIsReaped() {
        val closed = CountDownLatch(1)
        val client = relayedClient(idleTimeoutMs = 1_000, onClose = { closed.countDown() })
        assertTrue(closed.await(10, TimeUnit.SECONDS))
        client.close()
    }
}
