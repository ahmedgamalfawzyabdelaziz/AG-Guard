package io.github.ahmedgamalfawzyabdelaziz.agguard.dns

/**
 * Minimal DNS wire-format helpers for Phase 1 interception.
 *
 * Only what the blocker needs: read the QNAME of the first question in a
 * query, and synthesize an NXDOMAIN response for blocked names.
 *
 * Why NXDOMAIN instead of answering 0.0.0.0: NXDOMAIN tells the resolver
 * "this name does not exist", so apps fail fast and cache the negative
 * answer briefly. A 0.0.0.0 answer can make some apps retry against the
 * null address or treat it as a real (broken) endpoint. Both are used by
 * real blockers; NXDOMAIN is the cleaner failure mode for a DNS-level
 * blocker. (Phase 3 may revisit this per-list.)
 */
object Dns {

    /** Parsed view of a DNS query header + first question. */
    data class Query(
        val id: Int,
        val qname: String,
        val qtype: Int,
        val qclass: Int,
        /** Offset just past the first question section. */
        val questionEnd: Int,
    )

    /**
     * Parses [packet] (length [length]) as a DNS query. Returns null for
     * anything malformed, truncated, a response (QR=1), or with no question.
     * Compression pointers in the QNAME are rejected: they are not legal in
     * a query question section and accepting them invites parser abuse.
     */
    fun parseQuery(packet: ByteArray, length: Int = packet.size): Query? =
        parseQuestion(packet, length, expectResponse = false)

    /**
     * True only for a genuine response to [queryPacket]: QR=1, same
     * transaction ID, and the question section echoed (name compared
     * case-insensitively, same QTYPE/QCLASS). Anything else — a
     * spoofed or stray datagram racing the real resolver — is
     * dropped by the caller instead of being relayed to the app.
     */
    fun isValidResponse(
        queryPacket: ByteArray,
        response: ByteArray,
        responseLength: Int = response.size,
    ): Boolean {
        val query = parseQuery(queryPacket) ?: return false
        val answer = parseQuestion(response, responseLength, expectResponse = true)
            ?: return false
        return answer.id == query.id && answer.qname == query.qname &&
            answer.qtype == query.qtype && answer.qclass == query.qclass
    }

    data class ResponseInfo(
        val rcode: Int,
        val truncated: Boolean,
        val minTtlSeconds: Long?,
        val aRecords: List<String>,
    )

    /** RCODE/TC plus A-record answers and their minimum TTL, if parseable. */
    fun responseInfo(packet: ByteArray, length: Int = packet.size): ResponseInfo? {
        val question = parseQuestion(packet, length, expectResponse = true)
            ?: return null
        val flags = u16(packet, 2)
        val anCount = u16(packet, 6)
        var pos = question.questionEnd
        var minTtl: Long? = null
        val addresses = ArrayList<String>()
        repeat(anCount) {
            pos = skipName(packet, pos, length) ?: return@repeat
            if (pos + 10 > length) return@repeat
            val type = u16(packet, pos)
            val ttl = ((packet[pos + 4].toLong() and 0xFF) shl 24) or
                ((packet[pos + 5].toLong() and 0xFF) shl 16) or
                ((packet[pos + 6].toLong() and 0xFF) shl 8) or
                (packet[pos + 7].toLong() and 0xFF)
            val rdLength = u16(packet, pos + 8)
            val rdata = pos + 10
            if (rdata + rdLength > length) return@repeat
            if (type == 1 && rdLength == 4) {
                addresses += (0..3).joinToString(".") {
                    (packet[rdata + it].toInt() and 0xFF).toString()
                }
                minTtl = minOf(minTtl ?: ttl, ttl)
            }
            pos = rdata + rdLength
        }
        return ResponseInfo(
            rcode = flags and 0x000F,
            truncated = flags and 0x0200 != 0,
            minTtlSeconds = minTtl,
            aRecords = addresses,
        )
    }

    private fun skipName(packet: ByteArray, start: Int, length: Int): Int? {
        var pos = start
        var jumps = 0
        while (true) {
            if (pos >= length) return null
            val len = packet[pos].toInt() and 0xFF
            when {
                len == 0 -> return pos + 1
                len and 0xC0 == 0xC0 -> return if (pos + 1 < length) pos + 2 else null
                len and 0xC0 != 0 -> return null
                else -> {
                    pos += 1 + len
                    if (++jumps > 127) return null
                }
            }
        }
    }

    private fun parseQuestion(
        packet: ByteArray,
        length: Int,
        expectResponse: Boolean,
    ): Query? {
        if (length < 12 || length > packet.size) return null
        val flags = u16(packet, 2)
        // QR bit must match the expected direction.
        if ((flags and 0x8000 != 0) != expectResponse) return null
        val qdCount = u16(packet, 4)
        if (qdCount < 1) return null

        var pos = 12
        val labels = ArrayList<String>()
        while (true) {
            if (pos >= length) return null
            val labelLen = packet[pos].toInt() and 0xFF
            pos++
            if (labelLen == 0) break
            if (labelLen and 0xC0 != 0) return null // pointer / reserved bits
            if (pos + labelLen > length) return null
            // DNS labels are bytes; decode as ASCII, rejecting non-printables
            // rather than guessing an encoding.
            val label = StringBuilder(labelLen)
            for (i in pos until pos + labelLen) {
                val b = packet[i].toInt() and 0xFF
                if (b < 0x21 || b > 0x7E) return null
                label.append(b.toChar())
            }
            labels += label.toString()
            pos += labelLen
            if (labels.size > 127) return null
        }
        if (labels.isEmpty()) return null
        if (pos + 4 > length) return null
        val qtype = u16(packet, pos)
        val qclass = u16(packet, pos + 2)
        return Query(
            id = u16(packet, 0),
            qname = labels.joinToString(".").lowercase(),
            qtype = qtype,
            qclass = qclass,
            questionEnd = pos + 4,
        )
    }

    /**
     * Builds an NXDOMAIN response echoing the query's ID and question
     * section verbatim, with RA=1 and no answer/authority/additional records.
     * Returns null if [queryPacket] is not a parseable query.
     */
    fun buildNxDomain(queryPacket: ByteArray, length: Int = queryPacket.size): ByteArray? {
        val query = parseQuery(queryPacket, length) ?: return null
        val out = ByteArray(query.questionEnd)
        // Header: copy ID, set QR=1, opcode copied, AA=0, TC=0, RD copied,
        // RA=1, RCODE=3 (NXDOMAIN).
        out[0] = queryPacket[0]
        out[1] = queryPacket[1]
        val queryFlags = u16(queryPacket, 2)
        val flags = 0x8000 or (queryFlags and 0x7800) or (queryFlags and 0x0100) or 0x0080 or 3
        out[2] = (flags shr 8).toByte()
        out[3] = flags.toByte()
        putU16(out, 4, 1) // QDCOUNT
        putU16(out, 6, 0) // ANCOUNT
        putU16(out, 8, 0) // NSCOUNT
        putU16(out, 10, 0) // ARCOUNT (EDNS OPT from the query is dropped)
        // Question section verbatim.
        System.arraycopy(queryPacket, 12, out, 12, query.questionEnd - 12)
        return out
    }

    /** QTYPE for AAAA (IPv6 address) queries. */
    const val QTYPE_AAAA = 28

    /** QTYPE HTTPS (65) / SVCB (64): carry ipv6hint; suppressed IPv4-only. */
    const val QTYPE_HTTPS = 65
    const val QTYPE_SVCB = 64

    /**
     * Builds a NODATA response (NOERROR, zero answers) echoing the query.
     * Used to suppress AAAA answers when the underlying network has no
     * usable IPv6: resolvers accept NODATA and apps use IPv4 immediately,
     * instead of attempting IPv6 connects that stall until timeout
     * (seen on device: ENETUNREACH after 10s per attempt).
     */
    fun buildNoData(queryPacket: ByteArray, length: Int = queryPacket.size): ByteArray? {
        val query = parseQuery(queryPacket, length) ?: return null
        val out = ByteArray(query.questionEnd)
        out[0] = queryPacket[0]
        out[1] = queryPacket[1]
        val queryFlags = u16(queryPacket, 2)
        // QR=1, opcode/RD copied, RA=1, RCODE=0 (NOERROR, no answers).
        val flags = 0x8000 or (queryFlags and 0x7800) or (queryFlags and 0x0100) or 0x0080
        out[2] = (flags shr 8).toByte()
        out[3] = flags.toByte()
        putU16(out, 4, 1) // QDCOUNT
        putU16(out, 6, 0) // ANCOUNT
        putU16(out, 8, 0) // NSCOUNT
        putU16(out, 10, 0) // ARCOUNT
        System.arraycopy(queryPacket, 12, out, 12, query.questionEnd - 12)
        return out
    }

    private fun u16(packet: ByteArray, offset: Int): Int =
        ((packet[offset].toInt() and 0xFF) shl 8) or (packet[offset + 1].toInt() and 0xFF)

    private fun putU16(packet: ByteArray, offset: Int, value: Int) {
        packet[offset] = (value shr 8).toByte()
        packet[offset + 1] = value.toByte()
    }
}
