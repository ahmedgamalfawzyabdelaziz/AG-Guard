package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

/**
 * Bounded, thread-safe, TTL cache of hosts that must bypass MITM inspection
 * because the client rejected our leaf (pinning / user CA not trusted).
 *
 * Exact-host entries alone were not enough on a real device: pinning apps
 * retry across many sibling subdomains, so each new subdomain failed one
 * handshake (and one log line) before being bypassed. After
 * [PARENT_ESCALATION_THRESHOLD] distinct subhosts under the same parent
 * domain fail, the parent is bypassed too for the TTL, so the whole app
 * family goes plain-relay instead of failing host by host.
 *
 * Entries expire after [ttlMs]; the cache is capped at [maxEntries] with
 * eldest-first eviction. No hosts are logged or persisted.
 */
class MitmBypassCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxEntries: Int = MAX_ENTRIES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    // Normalized host or parent domain -> expiry epoch ms. Insertion-ordered.
    private val entries = LinkedHashMap<String, Long>()

    // Parent domain -> distinct failed subhosts seen (bounded by entries cap
    // via periodic pruning in recordFailure).
    private val failedSubhosts = HashMap<String, MutableSet<String>>()

    @Synchronized
    fun shouldBypass(host: String): Boolean {
        val normalized = normalize(host)
        val now = clock()
        if (isLive(normalized, now)) return true
        val parent = parentOf(normalized)
        return parent != null && parent != normalized && isLive(parent, now)
    }

    @Synchronized
    fun recordFailure(host: String) {
        val normalized = normalize(host)
        val now = clock()
        put(normalized, now + ttlMs)
        val parent = parentOf(normalized) ?: return
        if (parent == normalized) return
        val siblings = failedSubhosts.getOrPut(parent) { mutableSetOf() }
        siblings += normalized
        if (siblings.size >= PARENT_ESCALATION_THRESHOLD) {
            put(parent, now + ttlMs)
            failedSubhosts.remove(parent)
        }
        // Keep the sibling bookkeeping bounded too.
        while (failedSubhosts.size > maxEntries) {
            failedSubhosts.remove(failedSubhosts.keys.first())
        }
    }

    /** Live (unexpired) bypass entries, for diagnostics. Prunes expired. */
    @Synchronized
    fun liveCount(): Int {
        val now = clock()
        entries.entries.removeIf { it.value <= now }
        return entries.size
    }

    private fun isLive(key: String, now: Long): Boolean {
        val expiry = entries[key] ?: return false
        if (expiry <= now) {
            entries.remove(key)
            return false
        }
        return true
    }

    private fun put(key: String, expiry: Long) {
        entries.remove(key)
        entries[key] = expiry
        while (entries.size > maxEntries) {
            entries.remove(entries.keys.first())
        }
    }

    companion object {
        const val DEFAULT_TTL_MS = 30 * 60 * 1000L
        const val MAX_ENTRIES = 512
        const val PARENT_ESCALATION_THRESHOLD = 3

        fun normalize(host: String): String =
            host.trim().lowercase().removeSuffix(".")

        /** Last two labels, e.g. a.b.example.com -> example.com. */
        fun parentOf(host: String): String? {
            val labels = host.split('.').filter { it.isNotEmpty() }
            if (labels.size < 2) return null
            return labels.takeLast(2).joinToString(".")
        }
    }
}
