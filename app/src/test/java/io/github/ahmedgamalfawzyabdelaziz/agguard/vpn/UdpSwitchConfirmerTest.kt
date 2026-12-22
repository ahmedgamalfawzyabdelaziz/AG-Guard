package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UdpSwitchConfirmerTest {

    private class Harness {
        var best: Any? = "wifi"
        var closes = 0
        var scheduled: (() -> Unit)? = null
        var scheduleCount = 0
        var cancelled = false
        val confirmer = UdpSwitchConfirmer(
            schedule = { _, task ->
                scheduled = task
                scheduleCount++
                cancelled = false
            },
            cancelScheduled = {
                cancelled = true
                scheduled = null
            },
            closeStale = { closes++ },
            currentBest = { best },
        )

        fun fireScheduled() {
            val task = scheduled
            scheduled = null
            task?.invoke()
        }
    }

    @Test
    fun `preference flap back keeps udp sessions`() {
        val h = Harness()
        // Weak Wi-Fi loses validation: mobile preferred, Wi-Fi present.
        h.best = "mobile"
        h.confirmer.onRefresh("wifi", "mobile", setOf("wifi", "mobile"))
        assertEquals(0, h.closes)
        assertEquals(1, h.scheduleCount)
        // Wi-Fi returns inside the window: flap, nothing closes.
        h.best = "wifi"
        h.confirmer.onRefresh("mobile", "wifi", setOf("wifi", "mobile"))
        assertTrue(h.cancelled)
        h.fireScheduled()
        assertEquals(0, h.closes)
    }

    @Test
    fun `confirmed switch closes stale sessions after window`() {
        val h = Harness()
        h.best = "mobile"
        h.confirmer.onRefresh("wifi", "mobile", setOf("wifi", "mobile"))
        assertEquals(0, h.closes)
        h.fireScheduled()
        assertEquals(1, h.closes)
    }

    @Test
    fun `old network gone closes immediately`() {
        val h = Harness()
        h.best = "mobile"
        h.confirmer.onRefresh("wifi", "mobile", setOf("mobile"))
        assertEquals(1, h.closes)
        assertEquals(0, h.scheduleCount)
        // Losing the last network closes too.
        val h2 = Harness()
        h2.best = null
        h2.confirmer.onRefresh("wifi", null, emptySet())
        assertEquals(1, h2.closes)
    }

    @Test
    fun `old network vanishing during window closes at once`() {
        val h = Harness()
        h.best = "mobile"
        h.confirmer.onRefresh("wifi", "mobile", setOf("wifi", "mobile"))
        assertEquals(0, h.closes)
        // Wi-Fi now truly lost while mobile stays preferred.
        h.confirmer.onRefresh("mobile", "mobile", setOf("mobile"))
        assertEquals(1, h.closes)
        assertTrue(h.cancelled)
    }

    @Test
    fun `further moves keep original deadline`() {
        val h = Harness()
        h.best = "mobile"
        h.confirmer.onRefresh("wifi", "mobile", setOf("wifi", "mobile"))
        h.best = "ethernet"
        h.confirmer.onRefresh(
            "mobile", "ethernet", setOf("wifi", "mobile", "ethernet"),
        )
        assertEquals(1, h.scheduleCount)
        h.fireScheduled()
        assertEquals(1, h.closes)
    }

    @Test
    fun `leaving again after a flap starts a fresh window`() {
        val h = Harness()
        h.best = "mobile"
        h.confirmer.onRefresh("wifi", "mobile", setOf("wifi", "mobile"))
        h.best = "wifi"
        h.confirmer.onRefresh("mobile", "wifi", setOf("wifi", "mobile"))
        h.best = "mobile"
        h.confirmer.onRefresh("wifi", "mobile", setOf("wifi", "mobile"))
        assertEquals(2, h.scheduleCount)
        h.fireScheduled()
        assertEquals(1, h.closes)
    }
}
