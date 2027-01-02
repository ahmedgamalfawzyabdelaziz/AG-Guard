package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import hev.htproxy.TProxyService
import io.github.ahmedgamalfawzyabdelaziz.agguard.MainActivity
import io.github.ahmedgamalfawzyabdelaziz.agguard.R
import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CaManager
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterLists
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.UpdateChecker
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.socks.SocksServer
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings
import java.io.File
import java.util.concurrent.Executors
import java.net.InetAddress

/**
 * Local VPN filter (Phase 1 domain filtering + Phase 2 HTTPS inspection).
 *
 * Traffic path:
 *   apps -> TUN (this service) -> hev-socks5-tunnel (tun2socks, native)
 *        -> SocksServer on 127.0.0.1 (domain / DNS / SNI filtering)
 *        -> real internet via protect()ed sockets
 *
 * DNS design: hev-socks5-tunnel 2.9.3 has no mapdns/fake-IP mode, so we
 * advertise a fake DNS server inside the TUN address space
 * ([FAKE_DNS_V4]) via Builder.addDnsServer. Queries to it
 * are routed into the TUN like any other packet, reach SocksServer as UDP
 * port 53, and are either answered with a synthesized NXDOMAIN (blocked) or
 * forwarded to the real upstream resolver. Apps that hard-code their own
 * resolver are still intercepted because we match on destination port 53,
 * not on the fake address. DNS-over-HTTPS/TLS bypasses this layer; the
 * TLS SNI check in SocksServer is the backstop for TCP/443.
 *
 * IPv4-only by design (user decision 2026-12-14): IPv6 is non-functional
 * on some carrier networks and claiming an IPv6 TUN route blackholed apps
 * (a Chromium browser, app sync) even when a probe passed. No IPv6 TUN address, route,
 * or DNS is ever installed; AAAA/HTTPS/SVCB answers are suppressed in
 * SocksServer and IPv6 destinations fail fast. Revisit only if the user
 * asks. Note: on a genuinely dual-stack network, IPv6 traffic from apps
 * bypasses the TUN (Android routes it outside the VPN) — accepted
 * trade-off for a working data path where IPv6 is broken.
 */
class AdBlockVpnService : VpnService() {

    override fun attachBaseContext(newBase: Context) {
        // Notification strings follow the in-app language (Arabic default).
        super.attachBaseContext(AppSettings.wrapWithLocale(newBase))
    }

    private var tunInterface: ParcelFileDescriptor? = null
    private var socksServer: SocksServer? = null
    private var tproxy: TProxyService? = null
    private var tproxyThread: Thread? = null

    // All start/stop work runs here, never on the main thread: the native
    // tunnel start/stop calls may block, and blocking the main thread
    // froze the UI (ANR) in v0.1.0.
    private val controlExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "agguard-vpn-control").apply { isDaemon = true }
    }

    // List parsing runs here, never on the control thread: a stop
    // request must execute immediately even while a cold start is
    // still parsing lists (it used to queue behind the whole parse).
    private val loadExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "agguard-vpn-load").apply { isDaemon = true }
    }

    // Start generation: every start/stop/restart bumps it. A start
    // whose generation went stale while lists were loading aborts
    // before establishing the TUN, so stop-during-start can never
    // resurrect filtering after the user turned it off.
    private val startGeneration =
        java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Domains-first start: parse the domain snapshot on the load
     * thread, then bring SOCKS+TUN up on the control thread; content
     * rules load asynchronously after the tunnel is up and swap in
     * atomically. DNS/SNI blocking therefore never waits for the
     * content parse, and stop never waits for either.
     */
    private fun requestStart(preserveSession: Boolean = false) {
        val generation = startGeneration.incrementAndGet()
        runCatching {
            loadExecutor.execute {
                val blocklist = runCatching {
                    FilterLists.ensureDomainsLoaded(applicationContext)
                }.getOrElse {
                    AppLog.log(TAG, "Domain load failed", it)
                    FilterLists.holder.current()
                }
                if (generation != startGeneration.get()) return@execute
                control {
                    if (generation == startGeneration.get()) {
                        startFiltering(preserveSession, generation, blocklist)
                    }
                }
                // Content rules load here, after the start is queued:
                // the tunnel comes up on the control thread while
                // this parse runs, and holders swap atomically when
                // ready. Runs even if already running (a repeated
                // start must not strand content rules unloaded).
                runCatching {
                    FilterLists.ensureLoaded(applicationContext)
                    FilterLists.updateIfStale(applicationContext)
                }.onFailure {
                    AppLog.log(TAG, "Async content load failed", it)
                }
            }
        }.onFailure {
            // Load executor saturated/shut down: fall back to the
            // already-loaded snapshot rather than not starting.
            control {
                if (generation == startGeneration.get()) {
                    startFiltering(
                        preserveSession, generation,
                        FilterLists.holder.current(),
                    )
                }
            }
        }
    }

    private val blocklistHolder get() = FilterLists.holder

    // One delayed check armed for when the oldest enabled list goes stale,
    // re-armed after each check. Handler messages hold no wakelock: if the
    // device sleeps past the deadline the check runs on next wake. Without
    // this, an always-on service running past 24h never re-checked (the
    // start/UI-open checks never re-fire), so lists silently aged (v0.4.5).
    private val listUpdateHandler = Handler(Looper.getMainLooper())
    private val listUpdateCheck = Runnable {
        if (tunInterface != null) {
            FilterLists.updateIfStale(applicationContext)
            // Silent in background unless 2+ releases behind (then one
            // notification per latest version).
            UpdateChecker.maybeCheckAsync(applicationContext)
            scheduleListUpdateCheck()
        }
    }

    // Native tunnel health: stats must stay readable while we claim
    // to filter. Handler only, no wakelock; runs when device is awake.
    private var hevHealthFailures = 0
    private val hevHealthCheck = object : Runnable {
        override fun run() {
            if (tunInterface == null) return
            val stats = runCatching { tproxy?.TProxyGetStats() }.getOrNull()
            if (stats == null) {
                if (++hevHealthFailures >= 2) {
                    AppLog.log(TAG, "Native tunnel unhealthy; restarting filtering")
                    hevHealthFailures = 0
                    control {
                        stopFiltering(final = false)
                        requestStart(preserveSession = true)
                    }
                    return
                }
            } else {
                hevHealthFailures = 0
            }
            listUpdateHandler.postDelayed(this, HEV_HEALTH_MS)
        }
    }

    private fun scheduleListUpdateCheck() {
        listUpdateHandler.removeCallbacks(listUpdateCheck)
        listUpdateHandler.postDelayed(
            listUpdateCheck,
            FilterLists.nextCheckDelayMs(applicationContext),
        )
    }

    /** Guarded control submission: saturation/shutdown never crashes. */
    private fun control(task: () -> Unit) {
        runCatching { controlExecutor.execute(task) }
    }

    /** Current non-VPN network outbound sockets must route through. */
    @Volatile
    private var underlyingNetwork: Network? = null

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    // Network callbacks run on this dedicated thread, never the main
    // thread: each refresh does Binder IPC (capabilities/link
    // properties) and a burst of capability changes used to jank
    // the UI while filtering.
    private var networkThread: android.os.HandlerThread? = null
    private var networkHandler: Handler? = null

    // Signature (validated/metered/transport) of the underlying
    // network at last refresh: capability callbacks that change
    // nothing relevant are ignored without re-asserting underlying
    // networks or touching UDP/DNS state.
    @Volatile
    private var lastUnderlyingSignature: Int? = null

    // Identity of the live network callback registration: a refresh
    // already running on the network thread when stop/restart tears
    // the callback down must not resurrect underlying-network state
    // (or re-assert it over a fresh TUN) afterwards.
    @Volatile
    private var activeNetworkToken: Any? = null

    /**
     * Cached upstream DNS servers. Reading LinkProperties per DNS query
     * was a Binder IPC on the hot path (battery/CPU); the cache is
     * invalidated whenever the underlying network changes.
     */
    @Volatile
    private var cachedDnsServers: List<InetAddress>? = null

    // Generation guard for the resolver cache, same pattern as
    // SocksServer's DNS generation: a read that started before a
    // network switch must not store the old network's resolvers
    // into the cache the switch just cleared.
    private val dnsServersGeneration =
        java.util.concurrent.atomic.AtomicInteger(0)
    private val dnsServersLock = Any()

    private fun invalidateCachedDnsServers() {
        synchronized(dnsServersLock) {
            dnsServersGeneration.incrementAndGet()
            cachedDnsServers = null
        }
    }

    // UDP sessions close only on a confirmed switch: a momentary
    // preference flap (weak Wi-Fi losing validation, then back)
    // must not kill a live call/game, while a real switch still
    // frees stale sessions promptly (v0.11.3 saturation).
    private var pendingUdpClose: Runnable? = null
    private val udpSwitchConfirmer = UdpSwitchConfirmer(
        schedule = { delayMs, task ->
            pendingUdpClose?.let { listUpdateHandler.removeCallbacks(it) }
            val runnable = Runnable { task() }
            pendingUdpClose = runnable
            listUpdateHandler.postDelayed(runnable, delayMs)
        },
        cancelScheduled = {
            pendingUdpClose?.let { listUpdateHandler.removeCallbacks(it) }
            pendingUdpClose = null
        },
        closeStale = { socksServer?.closeStaleUdpSessions() },
        currentBest = { underlyingNetwork },
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Cancel any start still loading lists, before queueing
            // the stop itself: stop must not wait behind a parse.
            startGeneration.incrementAndGet()
            AppSettings.setFilteringWasOn(this, false)
            // stop() uses startForegroundService so the schedule alarm
            // can stop filtering from the background (plain startService
            // is refused there); satisfy the FGS contract, then tear
            // down — stopFiltering removes the notification again.
            runCatching { startForegroundWithNotification() }
            control {
                stopFiltering()
                stopSelf()
            }
            return START_NOT_STICKY
        }
        // startForeground must happen promptly on the main thread; the
        // heavy/blocking work is dispatched to the control thread.
        AppSettings.setFilteringWasOn(this, true)
        runCatching { startForegroundWithNotification() }
        if (intent?.action == ACTION_RESTART) {
            // Split-tunneling selection changed: rebuild the TUN with the
            // new exclusions. Counters and desired state are preserved;
            // the foreground notification stays up throughout.
            control {
                if (tunInterface != null) stopFiltering(final = false)
                requestStart(preserveSession = true)
            }
        } else {
            requestStart()
        }
        return START_STICKY
    }

    override fun onRevoke() {
        // Do not clear desired state: revoke also fires when the app is
        // updated/reinstalled, and clearing it there permanently lost
        // auto-resume after install. Manual stop clears it; if consent
        // was truly revoked, prepare() blocks any resume attempt.
        // Another VPN took over, or the user revoked permission.
        startGeneration.incrementAndGet()
        control {
            stopFiltering()
            stopSelf()
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        // Never leave a "blocking" notification behind a dead service.
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        cancelStaleNotification(this)
        startGeneration.incrementAndGet()
        control { stopFiltering() }
        super.onDestroy()
    }

    private fun startFiltering(
        preserveSession: Boolean,
        generation: Int,
        blocklist: io.github.ahmedgamalfawzyabdelaziz.agguard.filter.Blocklist,
    ) {
        if (tunInterface != null) return // already running
        if (generation != startGeneration.get()) return // superseded
        try {
            // Domain snapshot is already loaded (requestStart);
            // content rules + stale-list refresh follow async below,
            // after the tunnel is up.
            scheduleListUpdateCheck()
            listUpdateHandler.removeCallbacks(hevHealthCheck)
            listUpdateHandler.postDelayed(hevHealthCheck, HEV_HEALTH_MS)

            // Phase 2 HTTPS inspection. The CA is generated from the UI
            // setup flow (CaManager.ensureCa), never silently here; MITM
            // stays off until the user has installed the CA in the Android
            // user trust store. CaManager reads preferences/files on each
            // gate check, so toggling inspection or regenerating the CA
            // from the UI takes effect without restarting the VPN.
            val caManager = CaManager(applicationContext)
            val caStatus = caManager.status()
            AppLog.log(
                TAG,
                "HTTPS inspection: enabled=${caStatus.inspectionEnabled} " +
                    "caGenerated=${caStatus.generated} " +
                    "caInstalled=${caStatus.installedInTrustStore} " +
                    "active=${caStatus.inspectionActive}",
            )
            underlyingNetwork = findUnderlyingNetwork()
            AppLog.log(TAG, "Network: ${describeNetwork(underlyingNetwork)}; IPv4-only mode")
            registerNetworkCallback()
            val credentials = SocksServer.Credentials.generate()
            val server = SocksServer(
                blocklist = blocklistHolder,
                credentials = credentials,
                protectSocket = { socket -> protect(socket) },
                protectDatagram = { socket -> protect(socket) },
                bindSocketToNetwork = { socket ->
                    underlyingNetwork?.bindSocket(socket)
                },
                bindDatagramToNetwork = { socket ->
                    underlyingNetwork?.bindSocket(socket)
                },
                upstreamDnsServers = { upstreamDnsServers() },
                inspectionActive = { caManager.isInspectionActive() },
                certificateAuthorityProvider = { caManager.loadCertificateAuthority() },
                blockQuic = {
                    io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings
                        .isBlockQuicEnabled(this)
                },
                blockPopups = {
                    io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings
                        .isBlockPopupsEnabled(this)
                },
                loadBypassSnapshot = { loadBypassSnapshot() },
                saveBypassSnapshot = { saveBypassSnapshot(it) },
                onDnsResolversStale = { invalidateCachedDnsServers() },
                limits = deviceLimits(),
            )
            if (generation != startGeneration.get()) {
                runCatching { server.stop() }
                return
            }
            server.start()
            socksServer = server

            val tun = establishTun()
                ?: throw IllegalStateException("VpnService.Builder.establish() returned null")
            tunInterface = tun
            underlyingNetwork?.let { runCatching { setUnderlyingNetworks(arrayOf(it)) } }

            val configFile = writeHevConfig(server.boundPort, credentials)
            val proxy = TProxyService()
            tproxy = proxy
            // Call the native start from a dedicated thread: depending on
            // the hev version it either blocks until quit or spawns its
            // own thread and returns. Either way it must never run on the
            // main thread (v0.1.0 froze the UI that way).
            val tunnelStartedAt = System.currentTimeMillis()
            tproxyThread = Thread({
                var failure: Throwable? = null
                try {
                    proxy.TProxyStartService(configFile.absolutePath, tun.fd)
                    AppLog.log(TAG, "Native tunnel start returned")
                } catch (t: Throwable) {
                    failure = t
                    AppLog.log(TAG, "Native tunnel crashed", t)
                }
                // A return/crash in the first seconds while we still claim
                // to filter means the tunnel is dead: stop cleanly instead
                // of leaving UI/notification claiming protection. (A late
                // return is the normal stop path.)
                // Note: hev start returns normally after spawning its own
                // thread (proven by the emulator gate), so only an actual
                // exception counts as tunnel death.
                if (failure != null && tunInterface != null) {
                    FilterStats.onError("خطأ في محرك النفق")
                    control { stopFiltering(); stopSelf() }
                }
            }, "agguard-hev-tunnel").apply { isDaemon = true; start() }

            // isLockdownEnabled: API 29+; older Android has no public
            // signal, the exclusions screen shows a static note instead.
            val lockdown = android.os.Build.VERSION.SDK_INT >= 29 &&
                runCatching { isLockdownEnabled }.getOrDefault(false)
            if (lockdown) {
                AppLog.log(TAG, "Lockdown (Block connections without VPN) is ON: excluded apps will have no internet")
            }
            FilterStats.onStarted(
                blocklist.blockedCount,
                blocklist.allowedCount,
                preserveSession,
                lockdownEnabled = lockdown,
            )
            AppLog.log(TAG, "Filtering started: ${blocklist.blockedCount} blocked domains, " +
                "${blocklist.allowedCount} exceptions")
        } catch (t: Throwable) {
            AppLog.log(TAG, "Failed to start filtering", t)
            val e = t
            FilterStats.onStopped(error = e.message ?: e.javaClass.simpleName)
            stopFiltering()
            stopSelf()
        }
    }

    /**
     * Tears the tunnel down. With [final] false (split-tunnel restart)
     * the service stays foreground and stats keep their session, so the
     * rebuild that follows is invisible except for a brief reconnect.
     */
    private fun stopFiltering(final: Boolean = true) {
        AppLog.log(TAG, if (final) "Stopping filtering" else "Restarting filtering")
        networkCallback?.let { callback ->
            runCatching {
                getSystemService(ConnectivityManager::class.java)
                    ?.unregisterNetworkCallback(callback)
            }
        }
        networkCallback = null
        activeNetworkToken = null
        networkHandler?.removeCallbacksAndMessages(null)
        networkThread?.quitSafely()
        networkThread = null
        networkHandler = null
        lastUnderlyingSignature = null
        underlyingNetwork = null
        udpSwitchConfirmer.reset()
        invalidateCachedDnsServers()
        // Stop must ALWAYS restore internet promptly (2026-12-19: the
        // toggle appeared dead and traffic stayed blackholed). Give the
        // native stop a bounded wait on its own daemon thread, then
        // close the TUN regardless: closing it removes our routes and
        // the device falls back to the real network even if hev hangs.
        val proxy = tproxy
        tproxy = null
        if (proxy != null) {
            val stopper = Thread({ runCatching { proxy.TProxyStopService() } },
                "agguard-hev-stop").apply { isDaemon = true; start() }
            runCatching { stopper.join(3_000) }
            if (stopper.isAlive) {
                AppLog.log(TAG, "Native tunnel stop timed out; closing TUN anyway")
            }
        }
        tproxyThread = null
        runCatching { tunInterface?.close() }
        tunInterface = null
        runCatching { socksServer?.stop() }
        socksServer = null
        if (final) {
            listUpdateHandler.removeCallbacks(listUpdateCheck)
            listUpdateHandler.removeCallbacks(hevHealthCheck)
            FilterStats.onStopped()
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    /** Pool caps from capability signals (low-RAM/heap/cores). */
    private fun deviceLimits(): DeviceLimits {
        val manager = getSystemService(
            android.app.ActivityManager::class.java,
        )
        return DeviceLimits.forDevice(
            isLowRamDevice = manager?.isLowRamDevice == true,
            memoryClassMb = manager?.memoryClass ?: 0,
            cores = Runtime.getRuntime().availableProcessors(),
        )
    }

    private fun establishTun(): ParcelFileDescriptor? {
        // IPv4-only: no IPv6 address/route/DNS is ever claimed.
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(TUN_MTU)
            .addAddress(TUN_IPV4, 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(FAKE_DNS_V4)
            .setBlocking(false) // hev polls the TUN fd with epoll; a blocking fd stalls its event loop
        // Android treats a VPN as metered by default (target Q+), so
        // Play and other apps deferred downloads on Wi-Fi.
        // setMetered(false) does NOT mean "always unmetered": per the
        // API contract it makes the VPN inherit meteredness from its
        // underlying networks, dynamically. setMetered(true) would
        // lock it metered regardless of the underlying network, so
        // starting on mobile data (or before any network settled)
        // kept Wi-Fi looking metered/hotspot after a switch.
        // setUnderlyingNetworks (builder + callback below) is what
        // the inheritance follows.
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            builder.setMetered(false)
        }
        underlyingNetwork?.let { builder.setUnderlyingNetworks(arrayOf(it)) }
        // Our own outbound sockets and DNS resolution must not enter the TUN.
        // protect() on each socket is the second line of defence.
        try {
            builder.addDisallowedApplication(packageName)
        } catch (e: PackageManager.NameNotFoundException) {
            Log.w(TAG, "Could not exclude own package from VPN", e)
        }
        // Phase 4 split tunneling: user-excluded apps bypass the TUN
        // entirely (no blocking, no inspection). Stale selections for
        // uninstalled apps are pruned inside excludedInstalled().
        val excluded = AppBypass.excludedInstalled(this)
        var applied = 0
        for (pkg in excluded) {
            try {
                builder.addDisallowedApplication(pkg)
                applied++
            } catch (e: PackageManager.NameNotFoundException) {
                Log.w(TAG, "Excluded package vanished: $pkg", e)
            }
        }
        if (applied > 0) {
            AppLog.log(TAG, "Split tunneling: $applied app(s) excluded from filtering")
        }
        return builder.establish()
    }

    /** All current non-VPN internet networks, best or not. */
    private fun candidateNetworks(): List<Network> {
        return try {
            val connectivity = getSystemService(ConnectivityManager::class.java)
                ?: return emptyList()
            connectivity.allNetworks.filter { network ->
                val caps = connectivity.getNetworkCapabilities(network)
                caps != null &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Best of [candidates], or null. Preference: validated
     * + unmetered (Wi-Fi) > validated (mobile) > unmetered > any. Picking
     * "the first" or whichever network last fired a callback bound outbound
     * sockets to the wrong network when Wi-Fi and mobile were both up.
     */
    private fun bestOf(candidates: List<Network>): Network? {
        val connectivity = getSystemService(ConnectivityManager::class.java)
            ?: return null
        fun score(network: Network): Int {
            val caps = connectivity.getNetworkCapabilities(network) ?: return -1
            var value = 0
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) value += 2
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) value += 1
            return value
        }
        return candidates.maxByOrNull { score(it) }
    }

    private fun findUnderlyingNetwork(): Network? =
        bestOf(candidateNetworks())

    /** Human-readable network summary for diagnostics (no SSID/location). */
    private fun describeNetwork(network: Network?): String {
        if (network == null) return "none"
        return try {
            val connectivity = getSystemService(ConnectivityManager::class.java)
            val caps = connectivity?.getNetworkCapabilities(network)
            val type = when {
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "mobile"
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "ethernet"
                else -> "other"
            }
            val validated =
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            val metered =
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
            val dnsCount = connectivity?.getLinkProperties(network)
                ?.dnsServers?.count { it.address.size == 4 } ?: 0
            "type=$type validated=$validated metered=$metered dnsCount=$dnsCount"
        } catch (_: Exception) {
            "unknown"
        }
    }

    /**
     * Tracks underlying-network changes (Wi-Fi <-> mobile data). On any
     * change the best network is re-picked (never blindly the callback's
     * network), outbound binding + underlying networks are updated, and the
     * change is logged. DNS resolvers are read per query in SocksServer, so
     * they follow the switch immediately, and its answer cache is
     * invalidated on every switch; the IPv4-only TUN needs no
     * rebuild on a network switch.
     */
    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return
        val thread = android.os.HandlerThread("agguard-network").apply {
            isDaemon = true
            start()
        }
        val handler = Handler(thread.looper)
        networkThread = thread
        networkHandler = handler
        val token = Any()
        activeNetworkToken = token
        val callback = object : ConnectivityManager.NetworkCallback() {
            // Real topology events refresh immediately on the
            // network thread; capability chatter coalesces.
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onLinkPropertiesChanged(
                network: Network,
                properties: android.net.LinkProperties,
            ) = refresh(dnsMayHaveChanged = true)

            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities,
            ) {
                // A relevant change on the CURRENT underlying
                // network (validation/meteredness flip) applies at
                // once; everything else coalesces into one refresh
                // per burst window instead of an IPC rescan each.
                val relevant = network == underlyingNetwork &&
                    signatureOf(capabilities) != lastUnderlyingSignature
                if (relevant) {
                    refresh()
                } else if (!handler.hasCallbacks(coalescedRefresh)) {
                    // Arm once per burst, never re-arm: capability
                    // chatter arriving faster than the window (link
                    // bandwidth estimates do) must not postpone the
                    // refresh forever and delay a real switch.
                    handler.postDelayed(coalescedRefresh, COALESCE_MS)
                }
            }

            private val coalescedRefresh = Runnable { refresh() }

            private fun refresh(dnsMayHaveChanged: Boolean = false) {
                if (activeNetworkToken !== token) return
                val previous = underlyingNetwork
                val candidates = candidateNetworks()
                val best = bestOf(candidates)
                val changed = best != previous
                val signature = best?.let { network ->
                    runCatching {
                        connectivity.getNetworkCapabilities(network)
                    }.getOrNull()?.let { signatureOf(it) }
                }
                if (!changed && !dnsMayHaveChanged &&
                    signature == lastUnderlyingSignature
                ) {
                    // Nothing relevant moved: no underlying-network
                    // IPC, no UDP/DNS invalidation.
                    return
                }
                lastUnderlyingSignature = signature
                if (changed) {
                    underlyingNetwork = best
                    AppLog.log(
                        TAG,
                        "Network changed: ${describeNetwork(best)}; IPv4-only mode",
                    )
                }
                // UDP upstreams are connected+bound to the old
                // network and cannot migrate, but a preference flap
                // (weak Wi-Fi momentarily losing validation, then
                // returning) is not a switch: closing every session
                // there freezes a live call/game for nothing. The
                // confirmer closes at once when the old network is
                // truly gone, and after a short confirmation window
                // when preference stays away; a flap back cancels.
                // New flows bind to the new network immediately
                // either way, and eviction still protects capacity
                // during the window, so saturation cannot return
                // through this delay.
                udpSwitchConfirmer.onRefresh(
                    previous = previous,
                    best = best,
                    candidates = candidates.toSet(),
                )
                if (changed || dnsMayHaveChanged) {
                    // Resolver list AND cached answers belong to the
                    // old network; drop both so lookups on the new
                    // network are neither stale nor slowed.
                    invalidateCachedDnsServers()
                    socksServer?.invalidateDnsCache()
                }
                // Re-assert when the network or its relevant
                // signature changed (meteredness can flip without
                // the Network object changing, and the VPN
                // capabilities must follow). Null means "follow the
                // system default network".
                if (tunInterface != null) {
                    runCatching {
                        setUnderlyingNetworks(
                            if (best != null) arrayOf(best) else null,
                        )
                    }
                }
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            connectivity.registerNetworkCallback(request, callback, handler)
        }.onSuccess { networkCallback = callback }
            .onFailure {
                thread.quitSafely()
                if (activeNetworkToken === token) {
                    activeNetworkToken = null
                }
                if (networkThread === thread) {
                    networkThread = null
                    networkHandler = null
                }
            }
    }

    /** Relevant capability signature: validation, meteredness, transport. */
    private fun signatureOf(caps: NetworkCapabilities): Int {
        var value = 0
        if (caps.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_VALIDATED,
            )
        ) value = value or 1
        if (caps.hasCapability(
                NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
            )
        ) value = value or 2
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            value = value or 4
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            value = value or 8
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            value = value or 16
        }
        return value
    }

    private fun writeHevConfig(
        socksPort: Int,
        credentials: SocksServer.Credentials,
    ): File {
        // Config lives in app-private storage: it contains the per-session
        // SOCKS password, so it must never go to shared storage.
        val config = """
            tunnel:
              name: tun0
              mtu: $TUN_MTU
              ipv4: $TUN_IPV4
            socks5:
              port: $socksPort
              address: 127.0.0.1
              udp: 'udp'
              username: '${credentials.username}'
              password: '${credentials.password}'
            misc:
              task-stack-size: 65536
              tcp-buffer-size: 65536
              connect-timeout: 5000
              tcp-read-write-timeout: 3600000
              udp-read-write-timeout: 600000
              log-file: '${AppLog.hevLogPath() ?: "stderr"}'
              log-level: warn
        """.trimIndent()
        runCatching { File(filesDir, "hev.log").writeText("") }
        val file = File(filesDir, "hev-socks5-tunnel.yml")
        file.writeText(config)
        return file
    }

    /**
     * Resolvers for allowed DNS queries, evaluated per query: only the
     * current underlying network's own IPv4 DNS servers (respects the
     * user's network; public fallback is a last resort in SocksServer).
     * A stale resolver after a Wi-Fi <->
     * mobile switch blackholed all DNS in v0.2.6; fallbacks + cache
     * invalidation on every network change fix that without per-query IPC.
     */
    private fun upstreamDnsServers(): List<InetAddress> {
        cachedDnsServers?.let { return it }
        val generation = dnsServersGeneration.get()
        val servers = ArrayList<InetAddress>()
        try {
            val connectivity = getSystemService(ConnectivityManager::class.java)
            val network = underlyingNetwork ?: findUnderlyingNetwork()
            val properties = network?.let { connectivity?.getLinkProperties(it) }
            properties?.dnsServers
                ?.filter { it.address.size == 4 }
                ?.let { servers += it }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read system DNS servers", e)
        }
        // Public fallbacks are SocksServer's last resort only, never
        // raced in parallel with the network resolver on every query.
        // Store only if no switch invalidated the cache while the
        // link properties were being read; the caller still gets
        // this list, and its generation retry refetches fresh ones.
        val distinct = servers.distinctBy { it.hostAddress }
        synchronized(dnsServersLock) {
            if (generation == dnsServersGeneration.get()) {
                cachedDnsServers = distinct
            }
        }
        return distinct
    }

    /** Hashed inspection-bypass entries (no hostnames stored). */
    private fun loadBypassSnapshot(): Map<String, Long> {
        val raw = getSharedPreferences(BYPASS_PREFS, Context.MODE_PRIVATE)
            .getString("entries", "") ?: ""
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split(' ')
            val expiry = parts.getOrNull(1)?.toLongOrNull()
            if (parts.size == 2 && expiry != null) parts[0] to expiry else null
        }.toMap()
    }

    private fun saveBypassSnapshot(entries: Map<String, Long>) {
        val raw = entries.entries.joinToString("\n") { "${it.key} ${it.value}" }
        getSharedPreferences(BYPASS_PREFS, Context.MODE_PRIVATE)
            .edit().putString("entries", raw).apply()
    }

    private fun startForegroundWithNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.vpn_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText(getString(R.string.vpn_notification_text))
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "AdBlockVpnService"
        private const val BYPASS_PREFS = "agguard_bypass"
        private const val HEV_HEALTH_MS = 5L * 60 * 1000
        // Capability-chatter coalescing window (see network callback).
        private const val COALESCE_MS = 200L
        private const val CHANNEL_ID = "vpn_filtering"
        private const val NOTIFICATION_ID = 1001
        // 198.18.0.0/15 is the RFC 2544 benchmarking range: not routed on the
        // public internet, so using it for the TUN / fake DNS cannot collide
        // with a real destination the user wants to reach.
        private const val TUN_IPV4 = "198.18.0.1"
        private const val FAKE_DNS_V4 = "198.18.0.2"
        // 1280, not 1500: carrier/PPPoE paths with broken PMTU blackhole
        // full-size TLS packets at MTU 1500 (pages hang, sync fails).
        // 1280 is the safe floor every IPv4 path carries unfragmented.
        private const val TUN_MTU = 1280

        const val ACTION_START = "io.github.ahmedgamalfawzyabdelaziz.agguard.action.START_VPN"
        const val ACTION_STOP = "io.github.ahmedgamalfawzyabdelaziz.agguard.action.STOP_VPN"
        const val ACTION_RESTART = "io.github.ahmedgamalfawzyabdelaziz.agguard.action.RESTART_VPN"

        fun start(context: Context) {
            val intent = Intent(context, AdBlockVpnService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        /** Rebuilds the tunnel in place (split-tunnel change applied). */
        fun restart(context: Context) {
            val intent = Intent(context, AdBlockVpnService::class.java)
                .setAction(ACTION_RESTART)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, AdBlockVpnService::class.java).setAction(ACTION_STOP)
            // Foreground-service start: allowed from the background
            // (schedule alarm) where startService would throw.
            context.startForegroundService(intent)
        }

        /**
         * Removes the filtering notification when the service is not
         * actually running. HyperOS kept showing "يحجب الآن" for over an
         * hour after the process was killed (2026-12-14); the
         * notification must never claim blocking while stopped.
         */
        fun cancelStaleNotification(context: Context) {
            runCatching {
                context.getSystemService(NotificationManager::class.java)
                    ?.cancel(NOTIFICATION_ID)
            }
        }
    }
}

/**
 * Decides when a preferred-network change is a real switch worth
 * closing UDP sessions for, versus a momentary flap. Pure state
 * machine (networks are opaque identities) so it is unit-testable
 * without Android: the service supplies scheduling and the close.
 *
 * Rules:
 * - Old network no longer a candidate at all: real loss, close now.
 * - Preference moves away but the old network is still present:
 *   wait [CONFIRM_MS]; if preference returns to it first (flap),
 *   cancel and keep every session; if it stays away, close.
 * - The old network vanishing during the wait closes at once.
 * - Further moves during the wait keep the original deadline, so
 *   sessions bound to any pre-switch network still get closed.
 */
internal class UdpSwitchConfirmer(
    private val schedule: (delayMs: Long, task: () -> Unit) -> Unit,
    private val cancelScheduled: () -> Unit,
    private val closeStale: () -> Unit,
    private val currentBest: () -> Any?,
) {
    private var pendingFrom: Any? = null

    @Synchronized
    fun onRefresh(previous: Any?, best: Any?, candidates: Set<Any>) {
        val pending = pendingFrom
        when {
            // Old network truly gone (now, or during the wait):
            // its sessions can never work again.
            pending != null && pending !in candidates -> confirmNow()
            previous != null && best != previous &&
                previous !in candidates -> confirmNow()
            // Flap back to the network sessions are bound to.
            pending != null && best == pending -> reset()
            // Preference moved away, old network still present:
            // start (or keep) the confirmation window.
            previous != null && best != previous && pending == null -> {
                pendingFrom = previous
                schedule(CONFIRM_MS) {
                    synchronized(this@UdpSwitchConfirmer) {
                        val from = pendingFrom
                        pendingFrom = null
                        if (from != null && currentBest() != from) {
                            closeStale()
                        }
                    }
                }
            }
        }
    }

    private fun confirmNow() {
        reset()
        closeStale()
    }

    @Synchronized
    fun reset() {
        pendingFrom = null
        cancelScheduled()
    }

    companion object {
        // Long enough for a weak-Wi-Fi validation flap to return,
        // short enough that a real switch frees stale sessions
        // before they can starve new flows (eviction covers the
        // window at capacity).
        const val CONFIRM_MS = 4_000L
    }
}
