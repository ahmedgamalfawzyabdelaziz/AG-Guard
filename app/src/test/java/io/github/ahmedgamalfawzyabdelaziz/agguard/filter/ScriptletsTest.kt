package io.github.ahmedgamalfawzyabdelaziz.agguard.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptletsTest {

    @Test
    fun `video-host shaped rules parse and match`() {
        // Real Base-filter shapes for the user's popup example.
        val set = ScriptletSet.parse(
            listOf(
                "video-host.example,video-host.example#%#//scriptlet('prevent-window-open')",
                "video-host.example,video-host.example#%#//scriptlet('prevent-addEventListener', 'click', 'window.open')",
                "video-host.example#%#//scriptlet('abort-on-property-read', 'popupFlag')",
                "video-host.example#%#//scriptlet('abort-current-inline-script', 'document.createElement', 'onerror')",
                "video-host.example##div.ad-banner",
                "~video-host.example,other.example#%#//scriptlet('prevent-window-open')",
            ),
        )
        val forHost = set.forHost("video-host.example")
        assertEquals(
            listOf(
                "prevent-window-open",
                "prevent-addEventListener",
                "abort-on-property-read",
                "abort-current-inline-script",
            ),
            forHost.map { it.name },
        )
        assertEquals(listOf("click", "window.open"), forHost[1].args)
        assertTrue(set.forHost("www.video-host.example").isNotEmpty())
        assertTrue(set.forHost("unrelated.example").isEmpty())
        // Negated domain is excluded even though other.example matches.
        assertEquals(1, set.forHost("other.example").size)
    }

    @Test
    fun `js generation escapes args and isolates failures`() {
        val js = ScriptletSet.toJs(
            listOf(
                Scriptlet("prevent-window-open", emptyList()),
                Scriptlet("prevent-addEventListener", listOf("click", "a'</script>")),
                Scriptlet("abort-on-property-read", listOf("not a prop!")),
            ),
        )
        assertTrue(js.startsWith("<script>"))
        assertTrue(js.contains("window.open=function()"))
        // Popunder anchor-overlay path (device v0.6.6): cross-origin
        // target=_blank clicks and synthetic anchor clicks are guarded.
        assertTrue(js.contains("closest('a[href]')"))
        assertTrue(PopupGuard.VERSION >= 2)
        assertTrue(js.contains("u.origin!==location.origin"))
        assertFalse(js.contains("a'</script>"))
        assertTrue(js.contains("try{"))
        // Invalid property name produces no trap.
        assertFalse(js.contains("defineProperty"))
        val js2 = ScriptletSet.toJs(
            listOf(
                Scriptlet(
                    "abort-current-inline-script",
                    listOf("document.createElement", "onerror"),
                ),
                Scriptlet(
                    "prevent-element-src-loading",
                    listOf("script", "googima.js"),
                ),
                Scriptlet("abort-current-inline-script", listOf("evil()", "x")),
            ),
        )
        assertTrue(js2.contains("currentScript"))
        assertTrue(js2.contains("HTMLScriptElement"))
        assertFalse(js2.contains("evil()"))
    }

    @Test
    fun `popup guard blocks popunders but keeps legit links`() {
        // v0.6.8: video-host's popunder opens inside a cross-origin embed
        // iframe with no scriptlet rules, so the guard is generic.
        // JS behaviour verified by executing it in a Node DOM harness:
        // legit labelled external link passes; transparent overlay,
        // synthetic click and cross-origin window.open are blocked.
        val js = PopupGuard.JS
        assertTrue(js.startsWith("<script>"))
        assertTrue(js.contains("guardedOpen"))
        assertTrue(js.contains("about:blank"))
        assertTrue(js.contains("/.ag-guard/popup"))
        assertTrue(js.contains("dispatchEvent"))
        assertTrue(js.contains("HTMLElement.prototype.click"))
        assertTrue(js.contains("isTrusted"))
        assertTrue(js.contains("getComputedStyle"))
        assertTrue(PopupGuard.VERSION >= 3)
        assertTrue(js.contains("addEventListener('submit'"))
        // v0.7.1: overlay/same-origin-redirector/pristine-iframe gaps,
        // verified by executing the JS in a Node DOM harness (8 cases).
        assertTrue(js.contains("overlayLike"))
        assertTrue(js.contains("allowedAnchor"))
        assertTrue(js.contains("allowedWindowOpen"))
        assertTrue(js.contains("pristineIframe"))
        assertTrue(js.contains("lastLegitHost"))
        // v0.7.2: blocked overlay click is replayed on the player
        // underneath (one click plays), verified in Node DOM harness:
        // overlay removed, underlying play handler fired, no popup;
        // legit labelled external link still passes untouched.
        assertTrue(PopupGuard.VERSION >= 4)
        assertTrue(js.contains("passThrough"))
        assertTrue(js.contains("elementFromPoint"))
        assertTrue(js.contains("passing"))
        // v0.7.4: non-anchor ad layers above a <video> ate the click
        // (windowOpen blocks counted, no overlay blocks); guard v5
        // removes them proactively and replays the click. Verified by
        // executing the JS in a Node DOM harness: two stacked layers
        // removed, video click fired once, beacons sent.
        assertTrue(PopupGuard.VERSION >= 5)
        assertTrue(js.contains("sweepLayers"))
        assertTrue(js.contains("overlayRemoved"))
        assertTrue(js.contains("clickPassed"))
        assertTrue(js.contains("elementsFromPoint"))
        // v0.7.6: popunder armed as document click handler ate the
        // first clicks (overlayRemoved=0, clickPassed=0 on device);
        // guard v6 drops such handlers at registration and plays a
        // paused video directly on trusted click. Verified by
        // executing the JS in a Node DOM harness: handler dropped,
        // first click played, beacons sent.
        assertTrue(PopupGuard.VERSION >= 6)
        assertTrue(js.contains("handlerDropped"))
        assertTrue(js.contains("playForced"))
        assertTrue(js.contains("playAssist"))
        // v0.7.9: playForced fired on device yet play still needed
        // more taps; guard v7 also listens to pointerup/touchend,
        // presses the player's big-play button and retries play()
        // until 'playing'. Verified in a Node DOM harness.
        assertTrue(PopupGuard.VERSION >= 7)
        assertTrue(js.contains("pointerup"))
        assertTrue(js.contains("touchend"))
        assertTrue(js.contains("playRetry"))
        assertTrue(js.contains("playStarted"))
        // v9 (battery): one merged observer, coalesced sweep, hidden
        // pages skipped, 15s interval; click path guards unchanged.
        assertTrue(PopupGuard.VERSION >= 9)
        assertEquals(1, js.split("new MutationObserver").size - 1)
        assertTrue(js.contains("scheduleSweep"))
        assertTrue(js.contains("document.hidden"))
        assertTrue(js.contains("visibilitychange"))
        assertTrue(js.contains("killMeta(document)"))
        // A meta refresh armed after insertion (setAttribute
        // http-equiv/content on an existing node) produces no
        // childList record: the merged observer must also watch
        // those two attributes, narrowed by attributeFilter, and
        // killMeta rides the visibility/interval passes as backstop.
        assertTrue(js.contains("attributes:true"))
        assertTrue(
            js.contains("attributeFilter:['http-equiv','content']"),
        )
        assertTrue(js.contains("muts[i].type==='attributes'"))
        assertTrue(js.contains("t.tagName==='META'"))
        assertTrue(
            js.contains(
                "if(!document.hidden){killMeta(document);" +
                    "scanFrames();scheduleSweep();}",
            ),
        )
        assertTrue(js.contains("},15000)"))
        assertFalse(js.contains("},5000)"))
        assertTrue(js.contains("anchorGuard"))
        assertTrue(js.contains("layerClick"))
        assertTrue(js.all { it.code < 128 })
    }

    @Test
    fun `v0_9 scriptlet types parse validate and index`() {
        // Top missing types by frequency in the downloaded lists
        // (measured 2026-12-18). Invalid argument shapes are
        // unsupported, never half-applied.
        val set = ScriptletSet.parse(
            listOf(
                "news.example#%#//scriptlet('set-constant', 'adConfig.enabled', 'false')",
                "news.example#%#//scriptlet('set-cookie', 'cookie_consent', 'false')",
                "news.example#%#//scriptlet('trusted-click-element', 'button.reject', '', '0')",
                "news.example#%#//scriptlet('set-local-storage-item', 'show_consent_modal', '0')",
                "news.example#%#//scriptlet('prevent-fetch', 'analytics.example')",
                "news.example#%#//scriptlet('remove-class', 'consent-open|modal-open', 'body')",
                "news.example#%#//scriptlet('adjust-setInterval', 'countdown', '*', '0.01')",
                "news.example#%#//scriptlet('set-constant', 'bad chain!', 'true')",
                "news.example#%#//scriptlet('set-cookie', 'bad;name', 'x')",
                "news.example#%#//scriptlet('json-prune', 'ads')",
                "embed-host.*#%#//scriptlet('prevent-xhr', 'tracker.example')",
                "~news.example,other.example#%#//scriptlet('prevent-fetch', 'x.example')",
            ),
        )
        val forHost = set.forHost("www.news.example")
        assertEquals(
            listOf(
                "set-constant", "set-cookie", "trusted-click-element",
                "set-local-storage-item", "prevent-fetch", "remove-class",
                "adjust-setInterval",
            ),
            forHost.map { it.name },
        )
        // Wildcard domain matches first label only.
        assertEquals(1, set.forHost("embed-host.example").size)
        assertTrue(set.forHost("www.embed-host.example").isEmpty())
        // Negated domain excluded, sibling included.
        assertEquals(1, set.forHost("other.example").size)
        assertTrue(set.forHost("unrelated.example").isEmpty())
    }

    @Test
    fun `runtime js is ascii and carries validated data only`() {
        // Behaviour verified by executing the extracted runtime in
        // a Node DOM harness before release: set-constant sticks,
        // cookies/storage set, fetch/xhr blocked by pattern and
        // allowed otherwise, timers prevented/adjusted, class and
        // attribute removed, trusted click fires once.
        val js = ScriptletSet.toJs(
            listOf(
                Scriptlet("set-constant", listOf("adConfig.enabled", "false")),
                Scriptlet("prevent-fetch", listOf("a'</script>")),
                Scriptlet("prevent-window-open", emptyList()),
            ),
        )
        assertTrue(js.all { it.code < 128 })
        assertTrue(js.contains("['set-constant','adConfig.enabled','false']"))
        assertFalse(js.contains("a'</script>"))
        assertTrue(js.contains("window.open=function()"))
        assertTrue(js.contains("trusted-click-element"))
        assertTrue(js.contains("MutationObserver"))
    }

    @Test
    fun `hostile scriptlet shapes are rejected, legit ones kept`() {
        val set = ScriptletSet.parse(
            listOf(
                // Prototype pollution via set-constant chain.
                "a.example#%#//scriptlet('set-constant', '__proto__.polluted', 'true')",
                "a.example#%#//scriptlet('set-constant', 'x.constructor.prototype.y', 'true')",
                "a.example#%#//scriptlet('abort-on-property-read', '__proto__')",
                "a.example#%#//scriptlet('abort-current-inline-script', 'a.__proto__', 'x')",
                // Unquoted argument must not be silently dropped
                // (it would turn a pattern into block-everything).
                "a.example#%#//scriptlet('prevent-fetch', /tracker/)",
                "a.example#%#//scriptlet('set-constant', adConfig, 'true')",
                // Bad shapes per type.
                "a.example#%#//scriptlet('prevent-element-src-loading', 'video', 'x')",
                "a.example#%#//scriptlet('prevent-addEventListener', 'click;evil', 'x')",
                "a.example#%#//scriptlet('adjust-setTimeout', 'ad', 'soon', '0.1')",
                "a.example#%#//scriptlet('trusted-click-element', 'button', '', 'later')",
                "a.example#%#//scriptlet('set-cookie', 'ok', 'v; path=/evil')",
                // Legitimate shapes still parse.
                "a.example#%#//scriptlet('set-constant', 'adConfig.enabled', 'false')",
                "a.example#%#//scriptlet('prevent-fetch', 'tracker.example')",
                "a.example#%#//scriptlet('prevent-addEventListener', 'click', '')",
                "a.example#%#//scriptlet('abort-on-property-read', 'adConfig')",
                "a.example#%#//scriptlet('prevent-element-src-loading', 'script', 'ads')",
                "a.example#%#//scriptlet('adjust-setTimeout', 'ad', '*', '0.01')",
                // Documented legitimate forms (AdGuard reference).
                "a.example#%#//scriptlet('abort-current-inline-script', 'EventTarget.prototype.addEventListener')",
                "a.example#%#//scriptlet('adjust-setTimeout', 'example', '', '2')",
                "a.example#%#//scriptlet('prevent-window-open', 'popup', '0', 'log')",
                "a.example#%#//scriptlet('prevent-fetch', 'it\\'s-a-tracker')",
                // Widening shapes: no-arg log-only forms and
                // missing required arguments must not block all.
                "a.example#%#//scriptlet('prevent-fetch')",
                "a.example#%#//scriptlet('prevent-setTimeout')",
                "a.example#%#//scriptlet('prevent-element-src-loading', 'script')",
                "a.example#%#//scriptlet('set-cookie', 'onlyname')",
            ),
        )
        assertEquals(
            listOf(
                "set-constant", "prevent-fetch", "prevent-addEventListener",
                "abort-on-property-read", "prevent-element-src-loading",
                "adjust-setTimeout", "abort-current-inline-script",
                "adjust-setTimeout", "prevent-window-open",
                "prevent-fetch",
            ),
            set.forHost("a.example").map { it.name },
        )
    }

    @Test
    fun `narrow scriptlet rules keep their own scope`() {
        // Behaviour verified by executing the generated JS in a
        // Node DOM harness: a match-narrowed prevent-window-open
        // blocks only matching URLs (a normal intended
        // window.open/link works), '!x' blocks all except x,
        // 'log' blocks nothing, a regex match works, and timer
        // rules honour matchDelay. These assertions pin the
        // generated shape so the narrowing cannot silently drop.
        val narrow = ScriptletSet.toJs(
            listOf(Scriptlet("prevent-window-open", listOf("ads.example"))),
        )
        assertTrue(narrow.contains("var wm=mk('ads.example',true,true)"))
        assertTrue(narrow.contains("wm(joined)"))
        assertTrue(narrow.contains("oo.apply(window,arguments)"))
        assertTrue(narrow.contains("wm(u.href)"))
        // No delay given: a blocked call returns null.
        assertTrue(narrow.contains("var delayMs=-1"))
        val negated = ScriptletSet.toJs(
            listOf(Scriptlet("prevent-window-open", listOf("!good.example"))),
        )
        assertTrue(negated.contains("var wm=mk('!good.example',true,true)"))
        // Log-only replacement: no window.open wrapper at all.
        val logOnly = ScriptletSet.toJs(
            listOf(
                Scriptlet(
                    "prevent-window-open",
                    listOf("ads.example", "0", "log"),
                ),
            ),
        )
        assertFalse(logOnly.contains("window.open"))
        // No-arg still blocks all (documented list semantics).
        val all = ScriptletSet.toJs(
            listOf(Scriptlet("prevent-window-open", emptyList())),
        )
        assertTrue(all.contains("var wm=mk('',true,true)"))
        // Timer delay narrowing, both paths.
        val timeout = ScriptletSet.toJs(
            listOf(Scriptlet("prevent-setTimeout", listOf("adcheck", "300"))),
        )
        assertTrue(timeout.contains("mkd('300')"))
        val interval = ScriptletSet.toJs(
            listOf(Scriptlet("prevent-setInterval", listOf("adcheck", "300"))),
        )
        assertTrue(interval.contains("mkd(a[1])"))
        // Regex searches reach the matcher instead of literal
        // substring checks that could never match.
        val aeld = ScriptletSet.toJs(
            listOf(
                Scriptlet(
                    "prevent-addEventListener",
                    listOf("click", "/pop|under/"),
                ),
            ),
        )
        assertTrue(aeld.contains("mk('/pop|under/',false,false)"))
        // Unknown extra arguments reject the rule instead of
        // being dropped into a wider block.
        val rejected = ScriptletSet.parse(
            listOf(
                "a.example#%#//scriptlet('prevent-window-open', 'x', '0', 'obj', 'extra')",
                "a.example#%#//scriptlet('prevent-window-open', 'x', 'soon')",
                "a.example#%#//scriptlet('prevent-setTimeout', 'x', 'soon')",
                "a.example#%#//scriptlet('prevent-element-src-loading', 'script', 'x', 'extra')",
                "a.example#%#//scriptlet('prevent-window-open', '!good.example')",
                "a.example#%#//scriptlet('prevent-setTimeout', '!keep', '!300')",
            ),
        )
        assertEquals(
            listOf("prevent-window-open", "prevent-setTimeout"),
            rejected.forHost("a.example").map { it.name },
        )
    }

    @Test
    fun `documented legacy and range forms parse, widening forms do not`() {
        // Behaviour of each accepted form is verified by executing
        // the generated JS in a Node harness (legacy window-open
        // returns, blank/delay/null, event-type equality, regex
        // flags, fetch/xhr properties, timer ranges and browser
        // delay conversion, set-constant stack per access, ReDoS
        // pattern inert). These assertions pin parse acceptance.
        val set = ScriptletSet.parse(
            listOf(
                "a.example#%#//scriptlet('prevent-window-open', '1', '/example\\./')",
                "a.example#%#//scriptlet('prevent-window-open', '0', 'example')",
                "a.example#%#//scriptlet('prevent-window-open', '', '', 'trueFunc')",
                "a.example#%#//scriptlet('prevent-window-open', 'ads.example', '0', 'blank')",
                "a.example#%#//scriptlet('prevent-window-open', '1', '', '{propName=noopFunc}')",
                "a.example#%#//scriptlet('prevent-addEventListener', 'click', 'popunder')",
                "a.example#%#//scriptlet('prevent-addEventListener', '/^click$/i', 'popunder')",
                "a.example#%#//scriptlet('prevent-setTimeout', 'adcheck', '100-500')",
                "a.example#%#//scriptlet('prevent-setTimeout', 'adcheck', '-500')",
                "a.example#%#//scriptlet('prevent-setTimeout', 'adcheck', '100-')",
                "a.example#%#//scriptlet('prevent-setTimeout', 'adcheck', '!100-500')",
                "a.example#%#//scriptlet('prevent-setTimeout', 'adcheck', 'NaN')",
                "a.example#%#//scriptlet('adjust-setTimeout', 'adcheck', '100-500', '0.1')",
                "a.example#%#//scriptlet('set-constant', 'adFlag', 'true', 'checking.js')",
                // Rejected: empty event type would block every
                // listener; non-numeric modern delay / timer delay
                // and unknown replacement reject the whole rule.
                "a.example#%#//scriptlet('prevent-addEventListener', '', 'popunder')",
                "a.example#%#//scriptlet('prevent-window-open', 'x', 'soon')",
                "a.example#%#//scriptlet('prevent-window-open', 'x', '0', 'bogus')",
                "a.example#%#//scriptlet('prevent-setTimeout', 'adcheck', 'soon')",
            ),
        )
        assertEquals(14, set.forHost("a.example").size)
        // Compiled-once matcher with flags and the text cap and
        // catastrophic-pattern guard reach every path.
        val js = ScriptletSet.toJs(
            listOf(
                Scriptlet("prevent-addEventListener", listOf("click", "/(a+)+$/")),
                Scriptlet("set-constant", listOf("adFlag", "true", "checking.js")),
                Scriptlet("prevent-fetch", listOf("mode:cors")),
            ),
        )
        assertTrue(js.contains("16384"))
        assertTrue(js.contains("var dg=function"))
        assertTrue(js.contains("stackPat(st)?value:backing"))
        assertTrue(js.contains("exactOrPat"))
        assertTrue(js.all { it.code < 128 })
    }
}
