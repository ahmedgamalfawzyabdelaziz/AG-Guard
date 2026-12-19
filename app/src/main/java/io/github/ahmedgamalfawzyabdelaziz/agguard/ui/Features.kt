package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ahmedgamalfawzyabdelaziz.agguard.R
import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CaStatus
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterListId
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterListStatus
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.DataSaved
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats

// ---------------------------------------------------------------- presets

enum class ProtectionPreset { BALANCED, GAMES, BANKING, KIDS, DATA_SAVER }

/** Real toggles a preset sets. Null = leave the user's choice untouched. */
data class PresetPlan(
    val enabledLists: Set<FilterListId>,
    val blockQuic: Boolean,
    val blockPopups: Boolean,
    val inspection: Boolean?,
    val adultBlocking: Boolean?,
)

private val CORE = setOf(
    FilterListId.ADGUARD_DNS, FilterListId.HAGEZI_POPUPADS,
    FilterListId.ADGUARD_BASE, FilterListId.ADGUARD_POPUPS,
    FilterListId.LISTE_AR, FilterListId.BROWSING_SECURITY,
)
private val ANNOYANCES = setOf(
    FilterListId.ADGUARD_COOKIE, FilterListId.ADGUARD_MOBILE_BANNERS,
    FilterListId.ADGUARD_WIDGETS, FilterListId.ADGUARD_OTHER_ANNOYANCES,
    FilterListId.ADGUARD_SOCIAL,
)

/** Lists a preset may toggle (adult pair follows its own switch). */
val PRESET_MANAGED: Set<FilterListId> =
    FilterListId.entries.toSet() - FilterListId.HAGEZI_NSFW -
        FilterListId.STEVENBLACK_ADULT

fun presetPlan(preset: ProtectionPreset): PresetPlan = when (preset) {
    ProtectionPreset.BALANCED -> PresetPlan(CORE, true, true, null, null)
    // Lightest load for latency; rewarded ads still need app exclusion.
    ProtectionPreset.GAMES -> PresetPlan(CORE, true, true, null, null)
    // No HTTPS inspection around banking; tracking protection on.
    ProtectionPreset.BANKING -> PresetPlan(
        CORE + FilterListId.TRACKING_PROTECTION, true, true, false, null,
    )
    ProtectionPreset.KIDS -> PresetPlan(
        CORE + ANNOYANCES + FilterListId.TRACKING_PROTECTION +
            FilterListId.STEVENBLACK,
        true, true, true, true,
    )
    ProtectionPreset.DATA_SAVER -> PresetPlan(
        PRESET_MANAGED, true, true, true, null,
    )
}

private const val PRESET_PREFS = "agguard_preset_undo"

/** Snapshot of everything a preset can change, for one-tap undo. */
internal fun encodeUndo(
    lists: Map<FilterListId, Boolean>,
    settings: UiSettings,
    inspection: Boolean,
    adult: Boolean,
): String = buildString {
    append(lists.entries.joinToString(",") { "${it.key.key}=${if (it.value) 1 else 0}" })
    append(";q=${if (settings.blockQuic) 1 else 0}")
    append(";p=${if (settings.blockPopups) 1 else 0}")
    append(";i=${if (inspection) 1 else 0}")
    append(";a=${if (adult) 1 else 0}")
}

internal data class UndoState(
    val lists: Map<FilterListId, Boolean>,
    val blockQuic: Boolean,
    val blockPopups: Boolean,
    val inspection: Boolean,
    val adult: Boolean,
)

internal fun decodeUndo(raw: String?): UndoState? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val parts = raw.split(";")
        val lists = parts[0].split(",").filter { it.isNotBlank() }.associate {
            val (key, value) = it.split("=")
            FilterListId.entries.first { id -> id.key == key } to (value == "1")
        }
        fun flag(prefix: String) =
            parts.first { it.startsWith(prefix) }.substringAfter("=") == "1"
        UndoState(lists, flag("q="), flag("p="), flag("i="), flag("a="))
    }.getOrNull()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PresetsCard(
    settings: UiSettings,
    onSettingsChange: (UiSettings) -> Unit,
    caStatus: CaStatus?,
    onInspectionToggle: (Boolean) -> Unit,
    filterLists: List<FilterListStatus>,
    onListToggle: (FilterListId, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences(PRESET_PREFS, Context.MODE_PRIVATE)
    }
    var undo by remember { mutableStateOf(decodeUndo(prefs.getString("undo", null))) }
    var applied by remember { mutableStateOf<ProtectionPreset?>(null) }
    val labels = listOf(
        ProtectionPreset.BALANCED to R.string.preset_balanced,
        ProtectionPreset.GAMES to R.string.preset_games,
        ProtectionPreset.BANKING to R.string.preset_banking,
        ProtectionPreset.KIDS to R.string.preset_kids,
        ProtectionPreset.DATA_SAVER to R.string.preset_data_saver,
    )
    fun adultOn() = filterLists.firstOrNull {
        it.id == FilterListId.HAGEZI_NSFW
    }?.enabled ?: false

    SectionCard(
        title = stringResource(R.string.preset_section),
        subtitle = stringResource(R.string.preset_sub),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            labels.forEach { (preset, labelRes) ->
                FilterChip(
                    selected = applied == preset,
                    onClick = {
                        // Snapshot first so any preset is fully reversible.
                        val snapshot = encodeUndo(
                            filterLists.associate { it.id to it.enabled },
                            settings,
                            caStatus?.inspectionEnabled ?: true,
                            adultOn(),
                        )
                        prefs.edit().putString("undo", snapshot).apply()
                        undo = decodeUndo(snapshot)
                        val plan = presetPlan(preset)
                        filterLists.forEach { status ->
                            if (status.id in PRESET_MANAGED) {
                                val want = status.id in plan.enabledLists
                                if (want != status.enabled) {
                                    onListToggle(status.id, want)
                                }
                            }
                        }
                        plan.adultBlocking?.let { want ->
                            if (want != adultOn()) {
                                onListToggle(FilterListId.HAGEZI_NSFW, want)
                            }
                        }
                        plan.inspection?.let(onInspectionToggle)
                        onSettingsChange(
                            settings.copy(
                                blockQuic = plan.blockQuic,
                                blockPopups = plan.blockPopups,
                            ),
                        )
                        applied = preset
                    },
                    label = { Text(stringResource(labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        Text(
            text = stringResource(R.string.preset_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (undo != null) {
            OutlinedButton(
                onClick = {
                    val state = undo ?: return@OutlinedButton
                    filterLists.forEach { status ->
                        state.lists[status.id]?.let { want ->
                            if (want != status.enabled) {
                                onListToggle(status.id, want)
                            }
                        }
                    }
                    onInspectionToggle(state.inspection)
                    onSettingsChange(
                        settings.copy(
                            blockQuic = state.blockQuic,
                            blockPopups = state.blockPopups,
                        ),
                    )
                    prefs.edit().remove("undo").apply()
                    undo = null
                    applied = null
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.preset_undo)) }
        }
    }
}

// --------------------------------------------------------------- self-test

data class SelfTestInputs(
    val running: Boolean,
    val privateDnsActive: Boolean,
    val hasGlobalIpv6: Boolean,
    val blockQuic: Boolean,
    val inspectionActive: Boolean,
    val rulesLoaded: Int,
)

/** Returns (passed, total); pure so the verdict logic is unit-tested. */
fun selfTestScore(inputs: SelfTestInputs): Pair<Int, Int> {
    val checks = listOf(
        inputs.running,
        !inputs.privateDnsActive,
        // IPv4-only tunnel suppresses AAAA; global IPv6 is a warning
        // only because apps could try it outside DNS answers.
        !inputs.hasGlobalIpv6,
        inputs.blockQuic,
        inputs.inspectionActive,
        inputs.rulesLoaded > 0,
    )
    return checks.count { it } to checks.size
}

private fun readSelfTestInputs(
    context: Context,
    stats: FilterStats.Snapshot,
    settings: UiSettings,
    caStatus: CaStatus?,
): SelfTestInputs {
    val connectivity =
        context.getSystemService(ConnectivityManager::class.java)
    val network = connectivity?.activeNetwork
    val properties = network?.let { connectivity.getLinkProperties(it) }
    val privateDns = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        properties?.isPrivateDnsActive == true
    } else {
        properties?.privateDnsServerName != null
    }
    val ipv6 = properties?.linkAddresses?.any {
        it.address is java.net.Inet6Address &&
            !it.address.isLinkLocalAddress && !it.address.isLoopbackAddress
    } == true
    return SelfTestInputs(
        running = stats.running,
        privateDnsActive = privateDns,
        hasGlobalIpv6 = ipv6,
        blockQuic = settings.blockQuic,
        inspectionActive = caStatus?.inspectionActive == true,
        rulesLoaded = stats.blocklistRules,
    )
}

@Composable
fun SelfTestCard(
    stats: FilterStats.Snapshot,
    settings: UiSettings,
    caStatus: CaStatus?,
) {
    val context = LocalContext.current
    var result by remember { mutableStateOf<SelfTestInputs?>(null) }
    SectionCard(
        title = stringResource(R.string.selftest_section),
        subtitle = stringResource(R.string.selftest_sub),
    ) {
        Button(
            onClick = {
                result = readSelfTestInputs(context, stats, settings, caStatus)
            },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.selftest_run)) }
        result?.let { inputs ->
            val (passed, total) = selfTestScore(inputs)
            StatusRow(
                text = stringResource(R.string.selftest_verdict, passed, total),
                ok = passed == total,
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusRow(
                    stringResource(
                        if (inputs.running) R.string.selftest_running_ok
                        else R.string.selftest_running_bad,
                    ), inputs.running,
                )
                StatusRow(
                    stringResource(
                        if (!inputs.privateDnsActive) R.string.selftest_dns_ok
                        else R.string.selftest_dns_bad,
                    ), !inputs.privateDnsActive,
                )
                StatusRow(
                    stringResource(
                        if (!inputs.hasGlobalIpv6) R.string.selftest_ipv6_ok
                        else R.string.selftest_ipv6_bad,
                    ), !inputs.hasGlobalIpv6,
                )
                StatusRow(
                    stringResource(
                        if (inputs.blockQuic) R.string.selftest_quic_ok
                        else R.string.selftest_quic_bad,
                    ), inputs.blockQuic,
                )
                StatusRow(
                    stringResource(
                        if (inputs.inspectionActive) R.string.selftest_https_ok
                        else R.string.selftest_https_bad,
                    ), inputs.inspectionActive,
                )
                StatusRow(
                    stringResource(
                        if (inputs.rulesLoaded > 0) R.string.selftest_rules_ok
                        else R.string.selftest_rules_bad,
                    ), inputs.rulesLoaded > 0,
                )
            }
            Text(
                text = stringResource(R.string.selftest_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------- weekly report

/** Top blocked domains this session (real counters only, no app data). */
fun topBlockedDomains(
    stats: FilterStats.Snapshot,
    limit: Int = 5,
): List<FilterStats.BlockedDomain> =
    stats.recentBlocked.sortedByDescending { it.count }.take(limit)

/** Today vs average of previous days in the 7-day window; null if no base. */
fun weeklyTrendPercent(stats: FilterStats.Snapshot): Int? {
    if (stats.weekly.size < 2) return null
    val previous = stats.weekly.dropLast(1)
    val average = previous.sumOf { it.blocked }.toDouble() / previous.size
    if (average <= 0.0) return null
    val today = stats.weekly.last().blocked
    return ((today - average) / average * 100).toInt()
}

@Composable
fun WeeklyReportCard(stats: FilterStats.Snapshot) {
    val context = LocalContext.current
    val weekBlocked = stats.weekly.sumOf { it.blocked }
    val weekSaved = stats.weekly.sumOf { it.savedBytes }
    val top = topBlockedDomains(stats)
    val trend = weeklyTrendPercent(stats)
    val shareTitle = stringResource(R.string.report_section)
    val shareText = buildString {
        appendLine(shareTitle)
        appendLine(
            context.getString(
                R.string.report_share_week,
                weekBlocked.toString(),
                DataSaved.format(weekSaved),
            ),
        )
        top.forEach { appendLine("${it.domain} x${it.count}") }
    }
    SectionCard(
        title = stringResource(R.string.report_section),
        subtitle = stringResource(R.string.report_sub),
    ) {
        ValueRow(
            label = stringResource(R.string.report_week_blocked),
            value = formatCount(weekBlocked),
        )
        ValueRow(
            label = stringResource(R.string.report_week_saved),
            value = ltr(DataSaved.format(weekSaved)),
        )
        trend?.let {
            ValueRow(
                label = stringResource(R.string.report_trend),
                value = ltr(if (it >= 0) "+$it%" else "$it%"),
            )
        }
        Text(
            text = stringResource(R.string.report_top),
            style = MaterialTheme.typography.titleSmall,
        )
        if (top.isEmpty()) {
            Text(
                text = stringResource(R.string.report_top_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            top.forEach { entry ->
                ValueRow(
                    label = ltr(entry.domain),
                    value = formatCount(entry.count),
                )
            }
        }
        Text(
            text = stringResource(R.string.report_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, shareTitle)
                    putExtra(Intent.EXTRA_TEXT, shareText)
                }
                context.startActivity(Intent.createChooser(send, shareTitle))
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.report_share)) }
    }
}
