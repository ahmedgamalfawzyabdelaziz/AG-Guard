package io.github.ahmedgamalfawzyabdelaziz.agguard.update

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import io.github.ahmedgamalfawzyabdelaziz.agguard.MainActivity
import io.github.ahmedgamalfawzyabdelaziz.agguard.R
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight automatic update detection.
 *
 * Battery contract: at most one small HTTPS request per 24 hours, and
 * only piggybacked on moments the app is already awake — UI open/resume,
 * or the VPN service's existing deferred list-staleness check (a plain
 * Handler delay, no wakelock: if the device sleeps past the deadline the
 * check simply runs on next wake). No polling, no WorkManager, no alarm.
 * One request a day is negligible next to the filter-list updates the
 * app already performs.
 *
 * The last result is cached so the Settings badge and the update page
 * can show "update available" instantly without another request.
 */
object UpdateChecker {
    const val INTERVAL_MS = 24L * 60 * 60 * 1000
    private const val PREFS = "agguard_update"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_AVAILABLE = "available_version"
    private const val KEY_NOTIFIED = "notified_version"
    private const val CHANNEL_ID = "app_updates"
    private const val NOTIFICATION_ID = 1002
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
        if (info != null) notifyIfNew(context, info.version)
    }

    /**
     * Blocking; call off the main thread. Returns the available newer
     * version or null. Does nothing (returns the cache) when the toggle
     * is off or the last check was under 24h ago.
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
            // The next daily slot retries.
            recordResult(appContext, info)
            return info?.version
        } finally {
            checking.set(false)
        }
    }

    /**
     * Fire-and-forget on a short-lived daemon thread. NEVER run the
     * network check on the VPN control executor: that single thread
     * also runs start/stop, and a check hanging on a dead network
     * (15s connect + 60s read, DNS unbounded) queued the user's stop
     * tap behind it, so protection would not turn off (2026-12-19).
     */
    fun maybeCheckAsync(context: Context) {
        val appContext = context.applicationContext
        Thread({ maybeCheck(appContext) }, "agguard-update-check")
            .apply { isDaemon = true; start() }
    }

    /** One notification per new version, never repeated for the same one. */
    private fun notifyIfNew(context: Context, version: String) {
        val prefs = prefs(context)
        if (prefs.getString(KEY_NOTIFIED, null) == version) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.update_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        }
        val openApp = PendingIntent.getActivity(
            context, 1,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification: Notification = Notification.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.update_notification_title))
            .setContentText(
                context.getString(R.string.update_notification_text, version),
            )
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
            .onSuccess {
                prefs.edit().putString(KEY_NOTIFIED, version).apply()
            }
    }
}
