package io.github.ahmedgamalfawzyabdelaziz.agguard.dns

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class DnsTest {

    /** Builds a real DNS query packet for [qname] type A, RD set, with an EDNS OPT record. */
    private fun buildQuery(qname: String, id: Int = 0x1234): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id shr 8); out.write(id and 0xFF)
        out.write(0x01); out.write(0x00) // RD
        out.write(0); out.write(1) // QDCOUNT
        out.write(0); out.write(0) // ANCOUNT
        out.write(0); out.write(0) // NSCOUNT
        out.write(0); out.write(1) // ARCOUNT (EDNS)
        for (label in qname.split(".")) {
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        out.write(0); out.write(1) // QTYPE A
        out.write(0); out.write(1) // QCLASS IN
        // EDNS OPT: root name, type 41, UDP size 1232, TTL 0, RDLEN 0
        out.write(0)
        out.write(0); out.write(41)
        out.write(0x04); out.write(0xD0)
        out.write(0); out.write(0); out.write(0); out.write(0)
        out.write(0); out.write(0)
        return out.toByteArray()
    }

    @Test
    fun `parses qname qtype and id`() {
        val query = Dns.parseQuery(buildQuery("Ads.DoubleClick.NET"))
        assertNotNull(query)
        assertEquals("ads.doubleclick.net", query!!.qname)
        assertEquals(1, query.qtype)
        assertEquals(0x1234, query.id)
    }

    @Test
    fun `nxdomain echoes id and question and sets rcode 3`() {
        val packet = buildQuery("doubleclick.net", id = 0xBEEF)
        val response = Dns.buildNxDomain(packet)
        assertNotNull(response)
        response!!
        assertEquals(0xBE, response[0].toInt() and 0xFF)
        assertEquals(0xEF, response[1].toInt() and 0xFF)
        val flags = ((response[2].toInt() and 0xFF) shl 8) or (response[3].toInt() and 0xFF)
        assertEquals(0x8000, flags and 0x8000) // QR
        assertEquals(3, flags and 0x000F) // RCODE NXDOMAIN
        assertEquals(1, ((response[4].toInt() and 0xFF) shl 8) or (response[5].toInt() and 0xFF))
        assertEquals(0, ((response[6].toInt() and 0xFF) shl 8) or (response[7].toInt() and 0xFF))
        // Question section identical, EDNS additional dropped.
        val question = Dns.parseQuery(packet)!!
        assertEquals(question.questionEnd, response.size)
        assertEquals(
            packet.copyOfRange(12, question.questionEnd).toList(),
            response.copyOfRange(12, response.size).toList(),
        )
    }

    @Test
    fun `builds nodata response for aaaa suppression`() {
        val packet = buildQuery("example.com")
        // Rewrite QTYPE A -> AAAA in the question section.
        val query = Dns.parseQuery(packet)!!
        packet[query.questionEnd - 3] = Dns.QTYPE_AAAA.toByte()
        assertEquals(Dns.QTYPE_AAAA, Dns.parseQuery(packet)!!.qtype)

        val response = Dns.buildNoData(packet)
        assertNotNull(response)
        response!!
        val flags = ((response[2].toInt() and 0xFF) shl 8) or (response[3].toInt() and 0xFF)
        assertEquals(0x8000, flags and 0x8000) // QR
        assertEquals(0, flags and 0x000F) // RCODE NOERROR (NODATA, not NXDOMAIN)
        assertEquals(0, ((response[6].toInt() and 0xFF) shl 8) or (response[7].toInt() and 0xFF))
        assertEquals(query.questionEnd, response.size)
        assertNull(Dns.buildNoData(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `rejects responses truncated and pointer qnames`() {
        val packet = buildQuery("example.com")
        val response = packet.copyOf()
        response[2] = 0x81.toByte() // QR=1
        assertNull(Dns.parseQuery(response))
        assertNull(Dns.parseQuery(packet.copyOf(10)))
        assertNull(Dns.parseQuery(packet.copyOf(16)))
        val pointer = packet.copyOf()
        pointer[12] = 0xC0.toByte()
        pointer[13] = 0x0C
        assertNull(Dns.parseQuery(pointer))
        assertNull(Dns.buildNxDomain(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `response validation requires qr id and question echo`() {
        val query = buildQuery("example.com", id = 0x4242)
        val good = Dns.buildNxDomain(query)!!
        assertTrue(Dns.isValidResponse(query, good))
        // A query packet is not a response.
        assertFalse(Dns.isValidResponse(query, query))
        // Wrong transaction ID.
        val wrongId = good.copyOf(); wrongId[1] = 0x43
        assertFalse(Dns.isValidResponse(query, wrongId))
        // Question echo for a different name.
        val other = Dns.buildNxDomain(buildQuery("other.example", id = 0x4242))!!
        assertFalse(Dns.isValidResponse(query, other))
        // Truncated / garbage.
        assertFalse(Dns.isValidResponse(query, byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `response info reads rcode tc ttl and a records`() {
        val query = buildQuery("example.com")
        val q = Dns.parseQuery(query)!!
        val out = ByteArrayOutputStream()
        out.write(query.copyOf(q.questionEnd))
        // Patch header: QR+RD+RA, ANCOUNT=1.
        val bytes = out.toByteArray()
        bytes[2] = 0x81.toByte(); bytes[3] = 0x80.toByte()
        bytes[6] = 0; bytes[7] = 1
        val answer = ByteArrayOutputStream()
        answer.write(bytes)
        answer.write(0xC0); answer.write(0x0C) // name pointer
        answer.write(0); answer.write(1) // A
        answer.write(0); answer.write(1) // IN
        answer.write(0); answer.write(0); answer.write(0); answer.write(120)
        answer.write(0); answer.write(4)
        answer.write(byteArrayOf(192.toByte(), 0, 2, 7))
        val info = Dns.responseInfo(answer.toByteArray())!!
        assertEquals(0, info.rcode)
        assertFalse(info.truncated)
        assertEquals(120L, info.minTtlSeconds)
        assertEquals(listOf("192.0.2.7"), info.aRecords)
        val servfail = answer.toByteArray()
        servfail[3] = 0x82.toByte()
        assertEquals(2, Dns.responseInfo(servfail)!!.rcode)
    }

    @Test
    fun `local and private names never count as public`() {
        val local = listOf(
            "router", "nas", "localhost", "printer.local",
            "host.home.arpa", "server.internal", "pc.lan",
            "tv.home", "box.localdomain", "wiki.intranet",
            "mail.corp", "sub.localhost",
            // Reverse lookups for private/reserved addresses.
            "1.0.168.192.in-addr.arpa", "5.0.0.10.in-addr.arpa",
            "9.16.172.in-addr.arpa", "1.0.0.127.in-addr.arpa",
            "4.3.254.169.in-addr.arpa", "1.64.100.in-addr.arpa",
            "7.2.0.192.in-addr.arpa", "1.1.168.192.in-addr.arpa.",
            "b.a.9.8.7.6.5.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.8.b.d.0.1.0.0.2.ip6.arpa",
            "", "a..b",
        )
        for (name in local) {
            assertTrue(name, Dns.isLocalOrPrivateName(name))
        }
    }

    @Test
    fun `ordinary public names stay public`() {
        val public = listOf(
            "youtube.com", "www.youtube.com", "googlevideo.com",
            "r1---sn-abc.googlevideo.com", "example.com",
            "local.example.com", "example.local.com",
            "myhome.com", "home.example.com", "notlocal.net",
            // Reverse lookups for public addresses.
            "8.8.8.8.in-addr.arpa", "1.1.1.1.in-addr.arpa",
            "4.3.2.1.in-addr.arpa", "9.32.172.in-addr.arpa",
        )
        for (name in public) {
            assertFalse(name, Dns.isLocalOrPrivateName(name))
        }
    }
}
