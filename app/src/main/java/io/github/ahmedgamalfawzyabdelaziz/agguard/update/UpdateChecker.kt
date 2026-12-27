package io.github.ahmedgamalfawzyabdelaziz.agguard.update

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import io.github.ahmedgamalfawzyabdelaziz.agguard.MainActivity
import io.github.ahmedgamalfawzyabdelaziz.agguard.R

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
 * In the background it stays silent, with one exception: if the
 * installed version is 2+ releases behind the latest, a single
 * notification per latest version is shown (never repeated).
 * Battery cost is negligible: the app is already awake and on screen.
 */
object UpdateChecker {
    const val INTERVAL_MS = 15L * 60 * 1000
    private const val PREFS = "agguard_update"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_AVAILABLE = "available_version"
    private const val KEY_NOTIFIED = "notified_version"
    const val KEY_LAST_FAILURE = "last_failure"
    const val KEY_LAST_FAILURE_STAGE = "last_failure_stage"
    const val KEY_LAST_FAILURE_FROM = "last_failure_from"
    const val KEY_LAST_FAILURE_TO = "last_failure_to"
    const val KEY_LAST_FAILURE_AT = "last_failure_at"
    const val KEY_LAST_FAILURE_VARIANT = "last_failure_variant"
    const val KEY_LAST_FAILURE_HTTP = "last_failure_http"
    const val KEY_LAST_FAILURE_CAN_INSTALL = "last_failure_can_install"
    const val KEY_LAST_FAILURE_API = "last_failure_api"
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
    }

    /**
     * Records one update failure for diagnostics: aggregate fields
     * only (stage, reason code, HTTP code, from/to version, variant,
     * install-permission state, Android API) — never URLs, hosts,
     * or anything personal. Also one AppLog line with the same.
     */
    fun recordFailure(
        context: Context,
        stage: String,
        failure: UpdateFailure,
        toVersion: String? = null,
        variant: String = "",
        httpCode: Int = 0,
    ) {
        val appContext = context.applicationContext
        val from = currentVersion(appContext)
        prefs(appContext).edit()
            .putString(KEY_LAST_FAILURE, failure.name)
            .putString(KEY_LAST_FAILURE_STAGE, stage)
            .putString(KEY_LAST_FAILURE_FROM, from)
            .putString(KEY_LAST_FAILURE_TO, toVersion)
            .putLong(KEY_LAST_FAILURE_AT, System.currentTimeMillis())
            .putString(KEY_LAST_FAILURE_VARIANT, variant)
            .putInt(KEY_LAST_FAILURE_HTTP, httpCode)
            .putBoolean(
                KEY_LAST_FAILURE_CAN_INSTALL,
                AppUpdater.canInstall(appContext),
            )
            .putInt(KEY_LAST_FAILURE_API, Build.VERSION.SDK_INT)
            .apply()
        AppLog.log(
            "Update",
            "failed stage=$stage reason=${failure.name} http=$httpCode " +
                "from=$from to=${toVersion ?: "-"} variant=${variant.ifBlank { "-" }} " +
                "canInstall=${AppUpdater.canInstall(appContext)} " +
                "api=${Build.VERSION.SDK_INT}",
        )
    }

    /** Logs an installer launch attempt (result is not observable
     *  through ACTION_VIEW; the attempt itself is what diagnostics
     *  can honestly record). */
    fun recordInstallAttempt(context: Context, info: UpdateInfo?) {
        val appContext = context.applicationContext
        AppLog.log(
            "Update",
            "install attempt from=${currentVersion(appContext)} " +
                "to=${info?.version ?: "-"} variant=${info?.variant?.ifBlank { "-" } ?: "-"} " +
                "canInstall=${AppUpdater.canInstall(appContext)} " +
                "api=${Build.VERSION.SDK_INT}",
        )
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
            val result = AppUpdater.checkResult(currentVersion(appContext))
            val info = (result as? AppUpdater.CheckResult.Available)?.info
            if (result is AppUpdater.CheckResult.Failed) {
                // Stamp the attempt (throttle) and record the reason,
                // but never erase a previously known available update:
                // a dead network must not hide the banner/button.
                prefs(appContext).edit()
                    .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                    .apply()
                recordFailure(
                    appContext, "check", result.failure,
                    httpCode = result.httpCode,
                )
                return cachedAvailable(appContext)
            }
            recordResult(appContext, info)
            if (info != null &&
                AppUpdater.releasesBehind(currentVersion(appContext)) >= 2
            ) {
                notifyIfNew(appContext, info.version)
            }
            return info?.version
        } finally {
            checking.set(false)
        }
    }



    /**
     * Fire-and-forget background entry (service deferred check).
     * Silent unless 2+ releases behind; never on the VPN control
     * executor, whose single thread also runs start/stop.
     */
    fun maybeCheckAsync(context: Context) {
        val appContext = context.applicationContext
        Thread({ maybeCheck(appContext) }, "agguard-update-check")
            .apply { isDaemon = true; start() }
    }

    /** One notification per latest version, never repeated. */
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
                .addFlags(
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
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
            .onSuccess { prefs.edit().putString(KEY_NOTIFIED, version).apply() }
    }
}
