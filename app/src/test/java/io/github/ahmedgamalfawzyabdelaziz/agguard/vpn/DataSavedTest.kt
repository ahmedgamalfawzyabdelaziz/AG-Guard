package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class DataSavedTest {

    @Test
    fun estimateUsesDocumentedPerBlockAverages() {
        // 10 DNS + 2 TCP + 1 HTTPS = 10*20KB + 2*40KB + 1*40KB.
        assertEquals(
            (10 * 20 + 2 * 40 + 1 * 40) * 1024L,
            DataSaved.estimateBytes(blockedDns = 10, blockedTcpExcludingHttps = 2, blockedHttps = 1),
        )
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
    fun blockedEventsCreditSavedBytesAndResetClears() {
        FilterStats.resetSavedBytes()
        FilterStats.onStarted(blocklistRules = 58, allowlistRules = 0)
        FilterStats.dnsBlocked("ads.example.com")
        FilterStats.tcpBlocked("tracker.example.com")
        FilterStats.httpsBlocked("ads.example.com")
        val expected = DataSaved.BYTES_PER_DNS_BLOCK +
            DataSaved.BYTES_PER_TCP_BLOCK + DataSaved.BYTES_PER_HTTPS_BLOCK
        assertEquals(expected, FilterStats.state.value.savedBytesTotal)
        assertEquals(expected, FilterStats.state.value.savedBytesSession)
        FilterStats.resetSavedBytes()
        assertEquals(0L, FilterStats.state.value.savedBytesTotal)
        assertEquals(0L, FilterStats.state.value.savedBytesSession)
    }
}
