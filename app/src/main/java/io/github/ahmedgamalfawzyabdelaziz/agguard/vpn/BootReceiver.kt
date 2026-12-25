package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings
import java.time.LocalDateTime

/**
 * Auto-start filtering after reboot.
 *
 * Semantics (user decision 2026-12-15): when the "start on boot"
 * toggle is ON (default), filtering starts on EVERY boot — even if
 * it was off / manually stopped before shutdown. Only turning the
 * toggle off disables boot start. Auto-resume after process death
 * during a session is separate and unchanged.
 *
 * Android 12+ foreground-service-from-background restrictions exempt
 * apps responding to BOOT_COMPLETED, so startForegroundService from
 * here is allowed; the service calls startForeground promptly in
 * onStartCommand as required. The OEM QUICKBOOT_POWERON variant is
 * only a best-effort extra attempt, not an official guarantee like
 * BOOT_COMPLETED — Android Always-on VPN is the real guarantee. The
 * HTC variant is deliberately not handled: any app can spoof it and
 * start filtering against the user's manual stop.
 *
 * If VPN consent was revoked meanwhile, VpnService.prepare returns an
 * intent we cannot show from a receiver; we log and skip — the user
 * re-grants consent next time they open the app. For a system-level
 * guarantee, Settings also guides the user to Android Always-on VPN.
 *
 * Start failure (e.g. FGS restriction race right after boot on some
 * OEM builds) is retried exactly once after a short delay, bounded.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        AppLog.init(context)
        // Clock/timezone changed: the armed boundary is stale; re-apply
        // the schedule (which re-arms) instead of trusting the old alarm.
        if (action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED
        ) {
            if (FilterSchedule.load(context).enabled) {
                AppLog.log(TAG, "Clock changed ($action): re-applying schedule")
                FilterSchedule.apply(context)
            }
            return
        }
        if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // App updated: process was killed for the install and nothing
            // restarts it. Resume only if filtering was desired before
            // the update (manual stop clears that flag); the start-on-
            // boot toggle governs reboot, not updates.
            val schedule = FilterSchedule.load(context)
            if (schedule.enabled) {
                FilterSchedule.arm(context)
                if (!FilterSchedule.isActiveAt(schedule, LocalDateTime.now())) {
                    AppLog.log(TAG, "Update: schedule window inactive, not resuming")
                    return
                }
            }
            val wasOn = AppSettings.wasFilteringOn(context)
            val consentGranted = VpnService.prepare(context) == null
            if (!shouldResumeAfterUpdate(wasOn, consentGranted)) {
                AppLog.log(TAG, "Update: skipping resume (wasOn=$wasOn consentGranted=$consentGranted)")
                return
            }
            AppLog.log(TAG, "Update: resuming filtering that was on before install")
            if (tryStart(context)) return
            retryOnce(context)
            return
        }
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != ACTION_QUICKBOOT
        ) return
        // An enabled schedule overrides start-on-boot: filtering starts
        // only inside the window, and the next boundary is armed either
        // way (alarms do not survive reboot).
        val schedule = FilterSchedule.load(context)
        if (schedule.enabled) {
            val desired = FilterSchedule.isActiveAt(schedule, LocalDateTime.now())
            FilterSchedule.arm(context)
            if (!desired) {
                AppSettings.setFilteringWasOn(context, false)
                AppLog.log(TAG, "Boot: schedule window inactive, not starting")
                return
            }
            if (VpnService.prepare(context) != null) {
                AppLog.log(TAG, "Boot: schedule active but VPN consent missing")
                return
            }
            AppLog.log(TAG, "Boot: schedule window active, starting filtering")
            if (tryStart(context)) return
            retryOnce(context)
            return
        }
        val toggleOn = AppSettings.isStartOnBootEnabled(context)
        val consentGranted = VpnService.prepare(context) == null
        if (!shouldStartOnBoot(toggleOn, consentGranted)) {
            AppLog.log(
                TAG,
                "Boot: skipping auto-start " +
                    "(toggleOn=$toggleOn consentGranted=$consentGranted)",
            )
            return
        }
        AppLog.log(TAG, "Boot ($action): auto-starting filtering (always-on-boot)")
        if (tryStart(context)) return
        retryOnce(context)
    }

    private fun retryOnce(context: Context) {
        // One bounded retry: goAsync keeps the process alive briefly.
        val pending = goAsync()
        Thread {
            try {
                Thread.sleep(RETRY_DELAY_MS)
                if (tryStart(context)) {
                    AppLog.log(TAG, "Boot auto-start succeeded on retry")
                } else {
                    AppLog.log(TAG, "Boot auto-start failed after retry")
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun tryStart(context: Context): Boolean =
        runCatching { AdBlockVpnService.start(context) }
            .onFailure {
                AppLog.log(TAG, "Boot auto-start failed: ${it.javaClass.simpleName}")
            }
            .isSuccess

    companion object {
        private const val TAG = "BootReceiver"
        private const val ACTION_QUICKBOOT =
            "android.intent.action.QUICKBOOT_POWERON"
        private const val RETRY_DELAY_MS = 5_000L

        /**
         * Pure boot decision, unit-tested: start whenever the toggle
         * is on and VPN consent exists, regardless of whether
         * filtering was on before shutdown.
         */
        fun shouldStartOnBoot(toggleOn: Boolean, consentGranted: Boolean): Boolean =
            toggleOn && consentGranted

        /** Pure update decision, unit-tested. */
        fun shouldResumeAfterUpdate(wasOn: Boolean, consentGranted: Boolean): Boolean =
            wasOn && consentGranted
    }
}
