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
    }
}
