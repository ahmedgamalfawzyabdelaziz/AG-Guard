package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import org.junit.Assert.assertFalse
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
        // v3 (v0.8.0): on device adultPage stayed 0 with the
        // toggle on — signals were read too early (unblur at
        // interactive) and only from head metadata. Now body/link
        // text is scanned, unblur needs load + two clean checks,
        // and SPA/back/visibility returns re-blur and recheck.
        assertTrue(AdultPageGuard.VERSION >= 3)
        assertTrue(js.contains("document.body.innerText"))
        assertTrue(js.contains("cleanChecks>=2"))
        assertTrue(js.contains("pushState"))
        assertTrue(js.contains("visibilitychange"))
        assertTrue(js.contains("MutationObserver"))
        // v4 (v0.8.4): guard reached pages (adultGuardInjections=3)
        // but adultPage stayed 0 — the page declared no signal.
        // Broader keywords plus a user report button that stores
        // this page pattern locally and blocks it from then on.
        assertTrue(AdultPageGuard.VERSION >= 4)
        assertTrue(js.contains("حجب هذه الصفحة"))
        assertTrue(js.contains("m=adultReport"))
        assertTrue(js.contains("اباحيه"))
        // v5 (v0.8.5): the button never appeared on device — it
        // waited for classification to pass and top frame only.
        // Now immediate, every frame, shadow DOM, re-appended,
        // and back/forward reloads for a fresh check.
        assertTrue(AdultPageGuard.VERSION >= 5)
        assertTrue(js.contains("attachShadow"))
        assertTrue(js.contains("reportBtn();check();"))
        assertFalse(js.contains("window.top!==window"))
        assertTrue(js.contains("back_forward"))
        assertTrue(js.contains("2147483647!important"))
    }

    @Test
    fun `reported page pattern blocks only that page`() {
        FilterLists.reportAdultPage("videos.example", "/watch/abc")
        assertTrue(FilterLists.isAdultReportedPage("videos.example", "/watch/abc"))
        assertTrue(FilterLists.isAdultReportedPage("www.videos.example", "/watch/abc?x=1"))
        assertFalse(FilterLists.isAdultReportedPage("videos.example", "/watch/other"))
        assertFalse(FilterLists.isAdultReportedPage("other.example", "/watch/abc"))
    }
}
