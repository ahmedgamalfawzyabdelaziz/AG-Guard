package io.github.ahmedgamalfawzyabdelaziz.agguard.ca

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Date

/**
 * Pure-JVM certificate authority core for Phase 2 HTTPS inspection.
 *
 * A [CertificateAuthority] is one locally generated root CA: a self-signed
 * RSA-2048 certificate plus its private key. It issues short-lived per-host
 * leaf certificates (EC P-256 keys, for fast generation on device) that the
 * MITM engine presents to apps once the user has installed this CA in the
 * Android user trust store.
 *
 * Security properties:
 *  - The CA key pair is generated on device, per install, with
 *    [SecureRandom]. There is no hardcoded/shared CA anywhere: two installs
 *    never share a key, so one device's CA cannot intercept another's.
 *  - This class does no storage. Persistence (app-private files, private
 *    key encrypted with an Android Keystore-wrapped AES key) lives in
 *    [CaManager] / [CaKeyStorage], which keeps this core unit-testable on
 *    the JVM without Android.
 *  - Bouncy Castle is used only for X.509/ASN.1 construction. It is never
 *    registered as a JCE provider; key generation and signing use the
 *    platform providers (Conscrypt on Android), avoiding clashes with
 *    Android's own stripped Bouncy Castle in the boot classpath.
 */
class CertificateAuthority(
    val certificate: X509Certificate,
    val privateKey: PrivateKey,
) {

    /** A per-host leaf certificate plus the key and chain to present. */
    data class LeafCertificate(
        val host: String,
        val certificate: X509Certificate,
        val privateKey: PrivateKey,
        /** [leaf, CA] in presentation order. */
        val chain: List<X509Certificate>,
    )

    /** SHA-256 fingerprint, uppercase hex, colon-separated (display form). */
    val fingerprintSha256: String = fingerprintSha256(certificate)

    /** DER encoding of the CA certificate, for the Android install intent. */
    fun der(): ByteArray = certificate.encoded

    /** PEM encoding of the CA certificate, for file export / manual install. */
    fun pem(): String = toPem(certificate)

    /**
     * Issues a leaf certificate for [host] (DNS name or IP literal).
     * The host is lower-cased and a trailing dot is stripped.
     *
     * @throws IllegalArgumentException if [host] is not a plausible DNS
     * name or IP literal.
     */
    fun issueLeaf(host: String, validityDays: Int = LEAF_VALIDITY_DAYS): LeafCertificate {
        val normalized = normalizeHost(host)
            ?: throw IllegalArgumentException("Not a valid host name: $host")
        val keyPair = generateEcKeyPair()
        val now = System.currentTimeMillis()
        val notBefore = Date(now - CLOCK_SKEW_MS)
        // A leaf must never outlive its issuer.
        val notAfter = Date(
            minOf(now + validityDays.toLong() * DAY_MS, certificate.notAfter.time),
        )
        // CN is capped at 64 chars by X.520; the SAN carries the host either
        // way, so long hosts simply omit the CN.
        val subject = if (normalized.length <= 64) {
            X500Name("CN=$normalized, O=AG-Guard")
        } else {
            X500Name("O=AG-Guard")
        }
        // Exact DER subject name of the CA cert. Re-parsing the string form
        // would reorder RDNs and break issuer/subject chain matching.
        val issuer = JcaX509CertificateHolder(certificate).subject
        val builder = JcaX509v3CertificateBuilder(
            issuer,
            randomSerial(),
            notBefore,
            notAfter,
            subject,
            keyPair.public,
        )
        val extensionUtils = JcaX509ExtensionUtils()
        val san = if (isIpLiteral(normalized)) {
            GeneralNames(GeneralName(GeneralName.iPAddress, normalized))
        } else {
            GeneralNames(GeneralName(GeneralName.dNSName, normalized))
        }
        builder.addExtension(Extension.subjectAlternativeName, false, san)
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(
            Extension.keyUsage,
            true,
            KeyUsage(KeyUsage.digitalSignature),
        )
        builder.addExtension(
            Extension.extendedKeyUsage,
            false,
            ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth),
        )
        builder.addExtension(
            Extension.subjectKeyIdentifier,
            false,
            extensionUtils.createSubjectKeyIdentifier(keyPair.public),
        )
        builder.addExtension(
            Extension.authorityKeyIdentifier,
            false,
            extensionUtils.createAuthorityKeyIdentifier(certificate),
        )
        val signer = JcaContentSignerBuilder(SIGNATURE_ALGORITHM).build(privateKey)
        val leaf = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        return LeafCertificate(
            host = normalized,
            certificate = leaf,
            privateKey = keyPair.private,
            chain = listOf(leaf, certificate),
        )
    }

    companion object {
        const val CA_COMMON_NAME = "AG-Guard Local CA"
        // New CAs live at most two years and leaves at most 90 days
        // (the -1 offsets the one-day clock-skew notBefore, so the
        // total span stays within the bound). Existing CAs are never
        // rotated automatically; these constants only affect newly
        // generated CAs and newly issued leaves.
        const val CA_VALIDITY_DAYS = 2 * 365 - 1
        const val LEAF_VALIDITY_DAYS = 90 - 1

        private const val SIGNATURE_ALGORITHM = "SHA256withRSA"
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val CLOCK_SKEW_MS = DAY_MS

        /**
         * Generates a brand-new CA. RSA-2048 key generation can take a
         * noticeable fraction of a second on a phone: call off the main
         * thread.
         */
        fun generate(commonName: String = CA_COMMON_NAME): CertificateAuthority {
            val keyPair = generateRsaKeyPair()
            val now = System.currentTimeMillis()
            val name = X500Name("CN=$commonName, O=AG-Guard")
            val builder = JcaX509v3CertificateBuilder(
                name,
                randomSerial(),
                Date(now - CLOCK_SKEW_MS),
                Date(now + CA_VALIDITY_DAYS.toLong() * DAY_MS),
                name,
                keyPair.public,
            )
            val extensionUtils = JcaX509ExtensionUtils()
            // CA:TRUE with pathLen 0: this root may sign leaf certificates
            // only, never sub-CAs.
            builder.addExtension(Extension.basicConstraints, true, BasicConstraints(0))
            builder.addExtension(
                Extension.keyUsage,
                true,
                KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign),
            )
            builder.addExtension(
                Extension.subjectKeyIdentifier,
                false,
                extensionUtils.createSubjectKeyIdentifier(keyPair.public),
            )
            val signer = JcaContentSignerBuilder(SIGNATURE_ALGORITHM).build(keyPair.private)
            val certificate = JcaX509CertificateConverter().getCertificate(builder.build(signer))
            return CertificateAuthority(certificate, keyPair.private)
        }

        fun fingerprintSha256(certificate: X509Certificate): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            return digest.joinToString(":") { "%02X".format(it) }
        }

        fun toPem(certificate: X509Certificate): String {
            val body = Base64.getMimeEncoder(64, "\n".toByteArray(Charsets.US_ASCII))
                .encodeToString(certificate.encoded)
            return "-----BEGIN CERTIFICATE-----\n$body\n-----END CERTIFICATE-----\n"
        }

        /**
         * Lower-cases, strips a trailing dot, and validates [host] as a DNS
         * name or IP literal. Returns null for anything else. (Unlike the
         * blocklist normalizer this accepts IP literals and single labels,
         * because a leaf may legitimately be issued for either.)
         */
        fun normalizeHost(host: String): String? {
            val normalized = host.trim().lowercase().removeSuffix(".")
            if (normalized.isEmpty() || normalized.length > 253) return null
            if (isIpLiteral(normalized)) return normalized
            val labels = normalized.split('.')
            if (labels.any { it.isEmpty() || it.length > 63 }) return null
            if (!normalized.all { it.isLetterOrDigit() || it == '-' || it == '.' || it == '_' }) {
                return null
            }
            if (labels.any { it.startsWith("-") || it.endsWith("-") }) return null
            return normalized
        }

        fun isIpLiteral(host: String): Boolean =
            host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}""")) || host.contains(':')

        private fun randomSerial(): BigInteger {
            val random = SecureRandom()
            var serial = BigInteger(64, random)
            while (serial.signum() == 0) {
                serial = BigInteger(64, random)
            }
            return serial
        }

        private fun generateRsaKeyPair(): KeyPair {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(2048, SecureRandom())
            return generator.generateKeyPair()
        }

        private fun generateEcKeyPair(): KeyPair {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            return generator.generateKeyPair()
        }
    }
}
