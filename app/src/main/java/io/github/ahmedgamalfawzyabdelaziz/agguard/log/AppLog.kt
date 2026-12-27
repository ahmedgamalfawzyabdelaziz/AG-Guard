package io.github.ahmedgamalfawzyabdelaziz.agguard.log

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CaManager
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterLists
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tiny diagnostics log the user can share when something breaks.
 *
 * Design constraints (always-on, minimal resources):
 *  - Only lifecycle events and errors are recorded, never per-connection
 *    traffic, domains, URLs, or browsing history.
 *  - Single app-private file, capped at [MAX_BYTES]; oldest half is
 *    dropped when the cap is hit. No background threads, no polling.
 *  - Nothing leaves the device until the user taps "share" themselves.
 */
object AppLog {

    private const val FILE_NAME = "diagnostics.log"
    private const val HEV_LOG_NAME = "hev.log"
    private const val MAX_BYTES = 512 * 1024
    private const val REPORT_TAIL_BYTES = 512 * 1024
    // hev at warn still spams handshake lines; 200 lines is plenty and
    // keeps the app log (the useful part) from drowning.
    private const val HEV_REPORT_LINES = 200

    @Volatile
    private var logFile: File? = null
    @Volatile
    private var hevLogFile: File? = null

    fun init(context: Context) {
        logFile = File(context.filesDir, FILE_NAME)
        hevLogFile = File(context.filesDir, HEV_LOG_NAME)
        // Bound native log growth across restarts.
        runCatching {
            val f = hevLogFile!!
            if (f.exists() && f.length() > 256 * 1024) f.writeText("")
        }
    }

    fun hevLogPath(): String? = hevLogFile?.absolutePath

    @Synchronized
    fun log(tag: String, message: String, error: Throwable? = null) {
        Log.i(tag, message, error)
        val file = logFile ?: return
        try {
            if (file.exists() && file.length() > MAX_BYTES) {
                val text = file.readText()
                file.writeText(text.substring(text.length / 2))
            }
            val time = logTimeFormat.get().format(Date())
            val line = buildString {
                append(time).append(' ').append(tag).append(": ")
                    .append(sanitize(message))
                if (error != null) {
                    append(" | ").append(error.javaClass.name)
                        .append(": ").append(sanitize(error.message ?: ""))
                    error.stackTrace.take(6).forEach { append("\n    at ").append(it) }
                }
                append('\n')
            }
            file.appendText(line)
        } catch (_: Exception) {
            // Diagnostics must never break filtering.
        }
    }

    // IPv6 literals: bracketed, compressed (::), or full 8-group form.
    // Deliberately never matches clock times (12:20:00) or ratios.
    private val ipv6Pattern = Regex(
        """\[(?:[0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}(?::\d+)?\]""" +
            """|\b(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}\b""" +
            """|\b(?:[0-9a-f]{1,4}:){1,7}:(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){0,6})?\b""" +
            """|::(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){0,6})?\b""",
        RegexOption.IGNORE_CASE,
    )

    // Compiled once: sanitize runs on every log line, and building
    // these patterns per call was pure allocation churn.
    private val ipv4Pattern = Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""")
    // Final label must be alphabetic (a real TLD), so version
    // numbers like 0.13.2 in update diagnostics survive redaction.
    private val hostPattern =
        Regex(
            """\b[a-z0-9-]+(\.[a-z0-9-]+)*\.[a-z]{2,}\b""",
            RegexOption.IGNORE_CASE,
        )
    private val urlPattern = Regex("""https?://\S+""")
    private val legacyIpv4Pattern = Regex("""\b\d{1,3}(\.\d{1,3}){3}(:\d+)?\b""")
    private val legacyHostPattern = Regex(
        // Host with a real TLD, optional port, and any path /
        // query / fragment after it -- including a bare
        // ?query or #fragment with no path: the tail alone
        // can name the page or carry a token, so it goes
        // with the host.
        """\b(?:[a-z0-9-]+\.)+(?:com|net|org|io|eg|me|info|xyz|top|site|online|app|dev|co|gov|edu|tv|cc|ru|su|biz|name|pro|mobi|asia|tel|travel|club|vip|live|stream|video|today|world|life|fun|space|website|press|host|tech|store|shop|blog|news|media|agency|company|network|digital|email|group|finance|money|market|games|play|link|click|download|streaming|porn|adult|sex|xxx|cam|tube|de|fr|uk|us|ca|au|jp|cn|in|br|it|es|nl|se|no|fi|dk|pl|tr|sa|ae|qa|kw|ma|dz|tn|ly|sd|jo|lb|iq|ps|ye|om|bh)(?![a-z0-9-])(?::\d+)?(?:[/?#][^\s]*)?""",
        RegexOption.IGNORE_CASE,
    )

    // SimpleDateFormat is not thread-safe; one reused instance per
    // thread instead of a fresh formatter per log line / report.
    private val logTimeFormat: ThreadLocal<SimpleDateFormat> =
        ThreadLocal.withInitial {
            SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
        }
    private val readableFormat: ThreadLocal<SimpleDateFormat> =
        ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        }
    private val stampFormat: ThreadLocal<SimpleDateFormat> =
        ThreadLocal.withInitial {
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        }

    /** Strip IPs and host-like tokens from anything shareable. */
    internal fun sanitize(text: String): String = text
        .replace(ipv6Pattern, "<ip>")
        .replace(ipv4Pattern, "<ip>")
        .replace(hostPattern, "<host>")

    /**
     * Redacts explicit addresses from log lines written by older
     * versions (before write-time sanitizing covered every path):
     * URLs, IP addresses, and hostnames with a real TLD. Class names
     * and file names in stack traces survive, unlike the broad
     * write-time host pattern. Applied when a report is built, so an
     * upgraded install never shares a legacy address.
     */
    internal fun sanitizeLegacy(text: String): String = text
        .replace(urlPattern, "<url>")
        .replace(ipv6Pattern, "<ip>")
        .replace(legacyIpv4Pattern, "<ip>")
        .replace(legacyHostPattern, "<host>")

    private val timestampPrefix =
        Regex("""^(\d{2}-\d{2} \d{2}:\d{2}:\d{2}) """)

    private fun lineKey(line: String): String =
        line.replace(timestampPrefix, "")

    /**
     * Collapses runs of the same log line (ignoring its timestamp)
     * into one line with a repeat count and the last-seen time, so a
     * failure looping every few seconds does not bury the report.
     */
    internal fun collapseRepeated(lines: List<String>): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            var j = i + 1
            while (j < lines.size && lineKey(lines[j]) == lineKey(lines[i])) j++
            val count = j - i
            if (count == 1) {
                out += lines[i]
            } else {
                val lastTime = timestampPrefix.find(lines[j - 1])
                    ?.groupValues?.get(1)
                out += lines[i] + " (repeated ${count}x" +
                    (if (lastTime != null) ", last $lastTime" else "") + ")"
            }
            i = j
        }
        return out
    }

    /**
     * Most-repeated log lines anywhere in the tail (not only in a
     * row), with counts: the aggregate view of recurring errors.
     * Keys only — already sanitized by the caller, no addresses.
     */
    internal fun repeatedLines(
        lines: List<String>,
        minCount: Int = 3,
        maxEntries: Int = 10,
    ): List<Pair<String, Int>> =
        lines.map(::lineKey)
            .filter { it.isNotBlank() && !it.startsWith("    at ") }
            .groupingBy { it }.eachCount()
            .filterValues { it >= minCount }
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenBy { it.key })
            .take(maxEntries)
            .map { it.key.take(160) to it.value }

    private fun readableDate(epochMs: Long): String =
        if (epochMs > 0) readableFormat.get().format(Date(epochMs)) else "never"

    /** Full shareable report: device/app info, counters, and log tails. */
    fun buildReport(context: Context): String {
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (_: Exception) {
            "?"
        }
        val stats = FilterStats.state.value
        return buildString {
            appendLine("AG-Guard diagnostics")
            appendLine("report generated: ${readableDate(System.currentTimeMillis())}")
            appendLine("app version: $version")
            appendLine("android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("device: omitted for privacy")
            appendLine("filtering running: ${stats.running}")
            appendLine(
                "filtering desired (was on): " +
                    io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings
                        .wasFilteringOn(context),
            )
            val heartbeat = FilterStats.lastHeartbeatMs(context)
            appendLine(
                "last heartbeat: " + if (heartbeat > 0) {
                    readableFormat.get().format(Date(heartbeat))
                } else {
                    "never"
                },
            )
            appendLine(
                "session started: " +
                    if (stats.startedAtEpochMs > 0) {
                        readableDate(stats.startedAtEpochMs)
                    } else {
                        "not running / never"
                    },
            )
            appendLine(
                "counters recorded since: " +
                    readableDate(FilterStats.countersSinceMs(context)) +
                    " (totals may include earlier activity from " +
                    "before this date was recorded)",
            )
            appendLine("counters: allowed=${stats.totalAllowed} blocked=${stats.totalBlocked}")
            appendLine("  dns allowed=${stats.allowedDns} blocked=${stats.blockedDns}")
            appendLine("  tcp allowed=${stats.allowedTcp} blocked=${stats.blockedTcp}")
            appendLine("  https inspected=${stats.inspectedHttps} blocked=${stats.blockedHttps}")
            appendLine("estimated data saved: total=${stats.savedBytesTotal}B session=${stats.savedBytesSession}B")
            appendLine("blocklist rules: ${stats.blocklistRules}")
            val runtime = Runtime.getRuntime()
            appendLine(
                "heap: used=${(runtime.totalMemory() - runtime.freeMemory()) / 1048576}MB " +
                    "max=${runtime.maxMemory() / 1048576}MB",
            )
            appendLine("socks: " + io.github.ahmedgamalfawzyabdelaziz.agguard.socks.SocksServer.lastDiagnostics)
            appendLine("https bypassed hosts (pinning/CA rejected): ${stats.mitmBypassedHosts}")
            appendLine(
                "quicBlocked=${stats.quicBlocked} " +
                    "scriptletInjections=${stats.scriptletInjections} " +
                    "cosmeticInjections=${stats.cosmeticInjections} " +
                    "guardInjections=${stats.guardInjections} " +
                    "guardVersion=${io.github.ahmedgamalfawzyabdelaziz.agguard.filter.PopupGuard.VERSION} " +
                    "documentsSeen=${stats.documentsSeen} " +
                    "framesSeen=${stats.framesSeen} " +
                    "popupBlocked=${stats.popupBlocked} popupAllowed=${stats.popupAllowed} " +
                    "overlayRemoved=${stats.overlayRemoved} clickPassed=${stats.clickPassed} " +
                    "playForced=${stats.playForced} handlerDropped=${stats.handlerDropped} " +
                    "adultGuardInjections=${stats.adultGuardInjections} " +
                    "adultPage=${stats.adultPage} adultReported=${stats.adultReported} " +
                    "adultGuardRan=${stats.adultGuardRan} buttonRendered=${stats.buttonRendered} " +
                    "bfcacheRecheck=${stats.bfcacheRecheck} " +
                    "playRetry=${stats.playRetry} playStarted=${stats.playStarted} " +
                    "injectSkips=${stats.injectSkips} " +
                    "dnsLatencyAvgMs=" +
                    if (stats.dnsLatencyCount > 0) {
                        stats.dnsLatencyTotalMs / stats.dnsLatencyCount
                    } else {
                        -1
                    },
            )
            runCatching {
                appendLine(
                    "split tunneling excluded apps: " +
                        io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AppBypass
                            .loadExcluded(context).size,
                )
            }
            runCatching {
                val updatePrefs = context.getSharedPreferences(
                    "agguard_update", Context.MODE_PRIVATE,
                )
                val failure = updatePrefs.getString("last_failure", null)
                if (failure != null) {
                    appendLine(
                        "last update failure: stage=" +
                            "${updatePrefs.getString("last_failure_stage", "-")} " +
                            "reason=$failure " +
                            "from=${updatePrefs.getString("last_failure_from", "-")} " +
                            "to=${updatePrefs.getString("last_failure_to", "-")} " +
                            "variant=${updatePrefs.getString("last_failure_variant", "-")} " +
                            "http=${updatePrefs.getInt("last_failure_http", 0)} " +
                            "canInstall=${updatePrefs.getBoolean("last_failure_can_install", false)} " +
                            "api=${updatePrefs.getInt("last_failure_api", 0)} " +
                            "at=${readableDate(updatePrefs.getLong("last_failure_at", 0L))}",
                    )
                }
            }
            appendLine("mode: IPv4-only (IPv6 removed by design)")
            appendLine("network: ${networkSummary(context)}")
            runCatching {
                val ca = CaManager(context).status()
                appendLine(
                    "https inspection: enabled=${ca.inspectionEnabled} " +
                        "caGenerated=${ca.generated} caInstalled=${ca.installedInTrustStore} " +
                        "active=${ca.inspectionActive}",
                )
            }
            runCatching {
                for (status in FilterLists.status(context)) {
                    appendLine(
                        "filter list ${status.id.key}: enabled=${status.enabled} " +
                            "downloaded=${status.downloaded} rules=${status.ruleCount} " +
                            "lastUpdated=${readableDate(status.lastUpdatedEpochMs)}"
                    )
                }
                appendLine("user allowlist entries: ${FilterLists.userAllowlist(context).size}")
                if (FilterLists.degradedLists.isNotEmpty()) {
                    appendLine(
                        "degraded (skipped for memory): ${FilterLists.degradedLists}",
                    )
                }
            }
            stats.lastError?.let {
                appendLine("last error: ${sanitizeLegacy(it)}")
            }
            appendLine()
            val logLines = sanitizeLegacy(tail(logFile)).lines()
                .filter { it.isNotBlank() }
            val repeated = repeatedLines(logLines)
            if (repeated.isNotEmpty()) {
                appendLine("--- repeated log lines (count) ---")
                repeated.forEach { (line, count) ->
                    appendLine("${count}x $line")
                }
                appendLine()
            }
            appendLine("--- app log ---")
            appendLine(
                collapseRepeated(logLines).joinToString("\n")
                    .ifBlank { "(empty)" },
            )
            // hev log tail omitted: it contains destination addresses
            // (QC privacy). Error counts only.
            appendLine("hev tunnel log: omitted for privacy")
        }
    }

    /**
     * Writes the full report to a cache .txt file for sharing as a file
     * (copy/paste truncated the log in chat). Returns the file, or null.
     */
    fun writeReportFile(context: Context): File? = try {
        val stamp = stampFormat.get().format(Date())
        val dir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
        val file = File(dir, "AG-Guard-diagnostics-$stamp.txt")
        file.writeText(buildReport(context))
        file
    } catch (_: Exception) {
        null
    }

    /**
     * Underlying type/meteredness vs the VPN network's reported
     * meteredness (no SSID or addresses). A mismatch between the two
     * is exactly the "hotspot warning on plain Wi-Fi" report: the
     * tunnel was established on a metered network and stayed locked
     * metered after switching. meteredSource names the mechanism
     * (Builder.setMetered(false) = inherit from underlying).
     */
    private fun networkSummary(context: Context): String = try {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val networks = connectivity?.allNetworks
            ?.mapNotNull { network ->
                connectivity.getNetworkCapabilities(network)?.let { network to it }
            }
            ?: emptyList()
        val underlying = networks
            .filter { (_, caps) ->
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            }
            .maxByOrNull { (_, caps) ->
                (if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 2 else 0) +
                    (if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) 1 else 0)
            }
        val underlyingCaps = underlying?.second
        val vpnCaps = networks.firstOrNull { (_, caps) ->
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }?.second
        val properties = underlying?.first?.let { connectivity?.getLinkProperties(it) }
        val type = when {
            underlyingCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
            underlyingCaps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "mobile"
            underlyingCaps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "ethernet"
            else -> "other/none"
        }
        fun metered(caps: NetworkCapabilities?): String = when {
            caps == null -> "none"
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> "false"
            else -> "true"
        }
        "type=$type underlyingMetered=${metered(underlyingCaps)} " +
            "vpnMetered=${metered(vpnCaps)} meteredSource=inherited-underlying " +
            "dnsServers=${properties?.dnsServers?.size ?: 0} " +
            // getPrivateDnsServerName is API 28+ (NoSuchMethodError
            // is an Error and would escape the catch below).
            "privateDns=${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && properties?.privateDnsServerName != null) "on (bypasses DNS filtering)" else "off/auto"}"
    } catch (_: Exception) {
        "unknown"
    }

    private fun tailLines(file: File?, maxLines: Int): String {
        if (file == null || !file.exists()) return ""
        return try {
            val bytes = file.readBytes()
            val start = maxOf(0, bytes.size - REPORT_TAIL_BYTES)
            String(bytes, start, bytes.size - start, Charsets.UTF_8)
                .lines().takeLast(maxLines).joinToString("\n")
        } catch (_: Exception) {
            ""
        }
    }

    private fun tail(file: File?): String {
        if (file == null || !file.exists()) return ""
        return try {
            val bytes = file.readBytes()
            val start = maxOf(0, bytes.size - REPORT_TAIL_BYTES)
            String(bytes, start, bytes.size - start, Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }
}
