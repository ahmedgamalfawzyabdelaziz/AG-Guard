package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.ahmedgamalfawzyabdelaziz.agguard.R
import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CaStatus
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.DataSaved
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats

@Composable
fun HomeScreen(
    stats: FilterStats.Snapshot,
    caStatus: CaStatus?,
    loadedRules: Int,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .screenContent()
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.home_tagline),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(8.dp))

        // Big central start/stop button. The label text is exactly the
        // localized start/stop string (the instrumented smoke test clicks
        // it by text in Arabic mode).
        val running = stats.running
        val buttonLabel = stringResource(
            if (running) R.string.action_stop_blocking else R.string.action_start_blocking,
        )
        val containerColor = if (running) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.primaryContainer
        }
        val contentColor = if (running) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        }
        val ringColor = if (running) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.primary
        }
        Box(
            modifier = Modifier
                .size(208.dp)
                .clip(CircleShape)
                .background(containerColor)
                .border(width = 3.dp, color = ringColor, shape = CircleShape)
                .clickable { if (running) onStop() else onStart() }
                .semantics {
                    role = Role.Button
                    contentDescription = buttonLabel
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(24.dp),
            ) {
                ShieldGlyph(color = ringColor, active = running)
                Text(
                    text = buttonLabel,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = contentColor,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Surface(
            shape = CircleShape,
            color = if (running) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ) {
            Text(
                text = stringResource(
                    if (running) R.string.status_running else R.string.status_stopped,
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (running) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
            )
        }
        Text(
            text = stringResource(
                if (running) R.string.home_status_running_sub else R.string.home_status_stopped_sub,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Text(
            text = stringResource(R.string.home_protection_summary),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { heading() },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatTile(
                label = stringResource(R.string.label_blocked),
                value = formatCount(stats.totalBlocked),
                modifier = Modifier.weight(1f),
            )
            StatTile(
                label = stringResource(R.string.label_allowed),
                value = formatCount(stats.totalAllowed),
                modifier = Modifier.weight(1f),
            )
        }

        StatTile(
            label = stringResource(R.string.home_data_saved),
            value = ltr(DataSaved.format(stats.savedBytesTotal)),
            modifier = Modifier.fillMaxWidth(),
        )

        val httpsStatus = stringResource(
            when {
                caStatus == null -> R.string.home_https_loading
                caStatus.inspectionActive -> R.string.home_https_active
                !caStatus.inspectionEnabled -> R.string.home_https_disabled
                !caStatus.generated -> R.string.home_https_no_ca
                else -> R.string.home_https_not_installed
            },
        )
        val httpsHint = stringResource(R.string.home_https_hint)
        OutlinedButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .semantics { contentDescription = "$httpsStatus. $httpsHint" },
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(text = httpsStatus, fontWeight = FontWeight.SemiBold)
                Text(
                    text = httpsHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val shownRules = stats.blocklistRules
        if (shownRules > 0) {
            Text(
                text = stringResource(
                    R.string.home_loaded_rules,
                    formatCount(shownRules),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        stats.lastError?.let { error ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.home_last_error, ltr(error)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }
    }
}

/** Shield outline with a check (active) or dash (stopped), Canvas-drawn
 * so no icon dependency is needed. Decorative: the button label and
 * status text carry the meaning for screen readers. */
@Composable
private fun ShieldGlyph(color: Color, active: Boolean) {
    Canvas(modifier = Modifier.size(44.dp)) {
        val w = size.width
        val h = size.height
        val shield = Path().apply {
            moveTo(w * 0.5f, h * 0.06f)
            lineTo(w * 0.86f, h * 0.18f)
            lineTo(w * 0.86f, h * 0.48f)
            cubicTo(w * 0.86f, h * 0.74f, w * 0.68f, h * 0.88f, w * 0.5f, h * 0.96f)
            cubicTo(w * 0.32f, h * 0.88f, w * 0.14f, h * 0.74f, w * 0.14f, h * 0.48f)
            lineTo(w * 0.14f, h * 0.18f)
            close()
        }
        drawPath(
            path = shield,
            color = color,
            style = Stroke(width = 3.dp.toPx(), join = StrokeJoin.Round),
        )
        if (active) {
            drawLine(color, Offset(w * 0.34f, h * 0.5f), Offset(w * 0.46f, h * 0.62f), 3.5.dp.toPx(), StrokeCap.Round)
            drawLine(color, Offset(w * 0.46f, h * 0.62f), Offset(w * 0.68f, h * 0.36f), 3.5.dp.toPx(), StrokeCap.Round)
        } else {
            drawLine(color, Offset(w * 0.36f, h * 0.5f), Offset(w * 0.64f, h * 0.5f), 3.5.dp.toPx(), StrokeCap.Round)
        }
    }
}
