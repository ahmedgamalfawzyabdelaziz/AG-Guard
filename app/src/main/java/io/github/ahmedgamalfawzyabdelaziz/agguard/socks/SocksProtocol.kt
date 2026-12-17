package io.github.ahmedgamalfawzyabdelaziz.agguard.socks

import java.net.InetAddress

/**
 * Pure SOCKS5 (RFC 1928) wire-format helpers: request / UDP-header parsing
 * and reply encoding. Kept free of sockets so it is unit-testable on the JVM.
 *
 * Only the subset hev-socks5-tunnel uses is supported: no-auth greeting,
 * CONNECT (0x01) and UDP ASSOCIATE (0x03), address types IPv4 / domain /
 * IPv6. BIND and GSSAPI/username auth are refused, which is correct for a
 * loopback-only server that only our own tunnel talks to.
 */
object SocksProtocol {

    const val VERSION = 0x05
    const val CMD_CONNECT = 0x01
    const val CMD_UDP_ASSOCIATE = 0x03

    const val ATYP_IPV4 = 0x01
    const val ATYP_DOMAIN = 0x03
    const val ATYP_IPV6 = 0x04

    const val REP_SUCCESS = 0x00
    const val REP_GENERAL_FAILURE = 0x01
    const val REP_NOT_ALLOWED = 0x02
    const val REP_NETWORK_UNREACHABLE = 0x03
    const val REP_HOST_UNREACHABLE = 0x04
    const val REP_CONNECTION_REFUSED = 0x05
    const val REP_COMMAND_NOT_SUPPORTED = 0x07
    const val REP_ADDRESS_TYPE_NOT_SUPPORTED = 0x08

    /** A parsed SOCKS5 request header. [host] is a domain or IP literal. */
    data class Request(
        val command: Int,
        val addressType: Int,
        val host: String,
        val port: Int,
        /** Total header size in bytes; payload (if any) starts here. */
        val headerLength: Int,
    ) {
        val isDomain: Boolean get() = addressType == ATYP_DOMAIN
    }

    sealed interface ParseResult {
        data object NeedMore : ParseResult
        data class Invalid(val replyCode: Int) : ParseResult
        data class Ok(val request: Request) : ParseResult
    }

    /**
     * Parses a request starting at [offset] in [buffer] with [length] valid
     * bytes from that offset. Also used for the header of a SOCKS5 UDP
     * datagram after its 3-byte RSV/FRAG prefix (pass offset = 3); UDP
     * headers have no VER/CMD fields, so use [parseUdpHeader] for those.
     */
    fun parseRequest(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset): ParseResult {
        if (length < 4) return ParseResult.NeedMore
        if ((buffer[offset].toInt() and 0xFF) != VERSION) {
            return ParseResult.Invalid(REP_GENERAL_FAILURE)
        }
        val command = buffer[offset + 1].toInt() and 0xFF
        // buffer[offset + 2] is RSV, must be 0x00 per RFC; be lenient.
        val atyp = buffer[offset + 3].toInt() and 0xFF
        return parseAddress(buffer, offset + 4, length - 4, atyp) { host, port, addrLen ->
            Request(command, atyp, host, port, 4 + addrLen)
        }
    }

    /**
     * Parses a SOCKS5 UDP datagram header: RSV(2) FRAG(1) ATYP DST.ADDR
     * DST.PORT, then payload. Fragmented datagrams (FRAG != 0) are refused:
     * hev-socks5-tunnel does not fragment, and reassembly is an abuse vector.
     */
    fun parseUdpHeader(buffer: ByteArray, length: Int = buffer.size): ParseResult {
        if (length < 4) return ParseResult.NeedMore
        val frag = buffer[2].toInt() and 0xFF
        if (frag != 0) return ParseResult.Invalid(REP_GENERAL_FAILURE)
        val atyp = buffer[3].toInt() and 0xFF
        return parseAddress(buffer, 4, length - 4, atyp) { host, port, addrLen ->
            Request(CMD_UDP_ASSOCIATE, atyp, host, port, 4 + addrLen)
        }
    }

    private inline fun parseAddress(
        buffer: ByteArray,
        start: Int,
        available: Int,
        atyp: Int,
        build: (host: String, port: Int, addrLen: Int) -> Request,
    ): ParseResult {
        return when (atyp) {
            ATYP_IPV4 -> {
                if (available < 6) return ParseResult.NeedMore
                val host = (0..3).joinToString(".") { (buffer[start + it].toInt() and 0xFF).toString() }
                ParseResult.Ok(build(host, u16(buffer, start + 4), 6))
            }
            ATYP_IPV6 -> {
                if (available < 18) return ParseResult.NeedMore
                val bytes = buffer.copyOfRange(start, start + 16)
                val host = InetAddress.getByAddress(bytes).hostAddress ?: return ParseResult.Invalid(REP_GENERAL_FAILURE)
                ParseResult.Ok(build(host, u16(buffer, start + 16), 18))
            }
            ATYP_DOMAIN -> {
                if (available < 1) return ParseResult.NeedMore
                val domainLen = buffer[start].toInt() and 0xFF
                if (domainLen == 0) return ParseResult.Invalid(REP_GENERAL_FAILURE)
                if (available < 1 + domainLen + 2) return ParseResult.NeedMore
                val host = String(buffer, start + 1, domainLen, Charsets.US_ASCII).lowercase()
                ParseResult.Ok(build(host, u16(buffer, start + 1 + domainLen), 1 + domainLen + 2))
            }
            else -> ParseResult.Invalid(REP_ADDRESS_TYPE_NOT_SUPPORTED)
        }
    }

    /** Encodes a SOCKS5 reply with the given bound address. */
    fun buildReply(replyCode: Int, boundAddress: InetAddress?, boundPort: Int): ByteArray {
        val addr = boundAddress?.address
        return when {
            addr != null && addr.size == 16 -> {
                val out = ByteArray(4 + 16 + 2)
                out[0] = VERSION.toByte()
                out[1] = replyCode.toByte()
                out[3] = ATYP_IPV6.toByte()
                System.arraycopy(addr, 0, out, 4, 16)
                putU16(out, 20, boundPort)
                out
            }
            else -> {
                val out = ByteArray(4 + 4 + 2)
                out[0] = VERSION.toByte()
                out[1] = replyCode.toByte()
                out[3] = ATYP_IPV4.toByte()
                if (addr != null && addr.size == 4) {
                    System.arraycopy(addr, 0, out, 4, 4)
                }
                putU16(out, 8, boundPort)
                out
            }
        }
    }

    /** Encodes a SOCKS5 UDP header for a reply datagram from [source]. */
    fun buildUdpHeader(source: InetAddress, sourcePort: Int): ByteArray {
        val addr = source.address
        return if (addr.size == 16) {
            val out = ByteArray(4 + 16 + 2)
            out[3] = ATYP_IPV6.toByte()
            System.arraycopy(addr, 0, out, 4, 16)
            putU16(out, 20, sourcePort)
            out
        } else {
            val out = ByteArray(4 + 4 + 2)
            out[3] = ATYP_IPV4.toByte()
            System.arraycopy(addr, 0, out, 4, 4)
            putU16(out, 8, sourcePort)
            out
        }
    }

    private fun u16(b: ByteArray, offset: Int): Int =
        ((b[offset].toInt() and 0xFF) shl 8) or (b[offset + 1].toInt() and 0xFF)

    private fun putU16(b: ByteArray, offset: Int, value: Int) {
        b[offset] = (value shr 8).toByte()
        b[offset + 1] = value.toByte()
    }
}
