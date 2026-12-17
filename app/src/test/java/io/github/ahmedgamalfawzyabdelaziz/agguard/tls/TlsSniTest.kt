package io.github.ahmedgamalfawzyabdelaziz.agguard.tls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class TlsSniTest {

    /**
     * Builds a structurally real TLS 1.2/1.3 ClientHello record carrying an
     * SNI extension for [host] (or none when [host] is null), the way a
     * browser's first flight looks on the wire.
     */
    private fun buildClientHello(host: String?, ech: Boolean = false): ByteArray {
        val extensions = ByteArrayOutputStream()
        if (host != null) {
            val hostBytes = host.toByteArray(Charsets.US_ASCII)
            val serverNameList = ByteArrayOutputStream()
            serverNameList.write(0) // name_type host_name
            serverNameList.write(hostBytes.size shr 8)
            serverNameList.write(hostBytes.size and 0xFF)
            serverNameList.write(hostBytes)
            val list = serverNameList.toByteArray()
            extensions.write(0); extensions.write(0) // extension type server_name
            val extLen = list.size + 2
            extensions.write(extLen shr 8); extensions.write(extLen and 0xFF)
            extensions.write(list.size shr 8); extensions.write(list.size and 0xFF)
            extensions.write(list)
        }
        // supported_versions extension (TLS 1.3) after SNI, like real clients.
        extensions.write(0); extensions.write(43)
        extensions.write(0); extensions.write(3)
        extensions.write(2); extensions.write(0x03); extensions.write(0x04)
        if (ech) {
            // encrypted_client_hello extension (0xFE0D) after SNI.
            extensions.write(0xFE); extensions.write(0x0D)
            extensions.write(0); extensions.write(4)
            extensions.write(byteArrayOf(0, 1, 2, 3))
        }
        val extBytes = extensions.toByteArray()

        val hello = ByteArrayOutputStream()
        hello.write(0x03); hello.write(0x03) // client_version TLS 1.2
        hello.write(ByteArray(32) { it.toByte() }) // random
        hello.write(0) // session_id length
        hello.write(0); hello.write(4) // cipher_suites length
        hello.write(0x13); hello.write(0x01) // TLS_AES_128_GCM_SHA256
        hello.write(0x13); hello.write(0x02) // TLS_AES_256_GCM_SHA384
        hello.write(1); hello.write(0) // compression: null
        hello.write(extBytes.size shr 8); hello.write(extBytes.size and 0xFF)
        hello.write(extBytes)
        val helloBytes = hello.toByteArray()

        val handshake = ByteArrayOutputStream()
        handshake.write(0x01) // ClientHello
        handshake.write(helloBytes.size shr 16)
        handshake.write(helloBytes.size shr 8)
        handshake.write(helloBytes.size and 0xFF)
        handshake.write(helloBytes)
        val handshakeBytes = handshake.toByteArray()

        val record = ByteArrayOutputStream()
        record.write(0x16) // handshake record
        record.write(0x03); record.write(0x01) // record version
        record.write(handshakeBytes.size shr 8)
        record.write(handshakeBytes.size and 0xFF)
        record.write(handshakeBytes)
        return record.toByteArray()
    }

    @Test
    fun `extracts sni host`() {
        val result = TlsSni.parse(buildClientHello("ads.doubleclick.net"))
        assertEquals(TlsSni.Result.Sni("ads.doubleclick.net"), result)
    }

    @Test
    fun `fragmented client hello needs more bytes then parses`() {
        val full = buildClientHello("tracker.example.com")
        for (cut in listOf(1, 4, 5, 10, 40, full.size - 1)) {
            assertEquals(
                "cut=$cut",
                TlsSni.Result.NeedMore,
                TlsSni.parse(full.copyOf(cut)),
            )
        }
        assertEquals(TlsSni.Result.Sni("tracker.example.com"), TlsSni.parse(full))
    }

    @Test
    fun `client hello split across tls records parses`() {
        val full = buildClientHello("split.example.com")
        val handshake = full.copyOfRange(5, full.size)
        val splitAt = 20
        fun record(payload: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(0x16); out.write(0x03); out.write(0x01)
            out.write(payload.size shr 8); out.write(payload.size and 0xFF)
            out.write(payload)
            return out.toByteArray()
        }
        val twoRecords = record(handshake.copyOfRange(0, splitAt)) +
            record(handshake.copyOfRange(splitAt, handshake.size))
        assertEquals(TlsSni.Result.Sni("split.example.com"), TlsSni.parse(twoRecords))
    }

    @Test
    fun `no sni extension yields NoSni`() {
        assertEquals(TlsSni.Result.NoSni(), TlsSni.parse(buildClientHello(null)))
    }

    @Test
    fun `ech extension is reported alongside sni`() {
        assertEquals(
            TlsSni.Result.Sni("public.example.com", hasEch = true),
            TlsSni.parse(buildClientHello("public.example.com", ech = true)),
        )
        assertEquals(
            TlsSni.Result.NoSni(hasEch = true),
            TlsSni.parse(buildClientHello(null, ech = true)),
        )
    }

    @Test
    fun `non tls and garbage yield NotTls`() {
        assertEquals(TlsSni.Result.NotTls, TlsSni.parse("GET / HTTP/1.1\r\n".toByteArray()))
        assertTrue(TlsSni.parse(byteArrayOf(0x16, 0x03, 0x01, 0x00, 0x04, 0x02, 0, 0, 0)) is TlsSni.Result.NotTls)
        assertEquals(TlsSni.Result.NeedMore, TlsSni.parse(ByteArray(0)))
    }
}
