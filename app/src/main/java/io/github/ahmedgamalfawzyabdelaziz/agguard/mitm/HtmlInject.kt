package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

/**
 * Pure helpers for scriptlet injection into HTML document responses
 * (v0.5.1). Only used for hosts with scriptlet rules; every other
 * response is relayed byte-for-byte as before. Fail-open: any shape
 * we do not understand is forwarded untouched by the caller.
 */
internal object HtmlInject {

    /**
     * Rewrites Accept-Encoding to identity so the HTML arrives
     * uncompressed and injectable. Only the header line changes;
     * everything else is byte-identical.
     */
    fun identityEncoding(rawHead: ByteArray): ByteArray {
        val text = String(rawHead, Charsets.ISO_8859_1)
        val lines = text.split("\r\n")
        val out = lines.map { line ->
            if (line.startsWith("accept-encoding:", ignoreCase = true)) {
                "Accept-Encoding: identity"
            } else {
                line
            }
        }
        return out.joinToString("\r\n").toByteArray(Charsets.ISO_8859_1)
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
     * chunked framing, and Content-Security-Policy removed (it would
     * block the injected inline script; this only happens on hosts
     * with scriptlet rules, same trade-off AdGuard makes). ETag is
     * dropped because the body changed.
     */
    fun responseHead(rawHead: ByteArray, bodyLength: Int, dropCsp: Boolean = true): ByteArray {
        val text = String(rawHead, Charsets.ISO_8859_1)
        val kept = text.split("\r\n").filter { line ->
            val name = line.substringBefore(':').trim().lowercase()
            name !in setOf(
                "content-length", "transfer-encoding",
                "content-encoding", "etag", "alt-svc", "cache-control",
            ) && !(dropCsp && name == "content-security-policy")
        }
        // kept ends with two empty strings (head terminator); rebuild.
        val head = kept.dropLastWhile { it.isEmpty() }
        return (head + "Content-Length: $bodyLength" + "Cache-Control: no-store" + "" + "")
            .joinToString("\r\n").toByteArray(Charsets.ISO_8859_1)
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
