package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Scheduled filtering (opt-in, off by default): one daily window on
 * chosen days during which filtering is ON; outside the window the
 * schedule turns filtering OFF. Smallest useful model — no multiple
 * windows, no per-feature schedules.
 *
 * Lightweight by construction: exactly one AlarmManager alarm is armed
 * for the next window boundary (start or end). No polling, no wakelock,
 * no periodic work; the device wakes once at each boundary, applies the
 * state, and arms the next boundary. The alarm survives process death;
 * reboot and clock/timezone changes re-arm it (BootReceiver).
 *
 * Exact alarms: starting a foreground service from the background is
 * only reliably allowed for exact alarms, so when the user grants
 * SCHEDULE_EXACT_ALARM we use setExactAndAllowWhileIdle. Without the
 * grant we fall back to inexact setAndAllowWhileIdle — the boundary may
 * be delayed by Android and, on some builds, the start may be refused;
 * the UI says so and links to the system setting. Stopping always works.
 *
 * Manual override: toggling filtering by hand wins until the next
 * boundary, when the schedule re-applies. While the schedule is on it
 * also overrides start-on-boot (boot applies the schedule instead).
 */
data class ScheduleConfig(
    val enabled: Boolean = false,
    /** Minutes after midnight, 0..1439. start == end means all day. */
    val startMinute: Int = 8 * 60,
    val endMinute: Int = 22 * 60,
    /** Bit 0 = Monday .. bit 6 = Sunday. */
    val daysMask: Int = 0b1111111,
) {
    fun isValid(): Boolean =
        startMinute in 0..1439 && endMinute in 0..1439 &&
            daysMask in 0..0b1111111 && (!enabled || daysMask != 0)
}

object FilterSchedule {

    private const val TAG = "FilterSchedule"
    private const val REQUEST_CODE = 7101
    private const val KEY_ENABLED = "schedule_enabled"
    private const val KEY_START = "schedule_start_minute"
    private const val KEY_END = "schedule_end_minute"
    private const val KEY_DAYS = "schedule_days_mask"

    // ------------------------------------------------------------ pure logic

    private fun daySelected(config: ScheduleConfig, dateTime: LocalDateTime): Boolean =
        config.daysMask and (1 shl (dateTime.dayOfWeek.value - 1)) != 0

    /** Pure: is filtering scheduled ON at [dateTime]? */
    fun isActiveAt(config: ScheduleConfig, dateTime: LocalDateTime): Boolean {
        if (!config.enabled || config.daysMask == 0) return false
        val minute = dateTime.hour * 60 + dateTime.minute
        return when {
            config.startMinute == config.endMinute -> daySelected(config, dateTime)
            config.startMinute < config.endMinute ->
                daySelected(config, dateTime) &&
                    minute >= config.startMinute && minute < config.endMinute
            // Overnight window (e.g. 22:00-06:00): the evening part
            // belongs to the selected day, the morning part to the
            // previous day's selection.
            else ->
                (daySelected(config, dateTime) && minute >= config.startMinute) ||
                    (daySelected(config, dateTime.minusDays(1)) &&
                        minute < config.endMinute)
        }
    }

    /**
     * Pure: next instant after [from] at which [isActiveAt] flips, or
     * null when it never flips (disabled / no days / all-day every day).
     */
    fun nextTransitionAfter(
        config: ScheduleConfig,
        from: LocalDateTime,
    ): LocalDateTime? {
        if (!config.enabled || config.daysMask == 0) return null
        val current = isActiveAt(config, from)
        val candidates = sortedSetOf<LocalDateTime>()
        for (offset in 0..8) {
            val date = from.toLocalDate().plusDays(offset.toLong())
            // Midnight matters for all-day windows and day changes.
            candidates += date.atStartOfDay()
            candidates += date.atTime(config.startMinute / 60, config.startMinute % 60)
            val endDate = if (config.endMinute <= config.startMinute &&
                config.startMinute != config.endMinute
            ) {
                date.plusDays(1)
            } else {
                date
            }
            candidates += endDate.atTime(config.endMinute / 60, config.endMinute % 60)
        }
        return candidates.firstOrNull {
            it.isAfter(from) && isActiveAt(config, it) != current
        }
    }

    // ------------------------------------------------------------- storage

    fun load(context: Context): ScheduleConfig {
        val prefs = context.getSharedPreferences(
            AppSettings.PREFS_NAME, Context.MODE_PRIVATE,
        )
        val config = ScheduleConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            startMinute = prefs.getInt(KEY_START, 8 * 60),
            endMinute = prefs.getInt(KEY_END, 22 * 60),
            daysMask = prefs.getInt(KEY_DAYS, 0b1111111),
        )
        // Corrupt values must never arm a nonsense schedule.
        return if (config.isValid()) config else ScheduleConfig()
    }

    /** Persists and applies immediately (arm + start/stop as needed). */
    fun save(context: Context, config: ScheduleConfig) {
        require(config.isValid()) { "Invalid schedule" }
        context.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putInt(KEY_START, config.startMinute)
            .putInt(KEY_END, config.endMinute)
            .putInt(KEY_DAYS, config.daysMask)
            .apply()
        if (config.enabled) apply(context) else cancelAlarm(context)
    }

    // --------------------------------------------------------------- alarm

    fun canUseExactAlarms(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java)
                ?.canScheduleExactAlarms() == true

    fun exactAlarmSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            Uri.parse("package:${context.packageName}"),
        )

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, ScheduleReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Arms the single boundary alarm; cancels when disabled/never flips. */
    fun arm(context: Context) {
        val config = load(context)
        val next = nextTransitionAfter(config, LocalDateTime.now())
        val alarmManager = context.getSystemService(AlarmManager::class.java)
            ?: return
        if (next == null) {
            alarmManager.cancel(pendingIntent(context))
            return
        }
        val triggerMs = next.atZone(ZoneId.systemDefault())
            .toInstant().toEpochMilli()
        val exact = canUseExactAlarms(context)
        runCatching {
            if (exact) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, triggerMs, pendingIntent(context),
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, triggerMs, pendingIntent(context),
                )
            }
        }.onFailure {
            AppLog.log(TAG, "Arming schedule alarm failed: ${it.javaClass.simpleName}")
        }
        AppLog.log(TAG, "Schedule armed: next boundary $next exact=$exact")
    }

    fun cancelAlarm(context: Context) {
        context.getSystemService(AlarmManager::class.java)
            ?.cancel(pendingIntent(context))
    }

    /**
     * Applies the scheduled state now and arms the next boundary.
     * Returns the desired state. Starting needs VPN consent; without it
     * we log and leave filtering off (the user grants consent in-app).
     */
    fun apply(context: Context): Boolean {
        val config = load(context)
        if (!config.enabled) return FilterStats.state.value.running
        val desired = isActiveAt(config, LocalDateTime.now())
        // Arm first so the chain survives a failed start/stop below.
        arm(context)
        if (desired) {
            if (!FilterStats.state.value.running) {
                if (VpnService.prepare(context) == null) {
                    AppLog.log(TAG, "Schedule: window active, starting filtering")
                    runCatching { AdBlockVpnService.start(context) }
                        .onFailure {
                            AppLog.log(
                                TAG,
                                "Schedule start refused: ${it.javaClass.simpleName}",
                            )
                        }
                } else {
                    AppLog.log(TAG, "Schedule: window active but VPN consent missing")
                }
            }
        } else {
            // Clear desired-state even if this process never ran the
            // service, so UI-open auto-resume cannot resurrect
            // filtering outside the window.
            AppSettings.setFilteringWasOn(context, false)
            if (FilterStats.state.value.running) {
                AppLog.log(TAG, "Schedule: window ended, stopping filtering")
                runCatching { AdBlockVpnService.stop(context) }
                    .onFailure {
                        AppLog.log(
                            TAG,
                            "Schedule stop refused: ${it.javaClass.simpleName}",
                        )
                    }
            }
        }
        return desired
    }
}

/** Fired once per schedule boundary by AlarmManager. Not exported. */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        AppLog.init(context)
        FilterSchedule.apply(context)
    }
}
