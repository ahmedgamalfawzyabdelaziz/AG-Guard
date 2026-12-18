package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import java.util.concurrent.atomic.AtomicReference

/**
 * Cosmetic rules: `domain##selector` element-hiding from the content
 * lists, injected as one `<style>` block into HTML documents for
 * that host, plus (v0.9.1) generic `##selector` rules and `#@#`
 * exceptions.
 *
 * Generic rules are capped hard, because the naive version is not
 * lightweight: measured 2026-12-18 across every content list, the
 * generic set is ~16.9k unique selectors / ~276KB of CSS, and this
 * proxy injects into documents with identity encoding — sending
 * that into every page (and iframe) would dwarf the page itself
 * and make the browser style-match 17k selectors on every DOM
 * change. So generic support is deliberately bounded:
 *  - simple class/id selectors only (`.ad-banner`, `#cookie-bar`):
 *    94% of the generic set, cheapest for the browser to match,
 *    and no attribute/procedural breakage surface;
 *  - at most [MAX_GENERIC] selectors and [MAX_GENERIC_BYTES] of
 *    CSS per document, chosen at load time by ad/annoyance keyword
 *    then shortest-first (most rules per injected byte); the rest
 *    are counted in [droppedCount], never silently half-applied;
 *  - injected into top-level documents only, not subdocuments
 *    (see MitmEngine): domain-specific rules still apply inside
 *    iframes, generic ones do not repeat per frame.
 * `#@#` exceptions (domain-specific and generic) subtract from
 * both layers, and `~domain##selector` is generic-with-exception,
 * matching list semantics. Plain `##` only: no `#$#` CSS injection,
 * no `:has()`/procedural selectors. Selectors are validated so a
 * list line can never break out of the style block.
 *
 * Memory (v0.6.3, after all-lists OOM on device at 133k cosmetic
 * rules): selectors are interned, per-domain storage is a plain
 * array, duplicates are dropped, and hard caps degrade gracefully
 * (extra rules counted in [droppedCount], never an OOM crash).
 * Parsing is streaming via [Builder] so list files are never held
 * in RAM as raw lines. Generic candidates are capped at
 * [MAX_GENERIC_CANDIDATES] unique selectors before selection.
 */
class CosmeticSet private constructor(
    private val byDomain: Map<String, Array<String>>,
    private val generic: Array<String>,
    private val exceptionsByDomain: Map<String, Array<String>>,
    val supportedCount: Int,
    val droppedCount: Int = 0,
    /** Generic selectors actually selected for injection. */
    val genericCount: Int = generic.size,
) {
    fun selectorsFor(host: String, includeGeneric: Boolean = true): List<String> {
        if (byDomain.isEmpty() && generic.isEmpty()) return emptyList()
        val result = ArrayList<String>()
        val exceptions = HashSet<String>()
        var current = host.lowercase().removeSuffix(".")
        while (true) {
            byDomain[current]?.let { result += it }
            exceptionsByDomain[current]?.let { exceptions += it }
            val dot = current.indexOf('.')
            if (dot < 0) break
            current = current.substring(dot + 1)
        }
        if (includeGeneric) result += generic
        if (exceptions.isEmpty()) return result.distinct()
        return result.distinct().filter { it !in exceptions }
    }

    class Builder {
        private val map = HashMap<String, ArrayList<String>>()
        private val exceptions = HashMap<String, ArrayList<String>>()
        private val genericCandidates = LinkedHashSet<String>()
        private val genericExceptions = HashSet<String>()
        private val intern = HashMap<String, String>()
        private var count = 0
        private var exceptionCount = 0
        var droppedCount = 0
            private set

        fun add(raw: String) {
            if (raw.length > 16_384) return
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("!") ||
                line.startsWith("[")
            ) {
                return
            }
            // Scriptlets and CSS-injection rules are not cosmetic.
            if (line.contains("#%#") || line.contains("#\$#") ||
                line.contains("#?#")
            ) {
                return
            }
            val exceptionSep = line.indexOf("#@#")
            if (exceptionSep >= 0) {
                addException(line, exceptionSep)
                return
            }
            val sep = line.indexOf("##")
            if (sep < 0) return
            val selector = validSelector(line.substring(sep + 2)) ?: return
            val (positive, negative) = splitDomains(line.substring(0, sep))
            // Negated domains on a hiding rule are exceptions for
            // those hosts, whether the rule is generic or specific.
            for (domain in negative) addException(domain, selector)
            if (positive.isEmpty()) {
                // Generic rule (##selector, or ~domain##selector).
                if (!SIMPLE_SELECTOR.matches(selector)) {
                    droppedCount++
                    return
                }
                if (selector !in genericCandidates &&
                    genericCandidates.size >= MAX_GENERIC_CANDIDATES
                ) {
                    droppedCount++
                    return
                }
                genericCandidates += selector
                return
            }
            for (domain in positive) {
                if (count >= MAX_TOTAL) {
                    droppedCount++
                    continue
                }
                val list = map.getOrPut(domain) { ArrayList(2) }
                if (list.size < MAX_SELECTORS_PER_HOST && selector !in list) {
                    list += selector
                    count++
                }
            }
        }

        private fun addException(line: String, sep: Int) {
            val selector = validSelector(line.substring(sep + 3)) ?: return
            val (positive, _) = splitDomains(line.substring(0, sep))
            if (positive.isEmpty()) {
                // #@#selector: never hide this anywhere.
                genericExceptions += selector
                return
            }
            for (domain in positive) addException(domain, selector)
        }

        private fun addException(domain: String, selector: String) {
            if (exceptionCount >= MAX_EXCEPTIONS) {
                droppedCount++
                return
            }
            val list = exceptions.getOrPut(domain) { ArrayList(2) }
            if (selector !in list) {
                list += selector
                exceptionCount++
            }
        }

        private fun validSelector(raw: String): String? {
            val selector = raw.trim()
            if (selector.isEmpty() || selector.length > 300 ||
                !SAFE_SELECTOR.matches(selector) ||
                selector.contains(":has") ||
                selector.contains(":contains") ||
                selector.contains("url(")
            ) {
                return null
            }
            return intern.getOrPut(selector) { selector }
        }

        private fun splitDomains(raw: String): Pair<List<String>, List<String>> {
            val positive = ArrayList<String>()
            val negative = ArrayList<String>()
            for (entry in raw.split(',')) {
                val domain = entry.trim().lowercase()
                if (domain.isEmpty()) continue
                if (domain.startsWith("~")) {
                    val clean = domain.removePrefix("~")
                    if (clean.contains('.')) negative += clean
                } else if (domain.contains('.')) {
                    positive += domain
                }
            }
            return positive to negative
        }

        fun build(): CosmeticSet {
            val compact = HashMap<String, Array<String>>(map.size)
            for ((domain, selectors) in map) {
                compact[domain] = selectors.toTypedArray()
            }
            val compactExceptions =
                HashMap<String, Array<String>>(exceptions.size)
            for ((domain, selectors) in exceptions) {
                compactExceptions[domain] = selectors.toTypedArray()
            }
            // Generic selection: keyword-bearing selectors first,
            // then shortest (most rules per injected byte), then
            // alphabetical for determinism across reloads.
            val ranked = genericCandidates
                .filter { it !in genericExceptions }
                .sortedWith(
                    compareBy(
                        { if (GENERIC_KEYWORD.containsMatchIn(it)) 0 else 1 },
                        { it.length },
                        { it },
                    ),
                )
            val selected = ArrayList<String>()
            var bytes = 0
            for (selector in ranked) {
                if (selected.size >= MAX_GENERIC ||
                    bytes + selector.length + 1 > MAX_GENERIC_BYTES
                ) {
                    droppedCount++
                    continue
                }
                selected += selector
                bytes += selector.length + 1
            }
            return CosmeticSet(
                compact,
                selected.toTypedArray(),
                compactExceptions,
                count + selected.size,
                droppedCount,
            )
        }
    }

    companion object {
        val EMPTY = CosmeticSet(emptyMap(), emptyArray(), emptyMap(), 0)
        private const val MAX_SELECTORS_PER_HOST = 500

        /** All-lists domain scale on device was 133k; cap leaves headroom. */
        const val MAX_TOTAL = 160_000

        /** Unique generic candidates kept before selection (~16.9k real). */
        const val MAX_GENERIC_CANDIDATES = 20_000

        /** Generic selectors injected per top-level document. */
        const val MAX_GENERIC = 3_000

        /** Generic CSS budget per document, commas included. */
        const val MAX_GENERIC_BYTES = 24_576

        /** #@# exception entries kept (~3.3k real across all lists). */
        const val MAX_EXCEPTIONS = 20_000

        private val SAFE_SELECTOR =
            Regex("""^[A-Za-z0-9\s\-_.,#\[\]=~^$*|:'">+()]+$""")
        private val SIMPLE_SELECTOR = Regex("""^[.#][A-Za-z0-9_-]+$""")
        private val GENERIC_KEYWORD = Regex(
            "ad|banner|cookie|consent|popup|promo|sponsor|newsletter|gdpr|subscribe",
            RegexOption.IGNORE_CASE,
        )

        fun parse(lines: Iterable<String>): CosmeticSet {
            val builder = Builder()
            for (line in lines) builder.add(line)
            return builder.build()
        }

        /** One style block hiding every selector; empty when none. */
        fun toCss(selectors: List<String>): String {
            if (selectors.isEmpty()) return ""
            return "<style>" + selectors.joinToString(",") +
                "{display:none!important}</style>"
        }
    }
}

class CosmeticSetHolder(initial: CosmeticSet = CosmeticSet.EMPTY) {
    private val ref = AtomicReference(initial)
    fun current(): CosmeticSet = ref.get()
    fun update(next: CosmeticSet) = ref.set(next)
    fun selectorsFor(host: String, includeGeneric: Boolean = true): List<String> =
        ref.get().selectorsFor(host, includeGeneric)
}
