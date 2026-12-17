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
    fun `accept encoding rewritten to identity only`() {
        val head = "GET /v/x HTTP/1.1\r\nHost: video-host.example\r\n" +
            "Accept-Encoding: gzip, deflate, br\r\nAccept: text/html\r\n\r\n"
        val out = String(
            HtmlInject.identityEncoding(head.toByteArray(Charsets.ISO_8859_1)),
            Charsets.ISO_8859_1,
        )
        assertTrue(out.contains("Accept-Encoding: identity"))
        assertTrue(out.contains("Host: video-host.example"))
        assertFalse(out.contains("gzip"))
    }

    @Test
    fun `response head drops csp and framing, sets length`() {
        val head = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n" +
            "Transfer-Encoding: chunked\r\n" +
            "Content-Security-Policy: script-src 'self'\r\n" +
            "ETag: \"abc\"\r\n\r\n"
        val out = String(
            HtmlInject.responseHead(head.toByteArray(Charsets.ISO_8859_1), 1234),
            Charsets.ISO_8859_1,
        )
        assertTrue(out.contains("Content-Length: 1234"))
        assertTrue(out.contains("Cache-Control: no-store"))
        assertTrue(out.contains("Content-Type: text/html"))
        assertFalse(out.contains("chunked"))
        assertFalse(out.contains("Content-Security-Policy"))
        assertFalse(out.contains("ETag"))
        assertTrue(out.endsWith("\r\n\r\n"))
        assertEquals(4, out.split("\r\n").count { it.isNotEmpty() })
    }
}
