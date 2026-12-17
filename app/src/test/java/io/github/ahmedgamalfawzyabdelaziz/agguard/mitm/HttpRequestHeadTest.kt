package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.Blocklist
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class HttpRequestHeadTest {

    private fun parse(text: String): HttpHeadParser.Result =
        HttpHeadParser.readHead(ByteArrayInputStream(text.toByteArray(Charsets.US_ASCII)))

    @Test
    fun `parses origin-form request with host header`() {
        val result = parse(
            "GET /ads/banner.js?id=42 HTTP/1.1\r\n" +
                "Host: ads.example.com\r\n" +
                "User-Agent: test\r\n" +
                "\r\n",
        )
        assertTrue(result.complete)
        val head = result.head!!
        assertEquals("GET", head.method)
        assertEquals("/ads/banner.js", head.path)
        assertEquals("ads.example.com", head.host)
        assertEquals("HTTP/1.1", head.version)
    }

    @Test
    fun `raw bytes are exactly what was consumed`() {
        val request = "POST /submit HTTP/1.1\r\nHost: example.com\r\n" +
            "Content-Length: 3\r\n\r\n"
        val stream = ByteArrayInputStream((request + "abc").toByteArray(Charsets.US_ASCII))
        val result = HttpHeadParser.readHead(stream)
        assertArrayEquals(request.toByteArray(Charsets.US_ASCII), result.raw)
        // Body bytes remain in the stream for the relay.
        assertEquals("abc", String(stream.readBytes(), Charsets.US_ASCII))
    }

    @Test
    fun `absolute-form target supplies host and path`() {
        val result = parse("GET http://tracker.example.net:8080/pixel.gif HTTP/1.1\r\n\r\n")
        val head = result.head!!
        assertEquals("tracker.example.net:8080", head.host)
        assertEquals("/pixel.gif", head.path)
    }

    @Test
    fun `host header wins over absolute-form authority`() {
        val result = parse(
            "GET http://a.example.com/ HTTP/1.1\r\nHost: b.example.com\r\n\r\n",
        )
        assertEquals("b.example.com", result.head!!.host)
    }

    @Test
    fun `non-HTTP payload is rejected after first line with raw preserved`() {
        val payload = byteArrayOf(0x10, 0x00, 0x2A, 0x04) +
            "MQTT\r\n".toByteArray(Charsets.US_ASCII) +
            ByteArray(64) { 0x55 }
        val stream = ByteArrayInputStream(payload)
        val result = HttpHeadParser.readHead(stream)
        assertNull(result.head)
        assertFalse(result.complete)
        // raw + remaining stream bytes reconstruct the original payload.
        assertArrayEquals(payload, result.raw + stream.readBytes())
    }

    @Test
    fun `http2 preface is not treated as http1`() {
        val result = parse("PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n")
        assertNull(result.head)
    }

    @Test
    fun `empty stream yields no head and no raw bytes`() {
        val result = parse("")
        assertNull(result.head)
        assertEquals(0, result.raw.size)
    }

    @Test
    fun `oversized head is bounded and lossless`() {
        val bigHeader = "GET / HTTP/1.1\r\nHost: example.com\r\nX-Big: " +
            "a".repeat(64 * 1024) + "\r\n\r\n"
        val bytes = bigHeader.toByteArray(Charsets.US_ASCII)
        val stream = ByteArrayInputStream(bytes)
        val result = HttpHeadParser.readHead(stream)
        assertNull(result.head)
        assertTrue(result.raw.size <= HttpHeadParser.DEFAULT_MAX_BYTES)
        assertArrayEquals(bytes, result.raw + stream.readBytes())
    }

    @Test
    fun `block decision uses SNI host and Host header`() {
        val blocklist = Blocklist.parse(
            listOf("||ads.example.com^", "@@||good.ads.example.com^"),
        )
        val isBlocked = { host: String -> blocklist.isBlocked(host) }

        // SNI blocked, no HTTP head (non-HTTP TLS): still blocked.
        assertTrue(HttpBlockDecision.isBlocked(null, "ads.example.com", isBlocked))
        // SNI clean, Host header blocked.
        val head = parse("GET / HTTP/1.1\r\nHost: ads.example.com\r\n\r\n").head
        assertTrue(HttpBlockDecision.isBlocked(head, "www.example.com", isBlocked))
        assertEquals(
            "ads.example.com",
            HttpBlockDecision.blockedHost(head, "www.example.com", isBlocked),
        )
        // Exception rule wins.
        val goodHead = parse("GET / HTTP/1.1\r\nHost: good.ads.example.com\r\n\r\n").head
        assertFalse(HttpBlockDecision.isBlocked(goodHead, "good.ads.example.com", isBlocked))
        // Both clean.
        val cleanHead = parse("GET / HTTP/1.1\r\nHost: www.example.com\r\n\r\n").head
        assertFalse(HttpBlockDecision.isBlocked(cleanHead, "www.example.com", isBlocked))
    }
}
