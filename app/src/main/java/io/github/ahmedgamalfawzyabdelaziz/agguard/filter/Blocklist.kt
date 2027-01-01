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
 * Two SEPARATE, explicit host policies. They must not be conflated:
 *
 * 1. [LIST_PROTECTED_DOMAINS] — precise core-service hosts that a
 *    downloaded filter list must never cut at DNS/SNI level. Merged
 *    into every snapshot as exceptions. Blocking one of these breaks
 *    a first-party app (store, mail, photos, sync, push), so a list
 *    entry naming it (or a parent) loses.
 * 2. [NEVER_INSPECT_DOMAINS] — hosts HTTPS inspection must never
 *    touch, because the apps pin certificates / ignore user CAs and
 *    every attempt only buys a failed handshake + retry. This list
 *    is wider: it also covers hosts that stay fully blockable by
 *    lists (messaging, video web/app hosts, some APIs).
 *
 * Both lists name PRECISE hosts, never a whole shared suffix such as
 * googleapis.com / gstatic.com / googleusercontent.com: those
 * suffixes also carry ad, tracking, logging and user-content hosts
 * (see [ALWAYS_BLOCKABLE]) that must stay blockable. The only
 * suffix-wide entries are rotating media/download CDNs whose exact
 * hostnames cannot be enumerated (googlevideo.com, ytimg.com,
 * ggpht.com, gvt1.com, gvt2.com, gvt3.com, market.xiaomi.com,
 * market.mi-img.com — video segments, thumbnails, profile images,
 * update downloads, store payload mirrors and connectivity
 * diagnostics); blocking them breaks playback and downloads
 * outright. Known ad/statistics subdomains under a download
 * suffix are carved back out (see NEVER_INSPECT_EXCEPTIONS). Matching is exact-or-subdomain, so a
 * look-alike ending in the same string gets nothing. Adult lists
 * and the user's own allowlist are separate layers, unchanged.
 */
object PushAllowlist {
    /** Push infrastructure: never blocked, never inspected. */
    val PUSH_DOMAINS: List<String> = listOf(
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

    fun isPushHost(host: String): Boolean = matches(PUSH_DOMAINS, host)

    /**
     * Ad / tracking / logging / user-content hosts under suffixes that
     * also carry core services. Explicitly excluded from list
     * protection (and from never-inspect where noted in tests) so a
     * future widening cannot silently unblock them: filter lists keep
     * full DNS/SNI blocking power over every host here.
     */
    val ALWAYS_BLOCKABLE: List<String> = listOf(
        "firebaselogging.googleapis.com",
        "firebaselogging-pa.googleapis.com",
        "storage.googleapis.com",
        "youtubei.googleapis.com",
        "play-fe.googleapis.com",
        "googleadservices.com",
        "googlesyndication.com",
        "doubleclick.net",
        "google-analytics.com",
        "googletagmanager.com",
        // Ad / statistics hosts under the never-inspect store
        // download suffix below; see NEVER_INSPECT_EXCEPTIONS.
        "a.market.xiaomi.com", "thm.market.xiaomi.com",
        "wtradv.market.xiaomi.com", "video.market.xiaomi.com",
        "xadx.file.market.xiaomi.com",
        "t1.market.xiaomi.com", "t2.market.xiaomi.com",
        "t3.market.xiaomi.com", "t4.market.xiaomi.com",
        "t5.market.xiaomi.com", "t7.market.xiaomi.com",
        "t15.market.xiaomi.com", "t17.market.xiaomi.com",
    )

    /**
     * Precise core-service hosts protected from downloaded-list
     * blocking. Every entry is a host a first-party app actually
     * needs (auth, store, mail, photos, drive, sync, maps, media,
     * static, downloads, push); anything not needed for that stays
     * blockable. Subdomains of an entry inherit protection (e.g.
     * upload.photos.google.com), which service hosts rely on.
     */
    val LIST_PROTECTED_DOMAINS: List<String> = PUSH_DOMAINS + listOf(
        // Auth / account / sync
        "accounts.google.com", "oauth2.googleapis.com",
        "securetoken.googleapis.com", "identitytoolkit.googleapis.com",
        "people.googleapis.com",
        // Store / app APIs / updates / downloads. dl-ssl and
        // android.apis serve app downloads and store APIs, and
        // gvt3 is the rotating connectivity/diagnostics sibling of
        // gvt2; the store app ignores user CAs, so inspecting any
        // of them only buys failed handshakes and slow updates.
        "play.google.com", "android.clients.google.com",
        "play-lh.googleusercontent.com",
        "dl.google.com", "dl-ssl.google.com",
        "gvt1.com", "gvt2.com", "gvt3.com",
        "android.apis.google.com",
        "update.googleapis.com", "safebrowsing.googleapis.com",
        // Mail
        "mail.google.com", "imap.gmail.com", "smtp.gmail.com",
        "gmail.googleapis.com",
        // Web-app API frontends (mail/drive/docs clients)
        "clients1.google.com", "clients2.google.com",
        "clients3.google.com", "clients4.google.com",
        "clients5.google.com", "clients6.google.com",
        // Photos / media
        "photos.google.com", "photos.googleapis.com",
        "photos.fife.usercontent.google.com",
        "lh3.googleusercontent.com", "lh4.googleusercontent.com",
        "lh5.googleusercontent.com", "lh6.googleusercontent.com",
        // Drive / docs / calendar / contacts / maps / meet / notes
        "drive.google.com", "docs.google.com", "calendar.google.com",
        "contacts.google.com", "maps.google.com", "meet.google.com",
        "keep.google.com", "tasks.google.com", "gemini.google.com",
        "www.googleapis.com", "drive.googleapis.com",
        "docs.googleapis.com", "maps.googleapis.com",
        "docs.googleusercontent.com", "drive.usercontent.google.com",
        "mt0.google.com", "mt1.google.com",
        "mt2.google.com", "mt3.google.com",
        // Search / speech / static assets / connectivity check
        // (part of the minimum the store needs to work at all).
        "www.google.com", "speech.googleapis.com",
        "connectivitycheck.gstatic.com",
        "ssl.gstatic.com", "www.gstatic.com", "fonts.gstatic.com",
        "fonts.googleapis.com", "maps.gstatic.com",
        // Rotating media CDNs (see class doc): video, thumbnails,
        // profile images. Exact hosts rotate per session/region.
        "googlevideo.com", "ytimg.com", "ggpht.com",
    )

    /**
     * Hosts HTTPS inspection must never touch: every list-protected
     * host, plus blockable-but-uninspectable hosts. Video web/app
     * hosts stay here deliberately for speed (the app ignores user
     * CAs; inspecting the web hosts would also slow the app path,
     * which shares them) — domain blocking still applies to them.
     */
    val NEVER_INSPECT_DOMAINS: List<String> = LIST_PROTECTED_DOMAINS + listOf(
        "whatsapp.net", "whatsapp.com",
        "youtube.com", "youtube-nocookie.com", "youtu.be",
        // App/API hosts that pin or ignore user CAs but stay
        // blockable by lists (not list-protected).
        "youtubei.googleapis.com", "play-fe.googleapis.com",
        "play.googleapis.com", "youtube.googleapis.com",
        "translate.googleapis.com", "texttospeech.googleapis.com",
        "instantmessaging.googleapis.com",
        // GitHub download hosts: file payloads only (release assets,
        // codeload archives, raw files, LFS media), never HTML pages.
        // Inspecting them forces HTTP/1.1 and a synchronous copy chain,
        // which made large downloads crawl; uninspected they keep
        // HTTP/2 (and QUIC, like other never-inspect hosts). They are
        // deliberately NOT list-protected: DNS/SNI blocking by filter
        // lists still applies in full. github.com and api.github.com
        // stay inspected.
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "codeload.github.com",
        "raw.githubusercontent.com",
        "media.githubusercontent.com",
        // App-store download hosts: payloads and file/thumbnail
        // mirrors on rotating subdomains that cannot be enumerated
        // one by one. Inspecting them forces HTTP/1.1 and a
        // synchronous copy chain, which made large downloads crawl;
        // uninspected they keep HTTP/2 (and QUIC, like other
        // never-inspect hosts, unless a list blocks them). They are
        // deliberately NOT list-protected: domain-level DNS/SNI
        // blocking by filter lists still applies, and the known
        // ad/statistics subdomains stay inspectable via
        // NEVER_INSPECT_EXCEPTIONS.
        "market.xiaomi.com",
        "market.mi-img.com",
        // Thumbnail hosts used inside apps.
        "t0.gstatic.com", "t1.gstatic.com",
        "t2.gstatic.com", "t3.gstatic.com",
        "encrypted-tbn0.gstatic.com",
    )

    /**
     * The ONLY hosts carved back out of never-inspect: ad and
     * statistics subdomains that would otherwise inherit the
     * exemption from the store download suffix above. Deliberately
     * not all of [ALWAYS_BLOCKABLE] — play-fe and youtubei are in
     * both lists on purpose and must stay uninspected.
     */
    val NEVER_INSPECT_EXCEPTIONS: List<String> = listOf(
        "a.market.xiaomi.com", "thm.market.xiaomi.com",
        "wtradv.market.xiaomi.com", "video.market.xiaomi.com",
        "xadx.file.market.xiaomi.com",
        "t1.market.xiaomi.com", "t2.market.xiaomi.com",
        "t3.market.xiaomi.com", "t4.market.xiaomi.com",
        "t5.market.xiaomi.com", "t7.market.xiaomi.com",
        "t15.market.xiaomi.com", "t17.market.xiaomi.com",
    )

    fun isListProtectedHost(host: String): Boolean {
        if (matches(ALWAYS_BLOCKABLE, host)) return false
        return matches(LIST_PROTECTED_DOMAINS, host)
    }

    fun isNeverInspectHost(host: String): Boolean {
        if (matches(NEVER_INSPECT_EXCEPTIONS, host)) return false
        return matches(NEVER_INSPECT_DOMAINS, host)
    }

    private fun matches(domains: List<String>, host: String): Boolean {
        val domain = Blocklist.normalize(host) ?: return false
        return domains.any { domain == it || domain.endsWith(".$it") }
    }
}
