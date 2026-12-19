package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import java.util.Locale
import kotlin.math.roundToLong

/**
 * Estimated internet data saved by blocking.
 *
 * Blocked requests never download, so their true size is unknowable;
 * this is a calibrated estimate with an explicit range, not a
 * measurement. Each blocked event is credited by category:
 *
 *  - HTTPS blocks know the request type (script/image/media/beacon…)
 *    from the inspected request, so they use that category's size.
 *  - DNS/TCP blocks only know the host, classified by host keywords
 *    (tracker/analytics hosts serve tiny beacons; ad/video hosts
 *    serve heavier creatives).
 *  - Category sizes start from conservative defaults and blend toward
 *    the observed average Content-Length of ALLOWED responses of the
 *    same category on this device (50/50 once enough samples exist,
 *    clamped so one huge download cannot inflate the estimate).
 *
 * The same host blocked twice within [DEDUPE_WINDOW_MS] (e.g. DNS
 * then the TCP retry) is credited once, avoiding double counting.
 * Retry storms minutes apart still count, matching real traffic.
 */
object DataSaved {

    enum class Category(val defaultBytes: Long) {
        BEACON(2L * 1024),
        SCRIPT(35L * 1024),
        IMAGE(25L * 1024),
        MEDIA(150L * 1024),
        DOCUMENT(60L * 1024),
        OTHER(20L * 1024),
    }

    const val DEDUPE_WINDOW_MS = 10_000L
    private const val MIN_SAMPLES = 5
    private const val MAX_OBSERVED = 2L * 1024 * 1024

    // Observed allowed-response sizes per category (EMA + count).
    private val observedAvg = DoubleArray(Category.entries.size)
    private val observedCount = LongArray(Category.entries.size)

    @Synchronized
    fun observeAllowed(category: Category, contentLength: Long) {
        if (contentLength <= 0 || contentLength > MAX_OBSERVED) return
        val i = category.ordinal
        observedCount[i]++
        // EMA capped influence: alpha shrinks as samples grow.
        val alpha = 1.0 / minOf(observedCount[i], 50L)
        observedAvg[i] += alpha * (contentLength - observedAvg[i])
    }

    @Synchronized
    fun calibratedBytes(category: Category): Long {
        val i = category.ordinal
        if (observedCount[i] < MIN_SAMPLES) return category.defaultBytes
        val blended = 0.5 * category.defaultBytes + 0.5 * observedAvg[i]
        return blended.roundToLong().coerceIn(
            1024L, category.defaultBytes * 4,
        )
    }

    @Synchronized
    fun calibrationSamples(): Long = observedCount.sum()

    /** Persist/restore calibration as "avg:count,..." per category. */
    @Synchronized
    fun encodeCalibration(): String = Category.entries.joinToString(",") {
        "${observedAvg[it.ordinal].roundToLong()}:${observedCount[it.ordinal]}"
    }

    @Synchronized
    fun decodeCalibration(raw: String?) {
        if (raw.isNullOrBlank()) return
        runCatching {
            raw.split(",").forEachIndexed { i, part ->
                if (i >= Category.entries.size) return@forEachIndexed
                val (avg, count) = part.split(":")
                observedAvg[i] = avg.toDouble().coerceIn(0.0, MAX_OBSERVED.toDouble())
                observedCount[i] = count.toLong().coerceAtLeast(0)
            }
        }
    }

    @Synchronized
    fun resetCalibrationForTest() {
        observedAvg.fill(0.0)
        observedCount.fill(0)
    }

    /** Category from an inspected request's resource type / path. */
    fun categoryForRequest(resourceType: String?, target: String?): Category {
        when (resourceType?.lowercase()) {
            "script" -> return Category.SCRIPT
            "image", "imageset" -> return Category.IMAGE
            "media" -> return Category.MEDIA
            "document", "subdocument" -> return Category.DOCUMENT
            "ping", "beacon" -> return Category.BEACON
            "xmlhttprequest", "fetch", "websocket" -> return Category.BEACON
        }
        val path = target?.substringBefore('?')?.lowercase().orEmpty()
        return when {
            path.endsWith(".js") || path.endsWith(".mjs") -> Category.SCRIPT
            path.endsWith(".png") || path.endsWith(".jpg") ||
                path.endsWith(".jpeg") || path.endsWith(".gif") ||
                path.endsWith(".webp") || path.endsWith(".svg") ->
                Category.IMAGE
            path.endsWith(".mp4") || path.endsWith(".webm") ||
                path.endsWith(".mp3") || path.endsWith(".m3u8") ->
                Category.MEDIA
            path.endsWith(".html") || path.endsWith(".htm") ->
                Category.DOCUMENT
            else -> Category.OTHER
        }
    }

    /** Category guessed from a blocked host name (DNS/TCP blocks). */
    fun categoryForHost(host: String?): Category {
        val h = host?.lowercase().orEmpty()
        return when {
            listOf(
                "analytics", "tracker", "tracking", "telemetry",
                "metrics", "beacon", "collect", "stats", "pixel",
            ).any { it in h } -> Category.BEACON
            listOf("video", "stream", "media", "cdn-ads").any { it in h } ->
                Category.MEDIA
            listOf("ads", "ad.", "adserver", "banner", "creative")
                .any { it in h } -> Category.IMAGE
            else -> Category.OTHER
        }
    }

    // Credits: DNS never connects (smallest), TCP/SNI refused a real
    // connection, HTTPS refused a concrete request (full category).
    fun dnsCredit(host: String?): Long =
        (calibratedBytes(categoryForHost(host)) * 0.6).roundToLong()
            .coerceAtLeast(1024L)

    fun tcpCredit(host: String?): Long =
        calibratedBytes(categoryForHost(host))

    fun httpsCredit(category: Category): Long = calibratedBytes(category)

    /** Conservative range around a point estimate: 0.5x .. 2x. */
    fun rangeFor(estimate: Long): Pair<Long, Long> =
        (estimate.coerceAtLeast(0) / 2) to (estimate.coerceAtLeast(0) * 2)

    /** Confidence label from calibration sample volume. */
    fun confidence(samples: Long): String = when {
        samples >= 200 -> "high"
        samples >= 30 -> "medium"
        else -> "low"
    }

    // Legacy aggregate (initial total from persisted counters). Uses
    // OTHER-category defaults; per-event credits above are primary.
    val BYTES_PER_DNS_BLOCK: Long get() = dnsCredit(null)
    val BYTES_PER_TCP_BLOCK: Long get() = tcpCredit(null)
    val BYTES_PER_HTTPS_BLOCK: Long get() = httpsCredit(Category.OTHER)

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
