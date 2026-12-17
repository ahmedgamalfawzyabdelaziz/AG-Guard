package io.github.ahmedgamalfawzyabdelaziz.agguard.socks

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.CountDownLatch

/**
 * Regression test for the v0.4.0 device crash: pool saturation threw
 * RejectedExecutionException uncaught on a socks thread and killed the
 * process. Saturation must degrade to dropping one connection.
 */
class SaturationTest {

    @Test
    fun relayWithSaturatedPoolDoesNotThrow() {
        // Pool of 1, occupied by a blocking task: the relay's downloader
        // submission is rejected.
        val pool: ExecutorService = ThreadPoolExecutor(
            0, 1, 60L, TimeUnit.SECONDS, SynchronousQueue(),
        )
        val release = CountDownLatch(1)
        val occupied = CountDownLatch(1)
        pool.execute {
            occupied.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        occupied.await(5, TimeUnit.SECONDS)
        var clientClosed = false
        var upstreamClosed = false
        try {
            StreamRelay.relay(
                clientInput = ByteArrayInputStream(ByteArray(0)),
                clientOutput = ByteArrayOutputStream(),
                upstreamInput = ByteArrayInputStream(ByteArray(0)),
                upstreamOutput = ByteArrayOutputStream(),
                prefixToUpstream = ByteArray(0),
                executor = pool,
                closeClientOutput = { clientClosed = true },
                closeUpstreamOutput = { upstreamClosed = true },
            )
        } catch (e: RejectedExecutionException) {
            throw AssertionError("relay must not propagate rejection", e)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
        assertTrue(clientClosed)
        assertTrue(upstreamClosed)
    }
}
