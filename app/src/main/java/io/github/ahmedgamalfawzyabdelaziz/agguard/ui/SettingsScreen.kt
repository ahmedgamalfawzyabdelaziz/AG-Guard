package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.ImageView
import io.github.ahmedgamalfawzyabdelaziz.agguard.backup.SettingsBackup
import io.github.ahmedgamalfawzyabdelaziz.agguard.backup.SettingsBackupData
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AppBypass
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterSchedule
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.ScheduleConfig
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.BypassApp
import io.github.ahmedgamalfawzyabdelaziz.agguard.R
import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CaStatus
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterListId
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterListStatus
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterLists
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.AppUpdater
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.UpdateChecker
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.UpdateDownload
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.UpdateFailure
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.UpdateInfo
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.InstallOutcome
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.DownloadButtonAction
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.downloadButtonAction
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.shouldAutoLaunchInstaller
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Date

/** Plain-language message for each update failure reason. */
internal fun updateFailureString(failure: UpdateFailure): Int = when (failure) {
    UpdateFailure.NETWORK -> R.string.update_fail_network
    UpdateFailure.HTTP -> R.string.update_fail_http
    UpdateFailure.TOO_LARGE -> R.string.update_fail_too_large
    UpdateFailure.BAD_RELEASE -> R.string.update_fail_bad_release
    UpdateFailure.CHECKSUM -> R.string.update_fail_checksum
    UpdateFailure.SIGNER_MISMATCH -> R.string.update_fail_signer
    UpdateFailure.NOT_NEWER -> R.string.update_fail_not_newer
    UpdateFailure.UNREADABLE_APK -> R.string.update_fail_unreadable
    UpdateFailure.STORAGE -> R.string.update_fail_storage
    UpdateFailure.INSTALL_LAUNCH -> R.string.update_fail_install_launch
    UpdateFailure.INSTALL_NOT_COMPLETED ->
        R.string.update_fail_install_not_completed
    UpdateFailure.UNSUPPORTED_ABI -> R.string.update_fail_unsupported_abi
    UpdateFailure.UNKNOWN -> R.string.update_fail_unknown
}

private enum class SettingsPage { HOME, FILTERS, FAMILY, HTTPS, BYPASS, SCHEDULE, BOOT, APPEARANCE, BACKUP, UPDATE, ABOUT }

/** Filter search: blank matches all, otherwise case-insensitive substring. */
internal fun matchesFilterQuery(name: String, query: String): Boolean =
    query.isBlank() || name.contains(query.trim(), ignoreCase = true)

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: UiSettings,
    onSettingsChange: (UiSettings) -> Unit,
    caStatus: CaStatus?,
    caBusy: Boolean,
    onInspectionToggle: (Boolean) -> Unit,
    onGenerateCa: () -> Unit,
    onRegenerateCa: () -> Unit,
    onDeleteCa: () -> Unit,
    onRefreshCa: () -> Unit,
    onInstallCa: () -> Unit,
    onExportPem: () -> Unit,
    onOpenSecuritySettings: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    filterLists: List<FilterListStatus>,
    listsUpdating: Boolean,
    onListToggle: (FilterListId, Boolean) -> Unit,
    onUpdateLists: () -> Unit,
    userAllowlist: List<String>,
    onAddAllowlist: (String) -> Unit,
    onRemoveAllowlist: (String) -> Unit,
    bypassApps: List<BypassApp>?,
    excludedPackages: Set<String>,
    lockdownEnabled: Boolean = false,
    onBypassToggle: (String, Boolean) -> Unit,
    exactAlarmsAllowed: Boolean = true,
    // Banner taps from the root: each increment opens the update
    // page (and shows live download progress there), from any tab
    // and from any settings sub-page.
    openUpdateRequest: Int = 0,
    onOpenUpdateConsumed: () -> Unit = {},
    stats: io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats.Snapshot =
        io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats.Snapshot(),
    onBackupImported: () -> Unit = {},
) {
    // Page + both scroll positions survive tab switches and activity
    // recreation (rotation, font-size change): returning from a
    // sub-page lands on the same settings-home position the user
    // left, never back at the top. Home and sub-pages keep SEPARATE
    // scroll states — one shared state reset on every page change
    // was the reported "back jumps to the top" defect.
    var page by rememberSaveable(
        stateSaver = androidx.compose.runtime.saveable.Saver<
            SettingsPage, String,
        >(
            save = { it.name },
            restore = {
                runCatching { SettingsPage.valueOf(it) }
                        .getOrDefault(SettingsPage.HOME)
            },
        ),
    ) { mutableStateOf(SettingsPage.HOME) }
    val homeScrollState = rememberSaveable(
        saver = androidx.compose.foundation.ScrollState.Saver,
    ) { androidx.compose.foundation.ScrollState(0) }
    val subScrollState = rememberSaveable(
        saver = androidx.compose.foundation.ScrollState.Saver,
    ) { androidx.compose.foundation.ScrollState(0) }
    // Which sub-page the sub scroll position belongs to: entering a
    // DIFFERENT sub-page starts at its top; re-entering the same one
    // (or returning home) keeps each position as left.
    var lastSubPageName by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(page) {
        if (page != SettingsPage.HOME && page.name != lastSubPageName) {
            lastSubPageName = page.name
            subScrollState.scrollTo(0)
        }
    }
    LaunchedEffect(openUpdateRequest) {
        if (openUpdateRequest > 0) {
            page = SettingsPage.UPDATE
            lastSubPageName = SettingsPage.UPDATE.name
            // Banner tap always lands at the update page top, even
            // when already on it.
            subScrollState.scrollTo(0)
            // Consume it so a later manual entry to Settings does
            // not jump to the update page again.
            onOpenUpdateConsumed()
        }
    }
    BackHandler(enabled = page != SettingsPage.HOME) { page = SettingsPage.HOME }
    var showRegenerateDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    // HTTPS-inspection consent: shown before first enabling/generating
    // when no CA exists yet. Session-scoped on purpose: if the process
    // dies between agreeing and generating, generation asks again.
    var showConsentDialog by remember { mutableStateOf(false) }
    var consentThenGenerate by remember { mutableStateOf(false) }
    var caConsentGiven by remember { mutableStateOf(false) }
    // Backup import that would turn inspection on waits here for
    // the same consent, with three explicit choices: import with
    // inspection, import without it, or cancel the import entirely
    // (nothing applied). Cancel never silently imports.
    var consentImportData by remember {
        mutableStateOf<SettingsBackupData?>(null)
    }
    // Every path that turns inspection on (toggle, preset undo,
    // backup import) goes through this gate: no consent, no opt-in.
    fun guardedInspectionToggle(turningOn: Boolean) {
        if (inspectionConsentNeeded(
                turningOn, caStatus?.generated == true, caConsentGiven,
            )
        ) {
            consentThenGenerate = false
            showConsentDialog = true
        } else {
            onInspectionToggle(turningOn)
        }
    }

    // Backup export/import via the system file picker (SAF): no storage
    // permission. Registered unconditionally; used from the backup page.
    val backupContext = LocalContext.current
    val backupScope = rememberCoroutineScope()
    var backupBusy by remember { mutableStateOf(false) }
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<SettingsBackupData?>(null) }
    val backupExported = stringResource(R.string.settings_backup_exported)
    val backupExportFailed = stringResource(R.string.settings_backup_export_failed)
    val backupFailed = stringResource(R.string.settings_backup_failed)
    val backupImported = stringResource(R.string.settings_backup_imported)
    fun applyImport(data: SettingsBackupData) {
        backupBusy = true
        backupScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    SettingsBackup.apply(backupContext, data)
                }.isSuccess
            }
            backupBusy = false
            backupStatus = if (ok) backupImported else backupFailed
            if (ok) onBackupImported()
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        backupBusy = true
        backupScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val json = SettingsBackup.encode(
                        SettingsBackup.collect(backupContext),
                    )
                    backupContext.contentResolver.openOutputStream(uri)
                        ?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                        ?: error("no output stream")
                }.isSuccess
            }
            backupBusy = false
            backupStatus = if (ok) backupExported else backupExportFailed
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        backupBusy = true
        backupScope.launch {
            val data = withContext(Dispatchers.IO) {
                runCatching {
                    // Bounded read (readNBytes is API 33+; minSdk is 26).
                    val bytes = backupContext.contentResolver
                        .openInputStream(uri)?.use { input ->
                            val buffer = ByteArray(SettingsBackup.MAX_BYTES + 1)
                            var total = 0
                            while (total < buffer.size) {
                                val read = input.read(
                                    buffer, total, buffer.size - total,
                                )
                                if (read < 0) break
                                total += read
                            }
                            buffer.copyOf(total)
                        } ?: error("no input stream")
                    if (bytes.size > SettingsBackup.MAX_BYTES) {
                        null
                    } else {
                        SettingsBackup.decode(String(bytes, Charsets.UTF_8))
                    }
                }.getOrNull()
            }
            backupBusy = false
            if (data == null) backupStatus = backupFailed else pendingImport = data
        }
    }

    Column(
        modifier = Modifier
            .screenContent()
            .fillMaxSize()
            .verticalScroll(
                if (page == SettingsPage.HOME) {
                    homeScrollState
                } else {
                    subScrollState
                },
            )
            .padding(
                horizontal = screenHorizontalPadding(),
                vertical = 20.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (page == SettingsPage.HOME) {
            Text(
                text = stringResource(R.string.nav_settings),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.settings_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PresetsCard(
                settings = settings,
                onSettingsChange = onSettingsChange,
                caStatus = caStatus,
                onInspectionToggle = { guardedInspectionToggle(it) },
                filterLists = filterLists,
                onListToggle = onListToggle,
            )
            SelfTestCard(stats = stats, settings = settings, caStatus = caStatus)
            SettingsGroupTitle(stringResource(R.string.settings_group_protection))
            SettingsEntry(
                stringResource(R.string.settings_filters_section),
                stringResource(R.string.settings_filters_entry_sub),
            ) { page = SettingsPage.FILTERS }
            SettingsEntry(
                stringResource(R.string.settings_cat_family),
                stringResource(R.string.settings_family_sub),
            ) { page = SettingsPage.FAMILY }
            SettingsEntry(
                stringResource(R.string.settings_https_section),
                stringResource(R.string.settings_https_section_sub),
            ) { page = SettingsPage.HTTPS }
            SettingsEntry(
                stringResource(R.string.settings_bypass_section),
                stringResource(R.string.settings_bypass_count, ltr(excludedPackages.size.toString())),
            ) { page = SettingsPage.BYPASS }
            SettingsEntry(
                stringResource(R.string.settings_schedule_section),
                stringResource(R.string.settings_schedule_entry_sub),
            ) { page = SettingsPage.SCHEDULE }
            SettingsGroupTitle(stringResource(R.string.settings_group_app))
            SettingsEntry(
                stringResource(R.string.settings_boot_section),
                stringResource(R.string.settings_boot_sub),
            ) { page = SettingsPage.BOOT }
            SettingsEntry(
                stringResource(R.string.settings_appearance_section),
                stringResource(R.string.settings_appearance_sub),
            ) { page = SettingsPage.APPEARANCE }
            SettingsEntry(
                stringResource(R.string.settings_backup_section),
                stringResource(R.string.settings_backup_entry_sub),
            ) { page = SettingsPage.BACKUP }
            SettingsEntry(
                stringResource(R.string.settings_update_section),
                stringResource(R.string.settings_update_sub),
            ) { page = SettingsPage.UPDATE }
            SettingsEntry(
                stringResource(R.string.settings_about_section),
                stringResource(R.string.settings_about_privacy),
            ) { page = SettingsPage.ABOUT }
        } else {
            TextButton(
                onClick = { page = SettingsPage.HOME },
                modifier = Modifier.heightIn(min = 52.dp),
            ) {
                Text(stringResource(R.string.settings_back))
            }
        }

        if (page == SettingsPage.FILTERS) {
        // -------------------------------------------------- filter lists
        SectionCard(
            title = stringResource(R.string.settings_filters_section),
            subtitle = stringResource(R.string.settings_protection_sub),
        ) {
            var filterQuery by rememberSaveable(key = "filterQuery") {
                mutableStateOf("")
            }
            OutlinedTextField(
                value = filterQuery,
                onValueChange = { filterQuery = it },
                label = { Text(stringResource(R.string.settings_filters_search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .semantics(mergeDescendants = true) {}
                    .toggleable(
                        value = settings.blockPopups,
                        role = Role.Switch,
                        onValueChange = {
                            onSettingsChange(settings.copy(blockPopups = it))
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_popups_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.settings_popups_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = settings.blockPopups, onCheckedChange = null)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .semantics(mergeDescendants = true) {}
                    .toggleable(
                        value = settings.blockQuic,
                        role = Role.Switch,
                        onValueChange = {
                            onSettingsChange(settings.copy(blockQuic = it))
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_quic_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.settings_quic_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = settings.blockQuic, onCheckedChange = null)
            }
            val categories = listOf(
                R.string.settings_cat_ads to setOf(
                    FilterListId.ADGUARD_BASE, FilterListId.LISTE_AR,
                    FilterListId.HAGEZI_POPUPADS,
                ),
                R.string.settings_cat_annoyances to setOf(
                    FilterListId.ADGUARD_POPUPS, FilterListId.ADGUARD_COOKIE,
                    FilterListId.ADGUARD_MOBILE_BANNERS,
                    FilterListId.ADGUARD_WIDGETS,
                    FilterListId.ADGUARD_OTHER_ANNOYANCES,
                    FilterListId.ADGUARD_SOCIAL,
                ),
                R.string.settings_cat_tracking to setOf(
                    FilterListId.TRACKING_PROTECTION,
                ),
                R.string.settings_cat_dns to setOf(
                    FilterListId.ADGUARD_DNS, FilterListId.STEVENBLACK,
                ),
                R.string.settings_cat_security to setOf(
                    FilterListId.BROWSING_SECURITY,
                ),
            )
            var anyFilterShown = false
            categories.forEach { (titleRes, ids) ->
                val shown = filterLists.filter {
                    it.id in ids && matchesFilterQuery(it.id.displayName, filterQuery)
                }
                if (shown.isEmpty()) return@forEach
                anyFilterShown = true
                Text(
                    text = stringResource(titleRes),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                if (titleRes == R.string.settings_cat_dns) {
                    Text(
                        text = stringResource(R.string.settings_dns_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                shown.forEach { status ->
                    FilterListRow(status = status, onToggle = onListToggle)
                }
            }
            if (!anyFilterShown) {
                Text(
                    text = stringResource(R.string.settings_filters_no_results),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(
                onClick = onUpdateLists,
                enabled = !listsUpdating,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                if (listsUpdating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Text(
                        text = "  " + stringResource(R.string.settings_lists_updating),
                    )
                } else {
                    Text(stringResource(R.string.settings_lists_update_now))
                }
            }
            if (listsUpdating) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.settings_lists_updating_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(R.string.settings_allowlist_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.settings_allowlist_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            var allowlistInput by rememberSaveable(key = "allowlistInput") {
                mutableStateOf("")
            }
            val stackAllowlist = rememberShouldStackRow()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = allowlistInput,
                    onValueChange = { allowlistInput = it },
                    label = { Text(stringResource(R.string.settings_allowlist_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                if (!stackAllowlist) {
                Button(
                    modifier = Modifier.heightIn(min = 52.dp),
                    onClick = {
                        if (allowlistInput.isNotBlank()) {
                            onAddAllowlist(allowlistInput)
                            allowlistInput = ""
                        }
                    },
                ) {
                    Text(stringResource(R.string.settings_allowlist_add))
                }
                }
            }
            if (stackAllowlist) {
                Button(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    onClick = {
                        if (allowlistInput.isNotBlank()) {
                            onAddAllowlist(allowlistInput)
                            allowlistInput = ""
                        }
                    },
                ) {
                    Text(stringResource(R.string.settings_allowlist_add))
                }
            }
            }
            userAllowlist.forEach { domain ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = ltr(domain),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = { onRemoveAllowlist(domain) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.settings_allowlist_remove))
                    }
                }
            }
        }


        }
        if (page == SettingsPage.FAMILY) {
        // ---------------------------------------------------- family safety
        SectionCard(
            title = stringResource(R.string.settings_cat_family),
            subtitle = stringResource(R.string.settings_family_sub),
        ) {
            filterLists.filter { it.id == FilterListId.HAGEZI_NSFW }
                .forEach { status ->
                    FilterListRow(status = status, onToggle = onListToggle)
                }
            Text(
                text = stringResource(R.string.settings_adult_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        }
        if (page == SettingsPage.HTTPS) {
        // ------------------------------------------------- HTTPS inspection
        SectionCard(
            title = stringResource(R.string.settings_https_section),
            subtitle = stringResource(R.string.settings_https_section_sub),
        ) {
            // The switch reads ON only with a certificate behind
            // it; after deletion it is OFF with the reason below,
            // never "on" over nothing.
            val inspectionChecked = inspectionToggleChecked(
                caStatus?.inspectionEnabled ?: false,
                caStatus?.generated == true,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .semantics(mergeDescendants = true) {}
                    .toggleable(
                        value = inspectionChecked,
                        role = Role.Switch,
                        onValueChange = { guardedInspectionToggle(it) },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_https_toggle),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(
                            if (caStatus != null && !caStatus.generated) {
                                R.string.settings_https_no_certificate
                            } else {
                                R.string.settings_https_toggle_sub
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = inspectionChecked,
                    onCheckedChange = null,
                )
            }
            Text(
                text = stringResource(R.string.settings_https_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            if (inspectionChecked) {
                OutlinedButton(
                    onClick = { onInspectionToggle(false) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Text(stringResource(R.string.settings_disable_inspection_now))
                }
            }
        }

        // ------------------------------------------------------------ CA
        SectionCard(
            title = stringResource(R.string.ca_section),
            subtitle = stringResource(R.string.ca_section_sub),
        ) {
            if (caStatus == null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.padding(2.dp))
                    Text(stringResource(R.string.common_loading))
                }
            } else {
                StatusRow(
                    text = stringResource(
                        if (caStatus.generated) {
                            R.string.ca_status_generated
                        } else {
                            R.string.ca_status_not_generated
                        },
                    ),
                    ok = caStatus.generated,
                )
                StatusRow(
                    text = stringResource(
                        if (caStatus.installedInTrustStore) {
                            R.string.ca_status_installed
                        } else {
                            R.string.ca_status_not_installed
                        },
                    ),
                    ok = caStatus.installedInTrustStore,
                )
                StatusRow(
                    text = stringResource(
                        if (caStatus.inspectionActive) {
                            R.string.ca_status_active
                        } else {
                            R.string.ca_status_inactive
                        },
                    ),
                    ok = caStatus.inspectionActive,
                )

                caStatus.fingerprintSha256?.let { fingerprint ->
                    Text(
                        text = stringResource(R.string.ca_fingerprint),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    SelectionContainer {
                        Text(
                            text = ltr(fingerprint),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
                caStatus.subject?.let { subject ->
                    Text(
                        text = stringResource(R.string.ca_subject, ltr(subject)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                caStatus.notAfterEpochMs?.let { notAfter ->
                    val date = DateFormat.getDateInstance(DateFormat.MEDIUM)
                        .format(Date(notAfter))
                    Text(
                        text = stringResource(R.string.ca_expires, ltr(date)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (caBusy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.padding(2.dp))
                        Text(stringResource(R.string.ca_busy))
                    }
                }

                if (!caStatus.generated) {
                    Button(
                        onClick = {
                            // Hard gate: no CA is ever generated before
                            // the consent explanation is confirmed.
                            if (caConsentGiven) {
                                onGenerateCa()
                            } else {
                                consentThenGenerate = true
                                showConsentDialog = true
                            }
                        },
                        enabled = !caBusy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Text(stringResource(R.string.ca_generate))
                    }
                } else {
                    Button(
                        onClick = onInstallCa,
                        enabled = !caBusy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Text(stringResource(R.string.ca_install))
                    }
                    OutlinedButton(
                        onClick = onExportPem,
                        enabled = !caBusy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Text(stringResource(R.string.ca_export_pem))
                    }
                    OutlinedButton(
                        onClick = onOpenSecuritySettings,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Text(stringResource(R.string.ca_open_security_settings))
                    }
                    AdaptivePair(
                        first = { pairModifier ->
                            OutlinedButton(
                                onClick = { showRegenerateDialog = true },
                                enabled = !caBusy,
                                modifier = pairModifier.heightIn(min = 52.dp),
                            ) {
                                Text(stringResource(R.string.ca_regenerate))
                            }
                        },
                        second = { pairModifier ->
                            OutlinedButton(
                                onClick = { showDeleteDialog = true },
                                enabled = !caBusy,
                                modifier = pairModifier.heightIn(min = 52.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.ca_delete),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        },
                    )
                }
                OutlinedButton(
                    onClick = onRefreshCa,
                    enabled = !caBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Text(stringResource(R.string.ca_refresh_status))
                }
            }
        }

        }
        if (page == SettingsPage.BYPASS) {
        // --------------------------------------- split tunneling (Phase 4)
        SectionCard(title = stringResource(R.string.settings_bypass_section)) {
            Text(
                text = stringResource(R.string.settings_bypass_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (lockdownEnabled && excludedPackages.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.settings_bypass_lockdown_warning),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                text = stringResource(R.string.settings_bypass_lockdown_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.settings_bypass_count,
                    ltr(excludedPackages.size.toString()),
                ),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            var bypassQuery by rememberSaveable(key = "bypassQuery") {
                mutableStateOf("")
            }
            OutlinedTextField(
                value = bypassQuery,
                onValueChange = { bypassQuery = it },
                label = { Text(stringResource(R.string.settings_bypass_search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (bypassApps == null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.padding(2.dp))
                    Text(stringResource(R.string.settings_bypass_loading))
                }
            } else {
                val filtered = remember(bypassApps, bypassQuery) {
                    bypassApps.filter { AppBypass.matches(it, bypassQuery) }
                }
                if (filtered.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_bypass_none),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // Bounded rendering: the full launcher list can be long;
                // excluded apps sort first and search narrows the rest.
                filtered.take(MAX_BYPASS_ROWS).forEach { app ->
                    val excluded = app.packageName in excludedPackages
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp)
                            .semantics(mergeDescendants = true) {}
                            .toggleable(
                                value = excluded,
                                role = Role.Switch,
                                onValueChange = { onBypassToggle(app.packageName, it) },
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AppIcon(packageName = app.packageName)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = app.label,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = ltr(app.packageName),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(
                                    if (excluded) {
                                        R.string.settings_excluded_on
                                    } else {
                                        R.string.settings_excluded_off
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (excluded) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        Switch(checked = excluded, onCheckedChange = null)
                    }
                }
                if (filtered.size > MAX_BYPASS_ROWS) {
                    Text(
                        text = stringResource(
                            R.string.settings_bypass_more,
                            ltr(MAX_BYPASS_ROWS.toString()),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        }
        if (page == SettingsPage.BOOT) {
        // ------------------------------------------------- start on boot
        SectionCard(
            title = stringResource(R.string.settings_boot_section),
            subtitle = stringResource(R.string.settings_boot_sub),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .semantics(mergeDescendants = true) {}
                    .toggleable(
                        value = settings.startOnBoot,
                        role = Role.Switch,
                        onValueChange = {
                            onSettingsChange(settings.copy(startOnBoot = it))
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_start_on_boot),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.settings_start_on_boot_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = settings.startOnBoot, onCheckedChange = null)
            }
            Text(
                text = stringResource(R.string.settings_always_on_title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.settings_always_on_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onOpenVpnSettings,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Text(stringResource(R.string.settings_open_vpn_settings))
            }
            Text(
                text = stringResource(R.string.settings_battery_title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.settings_battery_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onOpenAppSettings,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Text(stringResource(R.string.settings_open_app_settings))
            }
        }

        }
        if (page == SettingsPage.APPEARANCE) {
        // ------------------------------------------------------ appearance
        SectionCard(
            title = stringResource(R.string.settings_appearance_section),
            subtitle = stringResource(R.string.settings_appearance_sub),
        ) {
            Text(
                text = stringResource(R.string.settings_language),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    modifier = Modifier.heightIn(min = 48.dp),
                    selected = settings.language == AppLanguage.ARABIC,
                    onClick = {
                        onSettingsChange(settings.copy(language = AppLanguage.ARABIC))
                    },
                    label = { Text(stringResource(R.string.language_arabic)) },
                )
                FilterChip(
                    modifier = Modifier.heightIn(min = 48.dp),
                    selected = settings.language == AppLanguage.ENGLISH,
                    onClick = {
                        onSettingsChange(settings.copy(language = AppLanguage.ENGLISH))
                    },
                    label = { Text(stringResource(R.string.language_english)) },
                )
            }

            Text(
                text = stringResource(R.string.settings_theme),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val themeOptions = listOf(
                    ThemeMode.SYSTEM to R.string.theme_system,
                    ThemeMode.LIGHT to R.string.theme_light,
                    ThemeMode.DARK to R.string.theme_dark,
                    ThemeMode.AMOLED to R.string.theme_amoled,
                )
                themeOptions.forEach { (mode, labelRes) ->
                    FilterChip(
                    modifier = Modifier.heightIn(min = 48.dp),
                        selected = settings.themeMode == mode,
                        onClick = { onSettingsChange(settings.copy(themeMode = mode)) },
                        label = { Text(stringResource(labelRes)) },
                    )
                }
            }

            // The old dynamic-color switch is gone: the theme never
            // applied it (fixed brand identity), so the switch lied.
            // The stored preference stays for backup compatibility.
            Text(
                text = stringResource(R.string.settings_font_size),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.settings_font_size_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val fontOptions = listOf(
                    AppFontSize.SMALL to R.string.font_size_small,
                    AppFontSize.DEFAULT to R.string.font_size_default,
                    AppFontSize.LARGE to R.string.font_size_large,
                    AppFontSize.LARGER to R.string.font_size_larger,
                )
                fontOptions.forEach { (size, labelRes) ->
                    FilterChip(
                        modifier = Modifier.heightIn(min = 48.dp),
                        selected = settings.fontSize == size,
                        onClick = {
                            onSettingsChange(settings.copy(fontSize = size))
                        },
                        label = { Text(stringResource(labelRes)) },
                    )
                }
            }
        }

        }
        if (page == SettingsPage.UPDATE) {
        // ------------------------------------------------------- app update
        SectionCard(
            title = stringResource(R.string.settings_update_section),
            subtitle = stringResource(R.string.settings_update_sub),
        ) {
            val ctx = LocalContext.current
            val scope = rememberCoroutineScope()
            var status by remember { mutableStateOf<String?>(null) }
            var available by remember { mutableStateOf<UpdateInfo?>(null) }
            var checkingNow by remember { mutableStateOf(false) }
            var needPermission by remember { mutableStateOf(false) }
            var installLaunchFailed by remember { mutableStateOf(false) }
            // Restored from storage: a failure (above all an
            // installer that refused) survives leaving this page
            // and process death, with its send-log button, until a
            // new attempt or a real success clears it.
            var lastFailure by remember {
                mutableStateOf(UpdateChecker.displayedFailure(ctx))
            }
            // The download itself lives in app scope (UpdateDownload),
            // so leaving this page neither cancels it nor loses
            // progress; this screen only observes its state.
            val downloadState by UpdateDownload.state.collectAsState()
            val running = downloadState as? UpdateDownload.State.Running
            val ready = downloadState as? UpdateDownload.State.Ready
            val busy = checkingNow || running != null
            val downloadProgress = running?.takeIf { it.total > 0 }
                ?.let { (it.downloaded.toFloat() / it.total).coerceIn(0f, 1f) }
            val currentVersion = remember(ctx) {
                runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }
                    .getOrNull() ?: "0"
            }
            Text(
                text = stringResource(
                    R.string.settings_current_version,
                    ltr(currentVersion),
                ),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            val checking = stringResource(R.string.settings_update_checking)
            val latest = stringResource(R.string.settings_update_latest)
            val downloading = stringResource(R.string.settings_update_downloading)
            val sendLogLabel = stringResource(R.string.settings_update_send_log)
            fun check() {
                if (busy) return
                checkingNow = true; status = checking
                scope.launch {
                    when (val result = withContext(Dispatchers.IO) {
                        AppUpdater.checkResult(currentVersion)
                    }) {
                        is AppUpdater.CheckResult.Available -> {
                            available = result.info
                            UpdateChecker.recordResult(ctx, result.info)
                            // Re-finding the failed version keeps its
                            // failure; a newer one clears it.
                            lastFailure =
                                UpdateChecker.displayedFailure(ctx)
                            status = null
                        }
                        AppUpdater.CheckResult.Latest -> {
                            available = null
                            UpdateChecker.recordResult(ctx, null)
                            lastFailure = null
                            installLaunchFailed = false
                            status = latest
                        }
                        is AppUpdater.CheckResult.Failed -> {
                            // Keep any known update; show the reason.
                            // A stored install failure is never
                            // overwritten by this transient check
                            // failure: it stays the displayed one,
                            // with its send-log button.
                            UpdateChecker.recordFailure(
                                ctx, "check", result.failure,
                                httpCode = result.httpCode,
                            )
                            lastFailure =
                                UpdateChecker.displayedFailure(ctx)
                                    ?: result.failure
                            status = ctx.getString(
                                updateFailureString(result.failure),
                            )
                        }
                    }
                    checkingNow = false
                }
            }
            fun launchInstaller() {
                val target = ready ?: return
                if (!target.apk.exists()) {
                    // Verified file was cleared from cache: drop the
                    // stale Ready state so it can be downloaded again
                    // instead of retrying a missing file forever.
                    UpdateDownload.reset()
                    installLaunchFailed = false
                    lastFailure = UpdateFailure.UNREADABLE_APK
                    status = ctx.getString(R.string.update_fail_missing_file)
                    UpdateChecker.recordFailure(
                        ctx, "install", UpdateFailure.UNREADABLE_APK,
                        toVersion = target.version,
                        variant = target.variant,
                    )
                    return
                }
                if (!AppUpdater.canInstall(ctx)) {
                    needPermission = true
                    return
                }
                needPermission = false
                // Recorded before launching: if the installer then
                // refuses/blocks/is cancelled and the old version
                // is still installed on return, that is detected
                // and shown with the send-log button instead of
                // silently returning to the install button.
                UpdateChecker.recordInstallAttempt(
                    ctx, target.version, target.variant,
                )
                lastFailure = null
                status = null
                runCatching {
                    ctx.startActivity(AppUpdater.installIntent(ctx, target.apk))
                }.onSuccess {
                    installLaunchFailed = false
                }.onFailure {
                    UpdateChecker.clearPendingInstall(ctx)
                    installLaunchFailed = true
                    lastFailure = UpdateFailure.INSTALL_LAUNCH
                    UpdateChecker.recordFailure(
                        ctx, "install", UpdateFailure.INSTALL_LAUNCH,
                        toVersion = target.version,
                        variant = target.variant,
                    )
                }
            }
            fun shareDiagnostics(failure: UpdateFailure) {
                // One tap to the system share sheet with the .txt
                // attached; the user picks the recipient and reviews
                // before anything is sent. No automatic upload.
                scope.launch {
                    val file = withContext(Dispatchers.IO) {
                        AppLog.writeReportFile(ctx)
                    }
                    if (file == null) {
                        status = ctx.getString(R.string.update_fail_unknown)
                        return@launch
                    }
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        ctx, "${ctx.packageName}.fileprovider", file,
                    )
                    val send = android.content.Intent(
                        android.content.Intent.ACTION_SEND,
                    ).apply {
                        type = "text/plain"
                        putExtra(
                            android.content.Intent.EXTRA_SUBJECT,
                            "AG-Guard diagnostics",
                        )
                        putExtra(
                            android.content.Intent.EXTRA_TEXT,
                            ctx.getString(
                                R.string.settings_update_share_text,
                                currentVersion,
                                Build.MODEL ?: "-",
                                ctx.getString(updateFailureString(failure)),
                            ),
                        )
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        addFlags(
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                    runCatching {
                        ctx.startActivity(
                            android.content.Intent.createChooser(send, sendLogLabel),
                        )
                    }.onFailure {
                        status = ctx.getString(R.string.update_fail_unknown)
                    }
                }
            }
            // Judges any recorded install attempt against the
            // version now installed and refreshes the displayed
            // failure. Runs on entry and on every return to the
            // foreground (back from the system installer, share
            // sheet closed, background, rotation) -- but those
            // returns never auto-launch the installer.
            fun resolveAndRefresh() {
                when (UpdateChecker.resolvePendingInstall(ctx)) {
                    InstallOutcome.NOT_COMPLETED -> {
                        installLaunchFailed = false
                        lastFailure =
                            UpdateFailure.INSTALL_NOT_COMPLETED
                        status = ctx.getString(
                            R.string.update_fail_install_not_completed,
                        )
                    }
                    InstallOutcome.SUCCEEDED -> {
                        installLaunchFailed = false
                        lastFailure = null
                    }
                    InstallOutcome.NONE -> {
                        lastFailure =
                            UpdateChecker.displayedFailure(ctx)
                    }
                }
            }
            val lifecycle = (ctx as? ComponentActivity)?.lifecycle
            LaunchedEffect(lifecycle) {
                if (lifecycle == null) {
                    resolveAndRefresh()
                } else {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        resolveAndRefresh()
                    }
                }
            }
            // Auto-open the installer only at its intended
            // moment: this page is entered with a verified
            // download ready, or a download completes while the
            // page is open (ready version changes). Never on a
            // mere foreground return, never over a recorded
            // install failure, and never for a version a newer
            // known release has superseded.
            LaunchedEffect(ready?.version) {
                resolveAndRefresh()
                val target = ready
                val latestKnown = listOfNotNull(
                    available?.version,
                    UpdateChecker.cachedAvailable(ctx),
                ).maxWithOrNull { a, b ->
                    AppUpdater.compareVersions(a, b)
                }
                if (target != null && shouldAutoLaunchInstaller(
                        target.version,
                        UpdateChecker.pendingInstallTo(ctx),
                        UpdateChecker.persistedFailure(ctx),
                        UpdateChecker.persistedFailureTo(ctx),
                        latestKnown,
                    )
                ) {
                    launchInstaller()
                }
            }
            // The daily auto-check runs on app open / while filtering
            // (UpdateChecker); here we only surface its cached result so
            // the download button is ready without another request.
            LaunchedEffect(Unit) {
                // Process may have died during the installer:
                // bring back the verified download (manual
                // install button) before anything else. The
                // stored failure still blocks auto-launch.
                withContext(Dispatchers.IO) {
                    UpdateDownload.restoreReadyIfVerified(ctx)
                }
                val cached = UpdateChecker.cachedAvailable(ctx)
                if (cached != null && available == null) {
                    status = null
                    check()
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .semantics(mergeDescendants = true) {}
                    .toggleable(
                        value = settings.autoUpdateCheck,
                        role = Role.Switch,
                        onValueChange = {
                            onSettingsChange(settings.copy(autoUpdateCheck = it))
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_update_auto),
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.settings_update_auto_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = settings.autoUpdateCheck, onCheckedChange = null)
            }
            if (busy) {
                val fraction = downloadProgress
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            when {
                running != null -> Text(
                    if (running.total > 0) stringResource(
                        R.string.settings_update_progress,
                        (running.downloaded * 100 / running.total).toInt(),
                        formatSpeed(running.speedBytesPerSec),
                    ) else downloading,
                    style = MaterialTheme.typography.bodySmall,
                )
                downloadState is UpdateDownload.State.Failed -> Text(
                    stringResource(
                        updateFailureString(
                            (downloadState as UpdateDownload.State.Failed).failure,
                        ),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                installLaunchFailed -> Text(
                    stringResource(R.string.update_fail_install_launch),
                    style = MaterialTheme.typography.bodySmall,
                )
                checkingNow -> status?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
                // A restored failure (e.g. the installer refused)
                // stays readable here, not just its send button.
                lastFailure != null -> Text(
                    stringResource(updateFailureString(lastFailure!!)),
                    style = MaterialTheme.typography.bodySmall,
                )
                else -> status?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (ready != null) {
                Button(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    onClick = { launchInstaller() },
                ) { Text(stringResource(R.string.settings_update_install_now)) }
            }
            val failedState = downloadState as? UpdateDownload.State.Failed
            val shareFailure = failedState?.failure ?: lastFailure
            if (shareFailure != null) {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    onClick = { shareDiagnostics(shareFailure) },
                ) { Text(stringResource(R.string.settings_update_send_log)) }
                Text(
                    stringResource(R.string.settings_update_send_log_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (running != null) {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    onClick = { UpdateDownload.cancel() },
                ) { Text(stringResource(R.string.settings_update_cancel)) }
            }
            available?.let { info ->
                Text(stringResource(R.string.settings_update_available, ltr(info.version)),
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Button(enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), onClick = {
                    if (!AppUpdater.canInstall(ctx)) { needPermission = true; return@Button }
                    needPermission = false
                    when (downloadButtonAction(
                        ready?.version, info.version,
                    )) {
                        // Already downloaded and verified: open
                        // the installer for it. Starting a
                        // download here would be kept as-is,
                        // doing nothing while hiding the failure.
                        DownloadButtonAction.LAUNCH_INSTALLER ->
                            launchInstaller()
                        DownloadButtonAction.START_DOWNLOAD -> {
                            // New attempt: the old failure no
                            // longer applies.
                            lastFailure = null
                            installLaunchFailed = false
                            status = null
                            UpdateDownload.start(ctx, info)
                        }
                    }
                }) { Text(stringResource(R.string.settings_update_download_install)) }
            }
            if (needPermission) {
                Text(stringResource(R.string.settings_update_unknown_sources),
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), onClick = {
                    runCatching {
                        ctx.startActivity(AppUpdater.unknownSourcesIntent(ctx))
                    }.onFailure {
                        lastFailure = UpdateFailure.INSTALL_LAUNCH
                        status = ctx.getString(R.string.update_fail_install_launch)
                        UpdateChecker.recordFailure(
                            ctx, "install", UpdateFailure.INSTALL_LAUNCH,
                            toVersion = available?.version,
                            variant = available?.variant ?: "",
                        )
                    }
                }) { Text(stringResource(R.string.settings_update_open_settings)) }
            }
            OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                onClick = { check() }) {
                Text(stringResource(R.string.settings_update_check))
            }
        }

        }
        if (page == SettingsPage.SCHEDULE) {
        // ------------------------------------------------- scheduled filtering
        SectionCard(
            title = stringResource(R.string.settings_schedule_section),
            subtitle = stringResource(R.string.settings_schedule_sub),
        ) {
            val ctx = LocalContext.current
            var schedule by remember { mutableStateOf(FilterSchedule.load(ctx)) }
            var pickingStart by remember { mutableStateOf<Boolean?>(null) }
            fun updateSchedule(new: ScheduleConfig) {
                schedule = new
                // Applies immediately: arms the boundary alarm and
                // starts/stops filtering to match the window now.
                FilterSchedule.save(ctx, new)
            }
            SettingSwitchRow(
                title = stringResource(R.string.settings_schedule_toggle),
                subtitle = stringResource(R.string.settings_schedule_toggle_sub),
                checked = schedule.enabled,
                onCheckedChange = { updateSchedule(schedule.copy(enabled = it)) },
            )
            if (schedule.enabled) {
                val now = LocalDateTime.now()
                Text(
                    text = stringResource(
                        if (FilterSchedule.isActiveAt(schedule, now)) {
                            R.string.settings_schedule_active_now
                        } else {
                            R.string.settings_schedule_inactive_now
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                FilterSchedule.nextTransitionAfter(schedule, now)?.let { next ->
                    val formatted = DateFormat.getDateTimeInstance(
                        DateFormat.MEDIUM, DateFormat.SHORT,
                    ).format(Date.from(next.atZone(ZoneId.systemDefault()).toInstant()))
                    Text(
                        text = stringResource(
                            R.string.settings_schedule_next, ltr(formatted),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!exactAlarmsAllowed) {
                    Text(
                        text = stringResource(R.string.settings_schedule_exact_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.settings_schedule_exact_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                ctx.startActivity(
                                    FilterSchedule.exactAlarmSettingsIntent(ctx),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Text(stringResource(R.string.settings_schedule_exact_button))
                    }
                }
            }
            AdaptivePair(
                first = { pairModifier ->
                    OutlinedButton(
                        onClick = { pickingStart = true },
                        modifier = pairModifier.heightIn(min = 56.dp),
                    ) {
                        Text(
                            stringResource(R.string.settings_schedule_start) +
                                "  " + ltr(formatMinute(schedule.startMinute)),
                        )
                    }
                },
                second = { pairModifier ->
                    OutlinedButton(
                        onClick = { pickingStart = false },
                        modifier = pairModifier.heightIn(min = 56.dp),
                    ) {
                        Text(
                            stringResource(R.string.settings_schedule_end) +
                                "  " + ltr(formatMinute(schedule.endMinute)),
                        )
                    }
                },
            )
            Text(
                text = stringResource(R.string.settings_schedule_days),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            val dayLabels = listOf(
                R.string.day_mon, R.string.day_tue, R.string.day_wed,
                R.string.day_thu, R.string.day_fri, R.string.day_sat,
                R.string.day_sun,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                dayLabels.forEachIndexed { index, labelRes ->
                    val selected = schedule.daysMask and (1 shl index) != 0
                    FilterChip(
                        modifier = Modifier.heightIn(min = 48.dp),
                        selected = selected,
                        onClick = {
                            val newMask = schedule.daysMask xor (1 shl index)
                            // At least one day must stay selected.
                            if (newMask != 0) {
                                updateSchedule(schedule.copy(daysMask = newMask))
                            }
                        },
                        label = { Text(stringResource(labelRes)) },
                    )
                }
            }
            Text(
                text = stringResource(R.string.settings_schedule_overnight),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            pickingStart?.let { isStart ->
                val initial = if (isStart) schedule.startMinute else schedule.endMinute
                key(isStart, initial) {
                    val pickerState = rememberTimePickerState(
                        initialHour = initial / 60,
                        initialMinute = initial % 60,
                        is24Hour = true,
                    )
                    AlertDialog(
                        onDismissRequest = { pickingStart = null },
                        title = {
                            Text(
                                stringResource(
                                    if (isStart) {
                                        R.string.settings_schedule_start
                                    } else {
                                        R.string.settings_schedule_end
                                    },
                                ),
                            )
                        },
                        text = {
                            // The dial needs ~380dp of height; on a
                            // short/landscape screen or at large font
                            // it clips, so offer typed input there.
                            val shortScreen =
                                LocalConfiguration.current.screenHeightDp < 600
                            if (shortScreen || rememberShouldStackRow()) {
                                TimeInput(state = pickerState)
                            } else {
                                TimePicker(state = pickerState)
                            }
                        },
                        confirmButton = {
                            TextButton(
                                modifier = Modifier.heightIn(min = 48.dp),
                                onClick = {
                                val minute = pickerState.hour * 60 + pickerState.minute
                                updateSchedule(
                                    if (isStart) {
                                        schedule.copy(startMinute = minute)
                                    } else {
                                        schedule.copy(endMinute = minute)
                                    },
                                )
                                pickingStart = null
                            }) { Text(stringResource(R.string.action_ok)) }
                        },
                        dismissButton = {
                            TextButton(
                                modifier = Modifier.heightIn(min = 48.dp),
                                onClick = { pickingStart = null },
                            ) {
                                Text(stringResource(R.string.action_cancel))
                            }
                        },
                    )
                }
            }
        }

        }
        if (page == SettingsPage.BACKUP) {
        // ------------------------------------------------- backup / restore
        SectionCard(
            title = stringResource(R.string.settings_backup_section),
            subtitle = stringResource(R.string.settings_backup_sub),
        ) {
            if (backupBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            backupStatus?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
            Button(
                onClick = { exportLauncher.launch("ag-guard-settings.json") },
                enabled = !backupBusy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Text(stringResource(R.string.settings_backup_export))
            }
            OutlinedButton(
                onClick = {
                    importLauncher.launch(
                        arrayOf(
                            "application/json", "text/plain",
                            "application/octet-stream",
                        ),
                    )
                },
                enabled = !backupBusy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Text(stringResource(R.string.settings_backup_import))
            }
        }

        }
        if (page == SettingsPage.ABOUT) {
        // ---------------------------------------------------------- about
        SectionCard(title = stringResource(R.string.settings_about_section)) {
            val context = LocalContext.current
            val version = remember(context) {
                runCatching {
                    context.packageManager
                        .getPackageInfo(context.packageName, 0).versionName
                }.getOrNull() ?: "?"
            }
            Text(
                text = stringResource(R.string.settings_current_version, ltr(version)),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.settings_about_privacy),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.settings_about_text),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        }
    }

    if (showConsentDialog) {
        // One handler for the three import choices, so the labels
        // and their effects cannot drift apart: cancel applies
        // nothing at all.
        fun consentImportChoice(choice: ConsentImportChoice) {
            showConsentDialog = false
            val data = consentImportData
            consentImportData = null
            val flag = consentImportInspectionFlag(choice)
            if (data != null && flag != null) {
                if (flag) caConsentGiven = true
                applyImport(data.copy(inspectionEnabled = flag))
            }
        }
        AlertDialog(
            // Dismissing (outside tap / back) is a true cancel:
            // a pending import is dropped, never applied.
            onDismissRequest = {
                consentImportChoice(ConsentImportChoice.CANCEL_IMPORT)
            },
            title = { Text(stringResource(R.string.ca_consent_title)) },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.ca_consent_body))
                    if (consentImportData != null) {
                        Text(
                            stringResource(
                                R.string.settings_backup_import_consent_note,
                            ),
                        )
                        TextButton(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            onClick = {
                                consentImportChoice(
                                    ConsentImportChoice
                                        .IMPORT_WITHOUT_INSPECTION,
                                )
                            },
                        ) {
                            Text(
                                stringResource(
                                    R.string
                                        .settings_backup_import_without_inspection,
                                ),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        if (consentImportData != null) {
                            consentImportChoice(
                                ConsentImportChoice.IMPORT_WITH_INSPECTION,
                            )
                        } else {
                            showConsentDialog = false
                            caConsentGiven = true
                            onInspectionToggle(true)
                            if (consentThenGenerate) onGenerateCa()
                        }
                    },
                ) {
                    Text(
                        stringResource(
                            when {
                                consentImportData != null ->
                                    R.string.ca_consent_confirm_import
                                consentThenGenerate ->
                                    R.string.ca_consent_confirm_create
                                else -> R.string.ca_consent_confirm_enable
                            },
                        ),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        consentImportChoice(
                            ConsentImportChoice.CANCEL_IMPORT,
                        )
                    },
                ) {
                    Text(
                        stringResource(
                            if (consentImportData != null) {
                                R.string.settings_backup_cancel_import
                            } else {
                                R.string.action_cancel
                            },
                        ),
                    )
                }
            },
        )
    }

    if (showRegenerateDialog) {
        AlertDialog(
            onDismissRequest = { showRegenerateDialog = false },
            title = { Text(stringResource(R.string.ca_regenerate_title)) },
            text = { DialogScrollText(stringResource(R.string.ca_regenerate_body)) },
            confirmButton = {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        showRegenerateDialog = false
                        onRegenerateCa()
                    },
                ) {
                    Text(stringResource(R.string.ca_regenerate))
                }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = { showRegenerateDialog = false },
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    pendingImport?.let { data ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text(stringResource(R.string.settings_backup_confirm_title)) },
            text = { DialogScrollText(stringResource(R.string.settings_backup_confirm_body)) },
            confirmButton = {
                TextButton(
                    enabled = !backupBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        pendingImport = null
                        if (data.inspectionEnabled &&
                            caStatus?.inspectionEnabled != true &&
                            !caConsentGiven
                        ) {
                            // Restoring must not silently opt into
                            // inspection: same consent as enabling.
                            consentImportData = data
                            consentThenGenerate = false
                            showConsentDialog = true
                        } else {
                            applyImport(data)
                        }
                    },
                ) {
                    Text(stringResource(R.string.settings_backup_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = { pendingImport = null },
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.ca_delete_title)) },
            text = { DialogScrollText(stringResource(R.string.ca_delete_body)) },
            confirmButton = {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        showDeleteDialog = false
                        caConsentGiven = false
                        onDeleteCa()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.ca_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = { showDeleteDialog = false },
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

/**
 * Two actions side by side when they fit, stacked full-width when
 * narrow/large-font would squeeze their labels. Each action receives
 * the modifier to apply (weight in a row, full width stacked).
 */
@Composable
private fun AdaptivePair(
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    if (rememberShouldStackRow()) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            first(Modifier.fillMaxWidth())
            second(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            first(Modifier.weight(1f))
            second(Modifier.weight(1f))
        }
    }
}

/** Dialog body that scrolls internally instead of clipping its
 *  buttons off a short screen at large font sizes. */
@Composable
private fun DialogScrollText(text: String) {
    Text(
        text = text,
        modifier = Modifier
            .heightIn(max = 420.dp)
            .verticalScroll(rememberScrollState()),
    )
}

@Composable
private fun SettingsGroupTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
    )
}

/** One tappable settings-home entry; whole card is the touch target. */
@Composable
private fun SettingsEntry(title: String, subtitle: String, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp)
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button, onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Chevron points toward the end edge: mirrored in RTL.
            Text(
                if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
                    "‹"
                } else {
                    "›"
                },
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One filter-list toggle row (protection categories + family safety). */
@Composable
private fun FilterListRow(
    status: FilterListStatus,
    onToggle: (FilterListId, Boolean) -> Unit,
) {
    val title = if (status.id == FilterListId.HAGEZI_NSFW) {
        stringResource(R.string.settings_adult_title)
    } else {
        ltr(status.id.displayName)
    }
    val subtitle = buildString {
        append(
            if (status.downloaded) {
                stringResource(
                    R.string.settings_list_status,
                    ltr(status.ruleCount.toString()),
                    ltr(
                        DateFormat.getDateTimeInstance(
                            DateFormat.MEDIUM,
                            DateFormat.SHORT,
                        ).format(Date(status.lastUpdatedEpochMs)),
                    ),
                )
            } else {
                stringResource(R.string.settings_list_not_downloaded)
            },
        )
        if (status.id.key in FilterLists.degradedLists) {
            append("\n")
            append(stringResource(R.string.settings_list_degraded))
        }
    }
    SettingSwitchRow(
        title = title,
        subtitle = subtitle,
        checked = status.enabled,
        onCheckedChange = { onToggle(status.id, it) },
    )
}

private const val MAX_BYPASS_ROWS = 60

/**
 * App icon loaded off the main thread: getApplicationIcon is an IPC +
 * decode, and doing it synchronously for up to 60 rows during
 * composition froze Settings entry/scrolling (v0.4.2 lag report).
 */
// Small LRU of loaded app icons: scrolling/searching the bypass list
// re-decoded every icon through IPC each time a row recomposed.
// Bounded (48 drawables) and cleared on memory trim; icons are
// rebuildable, so dropping them never affects blocking.
private val appIconCache =
    object : LinkedHashMap<String, android.graphics.drawable.Drawable>(
        16, 0.75f, true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, android.graphics.drawable.Drawable>?,
        ): Boolean = size > 48
    }

internal fun clearAppIconCache() {
    synchronized(appIconCache) { appIconCache.clear() }
}

@Composable
private fun AppIcon(packageName: String) {
    val context = LocalContext.current
    val icon by androidx.compose.runtime.produceState<android.graphics.drawable.Drawable?>(
        initialValue = synchronized(appIconCache) {
            appIconCache[packageName]
        },
        packageName,
    ) {
        if (value == null) {
            value = kotlinx.coroutines.withContext(
                kotlinx.coroutines.Dispatchers.IO,
            ) {
                runCatching {
                    context.packageManager.getApplicationIcon(packageName)
                }.getOrNull()?.also { loaded ->
                    synchronized(appIconCache) {
                        appIconCache[packageName] = loaded
                    }
                }
            }
        }
    }
    AndroidView(
        factory = { ctx -> ImageView(ctx) },
        update = { view -> view.setImageDrawable(icon) },
        modifier = Modifier.size(36.dp),
    )
}

/** Minutes after midnight as HH:MM (24h, locale-independent digits). */
private fun formatMinute(minute: Int): String =
    "%02d:%02d".format(minute / 60, minute % 60)
