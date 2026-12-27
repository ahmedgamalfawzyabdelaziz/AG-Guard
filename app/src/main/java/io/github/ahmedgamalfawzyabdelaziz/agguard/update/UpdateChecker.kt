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
    private const val KEY_PENDING_INSTALL_TO = "pending_install_to"
    private const val KEY_PENDING_INSTALL_FROM = "pending_install_from"
    private const val KEY_PENDING_INSTALL_VARIANT =
        "pending_install_variant"
    private const val KEY_PENDING_INSTALL_AT = "pending_install_at"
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

    /**
     * Records a check result (manual or automatic) for badge/page.
     * A stored failure is cleared only when this result makes it
     * obsolete (see [failureClearedByCheck]); re-finding the very
     * version whose install failed keeps the failure visible.
     * "Latest" also drops any stale pending-install record.
     */
    fun recordResult(context: Context, info: UpdateInfo?) {
        val prefs = prefs(context)
        val editor = prefs.edit()
            .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
            .putString(KEY_AVAILABLE, info?.version)
        if (failureClearedByCheck(
                prefs.getString(KEY_LAST_FAILURE_TO, null),
                info?.version,
            )
        ) {
            clearFailure(editor)
        }
        if (info == null) clearPendingInstall(editor)
        editor.apply()
    }

    private fun clearFailure(
        editor: android.content.SharedPreferences.Editor,
    ) {
        editor.remove(KEY_LAST_FAILURE)
            .remove(KEY_LAST_FAILURE_STAGE)
            .remove(KEY_LAST_FAILURE_FROM)
            .remove(KEY_LAST_FAILURE_TO)
            .remove(KEY_LAST_FAILURE_AT)
            .remove(KEY_LAST_FAILURE_VARIANT)
            .remove(KEY_LAST_FAILURE_HTTP)
            .remove(KEY_LAST_FAILURE_CAN_INSTALL)
            .remove(KEY_LAST_FAILURE_API)
    }

    private fun clearPendingInstall(
        editor: android.content.SharedPreferences.Editor,
    ) {
        editor.remove(KEY_PENDING_INSTALL_TO)
            .remove(KEY_PENDING_INSTALL_FROM)
            .remove(KEY_PENDING_INSTALL_VARIANT)
            .remove(KEY_PENDING_INSTALL_AT)
    }

    /** Clears the stored failure (a new attempt supersedes it). */
    fun clearFailure(context: Context) {
        val editor = prefs(context).edit()
        clearFailure(editor)
        editor.commit()
    }

    /** The stored failure, restored across navigation/process death. */
    fun persistedFailure(context: Context): UpdateFailure? =
        parseUpdateFailure(prefs(context).getString(KEY_LAST_FAILURE, null))

    /** Target version of the stored failure, if any. */
    fun persistedFailureTo(context: Context): String? =
        prefs(context).getString(KEY_LAST_FAILURE_TO, null)

    /** Target version of an unresolved installer attempt, if any. */
    fun pendingInstallTo(context: Context): String? =
        prefs(context).getString(KEY_PENDING_INSTALL_TO, null)

    /** Variant of an unresolved installer attempt (diagnostics). */
    fun pendingInstallVariant(context: Context): String =
        prefs(context).getString(KEY_PENDING_INSTALL_VARIANT, "") ?: ""

    /** Variant of the stored failure (diagnostics). */
    fun persistedFailureVariant(context: Context): String =
        prefs(context).getString(KEY_LAST_FAILURE_VARIANT, "") ?: ""

    /**
     * The stored failure as a current problem for the update
     * page, or null when it is only an old transient check
     * failure (see [shouldDisplayStoredFailure]). The stored
     * record itself is kept for diagnostics either way.
     */
    fun displayedFailure(context: Context): UpdateFailure? {
        val prefs = prefs(context)
        val failure =
            parseUpdateFailure(prefs.getString(KEY_LAST_FAILURE, null))
        return failure.takeIf {
            shouldDisplayStoredFailure(
                it,
                prefs.getString(KEY_LAST_FAILURE_STAGE, null),
                prefs.getLong(KEY_LAST_FAILURE_AT, 0L),
                System.currentTimeMillis(),
            )
        }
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
        // A transient check failure never overwrites a stored
        // install failure: that failure (and its send-log
        // button) is what the user still has to act on, and
        // erasing it would re-arm auto-launch over a refusal.
        // The check failure is still logged below.
        if (!failureOverwriteAllowed(
                persistedFailure(appContext), stage,
            )
        ) {
            AppLog.log(
                "Update",
                "failed stage=$stage reason=${failure.name} " +
                    "http=$httpCode from=$from " +
                    "to=${toVersion ?: "-"} " +
                    "variant=${variant.ifBlank { "-" }} " +
                    "canInstall=${AppUpdater.canInstall(appContext)} " +
                    "api=${Build.VERSION.SDK_INT} " +
                    "keptStoredInstallFailure=true",
            )
            return
        }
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
            // commit, not apply: the failure must survive the
            // process dying right after it happens.
            .commit()
        AppLog.log(
            "Update",
            "failed stage=$stage reason=${failure.name} http=$httpCode " +
                "from=$from to=${toVersion ?: "-"} variant=${variant.ifBlank { "-" }} " +
                "canInstall=${AppUpdater.canInstall(appContext)} " +
                "api=${Build.VERSION.SDK_INT}",
        )
    }

    /**
     * Records an installer attempt BEFORE launching it. The result
     * is not observable through ACTION_VIEW, so the attempt is
     * persisted (commit: the process may be replaced or killed
     * while the installer runs) and judged by
     * [resolvePendingInstall] when the user returns. A new attempt
     * supersedes any stored failure.
     */
    fun recordInstallAttempt(
        context: Context,
        toVersion: String,
        variant: String,
    ) {
        val appContext = context.applicationContext
        val from = currentVersion(appContext)
        val editor = prefs(appContext).edit()
            .putString(KEY_PENDING_INSTALL_TO, toVersion)
            .putString(KEY_PENDING_INSTALL_FROM, from)
            .putString(KEY_PENDING_INSTALL_VARIANT, variant)
            .putLong(KEY_PENDING_INSTALL_AT, System.currentTimeMillis())
        clearFailure(editor)
        editor.commit()
        AppLog.log(
            "Update",
            "install attempt from=$from " +
                "to=$toVersion variant=${variant.ifBlank { "-" }} " +
                "canInstall=${AppUpdater.canInstall(appContext)} " +
                "api=${Build.VERSION.SDK_INT}",
        )
    }

    /** Drops the pending attempt (the installer never launched). */
    fun clearPendingInstall(context: Context) {
        val editor = prefs(context).edit()
        clearPendingInstall(editor)
        editor.commit()
    }

    /**
     * Judges a recorded installer attempt against the version now
     * installed. Success clears the attempt and any stored
     * failure; still being on an older version records an
     * INSTALL_NOT_COMPLETED failure (once — the attempt is
     * cleared, so returning again does not re-record it) that the
     * update page restores until a new attempt or success. Also
     * clears a stored not-completed failure whose target has
     * since been reached some other way (e.g. manual install).
     */
    fun resolvePendingInstall(context: Context): InstallOutcome {
        val appContext = context.applicationContext
        val prefs = prefs(appContext)
        val current = currentVersion(appContext)
        val pendingTo = prefs.getString(KEY_PENDING_INSTALL_TO, null)
        when (val outcome = installOutcome(pendingTo, current)) {
            InstallOutcome.SUCCEEDED -> {
                val editor = prefs.edit()
                clearPendingInstall(editor)
                clearFailure(editor)
                editor.commit()
                AppLog.log(
                    "Update",
                    "install succeeded to=${pendingTo ?: "-"} " +
                        "current=$current",
                )
                return outcome
            }
            InstallOutcome.NOT_COMPLETED -> {
                val variant =
                    prefs.getString(KEY_PENDING_INSTALL_VARIANT, "") ?: ""
                clearPendingInstall(appContext)
                recordFailure(
                    appContext, "install",
                    UpdateFailure.INSTALL_NOT_COMPLETED,
                    toVersion = pendingTo,
                    variant = variant,
                )
                return outcome
            }
            InstallOutcome.NONE -> Unit
        }
        if (persistedFailure(appContext) ==
            UpdateFailure.INSTALL_NOT_COMPLETED &&
            installOutcome(persistedFailureTo(appContext), current) ==
            InstallOutcome.SUCCEEDED
        ) {
            clearFailure(appContext)
            return InstallOutcome.SUCCEEDED
        }
        return InstallOutcome.NONE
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
