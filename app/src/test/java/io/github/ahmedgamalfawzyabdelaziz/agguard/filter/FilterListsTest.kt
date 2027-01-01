package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterListsTest {

    @Test
    fun `staleness logic`() {
        val now = 100L * 24 * 60 * 60 * 1000
        assertTrue(FilterLists.isStale(0L, now))
        assertFalse(FilterLists.isStale(now - 1000, now))
        assertTrue(FilterLists.isStale(now - FilterLists.STALE_AFTER_MS, now))
        assertFalse(FilterLists.isStale(now - FilterLists.STALE_AFTER_MS + 1, now))
    }

    @Test
    fun `next check delay arms for oldest list going stale`() {
        val now = 100L * 24 * 60 * 60 * 1000
        val hour = 60L * 60 * 1000
        // No enabled lists: check again in a day.
        assertEquals(FilterLists.STALE_AFTER_MS, FilterLists.nextCheckDelayMs(emptyList(), now))
        // Fresh list: due exactly when it turns 24h old.
        assertEquals(23 * hour, FilterLists.nextCheckDelayMs(listOf(now - hour), now))
        // Oldest enabled list wins.
        assertEquals(
            2 * hour,
            FilterLists.nextCheckDelayMs(listOf(now - hour, now - 22 * hour), now),
        )
        // Already stale or never downloaded: hourly retry, never zero/negative
        // (a zero delay would busy-loop the service handler).
        assertEquals(FilterLists.RETRY_AFTER_MS, FilterLists.nextCheckDelayMs(listOf(now - 28 * hour), now))
        assertEquals(FilterLists.RETRY_AFTER_MS, FilterLists.nextCheckDelayMs(listOf(0L), now))
    }

    @Test
    fun `adguard dns syntax parsing`() {
        val list = Blocklist.parse(
            listOf(
                "! Title: AdGuard DNS filter",
                "||ads.example.com^",
                "||tracker.example.net^\$third-party",
                "@@||good.ads.example.com^",
                "||badfilter.example.com^\$badfilter",
                "example.org##.banner",
                "||path.example.com/banner^",
                "not a rule at all !!!",
                "",
            ),
        )
        assertTrue(list.isBlocked("ads.example.com"))
        assertTrue(list.isBlocked("sub.ads.example.com"))
        assertFalse(list.isBlocked("good.ads.example.com"))
        assertFalse(list.isBlocked("tracker.example.net")) // $third-party not widened
        assertFalse(list.isBlocked("badfilter.example.com"))
        assertFalse(list.isBlocked("example.org"))
        assertFalse(list.isBlocked("path.example.com"))
    }

    @Test
    fun `stevenblack hosts parsing`() {
        val list = Blocklist.parse(
            listOf(
                "# Title: StevenBlack/hosts",
                "0.0.0.0 ads.example.com",
                "0.0.0.0 tracker.example.net # inline comment",
                "127.0.0.1 localhost",
                "255.255.255.255 broadcasthost",
                "::1 ip6-localhost",
            ),
        )
        assertTrue(list.isBlocked("ads.example.com"))
        assertTrue(list.isBlocked("x.tracker.example.net"))
        assertFalse(list.isBlocked("localhost"))
    }

    @Test
    fun `merge user allowlist always wins`() {
        val a = Blocklist.parse(listOf("||ads.example.com^", "@@||ok.example.com^"))
        val b = Blocklist.parse(listOf("0.0.0.0 tracker.example.net", "0.0.0.0 ok.example.com"))
        val merged = Blocklist.merge(listOf(a, b), listOf("tracker.example.net", "INVALID DOMAIN!"))
        assertTrue(merged.isBlocked("ads.example.com"))
        assertFalse(merged.isBlocked("ok.example.com"))
        assertFalse(merged.isBlocked("sub.tracker.example.net"))
        assertEquals(3, merged.blockedCount)
    }

    @Test
    fun `compact domain set handles both lists scale`() {
        // User runs AdGuard + StevenBlack together (~290k rules); the
        // compact set must stay exact at that scale.
        val lines = (0 until 100_000).map { "||ads$it.example.com^" } +
            listOf("||ads0.example.com^", "@@||good.example.com^")
        val list = Blocklist.parse(lines)
        assertEquals(100_000, list.blockedCount)
        assertTrue(list.isBlocked("ads0.example.com"))
        assertTrue(list.isBlocked("sub.ads99999.example.com"))
        assertFalse(list.isBlocked("ads100000.example.com"))
        assertFalse(list.isBlocked("notads0.example.com"))
        assertFalse(list.isBlocked("good.example.com"))
    }

    @Test
    fun `hagezi popupads list is default on and parses`() {
        // v0.4.6: popup/popunder networks slipped past the DNS lists.
        assertTrue(FilterListId.HAGEZI_POPUPADS.defaultEnabled)
        val list = Blocklist.parse(
            listOf(
                "[Adblock Plus]",
                "! Title: HaGeZi's Pop-Up Ads",
                "||0.07c225f3.online^",
                "||popunder.example.net^",
            ),
        )
        assertTrue(list.isBlocked("0.07c225f3.online"))
        assertTrue(list.isBlocked("x.popunder.example.net"))
        assertEquals(2, list.blockedCount)
    }

    @Test
    fun `adult list is opt-in and parses`() {
        assertFalse(FilterListId.HAGEZI_NSFW.defaultEnabled)
        val list = Blocklist.parse(listOf("||adult.example.com^"))
        assertTrue(list.isBlocked("www.adult.example.com"))
        // Extra adult source is opt-in too and follows the same switch.
        assertFalse(FilterListId.STEVENBLACK_ADULT.defaultEnabled)
        val hosts = Blocklist.parse(listOf("0.0.0.0 adult.example.net"))
        assertTrue(hosts.isBlocked("adult.example.net"))
        assertFalse(list.isBlocked("example.com"))
    }

    @Test
    fun `push infrastructure never blocked`() {
        val hostile = Blocklist.parse(
            listOf("||google.com^", "||googleapis.com^", "||mtalk.google.com^"),
        )
        val merged = Blocklist.merge(listOf(hostile), PushAllowlist.PUSH_DOMAINS)
        assertFalse(merged.isBlocked("mtalk.google.com"))
        assertFalse(merged.isBlocked("alt1-mtalk.google.com"))
        assertFalse(merged.isBlocked("fcm.googleapis.com"))
        assertFalse(merged.isBlocked("android.googleapis.com"))
        assertTrue(PushAllowlist.isPushHost("mtalk.google.com"))
        assertFalse(PushAllowlist.isPushHost("ads.google.com"))
        // a major messaging service never inspected (pinning + speed), others still are.
        assertTrue(PushAllowlist.isNeverInspectHost("mmg.whatsapp.net"))
        assertTrue(PushAllowlist.isNeverInspectHost("web.whatsapp.com"))
        // Google APIs (voice-input services speech etc.) never inspected either.
        assertTrue(PushAllowlist.isNeverInspectHost("speech.googleapis.com"))
        assertFalse(PushAllowlist.isNeverInspectHost("video-host.example"))
        assertTrue(PushAllowlist.isNeverInspectHost("www.google.com"))
        // App-store / mail service endpoints skip inspection (failed-
        // handshake cost), but the parent domains stay inspectable and
        // domain blocking still applies to the service hosts.
        assertTrue(PushAllowlist.isNeverInspectHost("play.google.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("android.clients.google.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("play-lh.googleusercontent.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("mail.google.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("imap.gmail.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("clients6.google.com"))
        // Photo service / media hosts skip inspection from the first
        // connection; its API host is named precisely.
        assertTrue(PushAllowlist.isNeverInspectHost("photos.google.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("upload.photos.google.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("photos.googleapis.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("photos.fife.usercontent.google.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("lh3.googleusercontent.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("lh4.googleusercontent.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("lh5.googleusercontent.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("lh6.googleusercontent.com"))
        assertFalse(PushAllowlist.isNeverInspectHost("ads.google.com"))
        assertFalse(PushAllowlist.isNeverInspectHost("google.com"))
        assertFalse(PushAllowlist.isNeverInspectHost("gmail.com"))
        // Core service hosts are protected from downloaded lists;
        // look-alikes and ad hosts are not.
        val hostileService = Blocklist.merge(
            listOf(
                Blocklist.parse(
                    listOf(
                        "||play.google.com^", "||photos.google.com^",
                        "||google.com^", "||youtube.com^",
                    ),
                ),
            ),
            PushAllowlist.LIST_PROTECTED_DOMAINS,
        )
        assertFalse(hostileService.isBlocked("play.google.com"))
        assertFalse(hostileService.isBlocked("photos.google.com"))
        assertFalse(hostileService.isBlocked("www.google.com"))
        assertTrue(hostileService.isBlocked("ads.google.com"))
        assertTrue(hostileService.isBlocked("youtube.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("rr1.googlevideo.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("ssl.gstatic.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("i.ytimg.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("drive.google.com"))
        assertFalse(PushAllowlist.isNeverInspectHost("play.google.com.evil.example"))
    }

    @Test
    fun `never-inspect and list protection are separate precise policies`() {
        // No whole shared suffix is protected or uninspectable: the
        // suffixes also carry ad/tracking/logging/user-content hosts.
        for (suffix in listOf(
            "googleapis.com", "gstatic.com", "googleusercontent.com",
            "google.com", "gmail.com",
        )) {
            assertFalse(suffix, PushAllowlist.isListProtectedHost(suffix))
            assertFalse(suffix, PushAllowlist.isNeverInspectHost(suffix))
            assertFalse(
                suffix,
                PushAllowlist.LIST_PROTECTED_DOMAINS.contains(suffix),
            )
            assertFalse(
                suffix,
                PushAllowlist.NEVER_INSPECT_DOMAINS.contains(suffix),
            )
        }
        // Ad/tracking/logging/storage hosts stay blockable by lists,
        // even when a hostile-to-services list names the parents.
        // Hostile entries buried in an all-lists-scale rule set.
        val filler = (0 until 50_000).map { "||ads$it.example.com^" }
        val merged = Blocklist.merge(
            listOf(
                Blocklist.parse(
                    filler + listOf(
                        "||googleapis.com^", "||gstatic.com^",
                        "||googleusercontent.com^", "||google.com^",
                        "||firebaselogging.googleapis.com^",
                        "||storage.googleapis.com^",
                        "||youtubei.googleapis.com^",
                        "||play-fe.googleapis.com^",
                        "||doubleclick.net^", "||googleadservices.com^",
                        "||ads.google.com^",
                    ),
                ),
            ),
            PushAllowlist.LIST_PROTECTED_DOMAINS,
        )
        for (host in listOf(
            "firebaselogging.googleapis.com",
            "firebaselogging-pa.googleapis.com",
            "storage.googleapis.com",
            "youtubei.googleapis.com",
            "play-fe.googleapis.com",
            "doubleclick.net", "ads.doubleclick.net",
            "googleadservices.com", "ads.google.com",
        )) {
            assertTrue(host, merged.isBlocked(host))
            assertFalse(host, PushAllowlist.isListProtectedHost(host))
        }
        // Logging/storage are also inspectable; app API hosts are
        // never-inspect (speed/handshakes) yet still list-blockable:
        // the two policies are independent.
        assertFalse(
            PushAllowlist.isNeverInspectHost("firebaselogging.googleapis.com"),
        )
        assertFalse(PushAllowlist.isNeverInspectHost("storage.googleapis.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("youtubei.googleapis.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("play-fe.googleapis.com"))
        // Precise core-service hosts survive the same hostile list:
        // not blocked, not inspected.
        for (host in listOf(
            "play.google.com", "android.clients.google.com",
            "mail.google.com", "imap.gmail.com", "gmail.googleapis.com",
            "photos.google.com", "photos.googleapis.com",
            "lh3.googleusercontent.com", "play-lh.googleusercontent.com",
            "drive.google.com", "www.googleapis.com",
            "accounts.google.com", "oauth2.googleapis.com",
            "fcm.googleapis.com", "mtalk.google.com",
            "ssl.gstatic.com", "fonts.googleapis.com",
            "rr1.googlevideo.com", "i.ytimg.com", "yt3.ggpht.com",
            "dl.google.com", "speech.googleapis.com",
        )) {
            assertFalse(host, merged.isBlocked(host))
            assertTrue(host, PushAllowlist.isListProtectedHost(host))
            assertTrue(host, PushAllowlist.isNeverInspectHost(host))
        }
        // Look-alikes ending in the same string get no protection.
        for (host in listOf(
            "play.google.com.evil.example",
            "evilplay.google.com.evil.example",
            "notgooglevideo.com.evil.example",
            "fakel3.googleusercontent.com.evil.example",
        )) {
            assertFalse(host, PushAllowlist.isListProtectedHost(host))
            assertFalse(host, PushAllowlist.isNeverInspectHost(host))
        }
        // Explicit exclusion list is honoured by construction: no
        // protected entry is an always-blockable host or its parent.
        for (blocked in PushAllowlist.ALWAYS_BLOCKABLE) {
            assertFalse(
                blocked,
                PushAllowlist.LIST_PROTECTED_DOMAINS.any {
                    blocked == it || blocked.endsWith(".$it")
                },
            )
        }
    }

    @Test
    fun `youtube stays uninspected for speed but domain-blockable`() {
        // Deliberate product decision: video web/app hosts are never
        // inspected (shared with the app, which ignores user CAs;
        // speed first), while lists can still block the domain and
        // the media path is list-protected so playback cannot be cut.
        for (host in listOf(
            "youtube.com", "www.youtube.com", "m.youtube.com",
            "youtube-nocookie.com", "youtu.be",
            "youtubei.googleapis.com",
        )) {
            assertTrue(host, PushAllowlist.isNeverInspectHost(host))
            assertFalse(host, PushAllowlist.isListProtectedHost(host))
        }
        val merged = Blocklist.merge(
            listOf(
                Blocklist.parse(
                    listOf("||youtube.com^", "||googlevideo.com^"),
                ),
            ),
            PushAllowlist.LIST_PROTECTED_DOMAINS,
        )
        assertTrue(merged.isBlocked("www.youtube.com"))
        assertFalse(merged.isBlocked("rr1---sn-example.googlevideo.com"))
        assertTrue(
            PushAllowlist.isNeverInspectHost("rr1---sn-example.googlevideo.com"),
        )
    }

    @Test
    fun `store download hosts keep updates fast without unblocking ads`() {
        // One hostile list naming every parent: list-protected store
        // hosts must survive it, everything else named must not.
        val merged = Blocklist.merge(
            listOf(
                Blocklist.parse(
                    listOf(
                        "||google.com^", "||gvt3.com^", "||gstatic.com^",
                        "||googleapis.com^",
                        "||market.xiaomi.com^", "||market.mi-img.com^",
                        "||xiaomi.com^",
                    ),
                ),
            ),
            PushAllowlist.LIST_PROTECTED_DOMAINS,
        )
        // Store download/API/connectivity hosts: protected from
        // lists and never inspected, even under a hostile parent.
        for (host in listOf(
            "dl-ssl.google.com", "rr1.gvt3.com",
            "android.apis.google.com", "connectivitycheck.gstatic.com",
        )) {
            assertFalse(host, merged.isBlocked(host))
            assertTrue(host, PushAllowlist.isListProtectedHost(host))
            assertTrue(host, PushAllowlist.isNeverInspectHost(host))
        }
        // Rotating store payload/mirror subdomains: never inspected
        // (inspection would slow large downloads) but NOT
        // list-protected — a list naming them still blocks them.
        for (host in listOf(
            "fgc0.market.xiaomi.com", "app.market.xiaomi.com",
            "global.market.xiaomi.com", "f3.market.mi-img.com",
        )) {
            assertTrue(host, PushAllowlist.isNeverInspectHost(host))
            assertFalse(host, PushAllowlist.isListProtectedHost(host))
            assertTrue(host, merged.isBlocked(host))
        }
        // Ad/statistics subdomains under the same suffix, and other
        // ad/statistics hosts, stay inspectable and blockable: the
        // never-inspect exemption does not leak onto them.
        for (host in listOf(
            "a.market.xiaomi.com", "t1.a.market.xiaomi.com",
            "thm.market.xiaomi.com", "wtradv.market.xiaomi.com",
            "video.market.xiaomi.com", "xadx.file.market.xiaomi.com",
            "t1.market.xiaomi.com", "t17.market.xiaomi.com",
            "api.ad.xiaomi.com", "data.mistat.xiaomi.com",
        )) {
            assertFalse(host, PushAllowlist.isNeverInspectHost(host))
            assertFalse(host, PushAllowlist.isListProtectedHost(host))
            assertTrue(host, merged.isBlocked(host))
        }
        // Look-alikes ending in the same string get nothing.
        for (host in listOf(
            "market.xiaomi.com.evil.example",
            "dl-ssl.google.com.evil.example",
        )) {
            assertFalse(host, PushAllowlist.isListProtectedHost(host))
            assertFalse(host, PushAllowlist.isNeverInspectHost(host))
        }
        // Unchanged neighbours: storage stays inspected and
        // blockable; the store API frontend stays uninspected yet
        // blockable (the exception list must not widen to it).
        assertFalse(PushAllowlist.isNeverInspectHost("storage.googleapis.com"))
        assertTrue(merged.isBlocked("storage.googleapis.com"))
        assertTrue(PushAllowlist.isNeverInspectHost("play-fe.googleapis.com"))
        assertTrue(merged.isBlocked("play-fe.googleapis.com"))
        // Invariant: every always-blockable host under a
        // never-inspect suffix is either carved back out or one of
        // the two deliberate uninspected app APIs, so the lists
        // cannot drift apart silently.
        for (host in PushAllowlist.ALWAYS_BLOCKABLE) {
            val underNeverInspect = PushAllowlist.NEVER_INSPECT_DOMAINS.any {
                host == it || host.endsWith(".$it")
            }
            if (underNeverInspect) {
                assertTrue(
                    host,
                    host in PushAllowlist.NEVER_INSPECT_EXCEPTIONS ||
                        host == "play-fe.googleapis.com" ||
                        host == "youtubei.googleapis.com",
                )
            }
        }
    }

    @Test
    fun `download redirect stays https on the list host`() {
        val from = "https://filters.example.org/list.txt"
        assertEquals(
            "https://filters.example.org/new.txt",
            FilterLists.allowedRedirect(from, "/new.txt"),
        )
        assertEquals(
            "https://filters.example.org/a.txt",
            FilterLists.allowedRedirect(from, "https://filters.example.org/a.txt"),
        )
        assertNull(FilterLists.allowedRedirect(from, "https://evil.example/a.txt"))
        assertNull(FilterLists.allowedRedirect(from, "http://filters.example.org/a.txt"))
        assertNull(FilterLists.allowedRedirect(from, null))
    }

    @Test
    fun `rule counting rejects html error pages and count collapse`() {
        val html = listOf(
            "<!doctype html>", "<html><body>Not found</body></html>",
        ).asSequence()
        assertEquals(0, FilterLists.countRuleLines(html))
        val rules = listOf(
            "! comment", "||ads.example.com^", "0.0.0.0 tracker.example.com",
            "", "[Adblock Plus]",
        ).asSequence()
        assertEquals(2, FilterLists.countRuleLines(rules))
        assertTrue(FilterLists.isAcceptableRuleCount(5_000, 6_000, 1_000))
        assertFalse(FilterLists.isAcceptableRuleCount(2_000, 6_000, 1_000))
        assertFalse(FilterLists.isAcceptableRuleCount(10, 0, 1_000))
        assertTrue(FilterLists.isAcceptableRuleCount(5_000, 0, 1_000))
    }

    @Test
    fun `adult report validates host and matches segment boundary`() {
        FilterLists.reportAdultPage("bad host!", "/watch/1")
        assertFalse(FilterLists.isAdultReportedPage("bad host!", "/watch/1"))
        FilterLists.reportAdultPage("mixed.example.com", "/watch")
        assertTrue(FilterLists.isAdultReportedPage("mixed.example.com", "/watch"))
        assertTrue(FilterLists.isAdultReportedPage("mixed.example.com", "/watch/2"))
        assertFalse(FilterLists.isAdultReportedPage("mixed.example.com", "/watchtower"))
        assertFalse(FilterLists.isAdultReportedPage("other.example.com", "/watch"))
    }

    @Test
    fun `adult report store is fifo capped`() {
        repeat(205) { i ->
            FilterLists.reportAdultPage("cap$i.example.com", "/p")
        }
        // Oldest reports fell off; the newest remain.
        assertFalse(FilterLists.isAdultReportedPage("cap0.example.com", "/p"))
        assertTrue(FilterLists.isAdultReportedPage("cap204.example.com", "/p"))
    }

    @Test
    fun `tracking protection is the light easyprivacy list`() {
        // v0.9.1: the 19MB tracking list always exceeded the
        // content cap and was skipped; EasyPrivacy (~1.46MB)
        // replaces it, keeping the storage key so an enabled
        // toggle carries over. Still opt-in, still on-device.
        val tracking = FilterListId.TRACKING_PROTECTION
        assertFalse(tracking.defaultEnabled)
        assertEquals("adguard_tracking", tracking.key)
        assertTrue(tracking.url.contains("easyprivacy"))
        assertEquals(FilterListKind.CONTENT, tracking.kind)
    }
}
