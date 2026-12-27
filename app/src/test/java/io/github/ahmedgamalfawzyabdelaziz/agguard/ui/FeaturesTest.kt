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
        // Presets never opt the user into HTTPS inspection; only
        // banking may turn it off.
        assertEquals(null, kids.inspection)
        assertEquals(null, saver.inspection)
        assertEquals(null, presetPlan(ProtectionPreset.BALANCED).inspection)
        assertEquals(null, presetPlan(ProtectionPreset.GAMES).inspection)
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

    private fun week(
        startDay: Long,
        blockedPerDay: List<Long>,
        allowedPerDay: Long = 10,
        recordedFromIndex: Int = 0,
    ): List<FilterStats.DayStat> = blockedPerDay.mapIndexed { index, blocked ->
        FilterStats.DayStat(
            startDay + index, blocked, allowedPerDay, blocked * 100,
            recorded = index >= recordedFromIndex,
        )
    }

    private fun reportStats(
        previous: List<FilterStats.DayStat>,
        current: List<FilterStats.DayStat>,
        dailySinceDay: Long,
    ) = FilterStats.Snapshot(
        weekly = current,
        previousWeekly = previous,
        dailySinceDay = dailySinceDay,
        recentBlocked = listOf(FilterStats.BlockedDomain("secret.example", 9)),
    )

    @Test
    fun weeklyComparisonGatesAndPercent() {
        // 14 recorded days (87..100). Comparison is the last 6
        // complete days vs the 6 before them (today's partial day
        // excluded): previous 60 -> current 90 = +50%.
        val stats = reportStats(
            previous = week(87, List(7) { 10L }),
            current = week(94, List(7) { 15L }),
            dailySinceDay = 87,
        )
        val comparison = weeklyComparison(stats)!!
        assertEquals(90L, comparison.currentBlocked)
        assertEquals(60L, comparison.previousBlocked)
        assertEquals(50, comparison.percentChange)

        // Only 13 recorded days: no comparison yet.
        assertNull(weeklyComparison(stats.copy(dailySinceDay = 88)))
        // Unknown recording start: no comparison.
        assertNull(weeklyComparison(stats.copy(dailySinceDay = -1)))
        // Fewer than 5 active days in the previous week.
        val quietPrevious = week(
            87, listOf(10, 10, 10, 10, 0, 0, 0), allowedPerDay = 0,
        )
        assertNull(
            weeklyComparison(stats.copy(previousWeekly = quietPrevious)),
        )
        // Fewer than 5 active days in the current week.
        val quietCurrent = week(
            94, listOf(15, 15, 15, 15, 0, 0, 0), allowedPerDay = 0,
        )
        assertNull(weeklyComparison(stats.copy(weekly = quietCurrent)))
    }

    @Test
    fun weeklyComparisonCountsOnlyBelowBaseOfTwenty() {
        // Previous 6 complete days blocked 12 (< 20): counts, no percentage.
        val stats = reportStats(
            previous = week(87, List(7) { 2L }),
            current = week(94, List(7) { 6L }),
            dailySinceDay = 87,
        )
        val comparison = weeklyComparison(stats)!!
        assertEquals(36L, comparison.currentBlocked)
        assertEquals(12L, comparison.previousBlocked)
        assertNull(comparison.percentChange)
    }

    @Test
    fun weeklyModelAndShareHaveNoDomains() {
        val stats = reportStats(
            previous = week(87, List(7) { 10L }),
            current = week(94, List(7) { 15L }),
            dailySinceDay = 87,
        )
        val model = weeklyReportModel(stats)
        assertEquals(105L, model.blocked)
        assertEquals(70L, model.allowed)
        assertTrue(model.hasActivity)
        // Full recorded week: 7 of 7 days.
        assertEquals(7, model.recordedDays)
        // Saved range brackets the point estimate.
        assertTrue(model.savedRangeLow <= model.savedBytes)
        assertTrue(model.savedRangeHigh >= model.savedBytes)

        val share = weeklyShareText(
            title = "Last 7 days report",
            dates = "1 Jan 2026 to 7 Jan 2026",
            recorded = "Recorded days: 7 of 7",
            attempts = "We blocked 105 ad and tracking attempts",
            saved = "Saved roughly between 5 KB and 20 KB",
            comparison = "Last week 70; this week 105 (+50%)",
        )
        assertTrue(share.contains("1 Jan 2026 to 7 Jan 2026"))
        assertTrue(share.contains("Recorded days: 7 of 7"))
        assertTrue(share.contains("between 5 KB and 20 KB"))
        assertFalse(share.contains("secret.example"))
        // No comparison line when gated out.
        val withoutComparison = weeklyShareText(
            "t", "d", "r", "a", "s", comparison = null,
        )
        assertEquals(5, withoutComparison.lines().size)
    }

    @Test
    fun recordedDaysCountsOnlyDaysWithActualBuckets() {
        // Window 94..100, buckets only for 99..100 (partial first
        // week): 2 of 7 recorded, and the model totals cover
        // exactly those recorded days, not the unrecorded zeros
        // (here carrying values that must not leak into the sum).
        val partial = reportStats(
            previous = week(87, List(7) { 0L }, allowedPerDay = 0),
            current = week(
                94, List(7) { 15L }, recordedFromIndex = 5,
            ),
            dailySinceDay = 99,
        )
        assertEquals(2, recordedDaysInWindow(partial))
        val model = weeklyReportModel(partial)
        assertEquals(2, model.recordedDays)
        assertEquals(30L, model.blocked)
        assertEquals(20L, model.allowed)
        // Every day recorded: full 7 of 7, full totals.
        val full = partial.copy(
            weekly = week(94, List(7) { 15L }),
        )
        assertEquals(7, recordedDaysInWindow(full))
        assertEquals(105L, weeklyReportModel(full).blocked)
        // Gap days (filtering off) are not recorded days either:
        // only today has a bucket.
        val gap = partial.copy(
            weekly = week(94, List(7) { 15L }, recordedFromIndex = 6),
        )
        assertEquals(1, recordedDaysInWindow(gap))
        assertEquals(15L, weeklyReportModel(gap).blocked)
        // No window at all: zero, not an invented week.
        assertEquals(
            0,
            recordedDaysInWindow(FilterStats.Snapshot()),
        )
    }

}
