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
        assertTrue(js.contains("إباحي"))
        // A match stops media and shows the calm message; the
        // mechanism is counted without recording the page URL.
        assertTrue(js.contains("querySelectorAll('video,audio')"))
        assertTrue(js.contains("m=adultPage"))
        assertTrue(js.contains("مصنّفة كمحتوى للبالغين"))
        assertTrue(AdultPageGuard.VERSION >= 1)
    }
}
