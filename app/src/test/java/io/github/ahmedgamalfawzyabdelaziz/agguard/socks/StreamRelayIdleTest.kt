package io.github.ahmedgamalfawzyabdelaziz.agguard.socks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * v0.4.2 saturation: idle connections held cap slots up to 1h. The
 * relay must reap a connection idle in both directions, but never cut
 * one that is merely quiet in one direction while active in the other.
 */
class StreamRelayIdleTest {

    /** Input that only ever times out, like an idle socket read. */
    private class TimeoutInput : InputStream() {
        override fun read(): Int = throw SocketTimeoutException()
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            Thread.sleep(10) // stand-in for the socket's 30s read timeout
            throw SocketTimeoutException()
        }
    }

    @Test
    fun isIdleBoundaries() {
        assertFalse(StreamRelay.isIdle(1_000, 1_000 + 299_999, 300_000))
        assertTrue(StreamRelay.isIdle(1_000, 1_000 + 300_000, 300_000))
        assertFalse(StreamRelay.isIdle(0, Long.MAX_VALUE, 0)) // 0 = never
    }

    @Test
    fun peerDoneGraceBoundaries() {
        assertFalse(StreamRelay.isPeerDonePastGrace(0, Long.MAX_VALUE))
        assertFalse(StreamRelay.isPeerDonePastGrace(1_000, 1_000 + StreamRelay.PEER_DONE_GRACE_MS - 1))
        assertTrue(StreamRelay.isPeerDonePastGrace(1_000, 1_000 + StreamRelay.PEER_DONE_GRACE_MS))
    }

    @Test
    fun idleConnectionIsReaped() {
        val lastActivity = AtomicLong(System.currentTimeMillis() - 10_000)
        val start = System.currentTimeMillis()
        StreamRelay.copyStream(
            TimeoutInput(), ByteArrayOutputStream(), lastActivity, idleTimeoutMs = 5_000,
        )
        assertTrue(System.currentTimeMillis() - start < 2_000)
    }

    @Test
    fun quietDirectionSurvivesWhileOtherDirectionActive() {
        // Client->upstream is silent (timeouts) but upstream activity
        // keeps refreshing lastActivity: the copy must not end until
        // activity stops and the idle limit passes.
        val lastActivity = AtomicLong(System.currentTimeMillis())
        val refresher = Executors.newSingleThreadScheduledExecutor()
        refresher.scheduleAtFixedRate(
            { lastActivity.set(System.currentTimeMillis()) },
            0, 50, TimeUnit.MILLISECONDS,
        )
        val pool = Executors.newSingleThreadExecutor()
        try {
            val done = pool.submit {
                StreamRelay.copyStream(
                    TimeoutInput(), ByteArrayOutputStream(),
                    lastActivity, idleTimeoutMs = 300,
                )
            }
            Thread.sleep(700)
            assertFalse("must survive while other direction is active", done.isDone)
            refresher.shutdownNow()
            done.get(3, TimeUnit.SECONDS) // reaped once truly idle
        } finally {
            refresher.shutdownNow()
            pool.shutdownNow()
        }
    }

    @Test
    fun dataStillFlowsAndRefreshesActivity() {
        val lastActivity = AtomicLong(0)
        val out = ByteArrayOutputStream()
        StreamRelay.copyStream(
            "hello".byteInputStream(), out, lastActivity, idleTimeoutMs = 300_000,
        )
        assertEquals("hello", out.toString())
        assertTrue(lastActivity.get() > 0)
    }
}
