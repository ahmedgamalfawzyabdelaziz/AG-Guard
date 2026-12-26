package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.DataSaved

import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CertificateAuthority
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.Scriptlet
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.CosmeticSet
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.AdultPageGuard
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.PopupGuard
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.ScriptletSet
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.UrlRequest
import io.github.ahmedgamalfawzyabdelaziz.agguard.socks.StreamRelay
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManager
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/**
 * HTTPS MITM inspection for one SOCKS TCP connection to port 443.
 *
 * Flow (all on the caller's connection thread, plus one relay thread from
 * the SOCKS executor):
 *  1. Issue/reuse a leaf certificate for the SNI host, signed by the local CA.
 *  2. Unless the host is already blocklisted, open TLS to the real upstream
 *     over the already-connected (protect()ed) socket, with SNI, ALPN
 *     http/1.1, and full platform certificate + hostname verification.
 *  3. Terminate the client's TLS with the leaf (SSLEngine over the client
 *     streams, replaying the peeked ClientHello prefix).
 *  4. Read the first HTTP/1.1 request head and apply the block decision
 *     (SNI host or Host header against the existing domain rules).
 *  5. Blocked: answer 403 and close. Allowed: relay bidirectionally.
 *
 * Fail-open contract: any failure before a response is sent to the client
 * returns [Outcome.FALLBACK_PLAIN] whenever that is still possible, and the
 * caller reconnects upstream and relays the original ClientHello prefix
 * untouched — inspection must never blackhole traffic. Two cases cannot
 * fall back on the same connection and are handled explicitly:
 *  - The client rejects our leaf (certificate pinning, or an app that does
 *    not trust user CAs): that connection is already dead, but the host is
 *    remembered in a bounded session bypass set so the app's retry goes
 *    through uninspected instead of failing forever.
 *  - A blocklisted host is never fallen back to plain relay (that would
 *    silently allow blocked traffic); the connection is closed and counted.
 *
 * Upstream-first ordering (step 2 before 3) is deliberate: if the real
 * server's certificate does not verify (self-signed, expired, client-cert
 * required), we fall back to plain relay and the client sees the genuine
 * certificate and its own warning flow, exactly as without inspection.
 *
 * Every HTTP/1.1 request on the connection is inspected (v0.5.0):
 * domain rules plus AdGuard Base URL rules ($popup, $third-party,
 * $domain=, paths) with Referer/Sec-Fetch-Dest context. Bodies are
 * forwarded by their framing (Content-Length/chunked); a blocked
 * request gets 403 + close. Non-HTTP TLS payloads still relay raw.
 * ALPN is pinned to http/1.1 on both sides so the inspected
 * stream is HTTP/1.1; HTTP/2-only and QUIC traffic is not inspected (QUIC
 * is UDP and never reaches this TCP path).
 *
 * Logging is minimal and rate-limited, and never includes hosts, URLs, or
 * paths — only the failure stage and exception type.
 */
class MitmEngine(
    private val certificateAuthorityProvider: () -> CertificateAuthority?,
    private val isBlocked: (String) -> Boolean,
    private val isAdultBlocked: (String) -> Boolean = { false },
    private val adultBlockingActive: (String) -> Boolean = { false },
    /** User-reported adult page pattern (host, path), v0.8.4. */
    private val isAdultReportedPage: (String, String) -> Boolean = { _, _ -> false },
    private val onAdultReport: (String, String) -> Unit = { _, _ -> },
    /** AdGuard Base URL rules, applied to every inspected request. */
    private val isUrlBlocked: (UrlRequest) -> Boolean = { false },
    /** Scriptlets for a document host, injected into HTML (v0.5.1). */
    private val scriptletsFor: (String) -> List<Scriptlet> = { emptyList() },
    /**
     * Cosmetic selectors for a document host (v0.6.0); the Boolean
     * is includeGeneric — generic ## rules go into top-level
     * documents only (v0.9.1), domain rules into frames too.
     */
    private val cosmeticFor: (String, Boolean) -> List<String> =
        { _, _ -> emptyList() },
    /** Generic popup guard for this document host (v0.6.8). */
    private val popupGuardFor: (String) -> Boolean = { false },
    private val onInjectSkipped: (String) -> Unit = {},
    private val onInjected: (scriptlet: Boolean, cosmetic: Boolean, guard: Boolean) -> Unit =
        { _, _, _ -> },
    private val onDocumentSeen: (isFrame: Boolean) -> Unit = {},
    private val onAdultGuardInjected: () -> Unit = {},
    private val onPopupBlocked: (mechanism: String, host: String?) -> Unit = { _, _ -> },
    private val onBlocked: (String, DataSaved.Category) -> Unit =
        { _, _ -> },
    /** Allowed response size by request category (estimate calibration). */
    private val onAllowedResponse: (DataSaved.Category, Long) -> Unit =
        { _, _ -> },
    private val onAllowed: (inspected: Boolean) -> Unit = {},
    private val upstreamSslSocketFactory: SSLSocketFactory =
        SSLContext.getDefault().socketFactory,
    private val log: (String) -> Unit = {},
    /** Live bypass-entry count changed (diagnostics). */
    private val onBypassChanged: (Int) -> Unit = {},
    /** Hashed bypass entries restored at start / saved on change. */
    private val loadBypassSnapshot: () -> Map<String, Long> = { emptyMap() },
    private val saveBypassSnapshot: (Map<String, Long>) -> Unit = {},
) {
    enum class Outcome {
        /** Connection fully handled (relayed, blocked, or closed). */
        HANDLED,

        /**
         * Inspection could not be set up before any response; the caller
         * should reconnect upstream and plain-relay the original prefix.
         * The upstream socket passed in may be polluted/closed.
         */
        FALLBACK_PLAIN,
    }

    private val leafCache = LeafCertificateCache { host -> issueLeafEntry(host) }

    @Volatile
    private var leafCacheCaFingerprint: String? = null

    // Hosts whose client handshake or upstream handshake failed recently;
    // skipped by shouldInspect so retries succeed uninspected. TTL-bounded
    // and escalates to the parent domain after several sibling subhosts
    // fail (pinning apps retry across subdomains).
    private val bypassCache = MitmBypassCache().also {
        runCatching { it.restore(loadBypassSnapshot()) }
    }
    private val failureCount = AtomicInteger(0)
    // QC: bound concurrent HTML buffering (48 MITM x 1MB copies = OOM).
    private val injectPermits = java.util.concurrent.Semaphore(4)

    // One-time nonces issued with the adult-page guard (v0.9.0):
    // a report beacon is honoured only with a nonce we issued for
    // that exact host, so an arbitrary page cannot poison the
    // reported-pages store for other hosts/paths. Bounded FIFO.
    private val reportNonces = LinkedHashMap<String, String>()

    @Synchronized
    private fun issueReportNonce(host: String): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val nonce = bytes.joinToString("") { "%02x".format(it) }
        reportNonces[nonce] = host
        while (reportNonces.size > MAX_REPORT_NONCES) {
            reportNonces.remove(reportNonces.keys.first())
        }
        return nonce
    }

    @Synchronized
    private fun consumeReportNonce(nonce: String?, host: String): Boolean =
        nonce != null && reportNonces.remove(nonce) == host

    /** False for hosts remembered as un-inspectable (see [MitmBypassCache]). */
    fun shouldInspect(host: String): Boolean = !bypassCache.shouldBypass(host)

    /**
     * Handles one connection. [clientInput] is the stream [prefix] was
     * peeked from (any bytes buffered in it are preserved). [upstream] is a
     * plain, already-connected, protect()ed socket to the destination;
     * [upstreamPort] is the destination port (443). Blocks until the
     * connection ends or falls back.
     */
    fun handle(
        client: Socket,
        clientInput: InputStream,
        prefix: ByteArray,
        host: String,
        upstream: Socket,
        upstreamPort: Int,
        executor: ExecutorService,
    ): Outcome {
        val normalizedHost = host.lowercase().removeSuffix(".")
        val blockedBySni = isBlocked(normalizedHost)

        val ca = certificateAuthorityProvider()
        if (ca == null) {
            // CA deleted/disabled between the caller's gate check and here.
            return if (blockedBySni) {
                onBlocked(normalizedHost, DataSaved.categoryForHost(normalizedHost))
                Outcome.HANDLED
            } else {
                Outcome.FALLBACK_PLAIN
            }
        }
        val leaf = try {
            leafFor(ca, normalizedHost)
        } catch (e: Exception) {
            logFailure("leaf issuance", e)
            return if (blockedBySni) {
                onBlocked(normalizedHost, DataSaved.categoryForHost(normalizedHost))
                Outcome.HANDLED
            } else {
                Outcome.FALLBACK_PLAIN
            }
        }

        var upstreamTls: SSLSocket? = null
        if (!blockedBySni) {
            upstreamTls = try {
                connectUpstreamTls(upstream, normalizedHost, upstreamPort)
            } catch (e: Exception) {
                // Upstream failure is our validation/network, not the
                // client rejecting our leaf: never learn a bypass here.
                logFailure("upstream TLS handshake", e)
                return Outcome.FALLBACK_PLAIN
            }
        }

        val channel = try {
            val engine = leaf.sslContext.createSSLEngine()
            engine.useClientMode = false
            engine.enabledProtocols = enabledProtocols(engine.supportedProtocols)
            val parameters = engine.sslParameters
            setHttp11Alpn(parameters)
            engine.sslParameters = parameters
            SslEngineChannel(engine, clientInput, client.getOutputStream(), prefix)
        } catch (e: Exception) {
            logFailure("client TLS setup", e)
            runCatching { upstreamTls?.close() }
            return if (blockedBySni) {
                onBlocked(normalizedHost, DataSaved.categoryForHost(normalizedHost))
                Outcome.HANDLED
            } else {
                Outcome.FALLBACK_PLAIN
            }
        }

        try {
            client.soTimeout = HANDSHAKE_TIMEOUT_MS
            channel.handshake()
        } catch (e: Exception) {
            // Most likely the client rejected our leaf (pinning / user CA
            // not trusted by this app). The connection cannot be salvaged,
            // but the retry will bypass inspection via shouldInspect.
            logFailure("client TLS handshake", e)
            if (!blockedBySni && isClientRejection(e)) {
                rememberBypass(normalizedHost)
            }
            runCatching { upstreamTls?.close() }
            runCatching { client.soTimeout = 0 }
            return if (blockedBySni) {
                onBlocked(normalizedHost, DataSaved.categoryForHost(normalizedHost))
                Outcome.HANDLED
            } else {
                Outcome.FALLBACK_PLAIN
            }
        }

        val clientPlainInput = SslEngineInputStream(channel)
        // Coalesce body writes: TLS streams hand us one ~16KB record
        // per read and available() cannot be trusted to say more is
        // already here (it returns 0 on Android's TLS streams), so
        // gathering on the read side never gathered. Gathering on
        // the write side needs no waiting for more reads: a full
        // 64KB goes out as one write, every explicit flush (heads,
        // chunk ends, body ends, relay chunks) sends immediately,
        // and a scheduled flush bounds how long a paused sender's
        // bytes can sit gathered (250ms), so progressive or
        // interactive delivery is never held for a fuller buffer.
        val clientPlainOutput =
            CoalescingOutputStream(SslEngineOutputStream(channel))
        val headResult = try {
            client.soTimeout = HEAD_TIMEOUT_MS
            HttpHeadParser.readHead(clientPlainInput)
        } catch (e: Exception) {
            // Client vanished mid-head; nothing sensible to relay or count
            // as allowed. Blocked hosts still count as blocked.
            logFailure("request head read", e)
            runCatching { upstreamTls?.close() }
            closeClient(channel, client)
            runCatching { client.soTimeout = 0 }
            if (blockedBySni) onBlocked(normalizedHost, DataSaved.categoryForHost(normalizedHost))
            return Outcome.HANDLED
        }
        // Idle-check timeout so StreamRelay can reap idle MITM
        // connections instead of holding a cap slot for up to 1h.
        runCatching { client.soTimeout = StreamRelay.IDLE_CHECK_MS }

        val head = headResult.head
        val reportedAdult = head != null && headResult.complete &&
            adultBlockingActive(normalizedHost) &&
            runCatching {
                isAdultReportedPage(
                    head.host?.substringBefore(':')?.lowercase()
                        ?: normalizedHost,
                    head.target.substringBefore('?'),
                )
            }.getOrDefault(false)
        if (reportedAdult ||
            HttpBlockDecision.isBlocked(head, normalizedHost, isBlocked) ||
            (head != null && headResult.complete && urlBlocked(head, normalizedHost))
        ) {
            if (head != null) {
                runCatching {
                    val adult = reportedAdult || isAdultBlocked(normalizedHost) ||
                        (head?.host?.substringBefore(':')?.lowercase()
                            ?.let(isAdultBlocked) == true)
                    clientPlainOutput.write(
                        if (adult) ADULT_BLOCKED_RESPONSE else BLOCKED_RESPONSE,
                    )
                    clientPlainOutput.flush()
                }
            }
            closeClient(channel, client)
            runCatching { upstreamTls?.close() }
            onBlocked(
                head?.host?.substringBefore(':')?.lowercase()
                    ?: HttpBlockDecision.blockedHost(head, normalizedHost, isBlocked),
                DataSaved.categoryForRequest(head?.resourceType, head?.target),
            )
            return Outcome.HANDLED
        }

        // Allowed. upstreamTls is non-null here: it is only skipped for
        // SNI-blocked hosts, which the decision above has handled.
        val tls = upstreamTls ?: run {
            closeClient(channel, client)
            return Outcome.HANDLED
        }
        onAllowed(head != null)
        runCatching { tls.soTimeout = StreamRelay.IDLE_CHECK_MS }
        val upstreamPlainOutput = CoalescingOutputStream(tls.outputStream)
        try {
            if (head != null && headResult.complete) {
                // HTTP/1.1: filter EVERY request on this connection
                // (keep-alive subresources and popup navigations ride
                // later requests, which raw relay never inspected).
                proxyLoop(
                    firstHead = head,
                    firstRaw = headResult.raw,
                    sniHost = normalizedHost,
                    clientInput = clientPlainInput,
                    clientOutput = clientPlainOutput,
                    upstreamInput = BufferedInputStream(tls.inputStream, BUFFER_SIZE),
                    upstreamOutput = upstreamPlainOutput,
                    executor = executor,
                    closeClientOutput = {
                        runCatching { clientPlainOutput.flush() }
                        closeClient(channel, client)
                    },
                    closeUpstreamOutput = {
                        runCatching { upstreamPlainOutput.flush() }
                        runCatching { tls.shutdownOutput() }
                    },
                )
            } else {
                // Non-HTTP TLS payload: raw relay, SNI decision already made.
                StreamRelay.relay(
                    clientInput = clientPlainInput,
                    clientOutput = clientPlainOutput,
                    upstreamInput = BufferedInputStream(tls.inputStream, BUFFER_SIZE),
                    upstreamOutput = upstreamPlainOutput,
                    prefixToUpstream = headResult.raw,
                    executor = executor,
                    closeClientOutput = {
                        runCatching { clientPlainOutput.flush() }
                        closeClient(channel, client)
                    },
                    closeUpstreamOutput = {
                        runCatching { upstreamPlainOutput.flush() }
                        runCatching { tls.shutdownOutput() }
                    },
                )
            }
        } catch (e: Exception) {
            logFailure("relay", e)
        } finally {
            // Deliver whatever the coalescing buffers still hold
            // (e.g. a body cut short by a read failure) before the
            // close_notify / socket close, so no gathered byte is
            // silently dropped at teardown.
            runCatching { clientPlainOutput.flush() }
            runCatching { upstreamPlainOutput.flush() }
            closeClient(channel, client)
            runCatching { tls.close() }
        }
        return Outcome.HANDLED
    }

    private fun urlBlocked(head: HttpRequestHead, sniHost: String): Boolean {
        val host = head.host?.substringBefore(':')?.lowercase()?.removeSuffix(".")
            ?: sniHost
        val url = when {
            head.target.startsWith("http://") || head.target.startsWith("https://") ->
                head.target
            head.target.startsWith("/") -> "https://$host${head.target}"
            else -> return false
        }
        return runCatching {
            isUrlBlocked(
                UrlRequest(
                    url = url,
                    host = host,
                    refererHost = head.refererHost,
                    type = head.resourceType,
                ),
            )
        }.getOrDefault(false) // fail-open: a rule bug must not break traffic
    }

    /**
     * Sequential HTTP/1.1 proxy loop: request head -> URL decision ->
     * forward head+body -> response head+body, until close, idle limit,
     * framing we cannot follow (then raw relay / close), or the request
     * cap. A blocked later request gets 403 + close; browsers treat that
     * as a failed subresource/navigation, which is the point for popups.
     */
    private fun proxyLoop(
        firstHead: HttpRequestHead,
        firstRaw: ByteArray,
        sniHost: String,
        clientInput: InputStream,
        clientOutput: java.io.OutputStream,
        upstreamInput: InputStream,
        upstreamOutput: java.io.OutputStream,
        executor: ExecutorService,
        closeClientOutput: () -> Unit,
        closeUpstreamOutput: () -> Unit,
    ) {
        var head: HttpRequestHead? = firstHead
        var raw = firstRaw
        var requests = 0
        var lastActivityMs = System.currentTimeMillis()
        while (head != null && requests < MAX_REQUESTS_PER_CONNECTION) {
            val current = head
            requests++
            if (current.target.startsWith("/.ag-guard/popup?")) {
                // Popup-guard beacon (v0.7.0): count mechanism + host
                // only, answer locally, never forward to the site.
                val query = current.target.substringAfter('?')
                val params = query.split('&').mapNotNull {
                    val kv = it.split('=', limit = 2)
                    if (kv.size == 2) kv[0] to java.net.URLDecoder.decode(
                        kv[1], Charsets.UTF_8,
                    ) else null
                }.toMap()
                if (params["m"] == "adultReport") {
                    // Anti-poisoning (v0.9.0): the reported host must
                    // be this connection's SNI host, adult blocking
                    // must be active for it, and the beacon must
                    // carry the one-time nonce issued with the guard
                    // injected into a page on this host.
                    val reportedHost = params["h"]?.lowercase()
                        ?.removeSuffix(".")
                    if (reportedHost == sniHost &&
                        runCatching { adultBlockingActive(sniHost) }
                            .getOrDefault(false) &&
                        consumeReportNonce(params["n"], sniHost)
                    ) {
                        onAdultReport(sniHost, params["p"] ?: "/")
                    }
                }
                onPopupBlocked(params["m"] ?: "", params["h"])
                runCatching {
                    clientOutput.write(BEACON_RESPONSE)
                    clientOutput.flush()
                }
                if (!forwardBody(current.headers, clientInput, DiscardOutputStream, MAX_BEACON_BYTES)) return
                val next = readNextHead(clientInput) {
                    lastActivityMs = System.currentTimeMillis()
                }
                head = next?.first
                if (next != null) raw = next.second
                continue
            }
            // First request was already decided by the caller.
            if (requests > 1) {
                val hostBlocked = isBlocked(
                    current.host?.substringBefore(':')?.lowercase() ?: sniHost,
                ) || (adultBlockingActive(sniHost) && runCatching {
                    isAdultReportedPage(
                        current.host?.substringBefore(':')?.lowercase()
                            ?: sniHost,
                        current.target.substringBefore('?'),
                    )
                }.getOrDefault(false))
                if (hostBlocked || urlBlocked(current, sniHost)) {
                    runCatching {
                        val reqHost = current.host?.substringBefore(':')
                            ?.lowercase() ?: sniHost
                        clientOutput.write(
                            if (isAdultBlocked(reqHost) || adultBlockingActive(sniHost)) {
                                ADULT_BLOCKED_RESPONSE
                            } else {
                                BLOCKED_RESPONSE
                            },
                        )
                        clientOutput.flush()
                    }
                    onBlocked(
                        current.host?.substringBefore(':')?.lowercase() ?: sniHost,
                        DataSaved.categoryForRequest(
                            current.resourceType, current.target,
                        ),
                    )
                    return
                }
            }
            val requestHost = current.host?.substringBefore(':')
                ?.lowercase()?.removeSuffix(".") ?: sniHost
            val isDocument = current.method.equals("GET", ignoreCase = true) &&
                (current.resourceType == "document" ||
                    current.resourceType == "subdocument")
            val scriptlets = if (isDocument) {
                runCatching { scriptletsFor(requestHost) }
                    .getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val cosmetic = if (isDocument) {
                runCatching {
                    cosmeticFor(
                        requestHost,
                        current.resourceType == "document",
                    )
                }
                    .getOrDefault(emptyList())
            } else {
                emptyList()
            }
            if (isDocument) onDocumentSeen(current.resourceType == "subdocument")
            val popupGuard = isDocument &&
                runCatching { popupGuardFor(requestHost) }.getOrDefault(false)
            // Back/forward cache restores a page with no network
            // request, so a page loaded before adult blocking was
            // switched on (or before its list downloaded) reappears
            // unchecked; a refresh then blocks it. Force a reload on
            // bfcache restore while adult blocking is active so the
            // request is re-checked. Injected responses already carry
            // Cache-Control: no-store, which keeps new pages out of
            // the HTTP cache but cannot evict an existing bfcache entry.
            // Adult blocking on (and host not allowlisted): page-level
            // guard judges this page/video itself, so a mixed video
            // host stays open for ordinary videos (v0.7.8); the
            // bfcache recheck rides along.
            val adultGuard = isDocument &&
                runCatching { adultBlockingActive(requestHost) }
                    .getOrDefault(false)
            val injectPayload = (if (popupGuard) PopupGuard.JS else "") +
                (if (adultGuard) {
                    AdultPageGuard.JS.replace(
                        "__AG_REPORT_NONCE__", issueReportNonce(sniHost),
                    )
                } else "") +
                ScriptletSet.toJs(scriptlets) +
                CosmeticSet.toCss(cosmetic)
            upstreamOutput.write(
                if (injectPayload.isEmpty()) raw
                else HtmlInject.injectableEncoding(raw),
            )
            upstreamOutput.flush()
            lastActivityMs = System.currentTimeMillis()

            val expectContinue = current.headers["expect"]
                ?.contains("100-continue", ignoreCase = true) == true
            var response: HttpHeadParser.ResponseHead? = null
            if (expectContinue) {
                response = HttpHeadParser.readResponseHead(upstreamInput) ?: return
                clientOutput.write(response.raw)
                clientOutput.flush()
                if (response.status != 100) {
                    // Final answer without the body; framing of any body
                    // the client still sends is unknowable, so close.
                    forwardResponseBody(current, response, upstreamInput, clientOutput)
                    return
                }
                response = null
            }
            if (!forwardBody(current.headers, clientInput, upstreamOutput)) return
            upstreamOutput.flush()

            // Interim 1xx (103 Early Hints etc.) precede the final
            // response; the final head is held until we know whether
            // scriptlet injection rewrites it.
            while (true) {
                response = HttpHeadParser.readResponseHead(upstreamInput) ?: return
                if (response.status in 100..199 && response.status != 101) {
                    clientOutput.write(response.raw)
                    clientOutput.flush()
                } else {
                    break
                }
            }
            val finalResponse = response ?: return
            finalResponse.headers["content-length"]?.toLongOrNull()?.let {
                onAllowedResponse(
                    DataSaved.categoryForRequest(
                        current.resourceType, current.target,
                    ),
                    it,
                )
            }
            lastActivityMs = System.currentTimeMillis()
            if (finalResponse.status == 101) {
                clientOutput.write(finalResponse.raw)
                clientOutput.flush()
                // Protocol upgrade (websocket): raw relay from here.
                StreamRelay.relay(
                    clientInput, clientOutput, upstreamInput, upstreamOutput,
                    ByteArray(0), executor, closeClientOutput, closeUpstreamOutput,
                )
                return
            }
            if (isDocument) {
                when {
                    injectPayload.isEmpty() -> onInjectSkipped("noRules")
                    finalResponse.status != 200 -> onInjectSkipped("status")
                    finalResponse.headers["content-type"]
                        ?.contains("text/html", ignoreCase = true) != true ->
                        onInjectSkipped("notHtml")
                    finalResponse.headers["content-encoding"]
                        ?.lowercase() !in setOf(null, "gzip", "identity") ->
                        onInjectSkipped("encoding")
                }
            }
            val reusable = if (injectPayload.isNotEmpty() &&
                finalResponse.status == 200 &&
                finalResponse.headers["content-type"]
                    ?.contains("text/html", ignoreCase = true) == true &&
                finalResponse.headers["content-encoding"]
                    ?.lowercase() in setOf(null, "gzip", "identity")
            ) {
                val ok = if (!injectPermits.tryAcquire()) {
                    onInjectSkipped("permit")
                    clientOutput.write(HtmlInject.stripAltSvc(finalResponse.raw))
                    clientOutput.flush()
                    forwardResponseBody(current, finalResponse, upstreamInput, clientOutput)
                } else try {
                    injectResponseBody(
                    current, finalResponse, upstreamInput, clientOutput,
                    injectPayload,
                    )
                } finally {
                    injectPermits.release()
                }
                if (ok) {
                        onInjected(scriptlets.isNotEmpty(), cosmetic.isNotEmpty(), popupGuard)
                        if (adultGuard) onAdultGuardInjected()
                    }
                ok
            } else {
                clientOutput.write(HtmlInject.stripAltSvc(finalResponse.raw))
                clientOutput.flush()
                forwardResponseBody(current, finalResponse, upstreamInput, clientOutput)
            }
            clientOutput.flush()
            if (!reusable) return
            if (current.headers["connection"]?.contains("close", ignoreCase = true) == true ||
                finalResponse.headers["connection"]
                    ?.contains("close", ignoreCase = true) == true
            ) {
                return
            }

            // Next request; idle keep-alive connections are reaped at the
            // same limit StreamRelay used, freeing the MITM pool slot.
            val next = readNextHead(clientInput) {
                lastActivityMs = System.currentTimeMillis()
            }
            head = next?.first
            if (next != null) raw = next.second
        }
    }

    /** Next keep-alive request head + raw bytes, or null to close. */
    private fun readNextHead(
        clientInput: InputStream,
        onActivity: () -> Unit,
    ): Pair<HttpRequestHead, ByteArray>? {
        var idleSince = System.currentTimeMillis()
        while (true) {
            val next = HttpHeadParser.readHead(clientInput)
            if (next.complete && next.head != null) {
                onActivity()
                return next.head to next.raw
            }
            if (next.timedOut && next.raw.isEmpty()) {
                if (System.currentTimeMillis() - idleSince >=
                    StreamRelay.IDLE_TIMEOUT_MS
                ) {
                    return null
                }
                continue
            }
            return null // EOF, partial, or non-HTTP: cannot resync safely
        }
    }

    /**
     * Buffers an HTML body (bounded), injects scriptlets, and sends
     * it with a rewritten head. Any shape we cannot handle falls
     * back to forwarding the original head+body untouched.
     * Returns connection reusability, like [forwardResponseBody].
     */
    private fun injectResponseBody(
        request: HttpRequestHead,
        response: HttpHeadParser.ResponseHead,
        input: InputStream,
        output: java.io.OutputStream,
        script: String,
    ): Boolean {
        val chunked = response.headers["transfer-encoding"]
            ?.contains("chunked", ignoreCase = true) == true
        val length = response.headers["content-length"]?.toLongOrNull()
        if (!chunked && (length == null || length > MAX_INJECT_BYTES)) {
            onInjectSkipped(if (length == null) "noFraming" else "tooLarge")
            output.write(response.raw)
            output.flush()
            return forwardResponseBody(request, response, input, output)
        }
        val body = java.io.ByteArrayOutputStream()
        if (chunked) {
            while (true) {
                val sizeLine = HttpHeadParser.readRawLine(input) ?: return false
                val size = sizeLine.substringBefore(';').trim()
                    .toLongOrNull(16) ?: return false
                if (size < 0) return false
                if (size == 0L) {
                    while (true) {
                        val trailer = HttpHeadParser.readRawLine(input) ?: return false
                        if (trailer.isEmpty()) break
                    }
                    break
                }
                if (body.size() + size > MAX_INJECT_BYTES) {
                    onInjectSkipped("tooLarge")
                    // Too big to inject: re-frame what we buffered as
                    // one chunk, then forward the rest chunked and
                    // close (framing state is at a chunk boundary
                    // only after this chunk, so consume it first).
                    if (size > MAX_INJECT_BYTES) return false
                    val rest = ByteArray(size.toInt())
                    if (!readExact(input, rest)) return false
                    val crlf = ByteArray(2)
                    if (!readExact(input, crlf)) return false
                    output.write(response.raw)
                    writeChunk(output, body.toByteArray())
                    writeChunk(output, rest)
                    forwardChunked(input, output)
                    output.flush()
                    return false
                }
                val chunk = ByteArray(size.toInt())
                if (!readExact(input, chunk)) return false
                body.write(chunk)
                val crlf = ByteArray(2)
                if (!readExact(input, crlf)) return false
            }
        } else {
            val bytes = ByteArray(length!!.toInt())
            if (!readExact(input, bytes)) return false
            body.write(bytes)
        }
        val original = HtmlInject.decodeBody(
            body.toByteArray(),
            response.headers["content-encoding"],
            MAX_DECODED_INJECT_BYTES,
        ) ?: run {
            onInjectSkipped("encoding")
            // Body already consumed; forward it untouched, then close.
            output.write(response.raw)
            if (chunked) {
                writeChunk(output, body.toByteArray())
                writeChunk(output, ByteArray(0))
            } else {
                output.write(body.toByteArray())
            }
            output.flush()
            return false
        }
        // CSP is preserved: injected blocks carry a per-response
        // nonce that responseHead adds to the site's policy.
        val cspNonce = if (script.contains("<script") ||
            script.contains("<style")
        ) HtmlInject.newNonce() else null
        val tagged = if (cspNonce != null) {
            HtmlInject.withNonce(script, cspNonce)
        } else {
            script
        }
        val injected = runCatching { HtmlInject.inject(original, tagged) }
            .getOrNull()
        if (injected == null) {
            onInjectSkipped("injectFailed")
            output.write(HtmlInject.responseHead(response.raw, original.size))
            output.write(original)
        } else {
            output.write(
                HtmlInject.responseHead(
                    response.raw, injected.size, cspNonce = cspNonce,
                ),
            )
            output.write(injected)
        }
        output.flush()
        return true
    }

    private fun writeChunk(output: java.io.OutputStream, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        output.write(
            (bytes.size.toString(16) + "\r\n").toByteArray(Charsets.ISO_8859_1),
        )
        output.write(bytes)
        output.write("\r\n".toByteArray(Charsets.ISO_8859_1))
    }

    /** Forwards a message body by its framing. False = stream unusable. */
    private fun forwardBody(
        headers: Map<String, String>,
        input: InputStream,
        output: java.io.OutputStream,
        maxBytes: Long = Long.MAX_VALUE,
    ): Boolean {
        if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
            return forwardChunked(input, output, maxBytes)
        }
        val length = headers["content-length"]?.toLongOrNull() ?: return true
        if (length < 0 || length > maxBytes) return false
        return copyExact(input, output, length)
    }

    private object DiscardOutputStream : java.io.OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    /** Returns true when the connection stays reusable for another request. */
    private fun forwardResponseBody(
        request: HttpRequestHead,
        response: HttpHeadParser.ResponseHead,
        input: InputStream,
        output: java.io.OutputStream,
    ): Boolean {
        if (request.method.equals("HEAD", ignoreCase = true) ||
            response.status in 100..199 || response.status == 204 ||
            response.status == 304
        ) {
            return true
        }
        if (response.headers["transfer-encoding"]
                ?.contains("chunked", ignoreCase = true) == true
        ) {
            return forwardChunked(input, output)
        }
        val length = response.headers["content-length"]?.toLongOrNull()
        if (length != null) {
            return length >= 0 && copyExact(input, output, length)
        }
        // No framing: body runs to EOF, connection cannot be reused.
        copyToEof(input, output)
        return false
    }

    private fun forwardChunked(
        input: InputStream,
        output: java.io.OutputStream,
        maxBytes: Long = Long.MAX_VALUE,
    ): Boolean {
        var total = 0L
        while (true) {
            val sizeLine = HttpHeadParser.readRawLine(input) ?: return false
            output.write("$sizeLine\r\n".toByteArray(Charsets.ISO_8859_1))
            val size = sizeLine.substringBefore(';').trim().toLongOrNull(16)
                ?: return false
            if (size < 0) return false
            total += size
            if (total > maxBytes) return false
            if (size == 0L) {
                // Trailers until the empty line.
                while (true) {
                    val trailer = HttpHeadParser.readRawLine(input) ?: return false
                    output.write("$trailer\r\n".toByteArray(Charsets.ISO_8859_1))
                    if (trailer.isEmpty()) break
                }
                output.flush()
                return true
            }
            if (!copyExact(input, output, size, flushAtEnd = false)) return false
            // Chunk-terminating CRLF (reused buffer, forwarded as read).
            val crlf = copyBuffer.get()
            if (!readExact(input, crlf, 2)) return false
            output.write(crlf, 0, 2)
            // A chunk is a delivery unit (streaming responses pause
            // between chunks): flush it whole instead of letting the
            // coalescing buffer hold the terminator for the next one.
            output.flush()
        }
    }

    private fun copyExact(
        input: InputStream,
        output: java.io.OutputStream,
        count: Long,
        flushAtEnd: Boolean = true,
    ): Boolean =
        copyExactBytes(input, output, count, copyBuffer.get(), flushAtEnd)

    private fun readExact(
        input: InputStream,
        target: ByteArray,
        length: Int = target.size,
    ): Boolean {
        var offset = 0
        while (offset < length) {
            val read = try {
                input.read(target, offset, length - offset)
            } catch (_: Exception) {
                return false
            }
            if (read < 0) return false
            offset += read
        }
        return true
    }

    private fun copyToEof(input: InputStream, output: java.io.OutputStream) {
        val buffer = copyBuffer.get()
        try {
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                // No flush per read: the coalescing output gathers
                // bulk into 64KB writes and its scheduled flush
                // bounds a paused sender's delay to 250ms.
                output.write(buffer, 0, read)
            }
        } catch (_: Exception) {
            // Peer closed; nothing else to do.
        } finally {
            runCatching { output.flush() }
        }
    }

    /**
     * Sends TLS close_notify, then half-closes the client socket. The FIN
     * guarantees the client sees EOF after our final response even if the
     * engine's close_notify could not be generated (TLS 1.3 post-handshake
     * state); without it a client waiting for EOF (Connection: close) and
     * our relay reader waiting for the client deadlock each other. Never
     * used on the FALLBACK_PLAIN path, where the socket must stay intact.
     */
    private fun closeClient(channel: SslEngineChannel, client: Socket) {
        channel.close()
        runCatching { client.shutdownOutput() }
    }

    // -------------------------------------------------------------- internals

    private fun leafFor(
        ca: CertificateAuthority,
        host: String,
    ): LeafCertificateCache.Entry {
        if (leafCacheCaFingerprint != ca.fingerprintSha256) {
            // CA regenerated while running: cached leaves chain to the old
            // CA and must never be presented again.
            synchronized(leafCache) {
                if (leafCacheCaFingerprint != ca.fingerprintSha256) {
                    leafCache.clear()
                    leafCacheCaFingerprint = ca.fingerprintSha256
                }
            }
        }
        return leafCache.get(host)
    }

    private fun issueLeafEntry(host: String): LeafCertificateCache.Entry {
        val ca = certificateAuthorityProvider()
            ?: throw IllegalStateException("CA unavailable for leaf issuance")
        val leaf = ca.issueLeaf(host)
        val context = SSLContext.getInstance("TLS")
        context.init(
            arrayOf<KeyManager>(LeafKeyManager(leaf.privateKey, leaf.chain)),
            null,
            SecureRandom(),
        )
        return LeafCertificateCache.Entry(
            host = leaf.host,
            certificate = leaf.certificate,
            privateKey = leaf.privateKey,
            chain = leaf.chain,
            sslContext = context,
            notAfterEpochMs = leaf.certificate.notAfter.time,
        )
    }

    private fun connectUpstreamTls(
        upstream: Socket,
        host: String,
        port: Int,
    ): SSLSocket {
        val tls = upstreamSslSocketFactory.createSocket(upstream, host, port, true)
            as SSLSocket
        try {
            tls.useClientMode = true
            tls.enabledProtocols = enabledProtocols(tls.supportedProtocols)
            val parameters = tls.sslParameters
            // Full verification of the real server: platform trust store
            // plus hostname checking against the SNI host. If this fails we
            // fall back to plain relay and the client judges for itself.
            parameters.endpointIdentificationAlgorithm = "HTTPS"
            if (!CertificateAuthority.isIpLiteral(host)) {
                parameters.serverNames = listOf(SNIHostName(host))
            }
            setHttp11Alpn(parameters)
            tls.sslParameters = parameters
            upstream.soTimeout = HANDSHAKE_TIMEOUT_MS
            tls.startHandshake()
            upstream.soTimeout = 0
            return tls
        } catch (e: Exception) {
            runCatching { tls.close() }
            throw e
        }
    }

    private fun enabledProtocols(supported: Array<String>): Array<String> {
        val wanted = supported.filter { it == "TLSv1.3" || it == "TLSv1.2" }
        return if (wanted.isEmpty()) supported else wanted.toTypedArray()
    }

    private fun rememberBypass(host: String) {
        bypassCache.recordFailure(host)
        onBypassChanged(bypassCache.liveCount())
        runCatching { saveBypassSnapshot(bypassCache.snapshot()) }
    }

    /**
     * Only a TLS alert from the client proves it rejected our leaf.
     * Timeouts and plain I/O errors are network weather: remembering
     * them disabled inspection for a whole domain after an outage.
     */
    internal fun isClientRejection(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is java.net.SocketTimeoutException) return false
            if (current is javax.net.ssl.SSLException) return true
            current = current.cause
        }
        return false
    }

    private fun logFailure(stage: String, error: Exception) {
        // Minimal logging: first few failures verbatim, then an aggregate
        // count every 50. Per-handshake traces are never logged (device
        // v0.2.0 log was flooded by pinning apps retrying).
        val count = failureCount.incrementAndGet()
        when {
            count <= MAX_FAILURE_LOGS ->
                log("MITM $stage failed: ${error.javaClass.simpleName}")
            count % 50 == 0 ->
                log("MITM failures so far: $count (further failures suppressed)")
        }
    }

    companion object {
        /**
         * Copies exactly [count] bytes (a framed body or one chunk),
         * reading with the full 64KB [buffer] and writing each read
         * straight through. Coalescing into large writes is the
         * output stream's job (see CoalescingOutputStream): the
         * previous read-side gathering keyed on available(), which
         * returns 0 on Android's TLS streams, so inspected downloads
         * went out one ~16KB TLS record per write. No read ever
         * waits for more than the stream's own pacing; gathered
         * bytes leave on a full buffer, on the output's scheduled
         * 250ms flush when the sender pauses, and (unless
         * [flushAtEnd] is off, for chunk framing that appends its
         * CRLF first) on the flush at the end. A read failure or
         * early EOF returns false with
         * every byte read so far already written (the caller's
         * teardown flush delivers any still coalesced).
         */
        internal fun copyExactBytes(
            input: InputStream,
            output: OutputStream,
            count: Long,
            buffer: ByteArray,
            flushAtEnd: Boolean = true,
        ): Boolean {
            var remaining = count
            while (remaining > 0) {
                val read = try {
                    input.read(
                        buffer, 0,
                        minOf(buffer.size.toLong(), remaining).toInt(),
                    )
                } catch (_: Exception) {
                    return false
                }
                if (read < 0) return false
                if (read == 0) continue
                output.write(buffer, 0, read)
                remaining -= read
            }
            if (flushAtEnd) output.flush()
            return true
        }

        private const val BUFFER_SIZE = 16 * 1024
        private const val COPY_BUFFER_SIZE = 64 * 1024

        // One reused 64KB copy buffer per relay thread: body copying
        // allocates nothing per chunk. Copy calls on a thread are
        // strictly sequential (never nested), so sharing is safe.
        private val copyBuffer: ThreadLocal<ByteArray> =
            ThreadLocal.withInitial { ByteArray(COPY_BUFFER_SIZE) }
        private const val MAX_BEACON_BYTES = 64L * 1024
        private const val MAX_DECODED_INJECT_BYTES = 2 * 1024 * 1024
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
        private const val HEAD_TIMEOUT_MS = 30_000
        private const val MAX_FAILURE_LOGS = 3
        private const val MAX_REQUESTS_PER_CONNECTION = 1_000
        private const val MAX_INJECT_BYTES = 1024 * 1024
        private const val MAX_REPORT_NONCES = 256

        private val BEACON_RESPONSE: ByteArray =
            "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nCache-Control: no-store\r\n\r\n"
                .toByteArray(Charsets.US_ASCII)
        private val ADULT_BLOCKED_RESPONSE: ByteArray = run {
            val body = "<!doctype html><html lang=\"ar\" dir=\"rtl\"><head>" +
                "<meta charset=\"utf-8\"><meta name=\"viewport\" " +
                "content=\"width=device-width,initial-scale=1\">" +
                "<title>AG-Guard</title></head><body style=\"font-family:" +
                "sans-serif;text-align:center;padding:48px 24px\">" +
                "<h2>تم حجب هذا الموقع</h2><p>هذا الموقع مصنّف كمحتوى " +
                "للبالغين، وحجب المواقع الإباحية مفعّل في AG-Guard. " +
                "يمكنك تغيير ذلك من الإعدادات في أي وقت.</p>" +
                "<p dir=\"ltr\">This site is classified as adult " +
                "content. You can change this in Settings.</p>" +
                "</body></html>"
            val bytes = body.toByteArray(Charsets.UTF_8)
            (
                "HTTP/1.1 403 Forbidden\r\n" +
                    "Content-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\nCache-Control: no-store\r\n\r\n"
                ).toByteArray(Charsets.US_ASCII) + bytes
        }
        private val BLOCKED_RESPONSE: ByteArray = run {
            val body = "Blocked by AG-Guard.\n"
            (
                "HTTP/1.1 403 Forbidden\r\n" +
                    "Content-Type: text/plain; charset=utf-8\r\n" +
                    "Content-Length: ${body.toByteArray(Charsets.US_ASCII).size}\r\n" +
                    "Connection: close\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "\r\n" +
                    body
                ).toByteArray(Charsets.US_ASCII)
        }
    }
}

/**
 * ALPN via reflection: SSLParameters.setApplicationProtocols exists on
 * Android API 29+ and JVM 9+, but minSdk is 26. On older Android no ALPN is
 * offered/selected, which makes clients fall back to HTTP/1.1 anyway.
 */
internal fun setHttp11Alpn(parameters: SSLParameters) {
    try {
        val method = parameters.javaClass.getMethod(
            "setApplicationProtocols",
            Array<String>::class.java,
        )
        // Spread: without it Kotlin wraps the array as a single vararg
        // element and reflection throws (swallowed below), so ALPN was
        // silently never set.
        method.invoke(parameters, *arrayOf<Any>(arrayOf("http/1.1")))
    } catch (_: Exception) {
        // No ALPN control on this platform; HTTP/1.1 fallback still applies.
    }
}

/**
 * Minimal key manager presenting one fixed leaf. Avoids in-memory
 * KeyStore round-trips (and their Android PKCS12/BKS quirks) per host.
 *
 * Must extend [X509ExtendedKeyManager]: SSLEngine alias selection only
 * consults chooseEngineServerAlias -- a plain X509KeyManager is never
 * asked, and the handshake dies in the delegated task with
 * "No available authentication scheme" (verified on JDK 17; SSLSocket
 * servers, which use chooseServerAlias, worked, masking the bug).
 */
internal class LeafKeyManager(
    private val privateKey: PrivateKey,
    private val chain: List<X509Certificate>,
) : X509ExtendedKeyManager() {

    override fun getClientAliases(
        keyType: String?,
        issuers: Array<out Principal>?,
    ): Array<String>? = null

    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? = null

    override fun getServerAliases(
        keyType: String?,
        issuers: Array<out Principal>?,
    ): Array<String> = arrayOf(ALIAS)

    override fun chooseServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String = ALIAS

    override fun chooseEngineServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?,
    ): String = ALIAS

    override fun chooseEngineClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?,
    ): String? = null

    override fun getCertificateChain(alias: String?): Array<X509Certificate> =
        chain.toTypedArray()

    override fun getPrivateKey(alias: String?): PrivateKey = privateKey

    private companion object {
        const val ALIAS = "agguard-leaf"
    }
}

/**
 * Write-side gathering for inspected connections: accumulates up to
 * [capacity] bytes and hands the wrapped stream one large write
 * instead of one ~16KB TLS record at a time. A full buffer goes
 * out immediately and flush() always sends whatever is held, so
 * heads, chunk ends and small interactive messages keep their
 * exact timing. Bytes gathered from a sender that then pauses
 * (progressive delivery, a slow generator) would otherwise sit
 * here until more data arrived or the read timed out, so the
 * first gathered byte schedules a flush [flushDelayMs] later on
 * one shared daemon thread: no byte is ever held longer than
 * that, and an idle connection holds no timer at all. A single
 * write at least [capacity] long with an empty buffer passes
 * through with no copy. The buffer is allocated lazily on the
 * first accumulated write. Each direction of a connection has
 * exactly one writer; the scheduled flush is the only other
 * caller, so writes and flushes are synchronized.
 */
internal class CoalescingOutputStream(
    private val out: OutputStream,
    private val capacity: Int = 64 * 1024,
    private val flushDelayMs: Long = 250,
    private val scheduleDelayedFlush: (Runnable) -> () -> Unit = { task ->
        val future = sharedScheduler.schedule(
            task, flushDelayMs, TimeUnit.MILLISECONDS,
        )
        ({ future.cancel(false) })
    },
) : OutputStream() {

    private var buffer: ByteArray? = null
    private var size = 0
    private var pendingCancel: (() -> Unit)? = null
    private var closed = false

    @Synchronized
    override fun write(b: Int) {
        val buf = ensureBuffer()
        buf[size++] = b.toByte()
        if (size == capacity) flushBuffer() else scheduleFlushLocked()
    }

    @Synchronized
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (length == 0) return
        if (size == 0 && length >= capacity) {
            out.write(bytes, offset, length)
            return
        }
        var from = offset
        var remaining = length
        while (remaining > 0) {
            val buf = ensureBuffer()
            val count = minOf(capacity - size, remaining)
            System.arraycopy(bytes, from, buf, size, count)
            size += count
            from += count
            remaining -= count
            if (size == capacity) flushBuffer()
        }
        if (size > 0) scheduleFlushLocked()
    }

    @Synchronized
    override fun flush() {
        pendingCancel?.invoke()
        pendingCancel = null
        flushBuffer()
        out.flush()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            pendingCancel?.invoke()
            pendingCancel = null
            flushBuffer()
            out.flush()
        } finally {
            out.close()
        }
    }

    private fun scheduleFlushLocked() {
        if (pendingCancel != null || closed) return
        pendingCancel = try {
            scheduleDelayedFlush {
                synchronized(this) {
                    pendingCancel = null
                    if (!closed && size > 0) {
                        flushBuffer()
                        runCatching { out.flush() }
                    }
                }
            }
        } catch (_: Exception) {
            // Scheduler unavailable: deliver now rather than hold.
            flushBuffer()
            null
        }
    }

    private fun ensureBuffer(): ByteArray =
        buffer ?: ByteArray(capacity).also { buffer = it }

    private fun flushBuffer() {
        if (size == 0) return
        val count = size
        // Reset before writing: if the write fails the connection
        // is broken anyway, and a teardown flush must not resend
        // bytes that may already have gone out.
        size = 0
        out.write(buffer!!, 0, count)
    }

    private companion object {
        // One shared daemon thread for every connection's delayed
        // flush; parked with no wakeups while nothing is gathered.
        val sharedScheduler: ScheduledThreadPoolExecutor by lazy {
            ScheduledThreadPoolExecutor(
                1,
                ThreadFactory { runnable ->
                    Thread(runnable, "agguard-coalesce-flush")
                        .apply { isDaemon = true }
                },
            ).apply { removeOnCancelPolicy = true }
        }
    }
}
