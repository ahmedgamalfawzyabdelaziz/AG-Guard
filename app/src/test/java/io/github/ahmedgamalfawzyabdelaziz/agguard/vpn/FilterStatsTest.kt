package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun retentionKeepsFourteenDays() {
        val today = 100L
        val keys = setOf(
            "day_86_blocked", // 15th day back: pruned
            "day_87_blocked", // oldest retained day
            "day_87_saved",
            "day_100_blocked",
            "daily_since_day",
            "blocked_tcp",
            "day_notanumber_blocked",
        )
        assertEquals(
            listOf("day_86_blocked"),
            FilterStats.prunedDayKeys(keys, today),
        )
    }

    @Test
    fun clockJumpsNeverDeleteTheRecordedFortnight() {
        // Recorded days 87..100 (this week + the week before).
        val keys = (87L..100L).flatMap { day ->
            listOf("day_${day}_blocked", "day_${day}_allowed", "day_${day}_saved")
        }.toSet() + setOf("daily_since_day", "blocked_tcp")
        val newest = 100L

        // Big forward jump: today leaps to 200. Anchoring pruning
        // to the raw today would delete every recorded day; the
        // anchor stays at the newest recorded day and nothing in
        // the fortnight is pruned.
        val forwardAnchor = FilterStats.pruneAnchorDay(200L, newest)
        assertEquals(100L, forwardAnchor)
        assertEquals(emptyList<String>(), FilterStats.prunedDayKeys(keys, forwardAnchor))

        // Backward jump: today falls to 50, before every recorded
        // day. Pruning anchors to that earlier today and still
        // cannot touch the recorded days ahead of it.
        val backwardAnchor = FilterStats.pruneAnchorDay(50L, newest)
        assertEquals(50L, backwardAnchor)
        assertEquals(emptyList<String>(), FilterStats.prunedDayKeys(keys, backwardAnchor))

        // Natural passage still cleans up: the next real day
        // (101, one past the newest bucket) anchors to today and
        // prunes day 87, now outside the 14-day retention.
        val naturalAnchor = FilterStats.pruneAnchorDay(101L, newest)
        assertEquals(101L, naturalAnchor)
        assertEquals(
            setOf("day_87_blocked", "day_87_allowed", "day_87_saved"),
            FilterStats.prunedDayKeys(keys, naturalAnchor).toSet(),
        )
        // Same-day reopen (today's bucket already recorded) also
        // anchors to today and prunes nothing inside the window.
        assertEquals(100L, FilterStats.pruneAnchorDay(100L, newest))
        assertEquals(
            emptyList<String>(),
            FilterStats.prunedDayKeys(keys, FilterStats.pruneAnchorDay(100L, newest)),
        )
        // After a genuine long absence, cleanup resumes once a
        // consecutive day is recorded: absence ends day 130 (no
        // pruning that day), day 131 anchors to today and the
        // pre-absence fortnight is pruned for real.
        assertEquals(100L, FilterStats.pruneAnchorDay(130L, newest))
        val resumedAnchor = FilterStats.pruneAnchorDay(131L, 130L)
        assertEquals(131L, resumedAnchor)
        assertEquals(
            42,
            FilterStats.prunedDayKeys(keys, resumedAnchor).size,
        )
        // No recorded buckets yet: anchor is simply today.
        assertEquals(200L, FilterStats.pruneAnchorDay(200L, null))
    }

    @Test
    fun dailySinceDayMigratesFromOldestKey() {
        val keys = setOf("day_95_blocked", "day_90_saved", "blocked_tcp")
        // No persisted value: oldest daily bucket wins.
        assertEquals(90L, FilterStats.migratedDailySinceDay(keys, null, 100L))
        // Persisted value always wins over migration.
        assertEquals(80L, FilterStats.migratedDailySinceDay(keys, 80L, 100L))
        // No buckets at all: recording starts today, never earlier.
        assertEquals(
            100L,
            FilterStats.migratedDailySinceDay(emptySet(), null, 100L),
        )
    }

    @Test
    fun rolloverIsForwardOnly() {
        // Initial load rolls; a later day rolls; the same day and
        // a clock/timezone step backwards never rewind the bucket
        // (rewinding would reload an older day over live counts
        // and overwrite a newer day's persisted bucket).
        assertTrue(FilterStats.shouldRollOver(-1L, 100L))
        assertTrue(FilterStats.shouldRollOver(100L, 101L))
        assertTrue(FilterStats.shouldRollOver(100L, 130L))
        assertEquals(false, FilterStats.shouldRollOver(100L, 100L))
        assertEquals(false, FilterStats.shouldRollOver(100L, 99L))
        assertEquals(false, FilterStats.shouldRollOver(100L, 1L))
    }

    @Test
    fun refreshDailyWindowWithoutPrefsIsANoOp() {
        // Dashboard open calls this unconditionally; before init
        // (no prefs) it must neither crash nor invent a window.
        val before = FilterStats.state.value.weekly
        FilterStats.refreshDailyWindow()
        assertEquals(before, FilterStats.state.value.weekly)
    }

    @Test
    fun resetSavedBytesZeroesTotals() {
        FilterStats.onStarted(blocklistRules = 58, allowlistRules = 0)
        FilterStats.dnsBlocked("reset-check.example.com")
        assertTrue(FilterStats.state.value.savedBytesTotal > 0)
        FilterStats.resetSavedBytes()
        assertEquals(0L, FilterStats.state.value.savedBytesTotal)
        assertEquals(0L, FilterStats.state.value.savedBytesSession)
        // Weekly saved buckets are zeroed in prefs for every retained
        // day (resetSavedBytes); without Android prefs here the live
        // snapshot check above is what unit tests can prove.
        assertTrue(
            FilterStats.state.value.weekly.all { it.savedBytes == 0L },
        )
    }
    @Test
    fun batchedCountersAreExactAfterFlush() {
        FilterStats.flushPending()
        val before = FilterStats.state.value
        repeat(37) { FilterStats.tcpAllowed() }
        repeat(11) { FilterStats.dnsAllowed() }
        repeat(5) { FilterStats.quicBlocked() }
        repeat(3) { FilterStats.documentSeen(isFrame = true) }
        FilterStats.dnsLatency(40)
        FilterStats.dnsLatency(60)
        FilterStats.flushPending()
        val after = FilterStats.state.value
        assertEquals(before.allowedTcp + 37, after.allowedTcp)
        assertEquals(before.allowedDns + 11, after.allowedDns)
        assertEquals(before.quicBlocked + 5, after.quicBlocked)
        assertEquals(before.documentsSeen + 3, after.documentsSeen)
        assertEquals(before.framesSeen + 3, after.framesSeen)
        assertEquals(
            before.dnsLatencyTotalMs + 100, after.dnsLatencyTotalMs,
        )
        assertEquals(before.dnsLatencyCount + 2, after.dnsLatencyCount)
        // A second flush with nothing pending changes nothing.
        FilterStats.flushPending()
        assertEquals(after, FilterStats.state.value)
    }

    @Test
    fun batchedCounterPublishesWithoutFurtherTraffic() {
        // Regression (Android 16 gate, v0.13.6): a delta landing
        // inside the flush throttle window stayed unpublished until
        // the next traffic event, so a single DNS query after boot
        // start never moved the published counter.
        FilterStats.flushPending()
        val before = FilterStats.state.value.allowedDns
        FilterStats.dnsAllowed()
        val deadline = System.currentTimeMillis() + 5_000
        while (FilterStats.state.value.allowedDns == before &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(25)
        }
        assertEquals(before + 1, FilterStats.state.value.allowedDns)
    }

    @Test
    fun batchedCountersExactUnderConcurrentFlush() {
        // Regression: draining inside the StateFlow CAS lambda lost
        // deltas whenever the update retried under contention.
        FilterStats.flushPending()
        val before = FilterStats.state.value.allowedTcp
        val threads = (1..8).map {
            Thread { repeat(2_000) { FilterStats.tcpAllowed() } }
        }
        val flusher = Thread {
            repeat(200) { FilterStats.flushPending() }
        }
        threads.forEach { it.start() }
        flusher.start()
        threads.forEach { it.join() }
        flusher.join()
        FilterStats.flushPending()
        assertEquals(
            before + 16_000,
            FilterStats.state.value.allowedTcp,
        )
    }
}
