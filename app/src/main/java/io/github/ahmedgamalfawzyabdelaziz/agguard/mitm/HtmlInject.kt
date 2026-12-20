package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

import java.security.SecureRandom

/**
 * Pure helpers for scriptlet injection into HTML document responses
 * (v0.5.1). Only used for hosts with scriptlet rules; every other
 * response is relayed byte-for-byte as before. Fail-open: any shape
 * we do not understand is forwarded untouched by the caller.
 */
internal object HtmlInject {

    /** Fresh per-response CSP nonce (hex; valid nonce-source value). */
    fun newNonce(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Tags the injected <script>/<style> blocks with [nonce]. */
    fun withNonce(script: String, nonce: String): String =
        script.replace("<script>", "<script nonce=\"$nonce\">")
            .replace("<style>", "<style nonce=\"$nonce\">")

    /**
     * Rewrites Accept-Encoding to gzip/identity: HTML stays compressed
     * on the wire (identity-only documents were a real speed cost) and
     * [decodeBody] makes it injectable locally. Brotli/zstd are dropped
     * because we cannot decode them.
     */
    fun injectableEncoding(rawHead: ByteArray): ByteArray {
        val text = String(rawHead, Charsets.ISO_8859_1)
        val lines = text.split("\r\n")
        val out = lines.map { line ->
            if (line.startsWith("accept-encoding:", ignoreCase = true)) {
                "Accept-Encoding: gzip, identity"
            } else {
                line
            }
        }
        return out.joinToString("\r\n").toByteArray(Charsets.ISO_8859_1)
    }

    /** Decodes identity/gzip bodies up to [maxBytes]; null otherwise. */
    fun decodeBody(body: ByteArray, encoding: String?, maxBytes: Int): ByteArray? {
        return when (encoding?.lowercase()) {
            null, "identity" -> body.takeIf { it.size <= maxBytes }
            "gzip" -> runCatching {
                val out = java.io.ByteArrayOutputStream()
                java.util.zip.GZIPInputStream(
                    java.io.ByteArrayInputStream(body),
                ).use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (out.size() + read > maxBytes) return null
                        out.write(buffer, 0, read)
                    }
                }
                out.toByteArray()
            }.getOrNull()
            else -> null
        }
    }

    /**
     * Inserts [script] as the first thing in <head> (scriptlets must
     * run before page scripts), falling back to before </head>, then
     * to prepending. Returns null if the body does not look like HTML.
     */
    fun inject(body: ByteArray, script: String): ByteArray? {
        // HTML is text; decode as ISO-8859-1 so bytes round-trip 1:1
        // regardless of the page charset (script is pure ASCII).
        val html = String(body, Charsets.ISO_8859_1)
        val lower = html.lowercase()
        if (!lower.contains("<html") && !lower.contains("<head") &&
            !lower.contains("<!doctype")
        ) {
            return null
        }
        val headOpen = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)
        val insertAt = when {
            headOpen != null -> headOpen.range.last + 1
            lower.contains("</head>") -> lower.indexOf("</head>")
            else -> 0
        }
        val out = html.substring(0, insertAt) + script + html.substring(insertAt)
        return out.toByteArray(Charsets.ISO_8859_1)
    }

    /**
     * Response head for an injected body: new Content-Length, no
     * chunked framing. ETag is dropped because the body changed.
     *
     * Content-Security-Policy is preserved (v0.9.0): instead of
     * dropping the whole header, [cspNonce] is added to the script/
     * style directives so only our injected blocks are newly allowed
     * and every other restriction the site set stays in force.
     * A null nonce (nothing injected) leaves CSP untouched.
     */
    fun responseHead(rawHead: ByteArray, bodyLength: Int, cspNonce: String? = null): ByteArray {
        val text = String(rawHead, Charsets.ISO_8859_1)
        val kept = text.split("\r\n").filter { line ->
            val name = line.substringBefore(':').trim().lowercase()
            name !in setOf(
                "content-length", "transfer-encoding",
                "content-encoding", "etag", "alt-svc", "cache-control",
            )
        }.map { line ->
            val name = line.substringBefore(':').trim().lowercase()
            if (cspNonce != null && name == "content-security-policy") {
                "Content-Security-Policy: " +
                    rewriteCsp(line.substringAfter(':'), cspNonce)
            } else {
                line
            }
        }
        // kept ends with two empty strings (head terminator); rebuild.
        val head = kept.dropLastWhile { it.isEmpty() }
        return (head + "Content-Length: $bodyLength" + "Cache-Control: no-store" + "" + "")
            .joinToString("\r\n").toByteArray(Charsets.ISO_8859_1)
    }

    /**
     * Adds 'nonce-…' to the directives that would otherwise block the
     * injected inline script/style. Directives already allowing
     * 'unsafe-inline' are left alone (adding a nonce would make
     * browsers ignore 'unsafe-inline' and could break the page).
     * When only default-src restricts scripts/styles, a specific
     * directive is derived from it plus the nonce, so the site's
     * other default restrictions still apply to our blocks' peers.
     */
    internal fun rewriteCsp(policy: String, nonce: String): String {
        val directives = policy.split(';').map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { directive ->
                val tokens = directive.split(Regex("\\s+"))
                tokens.first().lowercase() to tokens.drop(1)
            }
        val byName = directives.toMap()
        fun allowsInline(name: String): Boolean =
            byName[name]?.any { it.equals("'unsafe-inline'", ignoreCase = true) } == true
        fun restricted(name: String): Boolean =
            (name in byName || "default-src" in byName) &&
                !allowsInline(name) && !allowsInline("default-src")
        val nonceSource = "'nonce-$nonce'"
        val out = directives.map { (name, sources) ->
            val needsNonce = name in setOf(
                "script-src", "script-src-elem", "style-src", "style-src-elem",
            ) && !sources.any {
                it.equals("'unsafe-inline'", ignoreCase = true) ||
                    it.equals(nonceSource, ignoreCase = true)
            }
            if (needsNonce) (listOf(name) + sources + nonceSource).joinToString(" ")
            else (listOf(name) + sources).joinToString(" ")
        }.toMutableList()
        // No specific directive but default-src restricts: derive one
        // from default-src so external resources keep the site's rules.
        for (name in listOf("script-src", "style-src")) {
            if (name !in byName && "$name-elem" !in byName && restricted(name)) {
                out += (listOf(name) + byName.getValue("default-src") + nonceSource)
                    .joinToString(" ")
            }
        }
        return out.joinToString("; ")
    }

    /** Removes Alt-Svc so the browser never learns a QUIC endpoint. */
    fun stripAltSvc(rawHead: ByteArray): ByteArray {
        val text = String(rawHead, Charsets.ISO_8859_1)
        if (!text.contains("alt-svc:", ignoreCase = true)) return rawHead
        return text.split("\r\n").filter { line ->
            !line.startsWith("alt-svc:", ignoreCase = true)
        }.joinToString("\r\n").toByteArray(Charsets.ISO_8859_1)
    }
}
