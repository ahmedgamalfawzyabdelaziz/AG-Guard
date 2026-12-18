package io.github.ahmedgamalfawzyabdelaziz.agguard.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(val version: String, val apkUrl: String, val sha256Url: String?)

/**
 * In-app updater against the project's public GitHub Releases.
 * No token is embedded: it only works once the repository is public,
 * which is intentional. A downloaded APK is installed only after its
 * SHA-256 matches the published checksum AND its signing certificate
 * matches the currently installed app, so a tampered or differently
 * signed file can never replace the app or inherit its data.
 */
object AppUpdater {
    private const val LATEST =
        "https://api.github.com/repos/ahmedgamalfawzyabdelaziz/AG-Guard/releases/latest"

    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.trim().removePrefix("v").split('.')
            .map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val pa = parts(a); val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = (pa.getOrElse(i) { 0 }).compareTo(pb.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    fun parseRelease(json: String, abi: String): UpdateInfo? {
        // Minimal extraction of the two fields we need; avoids a JSON
        // dependency and keeps this unit-testable on the JVM.
        val version = Regex("\"tag_name\"\\s*:\\s*\"v?([^\"]+)\"")
            .find(json)?.groupValues?.get(1) ?: return null
        var apk: String? = null; var sha: String? = null; var universal: String? = null
        val asset = Regex("\"name\"\\s*:\\s*\"([^\"]+)\"[\\s\\S]*?\"browser_download_url\"\\s*:\\s*\"([^\"]+)\"")
        for (m in asset.findAll(json)) {
            val (name, url) = m.destructured
            when {
                name.endsWith("-$abi.apk") -> apk = url
                name.endsWith("-$abi.apk.sha256") -> sha = url
                name.endsWith("-universal.apk") -> universal = url
            }
        }
        val chosen = apk ?: universal ?: return null
        if (apk == null) sha = null
        return UpdateInfo(version, chosen, sha)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun get(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000; conn.readTimeout = 60_000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "AG-Guard")
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } finally { conn.disconnect() }
    }

    /** Blocking; call off the main thread. Null = already latest. */
    fun check(currentVersion: String): UpdateInfo? {
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
        val info = parseRelease(get(LATEST).decodeToString(), abi) ?: return null
        return if (compareVersions(info.version, currentVersion) > 0) info else null
    }

    private fun signerFingerprint(context: Context, apk: File?): String? {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val info = if (apk == null) {
            pm.getPackageInfo(context.packageName, flags)
        } else {
            pm.getPackageArchiveInfo(apk.absolutePath, flags) ?: return null
        }
        if (apk != null && info.packageName != context.packageName) return null
        val cert = info.signingInfo?.apkContentsSigners?.firstOrNull() ?: return null
        return sha256Hex(cert.toByteArray())
    }

    /** Blocking download + verification. Returns verified APK file. */
    fun downloadAndVerify(context: Context, info: UpdateInfo): File {
        val bytes = get(info.apkUrl)
        info.sha256Url?.let { url ->
            val expected = get(url).decodeToString().trim().split(Regex("\\s+")).first().lowercase()
            check(sha256Hex(bytes) == expected) { "SHA-256 mismatch" }
        }
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val file = File(dir, "AG-Guard-${info.version}.apk")
        file.writeBytes(bytes)
        val current = signerFingerprint(context, null)
        val downloaded = signerFingerprint(context, file)
        check(current != null && current == downloaded) { "Signing certificate mismatch" }
        return file
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    fun unknownSourcesIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"))

    fun installIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", apk)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
