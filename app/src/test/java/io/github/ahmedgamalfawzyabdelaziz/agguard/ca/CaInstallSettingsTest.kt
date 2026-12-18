package io.github.ahmedgamalfawzyabdelaziz.agguard.ca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaInstallSettingsTest {

    @Test
    fun `download file name and mime are picker friendly`() {
        assertEquals("AG-Guard-CA.crt", CaManager.DOWNLOAD_FILE_NAME)
        assertEquals("application/x-x509-ca-cert", CaManager.CERT_MIME_TYPE)
    }

    @Test
    fun `settings candidates are deepest first and well formed`() {
        val candidates = CaInstallSettings.ACTIVITY_CANDIDATES
        assertTrue(candidates.isNotEmpty())
        // Deepest screen (install-a-certificate picker) must be tried first.
        assertTrue(candidates.first().second.contains("InstallCertificate"))
        candidates.forEach { (pkg, cls) ->
            assertEquals("com.android.settings", pkg)
            assertTrue(cls.startsWith("com.android.settings.Settings$"))
        }
    }

    @Test
    fun `fragment intents target encryption and credentials`() {
        // HyperOS/Android 16: deepest aliases resolve but refuse
        // to launch, landing on the trusted list. The fragment
        // route must target Encryption & credentials (which holds
        // "Install a certificate") before that fallback.
        // Intent itself is not mocked in unit tests; the fragment
        // class name is the contract fragmentIntents() sends.
        assertEquals(
            "com.android.settings.EncryptionAndCredential",
            CaInstallSettings.ENCRYPTION_FRAGMENT,
        )
    }
}
