package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Counters + bounded recently-blocked list. No URLs, paths, or browsing
 * history are ever recorded. Counter TOTALS are persisted (throttled,
 * traffic-driven — no timer/wakeup) so process death no longer zeroes
 * them (v0.3.0 device death showed 0/0 while the notification still
 * claimed blocking). The recently-blocked list stays memory-only.
 * The same throttled write stores a last-alive heartbeat timestamp for
 * diagnostics.
 */
object FilterStats {

    data class Snapshot(
        val running: Boolean = false,
        val blockedTcp: Long = 0,
        val allowedTcp: Long = 0,
        val blockedDns: Long = 0,
        val allowedDns: Long = 0,
        /** HTTPS connections whose first HTTP request was inspected (Phase 2). */
        val inspectedHttps: Long = 0,
        /** Subset of [blockedTcp] blocked inside inspected HTTPS (403 sent). */
        val blockedHttps: Long = 0,
        val recentBlocked: List<BlockedDomain> = emptyList(),
        val blocklistRules: Int = 0,
        /** Wall-clock start of the current session; 0 if never started. */
        val startedAtEpochMs: Long = 0,
        val allowlistRules: Int = 0,
        val lastError: String? = null,
        /** Hosts currently bypassing HTTPS inspection (pinning / CA rejected). */
        val mitmBypassedHosts: Int = 0,
        /** Estimated data saved by blocking, cumulative (see DataSaved). */
        val savedBytesTotal: Long = 0,
        /** Estimated data saved in the current filtering session. */
        val savedBytesSession: Long = 0,
        /**
         * Android "Block connections without VPN" (lockdown) was on at
         * last filtering start. Excluded apps bypass the VPN, so under
         * lockdown they get no internet at all (field report
         * 2026-12-15); the exclusions screen warns about this.
         */
        val lockdownEnabled: Boolean = false,
        /** QUIC (UDP/443) datagrams dropped to force TCP+inspection (v0.6.0). */
        val quicBlocked: Long = 0,
        /** HTML documents that received scriptlet injection. */
        val scriptletInjections: Long = 0,
        /** HTML documents that received cosmetic CSS injection. */
        val cosmeticInjections: Long = 0,
        /** HTML documents that received the generic popup guard (v0.6.9). */
        val guardInjections: Long = 0,
        /** Document/subdocument requests seen by MITM (v0.6.9). */
        val documentsSeen: Long = 0,
        /** Subdocument (iframe) subset of [documentsSeen] (v0.7.0). */
        val framesSeen: Long = 0,
        /** Popup-guard blocks by mechanism, beaconed from page (v0.7.0). */
        val popupBlocked: Map<String, Long> = emptyMap(),
        /** Popup-ish events the guard allowed, by reason (v0.7.1). */
        val popupAllowed: Map<String, Long> = emptyMap(),
        /** Ad layers removed above a player by the guard (v0.7.4). */
        val overlayRemoved: Long = 0,
        /** Blocked clicks replayed onto the player (v0.7.4). */
        val clickPassed: Long = 0,
        /** Paused-video clicks the guard turned into play() (v0.7.6). */
        val playForced: Long = 0,
        /** Popunder click handlers dropped at registration (v0.7.6). */
        val handlerDropped: Long = 0,
        /** Adult pages covered by the page-level guard (v0.7.9). */
        val adultPage: Long = 0,
        /** Adult-guard injections into documents (v0.8.0). */
        val adultGuardInjections: Long = 0,
        /** Pages user reported via in-page button (v0.8.4). */
        val adultReported: Long = 0,
        /** Adult guard script actually executed in page (v0.8.6). */
        val adultGuardRan: Long = 0,
        /** Report button rendered with nonzero size (v0.8.6). */
        val buttonRendered: Long = 0,
        /** bfcache restores forced to reload for recheck (v0.7.9). */
        val bfcacheRecheck: Long = 0,
        /** play() retries after rejection/not-ready (v0.7.9). */
        val playRetry: Long = 0,
        /** Assisted plays that reached 'playing' (v0.7.9). */
        val playStarted: Long = 0,
        /** Last blocked popup destination host only (v0.7.0). */
        val lastPopupHost: String? = null,
        /** Injection skip reasons (v0.6.6 diagnostics): reason -> count. */
        val injectSkips: Map<String, Long> = emptyMap(),
        /** Forwarded-DNS latency totals for diagnostics average (v0.6.7). */
        val dnsLatencyTotalMs: Long = 0,
        val dnsLatencyCount: Long = 0,
        /**
         * Last 7 days (oldest first, today last) from persisted daily
         * buckets. Refreshed on the throttled persist and when the
         * dashboard opens (refreshDailyWindow), so the date window
         * is never stale there; counts can lag live counters by up
         * to the persist throttle (60s) between refreshes.
         */
        val weekly: List<DayStat> = emptyList(),
        /** The 7 days before [weekly] (oldest first), for comparison. */
        val previousWeekly: List<DayStat> = emptyList(),
        /**
         * First epoch day daily recording is known to cover
         * (persisted as daily_since_day); -1 if unknown. Days before
         * it show zero because nothing was recorded, not because
         * nothing happened -- the weekly comparison gates on this.
         */
        val dailySinceDay: Long = -1,
    ) {
        val totalBlocked: Long get() = blockedTcp + blockedDns
        val totalAllowed: Long get() = allowedTcp + allowedDns
    }

    /**
     * One day's totals for the weekly dashboard card. [recorded]
     * is false for a window day with no persisted bucket (before
     * recording started, or filtering off all day): its zeros mean
     * nothing was counted, not that nothing happened, and the
     * report must not present it as a recorded day.
     */
    data class DayStat(
        val epochDay: Long,
        val blocked: Long,
        val allowed: Long,
        val savedBytes: Long,
        val recorded: Boolean = false,
    )

    /** One blocked domain with how many times it was blocked this session. */
    data class BlockedDomain(val domain: String, val count: Long)

    private const val MAX_RECENT = 50
    private const val PREFS = "agguard_stats"
    private const val PERSIST_THROTTLE_MS = 60_000L
    private const val FLUSH_INTERVAL_MS = 250L
    private const val RETAINED_DAYS = 14

    private val _state = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = _state.asStateFlow()

    // High-frequency counters accumulate as atomic deltas and fold
    // into the published Snapshot at most every FLUSH_INTERVAL_MS:
    // copying the whole snapshot through a CAS update per
    // datagram/connection was pure churn, since the UI already
    // throttles to 500ms. Counts stay exact — every delta is added
    // exactly once, urgent transitions (start/stop/error/persist)
    // flush first, and a single trailing flush is scheduled when a
    // delta lands inside the throttle window so the last counts of
    // a burst still publish without waiting for more traffic (the
    // Android 16 gate timed out on exactly that stall).
    private val pendingAllowedTcp = AtomicLong(0)
    private val pendingAllowedDns = AtomicLong(0)
    private val pendingQuicBlocked = AtomicLong(0)
    private val pendingInspectedHttps = AtomicLong(0)
    private val pendingScriptletInjections = AtomicLong(0)
    private val pendingCosmeticInjections = AtomicLong(0)
    private val pendingGuardInjections = AtomicLong(0)
    private val pendingAdultGuardInjections = AtomicLong(0)
    private val pendingDocumentsSeen = AtomicLong(0)
    private val pendingFramesSeen = AtomicLong(0)
    private val pendingDnsLatencyTotalMs = AtomicLong(0)
    private val pendingDnsLatencyCount = AtomicLong(0)

    @Volatile
    private var lastFlushMs = 0L
    private val flushLock = Any()

    // Drain BEFORE the CAS update, never inside its lambda: update{}
    // may re-run the lambda on contention, and a getAndSet(0) inside
    // it would discard the drained deltas with the failed attempt.
    // Increments landing between drain and update stay pending for
    // the next flush, so every delta is still added exactly once.
    private fun drainPending(): LongArray = longArrayOf(
        pendingAllowedTcp.getAndSet(0),
        pendingAllowedDns.getAndSet(0),
        pendingQuicBlocked.getAndSet(0),
        pendingInspectedHttps.getAndSet(0),
        pendingScriptletInjections.getAndSet(0),
        pendingCosmeticInjections.getAndSet(0),
        pendingGuardInjections.getAndSet(0),
        pendingAdultGuardInjections.getAndSet(0),
        pendingDocumentsSeen.getAndSet(0),
        pendingFramesSeen.getAndSet(0),
        pendingDnsLatencyTotalMs.getAndSet(0),
        pendingDnsLatencyCount.getAndSet(0),
    )

    private fun applyDeltas(snapshot: Snapshot, d: LongArray): Snapshot =
        snapshot.copy(
            allowedTcp = snapshot.allowedTcp + d[0],
            allowedDns = snapshot.allowedDns + d[1],
            quicBlocked = snapshot.quicBlocked + d[2],
            inspectedHttps = snapshot.inspectedHttps + d[3],
            scriptletInjections = snapshot.scriptletInjections + d[4],
            cosmeticInjections = snapshot.cosmeticInjections + d[5],
            guardInjections = snapshot.guardInjections + d[6],
            adultGuardInjections = snapshot.adultGuardInjections + d[7],
            documentsSeen = snapshot.documentsSeen + d[8],
            framesSeen = snapshot.framesSeen + d[9],
            dnsLatencyTotalMs = snapshot.dnsLatencyTotalMs + d[10],
            dnsLatencyCount = snapshot.dnsLatencyCount + d[11],
        )

    /** Folds pending deltas into the snapshot now. Call with flushLock. */
    private fun flushLocked() {
        val deltas = drainPending()
        if (deltas.any { it != 0L }) {
            _state.update { applyDeltas(it, deltas) }
        }
    }

    /** Folds pending deltas into the snapshot now. */
    fun flushPending() {
        synchronized(flushLock) {
            lastFlushMs = System.currentTimeMillis()
            flushLocked()
        }
    }

    // One daemon thread, created on first use, allowed to die when
    // idle: it only ever runs the single trailing flush below.
    private val flushScheduler by lazy {
        (Executors.newScheduledThreadPool(1) { runnable ->
            Thread(runnable, "agguard-stats-flush").apply { isDaemon = true }
        } as ScheduledThreadPoolExecutor).apply {
            setKeepAliveTime(5, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }
    }
    private val trailingFlushScheduled = AtomicBoolean(false)

    private fun maybeFlush() {
        val now = System.currentTimeMillis()
        val elapsed = now - lastFlushMs
        if (elapsed >= FLUSH_INTERVAL_MS) {
            synchronized(flushLock) {
                if (now - lastFlushMs >= FLUSH_INTERVAL_MS) {
                    lastFlushMs = now
                    flushLocked()
                    return
                }
            }
        }
        // Inside the throttle window: schedule one trailing flush so
        // these deltas publish even if no more traffic arrives. The
        // flag clears before flushing, so increments landing during
        // the flush can schedule the next one instead of stalling.
        if (trailingFlushScheduled.compareAndSet(false, true)) {
            val delayMs = (FLUSH_INTERVAL_MS - elapsed).coerceAtLeast(1L)
            runCatching {
                flushScheduler.schedule(
                    {
                        trailingFlushScheduled.set(false)
                        flushPending()
                    },
                    delayMs,
                    TimeUnit.MILLISECONDS,
                )
            }.onFailure { trailingFlushScheduled.set(false) }
        }
    }

    @Volatile
    private var prefs: SharedPreferences? = null
    @Volatile
    private var lastPersistMs = 0L

    // Daily buckets for weekly stats. Today's counts live in atomics
    // (hot path: three adds, no prefs write per event) and are flushed
    // by the same 60s throttled persist as the totals. 14 days are
    // kept (this week + the week before, for comparison); older
    // buckets are pruned. No timer: rollover is noticed by the first
    // counter event (or persist) of the new day.
    @Volatile
    private var dailyDay: Long = -1
    @Volatile
    private var dailyDayEndMs: Long = 0
    private val dailyBlocked = AtomicLong(0)
    private val dailyAllowed = AtomicLong(0)
    private val dailySaved = AtomicLong(0)
    private val dailyLock = Any()

    private fun todayEpochDay(): Long {
        val now = System.currentTimeMillis()
        if (dailyDay >= 0 && now < dailyDayEndMs) return dailyDay
        val today = LocalDate.now()
        dailyDayEndMs = today.plusDays(1)
            .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return today.toEpochDay()
    }

    /** Epoch day encoded in a day_<epochDay>_<field> key, or null. */
    internal fun dayKeyEpochDay(key: String): Long? {
        if (!key.startsWith("day_")) return null
        return key.removePrefix("day_").substringBefore('_').toLongOrNull()
    }

    /** Keys outside the [RETAINED_DAYS]-day retention window. */
    internal fun prunedDayKeys(keys: Set<String>, today: Long): List<String> =
        keys.filter { key ->
            val day = dayKeyEpochDay(key)
            day != null && day < today - (RETAINED_DAYS - 1)
        }

    /**
     * Day the retention window is anchored to when pruning.
     *
     * Anchoring to the raw wall-clock today lets a forward clock
     * jump (manual date change, bad time sync) delete the whole
     * recorded fortnight in one rollover: today suddenly sits far
     * past every bucket, so every bucket looks expired. A jump
     * and a genuine long absence look identical from the wall
     * clock alone, so when today is more than a day past the
     * newest recorded bucket, pruning anchors to that bucket
     * instead: nothing inside the recorded 14 days is deleted,
     * and cleanup resumes by itself once real consecutive days
     * are recorded again (the next day's rollover anchors to the
     * real today and prunes the genuinely old buckets). A
     * backward jump anchors to the (earlier) today, which can
     * only prune buckets older than the retention window before
     * it -- never the recorded days ahead of it.
     */
    internal fun pruneAnchorDay(today: Long, newestRecordedDay: Long?): Long =
        if (newestRecordedDay != null && today - newestRecordedDay > 1) {
            newestRecordedDay
        } else {
            today
        }

    /**
     * daily_since_day value: the persisted one if present, else
     * migrated from the oldest retained daily bucket, else today
     * (recording starts now). Never invents earlier coverage.
     */
    internal fun migratedDailySinceDay(
        keys: Set<String>,
        existing: Long?,
        today: Long,
    ): Long = existing
        ?: keys.mapNotNull { dayKeyEpochDay(it) }.minOrNull()
        ?: today

    @Volatile
    private var dailySinceDay: Long = -1

    /**
     * Rollover is forward-only: a clock/timezone step backwards
     * (today <= the bucket day) must never rewind the buckets --
     * rewinding would reload an older day over the live atomics
     * and then overwrite a newer day's persisted bucket with them.
     * Counting simply continues into the current bucket until the
     * real date catches up. Initial load (dailyDay = -1) rolls.
     */
    internal fun shouldRollOver(currentDay: Long, today: Long): Boolean =
        today > currentDay

    /**
     * Settles any pending forward rollover; call with [dailyLock]
     * held. Returns the bucket day counts belong to right now
     * (the later of the wall-clock day and the current bucket).
     */
    private fun ensureDailyDayLocked(): Long {
        val today = todayEpochDay()
        if (shouldRollOver(dailyDay, today)) rolloverLocked(today)
        return if (dailyDay >= 0) dailyDay else today
    }

    /** Loads/prunes daily buckets; call with [dailyLock] held. */
    private fun rolloverLocked(today: Long) {
        val p = prefs ?: return
        if (dailyDay >= 0 && !shouldRollOver(dailyDay, today)) return
        val previousDay = dailyDay
        val previousBlocked = dailyBlocked.get()
        val previousAllowed = dailyAllowed.get()
        val previousSaved = dailySaved.get()
        val newestBucket = p.all.keys.mapNotNull { dayKeyEpochDay(it) }
            .maxOrNull()
        // Initial load with the clock stepped back before the
        // newest recorded bucket: keep counting into that bucket
        // (as the in-process forward-only rule does) instead of
        // rewinding into an old day whose counts a later prune
        // would delete when the clock is corrected.
        val bucketDay = if (previousDay < 0 && newestBucket != null) {
            maxOf(today, newestBucket)
        } else {
            today
        }
        dailyDay = bucketDay
        dailyBlocked.set(p.getLong("day_${bucketDay}_blocked", 0))
        dailyAllowed.set(p.getLong("day_${bucketDay}_allowed", 0))
        dailySaved.set(p.getLong("day_${bucketDay}_saved", 0))
        val existingSince = if (p.contains("daily_since_day")) {
            p.getLong("daily_since_day", bucketDay)
        } else {
            null
        }
        val since = migratedDailySinceDay(p.all.keys, existingSince, bucketDay)
        dailySinceDay = since
        // One editor for the whole rollover: yesterday's bucket,
        // retention pruning, and the since-day migration.
        val editor = p.edit()
        if (previousDay >= 0 && previousDay != bucketDay) {
            editor.putLong("day_${previousDay}_blocked", previousBlocked)
                .putLong("day_${previousDay}_allowed", previousAllowed)
                .putLong("day_${previousDay}_saved", previousSaved)
        }
        // previousDay is written by this same editor, so it counts
        // as recorded for the prune anchor even though p.all does
        // not show it yet; without it, cleanup after a long
        // absence lagged an extra day.
        val newestRecorded = listOfNotNull(
            newestBucket,
            previousDay.takeIf { it >= 0 },
        ).maxOrNull()
        prunedDayKeys(p.all.keys, pruneAnchorDay(bucketDay, newestRecorded))
            .forEach { editor.remove(it) }
        if (existingSince == null) editor.putLong("daily_since_day", since)
        editor.apply()
    }

    private fun dailyAdd(blocked: Long, allowed: Long, saved: Long) {
        if (prefs == null) return
        // Day check and adds under one lock: without it, an event
        // that read the date just before midnight could add into
        // the next day's atomics after another thread rolled over
        // (misattributed), and a rollover flushing/loading the
        // atomics could drop a concurrent increment (lost). The
        // lock is uncontended except at the midnight instant.
        synchronized(dailyLock) {
            ensureDailyDayLocked()
            if (blocked != 0L) dailyBlocked.addAndGet(blocked)
            if (allowed != 0L) dailyAllowed.addAndGet(allowed)
            if (saved != 0L) dailySaved.addAndGet(saved)
        }
    }

    /** Days [fromBack]..[toBack] days ago, oldest first. */
    private fun dayList(fromBack: Int, toBack: Int): List<DayStat> {
        val p = prefs ?: return emptyList()
        // Window day and today's atomics read under the lock, so a
        // midnight rollover cannot pair yesterday's label with
        // today's counts (or the reverse).
        synchronized(dailyLock) {
            val today = ensureDailyDayLocked()
            return (fromBack downTo toBack).map { back ->
                val day = today - back
                if (back == 0) {
                    DayStat(
                        day,
                        dailyBlocked.get(),
                        dailyAllowed.get(),
                        dailySaved.get(),
                        recorded = true,
                    )
                } else {
                    DayStat(
                        day,
                        p.getLong("day_${day}_blocked", 0),
                        p.getLong("day_${day}_allowed", 0),
                        p.getLong("day_${day}_saved", 0),
                        recorded = p.contains("day_${day}_blocked") ||
                            p.contains("day_${day}_allowed") ||
                            p.contains("day_${day}_saved"),
                    )
                }
            }
        }
    }

    /** Last 7 days oldest-first; today from the live atomics. */
    private fun weeklyList(): List<DayStat> = dayList(6, 0)

    /** The 7 days before the last 7, oldest first. */
    private fun previousWeeklyList(): List<DayStat> = dayList(13, 7)

    /** Loads persisted totals once at process start. */
    fun init(context: Context) {
        val p = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        // First run that records when cumulative counters started.
        // Totals from before this existed may include earlier
        // activity; the diagnostics report says so plainly.
        if (!p.contains("counters_since_ms")) {
            p.edit().putLong("counters_since_ms", System.currentTimeMillis()).apply()
        }
        DataSaved.decodeCalibration(p.getString("saved_calibration", null))
        val blockedTcp = p.getLong("blocked_tcp", 0)
        val blockedDns = p.getLong("blocked_dns", 0)
        val blockedHttps = p.getLong("blocked_https", 0)
        // First run with the data-saved counter: seed it from the
        // already-persisted blocked totals so it is meaningful at once.
        val savedTotal = if (p.contains("saved_bytes_total")) {
            p.getLong("saved_bytes_total", 0)
        } else {
            DataSaved.estimateBytes(blockedDns, blockedTcp - blockedHttps, blockedHttps)
        }
        synchronized(dailyLock) { rolloverLocked(todayEpochDay()) }
        _state.update {
            it.copy(
                weekly = weeklyList(),
                previousWeekly = previousWeeklyList(),
                dailySinceDay = dailySinceDay,
                blockedTcp = blockedTcp,
                allowedTcp = p.getLong("allowed_tcp", 0),
                blockedDns = blockedDns,
                allowedDns = p.getLong("allowed_dns", 0),
                inspectedHttps = p.getLong("inspected_https", 0),
                blockedHttps = blockedHttps,
                savedBytesTotal = savedTotal,
            )
        }
    }

    /** When cumulative-counter recording began; 0 if never recorded. */
    fun countersSinceMs(context: Context): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("counters_since_ms", 0L)

    fun lastHeartbeatMs(context: Context): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("heartbeat_ms", 0L)

    /** Throttled persist; called from counter updates (traffic-driven). */
    private fun persistThrottled(force: Boolean = false) {
        val p = prefs ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastPersistMs < PERSIST_THROTTLE_MS) return
        // Persisted totals must include batched deltas.
        flushPending()
        lastPersistMs = now
        // Refreshing the day lists first settles any midnight
        // rollover, so the daily bucket merged below is today's.
        val weekly = weeklyList()
        val previousWeekly = previousWeeklyList()
        val s = _state.value
        // Totals and today's daily bucket in one editor / one apply.
        val editor = p.edit()
            .putLong("blocked_tcp", s.blockedTcp)
            .putLong("allowed_tcp", s.allowedTcp)
            .putLong("blocked_dns", s.blockedDns)
            .putLong("allowed_dns", s.allowedDns)
            .putLong("inspected_https", s.inspectedHttps)
            .putLong("blocked_https", s.blockedHttps)
            .putLong("saved_bytes_total", s.savedBytesTotal)
            .putLong("heartbeat_ms", now)
            .putString("saved_calibration", DataSaved.encodeCalibration())
        // Bucket day and its values snapshot under the lock: a
        // rollover between reading dailyDay and the atomics would
        // otherwise write the new day's values into the old day's
        // keys, overwriting its flushed bucket.
        val dailySnapshot = synchronized(dailyLock) {
            if (dailyDay >= 0) {
                longArrayOf(
                    dailyDay,
                    dailyBlocked.get(),
                    dailyAllowed.get(),
                    dailySaved.get(),
                )
            } else {
                null
            }
        }
        if (dailySnapshot != null) {
            editor.putLong("day_${dailySnapshot[0]}_blocked", dailySnapshot[1])
                .putLong("day_${dailySnapshot[0]}_allowed", dailySnapshot[2])
                .putLong("day_${dailySnapshot[0]}_saved", dailySnapshot[3])
        }
        editor.apply()
        if (_state.value.weekly != weekly ||
            _state.value.previousWeekly != previousWeekly ||
            _state.value.dailySinceDay != dailySinceDay
        ) {
            _state.update {
                it.copy(
                    weekly = weekly,
                    previousWeekly = previousWeekly,
                    dailySinceDay = dailySinceDay,
                )
            }
        }
    }

    /**
     * Re-checks the date and republishes the weekly window. The
     * window otherwise only refreshes on the traffic-driven
     * persist, so opening the dashboard after midnight with no
     * traffic since would still label yesterday as today. Called
     * when the dashboard opens/resumes; no timer involved.
     */
    fun refreshDailyWindow() {
        flushPending()
        if (prefs == null) return
        val weekly = weeklyList()
        val previousWeekly = previousWeeklyList()
        if (_state.value.weekly != weekly ||
            _state.value.previousWeekly != previousWeekly ||
            _state.value.dailySinceDay != dailySinceDay
        ) {
            _state.update {
                it.copy(
                    weekly = weekly,
                    previousWeekly = previousWeekly,
                    dailySinceDay = dailySinceDay,
                )
            }
        }
    }

    fun onStarted(
        blocklistRules: Int,
        allowlistRules: Int,
        preserveSession: Boolean = false,
        lockdownEnabled: Boolean = false,
    ) {
        flushPending()
        // Keep cumulative totals across restarts; only session fields
        // reset, and not even those on a split-tunnel rebuild.
        _state.update {
            it.copy(
                running = true,
                blocklistRules = blocklistRules,
                allowlistRules = allowlistRules,
                startedAtEpochMs = if (preserveSession && it.startedAtEpochMs > 0) {
                    it.startedAtEpochMs
                } else {
                    System.currentTimeMillis()
                },
                recentBlocked = if (preserveSession) it.recentBlocked else emptyList(),
                savedBytesSession = if (preserveSession) it.savedBytesSession else 0,
                lockdownEnabled = lockdownEnabled,
                lastError = null,
            )
        }
        persistThrottled(force = true)
    }

    /** Rule counts changed live (list download / toggle / allowlist edit). */
    fun onRulesUpdated(blocklistRules: Int, allowlistRules: Int) {
        _state.update {
            it.copy(blocklistRules = blocklistRules, allowlistRules = allowlistRules)
        }
    }

    fun onStopped(error: String? = null) {
        flushPending()
        _state.update { it.copy(running = false, lastError = error ?: it.lastError) }
        persistThrottled(force = true)
    }

    fun onMitmBypassedHosts(count: Int) {
        if (_state.value.mitmBypassedHosts != count) {
            _state.update { it.copy(mitmBypassedHosts = count) }
        }
    }

    fun onError(message: String) {
        flushPending()
        _state.update { it.copy(lastError = message) }
    }

    // Same host credited once per dedupe window (DNS block followed
    // by the TCP retry is one prevented download, not two).
    private val lastCreditMs = LinkedHashMap<String, Long>()

    @Synchronized
    private fun creditOnce(domain: String?, bytes: Long): Long {
        val host = domain?.lowercase()?.removeSuffix(".") ?: return bytes
        val now = System.currentTimeMillis()
        val last = lastCreditMs[host]
        if (last != null && now - last < DataSaved.DEDUPE_WINDOW_MS) return 0L
        lastCreditMs[host] = now
        if (lastCreditMs.size > 256) {
            val iterator = lastCreditMs.entries.iterator()
            repeat(lastCreditMs.size - 256) { iterator.next(); iterator.remove() }
        }
        return bytes
    }

    fun tcpBlocked(domain: String?) {
        val credit = creditOnce(domain, DataSaved.tcpCredit(domain))
        _state.update {
            it.copy(
                blockedTcp = it.blockedTcp + 1,
                savedBytesTotal = it.savedBytesTotal + credit,
                savedBytesSession = it.savedBytesSession + credit,
                recentBlocked = prepend(it.recentBlocked, domain),
            )
        }
        dailyAdd(1, 0, credit)
        persistThrottled()
    }

    fun tcpAllowed() {
        pendingAllowedTcp.incrementAndGet()
        dailyAdd(0, 1, 0)
        maybeFlush()
        persistThrottled()
    }

    fun httpsInspected() {
        pendingInspectedHttps.incrementAndGet()
        maybeFlush()
        persistThrottled()
    }

    /** Blocked inside inspected HTTPS; also counts toward [Snapshot.blockedTcp]. */
    fun httpsBlocked(
        domain: String?,
        category: DataSaved.Category = DataSaved.Category.OTHER,
    ) {
        val credit = creditOnce(domain, DataSaved.httpsCredit(category))
        _state.update {
            it.copy(
                blockedTcp = it.blockedTcp + 1,
                blockedHttps = it.blockedHttps + 1,
                savedBytesTotal = it.savedBytesTotal + credit,
                savedBytesSession = it.savedBytesSession + credit,
                recentBlocked = prepend(it.recentBlocked, domain),
            )
        }
        dailyAdd(1, 0, credit)
        persistThrottled()
    }

    fun dnsBlocked(domain: String) {
        val credit = creditOnce(domain, DataSaved.dnsCredit(domain))
        _state.update {
            it.copy(
                blockedDns = it.blockedDns + 1,
                savedBytesTotal = it.savedBytesTotal + credit,
                savedBytesSession = it.savedBytesSession + credit,
                recentBlocked = prepend(it.recentBlocked, domain),
            )
        }
        dailyAdd(1, 0, credit)
        persistThrottled()
    }

    fun quicBlocked() {
        pendingQuicBlocked.incrementAndGet()
        maybeFlush()
    }

    fun scriptletInjected() {
        pendingScriptletInjections.incrementAndGet()
        maybeFlush()
    }

    fun cosmeticInjected() {
        pendingCosmeticInjections.incrementAndGet()
        maybeFlush()
    }

    fun guardInjected() {
        pendingGuardInjections.incrementAndGet()
        maybeFlush()
    }

    fun adultGuardInjected() {
        pendingAdultGuardInjections.incrementAndGet()
        maybeFlush()
    }

    fun documentSeen(isFrame: Boolean = false) {
        pendingDocumentsSeen.incrementAndGet()
        if (isFrame) pendingFramesSeen.incrementAndGet()
        maybeFlush()
    }

    fun popupBlocked(mechanism: String, host: String?) {
        val safeMechanism = mechanism.takeIf {
            it in setOf(
                "windowOpen", "anchor", "overlay", "synthetic",
                "form", "meta", "navigate", "pristineIframe",
                "allowedAnchor", "allowedWindowOpen", "allowedForm",
                "overlayRemoved", "clickPassed", "playForced", "handlerDropped",
                "adultPage", "bfcacheRecheck", "playRetry", "playStarted", "adultReported",
                "adultGuardRan", "buttonRendered",
            )
        } ?: return
        val safeHost = host?.lowercase()?.takeIf {
            it.length in 1..253 && it.all { c -> c.isLetterOrDigit() || c in ".-" }
        }
        _state.update {
            if (safeMechanism == "overlayRemoved") {
                it.copy(overlayRemoved = it.overlayRemoved + 1L)
            } else if (safeMechanism == "clickPassed") {
                it.copy(clickPassed = it.clickPassed + 1L)
            } else if (safeMechanism == "playForced") {
                it.copy(playForced = it.playForced + 1L)
            } else if (safeMechanism == "handlerDropped") {
                it.copy(handlerDropped = it.handlerDropped + 1L)
            } else if (safeMechanism == "adultPage") {
                it.copy(adultPage = it.adultPage + 1L)
            } else if (safeMechanism == "adultReported") {
                it.copy(adultReported = it.adultReported + 1L)
            } else if (safeMechanism == "adultGuardRan") {
                it.copy(adultGuardRan = it.adultGuardRan + 1L)
            } else if (safeMechanism == "buttonRendered") {
                it.copy(buttonRendered = it.buttonRendered + 1L)
            } else if (safeMechanism == "bfcacheRecheck") {
                it.copy(bfcacheRecheck = it.bfcacheRecheck + 1L)
            } else if (safeMechanism == "playRetry") {
                it.copy(playRetry = it.playRetry + 1L)
            } else if (safeMechanism == "playStarted") {
                it.copy(playStarted = it.playStarted + 1L)
            } else if (safeMechanism.startsWith("allowed")) {
                it.copy(
                    popupAllowed = it.popupAllowed +
                        (safeMechanism to (it.popupAllowed[safeMechanism] ?: 0L) + 1L),
                )
            } else {
                it.copy(
                    popupBlocked = it.popupBlocked +
                        (safeMechanism to (it.popupBlocked[safeMechanism] ?: 0L) + 1L),
                    lastPopupHost = safeHost ?: it.lastPopupHost,
                )
            }
        }
    }

    fun injectSkipped(reason: String) {
        _state.update {
            it.copy(injectSkips = it.injectSkips + (reason to (it.injectSkips[reason] ?: 0L) + 1L))
        }
    }

    fun dnsLatency(ms: Long) {
        pendingDnsLatencyTotalMs.addAndGet(ms)
        pendingDnsLatencyCount.incrementAndGet()
        maybeFlush()
    }

    fun dnsAllowed() {
        pendingAllowedDns.incrementAndGet()
        dailyAdd(0, 1, 0)
        maybeFlush()
        persistThrottled()
    }

    /** User reset of the data-saved estimate (cumulative + session). */
    fun resetSavedBytes() {
        _state.update { it.copy(savedBytesTotal = 0, savedBytesSession = 0) }
        // Every retained day's saved estimate resets too, so the
        // weekly report cannot keep showing savings the user just
        // cleared. Blocked/allowed counts are untouched.
        synchronized(dailyLock) { dailySaved.set(0) }
        prefs?.let { p ->
            val editor = p.edit()
            for (key in p.all.keys) {
                if (dayKeyEpochDay(key) != null && key.endsWith("_saved")) {
                    editor.putLong(key, 0)
                }
            }
            editor.apply()
        }
        persistThrottled(force = true)
    }

    // Grouped by domain with a count, most recently blocked first, so
    // retrying SDKs (app-measurement.com, applovin, ...) show as one
    // "domain xN" row instead of flooding the log screen.
    private fun prepend(
        list: List<BlockedDomain>,
        domain: String?,
    ): List<BlockedDomain> {
        if (domain.isNullOrBlank()) return list
        val existing = list.firstOrNull { it.domain == domain }
        val updated = BlockedDomain(domain, (existing?.count ?: 0) + 1)
        return (listOf(updated) + list.filterNot { it.domain == domain })
            .take(MAX_RECENT)
    }
}
