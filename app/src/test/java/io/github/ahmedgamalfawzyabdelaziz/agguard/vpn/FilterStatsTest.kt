package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class FilterStatsTest {

    @Test
    fun recentBlockedGroupsByDomainWithCountsMostRecentFirst() {
        FilterStats.onStarted(blocklistRules = 58, allowlistRules = 0)
        FilterStats.dnsBlocked("app-measurement.com")
        FilterStats.dnsBlocked("graph.example.com")
        FilterStats.dnsBlocked("app-measurement.com")
        FilterStats.dnsBlocked("app-measurement.com")

        val recent = FilterStats.state.value.recentBlocked
        assertEquals(2, recent.size)
        assertEquals("app-measurement.com", recent[0].domain)
        assertEquals(3L, recent[0].count)
        assertEquals("graph.example.com", recent[1].domain)
        assertEquals(1L, recent[1].count)
    }
}
