package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import io.github.ahmedgamalfawzyabdelaziz.agguard.R
import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CaInstallSettings
import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CaManager
import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CaStatus
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterLists
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.UpdateChecker
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AdBlockVpnService
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AppBypass
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.BypassApp
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterSchedule
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppTab { HOME, DASHBOARD, LOG, SETTINGS }

/**
 * Root of the UI: bottom navigation (Home / Dashboard / Log / Settings),
 * theme application, VPN start/stop flow, and CA state.
 *
 * Resource discipline: stats come from the existing in-memory StateFlow (no
 * polling added); CA status is refreshed only when a tab is entered, when
 * the activity resumes (returning from Android install/settings screens),
 * or when the user taps refresh / performs a CA action.
 */
@Composable
fun AgGuardRoot(
    resumeTick: Int,
    onLanguageChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val appSettings = remember(context) { AppSettings(context) }
    var settings by remember { mutableStateOf(appSettings.load()) }
    // Re-read on every resume: returning from the exact-alarm system
    // setting must refresh the schedule page warning.
    val exactAlarmsAllowed = remember(resumeTick) {
        FilterSchedule.canUseExactAlarms(context)
    }
    // Saveable: recreation (rotation, font-size change, process
    // restore) returns to the same tab instead of resetting home.
    var tab by rememberSaveable(
        stateSaver = androidx.compose.runtime.saveable.Saver<
            AppTab, String,
        >(
            save = { it.name },
            restore = {
                runCatching { AppTab.valueOf(it) }
                        .getOrDefault(AppTab.HOME)
            },
        ),
    ) { mutableStateOf(AppTab.HOME) }
    // Cached newer version (badge + banner); refreshed by the
    // foreground auto-check below, never in the background.
    var updateAvailable by remember {
        mutableStateOf(UpdateChecker.cachedAvailable(context))
    }
    // Incremented by every update-banner tap. SettingsScreen watches
    // it and opens its update page, so the banner works from every
    // tab — including Settings itself, where merely switching to the
    // Settings tab (the old behaviour) visibly did nothing.
    var openUpdateRequest by remember { mutableStateOf(0) }

    // FilterStats updates on EVERY DNS/TCP event; collecting it raw at
    // the root recomposed the whole tree per event under load (the
    // navigation lag reported on a high-end phone, v0.4.2). Publish to
    // the UI at most twice a second; running/error changes are urgent
    // and pass through immediately. StateFlow conflates emissions
    // while the collector delays, so this never busy-loops.
    var stats by remember { mutableStateOf(FilterStats.state.value) }
    LaunchedEffect(Unit) {
        var lastPublishMs = 0L
        FilterStats.state.collect { snapshot ->
            val now = System.currentTimeMillis()
            val urgent = snapshot.running != stats.running ||
                snapshot.lastError != stats.lastError
            if (urgent || now - lastPublishMs >= STATS_UI_THROTTLE_MS) {
                stats = snapshot
                lastPublishMs = now
            } else {
                delay(STATS_UI_THROTTLE_MS - (now - lastPublishMs))
                stats = FilterStats.state.value
                lastPublishMs = System.currentTimeMillis()
            }
        }
    }
    val caManager = remember(context) { CaManager(context) }
    var caStatus by remember { mutableStateOf<CaStatus?>(null) }
    var caBusy by remember { mutableStateOf(false) }
    var filterLists by remember { mutableStateOf(FilterLists.status(context)) }
    var userAllowlist by remember { mutableStateOf(FilterLists.userAllowlist(context)) }
    var listsUpdating by remember { mutableStateOf(false) }
    var excludedPackages by remember {
        mutableStateOf(AppBypass.loadExcluded(context))
    }
    var bypassApps by remember { mutableStateOf<List<BypassApp>?>(null) }
    var loadedRules by remember { mutableStateOf(-1) }
    var bypassRestartJob by remember { mutableStateOf<Job?>(null) }

    fun refreshFilterState() {
        filterLists = FilterLists.status(context)
        userAllowlist = FilterLists.userAllowlist(context)
    }

    // Phase 3: refresh stale lists when the UI opens (no polling/WorkManager).
    // Also reconcile true state: if filtering was on but the process died
    // in the background, resume it now (foreground, FGS start allowed);
    // if it is genuinely stopped, clear any stale "blocking" notification
    // so UI and notification can never disagree.
    LaunchedEffect(Unit) {
        if (!FilterStats.state.value.running) {
            if (FilterSchedule.load(context).enabled) {
                FilterSchedule.apply(context)
            } else if (AppSettings.wasFilteringOn(context) &&
                VpnService.prepare(context) == null
            ) {
                AppLog.log("UI", "Filtering was on but not running; resuming on open")
                runCatching { AdBlockVpnService.start(context) }
            } else {
                AdBlockVpnService.cancelStaleNotification(context)
            }
        }
        loadedRules = withContext(Dispatchers.IO) {
            val snapshot = FilterLists.ensureLoaded(context)
            FilterLists.updateIfStale(context)
            FilterLists.ensureLoaded(context).blockedCount
                .takeIf { it > 0 } ?: snapshot.blockedCount
        }
        refreshFilterState()
    }

    suspend fun refreshCaStatus(forceTrustCheck: Boolean) {
        caStatus = withContext(Dispatchers.IO) {
            runCatching {
                if (forceTrustCheck) {
                    caManager.isCaInstalledInTrustStore(forceRefresh = true)
                }
                caManager.status()
            }.getOrNull() ?: caStatus
        }
    }

    // Refresh on tab entry and on resume (e.g. back from the Android
    // certificate install flow). Never on a timer.
    LaunchedEffect(tab, resumeTick) {
        // Dashboard date window: re-check on tab entry and on
        // resume while it stays open across midnight, so yesterday
        // is never still labelled today.
        if (tab == AppTab.DASHBOARD) FilterStats.refreshDailyWindow()
        // Foreground update check on open/resume/tab entry, any page;
        // throttled inside UpdateChecker, respects the Settings toggle.
        // No background check and no notification.
        updateAvailable = withContext(Dispatchers.IO) {
            UpdateChecker.maybeCheck(context)
        }
        // Resume from recents does not re-run the open effect above, so
        // stale lists would never refresh on app open (v0.4.5).
        if (resumeTick > 0) {
            withContext(Dispatchers.IO) { FilterLists.updateIfStale(context) }
            refreshFilterState()
        }
        refreshCaStatus(forceTrustCheck = resumeTick > 0)
        if (tab == AppTab.SETTINGS && bypassApps == null) {
            bypassApps = withContext(Dispatchers.IO) {
                AppBypass.launchableApps(context, excludedPackages)
            }
            // Reflect pruning of uninstalled selections.
            excludedPackages = AppBypass.loadExcluded(context)
        }
    }

    fun runCaAction(action: suspend () -> Unit) {
        if (caBusy) return
        caBusy = true
        scope.launch {
            try {
                action()
            } catch (e: Exception) {
                AppLog.log("UI", "CA action failed: ${e.javaClass.simpleName}")
                Toast.makeText(
                    context,
                    R.string.ca_toast_action_failed,
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                caBusy = false
                refreshCaStatus(forceTrustCheck = true)
            }
        }
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            AdBlockVpnService.start(context)
        }
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Filtering works without the notification; it just stays hidden. */ }

    fun requestStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val prepareIntent = VpnService.prepare(context)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            AdBlockVpnService.start(context)
        }
    }

    fun shareDiagnostics() {
        // Share as a .txt FILE: copy/paste truncated the full log in chat.
        scope.launch {
            val file = withContext(Dispatchers.IO) { AppLog.writeReportFile(context) }
            if (file == null) {
                Toast.makeText(context, R.string.ca_toast_export_failed, Toast.LENGTH_LONG)
                    .show()
                return@launch
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "AG-Guard diagnostics")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(send, context.getString(R.string.log_share_diagnostics)),
            )
        }
    }

    fun openCertificateSettings() {
        // Chain ends in ACTION_SETTINGS; toast only if even that fails.
        if (!CaInstallSettings.open(context)) {
            Toast.makeText(
                context,
                R.string.ca_toast_settings_unavailable,
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    fun openAppSettings() {
        // Battery unrestricted + autostart live in the app-info screen on
        // Xiaomi/HyperOS; deep-linking there is the reliable route.
        val opened = runCatching {
            context.startActivity(
                Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:${context.packageName}"),
                ),
            )
        }.isSuccess
        if (!opened) {
            Toast.makeText(context, R.string.ca_toast_settings_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    fun openVpnSettings() {
        val opened = listOf(
            android.provider.Settings.ACTION_VPN_SETTINGS,
            android.provider.Settings.ACTION_SETTINGS,
        ).any { action ->
            runCatching { context.startActivity(Intent(action)) }
                .onFailure { AppLog.log("UI", "VPN settings $action failed: ${it.javaClass.simpleName}") }
                .isSuccess
        }
        if (!opened) {
            Toast.makeText(context, R.string.ca_toast_settings_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    // Pre-API-29 fallback: let the user pick where AG-Guard-CA.crt goes
    // (Storage Access Framework, no storage permission needed).
    val saveCertLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(CaManager.CERT_MIME_TYPE),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val der = caManager.caCertificateDer() ?: return@runCatching false
                        context.contentResolver.openOutputStream(uri)?.use {
                            it.write(der)
                        } != null
                    }.getOrDefault(false)
                }
                Toast.makeText(
                    context,
                    if (ok) R.string.ca_toast_saved_downloads
                    else R.string.ca_toast_export_failed,
                    Toast.LENGTH_LONG,
                ).show()
                if (ok) openCertificateSettings()
            }
        }
    }

    /**
     * Shortest honest install path on Android 14+: save AG-Guard-CA.crt
     * to Downloads, then open the deepest credential Settings screen.
     * Returning to the app auto-refreshes the installed state via
     * resumeTick (see LaunchedEffect above).
     */
    fun installCa() {
        runCaAction {
            if (withContext(Dispatchers.IO) { caManager.caCertificateDer() } == null) {
                Toast.makeText(
                    context,
                    R.string.ca_toast_generate_first,
                    Toast.LENGTH_LONG,
                ).show()
                return@runCaAction
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val saved = withContext(Dispatchers.IO) {
                    caManager.saveCertificateToDownloads()
                }
                if (saved == null) {
                    Toast.makeText(
                        context,
                        R.string.ca_toast_export_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                    return@runCaAction
                }
                Toast.makeText(
                    context,
                    R.string.ca_toast_saved_downloads,
                    Toast.LENGTH_LONG,
                ).show()
                openCertificateSettings()
            } else {
                saveCertLauncher.launch(CaManager.DOWNLOAD_FILE_NAME)
            }
        }
    }

    fun exportPem() {
        runCaAction {
            val pem = withContext(Dispatchers.IO) { caManager.caCertificatePem() }
            if (pem == null) {
                Toast.makeText(
                    context,
                    R.string.ca_toast_generate_first,
                    Toast.LENGTH_LONG,
                ).show()
                return@runCaAction
            }
            try {
                val file = withContext(Dispatchers.IO) {
                    File(
                        File(context.cacheDir, "ca").apply { mkdirs() },
                        "ag-guard-ca.pem",
                    ).apply { writeText(pem) }
                }
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/x-pem-file"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(
                        Intent.EXTRA_SUBJECT,
                        context.getString(R.string.ca_share_subject),
                    )
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(
                        send,
                        context.getString(R.string.ca_export_pem),
                    ),
                )
            } catch (e: Exception) {
                AppLog.log("UI", "PEM export failed: ${e.javaClass.simpleName}")
                Toast.makeText(
                    context,
                    R.string.ca_toast_export_failed,
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    AgGuardTheme(settings = settings) {
        // Brand gradient/bar in dark modes; light mode follows the
        // light theme (see bottomBar note).
        val darkTheme = when (settings.themeMode) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
            ThemeMode.LIGHT -> false
            ThemeMode.DARK, ThemeMode.AMOLED -> true
        }
        // AMOLED is solid black everywhere: no brand gradient over
        // the true-black background (that defeated the mode).
        val amoled = settings.themeMode == ThemeMode.AMOLED
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                bottomBar = {
                    // Brand bar in dark modes, matching the page
                    // gradient. In light mode the bar must follow the
                    // light theme: forcing the dark brand bar (and
                    // gradient below) under light-theme text made
                    // headings dark-on-dark and unreadable.
                    val onHome = darkTheme
                    Box(
                        modifier = when {
                            amoled -> Modifier.background(Color.Black)
                            onHome -> Modifier.background(
                                Brush.verticalGradient(
                                    listOf(Color(0xFF071826), Color(0xFF040D16)),
                                ),
                            )
                            else -> Modifier
                        },
                    ) {
                    NavigationBar(
                        containerColor = if (onHome) {
                            Color.Transparent
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                    ) {
                        val tabs = listOf(
                            Triple(AppTab.HOME, R.string.nav_home, TabIconKind.HOME),
                            Triple(
                                AppTab.DASHBOARD,
                                R.string.nav_dashboard,
                                TabIconKind.DASHBOARD,
                            ),
                            Triple(AppTab.LOG, R.string.nav_log, TabIconKind.LOG),
                            Triple(
                                AppTab.SETTINGS,
                                R.string.nav_settings,
                                TabIconKind.SETTINGS,
                            ),
                        )
                        tabs.forEach { (appTab, labelRes, iconKind) ->
                            val selected = tab == appTab
                            NavigationBarItem(
                                // Narrow/large-font: only the selected
                                // tab is labelled; four full labels
                                // clipped into each other there.
                                alwaysShowLabel = showAllNavLabels(
                                    LocalConfiguration.current.screenWidthDp,
                                    LocalDensity.current.fontScale,
                                ),
                                selected = selected,
                                onClick = { tab = appTab },
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (appTab == AppTab.SETTINGS &&
                                                updateAvailable != null
                                            ) Badge()
                                        },
                                    ) {
                                    val iconScale by animateFloatAsState(
                                        targetValue = if (selected) 1.15f else 1f,
                                        animationSpec = tween(motionMillis(200)),
                                        label = "tab-icon-scale",
                                    )
                                    Box(modifier = Modifier.scale(iconScale)) {
                                    TabIcon(
                                        kind = iconKind,
                                        color = when {
                                            onHome && selected -> Color(0xFF2EE6A8)
                                            onHome -> Color(0xFF9FB3C8)
                                            selected ->
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            else ->
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                    }
                                    }
                                },
                                label = {
                                    Text(
                                        stringResource(labelRes),
                                        maxLines = 1,
                                    )
                                },
                                colors = if (onHome) {
                                    NavigationBarItemDefaults.colors(
                                        selectedIconColor = Color(0xFF2EE6A8),
                                        selectedTextColor = Color(0xFF22C8F5),
                                        indicatorColor = Color(0xFF123A4A),
                                        unselectedIconColor = Color(0xFF9FB3C8),
                                        unselectedTextColor = Color(0xFF9FB3C8),
                                    )
                                } else {
                                    NavigationBarItemDefaults.colors(
                                        selectedIconColor =
                                            MaterialTheme.colorScheme.onPrimaryContainer,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor =
                                            MaterialTheme.colorScheme.primaryContainer,
                                        unselectedIconColor =
                                            MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor =
                                            MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                            )
                        }
                    }
                    }
                },
            ) { innerPadding ->
                // innerPadding carries the status-bar inset; applying it to
                // the whole column keeps the update banner below the
                // status bar on every tab (it previously sat at y=0,
                // overlapping the clock and icons).
                Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                AnimatedVisibility(
                    visible = updateAvailable != null,
                    enter = expandVertically(tween(motionMillis(250))) +
                        fadeIn(tween(motionMillis(250))),
                    exit = shrinkVertically(tween(motionMillis(200))) +
                        fadeOut(tween(motionMillis(200))),
                ) {
                updateAvailable?.let { version ->
                    androidx.compose.material3.Surface(
                        onClick = {
                            tab = AppTab.SETTINGS
                            openUpdateRequest++
                        },
                        color = Color(0xFF123A4A),
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.update_banner, version,
                            ),
                            color = Color(0xFF2EE6A8),
                            modifier = Modifier.padding(
                                horizontal = 20.dp, vertical = 12.dp,
                            ),
                        )
                    }
                }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                // Same teal family in both modes; the
                                // light stops keep light-theme text
                                // (dark on light) readable, where the
                                // forced dark gradient did not. AMOLED
                                // stays solid black.
                                if (amoled) {
                                    listOf(Color.Black, Color.Black)
                                } else if (darkTheme) {
                                    listOf(
                                        Color(0xFF0A2A33),
                                        Color(0xFF071826),
                                        Color(0xFF040D16),
                                    )
                                } else {
                                    listOf(
                                        Color(0xFFE3F0EE),
                                        Color(0xFFF7FAF9),
                                        Color(0xFFEDF4F1),
                                    )
                                },
                            ),
                        ),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                    // Resolved here: transitionSpec is not composable.
                    val tabEnterMillis = motionMillis(280)
                    val tabExitMillis = motionMillis(200)
                    AnimatedContent(
                        targetState = tab,
                        transitionSpec = {
                            // Slide toward the tapped tab; mirrored in RTL
                            // so motion follows the visual tab order.
                            val forward = targetState.ordinal > initialState.ordinal
                            val direction = if (forward xor rtl) 1 else -1
                            (slideInHorizontally(tween(tabEnterMillis)) { width -> direction * width / 4 } +
                                fadeIn(tween(tabEnterMillis))) togetherWith
                                (slideOutHorizontally(tween(tabEnterMillis)) { width -> -direction * width / 4 } +
                                    fadeOut(tween(tabExitMillis)))
                        },
                        label = "tab-transition",
                    ) { currentTab ->
                    when (currentTab) {
                        AppTab.HOME -> HomeScreen(
                            stats = stats,
                            caStatus = caStatus,
                            loadedRules = loadedRules,
                            onStart = { requestStart() },
                            onStop = { AdBlockVpnService.stop(context) },
                            onOpenSettings = { tab = AppTab.SETTINGS },
                            amoled = amoled,
                        )
                        AppTab.DASHBOARD -> DashboardScreen(
                            stats = stats,
                            loadedRules = loadedRules,
                        )
                        AppTab.LOG -> LogScreen(
                            stats = stats,
                            onShareDiagnostics = { shareDiagnostics() },
                            onAllowDomain = { domain ->
                                scope.launch(Dispatchers.IO) {
                                    FilterLists.addToAllowlist(context, domain)
                                    withContext(Dispatchers.Main) { refreshFilterState() }
                                }
                                Toast.makeText(
                                    context,
                                    R.string.log_allowed_toast,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                        )
                        AppTab.SETTINGS -> SettingsScreen(
                            stats = stats,
                            settings = settings,
                            onSettingsChange = { newSettings ->
                                val languageChanged =
                                    newSettings.language != settings.language
                                settings = newSettings
                                appSettings.save(newSettings)
                                if (languageChanged) {
                                    // Recreate so attachBaseContext re-wraps
                                    // the locale and every string/layout
                                    // direction flips consistently.
                                    onLanguageChanged()
                                }
                            },
                            caStatus = caStatus,
                            caBusy = caBusy,
                            onInspectionToggle = { enabled ->
                                caManager.inspectionEnabled = enabled
                                scope.launch { refreshCaStatus(false) }
                            },
                            onGenerateCa = {
                                runCaAction {
                                    withContext(Dispatchers.IO) { caManager.ensureCa() }
                                }
                            },
                            onRegenerateCa = {
                                runCaAction {
                                    withContext(Dispatchers.IO) {
                                        caManager.regenerateCa()
                                    }
                                }
                            },
                            onDeleteCa = {
                                runCaAction {
                                    withContext(Dispatchers.IO) { caManager.deleteCa() }
                                }
                            },
                            onRefreshCa = {
                                scope.launch { refreshCaStatus(forceTrustCheck = true) }
                            },
                            onInstallCa = { installCa() },
                            onExportPem = { exportPem() },
                            onOpenSecuritySettings = { openCertificateSettings() },
                            onOpenVpnSettings = { openVpnSettings() },
                            onOpenAppSettings = { openAppSettings() },
                            filterLists = filterLists,
                            listsUpdating = listsUpdating,
                            onListToggle = { id, enabled ->
                                scope.launch(Dispatchers.IO) {
                                    FilterLists.setEnabled(context, id, enabled)
                                    withContext(Dispatchers.Main) { refreshFilterState() }
                                }
                            },
                            onUpdateLists = {
                                if (!listsUpdating) {
                                    listsUpdating = true
                                    Toast.makeText(
                                        context,
                                        R.string.settings_lists_updating,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                    FilterLists.updateNow(context) { ok ->
                                        scope.launch(Dispatchers.Main) {
                                            listsUpdating = false
                                            refreshFilterState()
                                            Toast.makeText(
                                                context,
                                                if (ok) {
                                                    R.string.settings_lists_updated
                                                } else {
                                                    R.string.settings_lists_update_failed
                                                },
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }
                                }
                            },
                            userAllowlist = userAllowlist,
                            onAddAllowlist = { raw ->
                                scope.launch(Dispatchers.IO) {
                                    val added = FilterLists.addToAllowlist(context, raw)
                                    withContext(Dispatchers.Main) {
                                        refreshFilterState()
                                        if (added == null) {
                                            Toast.makeText(
                                                context,
                                                R.string.settings_allowlist_invalid,
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }
                                }
                            },
                            onRemoveAllowlist = { domain ->
                                scope.launch(Dispatchers.IO) {
                                    FilterLists.removeFromAllowlist(context, domain)
                                    withContext(Dispatchers.Main) { refreshFilterState() }
                                }
                            },
                            bypassApps = bypassApps,
                            excludedPackages = excludedPackages,
                            lockdownEnabled = stats.lockdownEnabled,
                            onBypassToggle = { pkg, excluded ->
                                val updated = AppBypass.toggled(
                                    excludedPackages, pkg, excluded,
                                )
                                excludedPackages = updated
                                AppBypass.saveExcluded(context, updated)
                                if (FilterStats.state.value.running) {
                                    // Debounce: toggling several apps in a
                                    // row rebuilds the tunnel once.
                                    bypassRestartJob?.cancel()
                                    bypassRestartJob = scope.launch {
                                        delay(2_500)
                                        runCatching {
                                            AdBlockVpnService.restart(context)
                                        }
                                        Toast.makeText(
                                            context,
                                            R.string.settings_bypass_applied,
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            },
                            exactAlarmsAllowed = exactAlarmsAllowed,
                            openUpdateRequest = openUpdateRequest,
                            onOpenUpdateConsumed = { openUpdateRequest = 0 },
                            onBackupImported = {
                                val imported = appSettings.load()
                                val languageChanged =
                                    imported.language != settings.language
                                settings = imported
                                refreshFilterState()
                                excludedPackages = AppBypass.loadExcluded(context)
                                bypassApps = null
                                scope.launch { refreshCaStatus(false) }
                                // Exclusions only take effect on a tunnel
                                // rebuild; schedule apply already ran.
                                if (FilterStats.state.value.running) {
                                    runCatching {
                                        AdBlockVpnService.restart(context)
                                    }
                                }
                                if (languageChanged) onLanguageChanged()
                            },
                        )
                    }
                    }
                }
                }
            }
        }
    }
}

/** Max UI refresh rate for traffic counters (see stats collector). */
private const val STATS_UI_THROTTLE_MS = 500L
