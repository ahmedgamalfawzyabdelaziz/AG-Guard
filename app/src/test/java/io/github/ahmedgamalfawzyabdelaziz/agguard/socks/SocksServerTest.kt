package io.github.ahmedgamalfawzyabdelaziz.agguard.socks

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.Blocklist
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.BlocklistHolder
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * End-to-end tests of the SOCKS5 server on loopback: real sockets, real
 * protocol bytes, a real echo server and a fake upstream DNS resolver.
 */
class SocksServerTest {

    private val credentials = SocksServer.Credentials("agguard", "test-password")
    private lateinit var server: SocksServer
    private lateinit var echoServer: ServerSocket
    private lateinit var upstreamDnsSocket: DatagramSocket

    @Before
    fun setUp() {
        // Fake upstream DNS: answers every query with a minimal response
        // (QR=1, RCODE=0) echoing the question, so tests can prove allowed
        // queries were forwarded and blocked ones were not.
        upstreamDnsSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            val buffer = ByteArray(2048)
            while (!upstreamDnsSocket.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    upstreamDnsSocket.receive(packet)
                } catch (_: Exception) {
                    break
                }
                val response = packet.data.copyOf(packet.length)
                response[2] = 0x81.toByte()
                response[3] = 0x80.toByte()
                upstreamDnsSocket.send(
                    DatagramPacket(response, response.size, packet.address, packet.port),
                )
            }
        }

        echoServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!echoServer.isClosed) {
                val client = try {
                    echoServer.accept()
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true) {
                    client.use { socket ->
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

        val holder = BlocklistHolder(
            Blocklist.parse(listOf("||doubleclick.net^", "@@||good.doubleclick.net^")),
        )
        server = SocksServer(
            blocklist = holder,
            credentials = credentials,
            protectSocket = { true },
            protectDatagram = { true },
            upstreamDnsServers = { listOf(InetAddress.getByName("127.0.0.1")) },
            upstreamDnsPort = upstreamDnsSocket.localPort,
        )
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
        echoServer.close()
        upstreamDnsSocket.close()
    }

    private fun connectSocks(): Socket {
        val socket = Socket("127.0.0.1", server.boundPort)
        socket.soTimeout = 5000
        val output = socket.getOutputStream()
        val input = socket.getInputStream()
        // Greeting: offer username/password only.
        output.write(byteArrayOf(0x05, 0x01, 0x02))
        output.flush()
        assertEquals(0x05, input.read())
        assertEquals(0x02, input.read())
        // RFC 1929 auth.
        val user = credentials.username.toByteArray(Charsets.US_ASCII)
        val pass = credentials.password.toByteArray(Charsets.US_ASCII)
        output.write(byteArrayOf(0x01, user.size.toByte()) + user + byteArrayOf(pass.size.toByte()) + pass)
        output.flush()
        assertEquals(0x01, input.read())
        assertEquals(0x00, input.read())
        return socket
    }

    private fun socksConnect(socket: Socket, host: String, port: Int, domain: Boolean): Int {
        val output = socket.getOutputStream()
        val input = socket.getInputStream()
        val request = ByteArrayOutputStream()
        request.write(0x05); request.write(0x01); request.write(0x00)
        if (domain) {
            val hostBytes = host.toByteArray(Charsets.US_ASCII)
            request.write(0x03); request.write(hostBytes.size); request.write(hostBytes)
        } else {
            request.write(0x01)
            request.write(InetAddress.getByName(host).address)
        }
        request.write(port shr 8); request.write(port and 0xFF)
        output.write(request.toByteArray())
        output.flush()
        val reply = ByteArray(10)
        var read = 0
        while (read < reply.size) {
            val n = input.read(reply, read, reply.size - read)
            if (n < 0) break
            read += n
        }
        assertEquals(10, read)
        assertEquals(0x05, reply[0].toInt() and 0xFF)
        return reply[1].toInt() and 0xFF
    }

    @Test
    fun `tcp connect to ip relays bytes`() {
        connectSocks().use { socket ->
            val code = socksConnect(socket, "127.0.0.1", echoServer.localPort, domain = false)
            assertEquals(SocksProtocol.REP_SUCCESS, code)
            socket.getOutputStream().write("hello".toByteArray())
            socket.getOutputStream().flush()
            val buffer = ByteArray(5)
            var read = 0
            while (read < 5) {
                val n = socket.getInputStream().read(buffer, read, 5 - read)
                assertTrue(n > 0)
                read += n
            }
            assertEquals("hello", String(buffer))
        }
    }

    @Test
    fun `two hundred fifty concurrent connections relay without saturation`() {
        // v0.4.3 saturated at 192 thread-relayed connections on device.
        val sockets = (1..250).map {
            val socket = connectSocks()
            assertEquals(
                SocksProtocol.REP_SUCCESS,
                socksConnect(socket, "127.0.0.1", echoServer.localPort, domain = false),
            )
            socket
        }
        try {
            sockets.forEachIndexed { index, socket ->
                val payload = "c$index"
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
        } finally {
            sockets.forEach { runCatching { it.close() } }
        }
    }

    @Test
    fun `tcp connect to blocked domain is refused before connecting`() {
        connectSocks().use { socket ->
            val code = socksConnect(socket, "ads.doubleclick.net", 443, domain = true)
            assertEquals(SocksProtocol.REP_NOT_ALLOWED, code)
        }
    }

    @Test
    fun `wrong password is rejected`() {
        Socket("127.0.0.1", server.boundPort).use { socket ->
            socket.soTimeout = 5000
            val output = socket.getOutputStream()
            val input = socket.getInputStream()
            output.write(byteArrayOf(0x05, 0x01, 0x02)); output.flush()
            input.read(); input.read()
            val user = "agguard".toByteArray()
            val pass = "wrong".toByteArray()
            output.write(byteArrayOf(0x01, user.size.toByte()) + user + byteArrayOf(pass.size.toByte()) + pass)
            output.flush()
            assertEquals(0x01, input.read())
            assertEquals(0x01, input.read()) // auth failure
        }
    }

    @Test
    fun `udp dns blocked gets nxdomain and allowed is forwarded`() {
        connectSocks().use { control ->
            val output = control.getOutputStream()
            val input = control.getInputStream()
            // UDP ASSOCIATE to 0.0.0.0:0
            output.write(byteArrayOf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            output.flush()
            val reply = ByteArray(10)
            var read = 0
            while (read < 10) {
                val n = input.read(reply, read, 10 - read)
                assertTrue(n > 0)
                read += n
            }
            assertEquals(SocksProtocol.REP_SUCCESS, reply[1].toInt() and 0xFF)
            val relayPort = ((reply[8].toInt() and 0xFF) shl 8) or (reply[9].toInt() and 0xFF)

            DatagramSocket().use { udp ->
                udp.soTimeout = 5000
                fun dnsQuery(qname: String): ByteArray {
                    val query = buildDnsQuery(qname)
                    // SOCKS UDP header addressed to the fake DNS 198.18.0.2:53
                    val header = byteArrayOf(0, 0, 0, 0x01, 198.toByte(), 18, 0, 2, 0, 53)
                    val packet = header + query
                    udp.send(
                        DatagramPacket(
                            packet, packet.size,
                            InetAddress.getByName("127.0.0.1"), relayPort,
                        ),
                    )
                    val buffer = ByteArray(2048)
                    val response = DatagramPacket(buffer, buffer.size)
                    udp.receive(response)
                    val data = response.data.copyOf(response.length)
                    // Strip SOCKS UDP header (10 bytes for IPv4).
                    return data.copyOfRange(10, data.size)
                }

                val blocked = dnsQuery("doubleclick.net")
                assertEquals(3, blocked[3].toInt() and 0x0F) // NXDOMAIN

                val allowed = dnsQuery("example.com")
                assertEquals(0, allowed[3].toInt() and 0x0F) // NOERROR from upstream
            }
        }
    }

    @Test
    fun `many udp associations coexist and dns still flows`() {
        // v0.6.3 regression: associations capped at 8, hev opens one
        // per UDP flow, cap saturated, DNS-over-UDP died, internet
        // looked fully blocked (343 dropped in ~2 min on device).
        val controls = mutableListOf<Socket>()
        try {
            var lastRelayPort = 0
            repeat(64) {
                val control = connectSocks()
                controls += control
                val output = control.getOutputStream()
                val input = control.getInputStream()
                output.write(byteArrayOf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                val reply = ByteArray(10)
                var read = 0
                while (read < 10) {
                    val n = input.read(reply, read, 10 - read)
                    assertTrue(n > 0)
                    read += n
                }
                assertEquals(SocksProtocol.REP_SUCCESS, reply[1].toInt() and 0xFF)
                lastRelayPort = ((reply[8].toInt() and 0xFF) shl 8) or
                    (reply[9].toInt() and 0xFF)
            }
            DatagramSocket().use { udp ->
                udp.soTimeout = 5000
                val query = buildDnsQuery("example.com")
                val header = byteArrayOf(0, 0, 0, 0x01, 198.toByte(), 18, 0, 2, 0, 53)
                val packet = header + query
                udp.send(
                    DatagramPacket(
                        packet, packet.size,
                        InetAddress.getByName("127.0.0.1"), lastRelayPort,
                    ),
                )
                val buffer = ByteArray(2048)
                val response = DatagramPacket(buffer, buffer.size)
                udp.receive(response)
                val data = response.data.copyOf(response.length)
                assertEquals(0, data[10 + 3].toInt() and 0x0F) // NOERROR
            }
        } finally {
            controls.forEach { runCatching { it.close() } }
        }
    }


    @Test
    fun `udp association churn does not leak permits`() {
        // v0.6.9 acceptance gate: 300 sequential associations (hev opens
        // one per UDP flow) must all succeed; permits release on close.
        repeat(300) {
            connectSocks().use { control ->
                val output = control.getOutputStream()
                val input = control.getInputStream()
                output.write(byteArrayOf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                val reply = ByteArray(10)
                var read = 0
                while (read < 10) {
                    val n = input.read(reply, read, 10 - read)
                    assertTrue(n > 0)
                    read += n
                }
                assertEquals(SocksProtocol.REP_SUCCESS, reply[1].toInt() and 0xFF)
            }
        }
    }

    @Test
    fun `dns over tcp to fake resolver is filtered per frame`() {
        connectSocks().use { socket ->
            val code = socksConnect(socket, "198.18.0.2", 53, domain = false)
            assertEquals(SocksProtocol.REP_SUCCESS, code)
            val output = socket.getOutputStream()
            val input = socket.getInputStream()
            fun frame(qname: String, qtype: Int = 1): ByteArray {
                val query = buildDnsQuery(qname)
                if (qtype != 1) query[query.size - 3] = qtype.toByte()
                output.write(byteArrayOf(0, query.size.toByte()))
                output.write(query); output.flush()
                val header = ByteArray(2)
                var read = 0
                while (read < 2) {
                    val n = input.read(header, read, 2 - read)
                    assertTrue(n > 0); read += n
                }
                val length = ((header[0].toInt() and 0xFF) shl 8) or
                    (header[1].toInt() and 0xFF)
                val body = ByteArray(length)
                read = 0
                while (read < length) {
                    val n = input.read(body, read, length - read)
                    assertTrue(n > 0); read += n
                }
                return body
            }
            assertEquals(3, frame("doubleclick.net")[3].toInt() and 0x0F)
            assertEquals(0, frame("example.com")[3].toInt() and 0x0F)
            val aaaa = frame("example.com", qtype = 28)
            assertEquals(0, aaaa[3].toInt() and 0x0F)
            assertEquals(0, aaaa[7].toInt() and 0xFF) // NODATA
        }
    }


    private fun associate(target: SocksServer = server): Pair<Socket, Int> {
        val control = Socket("127.0.0.1", target.boundPort)
        control.soTimeout = 5000
        val output = control.getOutputStream()
        val input = control.getInputStream()
        val user = credentials.username.toByteArray(Charsets.US_ASCII)
        val pass = credentials.password.toByteArray(Charsets.US_ASCII)
        output.write(byteArrayOf(0x05, 0x01, 0x02)); output.flush()
        input.read(); input.read()
        output.write(byteArrayOf(0x01, user.size.toByte()) + user +
            byteArrayOf(pass.size.toByte()) + pass); output.flush()
        input.read(); input.read()
        output.write(byteArrayOf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
        output.flush()
        val reply = ByteArray(10)
        var read = 0
        while (read < 10) {
            val n = input.read(reply, read, 10 - read)
            assertTrue(n > 0); read += n
        }
        assertEquals(SocksProtocol.REP_SUCCESS, reply[1].toInt() and 0xFF)
        return control to (((reply[8].toInt() and 0xFF) shl 8) or (reply[9].toInt() and 0xFF))
    }

    private fun udpSend(udp: DatagramSocket, relayPort: Int, destPort: Int, payload: ByteArray) {
        val header = byteArrayOf(0, 0, 0, 0x01, 127, 0, 0, 1,
            (destPort shr 8).toByte(), destPort.toByte())
        val packet = header + payload
        udp.send(DatagramPacket(packet, packet.size, InetAddress.getByName("127.0.0.1"), relayPort))
    }

    private fun udpReceivePayload(udp: DatagramSocket): ByteArray {
        val buffer = ByteArray(2048)
        val response = DatagramPacket(buffer, buffer.size)
        udp.receive(response)
        return response.data.copyOfRange(10, response.length)
    }

    private class UdpEcho {
        val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val sourcePorts = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        init {
            thread(isDaemon = true) {
                val buffer = ByteArray(2048)
                while (!socket.isClosed) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try { socket.receive(packet) } catch (_: Exception) { break }
                    sourcePorts += packet.port
                    socket.send(DatagramPacket(packet.data, packet.length, packet.address, packet.port))
                }
            }
        }
    }

    private fun evictServer(): SocksServer = SocksServer(
        blocklist = BlocklistHolder(Blocklist.EMPTY),
        credentials = credentials,
        protectSocket = { true },
        protectDatagram = { true },
        upstreamDnsServers = { listOf(InetAddress.getByName("127.0.0.1")) },
        udpNeverRepliedEvictMs = 0,
    ).also { it.start() }

    @Test
    fun `network switch closes udp sessions and association recreates`() {
        val echo = UdpEcho()
        try {
            val (control, relayPort) = associate()
            control.use {
                DatagramSocket().use { udp ->
                    udp.soTimeout = 5000
                    udpSend(udp, relayPort, echo.socket.localPort, "one".toByteArray())
                    assertEquals("one", String(udpReceivePayload(udp)))
                    server.closeStaleUdpSessions()
                    assertTrue(SocksServer.lastDiagnostics.contains("udpNetworkClosed="))
                    udpSend(udp, relayPort, echo.socket.localPort, "two".toByteArray())
                    assertEquals("two", String(udpReceivePayload(udp)))
                    val ports = echo.sourcePorts.toList()
                    assertEquals(2, ports.size)
                    assertTrue("session must be recreated", ports[0] != ports[1])
                }
            }
        } finally { echo.socket.close() }
    }

    @Test
    fun `full udp sessions evict never replied instead of rejecting live flow`() {
        val target = evictServer()
        val echo = UdpEcho()
        val silent = List(64) { DatagramSocket(0, InetAddress.getByName("127.0.0.1")) }
        try {
            val (control, relayPort) = associate(target)
            control.use {
                DatagramSocket().use { udp ->
                    udp.soTimeout = 5000
                    silent.forEach { udpSend(udp, relayPort, it.localPort, byteArrayOf(1)) }
                    val deadline = System.currentTimeMillis() + 5000
                    while (!SocksServer.lastDiagnostics.contains("udpSessions=64/64") &&
                        System.currentTimeMillis() < deadline) Thread.sleep(20)
                    assertTrue(SocksServer.lastDiagnostics.contains("udpSessions=64/64"))
                    udpSend(udp, relayPort, echo.socket.localPort, "live".toByteArray())
                    assertEquals("live", String(udpReceivePayload(udp)))
                    assertTrue(SocksServer.lastDiagnostics.contains("udpEvicted="))
                }
            }
        } finally {
            silent.forEach { it.close() }; echo.socket.close(); target.stop()
        }
    }

    @Test
    fun `replied udp sessions are never evicted`() {
        val target = evictServer()
        val echoes = List(64) { UdpEcho() }
        val extra = UdpEcho()
        try {
            val (control, relayPort) = associate(target)
            control.use {
                DatagramSocket().use { udp ->
                    udp.soTimeout = 5000
                    echoes.forEachIndexed { i, echo ->
                        udpSend(udp, relayPort, echo.socket.localPort, "m$i".toByteArray())
                        assertEquals("m$i", String(udpReceivePayload(udp)))
                    }
                    udp.soTimeout = 700
                    udpSend(udp, relayPort, extra.socket.localPort, "x".toByteArray())
                    var timedOut = false
                    try { udpReceivePayload(udp) } catch (_: java.net.SocketTimeoutException) {
                        timedOut = true
                    }
                    assertTrue("65th flow must be rejected, not evict a replied session", timedOut)
                }
            }
        } finally {
            echoes.forEach { it.socket.close() }; extra.socket.close(); target.stop()
        }
    }

    /** Fake resolver on [address]:[port] answering every query with [rcode]. */
    private class FakeResolver(
        address: String,
        port: Int,
        @Volatile var rcode: Int,
        @Volatile var delayMs: Long = 0,
    ) {
        val socket = DatagramSocket(port, InetAddress.getByName(address))
        val queries = java.util.concurrent.atomic.AtomicInteger(0)

        init {
            thread(isDaemon = true) {
                val buffer = ByteArray(2048)
                while (!socket.isClosed) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: Exception) {
                        break
                    }
                    queries.incrementAndGet()
                    if (delayMs > 0) Thread.sleep(delayMs)
                    val response = packet.data.copyOf(packet.length)
                    response[2] = 0x81.toByte()
                    response[3] = (0x80 or rcode).toByte()
                    socket.send(
                        DatagramPacket(
                            response, response.size, packet.address, packet.port,
                        ),
                    )
                }
            }
        }
    }

    private fun dnsServer(
        network: List<String>,
        public: List<String>,
        port: Int,
    ): SocksServer = SocksServer(
        blocklist = BlocklistHolder(Blocklist.EMPTY),
        credentials = credentials,
        protectSocket = { true },
        protectDatagram = { true },
        upstreamDnsServers = { network.map { InetAddress.getByName(it) } },
        upstreamDnsPort = port,
        publicDnsServers = { public.map { InetAddress.getByName(it) } },
    ).also { it.start() }

    private fun dnsServer(
        network: () -> List<String>,
        public: List<String>,
        port: Int,
    ): SocksServer = SocksServer(
        blocklist = BlocklistHolder(Blocklist.EMPTY),
        credentials = credentials,
        protectSocket = { true },
        protectDatagram = { true },
        upstreamDnsServers = { network().map { InetAddress.getByName(it) } },
        upstreamDnsPort = port,
        publicDnsServers = { public.map { InetAddress.getByName(it) } },
    ).also { it.start() }

    /** One DNS query through [target]'s UDP relay; returns rcode + elapsed ms. */
    private fun udpDns(
        target: SocksServer,
        qname: String,
        timeoutMs: Int = 5000,
    ): Pair<Int, Long> {
        Socket("127.0.0.1", target.boundPort).use { control ->
            control.soTimeout = 5000
            val output = control.getOutputStream()
            val input = control.getInputStream()
            val user = credentials.username.toByteArray(Charsets.US_ASCII)
            val pass = credentials.password.toByteArray(Charsets.US_ASCII)
            output.write(byteArrayOf(0x05, 0x01, 0x02)); output.flush()
            input.read(); input.read()
            output.write(
                byteArrayOf(0x01, user.size.toByte()) + user +
                    byteArrayOf(pass.size.toByte()) + pass,
            )
            output.flush()
            input.read(); input.read()
            output.write(byteArrayOf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            output.flush()
            val reply = ByteArray(10)
            var read = 0
            while (read < 10) {
                val n = input.read(reply, read, 10 - read)
                assertTrue(n > 0)
                read += n
            }
            val relayPort = ((reply[8].toInt() and 0xFF) shl 8) or
                (reply[9].toInt() and 0xFF)
            DatagramSocket().use { udp ->
                udp.soTimeout = timeoutMs
                val query = buildDnsQuery(qname)
                val header = byteArrayOf(0, 0, 0, 0x01, 198.toByte(), 18, 0, 2, 0, 53)
                val packet = header + query
                val started = System.currentTimeMillis()
                udp.send(
                    DatagramPacket(
                        packet, packet.size,
                        InetAddress.getByName("127.0.0.1"), relayPort,
                    ),
                )
                val buffer = ByteArray(2048)
                val response = DatagramPacket(buffer, buffer.size)
                udp.receive(response)
                val elapsed = System.currentTimeMillis() - started
                return (buffer[10 + 3].toInt() and 0x0F) to elapsed
            }
        }
    }

    @Test
    fun `fast servfail from network resolver falls back to public quickly`() {
        val network = FakeResolver("127.0.0.1", 0, rcode = 2) // SERVFAIL
        val public = FakeResolver("127.0.0.2", network.socket.localPort, rcode = 0)
        val target = dnsServer(
            listOf("127.0.0.1"), listOf("127.0.0.2"), network.socket.localPort,
        )
        try {
            val (rcode, elapsed) = udpDns(target, "example.com")
            assertEquals(0, rcode) // good answer from the public fallback
            assertTrue("elapsed=${elapsed}ms", elapsed < 1_500)
            assertEquals(1, network.queries.get())
            assertEquals(1, public.queries.get())
            // REFUSED behaves the same way.
            network.rcode = 5
            val (rcode2, elapsed2) = udpDns(target, "example.org")
            assertEquals(0, rcode2)
            assertTrue("elapsed=${elapsed2}ms", elapsed2 < 1_500)
        } finally {
            target.stop()
            network.socket.close()
            public.socket.close()
        }
    }

    @Test
    fun `servfail with no working fallback returns the error honestly`() {
        val network = FakeResolver("127.0.0.1", 0, rcode = 2)
        val target = dnsServer(
            listOf("127.0.0.1"), emptyList(), network.socket.localPort,
        )
        try {
            val (rcode, elapsed) = udpDns(target, "example.com")
            assertEquals(2, rcode) // SERVFAIL, not a fabricated answer
            assertTrue("elapsed=${elapsed}ms", elapsed < 1_500)
        } finally {
            target.stop()
            network.socket.close()
        }
    }

    @Test
    fun `invalidateDnsCache forces a fresh upstream lookup`() {
        val network = FakeResolver("127.0.0.1", 0, rcode = 0)
        val target = dnsServer(
            listOf("127.0.0.1"), emptyList(), network.socket.localPort,
        )
        try {
            assertEquals(0, udpDns(target, "example.com").first)
            assertEquals(1, network.queries.get())
            // Second lookup is served from cache (network-switch
            // invalidation is what must break this).
            assertEquals(0, udpDns(target, "example.com").first)
            assertEquals(1, network.queries.get())
            target.invalidateDnsCache()
            assertEquals(0, udpDns(target, "example.com").first)
            assertEquals(2, network.queries.get())
        } finally {
            target.stop()
            network.socket.close()
        }
    }

    @Test
    fun `local name servfail and refused never reach public fallback`() {
        val network = FakeResolver("127.0.0.1", 0, rcode = 2) // SERVFAIL
        val public = FakeResolver("127.0.0.2", network.socket.localPort, rcode = 0)
        val target = dnsServer(
            listOf("127.0.0.1"), listOf("127.0.0.2"), network.socket.localPort,
        )
        try {
            // Honest network error, zero public queries.
            assertEquals(2, udpDns(target, "printer.local").first)
            assertEquals(0, public.queries.get())
            network.rcode = 5 // REFUSED
            assertEquals(5, udpDns(target, "nas.lan").first)
            assertEquals(0, public.queries.get())
            assertEquals(5, udpDns(target, "router").first)
            assertEquals(0, public.queries.get())
            assertEquals(5, udpDns(target, "1.0.168.192.in-addr.arpa").first)
            assertEquals(0, public.queries.get())
        } finally {
            target.stop()
            network.socket.close()
            public.socket.close()
        }
    }

    @Test
    fun `local name with no network resolver still never goes public`() {
        val public = FakeResolver("127.0.0.2", 0, rcode = 0)
        val target = dnsServer(
            emptyList(), listOf("127.0.0.2"), public.socket.localPort,
        )
        try {
            var timedOut = false
            try {
                udpDns(target, "printer.local", timeoutMs = 800)
            } catch (_: java.net.SocketTimeoutException) {
                timedOut = true
            }
            assertTrue("no fabricated answer for a local name", timedOut)
            assertEquals(0, public.queries.get())
        } finally {
            target.stop()
            public.socket.close()
        }
    }

    @Test
    fun `nxdomain is a valid answer and does not fall back`() {
        val network = FakeResolver("127.0.0.1", 0, rcode = 3) // NXDOMAIN
        val public = FakeResolver("127.0.0.2", network.socket.localPort, rcode = 0)
        val target = dnsServer(
            listOf("127.0.0.1"), listOf("127.0.0.2"), network.socket.localPort,
        )
        try {
            assertEquals(3, udpDns(target, "example.com").first)
            assertEquals(0, public.queries.get())
        } finally {
            target.stop()
            network.socket.close()
            public.socket.close()
        }
    }

    @Test
    fun `lookup crossing a switch does not pollute the dns cache`() {
        val oldNet = FakeResolver("127.0.0.1", 0, rcode = 0, delayMs = 600)
        val newNet = FakeResolver("127.0.0.2", oldNet.socket.localPort, rcode = 0)
        val current = java.util.concurrent.atomic.AtomicReference(
            listOf("127.0.0.1"),
        )
        val target = dnsServer(
            { current.get() }, emptyList(), oldNet.socket.localPort,
        )
        try {
            val first = java.util.concurrent.atomic.AtomicReference<Pair<Int, Long>?>()
            val worker = thread(isDaemon = true) {
                first.set(udpDns(target, "example.com"))
            }
            // Wait until the lookup is in flight on the old network,
            // then switch: invalidate + new resolvers.
            val deadline = System.currentTimeMillis() + 5000
            while (oldNet.queries.get() == 0 &&
                System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertEquals(1, oldNet.queries.get())
            current.set(listOf("127.0.0.2"))
            target.invalidateDnsCache()
            worker.join(5000)
            assertEquals(0, first.get()!!.first)
            // The stale answer must not be cached: the next lookup
            // reaches the new network's resolver, then caches there.
            assertEquals(0, udpDns(target, "example.com").first)
            assertEquals(1, newNet.queries.get())
            assertEquals(0, udpDns(target, "example.com").first)
            assertEquals(1, newNet.queries.get())
        } finally {
            target.stop()
            oldNet.socket.close()
            newNet.socket.close()
        }
    }

    @Test
    fun `failed lookup crossing a switch retries once on new resolvers`() {
        val oldNet = FakeResolver("127.0.0.1", 0, rcode = 2, delayMs = 600)
        val newNet = FakeResolver("127.0.0.2", oldNet.socket.localPort, rcode = 0)
        val public = FakeResolver("127.0.0.3", oldNet.socket.localPort, rcode = 0)
        val current = java.util.concurrent.atomic.AtomicReference(
            listOf("127.0.0.1"),
        )
        val target = dnsServer(
            { current.get() }, listOf("127.0.0.3"), oldNet.socket.localPort,
        )
        try {
            val first = java.util.concurrent.atomic.AtomicReference<Pair<Int, Long>?>()
            val worker = thread(isDaemon = true) {
                first.set(udpDns(target, "example.com"))
            }
            val deadline = System.currentTimeMillis() + 5000
            while (oldNet.queries.get() == 0 &&
                System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertEquals(1, oldNet.queries.get())
            current.set(listOf("127.0.0.2"))
            target.invalidateDnsCache()
            worker.join(5000)
            // One retry on the new network succeeds; the public
            // fallback is never needed.
            assertEquals(0, first.get()!!.first)
            assertEquals(1, newNet.queries.get())
            assertEquals(0, public.queries.get())
        } finally {
            target.stop()
            oldNet.socket.close()
            newNet.socket.close()
            public.socket.close()
        }
    }

    @Test
    fun `quic to ip of list-blocked never-inspect host is dropped`() {
        // Same case as the v0.12.2 audit: a GitHub download host
        // (never-inspect, not list-protected) resolves first, then a
        // list update blocks it; QUIC addressed to its IP must not
        // slip through the never-inspect door.
        val dns = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            val buffer = ByteArray(2048)
            while (!dns.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    dns.receive(packet)
                } catch (_: Exception) {
                    break
                }
                val query = packet.data.copyOf(packet.length)
                val response = ByteArrayOutputStream()
                response.write(query.copyOf(12))
                response.write(query.copyOfRange(12, query.size))
                val bytes = response.toByteArray()
                bytes[2] = 0x81.toByte(); bytes[3] = 0x80.toByte()
                bytes[6] = 0; bytes[7] = 1 // one answer
                val answer = byteArrayOf(
                    0xC0.toByte(), 0x0C, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4,
                    127, 0, 0, 1,
                )
                val full = bytes + answer
                dns.send(DatagramPacket(full, full.size, packet.address, packet.port))
            }
        }
        val holder = BlocklistHolder(Blocklist.EMPTY)
        val target = SocksServer(
            blocklist = holder,
            credentials = credentials,
            protectSocket = { true },
            protectDatagram = { true },
            upstreamDnsServers = { listOf(InetAddress.getByName("127.0.0.1")) },
            upstreamDnsPort = dns.localPort,
        ).also { it.start() }
        try {
            val (control, relayPort) = associate(target)
            control.use {
                DatagramSocket().use { udp ->
                    udp.soTimeout = 5000
                    // Resolve the download host: populates IP -> host.
                    val query = buildDnsQuery("objects.githubusercontent.com")
                    val dnsHeader = byteArrayOf(0, 0, 0, 0x01, 198.toByte(), 18, 0, 2, 0, 53)
                    val dnsPacket = dnsHeader + query
                    udp.send(
                        DatagramPacket(
                            dnsPacket, dnsPacket.size,
                            InetAddress.getByName("127.0.0.1"), relayPort,
                        ),
                    )
                    val buffer = ByteArray(2048)
                    udp.receive(DatagramPacket(buffer, buffer.size))

                    fun quicToIp() {
                        // UDP/443 addressed to the resolved IP, not a name.
                        udpSend(udp, relayPort, 443, byteArrayOf(0xC0.toByte(), 1, 2, 3))
                        Thread.sleep(300)
                    }

                    // Not blocked yet: never-inspect QUIC passes.
                    val before = FilterStats.state.value.quicBlocked
                    quicToIp()
                    assertEquals(before, FilterStats.state.value.quicBlocked)

                    // List update blocks the host: QUIC to its IP drops.
                    holder.update(
                        Blocklist.parse(listOf("||objects.githubusercontent.com^")),
                    )
                    quicToIp()
                    assertEquals(before + 1, FilterStats.state.value.quicBlocked)
                }
            }
        } finally {
            target.stop()
            dns.close()
        }
    }

    @Test
    fun udpSessionSweepIsThrottledAndNeedsSessions() {
        // The receive-path sweep must not run per datagram, must
        // not run with nothing to sweep, and must run once the
        // minute has passed so idle sessions are reaped even while
        // other flows keep receive() from ever timing out.
        val start = 1_000_000L
        assertTrue(!SocksServer.shouldSweepUdpSessions(start, start, 3))
        assertTrue(
            !SocksServer.shouldSweepUdpSessions(start, start + 59_999, 3),
        )
        assertTrue(
            SocksServer.shouldSweepUdpSessions(start, start + 60_000, 3),
        )
        assertTrue(
            !SocksServer.shouldSweepUdpSessions(start, start + 600_000, 0),
        )
        // Clock stepped backwards: no early sweep.
        assertTrue(
            !SocksServer.shouldSweepUdpSessions(start, start - 60_000, 3),
        )
    }

    private fun buildDnsQuery(qname: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x12); out.write(0x34)
        out.write(0x01); out.write(0x00)
        out.write(0); out.write(1)
        out.write(0); out.write(0)
        out.write(0); out.write(0)
        out.write(0); out.write(0)
        for (label in qname.split(".")) {
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        out.write(0); out.write(1)
        out.write(0); out.write(1)
        return out.toByteArray()
    }
}
