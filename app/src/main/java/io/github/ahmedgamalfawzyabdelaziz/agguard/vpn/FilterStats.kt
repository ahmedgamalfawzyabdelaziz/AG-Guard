package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Counters + bounded recently-blocked list. No URLs, paths, or browsing
 * history are ever recorded. Counter TOTALS are persisted (throttled,
 * traffic-driven — no timer/wakeup) so process death no longer zeroes
 * them (v0.3.0 device death showed 0/0 while the notification still
 * claimed blocking). The recently-blocked list stays memory-only.
 * The same throttled write stores a last-alive heartbeat timestamp for
 * diagnostics.
 */
object FilterStats {

    data class Snapshot(
        val running: Boolean = false,
        val blockedTcp: Long = 0,
        val allowedTcp: Long = 0,
        val blockedDns: Long = 0,
        val allowedDns: Long = 0,
        /** HTTPS connections whose first HTTP request was inspected (Phase 2). */
        val inspectedHttps: Long = 0,
        /** Subset of [blockedTcp] blocked inside inspected HTTPS (403 sent). */
        val blockedHttps: Long = 0,
        val recentBlocked: List<BlockedDomain> = emptyList(),
        val blocklistRules: Int = 0,
        /** Wall-clock start of the current session; 0 if never started. */
        val startedAtEpochMs: Long = 0,
        val allowlistRules: Int = 0,
        val lastError: String? = null,
        /** Hosts currently bypassing HTTPS inspection (pinning / CA rejected). */
        val mitmBypassedHosts: Int = 0,
        /** Estimated data saved by blocking, cumulative (see DataSaved). */
        val savedBytesTotal: Long = 0,
        /** Estimated data saved in the current filtering session. */
        val savedBytesSession: Long = 0,
        /**
         * Android "Block connections without VPN" (lockdown) was on at
         * last filtering start. Excluded apps bypass the VPN, so under
         * lockdown they get no internet at all (field report
         * 2026-12-15); the exclusions screen warns about this.
         */
        val lockdownEnabled: Boolean = false,
        /** QUIC (UDP/443) datagrams dropped to force TCP+inspection (v0.6.0). */
        val quicBlocked: Long = 0,
        /** HTML documents that received scriptlet injection. */
        val scriptletInjections: Long = 0,
        /** HTML documents that received cosmetic CSS injection. */
        val cosmeticInjections: Long = 0,
        /** HTML documents that received the generic popup guard (v0.6.9). */
        val guardInjections: Long = 0,
        /** Document/subdocument requests seen by MITM (v0.6.9). */
        val documentsSeen: Long = 0,
        /** Subdocument (iframe) subset of [documentsSeen] (v0.7.0). */
        val framesSeen: Long = 0,
        /** Popup-guard blocks by mechanism, beaconed from page (v0.7.0). */
        val popupBlocked: Map<String, Long> = emptyMap(),
        /** Popup-ish events the guard allowed, by reason (v0.7.1). */
        val popupAllowed: Map<String, Long> = emptyMap(),
        /** Ad layers removed above a player by the guard (v0.7.4). */
        val overlayRemoved: Long = 0,
        /** Blocked clicks replayed onto the player (v0.7.4). */
        val clickPassed: Long = 0,
        /** Paused-video clicks the guard turned into play() (v0.7.6). */
        val playForced: Long = 0,
        /** Popunder click handlers dropped at registration (v0.7.6). */
        val handlerDropped: Long = 0,
        /** Adult pages covered by the page-level guard (v0.7.9). */
        val adultPage: Long = 0,
        /** Adult-guard injections into documents (v0.8.0). */
        val adultGuardInjections: Long = 0,
        /** Pages user reported via in-page button (v0.8.4). */
        val adultReported: Long = 0,
        /** Adult guard script actually executed in page (v0.8.6). */
        val adultGuardRan: Long = 0,
        /** Report button rendered with nonzero size (v0.8.6). */
        val buttonRendered: Long = 0,
        /** bfcache restores forced to reload for recheck (v0.7.9). */
        val bfcacheRecheck: Long = 0,
        /** play() retries after rejection/not-ready (v0.7.9). */
        val playRetry: Long = 0,
        /** Assisted plays that reached 'playing' (v0.7.9). */
        val playStarted: Long = 0,
        /** Last blocked popup destination host only (v0.7.0). */
        val lastPopupHost: String? = null,
        /** Injection skip reasons (v0.6.6 diagnostics): reason -> count. */
        val injectSkips: Map<String, Long> = emptyMap(),
        /** Forwarded-DNS latency totals for diagnostics average (v0.6.7). */
        val dnsLatencyTotalMs: Long = 0,
        val dnsLatencyCount: Long = 0,
    ) {
        val totalBlocked: Long get() = blockedTcp + blockedDns
        val totalAllowed: Long get() = allowedTcp + allowedDns
    }

    /** One blocked domain with how many times it was blocked this session. */
    data class BlockedDomain(val domain: String, val count: Long)

    private const val MAX_RECENT = 50
    private const val PREFS = "agguard_stats"
    private const val PERSIST_THROTTLE_MS = 30_000L

    private val _state = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = _state.asStateFlow()

    @Volatile
    private var prefs: SharedPreferences? = null
    @Volatile
    private var lastPersistMs = 0L

    /** Loads persisted totals once at process start. */
    fun init(context: Context) {
        val p = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        val blockedTcp = p.getLong("blocked_tcp", 0)
        val blockedDns = p.getLong("blocked_dns", 0)
        val blockedHttps = p.getLong("blocked_https", 0)
        // First run with the data-saved counter: seed it from the
        // already-persisted blocked totals so it is meaningful at once.
        val savedTotal = if (p.contains("saved_bytes_total")) {
            p.getLong("saved_bytes_total", 0)
        } else {
            DataSaved.estimateBytes(blockedDns, blockedTcp - blockedHttps, blockedHttps)
        }
        _state.update {
            it.copy(
                blockedTcp = blockedTcp,
                allowedTcp = p.getLong("allowed_tcp", 0),
                blockedDns = blockedDns,
                allowedDns = p.getLong("allowed_dns", 0),
                inspectedHttps = p.getLong("inspected_https", 0),
                blockedHttps = blockedHttps,
                savedBytesTotal = savedTotal,
            )
        }
    }

    fun lastHeartbeatMs(context: Context): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("heartbeat_ms", 0L)

    /** Throttled persist; called from counter updates (traffic-driven). */
    private fun persistThrottled(force: Boolean = false) {
        val p = prefs ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastPersistMs < PERSIST_THROTTLE_MS) return
        lastPersistMs = now
        val s = _state.value
        p.edit()
            .putLong("blocked_tcp", s.blockedTcp)
            .putLong("allowed_tcp", s.allowedTcp)
            .putLong("blocked_dns", s.blockedDns)
            .putLong("allowed_dns", s.allowedDns)
            .putLong("inspected_https", s.inspectedHttps)
            .putLong("blocked_https", s.blockedHttps)
            .putLong("saved_bytes_total", s.savedBytesTotal)
            .putLong("heartbeat_ms", now)
            .apply()
    }

    fun onStarted(
        blocklistRules: Int,
        allowlistRules: Int,
        preserveSession: Boolean = false,
        lockdownEnabled: Boolean = false,
    ) {
        // Keep cumulative totals across restarts; only session fields
        // reset, and not even those on a split-tunnel rebuild.
        _state.update {
            it.copy(
                running = true,
                blocklistRules = blocklistRules,
                allowlistRules = allowlistRules,
                startedAtEpochMs = if (preserveSession && it.startedAtEpochMs > 0) {
                    it.startedAtEpochMs
                } else {
                    System.currentTimeMillis()
                },
                recentBlocked = if (preserveSession) it.recentBlocked else emptyList(),
                savedBytesSession = if (preserveSession) it.savedBytesSession else 0,
                lockdownEnabled = lockdownEnabled,
                lastError = null,
            )
        }
        persistThrottled(force = true)
    }

    /** Rule counts changed live (list download / toggle / allowlist edit). */
    fun onRulesUpdated(blocklistRules: Int, allowlistRules: Int) {
        _state.update {
            it.copy(blocklistRules = blocklistRules, allowlistRules = allowlistRules)
        }
    }

    fun onStopped(error: String? = null) {
        _state.update { it.copy(running = false, lastError = error ?: it.lastError) }
        persistThrottled(force = true)
    }

    fun onMitmBypassedHosts(count: Int) {
        if (_state.value.mitmBypassedHosts != count) {
            _state.update { it.copy(mitmBypassedHosts = count) }
        }
    }

    fun onError(message: String) {
        _state.update { it.copy(lastError = message) }
    }

    fun tcpBlocked(domain: String?) {
        _state.update {
            it.copy(
                blockedTcp = it.blockedTcp + 1,
                savedBytesTotal = it.savedBytesTotal + DataSaved.BYTES_PER_TCP_BLOCK,
                savedBytesSession = it.savedBytesSession + DataSaved.BYTES_PER_TCP_BLOCK,
                recentBlocked = prepend(it.recentBlocked, domain),
            )
        }
        persistThrottled()
    }

    fun tcpAllowed() {
        _state.update { it.copy(allowedTcp = it.allowedTcp + 1) }
        persistThrottled()
    }

    fun httpsInspected() {
        _state.update { it.copy(inspectedHttps = it.inspectedHttps + 1) }
        persistThrottled()
    }

    /** Blocked inside inspected HTTPS; also counts toward [Snapshot.blockedTcp]. */
    fun httpsBlocked(domain: String?) {
        _state.update {
            it.copy(
                blockedTcp = it.blockedTcp + 1,
                blockedHttps = it.blockedHttps + 1,
                savedBytesTotal = it.savedBytesTotal + DataSaved.BYTES_PER_HTTPS_BLOCK,
                savedBytesSession = it.savedBytesSession + DataSaved.BYTES_PER_HTTPS_BLOCK,
                recentBlocked = prepend(it.recentBlocked, domain),
            )
        }
        persistThrottled()
    }

    fun dnsBlocked(domain: String) {
        _state.update {
            it.copy(
                blockedDns = it.blockedDns + 1,
                savedBytesTotal = it.savedBytesTotal + DataSaved.BYTES_PER_DNS_BLOCK,
                savedBytesSession = it.savedBytesSession + DataSaved.BYTES_PER_DNS_BLOCK,
                recentBlocked = prepend(it.recentBlocked, domain),
            )
        }
        persistThrottled()
    }

    fun quicBlocked() {
        _state.update { it.copy(quicBlocked = it.quicBlocked + 1) }
    }

    fun scriptletInjected() {
        _state.update { it.copy(scriptletInjections = it.scriptletInjections + 1) }
    }

    fun cosmeticInjected() {
        _state.update { it.copy(cosmeticInjections = it.cosmeticInjections + 1) }
    }

    fun guardInjected() {
        _state.update { it.copy(guardInjections = it.guardInjections + 1) }
    }

    fun adultGuardInjected() {
        _state.update {
            it.copy(adultGuardInjections = it.adultGuardInjections + 1)
        }
    }

    fun documentSeen(isFrame: Boolean = false) {
        _state.update {
            it.copy(
                documentsSeen = it.documentsSeen + 1,
                framesSeen = it.framesSeen + if (isFrame) 1 else 0,
            )
        }
    }

    fun popupBlocked(mechanism: String, host: String?) {
        val safeMechanism = mechanism.takeIf {
            it in setOf(
                "windowOpen", "anchor", "overlay", "synthetic",
                "form", "meta", "navigate", "pristineIframe",
                "allowedAnchor", "allowedWindowOpen", "allowedForm",
                "overlayRemoved", "clickPassed", "playForced", "handlerDropped",
                "adultPage", "bfcacheRecheck", "playRetry", "playStarted", "adultReported",
                "adultGuardRan", "buttonRendered",
            )
        } ?: return
        val safeHost = host?.lowercase()?.takeIf {
            it.length in 1..253 && it.all { c -> c.isLetterOrDigit() || c in ".-" }
        }
        _state.update {
            if (safeMechanism == "overlayRemoved") {
                it.copy(overlayRemoved = it.overlayRemoved + 1L)
            } else if (safeMechanism == "clickPassed") {
                it.copy(clickPassed = it.clickPassed + 1L)
            } else if (safeMechanism == "playForced") {
                it.copy(playForced = it.playForced + 1L)
            } else if (safeMechanism == "handlerDropped") {
                it.copy(handlerDropped = it.handlerDropped + 1L)
            } else if (safeMechanism == "adultPage") {
                it.copy(adultPage = it.adultPage + 1L)
            } else if (safeMechanism == "adultReported") {
                it.copy(adultReported = it.adultReported + 1L)
            } else if (safeMechanism == "adultGuardRan") {
                it.copy(adultGuardRan = it.adultGuardRan + 1L)
            } else if (safeMechanism == "buttonRendered") {
                it.copy(buttonRendered = it.buttonRendered + 1L)
            } else if (safeMechanism == "bfcacheRecheck") {
                it.copy(bfcacheRecheck = it.bfcacheRecheck + 1L)
            } else if (safeMechanism == "playRetry") {
                it.copy(playRetry = it.playRetry + 1L)
            } else if (safeMechanism == "playStarted") {
                it.copy(playStarted = it.playStarted + 1L)
            } else if (safeMechanism.startsWith("allowed")) {
                it.copy(
                    popupAllowed = it.popupAllowed +
                        (safeMechanism to (it.popupAllowed[safeMechanism] ?: 0L) + 1L),
                )
            } else {
                it.copy(
                    popupBlocked = it.popupBlocked +
                        (safeMechanism to (it.popupBlocked[safeMechanism] ?: 0L) + 1L),
                    lastPopupHost = safeHost ?: it.lastPopupHost,
                )
            }
        }
    }

    fun injectSkipped(reason: String) {
        _state.update {
            it.copy(injectSkips = it.injectSkips + (reason to (it.injectSkips[reason] ?: 0L) + 1L))
        }
    }

    fun dnsLatency(ms: Long) {
        _state.update {
            it.copy(
                dnsLatencyTotalMs = it.dnsLatencyTotalMs + ms,
                dnsLatencyCount = it.dnsLatencyCount + 1,
            )
        }
    }

    fun dnsAllowed() {
        _state.update { it.copy(allowedDns = it.allowedDns + 1) }
        persistThrottled()
    }

    /** User reset of the data-saved estimate (cumulative + session). */
    fun resetSavedBytes() {
        _state.update { it.copy(savedBytesTotal = 0, savedBytesSession = 0) }
        persistThrottled(force = true)
    }

    // Grouped by domain with a count, most recently blocked first, so
    // retrying SDKs (app-measurement.com, applovin, ...) show as one
    // "domain xN" row instead of flooding the log screen.
    private fun prepend(
        list: List<BlockedDomain>,
        domain: String?,
    ): List<BlockedDomain> {
        if (domain.isNullOrBlank()) return list
        val existing = list.firstOrNull { it.domain == domain }
        val updated = BlockedDomain(domain, (existing?.count ?: 0) + 1)
        return (listOf(updated) + list.filterNot { it.domain == domain })
            .take(MAX_RECENT)
    }
}
