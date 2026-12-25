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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.UpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Date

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
    var page by remember { mutableStateOf(SettingsPage.HOME) }
    val scrollState = rememberScrollState()
    LaunchedEffect(openUpdateRequest) {
        if (openUpdateRequest > 0) {
            page = SettingsPage.UPDATE
            // Consume it so a later manual entry to Settings does
            // not jump to the update page again.
            onOpenUpdateConsumed()
        }
    }
    // Keyed on the request too: tapping the banner while already on
    // the update page scrolls back to its top instead of no-op.
    LaunchedEffect(page, openUpdateRequest) { scrollState.scrollTo(0) }
    BackHandler(enabled = page != SettingsPage.HOME) { page = SettingsPage.HOME }
    var showRegenerateDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }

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
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp, vertical = 20.dp),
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
                onInspectionToggle = onInspectionToggle,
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
            var filterQuery by remember { mutableStateOf("") }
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
            var allowlistInput by remember { mutableStateOf("") }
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .semantics(mergeDescendants = true) {}
                    .toggleable(
                        value = caStatus?.inspectionEnabled ?: true,
                        role = Role.Switch,
                        onValueChange = onInspectionToggle,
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
                        text = stringResource(R.string.settings_https_toggle_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = caStatus?.inspectionEnabled ?: true,
                    onCheckedChange = null,
                )
            }
            Text(
                text = stringResource(R.string.settings_https_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            if (caStatus?.inspectionEnabled == true) {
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
                        onClick = onGenerateCa,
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = { showRegenerateDialog = true },
                            enabled = !caBusy,
                            modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        ) {
                            Text(stringResource(R.string.ca_regenerate))
                        }
                        OutlinedButton(
                            onClick = { showDeleteDialog = true },
                            enabled = !caBusy,
                            modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.ca_delete),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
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
            var bypassQuery by remember { mutableStateOf("") }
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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .semantics(mergeDescendants = true) {}
                    .toggleable(
                        value = settings.dynamicColor,
                        enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                        role = Role.Switch,
                        onValueChange = { enabled ->
                            onSettingsChange(settings.copy(dynamicColor = enabled))
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_dynamic_color),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = stringResource(
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                R.string.settings_dynamic_color_sub
                            } else {
                                R.string.settings_dynamic_unavailable
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = settings.dynamicColor,
                    onCheckedChange = null,
                    enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                )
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
            val failed = stringResource(R.string.settings_update_failed)
            val downloading = stringResource(R.string.settings_update_downloading)
            val verifyFailed = stringResource(R.string.settings_update_verify_failed)
            fun check() {
                if (busy) return
                checkingNow = true; status = checking
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { AppUpdater.check(currentVersion) } }
                        .onSuccess { info ->
                            available = info
                            UpdateChecker.recordResult(ctx, info)
                            status = if (info == null) latest else null
                        }
                        .onFailure { status = failed }
                    checkingNow = false
                }
            }
            // A download that finished while the user was on another
            // page opens the installer when they come back here.
            LaunchedEffect(ready?.version) {
                ready?.let {
                    runCatching {
                        ctx.startActivity(AppUpdater.installIntent(ctx, it.apk))
                    }
                }
            }
            // The daily auto-check runs on app open / while filtering
            // (UpdateChecker); here we only surface its cached result so
            // the download button is ready without another request.
            LaunchedEffect(Unit) {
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
                downloadState is UpdateDownload.State.Failed ->
                    Text(verifyFailed, style = MaterialTheme.typography.bodySmall)
                else -> status?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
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
                    UpdateDownload.start(ctx, info)
                }) { Text(stringResource(R.string.settings_update_download_install)) }
            }
            if (needPermission) {
                Text(stringResource(R.string.settings_update_unknown_sources),
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), onClick = {
                    runCatching { ctx.startActivity(AppUpdater.unknownSourcesIntent(ctx)) }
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { pickingStart = true },
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                ) {
                    Text(
                        stringResource(R.string.settings_schedule_start) + "  " +
                            ltr(formatMinute(schedule.startMinute)),
                    )
                }
                OutlinedButton(
                    onClick = { pickingStart = false },
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                ) {
                    Text(
                        stringResource(R.string.settings_schedule_end) + "  " +
                            ltr(formatMinute(schedule.endMinute)),
                    )
                }
            }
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
                        text = { TimePicker(state = pickerState) },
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

    if (showRegenerateDialog) {
        AlertDialog(
            onDismissRequest = { showRegenerateDialog = false },
            title = { Text(stringResource(R.string.ca_regenerate_title)) },
            text = { Text(stringResource(R.string.ca_regenerate_body)) },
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
            text = { Text(stringResource(R.string.settings_backup_confirm_body)) },
            confirmButton = {
                TextButton(
                    enabled = !backupBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        pendingImport = null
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
            text = { Text(stringResource(R.string.ca_delete_body)) },
            confirmButton = {
                TextButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        showDeleteDialog = false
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
            Text("›", style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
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
@Composable
private fun AppIcon(packageName: String) {
    val context = LocalContext.current
    val icon by androidx.compose.runtime.produceState<android.graphics.drawable.Drawable?>(
        initialValue = null,
        packageName,
    ) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                context.packageManager.getApplicationIcon(packageName)
            }.getOrNull()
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
