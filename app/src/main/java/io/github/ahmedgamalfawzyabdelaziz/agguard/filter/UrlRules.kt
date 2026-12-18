package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import java.util.concurrent.atomic.AtomicReference

/**
 * AdGuard/Adblock network URL rules (v0.5.0), applied inside HTTPS
 * inspection to every HTTP request — the layer DNS domain lists cannot
 * see. This is most of why the AdGuard app kills popup pages that a
 * DNS-only blocker misses: $popup/$popunder, $third-party, $domain=
 * and path patterns only exist at URL level.
 *
 * Supported subset (anything else is ignored and counted, never
 * half-applied):
 *  - `||host^`, `||host/path`, `|https://host/path`, plain patterns
 *    with `*` wildcards and `^` separators, trailing `|` anchor
 *  - `@@` exceptions, `$important`
 *  - `$popup`, `$popunder`, `$third-party`, `$~third-party`,
 *    `$domain=a.com|~b.com`, `$denyallow=...`, `$match-case`
 *  - resource types: script, image, stylesheet, xmlhttprequest,
 *    document, subdocument, media, font, websocket, ping, object,
 *    other, all (and `~type` negations), matched against the
 *    request's Sec-Fetch-Dest / Accept derived type
 * Ignored: cosmetic/scriptlet rules (##, #%# — they need content
 * injection, a later stage), regex rules /.../, and rules whose
 * options change behaviour we cannot reproduce ($redirect, $csp,
 * $cookie, $removeparam, $header, $badfilter, ...).
 *
 * Performance (v0.5.1, after v0.5.0 made browsing slow on device):
 * rules are indexed by anchored host; generic patterns are found with
 * one Aho-Corasick scan of the URL over their literal tokens instead
 * of ~2.9k substring searches per request; decisions are cached in a
 * bounded LRU (subresources repeat constantly); rule storage is
 * compact (type bitmasks, no empty collections per rule — 82k rules
 * with five collections each was tens of MB of GC pressure). The URL
 * is lowercased once per request, not once per candidate rule.
 */
data class UrlRequest(
    /** Full URL, e.g. https://host/path?query (never logged). */
    val url: String,
    val host: String,
    /** Referer host, when the client sent one. */
    val refererHost: String? = null,
    /** Resource type: document, script, image, ... or null if unknown. */
    val type: String? = null,
)

class UrlRuleSet private constructor(
    private val byHost: Map<String, List<Rule>>,
    private val generic: List<Rule>,
    val supportedCount: Int,
    val unsupportedCount: Int,
    val droppedCount: Int = 0,
) {
    // Aho-Corasick over generic-rule tokens: one scan finds every
    // generic rule whose literal token occurs in the URL.
    private val automaton: TokenAutomaton? =
        if (generic.isEmpty()) null else TokenAutomaton(generic.map { it.token!! })

    // Bounded decision cache; URLs live only in RAM, never logged.
    private val cache = object : LinkedHashMap<String, Boolean>(512, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Boolean>,
        ): Boolean = size > CACHE_MAX
    }

    fun isBlocked(request: UrlRequest): Boolean {
        if (supportedCount == 0) return false
        val key = request.url + '\u0000' + (request.type ?: "") + '\u0000' +
            (request.refererHost ?: "")
        synchronized(cache) { cache[key]?.let { return it } }
        val result = decide(request)
        synchronized(cache) { cache[key] = result }
        return result
    }

    private fun decide(request: UrlRequest): Boolean {
        val lowerUrl = request.url.lowercase()
        var best = 0 // 1 block, 2 exception, 3 important block, 4 important exception
        fun consider(rule: Rule) {
            val rank = when {
                rule.exception && rule.important -> 4
                rule.important -> 3
                rule.exception -> 2
                else -> 1
            }
            if (rank <= best) return
            if (rule.matches(request, lowerUrl)) best = rank
        }
        var candidate: String? = request.host
        while (candidate != null) {
            byHost[candidate]?.forEach(::consider)
            if (best == 4) return false
            val dot = candidate.indexOf('.')
            candidate = if (dot < 0) null else candidate.substring(dot + 1)
            if (candidate.isNullOrEmpty()) candidate = null
        }
        automaton?.scan(lowerUrl) { index ->
            consider(generic[index])
            best != 4
        }
        return best == 1 || best == 3
    }

    internal class Rule(
        val exception: Boolean,
        val important: Boolean,
        val token: String?,
        private val pattern: String?,
        private val hostAnchored: Boolean,
        private val startAnchored: Boolean,
        private val endAnchored: Boolean,
        private val matchCase: Boolean,
        private val popupOnly: Boolean,
        private val thirdParty: Boolean?, // true=$third-party, false=$~third-party
        private val typeMask: Int,
        private val negatedTypeMask: Int,
        private val domains: List<String>?,
        private val negatedDomains: List<String>?,
        private val denyAllow: List<String>?,
    ) {
        @Volatile
        private var regex: Regex? = null

        fun matches(request: UrlRequest, lowerUrl: String): Boolean {
            if (popupOnly && request.type != null &&
                request.type != "document" && request.type != "subdocument"
            ) {
                return false
            }
            if (typeMask != 0) {
                val type = request.type
                // Unknown type (non-browser clients send no Sec-Fetch-*):
                // only document-ish rules may fire, everything else would
                // be guessing and risks breaking app traffic.
                if (type == null) {
                    if (typeMask and (DOCUMENT_BIT or ALL_BIT) == 0) return false
                } else {
                    val bit = TYPE_BITS[type] ?: 0
                    if (typeMask and (bit or ALL_BIT) == 0) return false
                }
            }
            if (request.type != null) {
                val bit = TYPE_BITS[request.type] ?: 0
                if (negatedTypeMask and bit != 0) return false
            }
            if (thirdParty != null) {
                val isThird = isThirdParty(request)
                if (isThird != thirdParty) return false
            }
            if (domains != null || negatedDomains != null) {
                val referer = request.refererHost
                if (domains != null &&
                    (referer == null || domains.none { hostMatches(referer, it) })
                ) {
                    return false
                }
                if (referer != null &&
                    negatedDomains?.any { hostMatches(referer, it) } == true
                ) {
                    return false
                }
            }
            if (denyAllow?.any { hostMatches(request.host, it) } == true) return false
            val pattern = pattern ?: return true // pure-domain rule
            val url = if (matchCase) request.url else lowerUrl
            return compiled().containsMatchIn(url)
        }

        private fun compiled(): Regex {
            regex?.let { return it }
            val built = buildRegex(pattern!!, hostAnchored, startAnchored, endAnchored)
            regex = built
            return built
        }

        private fun isThirdParty(request: UrlRequest): Boolean {
            val referer = request.refererHost
                // No referer: a document navigation is first-party (the
                // user/opener chose it); subresources are treated as
                // third-party, which is how ad SDK / tracker calls look.
                ?: return request.type != "document"
            return registrable(referer) != registrable(request.host)
        }
    }

    companion object {
        val EMPTY = UrlRuleSet(emptyMap(), emptyList(), 0, 0)
        private const val CACHE_MAX = 2048

        private val BEHAVIOUR_OPTIONS = setOf(
            "redirect", "redirect-rule", "csp", "cookie", "removeparam",
            "header", "badfilter", "urlblock", "replace", "jsonprune",
            "hls", "mp4", "network", "extension", "content", "jsinject",
        )
        private val TYPE_OPTIONS = setOf(
            "script", "image", "stylesheet", "xmlhttprequest", "document",
            "subdocument", "media", "font", "websocket", "ping", "object",
            "other", "all",
        )
        internal val TYPE_BITS: Map<String, Int> =
            TYPE_OPTIONS.mapIndexed { index, name -> name to (1 shl index) }.toMap()
        internal val DOCUMENT_BIT = TYPE_BITS.getValue("document")
        internal val ALL_BIT = TYPE_BITS.getValue("all")
        // Options that annotate a network rule without restricting it.
        private val IGNORED_OPTIONS = setOf(
            "stealth", "generichide", "elemhide", "specifichide",
            "genericblock", "third-party-popup", "empty", "mp4",
        )

        /** All-lists scale on device was 91k supported; cap leaves headroom. */
        const val MAX_TOTAL = 170_000
        private const val MAX_LINE_LENGTH = 16_384
        private const val MAX_PATTERN_LENGTH = 2_048
        private const val MAX_PATTERN_STARS = 16

        /**
         * Streaming builder (v0.6.3): list files feed line by line, so
         * raw lines of every content list are never held in RAM at
         * once. Past [MAX_TOTAL] rules are dropped and counted —
         * graceful degradation, never an OOM crash.
         */
        class Builder {
            private val byHost = HashMap<String, MutableList<Rule>>()
            private val generic = ArrayList<Rule>()
            private var supported = 0
            private var unsupported = 0
            var droppedCount = 0
                private set

            fun add(raw: String) {
                if (raw.length > MAX_LINE_LENGTH) {
                    unsupported++
                    return
                }
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("!") || line.startsWith("#")) return
                if (line.startsWith("[") && line.endsWith("]")) return
                if (line.contains("##") || line.contains("#@#") ||
                    line.contains("#$#") || line.contains("#%#") ||
                    line.contains("#?#")
                ) {
                    unsupported++
                    return
                }
                if (supported >= MAX_TOTAL) {
                    droppedCount++
                    return
                }
                val parsed = parseRule(line)
                if (parsed == null) {
                    unsupported++
                    return
                }
                supported++
                val (host, rule) = parsed
                if (host != null) {
                    byHost.getOrPut(host) { ArrayList(2) } += rule
                } else {
                    generic += rule
                }
            }

            fun build(): UrlRuleSet =
                UrlRuleSet(byHost, generic, supported, unsupported, droppedCount)
        }

        fun builder(): Builder = Builder()

        fun parse(lines: Iterable<String>): UrlRuleSet {
            val builder = Builder()
            for (line in lines) builder.add(line)
            return builder.build()
        }

        /** Returns (index host or null for generic, rule), or null if unsupported. */
        private fun parseRule(line: String): Pair<String?, Rule>? {
            var rest = line
            val exception = rest.startsWith("@@")
            if (exception) rest = rest.removePrefix("@@")
            if (rest.startsWith("/") && rest.endsWith("/") && rest.length > 2) return null

            // Split options: last '$' whose tail looks like an option list.
            var pattern = rest
            var options = ""
            val dollar = rest.lastIndexOf('$')
            if (dollar > 0) {
                val tail = rest.substring(dollar + 1)
                if (tail.isNotEmpty() && tail.all { it.isLetterOrDigit() || it in "-=|~.,_*" }) {
                    pattern = rest.substring(0, dollar)
                    options = tail
                }
            }
            // Bound regex cost: real patterns are short with few
            // wildcards; a hostile list must not plant a pattern
            // whose compiled form stalls per-request matching.
            if (pattern.isEmpty() || pattern.length > MAX_PATTERN_LENGTH ||
                pattern.count { it == '*' } > MAX_PATTERN_STARS
            ) return null

            var important = false
            var popupOnly = false
            var thirdParty: Boolean? = null
            var matchCase = false
            var typeMask = 0
            var negatedTypeMask = 0
            val domains = ArrayList<String>()
            val negatedDomains = ArrayList<String>()
            val denyAllow = ArrayList<String>()
            if (options.isNotEmpty()) {
                for (option in options.split(',')) {
                    val negated = option.startsWith("~")
                    val name = option.removePrefix("~").substringBefore('=')
                    val value = option.substringAfter('=', "")
                    when {
                        name in BEHAVIOUR_OPTIONS -> return null
                        name in IGNORED_OPTIONS -> Unit
                        name == "important" -> important = true
                        name == "popup" || name == "popunder" -> popupOnly = true
                        name == "third-party" || name == "first-party" ->
                            thirdParty = (name == "third-party") != negated
                        name == "match-case" -> matchCase = true
                        name in TYPE_OPTIONS -> {
                            val bit = TYPE_BITS.getValue(name)
                            if (negated) negatedTypeMask = negatedTypeMask or bit
                            else typeMask = typeMask or bit
                        }
                        name == "domain" -> for (entry in value.split('|')) {
                            if (entry.startsWith("~")) {
                                negatedDomains += entry.removePrefix("~").lowercase()
                            } else if (entry.isNotEmpty()) {
                                domains += entry.lowercase()
                            }
                        }
                        name == "denyallow" -> for (entry in value.split('|')) {
                            if (entry.isNotEmpty()) denyAllow += entry.lowercase()
                        }
                        else -> return null // unknown option: never half-apply
                    }
                }
            }

            val hostAnchored = pattern.startsWith("||")
            val startAnchored = !hostAnchored && pattern.startsWith("|")
            var endAnchored = false
            var body = when {
                hostAnchored -> pattern.removePrefix("||")
                startAnchored -> pattern.removePrefix("|")
                else -> pattern
            }
            if (body.endsWith("|") && body.length > 1) {
                endAnchored = true
                body = body.dropLast(1)
            }
            if (body.isEmpty()) return null
            val matchPattern = if (matchCase) body else body.lowercase()

            // Index host: ||host... or |scheme://host...
            var indexHost: String? = null
            var pureDomain = false
            if (hostAnchored) {
                val hostPart = body.takeWhile { it != '^' && it != '/' && it != '*' && it != ':' }
                indexHost = Blocklist.normalize(hostPart)
                if (indexHost == null) return null
                // ||host^ / ||host with nothing after: host match is enough.
                pureDomain = body == hostPart || body == "$hostPart^"
            } else if (startAnchored) {
                val schemeEnd = body.indexOf("://")
                if (schemeEnd > 0) {
                    val authority = body.substring(schemeEnd + 3)
                        .takeWhile { it != '/' && it != '^' && it != '*' && it != ':' }
                    indexHost = Blocklist.normalize(authority.removePrefix("www."))
                }
            }

            val token = if (indexHost == null) {
                // Longest literal run, used as a cheap substring prefilter.
                matchPattern.lowercase().split('*', '^', '|')
                    .maxByOrNull { it.length }
                    ?.takeIf { it.length >= 4 }
                    ?: return null // too generic to check safely per request
            } else {
                null
            }

            return indexHost to Rule(
                exception = exception,
                important = important,
                token = token,
                pattern = if (pureDomain) null else matchPattern,
                hostAnchored = hostAnchored,
                startAnchored = startAnchored,
                endAnchored = endAnchored,
                matchCase = matchCase,
                popupOnly = popupOnly,
                thirdParty = thirdParty,
                typeMask = typeMask,
                negatedTypeMask = negatedTypeMask,
                domains = domains.ifEmpty { null },
                negatedDomains = negatedDomains.ifEmpty { null },
                denyAllow = denyAllow.ifEmpty { null },
            )
        }

        private fun buildRegex(
            pattern: String,
            hostAnchored: Boolean,
            startAnchored: Boolean,
            endAnchored: Boolean,
        ): Regex {
            val out = StringBuilder()
            if (hostAnchored) out.append("^https?://(?:[^/]*\\.)?")
            else if (startAnchored) out.append('^')
            for (c in pattern) {
                when (c) {
                    '*' -> out.append(".*")
                    '^' -> out.append("(?:[^a-zA-Z0-9_\\-.%]|$)")
                    else -> out.append(Regex.escape(c.toString()))
                }
            }
            if (endAnchored) out.append('$')
            return Regex(out.toString())
        }

        internal fun hostMatches(host: String, domain: String): Boolean {
            val clean = domain.removeSuffix(".*")
            return host == clean || host.endsWith(".$clean") ||
                (domain.endsWith(".*") && host.startsWith("$clean."))
        }

        private val SECOND_LEVEL = setOf(
            "co.uk", "org.uk", "com.eg", "com.sa", "com.ae", "co.jp",
            "com.au", "com.br", "co.in", "com.tr", "com.ua", "co.za",
        )

        /** Registrable-domain approximation (last 2 labels, 3 for co.uk-style). */
        internal fun registrable(host: String): String {
            val labels = host.split('.')
            if (labels.size <= 2) return host
            val lastTwo = labels.takeLast(2).joinToString(".")
            return if (lastTwo in SECOND_LEVEL) {
                labels.takeLast(3).joinToString(".")
            } else {
                lastTwo
            }
        }
    }
}

/**
 * Aho-Corasick automaton over generic-rule literal tokens. One pass
 * over the URL reports each token index that occurs in it (once per
 * token), replacing a substring search per generic rule per request.
 */
internal class TokenAutomaton(tokens: List<String>) {
    private class Node {
        val next = HashMap<Char, Int>()
        var fail = 0
        var output: MutableList<Int>? = null
    }

    private val nodes = ArrayList<Node>().apply { add(Node()) }

    init {
        tokens.forEachIndexed { index, token ->
            var state = 0
            for (c in token) {
                val next = nodes[state].next[c]
                state = if (next != null) {
                    next
                } else {
                    nodes += Node()
                    nodes[state].next[c] = nodes.lastIndex
                    nodes.lastIndex
                }
            }
            (nodes[state].output ?: ArrayList<Int>().also { nodes[state].output = it }) += index
        }
        // Failure links, breadth-first; outputs inherit through them.
        val queue = ArrayDeque<Int>()
        for ((_, child) in nodes[0].next) queue.addLast(child)
        while (queue.isNotEmpty()) {
            val state = queue.removeFirst()
            for ((c, child) in nodes[state].next) {
                var fail = nodes[state].fail
                while (fail != 0 && c !in nodes[fail].next) fail = nodes[fail].fail
                nodes[child].fail = nodes[fail].next[c] ?: 0
                nodes[nodes[child].fail].output?.let { inherited ->
                    (nodes[child].output
                        ?: ArrayList<Int>().also { nodes[child].output = it }) += inherited
                }
                queue.addLast(child)
            }
        }
    }

    /** Calls [onToken] once per token found; stops when it returns false. */
    fun scan(text: String, onToken: (Int) -> Boolean) {
        var state = 0
        val seen = HashSet<Int>()
        for (c in text) {
            while (state != 0 && c !in nodes[state].next) state = nodes[state].fail
            state = nodes[state].next[c] ?: 0
            val output = nodes[state].output ?: continue
            for (index in output) {
                if (seen.add(index) && !onToken(index)) return
            }
        }
    }
}

/** Thread-safe holder, same contract as [BlocklistHolder]. */
class UrlRuleSetHolder(initial: UrlRuleSet = UrlRuleSet.EMPTY) {
    private val ref = AtomicReference(initial)
    fun current(): UrlRuleSet = ref.get()
    fun update(next: UrlRuleSet) = ref.set(next)
    fun isBlocked(request: UrlRequest): Boolean = ref.get().isBlocked(request)
}
