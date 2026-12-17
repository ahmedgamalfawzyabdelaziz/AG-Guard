package io.github.ahmedgamalfawzyabdelaziz.agguard.tls

/**
 * TLS ClientHello SNI extraction for Phase 1 IP-destination filtering.
 *
 * When a TCP connection goes to a bare IP on port 443 (the domain was
 * resolved outside our DNS, e.g. via DoH or a cached answer), the only
 * plaintext hostname available is the SNI in the ClientHello. This parser
 * reads just enough of the handshake to find it. It never decrypts anything
 * and never modifies the bytes: the caller forwards the buffered prefix
 * verbatim if the connection is allowed.
 *
 * The parser is incremental-friendly: feed it the bytes accumulated so far
 * and it answers [Result.NeedMore] until the ClientHello is complete, the
 * stream proves not to be TLS, or the hello completes without SNI.
 * ClientHellos fragmented across TCP segments and across TLS records are
 * both handled. Encrypted Client Hello (ECH) hides SNI by design; such
 * connections simply yield [Result.NoSni] and are allowed in Phase 1.
 */
object TlsSni {

    sealed interface Result {
        /** More bytes are needed before a decision can be made. */
        data object NeedMore : Result

        /** The stream is not a TLS ClientHello (or is malformed). */
        data object NotTls : Result

        /**
         * A complete ClientHello with no usable SNI hostname. [hasEch] is
         * true when an Encrypted Client Hello extension is present: the
         * real SNI is encrypted, so MITM inspection must not be attempted
         * (the presented certificate could never match the inner name).
         */
        data class NoSni(val hasEch: Boolean = false) : Result

        /** SNI hostname found (lower-cased, no trailing dot). See [NoSni.hasEch]. */
        data class Sni(val host: String, val hasEch: Boolean = false) : Result
    }

    private const val RECORD_HANDSHAKE = 0x16
    private const val HANDSHAKE_CLIENT_HELLO = 0x01
    private const val EXTENSION_SERVER_NAME = 0
    private const val EXTENSION_ENCRYPTED_CLIENT_HELLO = 0xFE0D
    private const val MAX_RECORD_PAYLOAD = 18432 // RFC 8446 TLSCiphertext bound
    private const val MAX_HANDSHAKE = 65536

    fun parse(buffer: ByteArray, length: Int = buffer.size): Result {
        if (length <= 0) return Result.NeedMore
        if ((buffer[0].toInt() and 0xFF) != RECORD_HANDSHAKE) return Result.NotTls

        // Reassemble the handshake message across TLS records.
        var handshake: ByteArray? = null
        var handshakeNeeded = -1
        var filled = 0
        var pos = 0
        while (true) {
            if (length - pos < 5) return Result.NeedMore
            if ((buffer[pos].toInt() and 0xFF) != RECORD_HANDSHAKE) return Result.NotTls
            // Record version must be TLS 1.0-1.2 style 0x03xx.
            if ((buffer[pos + 1].toInt() and 0xFF) != 0x03) return Result.NotTls
            val recordLen = u16(buffer, pos + 3)
            if (recordLen == 0 || recordLen > MAX_RECORD_PAYLOAD) return Result.NotTls
            val recordStart = pos + 5
            val available = minOf(recordLen, length - recordStart)
            if (available <= 0) return Result.NeedMore

            if (handshake == null) {
                // First record must start the ClientHello.
                if ((buffer[recordStart].toInt() and 0xFF) != HANDSHAKE_CLIENT_HELLO) {
                    return Result.NotTls
                }
                if (available < 4) return Result.NeedMore
                val helloLen = u24(buffer, recordStart + 1)
                if (helloLen <= 0 || helloLen > MAX_HANDSHAKE) return Result.NotTls
                handshakeNeeded = 4 + helloLen
                handshake = ByteArray(handshakeNeeded)
            }
            val hs = handshake
            val toCopy = minOf(available, handshakeNeeded - filled)
            System.arraycopy(buffer, recordStart, hs, filled, toCopy)
            filled += toCopy
            if (filled >= handshakeNeeded) break
            if (available < recordLen) return Result.NeedMore // record incomplete
            pos = recordStart + recordLen
            if (pos >= length) return Result.NeedMore
        }
        return parseClientHello(handshake!!)
    }

    private fun parseClientHello(hs: ByteArray): Result {
        // hs: type(1) len(3) version(2) random(32) session_id<1+..>
        //     cipher_suites<2+..> compression<1+..> extensions<2+..>
        var pos = 4
        if (hs.size < pos + 2 + 32 + 1) return Result.NotTls
        pos += 2 + 32
        val sessionLen = hs[pos].toInt() and 0xFF
        pos += 1 + sessionLen
        if (pos + 2 > hs.size) return Result.NotTls
        val cipherLen = u16(hs, pos)
        pos += 2 + cipherLen
        if (pos + 1 > hs.size) return Result.NotTls
        val compressionLen = hs[pos].toInt() and 0xFF
        pos += 1 + compressionLen
        if (pos == hs.size) return Result.NoSni() // TLS 1.2 hello without extensions
        if (pos + 2 > hs.size) return Result.NotTls
        val extensionsLen = u16(hs, pos)
        pos += 2
        val extensionsEnd = minOf(hs.size, pos + extensionsLen)
        var sniHost: String? = null
        var hasEch = false
        while (pos + 4 <= extensionsEnd) {
            val type = u16(hs, pos)
            val len = u16(hs, pos + 2)
            pos += 4
            if (pos + len > extensionsEnd) return Result.NotTls
            when (type) {
                // Scan all extensions even after finding SNI: an ECH
                // extension later in the list changes what the caller may
                // do with this connection (no MITM).
                EXTENSION_SERVER_NAME -> sniHost = parseServerName(hs, pos, len)
                EXTENSION_ENCRYPTED_CLIENT_HELLO -> hasEch = true
            }
            pos += len
        }
        return if (sniHost != null) {
            Result.Sni(sniHost, hasEch)
        } else {
            Result.NoSni(hasEch)
        }
    }

    /** Returns the SNI hostname, or null if absent/malformed. */
    private fun parseServerName(hs: ByteArray, start: Int, length: Int): String? {
        // server_name_list<2> then entries: name_type(1) host_name<2+..>
        var pos = start
        val end = start + length
        if (pos + 2 > end) return null
        val listLen = u16(hs, pos)
        pos += 2
        val listEnd = minOf(end, pos + listLen)
        while (pos + 3 <= listEnd) {
            val nameType = hs[pos].toInt() and 0xFF
            val nameLen = u16(hs, pos + 1)
            pos += 3
            if (pos + nameLen > listEnd) return null
            if (nameType == 0 && nameLen > 0) {
                val host = String(hs, pos, nameLen, Charsets.US_ASCII)
                    .lowercase()
                    .removeSuffix(".")
                // SNI must be a DNS name, not an IP literal (RFC 6066).
                return if (host.all { it.isLetterOrDigit() || it == '-' || it == '.' }) {
                    host
                } else {
                    null
                }
            }
            pos += nameLen
        }
        return null
    }

    private fun u16(b: ByteArray, offset: Int): Int =
        ((b[offset].toInt() and 0xFF) shl 8) or (b[offset + 1].toInt() and 0xFF)

    private fun u24(b: ByteArray, offset: Int): Int =
        ((b[offset].toInt() and 0xFF) shl 16) or
            ((b[offset + 1].toInt() and 0xFF) shl 8) or
            (b[offset + 2].toInt() and 0xFF)
}
