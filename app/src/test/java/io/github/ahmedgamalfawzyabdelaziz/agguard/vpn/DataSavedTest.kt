package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DataSavedTest {

    @Before
    fun reset() = DataSaved.resetCalibrationForTest()

    @Test
    fun categoriesByRequestAndHost() {
        assertEquals(
            DataSaved.Category.SCRIPT,
            DataSaved.categoryForRequest("script", "/a.js"),
        )
        assertEquals(
            DataSaved.Category.MEDIA,
            DataSaved.categoryForRequest(null, "/v.mp4?x=1"),
        )
        assertEquals(
            DataSaved.Category.BEACON,
            DataSaved.categoryForRequest("xmlhttprequest", "/collect"),
        )
        assertEquals(
            DataSaved.Category.BEACON,
            DataSaved.categoryForHost("analytics.example.com"),
        )
        assertTrue(
            DataSaved.dnsCredit("analytics.example.com") <
                DataSaved.tcpCredit("ads.example.com"),
        )
    }

    @Test
    fun calibrationBlendsObservedSizes() {
        val before = DataSaved.calibratedBytes(DataSaved.Category.SCRIPT)
        repeat(10) { DataSaved.observeAllowed(DataSaved.Category.SCRIPT, 100 * 1024) }
        val after = DataSaved.calibratedBytes(DataSaved.Category.SCRIPT)
        assertTrue(after > before)
        assertTrue(after <= DataSaved.Category.SCRIPT.defaultBytes * 4)
        // Encode/decode round-trips.
        val encoded = DataSaved.encodeCalibration()
        DataSaved.resetCalibrationForTest()
        DataSaved.decodeCalibration(encoded)
        assertEquals(after, DataSaved.calibratedBytes(DataSaved.Category.SCRIPT))
    }

    @Test
    fun rangeAndConfidence() {
        assertEquals(50L to 200L, DataSaved.rangeFor(100))
        assertEquals("low", DataSaved.confidence(0))
        assertEquals("medium", DataSaved.confidence(30))
        assertEquals("high", DataSaved.confidence(200))
        assertEquals(0L, DataSaved.estimateBytes(0, 0, 0))
        assertEquals(0L, DataSaved.estimateBytes(-5, -1, -2))
    }

    @Test
    fun formatIsHumanReadable() {
        assertEquals("0 B", DataSaved.format(0))
        assertEquals("512 B", DataSaved.format(512))
        assertEquals("20.0 KB", DataSaved.format(20 * 1024))
        assertEquals("1.5 MB", DataSaved.format(1536 * 1024))
        assertEquals("2.0 GB", DataSaved.format(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun sameHostCreditedOncePerWindow() {
        FilterStats.resetSavedBytes()
        FilterStats.onStarted(blocklistRules = 58, allowlistRules = 0)
        FilterStats.dnsBlocked("ads.example.com")
        val afterDns = FilterStats.state.value.savedBytesTotal
        assertTrue(afterDns > 0)
        // TCP retry for the same host right after: counted as blocked
        // but not credited again (no double counting).
        FilterStats.tcpBlocked("ads.example.com")
        assertEquals(afterDns, FilterStats.state.value.savedBytesTotal)
        FilterStats.httpsBlocked(
            "other.example.com", DataSaved.Category.SCRIPT,
        )
        assertTrue(FilterStats.state.value.savedBytesTotal > afterDns)
        FilterStats.resetSavedBytes()
        assertEquals(0L, FilterStats.state.value.savedBytesTotal)
    }
}
