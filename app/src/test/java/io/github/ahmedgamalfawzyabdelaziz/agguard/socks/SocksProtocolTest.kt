package io.github.ahmedgamalfawzyabdelaziz.agguard.socks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class SocksProtocolTest {

    @Test
    fun `parses connect domain request`() {
        val domain = "ads.doubleclick.net".toByteArray(Charsets.US_ASCII)
        val packet = byteArrayOf(0x05, 0x01, 0x00, 0x03, domain.size.toByte()) +
            domain + byteArrayOf(0x01, 0xBB.toByte()) // 443
        val result = SocksProtocol.parseRequest(packet)
        assertTrue(result is SocksProtocol.ParseResult.Ok)
        val request = (result as SocksProtocol.ParseResult.Ok).request
        assertEquals(SocksProtocol.CMD_CONNECT, request.command)
        assertEquals("ads.doubleclick.net", request.host)
        assertEquals(443, request.port)
        assertEquals(packet.size, request.headerLength)
        assertTrue(request.isDomain)
    }

    @Test
    fun `parses ipv4 and ipv6 requests`() {
        val v4 = byteArrayOf(0x05, 0x01, 0x00, 0x01, 203.toByte(), 0, 113, 10, 0, 53)
        val r4 = (SocksProtocol.parseRequest(v4) as SocksProtocol.ParseResult.Ok).request
        assertEquals("203.0.113.10", r4.host)
        assertEquals(53, r4.port)

        val addr = InetAddress.getByName("2001:db8::1").address
        val v6 = byteArrayOf(0x05, 0x03, 0x00, 0x04) + addr + byteArrayOf(0x01, 0xBB.toByte())
        val r6 = (SocksProtocol.parseRequest(v6) as SocksProtocol.ParseResult.Ok).request
        assertEquals("2001:db8:0:0:0:0:0:1", r6.host)
        assertEquals(SocksProtocol.CMD_UDP_ASSOCIATE, r6.command)
    }

    @Test
    fun `truncated request needs more and bad atyp is invalid`() {
        assertEquals(
            SocksProtocol.ParseResult.NeedMore,
            SocksProtocol.parseRequest(byteArrayOf(0x05, 0x01)),
        )
        val bad = SocksProtocol.parseRequest(byteArrayOf(0x05, 0x01, 0x00, 0x09, 1, 2, 3))
        assertTrue(bad is SocksProtocol.ParseResult.Invalid)
        assertEquals(
            SocksProtocol.REP_ADDRESS_TYPE_NOT_SUPPORTED,
            (bad as SocksProtocol.ParseResult.Invalid).replyCode,
        )
    }

    @Test
    fun `parses udp header and rejects fragments`() {
        val packet = byteArrayOf(0, 0, 0, 0x01, 198.toByte(), 18, 0, 2, 0, 53) +
            byteArrayOf(0x12, 0x34)
        val result = SocksProtocol.parseUdpHeader(packet)
        assertTrue(result is SocksProtocol.ParseResult.Ok)
        val request = (result as SocksProtocol.ParseResult.Ok).request
        assertEquals("198.18.0.2", request.host)
        assertEquals(53, request.port)
        assertEquals(10, request.headerLength)

        val fragmented = packet.copyOf()
        fragmented[2] = 1
        assertTrue(SocksProtocol.parseUdpHeader(fragmented) is SocksProtocol.ParseResult.Invalid)
    }

    @Test
    fun `reply and udp header encoding round trip`() {
        val reply = SocksProtocol.buildReply(
            SocksProtocol.REP_SUCCESS,
            InetAddress.getByName("127.0.0.1"),
            1080,
        )
        assertEquals(10, reply.size)
        assertEquals(0x05, reply[0].toInt() and 0xFF)
        assertEquals(0x00, reply[1].toInt() and 0xFF)
        assertEquals(1080, ((reply[8].toInt() and 0xFF) shl 8) or (reply[9].toInt() and 0xFF))

        val header = SocksProtocol.buildUdpHeader(InetAddress.getByName("198.18.0.2"), 53)
        val parsed = SocksProtocol.parseUdpHeader(header + byteArrayOf(1, 2, 3))
        assertTrue(parsed is SocksProtocol.ParseResult.Ok)
    }
}
