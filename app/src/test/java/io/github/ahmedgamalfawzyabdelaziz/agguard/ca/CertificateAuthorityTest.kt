package io.github.ahmedgamalfawzyabdelaziz.agguard.ca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class CertificateAuthorityTest {

    companion object {
        private lateinit var ca: CertificateAuthority

        @BeforeClass
        @JvmStatic
        fun generateCa() {
            ca = CertificateAuthority.generate()
        }
    }

    @Test
    fun `generated CA is a self-signed root with pathLen zero`() {
        val cert = ca.certificate
        cert.verify(cert.publicKey) // self-signed
        assertEquals(cert.subjectX500Principal, cert.issuerX500Principal)
        // getBasicConstraints: -1 = not a CA, otherwise the path length.
        assertEquals(0, cert.basicConstraints)
        val keyUsage = cert.keyUsage
        assertTrue(keyUsage[5]) // keyCertSign
        assertTrue(keyUsage[6]) // cRLSign
        assertTrue(cert.subjectX500Principal.name.contains("AG-Guard Local CA"))
        assertEquals("RSA", ca.privateKey.algorithm)
    }

    @Test
    fun `each generated CA is unique`() {
        val other = CertificateAuthority.generate()
        assertNotEquals(ca.fingerprintSha256, other.fingerprintSha256)
        assertNotEquals(
            ca.certificate.publicKey.encoded.toList(),
            other.certificate.publicKey.encoded.toList(),
        )
    }

    @Test
    fun `fingerprint and PEM formats`() {
        assertTrue(
            ca.fingerprintSha256.matches(Regex("([0-9A-F]{2}:){31}[0-9A-F]{2}")),
        )
        val pem = ca.pem()
        assertTrue(pem.startsWith("-----BEGIN CERTIFICATE-----\n"))
        assertTrue(pem.trimEnd().endsWith("-----END CERTIFICATE-----"))
        assertTrue(ca.der().isNotEmpty())
    }

    @Test
    fun `leaf verifies against CA and carries SAN and serverAuth EKU`() {
        val leaf = ca.issueLeaf("Ads.Example.COM.")
        assertEquals("ads.example.com", leaf.host)
        leaf.certificate.verify(ca.certificate.publicKey)
        assertEquals(
            ca.certificate.subjectX500Principal,
            leaf.certificate.issuerX500Principal,
        )
        // Issuer name must be byte-identical DER to the CA subject name,
        // or path building cannot chain leaf -> CA.
        assertTrue(
            leaf.certificate.issuerX500Principal.encoded.contentEquals(
                ca.certificate.subjectX500Principal.encoded,
            ),
        )
        assertEquals(-1, leaf.certificate.basicConstraints) // not a CA
        val sans = leaf.certificate.subjectAlternativeNames
        assertTrue(sans.any { it[0] == 2 && it[1] == "ads.example.com" })
        assertTrue(
            leaf.certificate.extendedKeyUsage.contains("1.3.6.1.5.5.7.3.1"),
        )
        assertEquals(listOf(leaf.certificate, ca.certificate), leaf.chain)
        val now = System.currentTimeMillis()
        assertTrue(leaf.certificate.notBefore.time <= now)
        assertTrue(leaf.certificate.notAfter.time > now)
        assertEquals("EC", leaf.privateKey.algorithm)
    }

    @Test
    fun `leaf for IP literal uses iPAddress SAN`() {
        val leaf = ca.issueLeaf("192.0.2.1")
        leaf.certificate.verify(ca.certificate.publicKey)
        val sans = leaf.certificate.subjectAlternativeNames
        assertTrue(sans.any { it[0] == 7 && it[1] == "192.0.2.1" })
    }

    @Test
    fun `new CA and leaf validity stay within two years and ninety days`() {
        val dayMs = 24L * 60 * 60 * 1000
        val caSpan = ca.certificate.notAfter.time - ca.certificate.notBefore.time
        assertTrue("CA span ${caSpan / dayMs}d", caSpan <= 730 * dayMs)
        assertTrue("CA span ${caSpan / dayMs}d", caSpan > 729 * dayMs)
        val leaf = ca.issueLeaf("example.com")
        val leafSpan =
            leaf.certificate.notAfter.time - leaf.certificate.notBefore.time
        assertTrue("leaf span ${leafSpan / dayMs}d", leafSpan <= 90 * dayMs)
        assertTrue("leaf span ${leafSpan / dayMs}d", leafSpan > 89 * dayMs)
    }

    @Test
    fun `leaf never outlives its CA`() {
        val leaf = ca.issueLeaf("example.com", validityDays = 3650)
        assertEquals(ca.certificate.notAfter.time, leaf.certificate.notAfter.time)
    }

    @Test
    fun `invalid host is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { ca.issueLeaf("") }
        assertThrows(IllegalArgumentException::class.java) { ca.issueLeaf("bad host!") }
        assertThrows(IllegalArgumentException::class.java) { ca.issueLeaf("a..b.com") }
        assertThrows(IllegalArgumentException::class.java) { ca.issueLeaf("-bad.com") }
    }
}
