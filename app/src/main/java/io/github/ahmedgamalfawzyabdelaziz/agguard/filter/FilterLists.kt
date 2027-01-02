package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import android.content.Context
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Phase 3 downloadable filter lists.
 *
 * Lists are downloaded ON DEVICE from their official sources and are never
 * bundled in the APK/repo (AdGuard DNS Filter is GPL-3.0; StevenBlack hosts
 * is MIT — see NOTICE). The bundled 58-domain starter list stays as the
 * offline/first-run fallback so blocking never depends on a download.
 *
 * Update policy (lightweight): no WorkManager, no polling. A staleness check
 * runs when filtering starts, when the UI resumes, and — while filtering
 * keeps running — from one delayed handler armed for the moment the oldest
 * enabled list goes stale (v0.4.5: start/open checks alone never fired on
 * an always-on service that ran past 24h, nor on UI resume from recents).
 * Enabled lists older
 * than [STALE_AFTER_MS] are refreshed on a single background thread. The
 * download is a few MB at most, so it is allowed on any network (the user
 * switches between Wi-Fi and mobile data); a manual "update now" button is
 * in Settings. ETag/Last-Modified are honoured so unchanged lists cost a
 * 304. A failed or invalid download never replaces the working copy:
 * download to a temp file, parse-validate, then atomically rename.
 */
enum class FilterListKind { DOMAIN, CONTENT }

enum class FilterListId(
    val key: String,
    val displayName: String,
    val url: String,
    val defaultEnabled: Boolean,
    val kind: FilterListKind = FilterListKind.DOMAIN,
) {
    ADGUARD_DNS(
        key = "adguard_dns",
        displayName = "AdGuard DNS Filter",
        url = "https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt",
        defaultEnabled = true,
    ),
    STEVENBLACK(
        key = "stevenblack",
        displayName = "StevenBlack hosts",
        url = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts",
        defaultEnabled = false,
    ),
    // Popup/popunder ad domains (GPL-3.0, downloaded on device, never
    // bundled). The DNS lists above miss many rotating popup networks;
    // this targets that infrastructure specifically. It still cannot
    // stop popups opened by a site's own first-party script to a
    // domain no list knows yet — no network-layer blocker can.
    HAGEZI_POPUPADS(
        key = "hagezi_popupads",
        displayName = "HaGeZi Pop-Up Ads",
        url = "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/popupads.txt",
        defaultEnabled = true,
    ),
    // AdGuard Base filter (GPL-3.0, downloaded on device, never bundled):
    // full network URL rules ($popup, $third-party, $domain=, paths)
    // applied inside HTTPS inspection to every request (v0.5.0). This is
    // the layer that makes the AdGuard app kill popup pages a DNS-only
    // blocker cannot see. It is NOT merged into the DNS domain snapshot:
    // its rules are context-dependent (third-party/popup only) and
    // blocking those domains at DNS would overblock direct visits.
    // Cosmetic/scriptlet rules in it are counted and skipped until a
    // content-injection stage exists.
    ADGUARD_BASE(
        key = "adguard_base",
        displayName = "AdGuard Base filter (URL rules)",
        url = "https://filters.adtidy.org/extension/chromium/filters/2.txt",
        defaultEnabled = true,
        kind = FilterListKind.CONTENT,
    ),
    // v0.6.0 content lists (GPL-3.0, downloaded on device): the
    // AdGuard app's Annoyances subcategories as separate filters.
    // Popups default ON (the user's complaint); the rest default OFF,
    // matching his AdGuard config where the Annoyance master switch
    // was off, and keeping parse/memory cost opt-in.
    ADGUARD_POPUPS(
        key = "adguard_popups",
        displayName = "AdGuard Popups filter",
        url = "https://filters.adtidy.org/extension/chromium/filters/19.txt",
        defaultEnabled = true,
        kind = FilterListKind.CONTENT,
    ),
    ADGUARD_COOKIE(
        key = "adguard_cookie",
        displayName = "AdGuard Cookie Notices filter",
        url = "https://filters.adtidy.org/extension/chromium/filters/18.txt",
        defaultEnabled = false,
        kind = FilterListKind.CONTENT,
    ),
    ADGUARD_MOBILE_BANNERS(
        key = "adguard_mobile_banners",
        displayName = "AdGuard Mobile App Banners filter",
        url = "https://filters.adtidy.org/extension/chromium/filters/20.txt",
        defaultEnabled = false,
        kind = FilterListKind.CONTENT,
    ),
    ADGUARD_WIDGETS(
        key = "adguard_widgets",
        displayName = "AdGuard Widgets filter",
        url = "https://filters.adtidy.org/extension/chromium/filters/22.txt",
        defaultEnabled = false,
        kind = FilterListKind.CONTENT,
    ),
    ADGUARD_OTHER_ANNOYANCES(
        key = "adguard_other_annoyances",
        displayName = "AdGuard Other Annoyances filter",
        url = "https://filters.adtidy.org/extension/chromium/filters/21.txt",
        defaultEnabled = false,
        kind = FilterListKind.CONTENT,
    ),
    ADGUARD_SOCIAL(
        key = "adguard_social",
        displayName = "AdGuard Social Media filter",
        url = "https://filters.adtidy.org/extension/chromium/filters/4.txt",
        defaultEnabled = false,
        kind = FilterListKind.CONTENT,
    ),
    // Tracking protection (v0.9.1): EasyPrivacy replaces the
    // AdGuard Tracking Protection filter, whose 19MB / 552k-rule
    // file always exceeded the content-list cap and was skipped
    // on device — enabling it did nothing but waste a download.
    // EasyPrivacy measured 2026-12-18: 1.46MB / ~54.8k rules from
    // the official Adblock Plus downloads mirror, dual-licensed
    // GPL-3.0+ / CC BY-SA 3.0+, downloaded on device, never
    // bundled. The storage key stays "adguard_tracking" so an
    // existing enabled toggle (and its downloaded file slot)
    // carries over; the oversized old file is skipped by the cap
    // until the next update replaces it, and the truncated-list
    // guard already exempts oversized previous files.
    TRACKING_PROTECTION(
        key = "adguard_tracking",
        displayName = "Tracking protection (EasyPrivacy)",
        url = "https://easylist-downloads.adblockplus.org/easyprivacy.txt",
        defaultEnabled = false,
        kind = FilterListKind.CONTENT,
    ),
    // Language-specific (Liste AR, GPL-3.0): default ON, the user is
    // Arabic-speaking and had language-specific blocking on in AdGuard.
    LISTE_AR(
        key = "liste_ar",
        displayName = "Liste AR (Arabic)",
        url = "https://filters.adtidy.org/extension/chromium/filters/112.txt",
        defaultEnabled = true,
        kind = FilterListKind.CONTENT,
    ),
    // Browsing security: URLhaus malware hosts via the malware-filter
    // mirror (abuse.ch's own hostfile now needs an auth key). Domain
    // list, default ON like his AdGuard Browsing security toggle.
    BROWSING_SECURITY(
        key = "browsing_security",
        displayName = "Browsing security (URLhaus malware)",
        url = "https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-hosts-online.txt",
        defaultEnabled = true,
    ),
    // Adult-content domains (HaGeZi NSFW, GPL-3.0, downloaded on
    // device, never bundled). Default OFF: a personal choice.
    HAGEZI_NSFW(
        key = "hagezi_nsfw",
        displayName = "Block adult sites",
        url = "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/nsfw.txt",
        defaultEnabled = false,
    ),
    // Second adult source (StevenBlack porn-only hosts, ~77k domains,
    // MIT-licensed aggregator, downloaded on device, never bundled).
    // No own toggle: it follows HAGEZI_NSFW (see isEnabled), so the
    // single family-protection switch covers both lists and a host
    // missing from one source is usually caught by the other.
    STEVENBLACK_ADULT(
        key = "stevenblack_adult",
        displayName = "Block adult sites (extra source)",
        url = "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/porn-only/hosts",
        defaultEnabled = false,
    ),
}

data class FilterListStatus(
    val id: FilterListId,
    val enabled: Boolean,
    val ruleCount: Int,
    val lastUpdatedEpochMs: Long,
    val downloaded: Boolean,
)

object FilterLists {

    const val STALE_AFTER_MS = 24L * 60 * 60 * 1000
    private const val PREFS = "agguard_filter_lists"
    private const val STARTER_ASSET = "starter-blocklist.txt"
    private const val MAX_LIST_BYTES = 24 * 1024 * 1024
    // Content lists feed URL/cosmetic/scriptlet builders; an oversized
    // one evicts core rules at the caps and wastes parse time/memory
    // (the old 19MB tracking list was replaced for exactly this in
    // v0.9.1). Base is ~7.3MB, so 10MB leaves headroom.
    private const val MAX_CONTENT_LIST_BYTES = 10 * 1024 * 1024
    private const val MIN_VALID_RULES = 1_000
    internal const val MAX_LINE_LENGTH = 16_384
    private const val MAX_ADULT_REPORTS = 200
    private const val MAX_REPORT_PATH = 512
    private const val MAX_DOWNLOAD_MS = 5L * 60 * 1000
    private const val MAX_REDIRECTS = 5

    /**
     * A redirect target is honoured only over HTTPS on the list's
     * own host (each list's allowlist is its official source host);
     * a compromised/misconfigured source cannot bounce the download
     * to an arbitrary server. Returns the resolved URL or null.
     */
    internal fun allowedRedirect(fromUrl: String, location: String?): String? {
        if (location.isNullOrBlank()) return null
        val from = runCatching { URL(fromUrl) }.getOrNull() ?: return null
        val next = runCatching { URL(from, location) }.getOrNull() ?: return null
        return if (next.protocol == "https" && next.userInfo == null &&
            next.host.equals(from.host, ignoreCase = true)
        ) next.toString() else null
    }

    /**
     * Counts lines that look like filter rules. An HTML error page
     * served with HTTP 200 must not pass as a list, so markup lines
     * never count.
     */
    internal fun countRuleLines(lines: Sequence<String>): Int =
        lines.count { raw ->
            val line = raw.trim()
            line.isNotEmpty() && line.length <= MAX_LINE_LENGTH &&
                !line.startsWith("!") && !line.startsWith("#") &&
                !(line.startsWith("[") && line.endsWith("]")) &&
                '<' !in line && '>' !in line
        }

    /**
     * Download acceptance: at least [minRules] rules, and never a
     * collapse versus the previous copy (truncated/corrupt source).
     */
    internal fun isAcceptableRuleCount(
        parsedCount: Int,
        previousCount: Int,
        minRules: Int,
    ): Boolean = parsedCount >= minRules &&
        (previousCount <= 0 || parsedCount * 2 >= previousCount)
    private val HOST_PATTERN = Regex(
        "(?=.{1,253}$)[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?" +
            "(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+",
    )

    /** Shared snapshot used by the VPN service; UI updates swap it live. */
    val holder = BlocklistHolder()

    /** URL rules from the AdGuard Base filter, for HTTPS inspection. */
    val urlRuleHolder = UrlRuleSetHolder()

    /** Scriptlet rules from the AdGuard Base filter (v0.5.1). */
    val scriptletHolder = ScriptletSetHolder()

    /** Cosmetic (##) rules from content lists (v0.6.0). */
    val cosmeticHolder = CosmeticSetHolder()

    /** Adult list alone, so MITM can show a gentle adult-block page. */
    val adultHolder = BlocklistHolder()

    fun isAdultBlocked(host: String): Boolean =
        !isUserAllowed(host) && adultHolder.isBlocked(host)

    // Pages the user reported via the in-page button (v0.8.4):
    // "host/path" patterns, stored locally only. A mixed host is
    // never blocked wholesale; only the reported page pattern is.
    // Insertion-ordered for FIFO eviction at the cap below.
    @Volatile
    private var adultReportedPages: List<String> = emptyList()
    @Volatile
    private var appContextRef: Context? = null

    fun reportAdultPage(host: String, path: String) {
        val cleanHost = host.trim().lowercase().removeSuffix(".")
        val cleanPath = path.substringBefore('?').ifBlank { "/" }
        // Validate shape before anything is stored (v0.9.0): a real
        // hostname, a bounded absolute path with no controls/spaces.
        if (!HOST_PATTERN.matches(cleanHost)) return
        if (cleanPath.length > MAX_REPORT_PATH || !cleanPath.startsWith("/") ||
            cleanPath.any { it <= ' ' || it == '\u007f' || it == '\\' }
        ) return
        val entry = "$cleanHost$cleanPath"
        if (entry in adultReportedPages) return
        // FIFO cap: oldest reports fall off, store can never grow
        // unboundedly even if beacons are spammed.
        adultReportedPages =
            (adultReportedPages + entry).takeLast(MAX_ADULT_REPORTS)
        appContextRef?.let {
            prefs(it).edit()
                .putStringSet("adult_reported_pages", adultReportedPages.toSet())
                .apply()
        }
    }

    fun isAdultReportedPage(host: String, path: String): Boolean {
        val cleanHost = host.lowercase().removeSuffix(".")
        if (isUserAllowed(cleanHost)) return false
        val cleanPath = path.substringBefore('?').ifBlank { "/" }
        return adultReportedPages.any { pattern ->
            val pHost = pattern.substringBefore('/')
            val pPath = pattern.substring(pHost.length)
            // Segment-boundary match: reporting /watch must not
            // block /watchtower; subpaths of the reported page do.
            (cleanHost == pHost || cleanHost.endsWith(".$pHost")) &&
                (cleanPath == pPath || cleanPath.startsWith(
                    if (pPath.endsWith("/")) pPath else "$pPath/",
                ))
        }
    }

    /** True while adult blocking is on and a list is loaded. */
    fun isAdultBlockingActive(): Boolean =
        adultHolder.current().blockedCount > 0

    // User allowlist wins over every layer (QC v0.6.0): it already
    // beat DNS/SNI via the merged snapshot; URL rules and injection
    // must honour it too. Hosts are checked against the allowlist
    // snapshot the domain layer uses.
    @Volatile
    private var userAllowedHosts: Set<String> = emptySet()

    fun isUserAllowed(host: String): Boolean {
        var current = host.lowercase().removeSuffix(".")
        while (true) {
            if (current in userAllowedHosts) return true
            val dot = current.indexOf('.')
            if (dot < 0) return false
            current = current.substring(dot + 1)
        }
    }

    fun isUrlBlocked(request: UrlRequest): Boolean =
        !isUserAllowed(request.host) &&
            (request.refererHost == null || !isUserAllowed(request.refererHost)) &&
            urlRuleHolder.isBlocked(request)

    fun scriptletsFor(host: String): List<Scriptlet> =
        if (isUserAllowed(host)) emptyList() else scriptletHolder.forHost(host)

    fun cosmeticFor(
        host: String,
        includeGeneric: Boolean = true,
    ): List<String> =
        if (isUserAllowed(host)) {
            emptyList()
        } else {
            cosmeticHolder.selectorsFor(host, includeGeneric)
        }

    private val updateExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "agguard-list-update").apply { isDaemon = true }
    }
    private val updating = AtomicBoolean(false)
    private val pendingUpdates = mutableSetOf<FilterListId>()
    private val pendingCallbacks = mutableListOf<(Boolean) -> Unit>()

    // Parsed-snapshot cache key: enabled lists + file stamps + allowlist.
    // v0.3.0 reparsed ~290k rules on every UI open / toggle / update check
    // (log: "Loaded 290318" 8x in 90 seconds), churning tens of MB each
    // time until the process was killed in the background. Reloads with an
    // unchanged key are now no-ops.
    // Domain snapshot and URL/scriptlet rules cache separately
    // (v0.5.1): toggling the Base list must not reparse 300k domain
    // rules, and toggling a domain list must not reparse Base. In
    // v0.5.0 every toggle reparsed everything (~8s for Base alone on
    // device) and the URL rules only swapped midway through, so
    // turning Base off appeared to do nothing until filtering was
    // restarted.
    @Volatile
    private var loadedDomainKey: String? = null
    @Volatile
    private var loadedUrlKey: String? = null
    private val reloadLock = Any()

    // Lists skipped by the last load because of memory pressure
    // (v0.6.3): surfaced in diagnostics instead of crashing.
    // Content and domain phases degrade independently; neither may
    // overwrite the other's notice.
    @Volatile
    private var contentDegradedLists: List<String> = emptyList()

    @Volatile
    private var domainDegradedLists: List<String> = emptyList()

    val degradedLists: List<String>
        get() = (contentDegradedLists + domainDegradedLists).distinct()

    // Coalesced async reload: toggling several lists in a row used to
    // queue a full reparse per toggle, old+new snapshots alive each
    // time, until the heap gave up (device OOM 2026-12-16).
    private val reloadExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "agguard-list-reload").apply { isDaemon = true }
    }
    private val reloadQueued = AtomicBoolean(false)
    private val reloadDirty = AtomicBoolean(false)

    fun reloadAsync(context: Context) {
        val appContext = context.applicationContext
        reloadDirty.set(true)
        if (!reloadQueued.compareAndSet(false, true)) return
        try {
            reloadExecutor.execute {
                try {
                    while (reloadDirty.getAndSet(false)) {
                        runCatching { reload(appContext) }
                            .onFailure {
                                AppLog.log(
                                    "FilterLists",
                                    "Reload failed: ${it.javaClass.simpleName}",
                                )
                            }
                    }
                } finally {
                    reloadQueued.set(false)
                    if (reloadDirty.get()) reloadAsync(appContext)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            reloadQueued.set(false)
        }
    }

    private fun stamp(context: Context, id: FilterListId): String {
        val file = listFile(context, id)
        return "${id.key}=${isEnabled(context, id)}:" +
            "${if (file.exists()) file.length() else -1L}:" +
            "${if (file.exists()) file.lastModified() else -1L};"
    }

    private fun domainKey(context: Context): String = buildString {
        for (id in FilterListId.entries) {
            if (id.kind == FilterListKind.DOMAIN) append(stamp(context, id))
        }
        append("allow=").append(userAllowlist(context).hashCode())
    }

    private fun urlKey(context: Context): String = buildString {
        for (id in FilterListId.entries) {
            if (id.kind == FilterListKind.CONTENT) append(stamp(context, id))
        }
    }

    fun isStale(lastUpdatedEpochMs: Long, nowEpochMs: Long): Boolean =
        lastUpdatedEpochMs <= 0L || nowEpochMs - lastUpdatedEpochMs >= STALE_AFTER_MS

    /** Retry cadence when a list is already stale (download may have failed). */
    const val RETRY_AFTER_MS = 60L * 60 * 1000

    /**
     * Delay until the next staleness check is due, given enabled lists'
     * last-updated stamps. Already stale (or never downloaded) retries in
     * [RETRY_AFTER_MS] — the check that armed this timer just attempted an
     * update, so an hourly retry covers failures without hammering.
     */
    fun nextCheckDelayMs(updatedEpochMs: List<Long>, nowEpochMs: Long): Long {
        if (updatedEpochMs.isEmpty()) return STALE_AFTER_MS
        val soonest = updatedEpochMs.minOf { it + STALE_AFTER_MS - nowEpochMs }
        return if (soonest <= 0L) RETRY_AFTER_MS else soonest
    }

    fun nextCheckDelayMs(context: Context): Long {
        val appContext = context.applicationContext
        val stamps = FilterListId.entries
            .filter { isEnabled(appContext, it) }
            .map { prefs(appContext).getLong("updated_${it.key}", 0L) }
        return nextCheckDelayMs(stamps, System.currentTimeMillis())
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun listFile(context: Context, id: FilterListId): File =
        File(File(context.filesDir, "filterlists").apply { mkdirs() }, "${id.key}.txt")

    fun isEnabled(context: Context, id: FilterListId): Boolean =
        if (id == FilterListId.STEVENBLACK_ADULT) {
            // Follows the single adult-blocking switch.
            prefs(context).getBoolean(
                "enabled_${FilterListId.HAGEZI_NSFW.key}",
                FilterListId.HAGEZI_NSFW.defaultEnabled,
            )
        } else {
            prefs(context).getBoolean("enabled_${id.key}", id.defaultEnabled)
        }

    fun setEnabled(context: Context, id: FilterListId, enabled: Boolean) {
        prefs(context).edit().putBoolean("enabled_${id.key}", enabled).apply()
        if (id.kind == FilterListKind.CONTENT && !enabled &&
            FilterListId.entries.none {
                it.kind == FilterListKind.CONTENT && isEnabled(context, it)
            }
        ) {
            // Immediate effect, before any reparse: content filtering
            // stops now, no filtering restart needed.
            urlRuleHolder.update(UrlRuleSet.EMPTY)
            scriptletHolder.update(ScriptletSet.EMPTY)
            cosmeticHolder.update(CosmeticSet.EMPTY)
            loadedUrlKey = urlKey(context)
        }
        reloadAsync(context)
        if (enabled) updateIfStale(context)
    }

    fun status(context: Context): List<FilterListStatus> {
        val p = prefs(context)
        return FilterListId.entries.map { id ->
            FilterListStatus(
                id = id,
                enabled = isEnabled(context, id),
                ruleCount = p.getInt("rules_${id.key}", 0),
                lastUpdatedEpochMs = p.getLong("updated_${id.key}", 0L),
                downloaded = listFile(context, id).exists(),
            )
        }
    }

    // ------------------------------------------------------------ allowlist

    fun userAllowlist(context: Context): List<String> =
        (prefs(context).getStringSet("user_allowlist", emptySet()) ?: emptySet())
            .sorted()

    /** Returns the normalized domain added, or null if invalid. */
    fun addToAllowlist(context: Context, raw: String): String? {
        val domain = Blocklist.normalize(raw) ?: return null
        val current = userAllowlist(context).toMutableSet()
        current += domain
        prefs(context).edit().putStringSet("user_allowlist", current).apply()
        reload(context)
        return domain
    }

    /**
     * Backup restore: applies list toggles + allowlist in one write and
     * one coalesced reload (instead of a reload per toggle). Unknown
     * keys are ignored here too — SettingsBackup already validated.
     * Newly enabled lists download via the usual staleness path.
     */
    fun applyBackup(
        context: Context,
        enabledByKey: Map<String, Boolean>,
        allowlist: List<String>,
    ) {
        val editor = prefs(context).edit()
        for (id in FilterListId.entries) {
            val enabled = enabledByKey[id.key] ?: continue
            if (id == FilterListId.STEVENBLACK_ADULT) continue
            editor.putBoolean("enabled_${id.key}", enabled)
        }
        editor.putStringSet("user_allowlist", allowlist.toSet())
        editor.apply()
        reloadAsync(context)
        updateIfStale(context)
    }

    fun removeFromAllowlist(context: Context, domain: String) {
        val current = userAllowlist(context).toMutableSet()
        current -= domain
        prefs(context).edit().putStringSet("user_allowlist", current).apply()
        reload(context)
    }

    // --------------------------------------------------------------- loading

    /**
     * Rebuilds the merged snapshot: bundled starter + every enabled
     * downloaded list + user allowlist (always wins). Atomic swap via
     * [holder]; safe to call from any thread. Returns the merged list.
     */
    /**
     * Loads the merged snapshot only if inputs changed since last load;
     * otherwise returns the cached snapshot untouched. This is what UI
     * open / service start must call — never a blind reparse.
     */
    fun ensureLoaded(context: Context): Blocklist {
        if (domainKey(context) == loadedDomainKey &&
            urlKey(context) == loadedUrlKey
        ) {
            return holder.current()
        }
        return reload(context)
    }

    /**
     * Streams every enabled content list file line by line into the
     * three builders in ONE pass. v0.6.2 read all lists into one
     * ArrayList<String> (~250k lines), parsed it three times, and
     * kept the old snapshot alive throughout — with every filter on
     * that exceeded the 256MB heap and crashed on start.
     * Default-on lists parse first so caps/degradation drop optional
     * lists before core ones.
     */
    private fun loadContent(
        context: Context,
        includeOptional: Boolean,
    ): Triple<UrlRuleSet, ScriptletSet, CosmeticSet> {
        val url = UrlRuleSet.builder()
        val scriptlets = ScriptletSet.builder()
        val cosmetic = CosmeticSet.Builder()
        val ids = FilterListId.entries
            .filter { it.kind == FilterListKind.CONTENT && isEnabled(context, it) }
            .filter { includeOptional || it.defaultEnabled }
            // Core first, optional last: caps drop optional rules,
            // never Base.
            .sortedBy {
                when {
                    it == FilterListId.ADGUARD_BASE -> 0
                    it.defaultEnabled -> 1
                    else -> 2
                }
            }
        for (id in ids) {
            val file = listFile(context, id)
            if (!file.exists()) continue
            if (file.length() > MAX_CONTENT_LIST_BYTES) {
                AppLog.log(
                    "FilterLists",
                    "Skipping oversized content list ${id.key}: " +
                        "${file.length()} bytes over $MAX_CONTENT_LIST_BYTES cap",
                )
                continue
            }
            runCatching {
                file.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        url.add(line)
                        scriptlets.add(line)
                        cosmetic.add(line)
                    }
                }
            }.onFailure {
                if (it is OutOfMemoryError) throw it
                AppLog.log(
                    "FilterLists",
                    "Could not load ${id.key}: ${it.javaClass.simpleName}",
                )
            }
        }
        return Triple(url.build(), scriptlets.build(), cosmetic.build())
    }

    fun reload(context: Context): Blocklist = synchronized(reloadLock) {
        loadContentPhase(context)
        loadDomainPhase(context)
    }

    /**
     * Domain snapshot only (starter + domain lists + allowlist),
     * skipping the slower content-rule parse. The VPN start path
     * uses this so DNS/SNI blocking is up before content rules
     * finish loading asynchronously; holders swap atomically, so
     * traffic never sees a half-loaded set.
     */
    fun ensureDomainsLoaded(context: Context): Blocklist =
        synchronized(reloadLock) { loadDomainPhase(context) }

    /** Content rules (URL/scriptlet/cosmetic). Call with reloadLock held. */
    private fun loadContentPhase(context: Context) {
        val uKey = urlKey(context)
        if (uKey == loadedUrlKey) return
        // Content rules first in a full reload: a list toggle takes
        // effect before the (slower) domain snapshot rebuild. Memory
        // pressure degrades in tiers — optional lists first, then
        // keep the previous snapshot — and never crashes the process.
        var degraded = emptyList<String>()
        val loaded = try {
            loadContent(context, includeOptional = true)
        } catch (_: OutOfMemoryError) {
            degraded = FilterListId.entries
                .filter {
                    it.kind == FilterListKind.CONTENT &&
                        !it.defaultEnabled && isEnabled(context, it)
                }
                .map { it.key }
            AppLog.log(
                "FilterLists",
                "Out of memory loading content lists; " +
                    "skipping optional lists $degraded",
            )
            System.gc()
            try {
                loadContent(context, includeOptional = false)
            } catch (_: OutOfMemoryError) {
                // Core failed too: the notice must name every enabled
                // content list, not only the optional ones.
                degraded = FilterListId.entries
                    .filter {
                        it.kind == FilterListKind.CONTENT &&
                            isEnabled(context, it)
                    }
                    .map { it.key }
                AppLog.log(
                    "FilterLists",
                    "Out of memory loading core content lists; " +
                        "keeping previous rules",
                )
                null
            }
        }
        if (loaded != null) {
            val (urlRules, scriptlets, cosmetic) = loaded
            urlRuleHolder.update(urlRules)
            scriptletHolder.update(scriptlets)
            cosmeticHolder.update(cosmetic)
            val dropped = urlRules.droppedCount +
                scriptlets.droppedCount + cosmetic.droppedCount
            AppLog.log(
                "FilterLists",
                "URL rules: ${urlRules.supportedCount} supported / " +
                    "${urlRules.unsupportedCount} unsupported " +
                    "(cosmetic/regex/behaviour), " +
                    "scriptlets: ${scriptlets.supportedCount}, " +
                    "cosmetic: ${cosmetic.supportedCount} " +
                    "(generic ${cosmetic.genericCount})" +
                    if (dropped > 0) ", dropped over cap: $dropped" else "",
            )
        }
        contentDegradedLists = degraded
        // Mark loaded on degradation only when something is actually
        // serving: if the first load OOMed to zero rules, leave the
        // key unmarked so the next start/open retries instead of
        // running forever with no content rules. With a previous
        // snapshot serving, marking avoids an OOM retry loop.
        val serving = urlRuleHolder.current().supportedCount > 0 ||
            scriptletHolder.current().supportedCount > 0 ||
            cosmeticHolder.current().supportedCount > 0
        if (loaded != null || serving) {
            loadedUrlKey = uKey
        }
    }

    /**
     * Parses the domain snapshot at one memory tier:
     * 0 = every enabled list, 1 = default-enabled lists only,
     * 2 = bundled starter only. Throws OutOfMemoryError upward.
     * The adult snapshot reuses the already-parsed adult parts
     * instead of parsing those files a second time.
     */
    private fun loadDomains(context: Context, tier: Int): Blocklist {
        val parts = ArrayList<Blocklist>()
        val parsedById = HashMap<FilterListId, Blocklist>()
        runCatching {
            val lines = context.assets.open(STARTER_ASSET)
                .bufferedReader().use { it.readLines() }
            parts += Blocklist.parse(lines)
        }
        if (tier < 2) {
            for (id in FilterListId.entries) {
                if (id.kind == FilterListKind.CONTENT) continue
                if (!isEnabled(context, id)) continue
                if (tier == 1 && !id.defaultEnabled) continue
                val file = listFile(context, id)
                if (!file.exists()) continue
                runCatching {
                    val parsed = file.bufferedReader()
                        .useLines { Blocklist.parse(it.asIterable()) }
                    parts += parsed
                    parsedById[id] = parsed
                }.onFailure {
                    if (it is OutOfMemoryError) throw it
                    AppLog.log(
                        "FilterLists",
                        "Could not load ${id.key}: ${it.javaClass.simpleName}",
                    )
                }
            }
        }
        val adultParts = listOf(
            FilterListId.HAGEZI_NSFW, FilterListId.STEVENBLACK_ADULT,
        ).mapNotNull { parsedById[it] }
        // A degraded tier skips the (non-default) adult lists; it
        // must not wipe a previously serving adult snapshot. Only a
        // full tier-0 load may legitimately clear it (adult off).
        if (adultParts.isNotEmpty()) {
            adultHolder.update(Blocklist.merge(adultParts, emptyList()))
        } else if (tier == 0) {
            adultHolder.update(Blocklist.EMPTY)
        }
        userAllowedHosts = userAllowlist(context).toSet()
        appContextRef = context.applicationContext
        adultReportedPages = (prefs(context)
            .getStringSet("adult_reported_pages", emptySet())
            ?: emptySet()).take(MAX_ADULT_REPORTS)
        return Blocklist.merge(
            parts,
            userAllowlist(context) + PushAllowlist.LIST_PROTECTED_DOMAINS,
        )
    }

    /** Domain snapshot with OOM tiers. Call with reloadLock held. */
    private fun loadDomainPhase(context: Context): Blocklist {
        val dKey = domainKey(context)
        if (dKey == loadedDomainKey) return holder.current()
        var tier = 0
        val merged = try {
            loadDomains(context, tier = 0)
        } catch (_: OutOfMemoryError) {
            if (holder.current().blockedCount > 0) {
                // A previous snapshot is serving: keep it and mark
                // loaded so we do not OOM-retry on every open. The
                // enabled lists that did not apply are named in the
                // degraded notice, never silently dropped.
                domainDegradedLists = FilterListId.entries
                    .filter {
                        it.kind != FilterListKind.CONTENT &&
                            isEnabled(context, it)
                    }
                    .map { it.key }
                AppLog.log(
                    "FilterLists",
                    "Out of memory loading domain lists; " +
                        "keeping previous snapshot",
                )
                loadedDomainKey = dKey
                return holder.current()
            }
            // First load with nothing serving must not settle on
            // zero rules: degrade to default lists, then starter.
            AppLog.log(
                "FilterLists",
                "Out of memory on first domain load; " +
                    "retrying with default lists only",
            )
            System.gc()
            try {
                tier = 1
                loadDomains(context, tier = 1)
            } catch (_: OutOfMemoryError) {
                AppLog.log(
                    "FilterLists",
                    "Out of memory with default lists; starter only",
                )
                System.gc()
                try {
                    tier = 2
                    loadDomains(context, tier = 2)
                } catch (_: OutOfMemoryError) {
                    null
                }
            }
        }
        if (merged == null || merged.blockedCount == 0) {
            // Nothing serving and nothing loaded: do NOT mark the
            // key, so the next start/open retries the full load.
            AppLog.log(
                "FilterLists",
                "Domain load produced no rules; will retry next start",
            )
            return holder.current()
        }
        // Degraded tier: name the skipped enabled lists in the same
        // notice content degradation uses; marking loaded (below)
        // avoids an OOM retry loop, a toggle/update/process restart
        // retries the full load.
        domainDegradedLists = if (tier == 0) {
            emptyList()
        } else {
            FilterListId.entries
                .filter {
                    it.kind != FilterListKind.CONTENT &&
                        isEnabled(context, it) &&
                        (tier == 2 || !it.defaultEnabled)
                }
                .map { it.key }
        }
        holder.update(merged)
        FilterStats.onRulesUpdated(merged.blockedCount, merged.allowedCount)
        AppLog.log(
            "FilterLists",
            "Loaded ${merged.blockedCount} blocked / ${merged.allowedCount} allowed",
        )
        loadedDomainKey = dKey
        return merged
    }

    // -------------------------------------------------------------- updating

    /** Fire-and-forget staleness check; never blocks the caller. */
    fun updateIfStale(context: Context) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        val stale = FilterListId.entries.filter { id ->
            isEnabled(appContext, id) &&
                isStale(prefs(appContext).getLong("updated_${id.key}", 0L), now)
        }
        if (stale.isEmpty()) return
        AppLog.log(
            "FilterLists",
            "Auto-update check: stale=${stale.map { it.key }}",
        )
        updateAsync(appContext, stale)
    }

    /** Manual update of all enabled lists; [onDone] runs on the worker thread. */
    fun updateNow(context: Context, onDone: (Boolean) -> Unit = {}) {
        val appContext = context.applicationContext
        val enabled = FilterListId.entries.filter { isEnabled(appContext, it) }
        if (enabled.isEmpty()) {
            onDone(false)
            return
        }
        updateAsync(appContext, enabled, onDone)
    }

    private fun updateAsync(
        context: Context,
        ids: List<FilterListId>,
        onDone: (Boolean) -> Unit = {},
    ) {
        if (!updating.compareAndSet(false, true)) {
            // QC: queue, don't drop (a dropped stale check waited 24h).
            // Queue the callback too: reporting failure now while
            // the update actually runs later made the UI flash
            // "done" instantly (field report v0.7.5).
            synchronized(pendingUpdates) {
                pendingUpdates += ids
                pendingCallbacks += onDone
            }
            return
        }
        try {
            updateExecutor.execute {
            var anySuccess = false
            try {
                for (id in ids) {
                    if (download(context, id)) anySuccess = true
                }
                if (anySuccess) reload(context)
            } catch (e: OutOfMemoryError) {
                // v0.6.2: this escaped and killed the process on
                // start with every filter enabled.
                AppLog.log("FilterLists", "Out of memory during list update; keeping current lists")
            } finally {
                updating.set(false)
                onDone(anySuccess)
                val queued: List<FilterListId>
                val callbacks: List<(Boolean) -> Unit>
                synchronized(pendingUpdates) {
                    queued = pendingUpdates.toList().also { pendingUpdates.clear() }
                    callbacks = pendingCallbacks.toList().also { pendingCallbacks.clear() }
                }
                if (queued.isNotEmpty()) {
                    updateAsync(context, queued) { ok -> callbacks.forEach { it(ok) } }
                } else {
                    callbacks.forEach { it(anySuccess) }
                }
            }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            updating.set(false)
            onDone(false)
        }
    }

    /**
     * Downloads one list with conditional-request headers, validates it by
     * parsing, and only then replaces the stored copy. Returns true when a
     * new (or confirmed-current) copy is in place.
     */
    private fun download(context: Context, id: FilterListId): Boolean {
        val p = prefs(context)
        val target = listFile(context, id)
        val temp = File(target.parentFile, "${id.key}.tmp")
        var connection: HttpURLConnection? = null
        val deadlineMs = System.currentTimeMillis() + MAX_DOWNLOAD_MS
        return try {
            // Manual redirects (v0.9.0): each hop must stay HTTPS on
            // the list's own host; total time is deadline-bounded so
            // a slow-drip source cannot hold the updater forever.
            var currentUrl = id.url
            var redirects = 0
            while (true) {
                check(System.currentTimeMillis() < deadlineMs) {
                    "list download deadline"
                }
                connection = (URL(currentUrl).openConnection()
                    as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    setRequestProperty(
                        "User-Agent", "AG-Guard (Android filter list updater)",
                    )
                    p.getString("etag_${id.key}", null)?.let {
                        setRequestProperty("If-None-Match", it)
                    }
                    p.getString("modified_${id.key}", null)?.let {
                        setRequestProperty("If-Modified-Since", it)
                    }
                }
                val code = connection.responseCode
                if (code !in 301..308 || code == 304) break
                val next = allowedRedirect(
                    currentUrl, connection.getHeaderField("Location"),
                )
                connection.disconnect()
                connection = null
                if (next == null || ++redirects > MAX_REDIRECTS) {
                    AppLog.log(
                        "FilterLists",
                        "${id.key} rejected: redirect off allowlist",
                    )
                    return false
                }
                currentUrl = next
            }
            val connection = connection!!
            when (connection.responseCode) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> {
                    if (!target.exists()) {
                        // QC: 304 but no local copy = empty forever.
                        p.edit().remove("etag_${id.key}")
                            .remove("modified_${id.key}").apply()
                        AppLog.log("FilterLists", "${id.key} 304 but file missing; will refetch")
                        return false
                    }
                    p.edit().putLong("updated_${id.key}", System.currentTimeMillis()).apply()
                    AppLog.log("FilterLists", "${id.key} unchanged (304)")
                    true
                }
                HttpURLConnection.HTTP_OK -> {
                    var total = 0L
                    connection.inputStream.use { input ->
                        temp.outputStream().use { output ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                check(System.currentTimeMillis() < deadlineMs) {
                                    "list download deadline"
                                }
                                val read = input.read(buffer)
                                if (read < 0) break
                                total += read
                                val cap = if (id.kind == FilterListKind.CONTENT) {
                                    MAX_CONTENT_LIST_BYTES
                                } else {
                                    MAX_LIST_BYTES
                                }
                                if (total > cap) {
                                    throw IllegalStateException("list too large")
                                }
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                    // Validate by streaming rule-line count only.
                    // v0.6.2 fully parsed every download into rule
                    // sets AND retained its raw lines in
                    // pendingContent until reload — with all lists
                    // updating together that alone blew the heap.
                    // Line count >= parsed-rule count, so the
                    // truncated-list ratio check below stays safe.
                    val parsedCount = temp.bufferedReader()
                        .useLines { countRuleLines(it) }
                    val minRules = if (id == FilterListId.LISTE_AR ||
                        id == FilterListId.BROWSING_SECURITY
                    ) 50 else MIN_VALID_RULES
                    val previousCount = p.getInt("rules_${id.key}", 0)
                    if (!isAcceptableRuleCount(
                            parsedCount, previousCount, minRules,
                        )
                    ) {
                        AppLog.log(
                            "FilterLists",
                            "${id.key} rejected: $parsedCount rules " +
                                "(min $minRules, previous $previousCount)",
                        )
                        temp.delete()
                        return false
                    }
                    runCatching {
                        java.nio.file.Files.move(
                            temp.toPath(), target.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        )
                    }.onFailure {
                        temp.copyTo(target, overwrite = true)
                        temp.delete()
                    }
                    p.edit()
                        .putLong("updated_${id.key}", System.currentTimeMillis())
                        .putInt("rules_${id.key}", parsedCount)
                        .putString("etag_${id.key}", connection.getHeaderField("ETag"))
                        .putString(
                            "modified_${id.key}",
                            connection.getHeaderField("Last-Modified"),
                        )
                        .apply()
                    AppLog.log(
                        "FilterLists",
                        "${id.key} updated: ${parsedCount} rules, $total bytes",
                    )
                    true
                }
                else -> {
                    AppLog.log(
                        "FilterLists",
                        "${id.key} download HTTP ${connection.responseCode}",
                    )
                    false
                }
            }
        } catch (e: OutOfMemoryError) {
            AppLog.log("FilterLists", "${id.key} download out of memory; keeping current copy")
            runCatching { temp.delete() }
            false
        } catch (e: Exception) {
            AppLog.log("FilterLists", "${id.key} download failed: ${e.javaClass.simpleName}")
            runCatching { temp.delete() }
            false
        } finally {
            connection?.disconnect()
        }
    }
}
