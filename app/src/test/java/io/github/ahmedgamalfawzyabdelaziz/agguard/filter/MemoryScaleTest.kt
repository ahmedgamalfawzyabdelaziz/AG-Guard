package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.6.3 regression: with every filter enabled the app OOM-crashed
 * on start (256MB heap) at ~313k domain rules, 91k URL rules,
 * 133k cosmetic rules and 3k scriptlets. These tests feed builders
 * at that scale (and past the caps) and pin the compactness
 * invariants the fix relies on: streaming builders, interned
 * cosmetic selectors, dedupe, and hard caps that drop-and-count
 * instead of growing until OOM.
 */
class MemoryScaleTest {

    @Test
    fun `all-lists scale parses through streaming builders`() {
        val url = UrlRuleSet.builder()
        val scriptlets = ScriptletSet.builder()
        val cosmetic = CosmeticSet.Builder()
        // 91k URL rules, 133k cosmetic, 3k scriptlets, interleaved
        // the way FilterLists.loadContent streams list files.
        for (i in 0 until 133_000) {
            cosmetic.add("site$i.example.com##.cookie-banner")
            if (i < 91_000) url.add("||ads$i.example.com^\$third-party")
            if (i < 3_000) {
                scriptlets.add(
                    "site$i.example.com#%#//scriptlet('prevent-window-open')",
                )
            }
        }
        val urlSet = url.build()
        val cosmeticSet = cosmetic.build()
        val scriptletSet = scriptlets.build()
        assertEquals(91_000, urlSet.supportedCount)
        assertEquals(133_000, cosmeticSet.supportedCount)
        assertEquals(3_000, scriptletSet.supportedCount)
        assertEquals(0, cosmeticSet.droppedCount)
        assertTrue(urlSet.isBlocked(UrlRequest("https://ads42.example.com/x.js", "ads42.example.com", "news.example", "script")))
        assertEquals(listOf(".cookie-banner"), cosmeticSet.selectorsFor("site42.example.com"))
    }

    @Test
    fun `cosmetic selectors are interned and deduped per domain`() {
        val set = CosmeticSet.parse(
            listOf(
                "a.example.com##.cookie-banner",
                "b.example.com##.cookie-banner",
                "a.example.com##.cookie-banner",
            ),
        )
        assertEquals(2, set.supportedCount)
        assertSame(
            set.selectorsFor("a.example.com")[0],
            set.selectorsFor("b.example.com")[0],
        )
    }

    @Test
    fun `caps drop and count instead of growing without bound`() {
        val cosmetic = CosmeticSet.Builder()
        for (i in 0 until CosmeticSet.MAX_TOTAL + 5_000) {
            cosmetic.add("site$i.example.com##.ad-$i")
        }
        val set = cosmetic.build()
        assertEquals(CosmeticSet.MAX_TOTAL, set.supportedCount)
        assertEquals(5_000, set.droppedCount)

        val scriptlets = ScriptletSet.builder()
        for (i in 0 until ScriptletSet.MAX_TOTAL + 100) {
            scriptlets.add("site$i.example.com#%#//scriptlet('prevent-window-open')")
        }
        assertEquals(ScriptletSet.MAX_TOTAL, scriptlets.build().supportedCount)
        assertEquals(100, scriptlets.droppedCount)
    }

    @Test
    fun `domain merge dedupes at all-lists scale`() {
        val lines = (0 until 313_000).map { "||ads$it.example.com^" } +
            (0 until 10_000).map { "||ads$it.example.com^" }
        val merged = Blocklist.merge(
            listOf(Blocklist.parse(lines)),
            listOf("ok.example.com"),
        )
        assertEquals(313_000, merged.blockedCount)
        assertTrue(merged.isBlocked("ads42.example.com"))
        assertTrue(!merged.isBlocked("ok.example.com"))
    }

    @Test
    fun `v0_9_1 all-lists scale with generic cosmetic and new scriptlets`() {
        // Measured 2026-12-18 with every content list enabled
        // (EasyPrivacy included): ~141k URL rules, ~133k domain
        // cosmetic + ~16.9k generic candidates, ~9.7k scriptlets.
        // Builders must hold that scale with caps intact and
        // lookups indexed, not scanned.
        val url = UrlRuleSet.builder()
        val scriptlets = ScriptletSet.builder()
        val cosmetic = CosmeticSet.Builder()
        for (i in 0 until 141_000) {
            url.add("||tracker$i.example.com^\$third-party")
        }
        for (i in 0 until 133_000) {
            cosmetic.add("site$i.example.com##.cookie-banner")
        }
        for (i in 0 until 16_900) {
            cosmetic.add("##.ad-generic-$i")
        }
        for (i in 0 until 9_700) {
            scriptlets.add(
                "site$i.example.com#%#//scriptlet('set-constant', 'flag$i', 'false')",
            )
        }
        val urlSet = url.build()
        val cosmeticSet = cosmetic.build()
        val scriptletSet = scriptlets.build()
        assertEquals(141_000, urlSet.supportedCount)
        assertEquals(9_700, scriptletSet.supportedCount)
        assertEquals(0, scriptletSet.droppedCount)
        assertTrue(cosmeticSet.genericCount in 1..CosmeticSet.MAX_GENERIC)
        // Indexed lookup: exact host hits, unrelated host misses,
        // generic payload stays within its byte budget.
        assertEquals(1, scriptletSet.forHost("www.site42.example.com").size)
        assertTrue(scriptletSet.forHost("unrelated.example").isEmpty())
        val genericBytes = cosmeticSet.selectorsFor("unrelated.example")
            .sumOf { it.length + 1 }
        assertTrue(genericBytes <= CosmeticSet.MAX_GENERIC_BYTES)
        assertTrue(
            urlSet.isBlocked(
                UrlRequest(
                    "https://tracker42.example.com/pixel",
                    "tracker42.example.com",
                    "news.example",
                    "image",
                ),
            ),
        )
    }
}
