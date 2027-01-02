package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

/**
 * Concurrency limits sized to the device, not to a model name.
 *
 * The strong profile is exactly the historical fixed limits (1024
 * connections etc.), proven under real load; it is unchanged for
 * capable phones. Older/smaller phones — low-RAM flag, small heap
 * class, or few cores — get proportionally smaller pools so thread
 * stacks and per-connection buffers cannot exhaust memory, while
 * excess work is still refused gracefully (fail-open inspection,
 * dropped excess datagrams) instead of crashing the process.
 */
data class DeviceLimits(
    val maxConnections: Int,
    val setupThreads: Int,
    val setupQueue: Int,
    val maxMitmConnections: Int,
    val maxUdpSessions: Int,
    val maxUdpAssociations: Int,
    val udpWorkers: Int,
    val udpQueue: Int,
) {
    companion object {
        /** Historical fixed limits; the capable-device profile. */
        val STRONG = DeviceLimits(
            maxConnections = 1024,
            setupThreads = 128,
            setupQueue = 256,
            maxMitmConnections = 48,
            maxUdpSessions = 64,
            maxUdpAssociations = 256,
            udpWorkers = 32,
            udpQueue = 256,
        )

        /** Mid profile: modest heap or core count. */
        val MEDIUM = DeviceLimits(
            maxConnections = 512,
            setupThreads = 64,
            setupQueue = 128,
            maxMitmConnections = 32,
            maxUdpSessions = 48,
            maxUdpAssociations = 128,
            udpWorkers = 24,
            udpQueue = 128,
        )

        /** Low-RAM / small-heap / few-core profile. */
        val SMALL = DeviceLimits(
            maxConnections = 256,
            setupThreads = 32,
            setupQueue = 64,
            maxMitmConnections = 16,
            maxUdpSessions = 32,
            maxUdpAssociations = 64,
            udpWorkers = 16,
            udpQueue = 64,
        )

        /**
         * Picks a profile from capability signals only:
         * [isLowRamDevice] (ActivityManager), [memoryClassMb]
         * (per-app heap class), and [cores]. Unknown/zero signals
         * never shrink a capable device below MEDIUM unless the
         * low-RAM flag itself is set.
         */
        fun forDevice(
            isLowRamDevice: Boolean,
            memoryClassMb: Int,
            cores: Int,
        ): DeviceLimits = when {
            isLowRamDevice -> SMALL
            memoryClassMb in 1..128 -> SMALL
            cores in 1..2 -> SMALL
            memoryClassMb in 129..192 -> MEDIUM
            // Few cores only shrink a device whose heap is also
            // modest: a 256MB+ heap class is a capable phone (the
            // historical limits were proven on exactly that class),
            // and halving its pools would choke it for no gain.
            cores in 3..4 && memoryClassMb in 1..255 -> MEDIUM
            else -> STRONG
        }
    }
}
