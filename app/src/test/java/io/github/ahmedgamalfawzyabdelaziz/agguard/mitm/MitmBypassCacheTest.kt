package io.github.ahmedgamalfawzyabdelaziz.agguard.mitm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MitmBypassCacheTest {

    @Test
    fun failedHostBypassesAndNormalizes() {
        val cache = MitmBypassCache()
        assertFalse(cache.shouldBypass("api.example.com"))
        cache.recordFailure("API.Example.COM.")
        assertTrue(cache.shouldBypass("api.example.com"))
        assertFalse(cache.shouldBypass("other.example.com"))
    }

    @Test
    fun siblingFailuresEscalateToParentDomain() {
        val cache = MitmBypassCache()
        cache.recordFailure("a.pin.example.com")
        cache.recordFailure("b.pin.example.com")
        assertFalse(cache.shouldBypass("c.pin.example.com"))
        cache.recordFailure("c.pin.example.com")
        // Whole parent family now bypasses, incl. never-failed subhosts.
        assertTrue(cache.shouldBypass("never-seen.example.com"))
        assertFalse(cache.shouldBypass("unrelated.test"))
    }

    @Test
    fun entriesExpireAfterTtl() {
        var now = 1_000L
        val cache = MitmBypassCache(ttlMs = 500, clock = { now })
        cache.recordFailure("api.example.com")
        assertTrue(cache.shouldBypass("api.example.com"))
        now += 501
        assertFalse(cache.shouldBypass("api.example.com"))
    }

    @Test
    fun cacheIsBounded() {
        val cache = MitmBypassCache(maxEntries = 4)
        repeat(20) { cache.recordFailure("h$it.example$it.com") }
        assertFalse(cache.shouldBypass("h0.example0.com"))
        assertTrue(cache.shouldBypass("h19.example19.com"))
    }

    @Test
    fun sharedSuffixNeverEscalatesToSuffixItself() {
        val cache = MitmBypassCache()
        // Sibling failures under one registrable domain escalate to
        // that domain only, never to the shared suffix.
        cache.recordFailure("a.example.co.uk")
        cache.recordFailure("b.example.co.uk")
        cache.recordFailure("c.example.co.uk")
        assertTrue(cache.shouldBypass("d.example.co.uk"))
        assertFalse(cache.shouldBypass("other.co.uk"))
        assertFalse(cache.shouldBypass("x.other.co.uk"))
        // Hosts directly under a shared suffix have nothing safe
        // to escalate to.
        cache.recordFailure("one.github.io")
        cache.recordFailure("two.github.io")
        cache.recordFailure("three.github.io")
        assertTrue(cache.shouldBypass("one.github.io"))
        assertFalse(cache.shouldBypass("four.github.io"))
    }

    @Test
    fun snapshotRestoresWithoutHostnames() {
        val cache = MitmBypassCache()
        cache.recordFailure("api.example.com")
        val snapshot = cache.snapshot()
        assertTrue(snapshot.keys.none { "example" in it })
        val restored = MitmBypassCache()
        restored.restore(snapshot)
        assertTrue(restored.shouldBypass("api.example.com"))
        assertFalse(restored.shouldBypass("other.example.com"))
        restored.restore(mapOf("not-a-hash" to Long.MAX_VALUE))
        assertFalse(restored.shouldBypass("not-a-hash.example.com"))
    }
}
