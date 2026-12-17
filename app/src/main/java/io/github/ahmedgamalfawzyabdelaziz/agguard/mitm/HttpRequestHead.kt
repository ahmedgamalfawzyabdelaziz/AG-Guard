package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException

/**
 * The first HTTP/1.1 request head seen inside an inspected TLS connection.
 *
 * Privacy: [path] and [target] exist only in memory for the block decision
 * (Phase 3 path rules); they are never logged or persisted. Diagnostics
 * record blocked hosts only, as in Phase 1.
 */
data class HttpRequestHead(
    val method: String,
    /** Raw request target as sent (origin-form, absolute-form, or "*"). */
    val target: String,
    /** Path component of the target, query stripped. */
    val path: String,
    /** Host header (or absolute-form authority), as sent; may include a port. */
    val host: String?,
    /** "HTTP/1.0" or "HTTP/1.1". */
    val version: String,
    /** Lowercase header name -> first value. Never logged. */
    val headers: Map<String, String> = emptyMap(),
) {
    /** Referer host for $third-party/$domain= decisions, or null. */
    val refererHost: String?
        get() = headers["referer"]?.let { referer ->
            val rest = referer.substringAfter("://", "")
            if (rest.isEmpty()) {
                null
            } else {
                rest.takeWhile { it != '/' && it != '?' && it != '#' }
                    .substringAfterLast('@')
                    .substringBefore(':')
                    .lowercase()
                    .removeSuffix(".")
                    .ifEmpty { null }
            }
        }

    /**
     * Resource type for URL-rule matching, from Sec-Fetch-Dest with an
     * Accept fallback; null when the client gives no signal.
     */
    val resourceType: String?
        get() = when (headers["sec-fetch-dest"]?.lowercase()) {
            "document" -> "document"
            "iframe", "frame" -> "subdocument"
            "script", "worker", "serviceworker", "sharedworker" -> "script"
            "image" -> "image"
            "style" -> "stylesheet"
            "font" -> "font"
            "video", "audio", "track" -> "media"
            "object", "embed" -> "object"
            "empty" -> "xmlhttprequest"
            else -> when {
                headers["upgrade"]?.contains("websocket", ignoreCase = true) == true ->
                    "websocket"
                headers["accept"]?.contains("text/html") == true -> "document"
                headers["accept"]?.contains("image/") == true -> "image"
                headers["accept"]?.contains("text/css") == true -> "stylesheet"
                else -> null
            }
        }
}

/**
 * Bounded reader for the first HTTP request head.
 *
 * Reads line by line, at most [DEFAULT_MAX_BYTES] in total, and always
 * returns every byte it consumed in [Result.raw] so the caller can forward
 * them verbatim when the request is allowed — nothing is lost or reordered
 * even for non-HTTP payloads, oversized heads, or a client that connects
 * and sends nothing (preconnect). The first line is validated as soon as it
 * arrives, so binary protocols over TLS (MQTT, gRPC without ALPN control,
 * ...) are detected after one line instead of after a full buffer/timeout.
 */
object HttpHeadParser {

    data class Result(
        /** Parsed head, or null if the stream is not an HTTP/1.x request. */
        val head: HttpRequestHead?,
        /** All bytes consumed from the stream, in order. */
        val raw: ByteArray,
        /** True only when a complete head (terminating empty line) was read. */
        val complete: Boolean,
        /** True when a socket timeout ended the read (raw may be empty). */
        val timedOut: Boolean = false,
    )

    const val DEFAULT_MAX_BYTES = 16 * 1024

    private val METHOD_TOKEN = Regex("[!#\$%&'*+\\-.^_`|~0-9A-Za-z]+")

    /**
     * Reads one request head from [input]. A [SocketTimeoutException] from
     * the underlying socket is treated as "no (complete) head yet" and
     * returns the partial bytes instead of throwing, so the caller can fall
     * back to plain relaying. Other [IOException]s propagate.
     */
    fun readHead(input: InputStream, maxBytes: Int = DEFAULT_MAX_BYTES): Result {
        val raw = ByteArrayOutputStream()
        val reader = LineReader(input, raw, maxBytes)

        val requestLine = reader.readLine()
            ?: return Result(null, raw.toByteArray(), complete = false, timedOut = reader.timedOut)
        val head = parseRequestLine(requestLine)
            ?: return Result(null, raw.toByteArray(), complete = false)

        var host: String? = null
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = reader.readLine()
                ?: return Result(null, raw.toByteArray(), complete = false, timedOut = reader.timedOut)
            if (line.isEmpty()) break
            if (line[0] == ' ' || line[0] == '\t') continue // folded header; ignore
            val colon = line.indexOf(':')
            if (colon <= 0) return Result(null, raw.toByteArray(), complete = false)
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            if (name !in headers) headers[name] = value
            if (name == "host" && host == null) {
                host = value.ifEmpty { null }
            }
        }
        return Result(
            head.copy(host = host ?: head.host, headers = headers),
            raw.toByteArray(),
            complete = true,
        )
    }

    private fun parseRequestLine(line: String): HttpRequestHead? {
        val parts = line.split(' ')
        if (parts.size != 3) return null
        val (method, target, version) = parts
        if (!METHOD_TOKEN.matches(method)) return null
        if (target.isEmpty()) return null
        // HTTP/2 prior-knowledge preface ("PRI * HTTP/2.0") and anything
        // else that is not HTTP/1.x is not inspectable here; the caller
        // relays it raw (SNI-level blocking still applies).
        if (version != "HTTP/1.1" && version != "HTTP/1.0") return null

        var host: String? = null
        var path = target
        val schemeEnd = target.indexOf("://")
        if (schemeEnd > 0) {
            // Absolute-form: scheme://[userinfo@]authority/path?query
            val rest = target.substring(schemeEnd + 3)
            val slash = rest.indexOf('/')
            val authority = if (slash >= 0) rest.substring(0, slash) else rest
            path = if (slash >= 0) rest.substring(slash) else "/"
            host = authority.substringAfterLast('@').ifEmpty { null }
        }
        path = path.substringBefore('?').ifEmpty { "/" }
        return HttpRequestHead(method, target, path, host, version)
    }

    /**
     * Byte-at-a-time line reader over an already-buffered stream. Every
     * byte read is appended to [raw]; returns null on EOF, timeout, or when
     * [maxBytes] would be exceeded (raw then holds exactly the bytes
     * consumed, so relaying raw + the rest of the stream is lossless).
     */
    /** One raw line (without CRLF), or null on EOF/timeout/oversize. */
    fun readRawLine(input: InputStream, maxBytes: Int = 8192): String? {
        val raw = ByteArrayOutputStream()
        return LineReader(input, raw, maxBytes).readLine()
    }

    data class ResponseHead(
        val status: Int,
        val headers: Map<String, String>,
        val raw: ByteArray,
    )

    /** Reads an HTTP response head; null if not HTTP or incomplete. */
    fun readResponseHead(input: InputStream, maxBytes: Int = DEFAULT_MAX_BYTES): ResponseHead? {
        val raw = ByteArrayOutputStream()
        val reader = LineReader(input, raw, maxBytes)
        val statusLine = reader.readLine() ?: return null
        val parts = statusLine.split(' ', limit = 3)
        if (parts.size < 2 || !parts[0].startsWith("HTTP/")) return null
        val status = parts[1].toIntOrNull() ?: return null
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = reader.readLine() ?: return null
            if (line.isEmpty()) break
            if (line[0] == ' ' || line[0] == '\t') continue
            val colon = line.indexOf(':')
            if (colon <= 0) return null
            val name = line.substring(0, colon).trim().lowercase()
            if (name !in headers) headers[name] = line.substring(colon + 1).trim()
        }
        return ResponseHead(status, headers, raw.toByteArray())
    }

    private class LineReader(
        private val input: InputStream,
        private val raw: ByteArrayOutputStream,
        private val maxBytes: Int,
    ) {
        var timedOut = false
            private set

        fun readLine(): String? {
            val line = ByteArrayOutputStream()
            while (true) {
                if (raw.size() >= maxBytes) return null
                val b = try {
                    input.read()
                } catch (_: SocketTimeoutException) {
                    timedOut = true
                    return null
                }
                if (b < 0) return null
                raw.write(b)
                if (b == '\n'.code) {
                    val bytes = line.toByteArray()
                    val length = if (bytes.isNotEmpty() &&
                        bytes[bytes.size - 1] == '\r'.code.toByte()
                    ) {
                        bytes.size - 1
                    } else {
                        bytes.size
                    }
                    return String(bytes, 0, length, Charsets.ISO_8859_1)
                }
                line.write(b)
            }
        }
    }
}

/**
 * Block decision for an inspected connection. Phase 2 is domain-based,
 * reusing the existing blocklist rules: a connection is blocked if the SNI
 * host is blocked (this preserves Phase 1 SNI blocking for non-HTTP TLS,
 * where [head] is null) or if the HTTP Host header names a blocked domain
 * even though the SNI did not. Path/URL rules arrive with the Phase 3
 * filter engine; [HttpRequestHead.path] is already parsed for it.
 */
object HttpBlockDecision {

    fun isBlocked(
        head: HttpRequestHead?,
        sniHost: String,
        isBlocked: (String) -> Boolean,
    ): Boolean {
        if (isBlocked(sniHost)) return true
        val host = head?.host ?: return false
        return isBlocked(host)
    }

    /** The host to record in stats for a blocked connection (host only). */
    fun blockedHost(
        head: HttpRequestHead?,
        sniHost: String,
        isBlocked: (String) -> Boolean,
    ): String {
        val host = head?.host
        return if (host != null && isBlocked(host) && !isBlocked(sniHost)) {
            host.substringBefore(':').lowercase()
        } else {
            sniHost
        }
    }
}
