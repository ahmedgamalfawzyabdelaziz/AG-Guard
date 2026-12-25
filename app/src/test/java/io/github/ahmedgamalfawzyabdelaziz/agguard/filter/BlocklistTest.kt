package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlocklistTest {

    private val list = Blocklist.parse(
        listOf(
            "# comment",
            "! another comment",
            "[Adblock Plus 2.0]",
            "||doubleclick.net^",
            "||ads.example.com^\$important",
            "@@||good.ads.example.com^",
            "0.0.0.0 tracker.example.org",
            "127.0.0.1 localhost",
            "plain.example.net",
            "example.com##.ad-banner", // cosmetic rule: ignored in Phase 1
            "||example.com/banner^", // URL rule: ignored in Phase 1
            "",
        ),
    )

    @Test
    fun `adblock domain rule blocks domain and subdomains`() {
        assertTrue(list.isBlocked("doubleclick.net"))
        assertTrue(list.isBlocked("stats.doubleclick.net"))
        assertTrue(list.isBlocked("a.b.doubleclick.net"))
    }

    @Test
    fun `look-alike suffix is not blocked`() {
        assertFalse(list.isBlocked("notdoubleclick.net"))
        assertFalse(list.isBlocked("doubleclick.net.evil.com"))
    }

    @Test
    fun `exception wins over block including subdomains`() {
        assertTrue(list.isBlocked("ads.example.com"))
        assertTrue(list.isBlocked("x.ads.example.com"))
        assertFalse(list.isBlocked("good.ads.example.com"))
        assertFalse(list.isBlocked("deep.good.ads.example.com"))
    }

    @Test
    fun `hosts and plain formats are parsed`() {
        assertTrue(list.isBlocked("tracker.example.org"))
        assertTrue(list.isBlocked("sub.tracker.example.org"))
        assertTrue(list.isBlocked("plain.example.net"))
        assertFalse(list.isBlocked("localhost"))
    }

    @Test
    fun `case trailing dot and port are normalized`() {
        assertTrue(list.isBlocked("DoubleClick.NET."))
        assertTrue(list.isBlocked("doubleclick.net:443"))
    }

    @Test
    fun `unsupported rules are counted as ignored not silently applied`() {
        // cosmetic rule + URL rule + the localhost hosts entry
        assertEquals(3, list.ignoredLines)
        assertFalse(list.isBlocked("example.com"))
    }

    @Test
    fun `ip literals are never blocked by domain rules`() {
        assertFalse(list.isBlocked("203.0.113.10"))
        assertFalse(list.isBlocked("[2001:db8::1]"))
    }

    @Test
    fun `holder swaps snapshots atomically`() {
        val holder = BlocklistHolder(list)
        assertTrue(holder.isBlocked("doubleclick.net"))
        holder.update(Blocklist.EMPTY)
        assertFalse(holder.isBlocked("doubleclick.net"))
    }

    @Test
    fun `context modifiers are not widened and badfilter cancels`() {
        val parsed = Blocklist.parse(
            listOf(
                "||third.example.com^\$third-party",
                "||scoped.example.com^\$domain=example.org",
                "||cancelled.example.com^",
                "||cancelled.example.com^\$badfilter",
                "||kept.example.com^\$important",
                "@@||allowed.example.com^",
                "@@||allowed.example.com^\$badfilter",
                "0.0.0.0 allowed.example.com",
            ),
        )
        assertFalse(parsed.isBlocked("third.example.com"))
        assertFalse(parsed.isBlocked("scoped.example.com"))
        assertFalse(parsed.isBlocked("cancelled.example.com"))
        assertTrue(parsed.isBlocked("kept.example.com"))
        assertTrue(parsed.isBlocked("allowed.example.com"))
    }

    @Test
    fun `github download hosts are never inspected but stay list blockable`() {
        val downloads = listOf(
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "codeload.github.com",
            "raw.githubusercontent.com",
            "media.githubusercontent.com",
        )
        for (host in downloads) {
            assertTrue(host, PushAllowlist.isNeverInspectHost(host))
            // Not list-protected: a filter list naming it still blocks.
            assertFalse(host, PushAllowlist.isListProtectedHost(host))
            val parsed = Blocklist.parse(listOf("||$host^"))
            assertTrue(host, parsed.isBlocked(host))
        }
        // Pages and API stay inspected; look-alikes inherit nothing.
        assertFalse(PushAllowlist.isNeverInspectHost("github.com"))
        assertFalse(PushAllowlist.isNeverInspectHost("api.github.com"))
        assertFalse(
            PushAllowlist.isNeverInspectHost(
                "objects.githubusercontent.com.evil.example",
            ),
        )
        assertFalse(
            PushAllowlist.isNeverInspectHost(
                "evil-objects.githubusercontent.com.evil.example",
            ),
        )
    }
}
