package io.github.ahmedgamalfawzyabdelaziz.agguard.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.BufferedOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

data class UpdateInfo(
    val version: String,
    val apkUrl: String,
    val sha256Url: String,
    /** Published variant chosen ("arm64-v8a"/"universal"); diagnostics only. */
    val variant: String = "",
)

/**
 * In-app updater against the project's public GitHub Releases.
 * No token is embedded: it only works once the repository is public,
 * which is intentional. A downloaded APK is installed only after its
 * SHA-256 matches the published checksum (required, never optional)
 * AND its full signer set matches the currently installed app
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
    private const val PARALLEL_PARTS = 8
    private const val SEGMENT_ATTEMPTS = 3
    private const val MAX_PARALLEL_BYTES = 32L * 1024 * 1024

    private val VERSION_PATTERN = Regex("""\d+\.\d+\.\d+""")
    private val SHA256_PATTERN = Regex("""[0-9a-f]{64}""")
    // GitHub serves release assets via a redirect to these hosts.
    private val REDIRECT_HOSTS = setOf(
        "github.com", "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    fun compareVersions(a: String, b: String): Int =
        compareVersionNames(a, b)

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
        // Prefer the device-ABI pair; if either half of it is
        // missing, fall back to a complete universal pair instead
        // of failing the whole update.
        val chosen: String
        val chosenSha: String
        val variant: String
        if (apk != null && sha != null) {
            chosen = apk; chosenSha = sha; variant = abi
        } else if (universal != null && universalSha != null) {
            chosen = universal; chosenSha = universalSha; variant = "universal"
        } else {
            return null
        }
        // Checksum is mandatory and both URLs must be ours.
        if (!isAllowedInitialUrl(chosen) || !isAllowedInitialUrl(chosenSha)) {
            return null
        }
        return UpdateInfo(version, chosen, chosenSha, variant)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /**
     * Opens [url] following at most [MAX_REDIRECTS] validated hops.
     * Caller owns and must disconnect the returned connection.
     */
    private fun open(
        url: String,
        rangeStart: Long = 0,
        rangeEnd: Long = -1,
        readTimeoutMs: Int = 60_000,
    ): HttpURLConnection {
        check(isAllowedInitialUrl(url)) { "Update URL not allowed" }
        var current = url
        repeat(MAX_REDIRECTS + 1) { hop ->
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000; conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "AG-Guard")
            // APKs do not compress further; identity avoids the server
            // spending time gzipping and keeps Content-Length exact
            // for progress and resume.
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (rangeStart > 0 || rangeEnd >= 0) {
                conn.setRequestProperty("Range",
                    if (rangeEnd >= rangeStart) "bytes=$rangeStart-$rangeEnd"
                    else "bytes=$rangeStart-")
            }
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
                // 206 = resume accepted, 200 = server ignored Range
                // (caller restarts from zero), 416 = stale partial.
                if (code !in 200..299 && code != 416) {
                    conn.disconnect()
                    throw UpdateException(UpdateFailure.HTTP, code, "HTTP $code")
                }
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
    ): Long = copyCapped(input, maxBytes, 0L, sink, { _, _ -> })

    internal fun copyCapped(
        input: InputStream,
        maxBytes: Long,
        alreadyHave: Long,
        sink: (ByteArray, Int) -> Unit,
        onProgress: (downloaded: Long, total: Long) -> Unit,
        isCancelled: () -> Boolean = { false },
        guardedWrite: (() -> Unit) -> Boolean = { write -> write(); true },
    ): Long {
        val buffer = ByteArray(128 * 1024)
        var total = alreadyHave
        while (true) {
            check(!isCancelled()) { "Update download cancelled" }
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw UpdateException(UpdateFailure.TOO_LARGE)
            }
            // The sink write itself is generation-guarded: checking
            // isCancelled before the read is not enough, because a
            // cancel+restart during the read would let this (old)
            // download write into the new one's files.
            check(guardedWrite { sink(buffer, read) }) {
                "Update download cancelled"
            }
            onProgress(total, maxBytes)
        }
        return total
    }

    private fun get(url: String, maxBytes: Long): ByteArray {
        val conn = open(url)
        try {
            val declared = conn.contentLengthLong
            if (declared > maxBytes) {
                throw UpdateException(UpdateFailure.TOO_LARGE)
            }
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                copyCapped(input, maxBytes, sink = { buf, n -> out.write(buf, 0, n) })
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

    /** ABIs the published APKs carry native libraries for. */
    internal val SUPPORTED_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64")

    /**
     * Pure: first supported ABI in the device's preference order,
     * or null when the device has none (e.g. 32-bit x86, which no
     * published APK can run on). Never guess a default ABI.
     */
    internal fun pickAbi(supportedAbis: List<String>): String? =
        supportedAbis.firstOrNull { it in SUPPORTED_ABIS }

    /** Outcome of an update check; failure is never "latest". */
    sealed interface CheckResult {
        data object Latest : CheckResult
        data class Available(val info: UpdateInfo) : CheckResult
        data class Failed(val failure: UpdateFailure, val httpCode: Int = 0) :
            CheckResult
    }

    /** Pure: version tag of a release JSON, or null if unusable. */
    internal fun parseReleaseVersion(json: String): String? {
        val version = Regex(""""tag_name"\s*:\s*"v?([^"]+)"""")
            .find(json)?.groupValues?.get(1) ?: return null
        return version.takeIf { VERSION_PATTERN.matches(it) }
    }

    /**
     * Blocking; call off the main thread. A newer release whose
     * assets cannot be used is [CheckResult.Failed], never
     * reported as "already latest".
     */
    fun checkResult(
        currentVersion: String,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
    ): CheckResult {
        val abi = pickAbi(supportedAbis)
            ?: return CheckResult.Failed(UpdateFailure.UNSUPPORTED_ABI)
        return try {
            val json = get(LATEST, MAX_JSON_BYTES.toLong()).decodeToString()
            val version = parseReleaseVersion(json)
                ?: return CheckResult.Failed(UpdateFailure.BAD_RELEASE)
            if (compareVersions(version, currentVersion) <= 0) {
                return CheckResult.Latest
            }
            val info = parseRelease(json, abi)
                ?: return CheckResult.Failed(UpdateFailure.BAD_RELEASE)
            CheckResult.Available(info)
        } catch (e: Exception) {
            val failure = classify(e)
            CheckResult.Failed(failure, (e as? UpdateException)?.httpCode ?: 0)
        }
    }

    /** Maps any updater exception to its plain-language reason. */
    internal fun classify(e: Throwable): UpdateFailure {
        var cause: Throwable? = e
        while (cause is java.util.concurrent.ExecutionException) {
            cause = cause.cause
        }
        return when (cause) {
            is UpdateException -> cause.failure
            is java.io.FileNotFoundException -> UpdateFailure.STORAGE
            is java.net.SocketTimeoutException,
            is java.net.UnknownHostException,
            is java.net.ConnectException -> UpdateFailure.NETWORK
            is java.io.IOException ->
                if (cause.message?.contains("No space") == true) {
                    UpdateFailure.STORAGE
                } else {
                    UpdateFailure.NETWORK
                }
            else -> when (cause?.message) {
                "Update URL not allowed", "Update redirect not allowed",
                "Too many update redirects", "Bad published checksum" ->
                    UpdateFailure.BAD_RELEASE
                "SHA-256 mismatch" -> UpdateFailure.CHECKSUM
                "Signing certificate mismatch" -> UpdateFailure.SIGNER_MISMATCH
                "Update is not newer than the installed app" ->
                    UpdateFailure.NOT_NEWER
                "Could not finalize update file" -> UpdateFailure.STORAGE
                else -> UpdateFailure.UNKNOWN
            }
        }
    }

    /** HTTP status carried by [e], unwrapping segment failures. */
    internal fun httpCodeOf(e: Throwable): Int {
        var cause: Throwable? = e
        while (cause is java.util.concurrent.ExecutionException) {
            cause = cause.cause
        }
        return (cause as? UpdateException)?.httpCode ?: 0
    }

    /** Pure: exact signer-set identity (order-free, non-empty). */
    internal fun sameSignerSet(
        current: Collection<String>,
        downloaded: Collection<String>,
    ): Boolean = current.isNotEmpty() && current.toSet() == downloaded.toSet()

    private data class ApkIdentity(
        val signerSha256: Set<String>,
        val versionCode: Long,
        val versionName: String,
    )

    /**
     * SHA-256 of every signer certificate of the installed app
     * ([apk] null) or of an APK file; empty when unreadable.
     * API 28+ uses apkContentsSigners (the exact set that signed
     * the contents); API 26/27 has no SigningInfo, so it uses the
     * legacy signatures array those versions enforce at install.
     * Both flags are requested on API 28+ because archive parsing
     * with only GET_SIGNING_CERTIFICATES returns a null
     * signingInfo on some Android versions.
     */
    @Suppress("DEPRECATION")
    internal fun signerSha256Set(context: Context, apk: File?): Set<String> {
        val pm = context.packageManager
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        val flags = if (modern) {
            PackageManager.GET_SIGNING_CERTIFICATES or
                PackageManager.GET_SIGNATURES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = runCatching {
            if (apk == null) {
                pm.getPackageInfo(context.packageName, flags)
            } else {
                pm.getPackageArchiveInfo(apk.absolutePath, flags)
            }
        }.getOrNull() ?: return emptySet()
        if (apk != null && info.packageName != context.packageName) {
            return emptySet()
        }
        val certs = if (modern) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        }
        if (certs.isNullOrEmpty()) return emptySet()
        return certs.map { sha256Hex(it.toByteArray()) }.toSet()
    }

    private fun identity(context: Context, apk: File?): ApkIdentity? {
        val pm = context.packageManager
        val info = runCatching {
            if (apk == null) {
                pm.getPackageInfo(context.packageName, 0)
            } else {
                pm.getPackageArchiveInfo(apk.absolutePath, 0)
            }
        }.getOrNull() ?: return null
        if (apk != null && info.packageName != context.packageName) return null
        val signers = signerSha256Set(context, apk)
        if (signers.isEmpty()) return null
        @Suppress("DEPRECATION")
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
        return ApkIdentity(signers, versionCode, info.versionName ?: "")
    }

    /** Splits [total] bytes into at most [parts] contiguous ranges. */
    internal fun segments(total: Long, parts: Int): List<Pair<Long, Long>> {
        if (total <= 0 || parts <= 1) return listOf(0L to total - 1)
        val size = (total + parts - 1) / parts
        return (0 until parts).mapNotNull { i ->
            val start = i * size
            if (start >= total) null else start to minOf(total - 1, start + size - 1)
        }
    }

    /**
     * Copies the already-downloaded prefix in [part] into the segment
     * files it overlaps, so a partial single-connection download can
     * still resume in parallel instead of forcing the slow path.
     * A segment that already holds at least the seeded bytes is left
     * alone (it may be further ahead from a parallel attempt).
     */
    internal fun seedSegments(
        part: File,
        ranges: List<Pair<Long, Long>>,
        files: List<File>,
        guardedWrite: (() -> Unit) -> Boolean = { write -> write(); true },
    ) {
        if (!part.isFile) return
        val prefix = part.length()
        if (prefix <= 0) return
        java.io.RandomAccessFile(part, "r").use { source ->
            ranges.forEachIndexed { i, (start, end) ->
                val overlap = minOf(end + 1, prefix) - start
                if (overlap <= 0) return@forEachIndexed
                if (files[i].isFile && files[i].length() >= overlap) {
                    return@forEachIndexed
                }
                // Opening truncates the segment file, so the whole
                // copy (open, write, close-flush) is one guarded
                // write: a superseded download must not truncate a
                // segment the new download is already using.
                val seeded = guardedWrite {
                    source.seek(start)
                    BufferedOutputStream(FileOutputStream(files[i]), 128 * 1024)
                        .use { output ->
                            val buf = ByteArray(128 * 1024)
                            var left = overlap
                            while (left > 0) {
                                val n = source.read(
                                    buf, 0,
                                    minOf(buf.size.toLong(), left).toInt(),
                                )
                                if (n < 0) break
                                output.write(buf, 0, n)
                                left -= n
                            }
                        }
                }
                if (!seeded) return
            }
        }
    }

    /**
     * Downloads the APK as parallel Range segments, each into its
     * own segment file in [dir]. A single TCP connection to the
     * release-asset host can be far slower than the device's link
     * (per-connection loss/throttling on long routes); parallel
     * segments use the available bandwidth. Segment files survive
     * interruption, so a later attempt resumes every segment from
     * the bytes already on disk instead of restarting at zero.
     * Each segment retries transient failures in place (resuming
     * from its own file) instead of discarding all parallel
     * progress into a slow single-connection restart. Returns the
     * segment files in order, or null only when the server does
     * not honour Range so the caller falls back to the
     * single-connection download; transient failure after retries
     * throws, keeping the segments for a fast parallel resume.
     */
    private fun downloadParallel(
        info: UpdateInfo,
        total: Long,
        dir: File,
        part: File,
        isCancelled: () -> Boolean,
        guardedWrite: (() -> Unit) -> Boolean,
        onBytes: (Long) -> Unit,
    ): List<File>? {
        val ranges = segments(total, PARALLEL_PARTS)
        val files = ranges.indices.map { i ->
            File(dir, "AG-Guard-${info.version}.apk.seg$i")
        }
        seedSegments(part, ranges, files, guardedWrite)
        // Bytes already on disk count toward progress immediately.
        var kept = 0L
        ranges.forEachIndexed { i, (start, end) ->
            val expected = end - start + 1
            var have = if (files[i].isFile) files[i].length() else 0L
            if (have > expected) {
                check(guardedWrite { files[i].delete() }) {
                    "Update download cancelled"
                }
                have = 0L
            }
            kept += have
        }
        onBytes(kept) // first call: kept bytes, before any new byte
        val rangeRefused = java.util.concurrent.atomic.AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(ranges.size)
        try {
            val futures = ranges.mapIndexed { i, (start, end) ->
                pool.submit(Callable<Boolean> {
                    val expected = end - start + 1
                    repeat(SEGMENT_ATTEMPTS) { attempt ->
                        if (isCancelled()) return@Callable false
                        val have = if (files[i].isFile) files[i].length() else 0L
                        if (have == expected) return@Callable true
                        try {
                            // Short read timeout per segment: a stalled
                            // segment retries in seconds, not a minute.
                            val conn = open(
                                info.apkUrl, start + have, end,
                                readTimeoutMs = 20_000,
                            )
                            try {
                                if (conn.responseCode != 206) {
                                    rangeRefused.set(true)
                                    return@Callable false
                                }
                                if (conn.contentLengthLong != expected - have) {
                                    throw java.io.IOException(
                                        "Segment length mismatch",
                                    )
                                }
                                conn.inputStream.use { input ->
                                    var output: BufferedOutputStream? = null
                                    check(guardedWrite {
                                        output = BufferedOutputStream(
                                            FileOutputStream(files[i], have > 0),
                                            128 * 1024,
                                        )
                                    }) { "Update download cancelled" }
                                    output!!.use { out ->
                                        copyCapped(input, expected, have,
                                            { buf, n ->
                                                out.write(buf, 0, n)
                                                // Flush inside the guard:
                                                // a buffered tail flushed
                                                // on close after a restart
                                                // would append stale bytes
                                                // to the new download.
                                                out.flush()
                                                onBytes(n.toLong())
                                            }, { _, _ -> }, isCancelled,
                                            guardedWrite)
                                    }
                                }
                                if (files[i].length() == expected) {
                                    return@Callable true
                                }
                            } finally { conn.disconnect() }
                        } catch (e: Exception) {
                            if (isCancelled()) return@Callable false
                            // Transient (stall, reset, HTTP error):
                            // resume this segment from its file.
                            if (attempt == SEGMENT_ATTEMPTS - 1) throw e
                        }
                    }
                    files[i].length() == expected
                })
            }
            var failure: Exception? = null
            val done = futures.map { future ->
                try {
                    future.get()
                } catch (e: Exception) {
                    if (failure == null) failure = e
                    false
                }
            }
            check(!isCancelled()) { "Update download cancelled" }
            if (done.all { it }) return files
            if (rangeRefused.get()) return null
            // Keep the segments: the next attempt resumes in
            // parallel instead of restarting on one connection.
            throw failure ?: IllegalStateException("Update segment failed")
        } finally { pool.shutdownNow() }
    }

    /**
     * Blocking download + verification. Returns verified APK file.
     * [onProgress] receives (bytes downloaded incl. resumed part,
     * total bytes or -1 when unknown, bytes/second this session).
     * An interrupted download keeps its .part file and the next
     * attempt resumes with a Range request instead of restarting;
     * the SHA-256 and signature checks still gate installation, and
     * a partial file is never installable.
     */
    fun downloadAndVerify(
        context: Context,
        info: UpdateInfo,
        isCancelled: () -> Boolean = { false },
        guardedWrite: (() -> Unit) -> Boolean = { write -> write(); true },
        onProgress: (Long, Long, Long) -> Unit = { _, _, _ -> },
    ): File {
        check(VERSION_PATTERN.matches(info.version)) { "Bad update version" }
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val file = File(dir, "AG-Guard-${info.version}.apk")
        val part = File(dir, "AG-Guard-${info.version}.apk.part")
        // The files must land directly inside the updates dir.
        check(file.canonicalFile.parentFile == dir.canonicalFile &&
            part.canonicalFile.parentFile == dir.canonicalFile) {
            "Update path escapes its directory"
        }
        val expected = get(info.sha256Url, MAX_SHA_BYTES.toLong())
            .decodeToString().trim().split(Regex("""\s+"""))
            .first().lowercase()
        check(SHA256_PATTERN.matches(expected)) { "Bad published checksum" }

        check(!isCancelled()) { "Update download cancelled" }
        var resumeFrom = if (part.isFile) part.length() else 0L
        if (resumeFrom > MAX_APK_BYTES) {
            check(guardedWrite { part.delete() }) {
                "Update download cancelled"
            }
            resumeFrom = 0L
        }
        val digest = MessageDigest.getInstance("SHA-256")
        if (resumeFrom > 0) {
            // Hash the kept prefix so the final digest covers the
            // whole file, exactly as a fresh download would.
            FileInputStream(part).use { input ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
        }
        val sessionBytes = AtomicLong(0)
        val reportLock = Any()
        var lastReport = 0L
        var lastReportBytes = 0L
        var speedEma = 0L
        fun report(downloaded: Long, total: Long) = synchronized(reportLock) {
            val now = System.nanoTime()
            if (now - lastReport < 250_000_000L && downloaded != total) return@synchronized
            // Recent-window speed (smoothed), not the session average:
            // the average hid stalls and the probe/checksum time.
            if (lastReport > 0L) {
                val seconds = (now - lastReport) / 1_000_000_000.0
                if (seconds > 0.05) {
                    val instant =
                        ((sessionBytes.get() - lastReportBytes) / seconds).toLong()
                    speedEma = if (speedEma == 0L) instant
                    else (speedEma + instant) / 2
                }
            }
            lastReport = now
            lastReportBytes = sessionBytes.get()
            onProgress(downloaded, total, speedEma)
        }
        var downloadedParallel = false
        // Parallel even with a partial file: seedSegments folds the
        // kept prefix into the segments. Gating this on resumeFrom
        // == 0 forced every resumed download onto one connection.
        run {
            // Probe the asset size with a 1-byte Range request; a
            // 206 reply also proves parallel segments will work.
            val probeTotal = runCatching {
                val probe = open(info.apkUrl, 0, 0)
                try {
                    if (probe.responseCode != 206) -1L else
                        probe.getHeaderField("Content-Range")
                            ?.substringAfterLast('/')?.toLongOrNull() ?: -1L
                } finally { probe.disconnect() }
            }.getOrDefault(-1L)
            if (probeTotal in 512 * 1024..MAX_PARALLEL_BYTES) {
                report(0, probeTotal)
                // Kept segment bytes are progress, not session speed.
                var keptBytes = -1L
                // Null only when Range is refused; a transient
                // segment failure throws and keeps its segments for
                // a parallel resume instead of a slow restart.
                val parts = downloadParallel(
                    info, probeTotal, dir, part, isCancelled, guardedWrite,
                ) { n ->
                    if (keptBytes < 0) keptBytes = n
                    else sessionBytes.addAndGet(n)
                    report(keptBytes + sessionBytes.get(), probeTotal)
                }
                check(!isCancelled()) { "Update download cancelled" }
                if (parts != null) {
                    digest.reset() // assembly hashes the whole file
                    var assembly: BufferedOutputStream? = null
                    check(guardedWrite {
                        assembly = BufferedOutputStream(
                            FileOutputStream(part), 128 * 1024,
                        )
                    }) { "Update download cancelled" }
                    assembly!!.use { output ->
                        val buf = ByteArray(128 * 1024)
                        for (segment in parts) {
                            FileInputStream(segment).use { input ->
                                while (true) {
                                    check(!isCancelled()) {
                                        "Update download cancelled"
                                    }
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    check(guardedWrite {
                                        digest.update(buf, 0, n)
                                        output.write(buf, 0, n)
                                        output.flush()
                                    }) { "Update download cancelled" }
                                }
                            }
                            check(guardedWrite { segment.delete() }) {
                                "Update download cancelled"
                            }
                        }
                    }
                    report(probeTotal, probeTotal)
                    downloadedParallel = true
                } else {
                    // Range not honoured: the single-connection
                    // path below still works.
                    sessionBytes.set(0)
                }
            }
        }
        if (!downloadedParallel) {
            val conn = open(info.apkUrl, resumeFrom)
            try {
                when {
                    conn.responseCode == 416 -> {
                        // Kept part no longer matches the asset; restart.
                        conn.disconnect()
                        check(guardedWrite { part.delete() }) {
                            "Update download cancelled"
                        }
                        return downloadAndVerify(
                            context, info, isCancelled, guardedWrite,
                            onProgress,
                        )
                    }
                    resumeFrom > 0 && conn.responseCode != 206 -> {
                        // Server ignored Range: start over from zero.
                        resumeFrom = 0L; digest.reset()
                    }
                }
                val declared = conn.contentLengthLong
                val total = if (declared >= 0) resumeFrom + declared else -1L
                if (total > MAX_APK_BYTES) {
                    throw UpdateException(UpdateFailure.TOO_LARGE)
                }
                report(resumeFrom, total)
                conn.inputStream.use { input ->
                    var output: BufferedOutputStream? = null
                    check(guardedWrite {
                        output = BufferedOutputStream(
                            FileOutputStream(part, resumeFrom > 0),
                            128 * 1024,
                        )
                    }) { "Update download cancelled" }
                    output!!.use { out ->
                        copyCapped(
                            input,
                            if (total >= 0) total else MAX_APK_BYTES,
                            resumeFrom,
                            { buf, n ->
                                digest.update(buf, 0, n)
                                out.write(buf, 0, n)
                                out.flush() // inside the guard, as above
                                sessionBytes.addAndGet(n.toLong())
                            },
                            { downloaded, _ -> report(downloaded, total) },
                            isCancelled,
                            guardedWrite,
                        )
                    }
                }
            } finally { conn.disconnect() }
        }

        val actual = digest.digest()
            .joinToString("") { "%02x".format(it) }
        if (actual != expected) {
            // Corrupt or stale partial: never resume from it again.
            // Guarded: a superseded download must not delete the
            // new download's partial file.
            guardedWrite { part.delete() }
            throw UpdateException(UpdateFailure.CHECKSUM)
        }
        var renamed = false
        check(guardedWrite { renamed = part.renameTo(file) }) {
            "Update download cancelled"
        }
        if (!renamed) throw UpdateException(UpdateFailure.STORAGE)
        try {
            val current = identity(context, null)
                ?: throw UpdateException(UpdateFailure.UNKNOWN)
            val downloaded = identity(context, file)
                ?: throw UpdateException(UpdateFailure.UNREADABLE_APK)
            if (!sameSignerSet(current.signerSha256, downloaded.signerSha256)) {
                throw UpdateException(UpdateFailure.SIGNER_MISMATCH)
            }
            if (downloaded.versionCode <= current.versionCode) {
                throw UpdateException(UpdateFailure.NOT_NEWER)
            }
        } catch (e: Exception) {
            runCatching { guardedWrite { file.delete() } }
            throw e
        }
        return file
    }

    /**
     * The already-downloaded APK for [version] in the app-private
     * update cache, re-verified locally (same package, full
     * signer set identical to the installed app, newer
     * versionCode, archive version name exactly [version]), or
     * null. This is what lets a verified download survive
     * process death during the system installer: the manual
     * install button comes back instead of the failure text
     * pointing at a button that no longer exists. The file was
     * SHA-256-verified against the published checksum when it
     * was downloaded and lives in app-private storage; the
     * signer/package/version re-check gates it again here.
     */
    fun verifiedCachedApk(context: Context, version: String): File? {
        if (!VERSION_PATTERN.matches(version)) return null
        val dir = File(context.cacheDir, "updates")
        val file = File(dir, "AG-Guard-$version.apk")
        if (!file.isFile) return null
        if (file.canonicalFile.parentFile != dir.canonicalFile) {
            return null
        }
        val current = identity(context, null) ?: return null
        val cached = identity(context, file) ?: return null
        if (!sameSignerSet(current.signerSha256, cached.signerSha256)) {
            return null
        }
        if (cached.versionCode <= current.versionCode) return null
        if (cached.versionName != version) return null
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
