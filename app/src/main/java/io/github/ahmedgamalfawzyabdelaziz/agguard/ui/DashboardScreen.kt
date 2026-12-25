package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ahmedgamalfawzyabdelaziz.agguard.R
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.DataSaved
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats
import androidx.compose.ui.platform.LocalConfiguration
import java.text.DateFormat
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Date

@Composable
fun DashboardScreen(
    stats: FilterStats.Snapshot,
    loadedRules: Int,
) {
    val total = stats.totalBlocked + stats.totalAllowed
    val blockedFraction = if (total > 0) {
        stats.totalBlocked.toFloat() / total.toFloat()
    } else {
        0f
    }

    Column(
        modifier = Modifier
            .screenContent()
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.nav_dashboard),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.dash_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        StatusRow(
            text = stringResource(
                if (stats.running) R.string.status_running else R.string.status_stopped,
            ),
            ok = stats.running,
        )

        SectionCard(title = stringResource(R.string.dash_blocked_ratio)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                RatioRing(
                    fraction = blockedFraction,
                    centerText = formatPercent(blockedFraction),
                    contentDescription = stringResource(
                        R.string.dash_ring_description,
                        formatPercent(blockedFraction),
                    ),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ValueRow(
                        label = stringResource(R.string.label_blocked),
                        value = formatCount(stats.totalBlocked),
                    )
                    ValueRow(
                        label = stringResource(R.string.label_allowed),
                        value = formatCount(stats.totalAllowed),
                    )
                    HorizontalDivider()
                    ValueRow(
                        label = stringResource(R.string.dash_total_requests),
                        value = formatCount(total),
                    )
                }
            }
        }

        SectionCard(title = stringResource(R.string.dash_data_saved)) {
            ValueRow(
                label = stringResource(R.string.dash_data_saved_total),
                value = ltr(DataSaved.format(stats.savedBytesTotal)),
            )
            ValueRow(
                label = stringResource(R.string.dash_data_saved_session),
                value = ltr(DataSaved.format(stats.savedBytesSession)),
            )
            val (rangeLow, rangeHigh) = DataSaved.rangeFor(stats.savedBytesTotal)
            ValueRow(
                label = stringResource(R.string.dash_data_saved_range),
                value = ltr(
                    DataSaved.format(rangeLow) + " - " +
                        DataSaved.format(rangeHigh),
                ),
            )
            ValueRow(
                label = stringResource(R.string.dash_data_saved_confidence),
                value = stringResource(
                    when (DataSaved.confidence(DataSaved.calibrationSamples())) {
                        "high" -> R.string.confidence_high
                        "medium" -> R.string.confidence_medium
                        else -> R.string.confidence_low
                    },
                ),
            )
            Text(
                text = stringResource(R.string.dash_data_saved_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = { FilterStats.resetSavedBytes() },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.dash_data_saved_reset))
            }
        }

        if (stats.weekly.isNotEmpty()) {
            SectionCard(title = stringResource(R.string.dash_weekly_section)) {
                val locale = LocalConfiguration.current.locales[0]
                stats.weekly.forEachIndexed { index, day ->
                    val date = LocalDate.ofEpochDay(day.epochDay)
                    val label = if (index == stats.weekly.lastIndex) {
                        stringResource(R.string.dash_weekly_today)
                    } else {
                        date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale) +
                            " " + date.dayOfMonth
                    }
                    WeeklyRow(
                        label = label,
                        value = stringResource(
                            R.string.dash_weekly_row,
                            formatCount(day.blocked),
                            formatCount(day.allowed),
                            ltr(DataSaved.format(day.savedBytes)),
                        ),
                    )
                }
                HorizontalDivider()
                WeeklyRow(
                    label = stringResource(R.string.dash_weekly_total),
                    value = stringResource(
                        R.string.dash_weekly_row,
                        formatCount(stats.weekly.sumOf { it.blocked }),
                        formatCount(stats.weekly.sumOf { it.allowed }),
                        ltr(DataSaved.format(stats.weekly.sumOf { it.savedBytes })),
                    ),
                    bold = true,
                )
                Text(
                    text = stringResource(R.string.dash_weekly_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        WeeklyReportCard(stats = stats)

        SectionCard(title = stringResource(R.string.dash_traffic_section)) {
            Text(
                text = stringResource(R.string.dash_dns_section),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            ValueRow(
                label = stringResource(R.string.label_blocked),
                value = formatCount(stats.blockedDns),
            )
            ValueRow(
                label = stringResource(R.string.label_allowed),
                value = formatCount(stats.allowedDns),
            )
            HorizontalDivider()
            Text(
                text = stringResource(R.string.dash_tcp_section),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            ValueRow(
                label = stringResource(R.string.label_blocked),
                value = formatCount(stats.blockedTcp),
            )
            ValueRow(
                label = stringResource(R.string.label_allowed),
                value = formatCount(stats.allowedTcp),
            )
        }

        SectionCard(title = stringResource(R.string.dash_https_section)) {
            ValueRow(
                label = stringResource(R.string.dash_inspected),
                value = formatCount(stats.inspectedHttps),
            )
            ValueRow(
                label = stringResource(R.string.dash_blocked_inside_https),
                value = formatCount(stats.blockedHttps),
            )
        }

        SectionCard(title = stringResource(R.string.dash_rules_section)) {
            // Actual merged rule count (starter + downloaded lists),
            // whichever source reported most recently.
            val shownRules = stats.blocklistRules
            ValueRow(
                label = stringResource(R.string.dash_blocklist_rules),
                value = formatCount(shownRules),
            )
            ValueRow(
                label = stringResource(R.string.dash_allowlist_rules),
                value = formatCount(stats.allowlistRules),
            )
            Text(
                text = stringResource(R.string.dash_rules_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard(title = stringResource(R.string.dash_session_section)) {
            if (stats.running && stats.startedAtEpochMs > 0) {
                // Date + time: a session can span midnight, where a
                // bare clock time reads as earlier today.
                val startedAt = DateFormat.getDateTimeInstance(
                    DateFormat.SHORT, DateFormat.SHORT,
                ).format(Date(stats.startedAtEpochMs))
                Text(
                    text = stringResource(R.string.dash_started_at, ltr(startedAt)),
                    style = MaterialTheme.typography.bodyMedium,
                )
                StatusRow(
                    text = stringResource(R.string.status_running),
                    ok = true,
                )
            } else {
                Text(
                    text = stringResource(R.string.dash_not_running),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SectionCard(title = stringResource(R.string.dash_recent_activity)) {
            if (stats.recentBlocked.isEmpty()) {
                Text(
                    text = stringResource(R.string.dash_no_recent),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                stats.recentBlocked.take(5).forEach { entry ->
                    Text(
                        text = ltr(
                            if (entry.count > 1) {
                                "${entry.domain}  \u00d7${entry.count}"
                            } else {
                                entry.domain
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

    }
}

/**
 * One weekly-stats day, stacked: the day label on its own line and the
 * numbers below it. Side-by-side squeezed the Arabic label ("اليوم",
 * "مجموع 7 أيام") into a letter-per-line column at large font sizes.
 */
@Composable
private fun WeeklyRow(label: String, value: String, bold: Boolean = false) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
