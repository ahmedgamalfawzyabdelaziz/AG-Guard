package io.github.ahmedgamalfawzyabdelaziz.agguard.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test fun versionCompare() {
        assertTrue(AppUpdater.compareVersions("0.8.1", "0.8.0") > 0)
        assertTrue(AppUpdater.compareVersions("v1.0.0", "0.9.9") > 0)
        assertEquals(0, AppUpdater.compareVersions("0.8.0", "0.8"))
        assertTrue(AppUpdater.compareVersions("0.7.9", "0.8.0") < 0)
    }
    @Test fun parsePicksArm64AndChecksum() {
        val json = """{"tag_name":"v0.8.1","assets":[
          {"name":"AG-Guard-0.8.1-universal.apk","browser_download_url":"u"},
          {"name":"AG-Guard-0.8.1-arm64-v8a.apk","browser_download_url":"a"},
          {"name":"AG-Guard-0.8.1-arm64-v8a.apk.sha256","browser_download_url":"s"}]}"""
        val info = AppUpdater.parseRelease(json, "arm64-v8a")!!
        assertEquals("0.8.1", info.version); assertEquals("a", info.apkUrl)
        assertEquals("s", info.sha256Url)
        assertNull(AppUpdater.parseRelease("""{"tag_name":"v1","assets":[]}""", "arm64-v8a"))
    }
    @Test fun sha256KnownVector() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            AppUpdater.sha256Hex("abc".toByteArray()))
    }
}
