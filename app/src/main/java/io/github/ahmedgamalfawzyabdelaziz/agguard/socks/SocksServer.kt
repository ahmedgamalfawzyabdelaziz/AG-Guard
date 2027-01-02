package io.github.ahmedgamalfawzyabdelaziz.agguard.socks

import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CertificateAuthority
import io.github.ahmedgamalfawzyabdelaziz.agguard.dns.Dns
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.BlocklistHolder
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterLists
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.PushAllowlist
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.mitm.MitmEngine
import io.github.ahmedgamalfawzyabdelaziz.agguard.tls.TlsSni
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local SOCKS5 server: the filtering heart of Phase 1.
 *
 * hev-socks5-tunnel converts TUN packets into SOCKS5 and connects here over
 * loopback. This server decides, per connection / DNS query, whether the
 * destination domain is blocked, and only then opens a real outbound socket.
 *
 * Security properties:
 *  - Binds 127.0.0.1 only, on an ephemeral port chosen by the OS.
 *  - Requires RFC 1929 username/password auth with a per-session random
 *    password (generated in [Credentials.generate], handed to hev via its
 *    config file in app-private storage). Other apps on the device cannot
 *    use this proxy even if they find the port.
 *  - Every outbound socket is passed through [protectSocket] /
 *    [protectDatagram] (VpnService.protect) and the app excludes itself
 *    from the VPN, so outbound traffic can never loop back into the TUN.
 *  - No URLs or payloads are logged; only counters and blocked domains
 *    (see [FilterStats]).
 *
 * Phase 2: when [inspectionActive] is true (user preference on, local CA
 * generated and installed in the Android user trust store — see CaManager),
 * TCP/443 connections with a visible SNI are handed to [MitmEngine] for
 * HTTPS inspection instead of plain relay. With inspection inactive the
 * Phase 1 behavior is unchanged: SNI blocking for IP destinations, plain
 * relay otherwise. QUIC (UDP/443) is dropped by default (v0.6.0):
 * HTTP/3 bypasses SNI, URL rules and scriptlet injection entirely,
 * which is how popups survived on a Chromium browser (Secure DNS hands it SVCB
 * records our DNS suppression never sees). Dropping UDP/443 makes
 * browsers fall back to TCP+TLS, where inspection applies; apps
 * that only speak QUIC to a host would lose it, so it is toggleable.
 */
class SocksServer(
    private val blocklist: BlocklistHolder,
    private val credentials: Credentials,
    private val protectSocket: (Socket) -> Boolean,
    private val protectDatagram: (DatagramSocket) -> Boolean,
    /** Binds an outbound socket to the underlying (non-VPN) network. */
    private val bindSocketToNetwork: (Socket) -> Unit = {},
    private val bindDatagramToNetwork: (DatagramSocket) -> Unit = {},
    /**
     * Resolvers allowed DNS queries are forwarded to, in order. Evaluated
     * per query so a Wi-Fi <-> mobile-data switch is picked up immediately
     * (v0.2.6 captured one resolver at start; after a network switch it
     * pointed at the old network's DNS and every lookup blackholed).
     * Later entries are fallbacks tried when earlier ones time out.
     */
    private val upstreamDnsServers: () -> List<InetAddress>,
    private val upstreamDnsPort: Int = 53,
    /**
     * Public resolvers tried only when the network resolvers give no
     * good answer (timeout, SERVFAIL, REFUSED, truncated). Injectable
     * so tests can point them at loopback.
     */
    private val publicDnsServers: () -> List<InetAddress> = {
        listOf("1.1.1.1", "8.8.8.8")
            .mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
    },
    /** HTTPS inspection gate, evaluated per TCP/443 connection. */
    private val inspectionActive: () -> Boolean = { false },
    /** Local CA for leaf issuance; null disables MITM for that connection. */
    private val certificateAuthorityProvider: () -> CertificateAuthority? = { null },
    /** Drop QUIC (UDP/443) so browsers fall back to inspected TCP. */
    private val blockQuic: () -> Boolean = { true },
    private val blockPopups: () -> Boolean = { true },
    private val loadBypassSnapshot: () -> Map<String, Long> = { emptyMap() },
    private val saveBypassSnapshot: (Map<String, Long>) -> Unit = {},
    /** Network resolvers look stale; owner should drop its cache. */
    private val onDnsResolversStale: () -> Unit = {},
    /** Age after which a never-replied UDP session may be evicted under pressure. */
    private val udpNeverRepliedEvictMs: Long = UDP_NEVER_REPLIED_EVICT_MS,
    /** Pool/connection caps sized to the device (see DeviceLimits);
     *  the default is the historical strong-device profile. */
    private val limits: io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.DeviceLimits =
        io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.DeviceLimits.STRONG,
) {
    data class Credentials(val username: String, val password: String) {
        companion object {
            fun generate(): Credentials {
                val bytes = ByteArray(24)
                SecureRandom().nextBytes(bytes)
                val password = bytes.joinToString("") { "%02x".format(it) }
                return Credentials(username = "agguard", password = password)
            }
        }
    }

    private val running = AtomicBoolean(false)
    private val connectFailureLogs = java.util.concurrent.atomic.AtomicInteger(0)
    private val bindFailureLogs = java.util.concurrent.atomic.AtomicInteger(0)
    private val dnsFailureLogs = java.util.concurrent.atomic.AtomicInteger(0)

    // Last resolver that answered: tried first so a slow/dead first
    // resolver (router DNS) does not tax every lookup serially.
    @Volatile
    private var lastGoodDnsServer: String? = null
    private val dnsFailureStreak = java.util.concurrent.atomic.AtomicInteger(0)

    // Bounded DNS answer cache (qname/qtype -> response + expiry) and
    // IP -> qname map used to let QUIC through only to never-inspect
    // service hosts. In-memory only; nothing is logged or persisted.
    private data class DnsCacheEntry(val response: ByteArray, val expiryMs: Long)
    private val dnsCache = ConcurrentHashMap<String, DnsCacheEntry>()
    private val ipHostCache = ConcurrentHashMap<String, Pair<String, Long>>()

    // Network generation for DNS, on the udpGeneration pattern: a
    // lookup that started before a switch must not write its (old
    // network's) answer into the cache the switch just cleared, nor
    // resurrect the old last-good resolver / failure streak. The
    // lock makes "check generation + write cache" atomic against
    // invalidateDnsCache; it is held only for map operations.
    private val dnsGeneration =
        java.util.concurrent.atomic.AtomicInteger(0)
    private val dnsCacheLock = Any()
    private val longConnectionDrops = java.util.concurrent.atomic.AtomicInteger(0)
    private var serverChannel: ServerSocketChannel? = null
    private val connectionPermits = Semaphore(limits.maxConnections)
    private val udpSessionPermits = Semaphore(limits.maxUdpSessions)
    private val rejectedTasks = java.util.concurrent.atomic.AtomicInteger(0)
    private val udpEvicted = java.util.concurrent.atomic.AtomicInteger(0)
    private val udpNetworkClosed = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var udpGeneration = 0

    // Setup pool: SOCKS handshake, DNS resolve, upstream connect, SNI
    // peek only — short-lived work. MITM relays have their own pool
    // below. Plain
    // relays run on SelectorRelay's single thread, so a live plain
    // connection holds no pool thread at all. v0.4.3 diagnostics: the
    // old thread-per-direction relay saturated its 192 cap under real
    // keep-alive load (2877 dropped attempts in ~9h) even with idle
    // reaping — the thread model was the ceiling, not the traffic.
    // Bounded queue: a connect-failure retry storm queues briefly,
    // then excess connections are dropped gracefully, never crash
    // (v0.4.0 saturation crash).
    // core == max with core-thread timeout: with core=0 and a bounded
    // queue, tasks would sit in the queue and no thread would ever
    // start until it filled (emulator gate caught exactly that:
    // TCP never flowed). Threads still die after 60s idle.
    private val executor = java.util.concurrent.ThreadPoolExecutor(
        limits.setupThreads,
        limits.setupThreads,
        60L,
        java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue(limits.setupQueue),
        daemonThreads("socks"),
    ).apply { allowCoreThreadTimeOut(true) }

    private val selectorRelay = SelectorRelay { message -> AppLog.log("SocksServer", message) }

    // MITM relays run on their OWN pool, never the setup pool.
    // v0.4.4 device diagnostics: tcpPool=128 tcpActive=128
    // tcpQueued=173 with only 304 active connections — every inspected
    // keep-alive connection held TWO setup threads (caller + relay
    // downloader) for its whole lifetime, so ~64 inspected connections
    // starved all new connection setup behind them and browsing
    // crawled. Setup threads now only handshake/connect/peek and hand
    // inspected connections here. Concurrency is capped by permits;
    // when full, inspection is skipped and the connection plain-relays
    // (fail-open, SNI blocking already applied) instead of queueing.
    private val mitmPermits = Semaphore(limits.maxMitmConnections)
    private val mitmSkipped = java.util.concurrent.atomic.AtomicInteger(0)
    private val mitmExecutor = java.util.concurrent.ThreadPoolExecutor(
        0,
        limits.maxMitmConnections * 2,
        60L,
        java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue(),
        daemonThreads("socks-mitm"),
    )

    // Short-lived UDP datagram work (DNS forward etc.): bounded queue,
    // excess datagrams are dropped (UDP has no error channel anyway).
    private val udpExecutor = java.util.concurrent.ThreadPoolExecutor(
        0,
        limits.udpWorkers,
        60L,
        java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue(limits.udpQueue),
        daemonThreads("socks-udp"),
    )

    // Long-lived UDP session receivers, one thread per session, capped
    // by udpSessionPermits so they can never starve anything else.
    // Pool is slightly larger than the permit cap: an evicted session
    // frees its permit before its receiver thread exits, and the live
    // session taking its place must still get a thread immediately.
    private val udpSessionExecutor = java.util.concurrent.ThreadPoolExecutor(
        0,
        limits.maxUdpSessions + 8,
        60L,
        java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue(),
        daemonThreads("socks-udp-session"),
    )

    /** Aggregated, never-throwing rejection accounting. */
    private fun noteRejected(where: String) {
        val count = rejectedTasks.incrementAndGet()
        if (count <= 3 || count % 50 == 0) {
            AppLog.log(
                "SocksServer",
                "Saturated: dropped $where (total dropped: $count, " +
                    "active connections: ${limits.maxConnections - connectionPermits.availablePermits()})",
            )
        }
        publishDiagnostics()
    }

    private fun publishDiagnostics() {
        lastDiagnostics =
            "activeConnections=${limits.maxConnections - connectionPermits.availablePermits()}/${limits.maxConnections} " +
                "tcpPool=${executor.poolSize} tcpActive=${executor.activeCount} " +
                "tcpQueued=${executor.queue.size} " +
                "mitmActive=${limits.maxMitmConnections - mitmPermits.availablePermits()}/${limits.maxMitmConnections} " +
                "mitmSkipped=${mitmSkipped.get()} udpPool=${udpExecutor.poolSize} " +
                "udpQueued=${udpExecutor.queue.size} " +
                "udpSessions=${limits.maxUdpSessions - udpSessionPermits.availablePermits()}/${limits.maxUdpSessions} " +
                "udpAssociations=${limits.maxUdpAssociations - udpAssociatePermits.availablePermits()}/${limits.maxUdpAssociations} " +
                "rejectedTasks=${rejectedTasks.get()} udpEvicted=${udpEvicted.get()} " +
                "udpNetworkClosed=${udpNetworkClosed.get()}"
    }
    private val openSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val openDatagrams = ConcurrentHashMap.newKeySet<DatagramSocket>()

    /** Reused DNS response buffer per worker thread (no 64KB alloc/query). */
    private val dnsBuffer = ThreadLocal.withInitial { ByteArray(MAX_UDP_DATAGRAM) }

    private val mitmEngine = MitmEngine(
        certificateAuthorityProvider = certificateAuthorityProvider,
        isBlocked = { host -> blocklist.isBlocked(host) },
        isAdultBlocked = { host -> FilterLists.isAdultBlocked(host) },
        adultBlockingActive = { host ->
            FilterLists.isAdultBlockingActive() &&
                !FilterLists.isUserAllowed(host)
        },
        isAdultReportedPage = { host, path ->
            FilterLists.isAdultReportedPage(host, path)
        },
        onAdultReport = { host, path ->
            FilterLists.reportAdultPage(host, path)
            FilterStats.popupBlocked("adultReported", host)
        },
        isUrlBlocked = { request -> FilterLists.isUrlBlocked(request) },
        scriptletsFor = { host -> FilterLists.scriptletsFor(host) },
        cosmeticFor = { host, generic ->
            FilterLists.cosmeticFor(host, generic)
        },
        popupGuardFor = { host ->
            blockPopups() && !FilterLists.isUserAllowed(host)
        },
        onInjectSkipped = { reason -> FilterStats.injectSkipped(reason) },
        onInjected = { scriptlet, cosmetic, guard ->
            if (scriptlet) FilterStats.scriptletInjected()
            if (cosmetic) FilterStats.cosmeticInjected()
            if (guard) FilterStats.guardInjected()
        },
        onDocumentSeen = { isFrame -> FilterStats.documentSeen(isFrame) },
        onAdultGuardInjected = { FilterStats.adultGuardInjected() },
        onPopupBlocked = { mechanism, host ->
            FilterStats.popupBlocked(mechanism, host)
        },
        onBlocked = { host, category ->
                    FilterStats.httpsBlocked(host, category)
                },
                onAllowedResponse = { category, bytes ->
                    io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.DataSaved
                        .observeAllowed(category, bytes)
                },
        onAllowed = { inspected ->
            FilterStats.tcpAllowed()
            if (inspected) FilterStats.httpsInspected()
        },
        log = { message -> AppLog.log("MitmEngine", message) },
        onBypassChanged = { count -> FilterStats.onMitmBypassedHosts(count) },
        loadBypassSnapshot = loadBypassSnapshot,
        saveBypassSnapshot = saveBypassSnapshot,
    )

    /** Actual bound port after [start]; 0 before. */
    @Volatile
    var boundPort: Int = 0
        private set

    fun start() {
        check(running.compareAndSet(false, true)) { "SocksServer already running" }
        activeInstance = this
        // ServerSocketChannel so accepted clients carry a SocketChannel
        // for SelectorRelay (plain ServerSocket.accept() sockets have a
        // null channel).
        val channel = ServerSocketChannel.open()
        channel.socket().reuseAddress = true
        channel.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        serverChannel = channel
        boundPort = channel.socket().localPort
        selectorRelay.start()
        // Dedicated accept thread: it must never compete with connection
        // handlers for pool threads (that competition caused the v0.4.0
        // saturation crash).
        Thread({
            while (running.get()) {
                val clientChannel = try {
                    channel.accept()
                } catch (e: IOException) {
                    if (!running.get() || !channel.isOpen) break
                    continue // transient accept failure: keep serving
                }
                val client = clientChannel.socket()
                if (!connectionPermits.tryAcquire()) {
                    noteRejected("connection (limit reached)")
                    runCatching { client.close() }
                    continue
                }
                openSockets += client
                // Bound the wait even while queued for a setup thread.
                // Short pre-auth timeout: an unauthenticated socket
                // must not hold a connection slot for long.
                runCatching { client.soTimeout = PRE_AUTH_TIMEOUT_MS }
                publishDiagnostics()
                try {
                    executor.execute {
                        var handedOff = false
                        try {
                            handedOff = handleClient(clientChannel)
                        } catch (_: Exception) {
                            // A single bad connection must never take the server down.
                        } finally {
                            if (!handedOff) {
                                openSockets -= client
                                runCatching { client.close() }
                                connectionPermits.release()
                                publishDiagnostics()
                            }
                            // Handed-off plain relays release their permit
                            // and socket in SelectorRelay's onClose.
                        }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    // Saturation must never crash the process: drop this
                    // connection, keep serving the admitted ones.
                    noteRejected("connection (pool saturated)")
                    openSockets -= client
                    runCatching { client.close() }
                    connectionPermits.release()
                }
            }
        }, "socks-accept").apply { isDaemon = true }.start()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        if (activeInstance === this) activeInstance = null
        runCatching { serverChannel?.close() }
        selectorRelay.stop()
        openSockets.forEach { runCatching { it.close() } }
        openDatagrams.forEach { runCatching { it.close() } }
        executor.shutdownNow()
        mitmExecutor.shutdownNow()
        udpExecutor.shutdownNow()
        udpSessionExecutor.shutdownNow()
        boundPort = 0
    }

    // ------------------------------------------------------------------ TCP

    /** Returns true when the connection was handed to SelectorRelay. */
    private fun handleClient(clientChannel: SocketChannel): Boolean {
        val client = clientChannel.socket()
        client.tcpNoDelay = true
        // A stalled SOCKS handshake must not hold a connection-cap slot
        // forever; relay() replaces this with the idle-check timeout.
        // Until authenticated the budget is short (v0.9.0).
        runCatching { client.soTimeout = PRE_AUTH_TIMEOUT_MS }
        runCatching { client.keepAlive = true }
        val input = BufferedInputStream(client.getInputStream(), BUFFER_SIZE)
        val output = client.getOutputStream()
        // Absolute deadlines, not per-read timeouts: byte-dripping
        // must not hold a setup slot past the budget.
        if (!authenticate(
                input, output, client,
                System.currentTimeMillis() + PRE_AUTH_TIMEOUT_MS,
            )
        ) return false
        runCatching { client.soTimeout = HANDSHAKE_TIMEOUT_MS }

        val request = readRequest(
            input, output, client,
            System.currentTimeMillis() + HANDSHAKE_TIMEOUT_MS,
        ) ?: return false
        return when (request.command) {
            SocksProtocol.CMD_CONNECT ->
                handleConnect(clientChannel, input, output, request)
            SocksProtocol.CMD_UDP_ASSOCIATE ->
                handleUdpAssociate(client, input, output)
            else -> {
                sendReply(output, SocksProtocol.REP_COMMAND_NOT_SUPPORTED, null, 0)
                false
            }
        }
    }

    private fun readDnsTcpFrame(input: InputStream): ByteArray? {
        val header = readFully(input, 2) ?: return null
        val length = ((header[0].toInt() and 0xFF) shl 8) or (header[1].toInt() and 0xFF)
        if (length < 12 || length > 4096) return null
        val body = readFully(input, length) ?: return null
        return header + body
    }

    private fun authenticate(
        input: InputStream,
        output: OutputStream,
        client: Socket,
        deadlineMs: Long,
    ): Boolean {
        val header = readFully(input, 2, client, deadlineMs) ?: return false
        if ((header[0].toInt() and 0xFF) != SocksProtocol.VERSION) return false
        val methodCount = header[1].toInt() and 0xFF
        if (methodCount == 0) return false
        val methods = readFully(input, methodCount, client, deadlineMs) ?: return false
        if (methods.none { (it.toInt() and 0xFF) == METHOD_USERNAME_PASSWORD }) {
            output.write(byteArrayOf(SocksProtocol.VERSION.toByte(), 0xFF.toByte()))
            output.flush()
            return false
        }
        output.write(byteArrayOf(SocksProtocol.VERSION.toByte(), METHOD_USERNAME_PASSWORD.toByte()))
        output.flush()

        // RFC 1929: VER(1) ULEN UNAME PLEN PASSWD
        val authHeader = readFully(input, 2, client, deadlineMs) ?: return false
        if ((authHeader[0].toInt() and 0xFF) != 0x01) return false
        val userLen = authHeader[1].toInt() and 0xFF
        val user = readFully(input, userLen, client, deadlineMs) ?: return false
        val passLenByte = readFully(input, 1, client, deadlineMs) ?: return false
        val pass = readFully(input, passLenByte[0].toInt() and 0xFF, client, deadlineMs) ?: return false
        val ok = String(user, Charsets.US_ASCII) == credentials.username &&
            String(pass, Charsets.US_ASCII) == credentials.password
        output.write(byteArrayOf(0x01, if (ok) 0x00 else 0x01))
        output.flush()
        return ok
    }

    private fun readRequest(
        input: InputStream,
        output: OutputStream,
        client: Socket,
        deadlineMs: Long,
    ): SocksProtocol.Request? {
        // Read byte-at-a-time (header is at most ~262 bytes) so we never
        // consume payload bytes the client pipelined after the header.
        val buffer = ByteArray(MAX_REQUEST_HEADER)
        var length = 0
        while (length < buffer.size) {
            val remaining = deadlineMs - System.currentTimeMillis()
            if (remaining <= 0) return null
            runCatching { client.soTimeout = remaining.toInt().coerceAtLeast(1) }
            val b = input.read()
            if (b < 0) return null
            buffer[length++] = b.toByte()
            when (val result = SocksProtocol.parseRequest(buffer, 0, length)) {
                is SocksProtocol.ParseResult.Ok -> return result.request
                is SocksProtocol.ParseResult.Invalid -> {
                    sendReply(output, result.replyCode, null, 0)
                    return null
                }
                SocksProtocol.ParseResult.NeedMore -> Unit
            }
        }
        sendReply(output, SocksProtocol.REP_GENERAL_FAILURE, null, 0)
        return null
    }

    /** Returns true when handed to SelectorRelay (permit released there). */
    private fun handleConnect(
        clientChannel: SocketChannel,
        input: BufferedInputStream,
        output: OutputStream,
        request: SocksProtocol.Request,
    ): Boolean {
        val client = clientChannel.socket()
        if (request.isDomain && blocklist.isBlocked(request.host)) {
            FilterStats.tcpBlocked(request.host)
            sendReply(output, SocksProtocol.REP_NOT_ALLOWED, null, 0)
            return false
        }

        if (request.port == 53) {
            // DNS-over-TCP is answered here, before any upstream
            // connect: the advertised fake resolver is unroutable, so
            // connecting first (the old path) always failed or hung.
            // Every frame is filtered; none is relayed unchecked.
            sendReply(
                output, SocksProtocol.REP_SUCCESS,
                InetAddress.getByName("127.0.0.1"), 53,
            )
            runCatching { client.soTimeout = HANDSHAKE_TIMEOUT_MS }
            while (true) {
                val frame = readDnsTcpFrame(input) ?: return false
                val payload = frame.copyOfRange(2, frame.size)
                val query = Dns.parseQuery(payload) ?: return false
                val response = when {
                    blocklist.isBlocked(query.qname) -> {
                        FilterStats.dnsBlocked(query.qname)
                        Dns.buildNxDomain(payload)
                    }
                    query.qtype == Dns.QTYPE_AAAA ||
                        query.qtype == Dns.QTYPE_HTTPS ||
                        query.qtype == Dns.QTYPE_SVCB -> {
                        FilterStats.dnsAllowed()
                        Dns.buildNoData(payload)
                    }
                    else -> {
                        FilterStats.dnsAllowed()
                        resolveDns(payload, query)
                    }
                } ?: return false
                output.write(
                    byteArrayOf(
                        (response.size ushr 8).toByte(), response.size.toByte(),
                    ),
                )
                output.write(response)
                output.flush()
            }
        }

        val addresses = try {
            if (request.isDomain) {
                InetAddress.getAllByName(request.host).toList()
            } else {
                listOf(InetAddress.getByName(request.host))
            }
        } catch (e: Exception) {
            sendReply(output, SocksProtocol.REP_HOST_UNREACHABLE, null, 0)
            return false
        }
        // IPv4-only by design (user decision 2026-12-14: IPv6 is
        // non-functional on some carrier networks; the feature was removed
        // entirely). IPv6 destinations fail fast, never attempted.
        val usableAddresses = addresses.filter { it.address.size == 4 }
        if (usableAddresses.isEmpty()) {
            sendReply(output, SocksProtocol.REP_NETWORK_UNREACHABLE, null, 0)
            return false
        }

        val firstConnect = connectUpstream(usableAddresses, request.port)
        val upstreamChannel = firstConnect.channel
        if (upstreamChannel == null) {
            val failures = connectFailureLogs.incrementAndGet()
            if (failures <= 3 || failures % 50 == 0) {
                AppLog.log(
                    "SocksServer",
                    "Connect failed (port ${request.port}): " +
                        "${firstConnect.error?.message} (total failures: $failures)",
                )
            }
            val code = if (firstConnect.error is java.net.ConnectException) {
                SocksProtocol.REP_CONNECTION_REFUSED
            } else {
                SocksProtocol.REP_NETWORK_UNREACHABLE
            }
            sendReply(output, code, null, 0)
            return false
        }
        val upstream = upstreamChannel.socket()
        openSockets += upstream
        var handedOff = false
        try {
            sendReply(output, SocksProtocol.REP_SUCCESS, upstream.localAddress, upstream.localPort)

            if (request.port != 443) {
                FilterStats.tcpAllowed()
                handedOff = relayPlain(clientChannel, input, upstreamChannel, ByteArray(0), request)
                return handedOff
            }

            // Port 443: peek at the client's first flight before relaying a
            // single byte upstream. Needed for IP destinations (the domain
            // is only visible in the TLS SNI) and whenever HTTPS inspection
            // is active (the SNI decides the leaf certificate). A domain
            // destination with inspection off was already checked above and
            // keeps the fast path.
            val inspecting = inspectionActive()
            if (request.isDomain && !inspecting) {
                FilterStats.tcpAllowed()
                handedOff = relayPlain(clientChannel, input, upstreamChannel, ByteArray(0), request)
                return handedOff
            }
            val peek = peekClientHello(client, input)
            val sniHost = peek.sniHost
            val mitmHost = sniHost ?: request.host.takeIf { request.isDomain }
            // ECH extension presence must NOT skip inspection: Chromium
            // (Chromium browsers) GREASEs ECH on every connection, real
            // config or not, so gating on it disabled MITM for all
            // browser traffic (device v0.6.5: injections=0). Real ECH
            // fails the client handshake once, lands in the bypass
            // cache, and retries plain - fail-open.
            if (inspecting && peek.isTls && mitmHost != null &&
                !PushAllowlist.isNeverInspectHost(mitmHost) &&
                mitmEngine.shouldInspect(mitmHost)
            ) {
                if (!mitmPermits.tryAcquire()) {
                    // Inspection pool full: skip inspection and plain-relay
                    // now instead of queueing setup behind long-lived
                    // inspected connections (v0.4.4 slowness). A blocked
                    // SNI is still blocked, never relayed.
                    val skipped = mitmSkipped.incrementAndGet()
                    if (skipped <= 3 || skipped % 50 == 0) {
                        AppLog.log(
                            "SocksServer",
                            "MITM pool full: inspection skipped, plain relay " +
                                "(total skipped: $skipped)",
                        )
                    }
                    if (sniHost != null && blocklist.isBlocked(sniHost)) {
                        FilterStats.tcpBlocked(sniHost)
                        return false
                    }
                    FilterStats.tcpAllowed()
                    handedOff = relayPlain(
                        clientChannel, input, upstreamChannel, peek.prefix, request, sniHost,
                    )
                    return handedOff
                }
                // Hand ownership to the MITM pool: this setup thread is
                // free immediately. The MITM task owns cleanup of the
                // client/upstream sockets and both permits.
                handedOff = true
                try {
                    mitmExecutor.execute {
                        var relayed = false
                        try {
                            val outcome = mitmEngine.handle(
                                client = client,
                                clientInput = input,
                                prefix = peek.prefix,
                                host = mitmHost,
                                upstream = upstream,
                                upstreamPort = request.port,
                                executor = mitmExecutor,
                            )
                            if (outcome == MitmEngine.Outcome.FALLBACK_PLAIN) {
                                // Fail open: inspection could not be set up
                                // before any response. The upstream socket
                                // may carry a failed TLS handshake, so
                                // reconnect plainly and relay the original
                                // ClientHello prefix untouched. A blocked
                                // SNI is never fallen back to plain relay.
                                if (sniHost != null && blocklist.isBlocked(sniHost)) {
                                    FilterStats.tcpBlocked(sniHost)
                                } else {
                                    openSockets -= upstream
                                    runCatching { upstream.close() }
                                    val reconnectChannel =
                                        connectUpstream(usableAddresses, request.port).channel
                                    if (reconnectChannel != null) {
                                        openSockets += reconnectChannel.socket()
                                        FilterStats.tcpAllowed()
                                        relayed = relayPlain(
                                            clientChannel, input, reconnectChannel,
                                            peek.prefix, request, sniHost,
                                        )
                                        if (!relayed) {
                                            openSockets -= reconnectChannel.socket()
                                            runCatching { reconnectChannel.close() }
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {
                            // One bad inspected connection must not kill the pool.
                        } finally {
                            mitmPermits.release()
                            if (!relayed) {
                                openSockets -= client
                                openSockets -= upstream
                                runCatching { client.close() }
                                runCatching { upstream.close() }
                                connectionPermits.release()
                            }
                            // Relayed connections release the connection
                            // permit in SelectorRelay's onClose.
                            publishDiagnostics()
                        }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    // Permit held but no thread (pool shutting down):
                    // drop this connection gracefully, never crash.
                    mitmPermits.release()
                    handedOff = false
                    return false
                }
                return true
            }

            if (sniHost != null && blocklist.isBlocked(sniHost)) {
                FilterStats.tcpBlocked(sniHost)
                return false
            }
            FilterStats.tcpAllowed()
            handedOff = relayPlain(clientChannel, input, upstreamChannel, peek.prefix, request, sniHost)
            return handedOff
        } finally {
            if (!handedOff) {
                openSockets -= upstream
                runCatching { upstream.close() }
            }
        }
    }

    private data class UpstreamConnect(val channel: SocketChannel?, val error: Exception?)

    /** Connects to the first reachable address via a protect()ed socket. */
    private fun connectUpstream(addresses: List<InetAddress>, port: Int): UpstreamConnect {
        var lastError: Exception? = null
        for (address in addresses) {
            val candidateChannel = SocketChannel.open()
            val candidate = candidateChannel.socket()
            try {
                // Bind first: an unbound Socket has no file descriptor yet,
                // and VpnService.protect() refuses it (seen on device:
                // every TCP connect failed, DNS/UDP worked because
                // DatagramSocket binds in its constructor).
                candidate.bind(null)
                if (!protectSocket(candidate)) throw IOException("protect() refused socket")
                // Route via the underlying network explicitly: protect()
                // alone left IPv6 sockets unroutable on mobile data
                // (ENETUNREACH, source /::) in v0.2.4 device logs.
                try {
                    bindSocketToNetwork(candidate)
                } catch (e: Exception) {
                    // A failed network bind leaves the socket unroutable
                    // (ENETUNREACH from /:: in v0.4.3 logs after network
                    // switches); count it instead of swallowing silently.
                    val failures = bindFailureLogs.incrementAndGet()
                    if (failures <= 3 || failures % 50 == 0) {
                        AppLog.log(
                            "SocksServer",
                            "bindSocketToNetwork failed: ${e.message} (total: $failures)",
                        )
                    }
                }
                candidate.tcpNoDelay = true
                // Long-lived push/MTProto connections must survive idle
                // periods; keepalive + long hev timeouts (see service).
                runCatching { candidate.keepAlive = true }
                val timeout = CONNECT_TIMEOUT_MS
                candidate.connect(InetSocketAddress(address, port), timeout)
                return UpstreamConnect(candidateChannel, null)
            } catch (e: Exception) {
                lastError = e
                runCatching { candidate.close() }
            }
        }
        return UpstreamConnect(null, lastError)
    }

    private data class PeekResult(
        val prefix: ByteArray,
        val sniHost: String?,
        /** True when a complete TLS ClientHello was parsed. */
        val isTls: Boolean,
        /** Encrypted Client Hello present: real SNI hidden, never MITM. */
        val hasEch: Boolean,
    )

    /**
     * Reads the client's first flight (bounded size and time) and extracts
     * the SNI. Whatever was read is returned as [PeekResult.prefix] so it
     * can be forwarded verbatim (plain relay) or replayed into the MITM
     * SSLEngine. A client that sends nothing within the timeout, or sends
     * non-TLS bytes, is allowed through with its prefix.
     */
    private fun peekClientHello(client: Socket, input: InputStream): PeekResult {
        val buffer = ByteArray(MAX_CLIENT_HELLO_PEEK)
        var length = 0
        val previousTimeout = client.soTimeout
        val deadline = System.nanoTime() + SNI_TOTAL_TIMEOUT_MS * 1_000_000L
        try {
            while (length < buffer.size) {
                val remainingMs = (deadline - System.nanoTime()) / 1_000_000L
                if (remainingMs <= 0) break
                client.soTimeout = minOf(SNI_PEEK_TIMEOUT_MS.toLong(), remainingMs)
                    .toInt().coerceAtLeast(1)
                val read = try {
                    input.read(buffer, length, buffer.size - length)
                } catch (_: SocketTimeoutException) {
                    break
                }
                if (read < 0) break
                length += read
                when (val result = TlsSni.parse(buffer, length)) {
                    is TlsSni.Result.Sni ->
                        return PeekResult(buffer.copyOf(length), result.host, true, result.hasEch)
                    is TlsSni.Result.NoSni ->
                        return PeekResult(buffer.copyOf(length), null, true, result.hasEch)
                    TlsSni.Result.NotTls ->
                        return PeekResult(buffer.copyOf(length), null, false, false)
                    TlsSni.Result.NeedMore -> Unit
                }
            }
        } catch (_: IOException) {
            // Fall through with whatever prefix we have; relay will surface errors.
        } finally {
            runCatching { client.soTimeout = previousTimeout }
        }
        return PeekResult(buffer.copyOf(length), null, false, false)
    }

    /**
     * Hands a plain connection to SelectorRelay and returns true. The
     * connection permit and open-socket entries are released in onClose,
     * so the setup thread is free immediately.
     */
    private fun relayPlain(
        clientChannel: SocketChannel,
        clientInput: BufferedInputStream,
        upstreamChannel: SocketChannel,
        prefix: ByteArray,
        request: SocksProtocol.Request,
        sniHost: String? = null,
    ): Boolean {
        val startedMs = System.currentTimeMillis()
        val host = sniHost ?: request.host
        // Push hosts and the FCM port keep a 1h idle limit so
        // notifications never break; ordinary idle connections are
        // reaped after 5 min (apps reconnect transparently).
        val idleTimeoutMs = if (PushAllowlist.isNeverInspectHost(host) || request.port == FCM_PORT) {
            StreamRelay.PUSH_IDLE_TIMEOUT_MS
        } else {
            StreamRelay.IDLE_TIMEOUT_MS
        }
        // Bytes the client pipelined past the SOCKS header / peek may sit
        // in the buffered stream; they belong ahead of anything the
        // selector reads from the channel.
        val buffered = drainBuffered(clientInput)
        val fullPrefix = if (buffered.isEmpty()) prefix else prefix + buffered
        val client = clientChannel.socket()
        val upstream = upstreamChannel.socket()
        selectorRelay.register(
            client = clientChannel,
            upstream = upstreamChannel,
            prefixToUpstream = fullPrefix,
            idleTimeoutMs = idleTimeoutMs,
        ) {
            openSockets -= client
            openSockets -= upstream
            connectionPermits.release()
            publishDiagnostics()
            val durationMs = System.currentTimeMillis() - startedMs
            if (durationMs >= LONG_CONNECTION_MS) {
                val drops = longConnectionDrops.incrementAndGet()
                if (drops <= 3 || drops % 50 == 0) {
                    AppLog.log(
                        "SocksServer",
                        "Long connection ended after ${durationMs / 1000}s " +
                            "(total long connections: $drops)",
                    )
                }
            }
        }
        return true
    }

    private fun drainBuffered(input: BufferedInputStream): ByteArray {
        val available = try {
            input.available()
        } catch (_: IOException) {
            0
        }
        if (available <= 0) return ByteArray(0)
        val buffer = ByteArray(available)
        var read = 0
        while (read < available) {
            val n = try {
                input.read(buffer, read, available - read)
            } catch (_: IOException) {
                break
            }
            if (n < 0) break
            read += n
        }
        return if (read == available) buffer else buffer.copyOf(read)
    }

    // ------------------------------------------------------------------ UDP

    private class UdpSession(
        val upstream: DatagramSocket,
        /** Address reported back to the client as the datagram source. */
        val replySource: InetAddress,
        val replySourcePort: Int,
        @Volatile var lastUsedMs: Long,
        val owner: ConcurrentHashMap<String, UdpSession>,
        val key: String,
        val createdMs: Long,
    ) {
        @Volatile var hasReplied = false
        val closed = AtomicBoolean(false)
    }

    private val udpSessions = ConcurrentHashMap.newKeySet<UdpSession>()

    /** Idempotent: only the CAS winner releases the session permit. */
    private fun closeSession(session: UdpSession): Boolean {
        if (!session.closed.compareAndSet(false, true)) return false
        session.owner.remove(session.key, session)
        udpSessions -= session
        openDatagrams -= session.upstream
        runCatching { session.upstream.close() }
        udpSessionPermits.release()
        publishDiagnostics()
        return true
    }

    /**
     * Underlying network changed: connected upstream sockets bound to
     * the old network cannot migrate and would blackhole while holding
     * session permits (2026-12-21 saturation burst). Close sessions
     * only; associations survive and the next datagram recreates a
     * session bound to the new network.
     */
    fun closeStaleUdpSessions() {
        udpGeneration++
        var closed = 0
        udpSessions.toList().forEach { if (closeSession(it)) closed++ }
        if (closed > 0) {
            udpNetworkClosed.addAndGet(closed)
            publishDiagnostics()
        }
    }

    private val udpAssociatePermits = Semaphore(limits.maxUdpAssociations)

    /** Returns true when handed off (permits released by relay thread). */
    private fun handleUdpAssociate(client: Socket, input: InputStream, output: OutputStream): Boolean {
        if (!udpAssociatePermits.tryAcquire()) {
            noteRejected("udp association (limit reached)")
            sendReply(output, SocksProtocol.REP_GENERAL_FAILURE, null, 0)
            return false
        }
        // The control connection is expected to stay silent; the
        // handshake timeout must not kill the association.
        runCatching { client.soTimeout = 0 }
        val relaySocket = DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        if (!protectDatagram(relaySocket)) {
            relaySocket.close()
            udpAssociatePermits.release()
            sendReply(output, SocksProtocol.REP_GENERAL_FAILURE, null, 0)
            return false
        }
        openDatagrams += relaySocket
        val sessions = ConcurrentHashMap<String, UdpSession>()
        try {
            sendReply(
                output,
                SocksProtocol.REP_SUCCESS,
                InetAddress.getByName("127.0.0.1"),
                relaySocket.localPort,
            )
        } catch (e: IOException) {
            openDatagrams -= relaySocket
            runCatching { relaySocket.close() }
            udpAssociatePermits.release()
            return false
        }
        // The association lives as long as the TCP control connection.
        // Relay + control run on dedicated daemon threads, never the
        // setup pool: v0.6.3 held a setup thread per association and
        // capped associations at 8, so hev's many UDP associations
        // (one per flow) saturated instantly, DNS-over-UDP died and
        // the internet looked fully blocked (343 dropped in ~2 min).
        Thread({
            try {
                val buf = ByteArray(64)
                while (input.read(buf) >= 0) {
                    // No further data is expected; discard.
                }
            } catch (_: IOException) {
            } finally {
                runCatching { relaySocket.close() }
            }
        }, "socks-udp-control").apply { isDaemon = true }.start()
        Thread({
            try {
                udpRelayLoop(relaySocket, sessions)
            } finally {
                sessions.values.toList().forEach { closeSession(it) }
                openDatagrams -= relaySocket
                runCatching { relaySocket.close() }
                openSockets -= client
                runCatching { client.close() }
                udpAssociatePermits.release()
                connectionPermits.release()
                publishDiagnostics()
            }
        }, "socks-udp-relay").apply { isDaemon = true }.start()
        publishDiagnostics()
        return true
    }

    private fun udpRelayLoop(relaySocket: DatagramSocket, sessions: ConcurrentHashMap<String, UdpSession>) {
        val buffer = ByteArray(MAX_UDP_DATAGRAM)
        var lockedSender: Pair<InetAddress, Int>? = null
        var lastActivityMs = System.currentTimeMillis()
        var lastSweepMs = lastActivityMs
        var appliedTimeoutMs = -1
        while (running.get() && !relaySocket.isClosed) {
            // Dynamic timeout: wake at the association idle deadline
            // instead of every sweep tick. Remaining time quantized
            // to whole seconds (min 1s, max the 30s idle limit) so
            // the socket option is not rewritten per datagram.
            val remainingMs = UDP_ASSOCIATION_IDLE_MS -
                (System.currentTimeMillis() - lastActivityMs)
            if (remainingMs <= 0) break
            val timeoutMs = (((remainingMs + 999) / 1000) * 1000)
                .coerceIn(1_000L, UDP_ASSOCIATION_IDLE_MS).toInt()
            if (timeoutMs != appliedTimeoutMs) {
                appliedTimeoutMs = timeoutMs
                runCatching { relaySocket.soTimeout = timeoutMs }
            }
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                relaySocket.receive(packet)
            } catch (_: SocketTimeoutException) {
                lastSweepMs = System.currentTimeMillis()
                sweepSessions(sessions)
                // Reap idle associations so leaked control connections
                // can never hold permits forever.
                if (System.currentTimeMillis() - lastActivityMs > UDP_ASSOCIATION_IDLE_MS) break
                continue
            } catch (_: IOException) {
                break
            }
            val clientAddress = packet.address
            val clientPort = packet.port
            // QC: relay socket is unauthenticated; lock to first sender.
            // Only the locked sender refreshes the idle timer, so a
            // stray local sender cannot keep the association alive.
            val sender = clientAddress to clientPort
            if (lockedSender == null) {
                // Only a well-formed SOCKS UDP datagram may claim the
                // association; stray local junk cannot lock it first.
                val probe = packet.data.copyOf(packet.length)
                if (SocksProtocol.parseUdpHeader(probe, probe.size)
                    !is SocksProtocol.ParseResult.Ok
                ) continue
                lockedSender = sender
            } else if (lockedSender != sender) continue
            lastActivityMs = System.currentTimeMillis()
            // Opportunistic sweep, throttled: under continuous
            // traffic receive() never times out, so the timeout
            // sweep alone would let idle sessions hold their
            // permits indefinitely while other flows stay busy.
            if (shouldSweepUdpSessions(
                    lastSweepMs, lastActivityMs, sessions.size,
                )
            ) {
                lastSweepMs = lastActivityMs
                sweepSessions(sessions)
            }
            val data = packet.data.copyOf(packet.length)
            try {
                udpExecutor.execute {
                    try {
                        handleUdpDatagram(relaySocket, sessions, clientAddress, clientPort, data)
                    } catch (_: Exception) {
                        // Drop the datagram; UDP has no error channel back.
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                noteRejected("udp datagram")
            }
        }
    }

    private fun handleUdpDatagram(
        relaySocket: DatagramSocket,
        sessions: ConcurrentHashMap<String, UdpSession>,
        clientAddress: InetAddress,
        clientPort: Int,
        data: ByteArray,
    ) {
        val parsed = SocksProtocol.parseUdpHeader(data, data.size)
        if (parsed !is SocksProtocol.ParseResult.Ok) return
        val request = parsed.request
        val payload = data.copyOfRange(request.headerLength, data.size)
        if (payload.isEmpty()) return

        // DNS interception: queries arrive addressed to the fake DNS server
        // we advertised via VpnService.Builder.addDnsServer (or to whatever
        // resolver an app hard-coded). Port 53 is the tell either way.
        if (request.port == 53) {
            // Unparseable port-53 payload is dropped, never forwarded
            // unchecked (v0.9.0).
            val query = Dns.parseQuery(payload) ?: return
            if (blocklist.isBlocked(query.qname)) {
                FilterStats.dnsBlocked(query.qname)
                val nxdomain = Dns.buildNxDomain(payload) ?: return
                sendUdpReply(relaySocket, clientAddress, clientPort, request, nxdomain)
                return
            }
            if (query.qtype == Dns.QTYPE_AAAA ||
                query.qtype == Dns.QTYPE_HTTPS || query.qtype == Dns.QTYPE_SVCB
            ) {
                // IPv4-only: AAAA suppressed, and HTTPS/SVCB too because
                // their ipv6hint would hand apps an IPv6 address anyway
                // (Chromium browsers use it and stall on broken IPv6).
                FilterStats.dnsAllowed()
                val nodata = Dns.buildNoData(payload) ?: return
                sendUdpReply(relaySocket, clientAddress, clientPort, request, nodata)
                return
            }
            FilterStats.dnsAllowed()
            val response = resolveDns(payload, query)
            if (response != null) {
                sendUdpReply(relaySocket, clientAddress, clientPort, request, response)
            }
            return
        }

        if (request.port == 443 && blockQuic() && !isNeverInspectQuic(request)) {
            FilterStats.quicBlocked()
            return
        }
        if (request.isDomain && blocklist.isBlocked(request.host)) {
            FilterStats.tcpBlocked(request.host)
            return
        }
        val destAddress = resolveIpv4(request.host) ?: return // IPv6: fail fast (drop)
        val session = sessionFor(
            sessions, relaySocket, clientAddress, clientPort,
            destAddress = destAddress, destPort = request.port,
            replySource = destAddress, replySourcePort = request.port,
        ) ?: return
        session.upstream.send(DatagramPacket(payload, payload.size, destAddress, request.port))
    }

    private fun sessionFor(
        sessions: ConcurrentHashMap<String, UdpSession>,
        relaySocket: DatagramSocket,
        clientAddress: InetAddress,
        clientPort: Int,
        destAddress: InetAddress,
        destPort: Int,
        replySource: InetAddress,
        replySourcePort: Int,
    ): UdpSession? {
        val key = "${clientAddress.hostAddress}:$clientPort->${destAddress.hostAddress}:$destPort"
        sessions[key]?.let {
            it.lastUsedMs = System.currentTimeMillis()
            return it
        }
        if (!udpSessionPermits.tryAcquire()) {
            // Pressure: evict the oldest never-replied session instead
            // of rejecting a live flow (call/game starting as the
            // network returns). Age since creation, not idle: sends to
            // a dead destination keep refreshing lastUsedMs.
            var acquired = false
            repeat(4) {
                if (acquired) return@repeat
                val now = System.currentTimeMillis()
                val victim = udpSessions
                    .filter { !it.hasReplied && now - it.createdMs >= udpNeverRepliedEvictMs }
                    .minByOrNull { it.createdMs } ?: return@repeat
                if (closeSession(victim)) {
                    udpEvicted.incrementAndGet()
                    acquired = udpSessionPermits.tryAcquire()
                }
            }
            if (!acquired) {
                noteRejected("udp session (limit reached)")
                return null
            }
        }
        val generation = udpGeneration
        val upstream = DatagramSocket()
        runCatching { upstream.connect(destAddress, destPort) }
        if (!protectDatagram(upstream)) {
            upstream.close()
            udpSessionPermits.release()
            return null
        }
        runCatching { bindDatagramToNetwork(upstream) }
        val nowMs = System.currentTimeMillis()
        val session = UdpSession(upstream, replySource, replySourcePort, nowMs, sessions, key, nowMs)
        val existing = sessions.putIfAbsent(key, session)
        if (existing != null) {
            upstream.close()
            udpSessionPermits.release()
            existing.lastUsedMs = System.currentTimeMillis()
            return existing
        }
        openDatagrams += upstream
        udpSessions += session
        if (generation != udpGeneration) {
            // Network switched while binding: this socket is bound to
            // the old network. Drop; the client retransmits.
            closeSession(session)
            return null
        }
        try {
            udpSessionExecutor.execute {
            val buffer = ByteArray(MAX_UDP_DATAGRAM)
            try {
                while (running.get() && !upstream.isClosed) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    upstream.receive(packet)
                    session.hasReplied = true
                    session.lastUsedMs = System.currentTimeMillis()
                    val header = SocksProtocol.buildUdpHeader(session.replySource, session.replySourcePort)
                    val out = ByteArray(header.size + packet.length)
                    System.arraycopy(header, 0, out, 0, header.size)
                    System.arraycopy(packet.data, 0, out, header.size, packet.length)
                    relaySocket.send(DatagramPacket(out, out.size, clientAddress, clientPort))
                }
            } catch (_: IOException) {
                // Session closed or relay gone.
            } finally {
                closeSession(session)
            }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            noteRejected("udp session (pool saturated)")
            closeSession(session)
            return null
        }
        publishDiagnostics()
        return session
    }

    private fun sweepSessions(sessions: ConcurrentHashMap<String, UdpSession>) {
        val cutoff = System.currentTimeMillis() - UDP_SESSION_IDLE_MS
        sessions.values.toList().forEach { session ->
            if (session.lastUsedMs < cutoff) closeSession(session)
        }
    }


    /**
     * Resolves one allowed DNS query. Policy: the network's own
     * resolvers first (raced, RCODE/TC-aware); public fallbacks are
     * contacted only when the network provides none or all of them
     * fail — never in parallel with every query, and never for a
     * local/private name (single label, .local/.lan/.home.arpa/...,
     * private reverse lookup): those stay with the network resolver
     * and fail honestly instead of leaking to a public resolver.
     * Answers are cached briefly (bounded, in-memory) and A records
     * feed the QUIC never-inspect map. Repeated failure invalidates
     * the owner's resolver cache so a stale network self-heals.
     *
     * A lookup captures the DNS network generation at start. If the
     * network switches mid-lookup, its answer is still returned to
     * the waiting app but never cached, and its side effects
     * (last-good resolver, failure streak) are dropped; a failed
     * lookup retries exactly once with the new network's resolvers
     * before any public fallback, so leaving Wi-Fi range does not
     * strand lookups on the old network's dead resolvers.
     */
    private fun resolveDns(payload: ByteArray, query: Dns.Query): ByteArray? {
        val cacheKey = "${query.qname}/${query.qtype}/${query.qclass}"
        val now = System.currentTimeMillis()
        var generation = dnsGeneration.get()
        dnsCache[cacheKey]?.let { entry ->
            if (entry.expiryMs > now && generation == dnsGeneration.get()) {
                val copy = entry.response.copyOf()
                copy[0] = payload[0]; copy[1] = payload[1]
                return copy
            }
            dnsCache.remove(cacheKey, entry)
        }
        val startedMs = now
        fun networkServers(): List<InetAddress> =
            runCatching { upstreamDnsServers() }
                .getOrDefault(emptyList())
                .filter { it.address.size == 4 }
                .distinctBy { it.hostAddress }
                .sortedByDescending { it.hostAddress == lastGoodDnsServer }
        // A fast SERVFAIL/REFUSED/truncated answer from the network
        // resolver is a failure, not an answer: try the public
        // fallback instead of returning the error (and raceDns
        // returns as soon as every resolver has answered, so this
        // never waits out the full timeout for nothing). The error
        // is returned honestly only when no fallback does better —
        // and for local names there is no fallback at all.
        var servers = networkServers()
        var networkRace = raceDns(payload, servers, generation)
        var response = networkRace.good
        if (response == null && generation != dnsGeneration.get()) {
            // Switched mid-lookup: one retry on the new network's
            // resolvers, never a loop.
            generation = dnsGeneration.get()
            servers = networkServers()
            networkRace = raceDns(payload, servers, generation)
            response = networkRace.good
        }
        if (response == null) {
            response = if (Dns.isLocalOrPrivateName(query.qname)) {
                networkRace.error
            } else {
                val fallbacks = runCatching { publicDnsServers() }
                    .getOrDefault(emptyList())
                    .filter { it.address.size == 4 }
                    .distinctBy { it.hostAddress }
                    .filter { server ->
                        servers.none { it.hostAddress == server.hostAddress }
                    }
                val fallbackRace = raceDns(payload, fallbacks, generation)
                fallbackRace.good ?: fallbackRace.error ?: networkRace.error
            }
        }
        val current = generation == dnsGeneration.get()
        if (response == null) {
            if (current) {
                if (dnsFailureStreak.incrementAndGet() >= 3) {
                    dnsFailureStreak.set(0)
                    synchronized(dnsCacheLock) {
                        if (generation == dnsGeneration.get()) {
                            lastGoodDnsServer = null
                        }
                    }
                    runCatching { onDnsResolversStale() }
                }
                val failures = dnsFailureLogs.incrementAndGet()
                if (failures <= 3 || failures % 50 == 0) {
                    AppLog.log(
                        "SocksServer",
                        "DNS forward failed via ${servers.size} network " +
                            "resolver(s) (total failures: $failures)",
                    )
                }
            }
            return null
        }
        if (current) {
            dnsFailureStreak.set(0)
            FilterStats.dnsLatency(System.currentTimeMillis() - startedMs)
        }
        val info = Dns.responseInfo(response)
        if (info != null && info.rcode == 0 && !info.truncated) {
            val ttlMs = ((info.minTtlSeconds ?: 60)
                .coerceIn(10, 300)) * 1000
            // Check-and-write under the same lock invalidate takes:
            // a pre-switch answer can never land in the cleared cache.
            synchronized(dnsCacheLock) {
                if (generation == dnsGeneration.get()) {
                    if (dnsCache.size >= MAX_DNS_CACHE) {
                        dnsCache.keys.take(MAX_DNS_CACHE / 4)
                            .forEach { dnsCache.remove(it) }
                    }
                    dnsCache[cacheKey] =
                        DnsCacheEntry(response, now + ttlMs)
                    if (ipHostCache.size >= MAX_DNS_CACHE) {
                        ipHostCache.keys.take(MAX_DNS_CACHE / 4)
                            .forEach { ipHostCache.remove(it) }
                    }
                    for (ip in info.aRecords) {
                        ipHostCache[ip] = query.qname to (now + ttlMs)
                    }
                }
            }
        }
        return response
    }

    /** Outcome of one resolver race: a good answer, or the best error. */
    private data class DnsRace(val good: ByteArray?, val error: ByteArray?)

    /**
     * Races [servers]; a SERVFAIL/REFUSED/truncated answer does not
     * beat a slower good one — it is kept only as last resort. The
     * race ends as soon as every resolver has answered, so a fast
     * error from the only resolver returns immediately instead of
     * waiting out the full timeout before the caller can fall back.
     */
    private fun raceDns(
        payload: ByteArray,
        servers: List<InetAddress>,
        generation: Int,
    ): DnsRace {
        if (servers.isEmpty()) return DnsRace(null, null)
        val selector = java.nio.channels.Selector.open()
        val channels = ArrayList<java.nio.channels.DatagramChannel>()
        var error: ByteArray? = null
        try {
            for (server in servers) {
                val channel = java.nio.channels.DatagramChannel.open()
                val socket = channel.socket()
                if (!protectDatagram(socket)) { channel.close(); continue }
                runCatching { bindDatagramToNetwork(socket) }
                runCatching {
                    channel.configureBlocking(false)
                    channel.connect(InetSocketAddress(server, upstreamDnsPort))
                    channel.write(java.nio.ByteBuffer.wrap(payload))
                    channel.register(selector, java.nio.channels.SelectionKey.OP_READ, server)
                    channels += channel
                }.onFailure { channel.close() }
            }
            var pending = channels.size
            val deadline = System.currentTimeMillis() + DNS_TIMEOUT_MS
            while (pending > 0) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0 || selector.select(remaining) == 0) break
                val iterator = selector.selectedKeys().iterator()
                while (iterator.hasNext()) {
                    val key = iterator.next()
                    iterator.remove()
                    val channel = key.channel() as java.nio.channels.DatagramChannel
                    val buffer = java.nio.ByteBuffer.allocate(4096)
                    val read = runCatching { channel.read(buffer) }.getOrDefault(-1)
                    if (read < 12) continue
                    val data = buffer.array().copyOf(read)
                    if (!Dns.isValidResponse(payload, data)) continue
                    val info = Dns.responseInfo(data)
                    val good = info != null && !info.truncated &&
                        (info.rcode == 0 || info.rcode == 3)
                    if (!good) {
                        if (error == null) error = data
                        // This resolver has answered; once all have,
                        // no good answer can still arrive.
                        runCatching { key.cancel() }
                        pending--
                        continue
                    }
                    // Only a current-generation win may name the
                    // last-good resolver; a pre-switch answer must
                    // not resurrect the old network's resolver.
                    synchronized(dnsCacheLock) {
                        if (generation == dnsGeneration.get()) {
                            lastGoodDnsServer =
                                (key.attachment() as InetAddress).hostAddress
                        }
                    }
                    return DnsRace(data, error)
                }
            }
        } finally {
            channels.forEach { runCatching { it.close() } }
            runCatching { selector.close() }
        }
        return DnsRace(null, error)
    }

    /**
     * Drops cached DNS answers, the IP->host map and the last-good
     * resolver. The owner calls this on every underlying-network
     * switch (Wi-Fi <-> mobile data) and link-properties change:
     * answers and resolver choice from the old network must not
     * slow or cut lookups on the new one.
     */
    fun invalidateDnsCache() {
        synchronized(dnsCacheLock) {
            // Generation first: lookups already in flight on the old
            // network see the change before the maps empty, so none
            // of them can write back into the cleared cache.
            dnsGeneration.incrementAndGet()
            dnsCache.clear()
            ipHostCache.clear()
            lastGoodDnsServer = null
        }
    }

    /**
     * QUIC stays blocked except to never-inspect service hosts — and
     * list blocking still wins: a never-inspect host a filter list
     * blocks (e.g. a GitHub download host) must not slip through on
     * QUIC, including the IP-addressed path where the host is known
     * only from the DNS IP->host map (resolved before a list update
     * blocked it).
     */
    private fun isNeverInspectQuic(request: SocksProtocol.Request): Boolean {
        if (request.isDomain) {
            return PushAllowlist.isNeverInspectHost(request.host) &&
                !blocklist.isBlocked(request.host)
        }
        val mapped = ipHostCache[request.host] ?: return false
        if (mapped.second <= System.currentTimeMillis()) {
            ipHostCache.remove(request.host, mapped)
            return false
        }
        return PushAllowlist.isNeverInspectHost(mapped.first) &&
            !blocklist.isBlocked(mapped.first)
    }

    /** First IPv4 address for [host], or null (IPv6-only / unresolvable). */
    private fun resolveIpv4(host: String): InetAddress? =
        try {
            InetAddress.getAllByName(host).firstOrNull { it.address.size == 4 }
        } catch (_: Exception) {
            null
        }

    private fun sendUdpReply(
        relaySocket: DatagramSocket,
        clientAddress: InetAddress,
        clientPort: Int,
        request: SocksProtocol.Request,
        payload: ByteArray,
    ) {
        val source = resolveIpv4(request.host) ?: InetAddress.getByName("198.18.0.2")
        val header = SocksProtocol.buildUdpHeader(source, request.port)
        val out = ByteArray(header.size + payload.size)
        System.arraycopy(header, 0, out, 0, header.size)
        System.arraycopy(payload, 0, out, header.size, payload.size)
        relaySocket.send(DatagramPacket(out, out.size, clientAddress, clientPort))
    }

    // -------------------------------------------------------------- helpers

    private fun sendReply(output: OutputStream, code: Int, bound: InetAddress?, boundPort: Int) {
        output.write(SocksProtocol.buildReply(code, bound, boundPort))
        output.flush()
    }

    private fun readFully(
        input: InputStream,
        count: Int,
        client: Socket? = null,
        deadlineMs: Long = 0,
    ): ByteArray? {
        if (count == 0) return ByteArray(0)
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            if (deadlineMs > 0) {
                val remaining = deadlineMs - System.currentTimeMillis()
                if (remaining <= 0) return null
                if (client != null) {
                    runCatching {
                        client.soTimeout = remaining.toInt().coerceAtLeast(1)
                    }
                }
            }
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) return null
            offset += read
        }
        return buffer
    }

    private fun resolveQuietly(host: String): InetAddress? =
        try {
            InetAddress.getByName(host)
        } catch (_: Exception) {
            null
        }

    private fun daemonThreads(prefix: String): ThreadFactory {
        var counter = 0
        return ThreadFactory { runnable ->
            Thread(runnable, "$prefix-${counter++}").apply { isDaemon = true }
        }
    }

    companion object {
        private const val METHOD_USERNAME_PASSWORD = 0x02
        // Pool caps live in DeviceLimits: STRONG keeps the historical
        // 1024 concurrent TCP connections. Plain relays run on one
        // selector thread (SelectorRelay), so an idle connection costs
        // a socket and small buffers, not two threads: v0.4.3 saturated
        // a 192 cap under genuine keep-alive load (2877 dropped
        // attempts in ~9h, 139 active at snapshot) and two earlier cap
        // raises (128, 192) only moved the wall. 1024 is ~5x the
        // observed peak; excess is still refused gracefully.
        // Setup threads and their queue (see executor comment). The
        // queue is bounded so excess setup fails fast and the app
        // retries, instead of waiting past hev's handshake timeout.
        // Concurrent inspected connections (2 threads each on the MITM
        // pool). Beyond this, inspection is skipped fail-open.
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
        private const val PRE_AUTH_TIMEOUT_MS = 3_000
        private const val FCM_PORT = 5228
        // hev opens an association per UDP flow; 8 saturated instantly on
        // device and killed DNS. 128 idle associations cost sockets +
        // blocked daemon threads, no setup-pool threads.
        private const val UDP_ASSOCIATION_IDLE_MS = 30_000L

        @Volatile
        private var activeInstance: SocksServer? = null

        /**
         * Memory trim: drop rebuildable caches (DNS answers,
         * IP->host map) of the running server. Blocking snapshots
         * are never touched — filtering must not weaken under
         * memory pressure.
         */
        fun trimActiveCaches() {
            activeInstance?.invalidateDnsCache()
        }

        /** Latest pool/connection snapshot for the diagnostics report. */
        @Volatile
        var lastDiagnostics: String = "not started"
            private set
        private const val MAX_REQUEST_HEADER = 600
        private const val MAX_CLIENT_HELLO_PEEK = 64 * 1024
        private const val MAX_UDP_DATAGRAM = 65535
        private const val BUFFER_SIZE = 16 * 1024
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val SNI_PEEK_TIMEOUT_MS = 1_000
        private const val SNI_TOTAL_TIMEOUT_MS = 3_000L
        private const val DNS_TIMEOUT_MS = 2_000
        private const val MAX_DNS_CACHE = 1024
        private const val LONG_CONNECTION_MS = 120_000L
        private const val UDP_SESSION_IDLE_MS = 600_000L
        private const val UDP_NEVER_REPLIED_EVICT_MS = 10_000L
        private const val UDP_SESSION_SWEEP_INTERVAL_MS = 60_000L

        /**
         * Throttle for the opportunistic idle-session sweep in the
         * receive path: at most once a minute, only while sessions
         * exist. A clock step backwards never triggers it early.
         */
        internal fun shouldSweepUdpSessions(
            lastSweepMs: Long,
            nowMs: Long,
            sessionCount: Int,
        ): Boolean = sessionCount > 0 &&
            nowMs - lastSweepMs >= UDP_SESSION_SWEEP_INTERVAL_MS
    }
}
