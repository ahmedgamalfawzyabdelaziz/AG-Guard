package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ahmedgamalfawzyabdelaziz.agguard.R
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats

@Composable
fun LogScreen(
    stats: FilterStats.Snapshot,
    onShareDiagnostics: () -> Unit,
    onAllowDomain: (String) -> Unit = {},
) {
    // ONE lazy list, header included as items: the old fixed header
    // column squeezed the blocked list to a sliver on short screens
    // and at large font sizes. Scroll position is saveable, so tab
    // switches and recreation keep the user's place.
    LazyColumn(
        state = rememberLazyListState(),
        modifier = Modifier
            .screenContent()
            .fillMaxSize()
            .padding(horizontal = screenHorizontalPadding()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(vertical = 20.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    text = stringResource(R.string.nav_log),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.log_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = onShareDiagnostics,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                ) {
                    Text(stringResource(R.string.log_share_diagnostics))
                }
                Text(
                    text = stringResource(R.string.log_privacy_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.log_recent_blocked),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                if (stats.recentBlocked.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.log_blocked_count,
                            formatCount(stats.recentBlocked.size),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (stats.recentBlocked.isEmpty()) {
            item(key = "empty") {
                SectionCard(title = stringResource(R.string.log_recent_blocked)) {
                    Text(
                        text = stringResource(R.string.log_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            items(stats.recentBlocked, key = { it.domain }) { entry ->
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.heightIn(min = 56.dp),
                    ) {
                        Text(
                            text = ltr(
                                if (entry.count > 1) {
                                    "${entry.domain}  ×${entry.count}"
                                } else {
                                    entry.domain
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 8.dp),
                        )
                        val allowDescription = stringResource(
                            R.string.log_allow_domain_description,
                            ltr(entry.domain),
                        )
                        TextButton(
                            onClick = { onAllowDomain(entry.domain) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = allowDescription
                                },
                        ) {
                            Text(stringResource(R.string.log_allow_domain))
                        }
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }
            }
        }
    }
}
