package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlInjectTest {

    @Test
    fun `injects as first head script`() {
        val html = "<!doctype html><html><head><title>x</title>" +
            "<script>page()</script></head><body>hi</body></html>"
        val out = HtmlInject.inject(
            html.toByteArray(Charsets.ISO_8859_1), "<script>guard()</script>",
        )!!
        val text = String(out, Charsets.ISO_8859_1)
        assertTrue(text.indexOf("guard()") < text.indexOf("page()"))
        assertTrue(text.contains("<body>hi</body>"))
    }

    @Test
    fun `non html is untouched`() {
        assertNull(
            HtmlInject.inject(
                "{\"json\":true}".toByteArray(Charsets.ISO_8859_1), "<script>x</script>",
            ),
        )
    }

    @Test
    fun `accept encoding rewritten to gzip or identity`() {
        val head = "GET /v/x HTTP/1.1\r\nHost: video-host.example\r\n" +
            "Accept-Encoding: gzip, deflate, br\r\nAccept: text/html\r\n\r\n"
        val out = String(
            HtmlInject.injectableEncoding(head.toByteArray(Charsets.ISO_8859_1)),
            Charsets.ISO_8859_1,
        )
        assertTrue(out.contains("Accept-Encoding: gzip, identity"))
        assertTrue(out.contains("Host: video-host.example"))
        assertFalse(out.contains("br"))
    }

    @Test
    fun `response head keeps csp with nonce, drops framing, sets length`() {
        val head = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n" +
            "Transfer-Encoding: chunked\r\n" +
            "Content-Security-Policy: script-src 'self'; object-src 'none'\r\n" +
            "ETag: \"abc\"\r\n\r\n"
        val out = String(
            HtmlInject.responseHead(
                head.toByteArray(Charsets.ISO_8859_1), 1234, cspNonce = "abc123",
            ),
            Charsets.ISO_8859_1,
        )
        assertTrue(out.contains("Content-Length: 1234"))
        assertTrue(out.contains("Cache-Control: no-store"))
        assertTrue(out.contains("Content-Type: text/html"))
        assertFalse(out.contains("chunked"))
        // CSP preserved, only the nonce added to script/style rules.
        assertTrue(out.contains(
            "Content-Security-Policy: script-src 'self' 'nonce-abc123'; " +
                "object-src 'none'",
        ))
        assertFalse(out.contains("ETag"))
        assertTrue(out.endsWith("\r\n\r\n"))
    }

    @Test
    fun `csp rewrite derives from default-src and respects unsafe-inline`() {
        // Only default-src: specific directives derived from it.
        val derived = HtmlInject.rewriteCsp("default-src 'self'", "n1")
        assertTrue(derived.contains("default-src 'self'"))
        assertTrue(derived.contains("script-src 'self' 'nonce-n1'"))
        assertTrue(derived.contains("style-src 'self' 'nonce-n1'"))
        // 'unsafe-inline' already allows us; adding a nonce would
        // make browsers ignore it and could break the page.
        val inline = HtmlInject.rewriteCsp(
            "script-src 'unsafe-inline'; style-src 'self'", "n1",
        )
        assertTrue(inline.contains("script-src 'unsafe-inline'"))
        assertFalse(inline.contains("script-src 'unsafe-inline' 'nonce"))
        assertTrue(inline.contains("style-src 'self' 'nonce-n1'"))
        // No script/style restriction at all: policy untouched.
        assertEquals(
            "object-src 'none'",
            HtmlInject.rewriteCsp("object-src 'none'", "n1"),
        )
    }

    @Test
    fun `injected blocks carry the nonce`() {
        val tagged = HtmlInject.withNonce(
            "<script>guard()</script><style>.x{}</style>", "deadbeef",
        )
        assertTrue(tagged.contains("<script nonce=\"deadbeef\">guard()"))
        assertTrue(tagged.contains("<style nonce=\"deadbeef\">.x{}"))
    }

    @Test
    fun `gzip body decodes within cap and rejects oversize`() {
        val plain = "<html><head></head><body>hello</body></html>"
            .toByteArray(Charsets.ISO_8859_1)
        val sink = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(sink).use { it.write(plain) }
        val decoded = HtmlInject.decodeBody(sink.toByteArray(), "gzip", 1024)!!
        assertEquals(plain.toList(), decoded.toList())
        assertNull(HtmlInject.decodeBody(sink.toByteArray(), "gzip", 4))
        assertNull(HtmlInject.decodeBody(plain, "br", 1024))
    }
}
