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
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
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
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

@Composable
fun DashboardScreen(
    stats: FilterStats.Snapshot,
    loadedRules: Int,
) {
    // Keep the weekly window honest while the dashboard is on
    // screen: today's counts otherwise only move on the 60s
    // traffic-driven persist, and after midnight yesterday would
    // stay labelled today. Refreshing every 5s republishes
    // today's live atomics and settles any day rollover, but
    // only while the app is actually started: composition alone
    // survives Home/screen-off (the VPN process is foreground),
    // so the loop is bound to the lifecycle, never background
    // polling. AppRoot also re-checks on tab entry and resume.
    val lifecycle = (LocalContext.current as? ComponentActivity)?.lifecycle
    LaunchedEffect(lifecycle) {
        if (lifecycle == null) {
            FilterStats.refreshDailyWindow()
        } else {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    FilterStats.refreshDailyWindow()
                    delay(5_000)
                }
            }
        }
    }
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
            .padding(horizontal = screenHorizontalPadding(), vertical = 20.dp),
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
        // One weekly report card at the top: attempts, saved range,
        // week-over-week comparison, 7-day bars and daily rows.
        WeeklyReportCard(stats = stats)

        StatusRow(
            text = stringResource(
                if (stats.running) R.string.status_running else R.string.status_stopped,
            ),
            ok = stats.running,
        )

        SectionCard(title = stringResource(R.string.dash_blocked_ratio)) {
            // Ring + values side by side only while the values keep a
            // readable column; narrow/large-font stacks the ring
            // (shrunk to fit) above full-width values.
            val stackRing = rememberShouldStackRow()
            val ring: @Composable () -> Unit = {
                RatioRing(
                    fraction = blockedFraction,
                    centerText = formatPercent(blockedFraction),
                    contentDescription = stringResource(
                        R.string.dash_ring_description,
                        formatPercent(blockedFraction),
                    ),
                    ringSize = if (stackRing) 112.dp else 132.dp,
                )
            }
            val ringValues: @Composable (Modifier) -> Unit = { valuesModifier ->
                Column(
                    modifier = valuesModifier,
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
            if (stackRing) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ring()
                    ringValues(Modifier.fillMaxWidth())
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    ring()
                    ringValues(Modifier.weight(1f))
                }
            }
            Text(
                text = stringResource(R.string.dash_ratio_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
