package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CosmeticTest {

    @Test
    fun `domain cosmetic rules match host and subdomains`() {
        val set = CosmeticSet.parse(
            listOf(
                "video-host.example##div.popup-overlay",
                "example.com,www.example.com##.cookie-banner",
                "video-host.example#\$#.x { color: red }",
                "video-host.example##div:has(> .ad)",
                "video-host.example##</style><script>alert(1)</script>",
                "! comment.example##.from-comment",
            ),
        )
        assertEquals(listOf("div.popup-overlay"), set.selectorsFor("video-host.example"))
        assertEquals(listOf("div.popup-overlay"), set.selectorsFor("www.video-host.example"))
        assertEquals(listOf(".cookie-banner"), set.selectorsFor("www.example.com"))
        assertTrue(set.selectorsFor("other.example").isEmpty())
        assertEquals(
            "<style>div.popup-overlay{display:none!important}</style>",
            CosmeticSet.toCss(set.selectorsFor("video-host.example")),
        )
        assertEquals("", CosmeticSet.toCss(emptyList()))
    }

    @Test
    fun `generic rules apply everywhere except exceptions and frames`() {
        // v0.9.1: generic ## support, capped; #@# subtracts;
        // ~domain## is generic-with-exception; complex generic
        // selectors stay unsupported.
        val set = CosmeticSet.parse(
            listOf(
                "##.generic-ad",
                "##div.ad-container > .inner",
                "~shop.example##.promo-banner",
                "news.example#@#.generic-ad",
                "news.example##.news-ad",
                "blog.example#@#.news-ad",
                "#@#.never-hide",
                "##.never-hide",
            ),
        )
        // Top-level document: generic + domain rules.
        assertEquals(
            setOf(".news-ad", ".promo-banner"),
            set.selectorsFor("news.example").toSet(),
        )
        assertEquals(
            setOf(".generic-ad", ".promo-banner"),
            set.selectorsFor("other.example").toSet(),
        )
        // Negated domain does not get the generic rule.
        assertEquals(
            setOf(".generic-ad"),
            set.selectorsFor("www.shop.example").toSet(),
        )
        // Subdocument: domain rules only, no generic repeat per frame.
        assertEquals(
            listOf(".news-ad"),
            set.selectorsFor("news.example", includeGeneric = false),
        )
        assertTrue(
            set.selectorsFor("other.example", includeGeneric = false).isEmpty(),
        )
        // Generic exception removes it everywhere.
        assertTrue(".never-hide" !in set.selectorsFor("other.example"))
        assertEquals(2, set.genericCount)
    }

    @Test
    fun `generic selection is byte capped and keyword first`() {
        val builder = CosmeticSet.Builder()
        // Generic candidates past real all-lists scale (~16.9k):
        // selection must stay within the per-document byte budget.
        for (i in 0 until 20_000) {
            builder.add("##.ad-slot-$i")
            builder.add("##.plain-thing-$i")
        }
        val set = builder.build()
        assertTrue(set.genericCount <= CosmeticSet.MAX_GENERIC)
        val cssBytes = set.selectorsFor("other.example")
            .sumOf { it.length + 1 }
        assertTrue(cssBytes <= CosmeticSet.MAX_GENERIC_BYTES)
        assertTrue(set.droppedCount > 0)
        // Keyword-bearing selectors win the budget.
        assertTrue(
            set.selectorsFor("other.example").all { it.contains("ad-") },
        )
    }
}
