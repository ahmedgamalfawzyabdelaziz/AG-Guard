package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlRulesTest {

    private fun request(
        url: String,
        referer: String? = null,
        type: String? = "document",
    ): UrlRequest {
        val host = url.substringAfter("://").substringBefore('/').substringBefore(':')
        return UrlRequest(url, host, referer, type)
    }

    @Test
    fun `popup rule blocks document navigation but not subresource`() {
        val rules = UrlRuleSet.parse(listOf("||popads.example^\$popup"))
        assertTrue(
            rules.isBlocked(
                request("https://popads.example/landing", referer = "video-host.example"),
            ),
        )
        assertFalse(
            rules.isBlocked(
                request("https://popads.example/x.js", referer = "video-host.example", type = "script"),
            ),
        )
    }

    @Test
    fun `third-party rule respects referer`() {
        val rules = UrlRuleSet.parse(listOf("||tracker.example^\$third-party"))
        assertTrue(
            rules.isBlocked(
                request("https://tracker.example/pixel", referer = "news.site", type = "image"),
            ),
        )
        assertFalse(
            rules.isBlocked(
                request("https://tracker.example/pixel", referer = "www.tracker.example", type = "image"),
            ),
        )
        // Direct navigation is first-party.
        assertFalse(rules.isBlocked(request("https://tracker.example/")))
    }

    @Test
    fun `domain option scopes rule to referer`() {
        val rules = UrlRuleSet.parse(
            listOf("||ads.example/banner*\$domain=video-host.example|~safe.video-host.example"),
        )
        assertTrue(
            rules.isBlocked(
                request("https://ads.example/banner1.js", referer = "video-host.example", type = "script"),
            ),
        )
        assertFalse(
            rules.isBlocked(
                request("https://ads.example/banner1.js", referer = "other.site", type = "script"),
            ),
        )
        assertFalse(
            rules.isBlocked(
                request("https://ads.example/banner1.js", referer = "safe.video-host.example", type = "script"),
            ),
        )
    }

    @Test
    fun `exception wins unless important`() {
        val rules = UrlRuleSet.parse(
            listOf(
                "||ads.example^",
                "@@||ads.example/allowed.js\$script",
                "||ads.example/forced.js\$important,script",
            ),
        )
        assertTrue(rules.isBlocked(request("https://ads.example/x.js", type = "script")))
        assertFalse(rules.isBlocked(request("https://ads.example/allowed.js", type = "script")))
        assertTrue(rules.isBlocked(request("https://ads.example/forced.js", type = "script")))
    }

    @Test
    fun `redirector subdomain rule from base filter shape`() {
        // Real Base-filter shape for the user's redirector example: the
        // subdomains are covered, the apex is not (documented gap).
        val rules = UrlRuleSet.parse(
            listOf(
                "||nope.redirector.example^",
                "||nopetube.redirector.example^",
            ),
        )
        assertTrue(rules.isBlocked(request("https://nope.redirector.example/x")))
        assertFalse(
            rules.isBlocked(
                request("https://redirector.example/redirect?to=example"),
            ),
        )
    }

    @Test
    fun `generic and start anchored patterns`() {
        val rules = UrlRuleSet.parse(
            listOf(
                "/popunder.js\$script",
                "|https://cdn.example/ads/*",
            ),
        )
        assertTrue(
            rules.isBlocked(
                request("https://anything.example/popunder.js", type = "script"),
            ),
        )
        assertTrue(rules.isBlocked(request("https://cdn.example/ads/banner", type = "image")))
        assertFalse(rules.isBlocked(request("https://cdn.example/content/banner", type = "image")))
    }

    @Test
    fun `cosmetic scriptlet regex and behaviour rules are unsupported`() {
        val rules = UrlRuleSet.parse(
            listOf(
                "video-host.example#%#//scriptlet('abort-current-inline-script', 'document.createElement')",
                "example.com##.ad-banner",
                "/banner[0-9]+/",
                "||ads.example^\$redirect=noopjs",
                "||ads.example^\$popup",
            ),
        )
        assertEquals(1, rules.supportedCount)
        assertEquals(4, rules.unsupportedCount)
    }

    @Test
    fun `generic patterns found by token automaton including overlaps`() {
        val rules = UrlRuleSet.parse(
            listOf(
                "/popunder.js\$script",
                "/under.js\$script",
                "ads/banner*\$image",
                "/never-matches-this\$script",
            ),
        )
        assertTrue(
            rules.isBlocked(request("https://x.example/popunder.js", type = "script")),
        )
        assertTrue(
            rules.isBlocked(request("https://x.example/ads/banner2.png", type = "image")),
        )
        assertFalse(
            rules.isBlocked(request("https://x.example/main.js", type = "script")),
        )
    }

    @Test
    fun `matching stays fast at base filter scale`() {
        // v0.5.0 regression guard: ~80k host rules + ~3k generic
        // patterns must not make every inspected request scan
        // thousands of substring searches. Generous threshold for CI;
        // the point is orders of magnitude, not microseconds.
        val lines = ArrayList<String>()
        for (i in 0 until 80_000) lines += "||ads$i.example.com^"
        for (i in 0 until 3_000) lines += "/tracker-token-$i.js\$script"
        lines += "||popads.example^\$popup"
        val rules = UrlRuleSet.parse(lines)
        val requests = (0 until 200).map { i ->
            request(
                "https://cdn$i.site.example/assets/js/main.bundle.js?v=$i",
                referer = "news.example",
                type = "script",
            )
        }
        // Warm up regex/automaton paths, then measure uncached URLs.
        requests.forEach { rules.isBlocked(it) }
        val fresh = (0 until 2_000).map { i ->
            request(
                "https://static$i.site.example/css/site.css?x=$i",
                referer = "news.example",
                type = "stylesheet",
            )
        }
        val start = System.nanoTime()
        var blocked = 0
        for (req in fresh) if (rules.isBlocked(req)) blocked++
        val avgMicros = (System.nanoTime() - start) / 1_000 / fresh.size
        assertEquals(0, blocked)
        assertTrue("avg match $avgMicros us", avgMicros < 500)
        assertTrue(
            rules.isBlocked(
                request("https://popads.example/land", referer = "video-host.example"),
            ),
        )
    }

    @Test
    fun `type option does not fire on unknown type except document`() {
        val rules = UrlRuleSet.parse(
            listOf(
                "||ads.example/script.js\$script",
                "||ads.example/page\$document",
            ),
        )
        assertFalse(rules.isBlocked(request("https://ads.example/script.js", type = null)))
        assertTrue(rules.isBlocked(request("https://ads.example/page", type = null)))
    }

    @Test
    fun `oversized patterns and lines are rejected`() {
        val longPattern = "||example.com/" + "a".repeat(3_000) + "^"
        val manyStars = "||example.com/" + "*a".repeat(20)
        val longLine = "||example.com/" + "a".repeat(20_000)
        val set = UrlRuleSet.parse(listOf(longPattern, manyStars, longLine))
        assertEquals(0, set.supportedCount)
        assertEquals(3, set.unsupportedCount)
        // A normal rule still parses.
        assertEquals(
            1,
            UrlRuleSet.parse(listOf("||ads.example.com^")).supportedCount,
        )
    }
}
