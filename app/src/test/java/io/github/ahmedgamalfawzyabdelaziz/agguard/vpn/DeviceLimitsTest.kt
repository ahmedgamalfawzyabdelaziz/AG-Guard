package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceLimitsTest {

    @Test
    fun capableDeviceKeepsHistoricalLimits() {
        val limits = DeviceLimits.forDevice(
            isLowRamDevice = false, memoryClassMb = 512, cores = 8,
        )
        assertEquals(DeviceLimits.STRONG, limits)
        assertEquals(1024, limits.maxConnections)
        assertEquals(48, limits.maxMitmConnections)
        assertEquals(256, limits.maxUdpAssociations)
    }

    @Test
    fun lowRamDeviceGetsSmallProfile() {
        assertEquals(
            DeviceLimits.SMALL,
            DeviceLimits.forDevice(true, 512, 8),
        )
        assertEquals(
            DeviceLimits.SMALL,
            DeviceLimits.forDevice(false, 128, 8),
        )
        assertEquals(
            DeviceLimits.SMALL,
            DeviceLimits.forDevice(false, 512, 2),
        )
    }

    @Test
    fun midDeviceGetsMediumProfile() {
        assertEquals(
            DeviceLimits.MEDIUM,
            DeviceLimits.forDevice(false, 192, 8),
        )
        assertEquals(
            DeviceLimits.MEDIUM,
            DeviceLimits.forDevice(false, 192, 4),
        )
    }

    @Test
    fun capableHeapClassIsNeverChoked() {
        // 256MB heap class is a capable phone: historical limits,
        // whatever the core count (above the small floor).
        assertEquals(
            DeviceLimits.STRONG,
            DeviceLimits.forDevice(false, 256, 8),
        )
        assertEquals(
            DeviceLimits.STRONG,
            DeviceLimits.forDevice(false, 256, 4),
        )
        assertEquals(
            DeviceLimits.STRONG,
            DeviceLimits.forDevice(false, 512, 4),
        )
    }

    @Test
    fun unknownSignalsDoNotShrinkCapableDevice() {
        // Zero/unknown heap and cores with no low-RAM flag: strong.
        assertEquals(
            DeviceLimits.STRONG,
            DeviceLimits.forDevice(false, 0, 0),
        )
    }

    @Test
    fun profilesAreStrictlyOrderedAndPositive() {
        val profiles = listOf(
            DeviceLimits.SMALL, DeviceLimits.MEDIUM, DeviceLimits.STRONG,
        )
        for (profile in profiles) {
            assertTrue(profile.maxConnections > 0)
            assertTrue(profile.setupThreads > 0)
            assertTrue(profile.maxMitmConnections > 0)
            assertTrue(profile.maxUdpSessions > 0)
            assertTrue(profile.maxUdpAssociations > 0)
        }
        assertTrue(
            DeviceLimits.SMALL.maxConnections <
                DeviceLimits.MEDIUM.maxConnections,
        )
        assertTrue(
            DeviceLimits.MEDIUM.maxConnections <
                DeviceLimits.STRONG.maxConnections,
        )
        assertTrue(
            DeviceLimits.SMALL.maxMitmConnections <
                DeviceLimits.STRONG.maxMitmConnections,
        )
    }
}
