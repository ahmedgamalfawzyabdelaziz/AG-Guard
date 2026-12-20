package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import java.util.concurrent.atomic.AtomicReference

/**
 * Phase 1 domain blocklist: an immutable snapshot of blocked and allowed
 * (exception) domains with suffix matching.
 *
 * Supported rule syntax (a documented SUBSET of Adblock/AdGuard syntax;
 * the full filter engine arrives in Phase 3):
 *  - hosts format:            `0.0.0.0 ads.example.com` / `127.0.0.1 ads.example.com`
 *  - plain domain per line:   `ads.example.com`
 *  - Adblock domain rule:     `||ads.example.com^` (only modifiers that
 *    apply to every request are honoured at domain level; context-bound
 *    modifiers such as `$third-party`/`$domain=` are ignored, never widened)
 *  - `$badfilter` cancels the identical rule in the same list
 *  - Adblock exception rule:  `@@||ads.example.com^` (allowlist; always wins over a block)
 *  - comments: lines starting with `#` or `!`, and `[Adblock Plus ...]` headers
 *
 * Anything else (cosmetic rules `##`, URL patterns with paths, regex rules,
 * `$important`, etc.) is ignored and counted in [Snapshot.ignoredLines] so the
 * UI can report honestly how much of a list Phase 1 actually understands.
 *
 * Matching: a rule for `example.com` matches `example.com` and every
 * subdomain (`a.b.example.com`), but never a look-alike suffix such as
 * `badexample.com`. Exceptions are checked first and always win.
 */
class Blocklist private constructor(
    private val blocked: DomainSet,
    private val allowed: DomainSet,
    val ignoredLines: Int,
) {
    val blockedCount: Int get() = blocked.size
    val allowedCount: Int get() = allowed.size

    /** True if [host] (a domain, optionally with a trailing dot / port) is blocked. */
    fun isBlocked(host: String): Boolean {
        val domain = normalize(host) ?: return false
        if (matchesSuffix(allowed, domain)) return false
        return matchesSuffix(blocked, domain)
    }

    private fun matchesSuffix(rules: DomainSet, domain: String): Boolean {
        var candidate = domain
        while (true) {
            if (rules.contains(candidate)) return true
            val dot = candidate.indexOf('.')
            if (dot < 0) return false
            candidate = candidate.substring(dot + 1)
            if (candidate.isEmpty()) return false
        }
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")
        private val IPV4_LITERAL = Regex("""\d{1,3}(\.\d{1,3}){3}""")
        val EMPTY = Blocklist(DomainSet.EMPTY, DomainSet.EMPTY, 0)

        /**
         * Merges parsed lists into one snapshot. [extraAllowed] is the user
         * allowlist: exceptions always win over blocks (see [isBlocked]),
         * so user entries beat every downloaded list.
         */
        fun merge(parts: List<Blocklist>, extraAllowed: Collection<String>): Blocklist {
            // ArrayList + sort/dedupe in DomainSet.of, not HashSet:
            // 313k hash entries were ~10MB of transient heap on top of
            // the live snapshot during every reload (v0.6.3 OOM).
            val blocked = ArrayList<String>()
            val allowed = ArrayList<String>()
            val badBlocked = HashSet<String>()
            val badAllowed = HashSet<String>()
            var ignored = 0
            for (part in parts) {
                part.blocked.forEach { blocked += it }
                part.allowed.forEach { allowed += it }
                ignored += part.ignoredLines
            }
            for (raw in extraAllowed) {
                normalize(raw)?.let { allowed += it }
            }
            return Blocklist(DomainSet.of(blocked), DomainSet.of(allowed), ignored)
        }

        fun parse(lines: Iterable<String>): Blocklist {
            val blocked = ArrayList<String>()
            val allowed = ArrayList<String>()
            val badBlocked = HashSet<String>()
            val badAllowed = HashSet<String>()
            var ignored = 0
            for (raw in lines) {
                if (raw.length > 16_384) {
                    ignored++
                    continue
                }
                val line = raw.trim()
                when {
                    line.isEmpty() -> Unit
                    line.startsWith("#") || line.startsWith("!") -> Unit
                    // Cosmetic / scriptlet rules (##, #@#, #$#, #%#) cannot be
                    // honoured at DNS/SNI level in Phase 1; count, don't apply.
                    line.contains("##") || line.contains("#@#") ||
                        line.contains("#$#") || line.contains("#%#") -> ignored++
                    line.startsWith("[") && line.endsWith("]") -> Unit // list header
                    line.startsWith("@@||") -> {
                        val rest = line.removePrefix("@@||")
                        val domain = parseAdblockDomain(rest)
                        when {
                            domain == null -> ignored++
                            isBadfilter(rest) -> badAllowed += domain
                            !modifiersApplyToAllRequests(rest) -> ignored++
                            else -> allowed += domain
                        }
                    }
                    line.startsWith("||") -> {
                        val rest = line.removePrefix("||")
                        val domain = parseAdblockDomain(rest)
                        when {
                            domain == null -> ignored++
                            isBadfilter(rest) -> badBlocked += domain
                            !modifiersApplyToAllRequests(rest) -> ignored++
                            else -> blocked += domain
                        }
                    }
                    else -> {
                        val domain = parseHostsOrPlain(line)
                        if (domain != null) blocked += domain else ignored++
                    }
                }
            }
            if (badBlocked.isNotEmpty()) blocked.removeAll(badBlocked)
            if (badAllowed.isNotEmpty()) allowed.removeAll(badAllowed)
            return Blocklist(DomainSet.of(blocked), DomainSet.of(allowed), ignored)
        }

        private fun modifiers(rest: String): List<String> =
            rest.substringAfter('$', "").split(',')
                .map { it.trim().lowercase() }.filter { it.isNotEmpty() }

        private fun isBadfilter(rest: String): Boolean =
            "badfilter" in modifiers(rest)

        /**
         * Domain-level matching has no request context, so only modifiers
         * that keep the rule unconditional may apply here. Anything else
         * (third-party, domain=, resource type, popup, ...) is left to the
         * URL-rule layer instead of being widened into a blanket block.
         */
        private fun modifiersApplyToAllRequests(rest: String): Boolean =
            modifiers(rest).all { it in setOf("important", "all", "match-case") }

        /** `example.com^`, `example.com^$third-party`, `example.com` -> `example.com`. */
        private fun parseAdblockDomain(rest: String): String? {
            var domain = rest.substringBefore('^').substringBefore('$').trim()
            // A path or wildcard means this is a URL rule, not a pure domain
            // rule; Phase 1 cannot honour it at DNS/SNI level, so ignore it.
            if (domain.contains('/') || domain.contains('*') || domain.contains(':')) return null
            if (domain.startsWith(".")) domain = domain.drop(1)
            return normalize(domain)
        }

        private fun parseHostsOrPlain(line: String): String? {
            // Strip inline comments.
            val noComment = line.substringBefore('#').trim()
            if (noComment.isEmpty()) return null
            val parts = noComment.split(WHITESPACE)
            val candidate = when {
                parts.size == 1 -> parts[0]
                // hosts format: first field is an IP literal.
                isIpLiteral(parts[0]) -> parts[1]
                else -> return null
            }
            if (candidate.contains('/') || candidate.contains('*')) return null
            val domain = normalize(candidate) ?: return null
            // Never block localhost / broad TLD-only entries from a hosts file.
            if (domain == "localhost" || !domain.contains('.')) return null
            return domain
        }

        private fun isIpLiteral(value: String): Boolean =
            value.matches(IPV4_LITERAL) || value.contains(':')

        /**
         * Lower-cases, strips a trailing dot and an optional `:port`, and
         * validates the result as a plausible DNS name. Returns null for IP
         * literals and anything malformed.
         */
        fun normalize(host: String): String? {
            var domain = host.trim().lowercase()
            if (domain.startsWith("[")) return null // IPv6 literal
            val colon = domain.lastIndexOf(':')
            if (colon >= 0) {
                val port = domain.substring(colon + 1)
                if (port.isNotEmpty() && port.all { it.isDigit() }) {
                    domain = domain.substring(0, colon)
                } else {
                    return null
                }
            }
            domain = domain.removeSuffix(".")
            if (domain.any { it.code > 127 }) {
                // Unicode names from lists must match punycode wire names.
                domain = try {
                    java.net.IDN.toASCII(domain)
                } catch (e: Exception) {
                    return null
                }
            }
            if (domain.isEmpty() || domain.length > 253) return null
            if ('.' !in domain) return null // never accept a bare TLD rule
            if (isIpLiteral(domain)) return null
            val labels = domain.split('.')
            if (labels.any { it.isEmpty() || it.length > 63 }) return null
            if (!domain.all { it.isLetterOrDigit() || it == '-' || it == '.' || it == '_' }) return null
            if (labels.any { it.startsWith("-") || it.endsWith("-") }) return null
            return domain
        }
    }
}


/**
 * Compact immutable set of domains: one ASCII byte blob + offset table,
 * binary-searched in place. 290k rules as HashSet<String> cost roughly
 * 25-35 MB of heap (String + char[] + hash entry per domain) — enough,
 * with repeated reloads, to invite Android/Xiaomi to kill the always-on
 * process (device death 2026-12-14). This layout is ~7 MB for the same
 * rules (blob bytes + 4 bytes/domain) and allocates nothing per lookup.
 * Domains are validated ASCII by [Blocklist.normalize] before entry.
 */
class DomainSet private constructor(
    private val blob: ByteArray,
    private val offsets: IntArray, // size+1 entries; entry i is blob[offsets[i] until offsets[i+1]]
) {
    val size: Int get() = offsets.size - 1

    fun contains(domain: String): Boolean {
        var lo = 0
        var hi = size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val cmp = compareEntry(mid, domain)
            when {
                cmp == 0 -> return true
                cmp < 0 -> lo = mid + 1
                else -> hi = mid - 1
            }
        }
        return false
    }

    private fun compareEntry(index: Int, domain: String): Int {
        val start = offsets[index]
        val length = offsets[index + 1] - start
        val common = minOf(length, domain.length)
        for (i in 0 until common) {
            val a = blob[start + i].toInt() and 0xFF
            val b = domain[i].code
            if (a != b) return a - b
        }
        return length - domain.length
    }

    fun forEach(action: (String) -> Unit) {
        for (i in 0 until size) {
            action(String(blob, offsets[i], offsets[i + 1] - offsets[i], Charsets.US_ASCII))
        }
    }

    companion object {
        val EMPTY = DomainSet(ByteArray(0), intArrayOf(0))

        /** Sorts [domains] in place and dedupes into the blob. */
        fun of(domains: MutableList<String>): DomainSet {
            if (domains.isEmpty()) return EMPTY
            domains.sort()
            var unique = 0
            var total = 0
            var previous: String? = null
            for (d in domains) {
                if (d != previous) {
                    unique++
                    total += d.length
                    previous = d
                }
            }
            val blob = ByteArray(total)
            val offsets = IntArray(unique + 1)
            var pos = 0
            var i = 0
            previous = null
            for (d in domains) {
                if (d == previous) continue
                previous = d
                offsets[i++] = pos
                for (c in d) blob[pos++] = c.code.toByte()
            }
            offsets[i] = pos
            return DomainSet(blob, offsets)
        }
    }
}

/**
 * Thread-safe holder: readers always see one complete immutable [Blocklist];
 * updates swap the whole snapshot atomically (no torn reads, no locking on
 * the packet path).
 */
class BlocklistHolder(initial: Blocklist = Blocklist.EMPTY) {
    private val ref = AtomicReference(initial)

    fun current(): Blocklist = ref.get()

    fun update(next: Blocklist) {
        ref.set(next)
    }

    fun isBlocked(host: String): Boolean = ref.get().isBlocked(host)
}

/**
 * Push-notification infrastructure that must NEVER be blocked or inspected,
 * regardless of filter lists (push notifications must not be delayed by filtering).
 * Merged into every snapshot as exceptions; also bypasses HTTPS inspection.
 */
object PushAllowlist {
    val DOMAINS: List<String> = listOf(
        "mtalk.google.com",
        "alt1-mtalk.google.com", "alt2-mtalk.google.com",
        "alt3-mtalk.google.com", "alt4-mtalk.google.com",
        "alt5-mtalk.google.com", "alt6-mtalk.google.com",
        "alt7-mtalk.google.com", "alt8-mtalk.google.com",
        "android.googleapis.com",
        "fcm.googleapis.com",
        "firebaseinstallations.googleapis.com",
        "fcmregistrations.googleapis.com",
    )

    fun isPushHost(host: String): Boolean {
        val domain = Blocklist.normalize(host) ?: return false
        return DOMAINS.any { domain == it || domain.endsWith(".$it") }
    }

    /**
     * Hosts that must never be MITM-inspected: push infra, a major messaging service
     * (messaging apps pin certificates and gain nothing from inspection),
     * and Google APIs (API traffic gains nothing from inspection). These pin certificates / ignore user CAs, so every
     * inspection attempt only bought a failed handshake + retry before
     * the bypass cache learned the host, repeated per subdomain and
     * every TTL expiry. googleapis.com is API traffic (speech,
     * assistant, Play services), never web pages, so URL rules lose
     * nothing. Core service hosts are also protected from list
     * blocking (see SERVICE_DOMAINS); other never-inspect hosts keep
     * DNS/SNI domain blocking.
     */
    /**
     * Core first-party service hosts: never inspected AND protected from
     * downloaded-list blocking. The apps ignore user CAs, so inspection
     * only bought failed handshakes; and a list entry (or a widened
     * modifier rule) must not silently cut store/mail/photos/maps/media
     * service traffic. Adult lists and the user's own allowlist are
     * separate layers and still apply as before.
     */
    val SERVICE_DOMAINS: List<String> = DOMAINS + listOf(
        "googleapis.com", "gstatic.com", "googleusercontent.com",
        "googlevideo.com", "ytimg.com", "ggpht.com",
        "gvt1.com", "gvt2.com", "dl.google.com",
        "play.google.com", "android.clients.google.com",
        "clients1.google.com", "clients2.google.com",
        "clients3.google.com", "clients4.google.com",
        "clients5.google.com", "clients6.google.com",
        "accounts.google.com", "mail.google.com",
        "imap.gmail.com", "smtp.gmail.com",
        "photos.google.com", "photos.fife.usercontent.google.com",
        "drive.google.com", "docs.google.com", "calendar.google.com",
        "contacts.google.com", "maps.google.com", "meet.google.com",
        "keep.google.com", "tasks.google.com", "gemini.google.com",
        "www.google.com",
    )

    private val NEVER_INSPECT = SERVICE_DOMAINS + listOf(
        "whatsapp.net", "whatsapp.com",
        // Video app/web hosts pin or ignore user CAs in the app; domain
        // blocking still applies to these (not list-protected).
        "youtube.com", "youtube-nocookie.com", "youtu.be",
    )

    fun isNeverInspectHost(host: String): Boolean {
        val domain = Blocklist.normalize(host) ?: return false
        return NEVER_INSPECT.any { domain == it || domain.endsWith(".$it") }
    }
}
