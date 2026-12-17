package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import org.junit.Assert.assertTrue
import org.junit.Test

class AdultPageGuardTest {

    @Test
    fun `guard checks rating metadata and title signals`() {
        val js = AdultPageGuard.JS
        assertTrue(js.startsWith("<script>"))
        // Explicit rating metadata is the strongest page signal.
        assertTrue(js.contains("rta-5042"))
        assertTrue(js.contains("restricted to adults"))
        // Title / og:title / URL keywords, Arabic and English.
        assertTrue(js.contains("og:title"))
        assertTrue(js.contains("decodeURIComponent(location.pathname"))
        assertTrue(js.contains("اباحي")) // normalized form
        // A match stops media and shows the calm message; the
        // mechanism is counted without recording the page URL.
        assertTrue(js.contains("querySelectorAll('video,audio')"))
        assertTrue(js.contains("beacon('adultPage')"))
        assertTrue(js.contains("مصنّفة كمحتوى للبالغين"))
        assertTrue(AdultPageGuard.VERSION >= 1)
        // v2 (v0.7.9): thumbnail still showed and back-navigation
        // reopened a blocked page on device. Media is blurred
        // until the page passes, signals cover meta/JSON-LD/
        // headings/alt text with Arabic normalization, and a
        // bfcache restore is covered and reloaded for recheck.
        assertTrue(AdultPageGuard.VERSION >= 2)
        assertTrue(js.contains("blur(28px)"))
        assertTrue(js.contains("og:image:alt"))
        assertTrue(js.contains("application/ld+json"))
        assertTrue(js.contains("h1,h2"))
        assertTrue(js.contains("bfcacheRecheck"))
        assertTrue(js.contains("e.persisted"))
        assertTrue(js.contains("popstate"))
    }
}
