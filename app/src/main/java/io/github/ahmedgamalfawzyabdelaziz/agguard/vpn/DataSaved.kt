package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import java.util.Locale

/**
 * Estimated internet data saved by blocking.
 *
 * Blocked requests never download, so their true size is unknowable;
 * this is an honest, documented estimate, not a measurement. Each
 * blocked event is credited with a conservative average payload for
 * an ad/tracker response that would otherwise have been fetched
 * (headers + body, compressed on the wire):
 *
 *  - DNS block: the connection never happens. Trackers/beacons are
 *    small, ad creatives larger; 20 KB is a deliberately modest mean.
 *  - TCP/SNI block: a connection to a known ad/tracker host was
 *    refused; such hosts typically serve heavier payloads: 40 KB.
 *  - HTTPS block: a concrete ad/tracker request inside an inspected
 *    connection was answered 403 instead of fetching it: 40 KB.
 *
 * Retry storms by SDKs therefore count multiple times, matching the
 * traffic that would really have been spent on those retries.
 */
object DataSaved {

    const val BYTES_PER_DNS_BLOCK: Long = 20L * 1024
    const val BYTES_PER_TCP_BLOCK: Long = 40L * 1024
    const val BYTES_PER_HTTPS_BLOCK: Long = 40L * 1024

    fun estimateBytes(
        blockedDns: Long,
        blockedTcpExcludingHttps: Long,
        blockedHttps: Long,
    ): Long =
        blockedDns.coerceAtLeast(0) * BYTES_PER_DNS_BLOCK +
            blockedTcpExcludingHttps.coerceAtLeast(0) * BYTES_PER_TCP_BLOCK +
            blockedHttps.coerceAtLeast(0) * BYTES_PER_HTTPS_BLOCK

    /** Human format: B / KB / MB / GB, one decimal from KB up. */
    fun format(bytes: Long): String {
        val value = bytes.coerceAtLeast(0)
        if (value < 1024) return "$value B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var scaled = value.toDouble()
        var unit = -1
        while (scaled >= 1024 && unit < units.lastIndex) {
            scaled /= 1024
            unit++
        }
        return String.format(Locale.US, "%.1f %s", scaled, units[unit])
    }
}
