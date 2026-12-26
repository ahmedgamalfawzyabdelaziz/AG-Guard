package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CertificateAuthority
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.Blocklist
import io.github.ahmedgamalfawzyabdelaziz.agguard.tls.TlsSni
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/**
 * End-to-end MITM tests on loopback: a real TLS client trusting the local
 * CA, the engine terminating and re-originating TLS, and a real TLS
 * upstream server with its own CA. This exercises the SSLEngine channel,
 * leaf issuance, upstream verification, head inspection, and relay.
 */
class MitmEngineTest {

    private lateinit var agCa: CertificateAuthority
    private lateinit var upstreamCa: CertificateAuthority
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "mitm-test").apply { isDaemon = true }
    }
    private val blockedHosts = CopyOnWriteArrayList<String>()
    private val engineLogs = CopyOnWriteArrayList<String>()
    private val allowedInspected = CopyOnWriteArrayList<Boolean>()

    @Before
    fun setUp() {
        agCa = CertificateAuthority.generate()
        upstreamCa = CertificateAuthority.generate()
        blockedHosts.clear()
        engineLogs.clear()
        allowedInspected.clear()
    }

    @After
    fun tearDown() {
        executor.shutdownNow()
    }

    private fun engine(
        urlRules: io.github.ahmedgamalfawzyabdelaziz.agguard.filter.UrlRuleSet? = null,
    ): MitmEngine {
        val blocklist = Blocklist.parse(listOf("||blocked.test^"))
        return MitmEngine(
            certificateAuthorityProvider = { agCa },
            isBlocked = { blocklist.isBlocked(it) },
            isUrlBlocked = { request -> urlRules?.isBlocked(request) == true },
            onBlocked = { host, _ -> blockedHosts += host },
            onAllowed = { inspected -> allowedInspected += inspected },
            upstreamSslSocketFactory = contextTrusting(upstreamCa.certificate).socketFactory,
            log = { engineLogs += it },
        )
    }

    @Test
    fun `allowed https request is inspected and relayed`() {
        val upstreamRequestLine = AtomicReference<String>()
        val upstreamServer = startUpstreamTlsServer("example.test", upstreamRequestLine)
        val pair = socketPair()
        val response = AtomicReference<String>()
        val clientThread = startTlsClient(pair.client, "example.test", "/hello", response)

        val prefix = peekClientHello(pair.engineInput)
        val upstream = Socket("127.0.0.1", upstreamServer.localPort)
        val outcome = engine().handle(
            client = pair.engineSide,
            clientInput = pair.engineInput,
            prefix = prefix,
            host = "example.test",
            upstream = upstream,
            upstreamPort = 443,
            executor = executor,
        )

        clientThread.join(10_000)
        assertEquals(
            "engineLogs=$engineLogs response=[${response.get()}]",
            MitmEngine.Outcome.HANDLED,
            outcome,
        )
        assertTrue(
            "response=[${response.get()}] engineLogs=$engineLogs",
            response.get().contains("200 OK"),
        )
        assertTrue(response.get().endsWith("ok"))
        assertEquals("GET /hello HTTP/1.1", upstreamRequestLine.get())
        assertEquals(listOf(true), allowedInspected.toList())
        assertTrue(blockedHosts.isEmpty())
        pair.close()
        upstreamServer.close()
    }

    @Test
    fun `blocked https host receives 403 and upstream sees no TLS`() {
        // Plain upstream listener: the engine must not start TLS to a
        // blocklisted host. The TCP socket was already connected by the
        // caller (as in SocksServer), but no bytes may be sent on it.
        val upstreamServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val upstreamBytes = AtomicReference<Int>(-2)
        val upstreamThread = thread(isDaemon = true) {
            upstreamServer.accept().use { accepted ->
                accepted.soTimeout = 5_000
                upstreamBytes.set(
                    try {
                        accepted.getInputStream().read()
                    } catch (_: Exception) {
                        -1
                    },
                )
            }
        }
        val pair = socketPair()
        val response = AtomicReference<String>()
        val clientThread = startTlsClient(pair.client, "blocked.test", "/", response)

        val prefix = peekClientHello(pair.engineInput)
        val upstream = Socket("127.0.0.1", upstreamServer.localPort)
        val outcome = engine().handle(
            client = pair.engineSide,
            clientInput = pair.engineInput,
            prefix = prefix,
            host = "blocked.test",
            upstream = upstream,
            upstreamPort = 443,
            executor = executor,
        )

        clientThread.join(10_000)
        assertEquals(
            "engineLogs=$engineLogs response=[${response.get()}]",
            MitmEngine.Outcome.HANDLED,
            outcome,
        )
        assertTrue(
            "response=[${response.get()}] engineLogs=$engineLogs",
            response.get().contains("403 Forbidden"),
        )
        assertEquals(listOf("blocked.test"), blockedHosts.toList())
        assertTrue(allowedInspected.isEmpty())
        upstream.close()
        upstreamThread.join(10_000)
        assertEquals(-1, upstreamBytes.get()) // EOF, no TLS ClientHello sent
        pair.close()
        upstreamServer.close()
    }

    @Test
    fun `second request on same connection is URL-filtered`() {
        val urlRules = io.github.ahmedgamalfawzyabdelaziz.agguard.filter.UrlRuleSet.parse(
            listOf("||example.test/popunder*\$popup,domain=video-host.example"),
        )
        val upstreamLines = CopyOnWriteArrayList<String>()
        val leaf = upstreamCa.issueLeaf("example.test")
        val upstreamContext = SSLContext.getInstance("TLS")
        upstreamContext.init(
            arrayOf<KeyManager>(LeafKeyManager(leaf.privateKey, leaf.chain)),
            null,
            null,
        )
        val upstreamServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            try {
                upstreamServer.accept().use { accepted ->
                    accepted.soTimeout = 10_000
                    val tls = upstreamContext.socketFactory.createSocket(
                        accepted, accepted.inetAddress.hostAddress, accepted.port, true,
                    ) as SSLSocket
                    tls.useClientMode = false
                    tls.startHandshake()
                    val reader = BufferedReader(
                        InputStreamReader(tls.inputStream, Charsets.US_ASCII),
                    )
                    while (true) {
                        val line = reader.readLine() ?: break
                        upstreamLines += line
                        while (true) {
                            val header = reader.readLine()
                            if (header.isNullOrEmpty()) break
                        }
                        tls.outputStream.write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok"
                                .toByteArray(Charsets.US_ASCII),
                        )
                        tls.outputStream.flush()
                    }
                }
            } catch (_: Exception) {
                // Client-side assertions surface failures.
            }
        }
        val pair = socketPair()
        val responses = CopyOnWriteArrayList<String>()
        val clientThread = thread(isDaemon = true) {
            try {
                val context = contextTrusting(agCa.certificate)
                val tls = context.socketFactory.createSocket(pair.client, "example.test", 443, true)
                    as SSLSocket
                val parameters = tls.sslParameters
                parameters.endpointIdentificationAlgorithm = "HTTPS"
                setHttp11Alpn(parameters)
                tls.sslParameters = parameters
                tls.startHandshake()
                val reader = BufferedReader(
                    InputStreamReader(tls.inputStream, Charsets.US_ASCII),
                )
                fun exchange(request: String): String {
                    tls.outputStream.write(request.toByteArray(Charsets.US_ASCII))
                    tls.outputStream.flush()
                    val out = StringBuilder()
                    var length = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        out.append(line).append('\n')
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            length = line.substringAfter(':').trim().toInt()
                        }
                        if (line.isEmpty()) break
                    }
                    val body = CharArray(length)
                    var read = 0
                    while (read < length) {
                        val n = reader.read(body, read, length - read)
                        if (n < 0) break
                        read += n
                    }
                    return out.append(body, 0, read).toString()
                }
                responses += exchange(
                    "GET /hello HTTP/1.1\r\nHost: example.test\r\n\r\n",
                )
                responses += exchange(
                    "GET /popunder1 HTTP/1.1\r\nHost: example.test\r\n" +
                        "Referer: https://video-host.example/v/x\r\n" +
                        "Sec-Fetch-Dest: document\r\n\r\n",
                )
                tls.close()
            } catch (e: Exception) {
                responses += "CLIENT-ERROR: ${e.javaClass.simpleName}"
            }
        }

        val prefix = peekClientHello(pair.engineInput)
        val upstream = Socket("127.0.0.1", upstreamServer.localPort)
        val outcome = engine(urlRules).handle(
            client = pair.engineSide,
            clientInput = pair.engineInput,
            prefix = prefix,
            host = "example.test",
            upstream = upstream,
            upstreamPort = 443,
            executor = executor,
        )

        clientThread.join(10_000)
        assertEquals(MitmEngine.Outcome.HANDLED, outcome)
        assertTrue("responses=$responses", responses[0].contains("200 OK"))
        assertTrue("responses=$responses", responses[1].contains("403 Forbidden"))
        // Upstream only ever saw the first request.
        assertEquals(listOf("GET /hello HTTP/1.1"), upstreamLines.toList())
        assertEquals(listOf("example.test"), blockedHosts.toList())
        pair.close()
        upstreamServer.close()
    }

    @Test
    fun `upstream TLS failure falls back to plain without bypassing host`() {
        val upstreamServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val upstreamThread = thread(isDaemon = true) {
            // Accept then immediately close: upstream handshake must fail.
            upstreamServer.accept().close()
        }
        val pair = socketPair()
        val response = AtomicReference<String>()
        val clientThread = startTlsClient(pair.client, "example.test", "/", response)

        val prefix = peekClientHello(pair.engineInput)
        val upstream = Socket("127.0.0.1", upstreamServer.localPort)
        val mitm = engine()
        val outcome = mitm.handle(
            client = pair.engineSide,
            clientInput = pair.engineInput,
            prefix = prefix,
            host = "example.test",
            upstream = upstream,
            upstreamPort = 443,
            executor = executor,
        )

        assertEquals(MitmEngine.Outcome.FALLBACK_PLAIN, outcome)
        // Upstream/network failure must not disable inspection.
        assertTrue(mitm.shouldInspect("example.test"))
        assertTrue(blockedHosts.isEmpty())
        pair.close()
        upstream.close()
        upstreamServer.close()
        upstreamThread.join(10_000)
        clientThread.join(10_000)
    }


    @Test
    fun `chromium-like document gets scriptlet injection over chunked html`() {
        // Regression v0.6.6: a Chromium browser document request (Sec-Fetch-Dest,
        // br encoding) to a host with video-host-style scriptlets, upstream
        // answers chunked HTML. Injection must happen and upstream must
        // see gzip/identity encoding.
        val scriptlets = io.github.ahmedgamalfawzyabdelaziz.agguard.filter.ScriptletSet.parse(
            listOf("video-host.example#%#//scriptlet('prevent-window-open')"),
        )
        val upstreamHeaders = CopyOnWriteArrayList<String>()
        val leaf = upstreamCa.issueLeaf("video-host.example")
        val upstreamContext = SSLContext.getInstance("TLS")
        upstreamContext.init(arrayOf<KeyManager>(LeafKeyManager(leaf.privateKey, leaf.chain)), null, null)
        val upstreamServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            try {
                upstreamServer.accept().use { accepted ->
                    accepted.soTimeout = 10_000
                    val tls = upstreamContext.socketFactory.createSocket(
                        accepted, accepted.inetAddress.hostAddress, accepted.port, true,
                    ) as SSLSocket
                    tls.useClientMode = false
                    tls.startHandshake()
                    val reader = BufferedReader(InputStreamReader(tls.inputStream, Charsets.US_ASCII))
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                        upstreamHeaders += line
                    }
                    val html = "<html><head><title>v</title></head><body>vid</body></html>"
                    tls.outputStream.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                            "Transfer-Encoding: chunked\r\n\r\n" +
                            html.length.toString(16) + "\r\n" + html + "\r\n0\r\n\r\n")
                            .toByteArray(Charsets.US_ASCII),
                    )
                    tls.outputStream.flush()
                    Thread.sleep(500)
                    tls.close()
                }
            } catch (_: Exception) {
            }
        }
        val pair = socketPair()
        val response = AtomicReference<String>()
        val clientThread = thread(isDaemon = true) {
            try {
                val context = contextTrusting(agCa.certificate)
                val tls = context.socketFactory.createSocket(pair.client, "video-host.example", 443, true) as SSLSocket
                val parameters = tls.sslParameters
                parameters.endpointIdentificationAlgorithm = "HTTPS"
                setHttp11Alpn(parameters)
                tls.sslParameters = parameters
                tls.startHandshake()
                tls.outputStream.write(
                    ("GET /v/x HTTP/1.1\r\nHost: video-host.example\r\n" +
                        "Accept: text/html\r\nAccept-Encoding: gzip, deflate, br\r\n" +
                        "Sec-Fetch-Dest: document\r\nConnection: close\r\n\r\n")
                        .toByteArray(Charsets.US_ASCII),
                )
                tls.outputStream.flush()
                response.set(String(tls.inputStream.readBytes(), Charsets.US_ASCII))
                tls.close()
            } catch (e: Exception) {
                response.compareAndSet(null, "CLIENT-ERROR: ${e.javaClass.simpleName}")
            }
        }
        val prefix = peekClientHello(pair.engineInput)
        val upstream = Socket("127.0.0.1", upstreamServer.localPort)
        val injected = CopyOnWriteArrayList<Boolean>()
        val mitm = MitmEngine(
            certificateAuthorityProvider = { agCa },
            isBlocked = { false },
            scriptletsFor = { host -> scriptlets.forHost(host) },
            onInjected = { scriptlet, _, _ -> injected += scriptlet },
            upstreamSslSocketFactory = contextTrusting(upstreamCa.certificate).socketFactory,
            log = { engineLogs += it },
        )
        val outcome = mitm.handle(pair.engineSide, pair.engineInput, prefix, "video-host.example", upstream, 443, executor)
        clientThread.join(10_000)
        assertEquals("logs=$engineLogs response=[${response.get()}]", MitmEngine.Outcome.HANDLED, outcome)
        assertTrue("response=[${response.get()}]", response.get().contains("window.open=function"))
        assertEquals(listOf(true), injected.toList())
        assertTrue("headers=$upstreamHeaders", upstreamHeaders.any { it.equals("Accept-Encoding: gzip, identity", true) })
        pair.close()
        upstreamServer.close()
    }


    @Test
    fun `embed iframe document gets popup guard without scriptlet rules`() {
        // Regression v0.6.9: video-host embed iframe (Sec-Fetch-Dest: iframe)
        // on a host with NO scriptlet rules must still receive the generic
        // popup guard, and the guard callback must fire separately.
        val leaf = upstreamCa.issueLeaf("embed.test")
        val upstreamContext = SSLContext.getInstance("TLS")
        upstreamContext.init(arrayOf<KeyManager>(LeafKeyManager(leaf.privateKey, leaf.chain)), null, null)
        val upstreamServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            try {
                upstreamServer.accept().use { accepted ->
                    accepted.soTimeout = 10_000
                    val tls = upstreamContext.socketFactory.createSocket(
                        accepted, accepted.inetAddress.hostAddress, accepted.port, true,
                    ) as SSLSocket
                    tls.useClientMode = false
                    tls.startHandshake()
                    val reader = BufferedReader(InputStreamReader(tls.inputStream, Charsets.US_ASCII))
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                    }
                    val html = "<html><head><title>e</title></head><body>player</body></html>"
                    tls.outputStream.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n" +
                            "Content-Length: " + html.length + "\r\n\r\n" + html)
                            .toByteArray(Charsets.US_ASCII),
                    )
                    tls.outputStream.flush()
                    Thread.sleep(500)
                    tls.close()
                }
            } catch (_: Exception) {
            }
        }
        val pair = socketPair()
        val response = AtomicReference<String>()
        val clientThread = thread(isDaemon = true) {
            try {
                val context = contextTrusting(agCa.certificate)
                val tls = context.socketFactory.createSocket(pair.client, "embed.test", 443, true) as SSLSocket
                val parameters = tls.sslParameters
                parameters.endpointIdentificationAlgorithm = "HTTPS"
                setHttp11Alpn(parameters)
                tls.sslParameters = parameters
                tls.startHandshake()
                tls.outputStream.write(
                    ("GET /e/x HTTP/1.1\r\nHost: embed.test\r\n" +
                        "Accept: text/html\r\nSec-Fetch-Dest: iframe\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                )
                tls.outputStream.flush()
                response.set(String(tls.inputStream.readBytes(), Charsets.US_ASCII))
                tls.close()
            } catch (e: Exception) {
                response.compareAndSet(null, "CLIENT-ERROR: ${e.javaClass.simpleName}")
            }
        }
        val prefix = peekClientHello(pair.engineInput)
        val upstream = Socket("127.0.0.1", upstreamServer.localPort)
        val guardInjected = CopyOnWriteArrayList<Boolean>()
        val documents = CopyOnWriteArrayList<Unit>()
        val mitm = MitmEngine(
            certificateAuthorityProvider = { agCa },
            isBlocked = { false },
            popupGuardFor = { true },
            onInjected = { _, _, guard -> guardInjected += guard },
            onDocumentSeen = { documents += Unit },
            upstreamSslSocketFactory = contextTrusting(upstreamCa.certificate).socketFactory,
            log = { engineLogs += it },
        )
        val outcome = mitm.handle(pair.engineSide, pair.engineInput, prefix, "embed.test", upstream, 443, executor)
        clientThread.join(10_000)
        assertEquals("logs=$engineLogs response=[${response.get()}]", MitmEngine.Outcome.HANDLED, outcome)
        assertTrue("response=[${response.get()}]", response.get().contains("guardedOpen"))
        assertEquals(listOf(true), guardInjected.toList())
        assertEquals(1, documents.size)
        pair.close()
        upstreamServer.close()
    }

    @Test
    fun `large content-length body is byte exact`() {
        val body = deterministicBytes(512 * 1024)
        val upstreamServer = startCustomUpstream("example.test") { output ->
            output.write(
                (
                    "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII),
            )
            output.write(body)
            output.flush()
        }
        val received = runClientExchange(upstreamServer)
        assertTrue(received.contentEquals(body))
        upstreamServer.close()
    }

    @Test
    fun `large chunked body framing and bytes are exact`() {
        val body = deterministicBytes(300 * 1024)
        val chunkSizes = listOf(1, 100, 16_384, 65_536, 7, 100_000)
        val framed = java.io.ByteArrayOutputStream()
        var offset = 0
        var index = 0
        while (offset < body.size) {
            val size = minOf(chunkSizes[index++ % chunkSizes.size], body.size - offset)
            framed.write("${size.toString(16)}\r\n".toByteArray(Charsets.US_ASCII))
            framed.write(body, offset, size)
            framed.write("\r\n".toByteArray(Charsets.US_ASCII))
            offset += size
        }
        framed.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
        val upstreamServer = startCustomUpstream("example.test") { output ->
            output.write(
                (
                    "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII),
            )
            output.write(framed.toByteArray())
            output.flush()
        }
        val received = runClientExchange(upstreamServer)
        assertTrue(received.contentEquals(framed.toByteArray()))
        upstreamServer.close()
    }

    @Test
    fun `eof body is byte exact`() {
        val body = deterministicBytes(200 * 1024)
        val upstreamServer = startCustomUpstream("example.test") { output ->
            output.write(
                "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n"
                    .toByteArray(Charsets.US_ASCII),
            )
            output.write(body)
            output.flush()
        }
        val received = runClientExchange(upstreamServer)
        assertTrue(received.contentEquals(body))
        upstreamServer.close()
    }

    @Test
    fun `trickling body is forwarded without waiting to fill a buffer`() {
        val first = deterministicBytes(100)
        val rest = deterministicBytes(50_000)
        val clientSawFirst = java.util.concurrent.CountDownLatch(1)
        val upstreamWaited = AtomicReference<Boolean>()
        val upstreamServer = startCustomUpstream("example.test") { output ->
            output.write(
                (
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Length: ${first.size + rest.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII),
            )
            output.write(first)
            output.flush()
            // The client must receive these 100 bytes while the rest
            // is still unsent; a gathering read that waits to fill
            // 64KB would deadlock here until the timeout.
            upstreamWaited.set(
                clientSawFirst.await(5, java.util.concurrent.TimeUnit.SECONDS),
            )
            output.write(rest)
            output.flush()
        }
        val received = runClientExchange(upstreamServer) { input, headLength ->
            val buffer = ByteArray(headLength + first.size)
            var read = 0
            while (read < buffer.size) {
                val n = input.read(buffer, read, buffer.size - read)
                assertTrue(n > 0)
                read += n
            }
            clientSawFirst.countDown()
            buffer.copyOfRange(headLength, buffer.size) + input.readBytes()
        }
        assertEquals(true, upstreamWaited.get())
        assertTrue(received.contentEquals(first + rest))
        upstreamServer.close()
    }

    /** Records every write call size and the exact bytes, in order. */
    private class RecordingOutputStream : java.io.OutputStream() {
        val writeSizes = mutableListOf<Int>()
        val bytes = java.io.ByteArrayOutputStream()
        override fun write(b: Int) {
            writeSizes.add(1)
            bytes.write(b)
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            writeSizes.add(len)
            bytes.write(b, off, len)
        }
    }

    /**
     * A TLS-record-shaped source: each read returns at most 16KB
     * and available() always returns 0, exactly the Android TLS
     * stream behaviour that defeated the old read-side gathering.
     */
    private fun recordStream(payload: ByteArray): InputStream =
        object : InputStream() {
            private var position = 0
            override fun read(): Int = throw UnsupportedOperationException()
            override fun available(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (position >= payload.size) return -1
                val count = minOf(len, 16 * 1024, payload.size - position)
                System.arraycopy(payload, position, b, off, count)
                position += count
                return count
            }
        }

    @Test
    fun `inspected copy coalesces writes when available is always zero`() {
        // 256KB arriving as sixteen 16KB records must leave as four
        // 64KB writes, byte-exact, with no available() signal.
        val payload = deterministicBytes(256 * 1024)
        val recording = RecordingOutputStream()
        val output = CoalescingOutputStream(recording)
        val ok = MitmEngine.copyExactBytes(
            recordStream(payload), output, payload.size.toLong(),
            ByteArray(64 * 1024),
        )
        assertTrue(ok)
        assertEquals(listOf(65_536, 65_536, 65_536, 65_536), recording.writeSizes)
        assertTrue(recording.bytes.toByteArray().contentEquals(payload))
    }

    @Test
    fun `small framed message is delivered without waiting to fill`() {
        // The stream would throw on any second read: a 100-byte
        // body must be copied and flushed from the first read
        // alone, never held waiting for a fuller buffer.
        val payload = deterministicBytes(100)
        var reads = 0
        val stream = object : InputStream() {
            override fun read(): Int = throw UnsupportedOperationException()
            override fun available(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reads++
                check(reads == 1) { "copy waited for more than the message" }
                System.arraycopy(payload, 0, b, off, payload.size)
                return payload.size
            }
        }
        val recording = RecordingOutputStream()
        val ok = MitmEngine.copyExactBytes(
            stream, CoalescingOutputStream(recording),
            payload.size.toLong(), ByteArray(64 * 1024),
        )
        assertTrue(ok)
        assertEquals(listOf(100), recording.writeSizes)
        assertTrue(recording.bytes.toByteArray().contentEquals(payload))
    }

    /** Captures the delayed-flush task instead of running it. */
    private class FakeFlushScheduler {
        var task: Runnable? = null
        var cancelled = false
        val schedule: (Runnable) -> () -> Unit = { runnable ->
            task = runnable
            ({ cancelled = true })
        }
        fun fire() {
            val pending = task
            task = null
            pending?.run()
        }
    }

    @Test
    fun `paused sender bytes leave on the scheduled flush`() {
        // The exact audit case: 32KB (two full TLS records) arrive,
        // then the sender pauses waiting for the peer to consume.
        // The bytes must not sit gathered until more data or a 30s
        // read timeout: the scheduled flush delivers them whole.
        val payload = deterministicBytes(32 * 1024)
        val recording = RecordingOutputStream()
        val scheduler = FakeFlushScheduler()
        val output = CoalescingOutputStream(
            recording, scheduleDelayedFlush = scheduler.schedule,
        )
        output.write(payload, 0, 16 * 1024)
        output.write(payload, 16 * 1024, 16 * 1024)
        // Still gathered (that is the coalescing), one flush armed.
        assertEquals(0, recording.bytes.size())
        assertTrue(scheduler.task != null)
        scheduler.fire()
        assertEquals(listOf(32 * 1024), recording.writeSizes)
        assertTrue(recording.bytes.toByteArray().contentEquals(payload))
        // An explicit flush cancels the armed one: no double send.
        output.write(payload, 0, 100)
        output.flush()
        assertTrue(scheduler.cancelled)
        scheduler.fire()
        assertEquals(listOf(32 * 1024, 100), recording.writeSizes)
    }

    @Test
    fun `chunk data and its CRLF leave in one write`() {
        // Chunked framing appends CRLF after the data: copying with
        // flushAtEnd off lets data + CRLF share one gathered write
        // instead of a 2-byte TLS record of its own.
        val payload = deterministicBytes(16 * 1024)
        val recording = RecordingOutputStream()
        val scheduler = FakeFlushScheduler()
        val output = CoalescingOutputStream(
            recording, scheduleDelayedFlush = scheduler.schedule,
        )
        val ok = MitmEngine.copyExactBytes(
            recordStream(payload), output, payload.size.toLong(),
            ByteArray(64 * 1024), flushAtEnd = false,
        )
        assertTrue(ok)
        output.write("\r\n".toByteArray(Charsets.ISO_8859_1))
        output.flush()
        assertEquals(listOf(16 * 1024 + 2), recording.writeSizes)
        assertTrue(
            recording.bytes.toByteArray()
                .contentEquals(payload + "\r\n".toByteArray(Charsets.ISO_8859_1)),
        )
    }

    @Test
    fun `read failure mid copy loses no gathered bytes`() {
        // Three 16KB records arrive, then the stream breaks. Every
        // byte read must still be delivered by the teardown flush,
        // in order, as one coalesced write.
        val payload = deterministicBytes(256 * 1024)
        var position = 0
        val stream = object : InputStream() {
            override fun read(): Int = throw UnsupportedOperationException()
            override fun available(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (position >= 48 * 1024) {
                    throw java.io.IOException("connection reset")
                }
                val count = minOf(len, 16 * 1024)
                System.arraycopy(payload, position, b, off, count)
                position += count
                return count
            }
        }
        val recording = RecordingOutputStream()
        val output = CoalescingOutputStream(recording)
        val ok = MitmEngine.copyExactBytes(
            stream, output, payload.size.toLong(), ByteArray(64 * 1024),
        )
        assertEquals(false, ok)
        output.flush() // teardown flush, as in handle()'s finally
        assertEquals(listOf(48 * 1024), recording.writeSizes)
        assertTrue(
            recording.bytes.toByteArray()
                .contentEquals(payload.copyOf(48 * 1024)),
        )
    }

    @Test
    fun `coalescing keeps order across head and large body writes`() {
        // A small head already buffered, then a body write larger
        // than the buffer: bytes stay in order and leave in full
        // 64KB writes plus the flushed remainder.
        val head = deterministicBytes(500)
        val body = deterministicBytes(100 * 1024)
        val recording = RecordingOutputStream()
        val output = CoalescingOutputStream(recording)
        output.write(head)
        output.write(body)
        output.flush()
        assertEquals(listOf(65_536, 500 + 100 * 1024 - 65_536), recording.writeSizes)
        assertTrue(recording.bytes.toByteArray().contentEquals(head + body))
    }

    @Test
    fun `second keep-alive request works after large chunked body`() {
        // Framing must land exactly on the chunked terminator so the
        // same TLS connection can carry a second inspected request.
        val body = deterministicBytes(300 * 1024)
        val framed = java.io.ByteArrayOutputStream()
        var offset = 0
        while (offset < body.size) {
            val size = minOf(65_536, body.size - offset)
            framed.write("${size.toString(16)}\r\n".toByteArray(Charsets.US_ASCII))
            framed.write(body, offset, size)
            framed.write("\r\n".toByteArray(Charsets.US_ASCII))
            offset += size
        }
        framed.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
        val head1 = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n"
            .toByteArray(Charsets.US_ASCII)
        val head2 = (
            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\n" +
                "Connection: close\r\n\r\nok"
            ).toByteArray(Charsets.US_ASCII)
        val secondRequestLine = AtomicReference<String>()
        val upstreamServer = startKeepAliveUpstream("example.test") { index, line, output ->
            if (index == 0) {
                output.write(head1)
                output.write(framed.toByteArray())
            } else {
                secondRequestLine.set(line)
                output.write(head2)
            }
            output.flush()
        }
        val pair = socketPair()
        val received = AtomicReference<ByteArray>()
        val clientThread = thread(isDaemon = true) {
            try {
                val context = contextTrusting(agCa.certificate)
                val tls = context.socketFactory.createSocket(
                    pair.client, "example.test", 443, true,
                ) as SSLSocket
                val parameters = tls.sslParameters
                parameters.endpointIdentificationAlgorithm = "HTTPS"
                setHttp11Alpn(parameters)
                tls.sslParameters = parameters
                tls.startHandshake()
                tls.outputStream.write(
                    (
                        "GET /big HTTP/1.1\r\nHost: example.test\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII),
                )
                tls.outputStream.flush()
                val first = ByteArray(head1.size + framed.size())
                var read = 0
                while (read < first.size) {
                    val n = tls.inputStream.read(first, read, first.size - read)
                    assertTrue(n > 0)
                    read += n
                }
                tls.outputStream.write(
                    (
                        "GET /second HTTP/1.1\r\nHost: example.test\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII),
                )
                tls.outputStream.flush()
                received.set(first + tls.inputStream.readBytes())
                tls.close()
            } catch (e: Exception) {
                received.compareAndSet(
                    null,
                    "CLIENT-ERROR: ${e.javaClass.simpleName}: ${e.message}"
                        .toByteArray(Charsets.US_ASCII),
                )
                // Unblock the engine's next-head read on failure
                // instead of leaving it to the idle reap.
                runCatching { pair.client.close() }
            }
        }
        val prefix = peekClientHello(pair.engineInput)
        val upstream = Socket("127.0.0.1", upstreamServer.localPort)
        val outcome = engine().handle(
            client = pair.engineSide,
            clientInput = pair.engineInput,
            prefix = prefix,
            host = "example.test",
            upstream = upstream,
            upstreamPort = 443,
            executor = executor,
        )
        clientThread.join(15_000)
        assertEquals("engineLogs=$engineLogs", MitmEngine.Outcome.HANDLED, outcome)
        assertEquals("GET /second HTTP/1.1", secondRequestLine.get())
        assertTrue(
            "received=${received.get()?.size} expected=" +
                "${head1.size + framed.size() + head2.size}",
            received.get()?.contentEquals(
                head1 + framed.toByteArray() + head2,
            ) == true,
        )
        pair.close()
        upstreamServer.close()
    }

    private fun deterministicBytes(size: Int): ByteArray =
        ByteArray(size) { (it * 31 % 251).toByte() }

    /**
     * Runs one GET through the engine against [upstreamServer] and
     * returns the response body bytes (after the head). [readBody]
     * may take over reading once the head length is known.
     */
    private fun runClientExchange(
        upstreamServer: ServerSocket,
        readBody: ((InputStream, Int) -> ByteArray)? = null,
    ): ByteArray {
        val pair = socketPair()
        val body = AtomicReference<ByteArray>()
        val clientThread = thread(isDaemon = true) {
            try {
                val context = contextTrusting(agCa.certificate)
                val tls = context.socketFactory.createSocket(
                    pair.client, "example.test", 443, true,
                ) as SSLSocket
                val parameters = tls.sslParameters
                parameters.endpointIdentificationAlgorithm = "HTTPS"
                setHttp11Alpn(parameters)
                tls.sslParameters = parameters
                tls.startHandshake()
                tls.outputStream.write(
                    (
                        "GET /big HTTP/1.1\r\nHost: example.test\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII),
                )
                tls.outputStream.flush()
                if (readBody == null) {
                    val all = tls.inputStream.readBytes()
                    val headEnd = indexOfHeadEnd(all)
                    assertTrue(headEnd > 0)
                    body.set(all.copyOfRange(headEnd, all.size))
                } else {
                    // Peek the head length by reading byte-wise until
                    // the blank line, then hand the stream over. The
                    // head bytes are consumed here; readBody receives
                    // a stream positioned at the body and a head
                    // length of 0 for its own framing math.
                    val head = java.io.ByteArrayOutputStream()
                    var matched = 0
                    val marker = "\r\n\r\n".toByteArray(Charsets.US_ASCII)
                    while (matched < marker.size) {
                        val b = tls.inputStream.read()
                        assertTrue(b >= 0)
                        head.write(b)
                        matched = if (b.toByte() == marker[matched]) {
                            matched + 1
                        } else if (b.toByte() == marker[0]) {
                            1
                        } else {
                            0
                        }
                    }
                    assertTrue(
                        String(head.toByteArray(), Charsets.US_ASCII)
                            .contains("200 OK"),
                    )
                    body.set(readBody(tls.inputStream, 0))
                }
                tls.close()
            } catch (e: Exception) {
                body.compareAndSet(
                    null,
                    "CLIENT-ERROR: ${e.javaClass.simpleName}: ${e.message}"
                        .toByteArray(Charsets.US_ASCII),
                )
            }
        }
        val prefix = peekClientHello(pair.engineInput)
        val upstream = Socket("127.0.0.1", upstreamServer.localPort)
        val outcome = engine().handle(
            client = pair.engineSide,
            clientInput = pair.engineInput,
            prefix = prefix,
            host = "example.test",
            upstream = upstream,
            upstreamPort = 443,
            executor = executor,
        )
        clientThread.join(15_000)
        assertEquals(
            "engineLogs=$engineLogs",
            MitmEngine.Outcome.HANDLED,
            outcome,
        )
        pair.close()
        return body.get() ?: ByteArray(0)
    }

    private fun indexOfHeadEnd(bytes: ByteArray): Int {
        val marker = "\r\n\r\n".toByteArray(Charsets.US_ASCII)
        outer@ for (i in 0..bytes.size - marker.size) {
            for (j in marker.indices) {
                if (bytes[i + j] != marker[j]) continue@outer
            }
            return i + marker.size
        }
        return -1
    }

    /** TLS upstream that reads the request head, then runs [respond]. */
    private fun startCustomUpstream(
        host: String,
        respond: (java.io.OutputStream) -> Unit,
    ): ServerSocket {
        val leaf = upstreamCa.issueLeaf(host)
        val context = SSLContext.getInstance("TLS")
        context.init(
            arrayOf<KeyManager>(LeafKeyManager(leaf.privateKey, leaf.chain)),
            null,
            null,
        )
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            try {
                server.accept().use { accepted ->
                    accepted.soTimeout = 15_000
                    val tls = context.socketFactory.createSocket(
                        accepted,
                        accepted.inetAddress.hostAddress,
                        accepted.port,
                        true,
                    ) as SSLSocket
                    tls.useClientMode = false
                    tls.startHandshake()
                    val reader = BufferedReader(
                        InputStreamReader(tls.inputStream, Charsets.US_ASCII),
                    )
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                    }
                    respond(tls.outputStream)
                    tls.close()
                }
            } catch (_: Exception) {
                // Client-side assertions surface failures.
            }
        }
        return server
    }

    /**
     * TLS upstream serving two sequential requests on one connection;
     * [respond] gets the request index, its request line, and the
     * output stream. The first response must keep the connection
     * alive (no Connection: close) for the second to arrive.
     */
    private fun startKeepAliveUpstream(
        host: String,
        respond: (Int, String?, java.io.OutputStream) -> Unit,
    ): ServerSocket {
        val leaf = upstreamCa.issueLeaf(host)
        val context = SSLContext.getInstance("TLS")
        context.init(
            arrayOf<KeyManager>(LeafKeyManager(leaf.privateKey, leaf.chain)),
            null,
            null,
        )
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            try {
                server.accept().use { accepted ->
                    accepted.soTimeout = 15_000
                    val tls = context.socketFactory.createSocket(
                        accepted,
                        accepted.inetAddress.hostAddress,
                        accepted.port,
                        true,
                    ) as SSLSocket
                    tls.useClientMode = false
                    tls.startHandshake()
                    val reader = BufferedReader(
                        InputStreamReader(tls.inputStream, Charsets.US_ASCII),
                    )
                    for (index in 0..1) {
                        val requestLine = reader.readLine()
                        while (true) {
                            val line = reader.readLine()
                            if (line.isNullOrEmpty()) break
                        }
                        respond(index, requestLine, tls.outputStream)
                    }
                    tls.close()
                }
            } catch (_: Exception) {
                // Client-side assertions surface failures.
            }
        }
        return server
    }

    // -------------------------------------------------------------- helpers

    private class SocketPair(
        val client: Socket,
        val engineSide: Socket,
        val engineInput: BufferedInputStream,
        private val listener: ServerSocket,
    ) {
        fun close() {
            runCatching { client.close() }
            runCatching { engineSide.close() }
            runCatching { listener.close() }
        }
    }

    private fun socketPair(): SocketPair {
        val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val client = Socket("127.0.0.1", listener.localPort)
        val engineSide = listener.accept()
        client.soTimeout = 10_000
        engineSide.soTimeout = 5_000
        return SocketPair(
            client = client,
            engineSide = engineSide,
            engineInput = BufferedInputStream(engineSide.getInputStream()),
            listener = listener,
        )
    }

    /** Reads the client's first flight exactly like SocksServer does. */
    private fun peekClientHello(input: InputStream): ByteArray {
        val buffer = ByteArray(20 * 1024)
        var length = 0
        while (length < buffer.size) {
            val read = input.read(buffer, length, buffer.size - length)
            if (read < 0) break
            length += read
            when (TlsSni.parse(buffer, length)) {
                is TlsSni.Result.Sni, is TlsSni.Result.NoSni, TlsSni.Result.NotTls ->
                    return buffer.copyOf(length)
                TlsSni.Result.NeedMore -> Unit
            }
        }
        return buffer.copyOf(length)
    }

    private fun startTlsClient(
        plain: Socket,
        host: String,
        path: String,
        response: AtomicReference<String>,
    ): Thread = thread(isDaemon = true) {
        try {
            val context = contextTrusting(agCa.certificate)
            val tls = context.socketFactory.createSocket(plain, host, 443, true)
                as SSLSocket
            val parameters = tls.sslParameters
            parameters.endpointIdentificationAlgorithm = "HTTPS"
            setHttp11Alpn(parameters)
            tls.sslParameters = parameters
            tls.startHandshake()
            tls.outputStream.write(
                "GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n"
                    .toByteArray(Charsets.US_ASCII),
            )
            tls.outputStream.flush()
            response.set(String(tls.inputStream.readBytes(), Charsets.US_ASCII))
            tls.close()
        } catch (e: Exception) {
            response.compareAndSet(
                null,
                "CLIENT-ERROR: ${e.javaClass.simpleName}: ${e.message}",
            )
        }
    }

    private fun startUpstreamTlsServer(
        host: String,
        requestLine: AtomicReference<String>,
    ): ServerSocket {
        val leaf = upstreamCa.issueLeaf(host)
        val context = SSLContext.getInstance("TLS")
        context.init(
            arrayOf<KeyManager>(LeafKeyManager(leaf.privateKey, leaf.chain)),
            null,
            null,
        )
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            try {
                server.accept().use { accepted ->
                    accepted.soTimeout = 10_000
                    val tls = context.socketFactory.createSocket(
                        accepted,
                        accepted.inetAddress.hostAddress,
                        accepted.port,
                        true,
                    ) as SSLSocket
                    tls.useClientMode = false
                    tls.startHandshake()
                    val reader = BufferedReader(
                        InputStreamReader(tls.inputStream, Charsets.US_ASCII),
                    )
                    requestLine.set(reader.readLine())
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                    }
                    val body = "ok"
                    tls.outputStream.write(
                        (
                            "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n" +
                                "Connection: close\r\n\r\n" + body
                            ).toByteArray(Charsets.US_ASCII),
                    )
                    tls.outputStream.flush()
                    tls.close()
                }
            } catch (_: Exception) {
                // Test assertions on the client side surface failures.
            }
        }
        return server
    }

    private fun contextTrusting(caCertificate: X509Certificate): SSLContext {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(
                chain: Array<out X509Certificate>?,
                authType: String?,
            ) = Unit

            override fun checkServerTrusted(
                chain: Array<out X509Certificate>?,
                authType: String?,
            ) {
                val leaf = chain?.firstOrNull()
                    ?: throw java.security.cert.CertificateException("Empty chain")
                leaf.verify(caCertificate.publicKey)
                leaf.checkValidity()
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> =
                arrayOf(caCertificate)
        }
        return SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustManager), null)
        }
    }
}
