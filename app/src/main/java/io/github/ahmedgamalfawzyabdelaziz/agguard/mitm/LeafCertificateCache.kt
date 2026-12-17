package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext

/**
 * Bounded LRU cache of per-host leaf certificates (and their ready-to-use
 * server [SSLContext]s) for the MITM engine.
 *
 * Leaf issuance (EC key generation + RSA signing by the CA) is the most
 * expensive part of an inspected connection, so repeat connections to a
 * host reuse the cached leaf. The cache is hard-bounded at [maxEntries]
 * (128 by default): an always-on filter must not grow without limit as the
 * user browses. Entries are also re-issued once they are within a day of
 * expiry, so a long-running VPN never presents an expired leaf.
 */
class LeafCertificateCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clock: () -> Long = System::currentTimeMillis,
    private val issuer: (String) -> Entry,
) {
    data class Entry(
        val host: String,
        val certificate: X509Certificate,
        val privateKey: PrivateKey,
        val chain: List<X509Certificate>,
        val sslContext: SSLContext,
        val notAfterEpochMs: Long,
    )

    // Access-ordered LinkedHashMap = LRU. All access synchronized on the map;
    // issuance happens inside the lock so concurrent connections to a new
    // host issue exactly one leaf (issuance is milliseconds for EC keys).
    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > maxEntries
    }

    fun get(host: String): Entry {
        synchronized(entries) {
            val cached = entries[host]
            if (cached != null && cached.notAfterEpochMs - clock() > EXPIRY_MARGIN_MS) {
                return cached
            }
            val issued = issuer(host)
            entries[host] = issued
            return issued
        }
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }

    val size: Int
        get() = synchronized(entries) { entries.size }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 128
        private const val EXPIRY_MARGIN_MS = 24L * 60 * 60 * 1000
    }
}
