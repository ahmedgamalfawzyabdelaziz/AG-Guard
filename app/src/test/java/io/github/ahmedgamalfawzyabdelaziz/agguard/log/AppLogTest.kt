package io.github.ahmedgamalfawzyabdelaziz.agguard.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLogTest {

    @Test
    fun sanitizeLegacyRedactsExplicitAddressesOnly() {
        val legacy = "12-20 10:00:00 VPN: failed https://ads.example.com/x?y=1 " +
            "via 203.0.113.7:443 host tracker.example.net " +
            "at io.example.agguard.Main.run(Main.kt:12) version 0.12.0"
        val cleaned = AppLog.sanitizeLegacy(legacy)
        assertFalse(cleaned.contains("example.com"))
        assertFalse(cleaned.contains("example.net"))
        assertFalse(cleaned.contains("203.0.113.7"))
        assertTrue(cleaned.contains("<url>"))
        assertTrue(cleaned.contains("<ip>"))
        assertTrue(cleaned.contains("<host>"))
        // Stack frames and version numbers stay readable.
        assertTrue(cleaned.contains("Main.run(Main.kt:12)"))
        assertTrue(cleaned.contains("0.12.0"))
    }

    @Test
    fun collapseRepeatedCountsRunsIgnoringTimestamps() {
        val lines = listOf(
            "12-20 10:00:00 VPN: dns failed",
            "12-20 10:00:05 VPN: dns failed",
            "12-20 10:00:09 VPN: dns failed",
            "12-20 10:01:00 VPN: recovered",
            "12-20 10:02:00 VPN: dns failed",
        )
        assertEquals(
            listOf(
                "12-20 10:00:00 VPN: dns failed " +
                    "(repeated 3x, last 12-20 10:00:09)",
                "12-20 10:01:00 VPN: recovered",
                "12-20 10:02:00 VPN: dns failed",
            ),
            AppLog.collapseRepeated(lines),
        )
    }

    @Test
    fun repeatedLinesAggregatesAcrossTheTail() {
        val lines = listOf(
            "12-20 10:00:00 VPN: dns failed",
            "12-20 10:00:01 VPN: other",
            "12-20 10:00:02 VPN: dns failed",
            "    at io.example.Main.run(Main.kt:12)",
            "12-20 10:00:03 VPN: dns failed",
            "12-20 10:00:04 VPN: other",
        )
        assertEquals(
            listOf("VPN: dns failed" to 3),
            AppLog.repeatedLines(lines),
        )
    }
}
