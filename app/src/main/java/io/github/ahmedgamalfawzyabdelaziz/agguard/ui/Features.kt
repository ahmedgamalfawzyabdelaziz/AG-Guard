package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ahmedgamalfawzyabdelaziz.agguard.R
import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CaStatus
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterListId
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterListStatus
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.DataSaved
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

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
    // Presets never turn HTTPS inspection ON: that is an explicit
    // opt-in with its own consent explanation. They leave the user's
    // choice untouched (banking above may turn it off).
    ProtectionPreset.KIDS -> PresetPlan(
        CORE + ANNOYANCES + FilterListId.TRACKING_PROTECTION +
            FilterListId.STEVENBLACK,
        true, true, null, true,
    )
    ProtectionPreset.DATA_SAVER -> PresetPlan(
        PRESET_MANAGED, true, true, null, null,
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
                            caStatus?.inspectionEnabled
                                ?: io.github.ahmedgamalfawzyabdelaziz
                                    .agguard.ca.CaManager(context)
                                    .inspectionEnabled,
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
    // Both accessors are API 28+; Private DNS does not exist
    // before Android 9, so the answer there is simply false.
    val privateDns = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        properties?.isPrivateDnsActive == true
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

/**
 * Week-over-week blocked comparison, or null when it would mislead.
 * Gates: at least 14 recorded days (daily_since_day .. today), at
 * least 5 active days (any counted request) in each week, and the
 * percentage is only shown when the previous week blocked at least
 * 20 (below that, counts only -- a jump from 2 to 6 is not "+200%").
 */
data class WeeklyComparison(
    val currentBlocked: Long,
    val previousBlocked: Long,
    val percentChange: Int?,
)

fun weeklyComparison(stats: FilterStats.Snapshot): WeeklyComparison? {
    val today = stats.weekly.lastOrNull()?.epochDay ?: return null
    if (stats.weekly.size < 7 || stats.previousWeekly.size < 7) return null
    if (stats.dailySinceDay < 0 || today - stats.dailySinceDay + 1 < 14) {
        return null
    }
    // Six complete days against the six before them: including
    // today's partial day against a full previous week biases
    // the change down by roughly a seventh every morning.
    val currentDays = stats.weekly.dropLast(1)
    val previousDays = stats.previousWeekly.dropLast(1)
    fun activeDays(days: List<FilterStats.DayStat>) =
        days.count { it.blocked + it.allowed > 0 }
    if (activeDays(currentDays) < 5 || activeDays(previousDays) < 5) {
        return null
    }
    val current = currentDays.sumOf { it.blocked }
    val previous = previousDays.sumOf { it.blocked }
    val percent = if (previous >= 20) {
        ((current - previous).toDouble() / previous * 100).roundToInt()
    } else {
        null
    }
    return WeeklyComparison(current, previous, percent)
}

/** Everything the weekly card and its share text show, precomputed. */
data class WeeklyReportModel(
    val blocked: Long,
    val allowed: Long,
    val savedBytes: Long,
    val savedRangeLow: Long,
    val savedRangeHigh: Long,
    val comparison: WeeklyComparison?,
    /** Days of the 7-day window recording actually covers (0..7). */
    val recordedDays: Int,
) {
    val hasActivity: Boolean get() = blocked + allowed > 0
}

/**
 * How many days of the weekly window are really recorded: days
 * with an actual persisted bucket, plus today. The window always
 * spans 7 calendar days, but days before recording started (or
 * with filtering off all day) are zeros because nothing was
 * counted, not because nothing happened -- presenting them as
 * recorded days overstates the coverage.
 */
fun recordedDaysInWindow(stats: FilterStats.Snapshot): Int =
    stats.weekly.count { it.recorded }

fun weeklyReportModel(stats: FilterStats.Snapshot): WeeklyReportModel {
    // Totals cover exactly the recorded days the card shows, so
    // the numbers and the day rows can never disagree (a clock
    // step can otherwise leave recorded buckets outside the
    // displayed tail while their counts stayed in the sum).
    val recorded = stats.weekly.filter { it.recorded }
    val saved = recorded.sumOf { it.savedBytes }
    val (low, high) = DataSaved.rangeFor(saved)
    return WeeklyReportModel(
        blocked = recorded.sumOf { it.blocked },
        allowed = recorded.sumOf { it.allowed },
        savedBytes = saved,
        savedRangeLow = low,
        savedRangeHigh = high,
        comparison = weeklyComparison(stats),
        recordedDays = recorded.size,
    )
}

/**
 * Share text assembly: title, dates, attempts, saved range, and the
 * comparison when present. No domains, no app names, ever -- the
 * lines are built only from aggregate counts.
 */
fun weeklyShareText(
    title: String,
    dates: String,
    recorded: String,
    attempts: String,
    saved: String,
    comparison: String?,
): String = listOfNotNull(title, dates, recorded, attempts, saved, comparison)
    .joinToString("\n")

/** "12 Jan 2026" with Western digits and a localized month name. */
private fun formatReportDate(epochDay: Long, locale: Locale): String {
    val date = LocalDate.ofEpochDay(epochDay)
    val month = date.month.getDisplayName(TextStyle.SHORT, locale)
    return "${date.dayOfMonth} $month ${date.year}"
}

@Composable
fun WeeklyReportCard(stats: FilterStats.Snapshot) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val model = weeklyReportModel(stats)
    // Only recorded days are shown as days; unrecorded window
    // days (partial first week, filtering off) are not presented
    // as real recorded days.
    val days = stats.weekly.filter { it.recorded }
    val title = stringResource(R.string.report_section)
    val datesLine = if (days.isNotEmpty()) {
        stringResource(
            R.string.report_dates,
            ltr(formatReportDate(days.first().epochDay, locale)),
            ltr(formatReportDate(days.last().epochDay, locale)),
        )
    } else {
        null
    }
    // Blocked attempts only, with no "out of N requests" total:
    // allowed requests inside inspected HTTPS are not counted one
    // by one (only their connection is), so any denominator would
    // mix units and overstate the blocked share.
    val attemptsLine = stringResource(
        R.string.report_attempts,
        formatCount(model.blocked),
    )
    val recordedLine = stringResource(
        R.string.report_recorded_days,
        model.recordedDays,
        stats.weekly.size,
    )
    val savedLine = stringResource(
        R.string.report_saved_range,
        ltr(DataSaved.format(model.savedRangeLow)),
        ltr(DataSaved.format(model.savedRangeHigh)),
    )
    val comparison = model.comparison
    val comparisonLine = when {
        comparison == null -> null
        comparison.percentChange != null -> stringResource(
            R.string.report_comparison_percent,
            formatCount(comparison.previousBlocked),
            formatCount(comparison.currentBlocked),
            ltr(
                if (comparison.percentChange >= 0) {
                    "+${comparison.percentChange}%"
                } else {
                    "${comparison.percentChange}%"
                },
            ),
        )
        else -> stringResource(
            R.string.report_comparison,
            formatCount(comparison.previousBlocked),
            formatCount(comparison.currentBlocked),
        )
    }
    SectionCard(title = title, subtitle = datesLine) {
        if (days.isNotEmpty()) {
            Text(
                text = recordedLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (days.isEmpty()) {
            Text(
                text = stringResource(R.string.report_no_data),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (!model.hasActivity) {
            Text(
                text = stringResource(R.string.report_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = attemptsLine,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.report_attempts_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = savedLine,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.report_saved_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = comparisonLine
                    ?: stringResource(R.string.report_comparison_wait),
                style = MaterialTheme.typography.bodyMedium,
                color = if (comparisonLine == null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            WeeklyBars(days = days, locale = locale)
            HorizontalDivider()
            days.forEachIndexed { index, day ->
                val date = LocalDate.ofEpochDay(day.epochDay)
                val label = if (index == days.lastIndex) {
                    stringResource(R.string.dash_weekly_today)
                } else {
                    date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale) +
                        " " + date.dayOfMonth
                }
                WeeklyRow(
                    label = label,
                    value = stringResource(
                        R.string.report_day_row,
                        formatCount(day.blocked),
                        ltr(DataSaved.format(day.savedBytes)),
                    ),
                )
            }
        }
        Text(
            text = stringResource(R.string.report_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (model.hasActivity && datesLine != null) {
            val shareText = weeklyShareText(
                title = title,
                dates = datesLine,
                recorded = recordedLine,
                attempts = attemptsLine,
                saved = savedLine,
                comparison = comparisonLine,
            )
            OutlinedButton(
                onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, title)
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }
                    context.startActivity(Intent.createChooser(send, title))
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.report_share)) }
        }
    }
}

/**
 * Seven static bars (blocked per day, oldest first). No animation;
 * each column carries a spoken description so the chart is not
 * visual-only.
 */
@Composable
private fun WeeklyBars(days: List<FilterStats.DayStat>, locale: Locale) {
    val maxBlocked = maxOf(1L, days.maxOfOrNull { it.blocked } ?: 1L)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        days.forEachIndexed { index, day ->
            val date = LocalDate.ofEpochDay(day.epochDay)
            val dayLabel = if (index == days.lastIndex) {
                stringResource(R.string.dash_weekly_today)
            } else {
                date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
            }
            val description = stringResource(
                R.string.report_day_description,
                "$dayLabel ${date.dayOfMonth}",
                formatCount(day.blocked),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics { contentDescription = description },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = formatCount(day.blocked),
                    style = MaterialTheme.typography.labelSmall,
                    // Wrap, never clip: at narrow width / large font
                    // a one-line count was cut mid-number.
                    maxLines = 2,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(84.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.55f)
                            .height(
                                (84f * day.blocked / maxBlocked)
                                    .coerceAtLeast(3f).dp,
                            )
                            .background(
                                color = if (day.blocked > 0) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                shape = RoundedCornerShape(
                                    topStart = 4.dp,
                                    topEnd = 4.dp,
                                ),
                            ),
                    )
                }
                Text(
                    text = dayLabel,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

/**
 * One weekly-stats day, stacked: the day label on its own line and
 * the numbers below it. Side-by-side squeezed the Arabic label into
 * a letter-per-line column at large font sizes.
 */
@Composable
private fun WeeklyRow(label: String, value: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
