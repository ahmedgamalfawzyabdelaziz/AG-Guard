package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterListId
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeaturesTest {

    @Test
    fun presetsApplyRealToggles() {
        val kids = presetPlan(ProtectionPreset.KIDS)
        assertEquals(true, kids.adultBlocking)
        assertTrue(FilterListId.TRACKING_PROTECTION in kids.enabledLists)
        val banking = presetPlan(ProtectionPreset.BANKING)
        assertEquals(false, banking.inspection)
        assertFalse(FilterListId.ADGUARD_COOKIE in banking.enabledLists)
        val saver = presetPlan(ProtectionPreset.DATA_SAVER)
        assertEquals(PRESET_MANAGED, saver.enabledLists)
        // Adult pair is never toggled as a managed list.
        assertFalse(FilterListId.HAGEZI_NSFW in PRESET_MANAGED)
    }

    @Test
    fun undoRoundTrips() {
        val lists = mapOf(
            FilterListId.ADGUARD_DNS to true,
            FilterListId.STEVENBLACK to false,
        )
        val encoded = encodeUndo(
            lists,
            UiSettings(blockQuic = false, blockPopups = true),
            inspection = false,
            adult = true,
        )
        val decoded = decodeUndo(encoded)!!
        assertEquals(lists, decoded.lists)
        assertFalse(decoded.blockQuic)
        assertTrue(decoded.blockPopups)
        assertFalse(decoded.inspection)
        assertTrue(decoded.adult)
        assertNull(decodeUndo(null))
        assertNull(decodeUndo("garbage"))
    }

    @Test
    fun selfTestVerdict() {
        val good = SelfTestInputs(true, false, false, true, true, 1000)
        assertEquals(6 to 6, selfTestScore(good))
        val bad = SelfTestInputs(false, true, true, false, false, 0)
        assertEquals(0 to 6, selfTestScore(bad))
    }

    @Test
    fun weeklyReportMath() {
        val stats = FilterStats.Snapshot(
            weekly = listOf(
                FilterStats.DayStat(1, 100, 0, 0),
                FilterStats.DayStat(2, 100, 0, 0),
                FilterStats.DayStat(3, 150, 0, 0),
            ),
            recentBlocked = listOf(
                FilterStats.BlockedDomain("a.example", 2),
                FilterStats.BlockedDomain("b.example", 9),
            ),
        )
        assertEquals(50, weeklyTrendPercent(stats))
        assertEquals("b.example", topBlockedDomains(stats).first().domain)
        assertNull(weeklyTrendPercent(FilterStats.Snapshot()))
    }
}
