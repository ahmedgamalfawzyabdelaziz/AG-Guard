package io.github.ahmedgamalfawzyabdelaziz.agguard.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(val version: String, val apkUrl: String, val sha256Url: String)

/**
 * In-app updater against the project's public GitHub Releases.
 * No token is embedded: it only works once the repository is public,
 * which is intentional. A downloaded APK is installed only after its
 * SHA-256 matches the published checksum (required, never optional)
 * AND its signing certificate matches the currently installed app
 * AND its versionCode is newer, so a tampered, differently signed,
 * or downgrade file can never replace the app or inherit its data.
 *
 * Every fetch is size-capped while streaming, and URLs are pinned
 * to this project's GitHub release paths (redirects only to
 * GitHub's own release-asset hosts, always HTTPS).
 */
object AppUpdater {
    private const val LATEST =
        "https://api.github.com/repos/ahmedgamalfawzyabdelaziz/AG-Guard/releases/latest"
    private const val RELEASE_PATH =
        "/ahmedgamalfawzyabdelaziz/AG-Guard/releases/"
    private const val API_PATH =
        "/repos/ahmedgamalfawzyabdelaziz/AG-Guard/"

    private const val MAX_JSON_BYTES = 1024 * 1024
    private const val MAX_SHA_BYTES = 1024
    private const val MAX_APK_BYTES = 100L * 1024 * 1024
    private const val MAX_REDIRECTS = 5

    private val VERSION_PATTERN = Regex("""\d+\.\d+\.\d+""")
    private val SHA256_PATTERN = Regex("""[0-9a-f]{64}""")
    // GitHub serves release assets via a redirect to these hosts.
    private val REDIRECT_HOSTS = setOf(
        "github.com", "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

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

    /**
     * True only for this project's own release/API URLs over HTTPS:
     * api.github.com under the repo path, or github.com under the
     * repo releases path. Anything else is never fetched.
     */
    internal fun isAllowedInitialUrl(url: String): Boolean {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return false
        if (parsed.protocol != "https" || parsed.userInfo != null) return false
        return when (parsed.host.lowercase()) {
            "api.github.com" -> parsed.path.startsWith(API_PATH)
            "github.com" -> parsed.path.startsWith(RELEASE_PATH)
            else -> false
        }
    }

    /** Redirect hops: HTTPS to GitHub release hosts only. */
    internal fun isAllowedRedirectUrl(url: String): Boolean {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return false
        return parsed.protocol == "https" && parsed.userInfo == null &&
            parsed.host.lowercase() in REDIRECT_HOSTS
    }

    fun parseRelease(json: String, abi: String): UpdateInfo? {
        // Minimal extraction of the two fields we need; avoids a JSON
        // dependency and keeps this unit-testable on the JVM.
        val version = Regex(""""tag_name"\s*:\s*"v?([^"]+)"""")
            .find(json)?.groupValues?.get(1) ?: return null
        if (!VERSION_PATTERN.matches(version)) return null
        var apk: String? = null; var sha: String? = null
        var universal: String? = null; var universalSha: String? = null
        val asset = Regex(""""name"\s*:\s*"([^"]+)"[\s\S]*?"browser_download_url"\s*:\s*"([^"]+)"""")
        for (m in asset.findAll(json)) {
            val (name, url) = m.destructured
            when {
                name.endsWith("-$abi.apk") -> apk = url
                name.endsWith("-$abi.apk.sha256") -> sha = url
                name.endsWith("-universal.apk") -> universal = url
                name.endsWith("-universal.apk.sha256") -> universalSha = url
            }
        }
        val chosen = apk ?: universal ?: return null
        val chosenSha = (if (apk != null) sha else universalSha) ?: return null
        // Checksum is mandatory and both URLs must be ours.
        if (!isAllowedInitialUrl(chosen) || !isAllowedInitialUrl(chosenSha)) {
            return null
        }
        return UpdateInfo(version, chosen, chosenSha)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /**
     * Opens [url] following at most [MAX_REDIRECTS] validated hops.
     * Caller owns and must disconnect the returned connection.
     */
    private fun open(url: String): HttpURLConnection {
        check(isAllowedInitialUrl(url)) { "Update URL not allowed" }
        var current = url
        repeat(MAX_REDIRECTS + 1) { hop ->
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000; conn.readTimeout = 60_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "AG-Guard")
            val code = conn.responseCode
            if (code in 301..308 && code != 304) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                check(hop < MAX_REDIRECTS && location != null) {
                    "Too many update redirects"
                }
                val next = URL(URL(current), location).toString()
                check(isAllowedRedirectUrl(next)) { "Update redirect not allowed" }
                current = next
            } else {
                check(code in 200..299) { "HTTP $code" }
                return conn
            }
        }
        error("Too many update redirects")
    }

    /** Streams at most [maxBytes] from [input] into [sink]; fails past the cap. */
    internal fun copyCapped(
        input: InputStream,
        maxBytes: Long,
        sink: (ByteArray, Int) -> Unit,
    ): Long {
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            check(total <= maxBytes) { "Update download too large" }
            sink(buffer, read)
        }
        return total
    }

    private fun get(url: String, maxBytes: Long): ByteArray {
        val conn = open(url)
        try {
            val declared = conn.contentLengthLong
            check(declared < 0 || declared <= maxBytes) { "Update too large" }
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                copyCapped(input, maxBytes) { buf, n -> out.write(buf, 0, n) }
            }
            return out.toByteArray()
        } finally { conn.disconnect() }
    }

    private const val RELEASES =
        "https://api.github.com/repos/ahmedgamalfawzyabdelaziz/AG-Guard/releases?per_page=10"

    /** Pure: how many listed releases are newer than [currentVersion]. */
    internal fun countReleasesBehind(json: String, currentVersion: String): Int =
        Regex(""""tag_name"\s*:\s*"v?([^"]+)"""")
            .findAll(json)
            .map { it.groupValues[1] }
            .filter { VERSION_PATTERN.matches(it) }
            .distinct()
            .count { compareVersions(it, currentVersion) > 0 }

    /** Blocking; call off the main thread. 0 on any failure. */
    fun releasesBehind(currentVersion: String): Int = runCatching {
        countReleasesBehind(
            get(RELEASES, MAX_JSON_BYTES.toLong()).decodeToString(),
            currentVersion,
        )
    }.getOrDefault(0)

    /** Blocking; call off the main thread. Null = already latest. */
    fun check(currentVersion: String): UpdateInfo? {
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
        val info = parseRelease(
            get(LATEST, MAX_JSON_BYTES.toLong()).decodeToString(), abi,
        ) ?: return null
        return if (compareVersions(info.version, currentVersion) > 0) info else null
    }

    private data class ApkIdentity(val signerSha256: String, val versionCode: Long)

    private fun identity(context: Context, apk: File?): ApkIdentity? {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val info = if (apk == null) {
            pm.getPackageInfo(context.packageName, flags)
        } else {
            pm.getPackageArchiveInfo(apk.absolutePath, flags) ?: return null
        }
        if (apk != null && info.packageName != context.packageName) return null
        val cert = info.signingInfo?.apkContentsSigners?.firstOrNull() ?: return null
        @Suppress("DEPRECATION")
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
        return ApkIdentity(sha256Hex(cert.toByteArray()), versionCode)
    }

    /** Blocking download + verification. Returns verified APK file. */
    fun downloadAndVerify(context: Context, info: UpdateInfo): File {
        check(VERSION_PATTERN.matches(info.version)) { "Bad update version" }
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val file = File(dir, "AG-Guard-${info.version}.apk")
        // The file must land directly inside the updates dir.
        check(file.canonicalFile.parentFile == dir.canonicalFile) {
            "Update path escapes its directory"
        }
        try {
            val expected = get(info.sha256Url, MAX_SHA_BYTES.toLong())
                .decodeToString().trim().split(Regex("""\s+"""))
                .first().lowercase()
            check(SHA256_PATTERN.matches(expected)) { "Bad published checksum" }

            val digest = MessageDigest.getInstance("SHA-256")
            val conn = open(info.apkUrl)
            try {
                val declared = conn.contentLengthLong
                check(declared < 0 || declared <= MAX_APK_BYTES) {
                    "Update APK too large"
                }
                conn.inputStream.use { input ->
                    FileOutputStream(file).use { output ->
                        copyCapped(input, MAX_APK_BYTES) { buf, n ->
                            digest.update(buf, 0, n)
                            output.write(buf, 0, n)
                        }
                    }
                }
            } finally { conn.disconnect() }

            val actual = digest.digest()
                .joinToString("") { "%02x".format(it) }
            check(actual == expected) { "SHA-256 mismatch" }

            val current = identity(context, null)
            val downloaded = identity(context, file)
            check(current != null && downloaded != null &&
                current.signerSha256 == downloaded.signerSha256) {
                "Signing certificate mismatch"
            }
            check(downloaded!!.versionCode > current!!.versionCode) {
                "Update is not newer than the installed app"
            }
            return file
        } catch (e: Exception) {
            // Never leave a failed/partial APK behind to be installed.
            runCatching { file.delete() }
            throw e
        }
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
