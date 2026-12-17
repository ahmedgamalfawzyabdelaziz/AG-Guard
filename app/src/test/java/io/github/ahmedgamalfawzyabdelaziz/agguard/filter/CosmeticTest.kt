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
                "##.generic-ad",
                "video-host.example#@#.popup-overlay",
                "video-host.example#\$#.x { color: red }",
                "video-host.example##div:has(> .ad)",
                "video-host.example##</style><script>alert(1)</script>",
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
}
