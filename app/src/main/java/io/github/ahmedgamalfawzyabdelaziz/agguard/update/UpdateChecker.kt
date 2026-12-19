package io.github.ahmedgamalfawzyabdelaziz.agguard.update

import android.content.Context
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground-only automatic update detection.
 *
 * Checks whenever the app is open/foregrounded on any page (open,
 * resume, tab entry), throttled to one small request per
 * [INTERVAL_MS] so rapid tab switching cannot spam the network.
 * Never checks or notifies in the background: no service-side check,
 * no notification — only the in-app badge/banner while browsing.
 * Battery cost is negligible: the app is already awake and on screen.
 */
object UpdateChecker {
    const val INTERVAL_MS = 15L * 60 * 1000
    private const val PREFS = "agguard_update"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_AVAILABLE = "available_version"
    private val checking = AtomicBoolean(false)

    /** Pure timing decision, unit-tested. */
    fun isDue(lastCheckMs: Long, nowMs: Long): Boolean =
        lastCheckMs <= 0L || nowMs - lastCheckMs >= INTERVAL_MS

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun currentVersion(context: Context): String =
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "0"

    /** Cached newer version from the last check, or null. No network. */
    fun cachedAvailable(context: Context): String? {
        val version = prefs(context).getString(KEY_AVAILABLE, null) ?: return null
        return version.takeIf {
            AppUpdater.compareVersions(it, currentVersion(context)) > 0
        }
    }

    /** Records a check result (manual or automatic) for badge/page. */
    fun recordResult(context: Context, info: UpdateInfo?) {
        prefs(context).edit()
            .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
            .putString(KEY_AVAILABLE, info?.version)
            .apply()
    }

    /**
     * Blocking; call off the main thread. Returns the available newer
     * version or null. Does nothing (returns the cache) when the toggle
     * is off or the last check was under the throttle interval ago.
     */
    fun maybeCheck(context: Context): String? {
        val appContext = context.applicationContext
        if (!AppSettings.isAutoUpdateCheckEnabled(appContext)) {
            return cachedAvailable(appContext)
        }
        if (!isDue(prefs(appContext).getLong(KEY_LAST_CHECK, 0L),
                System.currentTimeMillis())) {
            return cachedAvailable(appContext)
        }
        if (!checking.compareAndSet(false, true)) {
            return cachedAvailable(appContext)
        }
        try {
            val info = runCatching {
                AppUpdater.check(currentVersion(appContext))
            }.onFailure {
                AppLog.log("UpdateChecker", "Auto check failed: ${it.javaClass.simpleName}")
            }.getOrNull()
            // A failed check still stamps the time: retrying on every
            // open would turn a dead network into repeated requests.
            // The next foreground slot retries.
            recordResult(appContext, info)
            return info?.version
        } finally {
            checking.set(false)
        }
    }


}
