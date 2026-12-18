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
        assertTrue(js.contains("\\u0627\\u0628\\u0627\\u062d\\u064a")) // normalized, ASCII-escaped
        // A match stops media and shows the calm message; the
        // mechanism is counted without recording the page URL.
        assertTrue(js.contains("querySelectorAll('video,audio')"))
        assertTrue(js.contains("beacon('adultPage')"))
        assertTrue(js.contains("\\u0645\\u0635\\u0646")) // calm message, escaped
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
        assertTrue(js.contains("\\u062d\\u062c\\u0628")) // report button label, escaped
        assertTrue(js.contains("m=adultReport"))
        assertTrue(js.contains("\\u0627\\u0628\\u0627\\u062d\\u064a\\u0647"))
        // v5 (v0.8.5): the button never appeared on device — it
        // waited for classification to pass and top frame only.
        // Now immediate, every frame, shadow DOM, re-appended,
        // and back/forward reloads for a fresh check.
        assertTrue(AdultPageGuard.VERSION >= 5)
        // v6 (v0.8.6): button still invisible and adultPage=0.
        // Root cause: HtmlInject round-trips body as ISO-8859-1,
        // so raw Arabic in the script became '?' bytes — Arabic
        // keywords never matched. JS is now pure ASCII (\uXXXX
        // escapes), button is a plain fixed element (no shadow
        // DOM), and beacons prove execution + rendering.
        assertTrue(AdultPageGuard.VERSION >= 6)
        assertTrue(js.all { it.code < 128 })
        assertFalse(js.contains("attachShadow"))
        assertTrue(js.contains("beacon('adultGuardRan')"))
        assertTrue(js.contains("beacon('buttonRendered')"))
        assertTrue(js.contains("getBoundingClientRect"))
        assertFalse(js.contains("reportBtn();check();"))
        assertFalse(js.contains("window.top!==window"))
        assertTrue(js.contains("back_forward"))
        assertTrue(js.contains("2147483647!important"))
        // v7 (v0.8.7): button in every frame showed twice on
        // device — over the embedded player and below it. Now
        // top frame only, bottom corner; classification still
        // runs in every frame.
        assertTrue(AdultPageGuard.VERSION >= 7)
        assertTrue(js.contains("window.top===window.self"))
        assertTrue(js.contains("if(done||!topFrame||!weak)return"))
        assertTrue(js.contains("bottom:16px!important"))
        assertTrue(js.contains("left:16px!important"))
        // v8 (v0.8.8): button on every page was unacceptable.
        // It renders only on a weak/ambiguous signal (score 1);
        // clean pages never see it, strong pages block outright.
        assertTrue(AdultPageGuard.VERSION >= 8)
        assertTrue(js.contains("medium>=2?2:(medium>=1?1:0)"))
        assertTrue(js.contains("if(done||!topFrame||!weak)return"))
        assertTrue(js.contains("weak=(sc===1);if(weak)reportBtn()"))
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
