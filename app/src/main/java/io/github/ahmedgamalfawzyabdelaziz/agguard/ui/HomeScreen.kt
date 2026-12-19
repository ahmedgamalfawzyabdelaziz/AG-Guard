package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ripple
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import kotlin.math.cos
import kotlin.math.sin

/**
 * Home: neon shield hero (inspired by the user's reference image) over
 * the app's real counters. The ring animation is a single slow Canvas
 * rotation that only runs while this screen is composed and protection
 * is on — no library, no background work, nothing when stopped.
 * Colors come from the theme (Material You / AMOLED / light all work);
 * the teal-blue gradient is primary→secondary, not hard-coded neon.
 */
@Composable
fun HomeScreen(
    stats: FilterStats.Snapshot,
    caStatus: CaStatus?,
    loadedRules: Int,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val running = stats.running
    Column(
        modifier = Modifier
            .screenContent()
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ShieldGlyph(
                color = MaterialTheme.colorScheme.primary,
                active = running,
                modifier = Modifier.size(34.dp),
            )
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(R.string.home_tap_toggle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        // Label text is exactly the localized start/stop string (the
        // instrumented smoke test clicks it by text in Arabic mode).
        val buttonLabel = stringResource(
            if (running) R.string.action_stop_blocking else R.string.action_start_blocking,
        )
        ShieldHero(
            running = running,
            buttonLabel = buttonLabel,
            onClick = { if (running) onStop() else onStart() },
        )

        Text(
            text = stringResource(
                if (running) R.string.home_protection_on else R.string.home_protection_off,
            ),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = if (running) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(
                if (running) R.string.home_status_running_sub else R.string.home_status_stopped_sub,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(2.dp))
        Text(
            text = stringResource(R.string.home_protection_summary),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { heading() },
        )
        // Real counters only: blocked / allowed / estimated data saved.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MiniStat(
                label = stringResource(R.string.label_blocked),
                value = animatedCount(stats.totalBlocked),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            MiniStat(
                label = stringResource(R.string.label_allowed),
                value = animatedCount(stats.totalAllowed),
                accent = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.weight(1f),
            )
            MiniStat(
                label = stringResource(R.string.home_data_saved),
                value = ltr(DataSaved.format(stats.savedBytesTotal)),
                accent = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.weight(1f),
            )
        }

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
        val httpsActive = caStatus?.inspectionActive == true
        OutlinedButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .semantics { contentDescription = "$httpsStatus. $httpsHint" },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(
                            if (httpsActive) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                        ),
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(text = httpsStatus, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = httpsHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        val shownRules = stats.blocklistRules
        if (shownRules > 0) {
            Text(
                text = stringResource(R.string.home_loaded_rules, formatCount(shownRules)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Text(
            text = stringResource(R.string.home_tagline),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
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

/**
 * Glowing shield button: tick ring + gradient arc (rotating slowly
 * while running), inner disc, shield-with-power glyph, action label.
 * One Canvas + one infinite transition; static when stopped.
 */
@Composable
private fun ShieldHero(running: Boolean, buttonLabel: String, onClick: () -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val dim = MaterialTheme.colorScheme.outlineVariant
    val disc = MaterialTheme.colorScheme.surfaceContainerLow
    // Idle drain rule: the infinite transition exists only while
    // protection is on and this screen is composed (foreground).
    // Stopped or backgrounded = zero animation work.
    var rotation = 0f
    var pulse = 0.7f
    if (running) {
        val transition = rememberInfiniteTransition(label = "shield-ring")
        val r by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 24_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "ring-rotation",
        )
        val p by transition.animateFloat(
            initialValue = 0.55f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2_400, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "ring-pulse",
        )
        rotation = r
        pulse = p
    }
    // State transition: ring sweep + accent color animate on toggle.
    val sweep by animateFloatAsState(
        targetValue = if (running) 300f else 0f,
        animationSpec = tween(durationMillis = 700),
        label = "ring-sweep",
    )
    val accent by animateColorAsState(
        targetValue = if (running) primary else dim,
        animationSpec = tween(durationMillis = 500),
        label = "ring-accent",
    )
    // Press feedback: scale down + ripple + haptic tick.
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = tween(durationMillis = 120),
        label = "press-scale",
    )
    val haptics = LocalHapticFeedback.current
    Box(
        modifier = Modifier
            .size(224.dp)
            .scale(pressScale)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = false, radius = 112.dp),
            ) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            }
            .semantics {
                role = Role.Button
                contentDescription = buttonLabel
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val outerR = size.minDimension / 2f - 6.dp.toPx()
            // Soft glow disc behind the ring.
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        (if (running) primary else dim).copy(alpha = 0.22f * pulse),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = outerR,
                ),
                radius = outerR,
                center = center,
            )
            // Tick ring (instrument dial from the reference image).
            val tickColor = (if (running) primary else dim).copy(alpha = 0.55f)
            for (i in 0 until 60) {
                val angle = Math.toRadians((i * 6 + if (running) rotation else 0f).toDouble())
                val long = i % 5 == 0
                val r1 = outerR - (if (long) 10.dp.toPx() else 6.dp.toPx())
                drawLine(
                    color = tickColor,
                    start = Offset(
                        center.x + (r1 * cos(angle)).toFloat(),
                        center.y + (r1 * sin(angle)).toFloat(),
                    ),
                    end = Offset(
                        center.x + (outerR * cos(angle)).toFloat(),
                        center.y + (outerR * sin(angle)).toFloat(),
                    ),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            // Gradient arc ring.
            val arcR = outerR - 22.dp.toPx()
            drawCircle(color = dim.copy(alpha = 0.35f), radius = arcR, center = center,
                style = Stroke(width = 5.dp.toPx()))
            if (sweep > 1f) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(secondary, primary, secondary),
                        center = center,
                    ),
                    startAngle = rotation,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(center.x - arcR, center.y - arcR),
                    size = Size(arcR * 2, arcR * 2),
                    style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
                )
            }
            // Inner disc.
            drawCircle(color = disc, radius = arcR - 14.dp.toPx(), center = center)
            drawCircle(
                color = accent.copy(alpha = 0.7f),
                radius = arcR - 14.dp.toPx(),
                center = center,
                style = Stroke(width = 2.dp.toPx()),
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(28.dp),
        ) {
            ShieldGlyph(
                color = if (running) primary else MaterialTheme.colorScheme.onSurfaceVariant,
                active = running,
                modifier = Modifier.size(64.dp),
            )
            Text(
                text = buttonLabel,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Counter that rolls to its new value; settles and stops (no idle
 * animation) once reached. Clamped to Int range for the animation. */
@Composable
private fun animatedCount(value: Long): String {
    val animated by animateIntAsState(
        targetValue = value.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        animationSpec = tween(durationMillis = 600),
        label = "counter",
    )
    return formatCount(animated.toLong())
}

@Composable
private fun MiniStat(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.clearAndSetSemantics {
            contentDescription = "$label: $value"
        },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 84.dp)
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 22.dp, height = 3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Shield outline with a check (active) or power dash (stopped),
 * Canvas-drawn so no icon dependency is needed. Decorative: the
 * button label and status text carry the meaning for screen readers. */
@Composable
private fun ShieldGlyph(color: Color, active: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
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
            // Power symbol, as in the reference image.
            drawArc(
                color = color,
                startAngle = -55f,
                sweepAngle = 290f,
                useCenter = false,
                topLeft = Offset(w * 0.36f, h * 0.36f),
                size = Size(w * 0.28f, h * 0.28f),
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
            )
            drawLine(color, Offset(w * 0.5f, h * 0.3f), Offset(w * 0.5f, h * 0.48f), 3.dp.toPx(), StrokeCap.Round)
        }
    }
}
