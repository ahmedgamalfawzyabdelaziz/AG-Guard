package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CertificateAuthority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import javax.net.ssl.SSLContext

class LeafCertificateCacheTest {

    companion object {
        private lateinit var leaf: CertificateAuthority.LeafCertificate

        @BeforeClass
        @JvmStatic
        fun generateLeaf() {
            leaf = CertificateAuthority.generate().issueLeaf("example.com")
        }
    }

    @Test
    fun `cache reuses entries and evicts least recently used beyond bound`() {
        var issued = 0
        var now = 1_000_000L
        val cache = LeafCertificateCache(maxEntries = 2, clock = { now }) { host ->
            issued++
            entry(host, notAfter = now + 365L * 24 * 60 * 60 * 1000)
        }
        cache.get("a.example.com")
        cache.get("b.example.com")
        cache.get("a.example.com") // hit, a becomes most-recently-used
        assertEquals(2, issued)
        cache.get("c.example.com") // evicts b (LRU)
        assertEquals(3, issued)
        assertEquals(2, cache.size)
        cache.get("a.example.com") // still cached
        assertEquals(3, issued)
        cache.get("b.example.com") // was evicted, re-issued
        assertEquals(4, issued)
    }

    @Test
    fun `entry near expiry is re-issued`() {
        var issued = 0
        var now = 1_000_000L
        val cache = LeafCertificateCache(maxEntries = 4, clock = { now }) { host ->
            issued++
            entry(host, notAfter = now + 2L * 24 * 60 * 60 * 1000)
        }
        cache.get("example.com")
        now += 2L * 24 * 60 * 60 * 1000 // now inside the 1-day margin
        cache.get("example.com")
        assertEquals(2, issued)
        assertTrue(cache.size == 1)
    }

    private fun entry(host: String, notAfter: Long) = LeafCertificateCache.Entry(
        host = host,
        certificate = leaf.certificate,
        privateKey = leaf.privateKey,
        chain = leaf.chain,
        sslContext = SSLContext.getDefault(),
        notAfterEpochMs = notAfter,
    )
}
