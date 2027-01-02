package io.github.ahmedgamalfawzyabdelaziz.agguard

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.net.VpnService
import android.os.Build
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AdBlockVpnService
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterSchedule
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AgGuardApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        FilterStats.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            AppLog.log("Crash", "Uncaught exception on ${thread.name}", error)
            previous?.uncaughtException(thread, error)
        }
        AppLog.log("App", "Process started")
        logPreviousExitReasons()
        resumeFilteringIfWasOn()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Shed rebuildable caches only (app icons, DNS answers);
        // blocking snapshots stay exactly as they are.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            io.github.ahmedgamalfawzyabdelaziz.agguard.ui
                .clearAppIconCache()
            io.github.ahmedgamalfawzyabdelaziz.agguard.socks.SocksServer
                .trimActiveCaches()
        }
        // Memory-pressure clue for the next diagnostics file: if the
        // process dies right after a severe trim, that is the story.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            AppLog.log("App", "onTrimMemory level=$level (critical)")
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        AppLog.log("App", "onLowMemory")
    }

    /**
     * Survival: if filtering was on when the process died (Xiaomi
     * background kill, memory pressure, crash), resume it as soon as the
     * process exists again — user opening the app, START_STICKY restart,
     * or boot all funnel here / into the service. A manual stop clears
     * the desired-state flag, so this never resurrects filtering the
     * user turned off. If VPN consent is gone we cannot resume; clear
     * any stale "blocking" notification so UI/notification never lie.
     */
    private fun resumeFilteringIfWasOn() {
        // An enabled schedule is the authority: it starts inside its
        // window and clears desired state outside it.
        if (FilterSchedule.load(this).enabled) {
            FilterSchedule.apply(this)
            if (!FilterSchedule.isActiveAt(
                    FilterSchedule.load(this), java.time.LocalDateTime.now(),
                )
            ) {
                AdBlockVpnService.cancelStaleNotification(this)
            }
            return
        }
        if (!AppSettings.wasFilteringOn(this)) {
            AdBlockVpnService.cancelStaleNotification(this)
            return
        }
        if (FilterStats.state.value.running) return
        if (VpnService.prepare(this) != null) {
            AppLog.log("App", "Filtering was on but VPN consent missing; cannot resume")
            AdBlockVpnService.cancelStaleNotification(this)
            return
        }
        AppLog.log("App", "Filtering was on before process death; auto-resuming")
        runCatching { AdBlockVpnService.start(this) }
            .onFailure {
                // FGS-from-background can be refused depending on how the
                // process was started; the UI-open path retries.
                AppLog.log("App", "Auto-resume refused: ${it.javaClass.simpleName}")
            }
    }

    /** Why did the previous process die? (API 30+ historical exit reasons) */
    private fun logPreviousExitReasons() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val manager = getSystemService(ActivityManager::class.java) ?: return
            val reasons = manager.getHistoricalProcessExitReasons(packageName, 0, 3)
            val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
            for (info in reasons) {
                AppLog.log(
                    "App",
                    "Previous exit ${format.format(Date(info.timestamp))}: " +
                        "reason=${info.reason} status=${info.status} " +
                        "importance=${info.importance} " +
                        "description=${info.description ?: "-"}",
                )
            }
        }
    }
}
