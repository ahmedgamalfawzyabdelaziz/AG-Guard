package io.github.ahmedgamalfawzyabdelaziz.agguard.ca

import android.content.Context
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Snapshot of the local CA / HTTPS-inspection state, for the UI. */
data class CaStatus(
    /** A usable CA (certificate + decryptable private key) exists on device. */
    val generated: Boolean,
    /** The exact CA certificate is present in Android's user trust store. */
    val installedInTrustStore: Boolean,
    /** Resolved preference; off by default, see [resolveInspectionEnabled]. */
    val inspectionEnabled: Boolean,
    /** generated && installedInTrustStore && inspectionEnabled. */
    val inspectionActive: Boolean,
    val fingerprintSha256: String?,
    val subject: String?,
    val notAfterEpochMs: Long?,
)

/**
 * Android storage layer for the per-device local CA (Phase 2).
 *
 * Layout, all in app-private storage:
 *  - `files/ca/ca-cert.der` — the CA certificate (public).
 *  - `files/ca/ca-key.enc` — the CA private key, AES-256-GCM encrypted
 *    (see [CaKeyStorage]) with a wrapping key that never leaves Android
 *    Keystore (alias [KEYSTORE_ALIAS], no user-auth requirement so the VPN
 *    can run unattended/always-on).
 *  - SharedPreferences [PREFS_NAME] / [KEY_INSPECTION_ENABLED] — the
 *    inspection on/off preference. Off by default on a fresh install:
 *    enabling it is an explicit opt-in, and no CA is generated before
 *    the user confirms the consent explanation in Settings. Upgrades
 *    that already have a CA keep their previous state (see
 *    [resolveInspectionEnabled]).
 *
 * MITM is only active when the preference is on AND a CA exists AND that
 * exact certificate is installed in the Android user trust store
 * ([isInspectionActive]), so HTTPS traffic is never intercepted before
 * the user installs the CA.
 *
 * Note the platform limits the UI must explain: since Android 7, apps
 * targeting API 24+ trust user-installed CAs only if their network security
 * config opts in, so inspection mainly covers browsers and apps that opt
 * in; certificate-pinned apps will fail the MITM handshake and are then
 * bypassed for the session (see MitmEngine). On Android 14+ the system
 * install flow for CA certificates is more restricted; the UI should offer
 * saving the certificate to Downloads plus opening the deepest
 * credential Settings screen available, with numbered steps in the UI.
 * (KeyChain.createInstallIntent no longer installs CA certificates on
 * Android 14+; it dead-ends in a "must be installed in Settings" dialog.)
 *
 * Instances are cheap; the VPN service and the UI each hold their own.
 * Cross-instance consistency comes from the files/preferences themselves:
 * [loadCertificateAuthority] notices file changes (regenerate/delete from
 * the UI while the VPN runs) and the trust-store check is cached for at
 * most [TRUST_CACHE_TTL_MS].
 */
class CaManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val caDir = File(appContext.filesDir, CA_DIR_NAME)
    private val certFile = File(caDir, CERT_FILE_NAME)
    private val keyFile = File(caDir, KEY_FILE_NAME)

    private val lock = Any()
    private var cachedCa: CertificateAuthority? = null
    private var cachedCertFileStamp: Long = -1L

    @Volatile
    private var trustCacheValue: Boolean = false

    @Volatile
    private var trustCacheAtMs: Long = 0L

    @Volatile
    private var trustCacheFingerprint: String? = null

    // ------------------------------------------------------------ preference

    /**
     * HTTPS inspection preference. An explicit stored value always
     * wins; with none stored (fresh install, or an upgrade that never
     * touched the toggle) it resolves from CA existence, so a fresh
     * install starts OFF while an existing CA keeps working.
     */
    var inspectionEnabled: Boolean
        get() {
            // Short-circuit: this is read on the per-connection hot
            // path, so never load the CA when a stored choice exists.
            if (prefs.contains(KEY_INSPECTION_ENABLED)) {
                return prefs.getBoolean(KEY_INSPECTION_ENABLED, false)
            }
            return resolveInspectionEnabled(
                stored = null,
                caGenerated = loadCertificateAuthority() != null,
            )
        }
        set(value) {
            prefs.edit().putBoolean(KEY_INSPECTION_ENABLED, value).apply()
            // Next connection must see the toggle, not a snapshot.
            invalidateActiveSnapshot()
        }

    // ------------------------------------------------------------------ CA

    /**
     * Returns the existing CA, generating and persisting a new per-device
     * one first if none exists (or the stored one is unusable).
     * RSA key generation: call off the main thread.
     */
    fun ensureCa(): CaStatus {
        synchronized(lock) {
            if (loadCertificateAuthorityLocked() == null) {
                val ca = CertificateAuthority.generate()
                persistLocked(ca)
                cachedCa = ca
                cachedCertFileStamp = certFileStamp()
                clearTrustCache()
                AppLog.log(TAG, "Local CA generated")
            }
        }
        return status()
    }

    /** Deletes any existing CA and generates a fresh one. Off-main-thread. */
    fun regenerateCa(): CaStatus {
        synchronized(lock) {
            deleteLocked()
            val ca = CertificateAuthority.generate()
            persistLocked(ca)
            cachedCa = ca
            cachedCertFileStamp = certFileStamp()
            clearTrustCache()
            AppLog.log(TAG, "Local CA regenerated")
        }
        return status()
    }

    /**
     * Removes the CA certificate, encrypted key, and Keystore
     * wrapping key, and turns the inspection preference OFF with
     * it: the switch must never keep reading "on" with no
     * certificate behind it, and creating a new certificate later
     * needs a fresh explicit consent + opt-in, never a leftover
     * preference silently re-activating inspection.
     */
    fun deleteCa() {
        synchronized(lock) {
            deleteLocked()
            prefs.edit()
                .putBoolean(KEY_INSPECTION_ENABLED, false)
                .commit()
            clearTrustCache()
            AppLog.log(TAG, "Local CA deleted")
        }
    }

    fun isCaGenerated(): Boolean = loadCertificateAuthority() != null

    fun caCertificate(): X509Certificate? = loadCertificateAuthority()?.certificate

    /** DER bytes for the install intent / file export; null if no CA. */
    fun caCertificateDer(): ByteArray? = loadCertificateAuthority()?.der()

    /** PEM text for file export / manual install; null if no CA. */
    fun caCertificatePem(): String? = loadCertificateAuthority()?.pem()

    fun caFingerprintSha256(): String? = loadCertificateAuthority()?.fingerprintSha256

    /**
     * The loaded CA for the MITM engine, or null if none exists / the stored
     * key cannot be decrypted. Never generates. Cheap after first load
     * (in-memory cache, invalidated when the certificate file changes).
     */
    fun loadCertificateAuthority(): CertificateAuthority? =
        synchronized(lock) { loadCertificateAuthorityLocked() }

    /**
     * Saves the CA certificate as [DOWNLOAD_FILE_NAME] in the public
     * Downloads folder via MediaStore (no storage permission needed on
     * API 29+), replacing any previous copy this app saved, so the system
     * certificate picker shows exactly one clearly-named file. Returns
     * the MediaStore Uri, or null when there is no CA, the device is
     * pre-API-29 (UI falls back to the Storage Access Framework), or the
     * write failed. Call off the main thread.
     */
    fun saveCertificateToDownloads(): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val der = caCertificateDer() ?: return null
        val resolver = appContext.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        return try {
            // Remove our earlier copy so reinstalls never pile up
            // "AG-Guard-CA (1).crt" duplicates in the picker.
            resolver.delete(
                collection,
                "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                arrayOf(DOWNLOAD_FILE_NAME),
            )
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, DOWNLOAD_FILE_NAME)
                put(MediaStore.Downloads.MIME_TYPE, CERT_MIME_TYPE)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { it.write(der) }
                    ?: throw IllegalStateException("No output stream for $uri")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                AppLog.log(TAG, "CA certificate saved to Downloads")
                uri
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } catch (e: Exception) {
            AppLog.log(TAG, "Save CA to Downloads failed: ${e.javaClass.simpleName}")
            null
        }
    }

    // ------------------------------------------------------------- trust

    /**
     * True if this exact CA certificate is in Android's user trust store
     * (AndroidCAStore, `user:` aliases). Cached for [TRUST_CACHE_TTL_MS]
     * unless [forceRefresh]; the UI should force-refresh after returning
     * from the install flow. Evaluated on demand only — no polling thread.
     */
    fun isCaInstalledInTrustStore(forceRefresh: Boolean = false): Boolean {
        val ca = loadCertificateAuthority() ?: return false
        val now = System.currentTimeMillis()
        if (!forceRefresh &&
            trustCacheFingerprint == ca.fingerprintSha256 &&
            now - trustCacheAtMs < TRUST_CACHE_TTL_MS
        ) {
            return trustCacheValue
        }
        val installed = try {
            val keyStore = KeyStore.getInstance(ANDROID_CA_STORE)
            keyStore.load(null, null)
            val der = ca.der()
            keyStore.aliases().toList()
                .filter { it.startsWith(USER_ALIAS_PREFIX) }
                .any { alias ->
                    val cert = keyStore.getCertificate(alias)
                    cert != null && cert.encoded.contentEquals(der)
                }
        } catch (e: Exception) {
            AppLog.log(TAG, "Trust store check failed: ${e.javaClass.simpleName}")
            false
        }
        trustCacheValue = installed
        trustCacheAtMs = now
        trustCacheFingerprint = ca.fingerprintSha256
        return installed
    }

    /**
     * The MITM gate: preference on, CA present, CA trusted by the
     * system. Read per connection, so it serves a volatile snapshot
     * instead of taking the CA lock + file-stamp check + prefs read
     * every time. The snapshot is shared across instances (UI and
     * VPN service hold separate CaManagers) and invalidated
     * immediately on toggle/generate/regenerate/delete; only an
     * external trust-store change (user removing the CA in Android
     * settings) can lag, bounded by the same TTL the trust cache
     * already had.
     */
    fun isInspectionActive(): Boolean {
        val now = System.currentTimeMillis()
        sharedActiveSnapshot?.let { (active, atMs) ->
            if (now - atMs < TRUST_CACHE_TTL_MS) return active
        }
        // Generation guard: a toggle/delete landing mid-computation
        // invalidates the snapshot, and this (now stale) result must
        // not be stored over that invalidation — otherwise inspection
        // could stay "active" for a whole TTL after being turned off.
        val generation = activeSnapshotGeneration.get()
        val active = inspectionEnabled &&
            loadCertificateAuthority() != null &&
            isCaInstalledInTrustStore()
        if (generation == activeSnapshotGeneration.get()) {
            sharedActiveSnapshot = active to now
        }
        return active
    }

    fun status(): CaStatus {
        val ca = loadCertificateAuthority()
        val installed = ca != null && isCaInstalledInTrustStore()
        // Never report "enabled" with no certificate behind it
        // (e.g. a stale preference left by an older version after
        // deletion): the UI switch must reflect reality.
        val enabled = effectiveInspectionEnabled(inspectionEnabled, ca != null)
        return CaStatus(
            generated = ca != null,
            installedInTrustStore = installed,
            inspectionEnabled = enabled,
            inspectionActive = ca != null && installed && enabled,
            fingerprintSha256 = ca?.fingerprintSha256,
            subject = ca?.certificate?.subjectX500Principal?.name,
            notAfterEpochMs = ca?.certificate?.notAfter?.time,
        )
    }

    // ------------------------------------------------------------- internals

    private fun loadCertificateAuthorityLocked(): CertificateAuthority? {
        val stamp = certFileStamp()
        if (stamp < 0L || !keyFile.exists()) {
            cachedCa = null
            cachedCertFileStamp = -1L
            return null
        }
        cachedCa?.let { if (stamp == cachedCertFileStamp) return it }
        return try {
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certFile.readBytes()))
                as X509Certificate
            val wrappingKey = existingWrappingKey()
                ?: throw IllegalStateException("CA wrapping key missing from Keystore")
            val privateKey = CaKeyStorage.decryptPrivateKey(keyFile.readBytes(), wrappingKey)
            CertificateAuthority(certificate, privateKey).also {
                cachedCa = it
                cachedCertFileStamp = stamp
            }
        } catch (e: Exception) {
            // Corrupt files or an invalidated Keystore key: report "no CA"
            // so inspection stays off and ensureCa() can regenerate.
            AppLog.log(TAG, "Stored CA unusable: ${e.javaClass.simpleName}")
            cachedCa = null
            cachedCertFileStamp = -1L
            null
        }
    }

    private fun persistLocked(ca: CertificateAuthority) {
        caDir.mkdirs()
        val encryptedKey = CaKeyStorage.encryptPrivateKey(ca.privateKey, wrappingKey())
        writeAtomically(certFile, ca.der())
        writeAtomically(keyFile, encryptedKey)
    }

    private fun deleteLocked() {
        runCatching { certFile.delete() }
        runCatching { keyFile.delete() }
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
            keyStore.load(null)
            if (keyStore.containsAlias(KEYSTORE_ALIAS)) {
                keyStore.deleteEntry(KEYSTORE_ALIAS)
            }
        }
        cachedCa = null
        cachedCertFileStamp = -1L
    }

    private fun certFileStamp(): Long =
        if (certFile.exists()) certFile.lastModified() * 31 + certFile.length() else -1L

    private fun clearTrustCache() {
        trustCacheValue = false
        trustCacheAtMs = 0L
        trustCacheFingerprint = null
        invalidateActiveSnapshot()
    }

    private fun writeAtomically(file: File, bytes: ByteArray) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) {
            file.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun existingWrappingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
        keyStore.load(null)
        return keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey
    }

    private fun wrappingKey(): SecretKey {
        existingWrappingKey()?.let { return it }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE,
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                // No setUserAuthenticationRequired: the always-on VPN must
                // be able to sign leaf certificates unattended.
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        // Shared MITM-gate snapshot (see isInspectionActive).
        @Volatile
        private var sharedActiveSnapshot: Pair<Boolean, Long>? = null

        private val activeSnapshotGeneration =
            java.util.concurrent.atomic.AtomicInteger(0)

        private fun invalidateActiveSnapshot() {
            activeSnapshotGeneration.incrementAndGet()
            sharedActiveSnapshot = null
        }

        const val PREFS_NAME = "agguard_ca"
        const val KEY_INSPECTION_ENABLED = "https_inspection_enabled"

        /** File name used in Downloads and in the system cert picker. */
        const val DOWNLOAD_FILE_NAME = "AG-Guard-CA.crt"
        const val CERT_MIME_TYPE = "application/x-x509-ca-cert"

        private const val TAG = "CaManager"
        private const val CA_DIR_NAME = "ca"
        private const val CERT_FILE_NAME = "ca-cert.der"
        private const val KEY_FILE_NAME = "ca-key.enc"
        private const val KEYSTORE_ALIAS = "agguard_ca_wrapping_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ANDROID_CA_STORE = "AndroidCAStore"
        private const val USER_ALIAS_PREFIX = "user:"
        private const val TRUST_CACHE_TTL_MS = 30_000L
    }
}

/**
 * Pure preference resolution, unit-tested. [stored] is the explicit
 * user choice, or null when the toggle was never touched. Fresh
 * installs (no stored value, no CA) start with inspection OFF;
 * upgrades that already generated a CA under the old default keep
 * it on, so their installed certificate keeps working untouched.
 */
internal fun resolveInspectionEnabled(stored: Boolean?, caGenerated: Boolean): Boolean =
    stored ?: caGenerated

/**
 * Pure effective-state decision, unit-tested: inspection reads
 * enabled only with a certificate behind it. The switch, the
 * status and the settings-backup export all use this, so a stale
 * stored true with no certificate displays and exports as off.
 */
internal fun effectiveInspectionEnabled(
    preference: Boolean,
    caGenerated: Boolean,
): Boolean = preference && caGenerated
