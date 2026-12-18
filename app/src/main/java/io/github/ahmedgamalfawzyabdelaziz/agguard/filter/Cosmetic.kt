package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import java.util.concurrent.atomic.AtomicReference

/**
 * Cosmetic rules (v0.6.0): `domain##selector` element-hiding from the
 * content lists (Base, Popups, Cookie Notices, ...), injected as one
 * `<style>` block into HTML documents for that host.
 *
 * Deliberately narrow, same contract as [ScriptletSet]:
 *  - domain-specific rules only. Generic `##selector` rules number in
 *    the tens of thousands; injecting them into every page is heavy
 *    and breakage-prone, so they stay unsupported and counted.
 *  - plain `##` only: no `#@#` exceptions, no `#$#` CSS injection,
 *    no `:has()`/procedural selectors (rejected by validation below).
 *  - selectors are validated so a list line can never break out of
 *    the style block or the document.
 *
 * Memory (v0.6.3, after all-lists OOM on device at 133k cosmetic
 * rules): selectors are interned — the same `.cookie-banner` repeated
 * for thousands of domains is stored once — per-domain storage is a
 * plain array, duplicates per domain are dropped, and a hard total
 * cap degrades gracefully (extra rules counted in [droppedCount],
 * never an OOM crash). Parsing is streaming via [Builder] so list
 * files are never held in RAM as raw lines.
 */
class CosmeticSet private constructor(
    private val byDomain: Map<String, Array<String>>,
    val supportedCount: Int,
    val droppedCount: Int = 0,
) {
    fun selectorsFor(host: String): List<String> {
        if (byDomain.isEmpty()) return emptyList()
        val result = ArrayList<String>()
        var current = host.lowercase().removeSuffix(".")
        while (true) {
            byDomain[current]?.let { result += it }
            val dot = current.indexOf('.')
            if (dot < 0) break
            current = current.substring(dot + 1)
            if (!current.contains('.')) {
                byDomain[current]?.let { result += it }
                break
            }
        }
        return result.distinct()
    }

    class Builder {
        private val map = HashMap<String, ArrayList<String>>()
        private val intern = HashMap<String, String>()
        private var count = 0
        var droppedCount = 0
            private set

        fun add(raw: String) {
            if (raw.length > 16_384) return
            val line = raw.trim()
            val sep = line.indexOf("##")
            if (sep <= 0) return
            // Skip scriptlets, exceptions and CSS-injection rules.
            if (line.contains("#%#") || line.contains("#@#") ||
                line.contains("#\$#") || line.contains("#?#")
            ) {
                return
            }
            val rawSelector = line.substring(sep + 2).trim()
            if (rawSelector.isEmpty() || rawSelector.length > 300 ||
                !SAFE_SELECTOR.matches(rawSelector) ||
                rawSelector.contains(":has") || rawSelector.contains(":contains") ||
                rawSelector.contains("url(")
            ) {
                return
            }
            val selector = intern.getOrPut(rawSelector) { rawSelector }
            val domains = line.substring(0, sep)
                .split(',').map { it.trim().lowercase() }
                .filter { it.isNotEmpty() && !it.startsWith("~") && it.contains('.') }
            for (domain in domains) {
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

        fun build(): CosmeticSet {
            val compact = HashMap<String, Array<String>>(map.size)
            for ((domain, selectors) in map) {
                compact[domain] = selectors.toTypedArray()
            }
            return CosmeticSet(compact, count, droppedCount)
        }
    }

    companion object {
        val EMPTY = CosmeticSet(emptyMap(), 0)
        private const val MAX_SELECTORS_PER_HOST = 500

        /** All-lists scale on device was 133k; cap leaves headroom. */
        const val MAX_TOTAL = 160_000
        private val SAFE_SELECTOR = Regex("""^[A-Za-z0-9\s\-_.,#\[\]=~^$*|:'">+()]+$""")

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
    fun selectorsFor(host: String): List<String> = ref.get().selectorsFor(host)
}
