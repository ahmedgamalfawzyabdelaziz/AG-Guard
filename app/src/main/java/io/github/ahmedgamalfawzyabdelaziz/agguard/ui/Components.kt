package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Numbers are always rendered left-to-right with Western digits, wrapped in
 * Unicode bidi isolates (U+2066/U+2069) so they cannot be reordered inside
 * Arabic (RTL) sentences — this fixes the garbled statistics line seen in
 * v0.1.4 screenshots.
 */
fun ltr(text: String): String = "\u2066$text\u2069"

fun formatCount(value: Long): String =
    ltr(NumberFormat.getIntegerInstance(Locale.US).format(value))

fun formatCount(value: Int): String = formatCount(value.toLong())

fun formatPercent(fraction: Float): String =
    ltr("${(fraction.coerceIn(0f, 1f) * 100).roundToInt()}%")

@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            content()
        }
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Label on the start side, LTR-isolated value on the end side. */
@Composable
fun ValueRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Small colored dot + text, for CA/inspection status lines. */
@Composable
fun StatusRow(text: String, ok: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val dotColor = if (ok) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outline
        }
        Canvas(modifier = Modifier.size(10.dp)) {
            drawCircle(color = dotColor, radius = size.minDimension / 2f)
        }
        Text(text = text, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Blocked-ratio ring drawn with plain Compose Canvas — no chart library,
 * keeping the APK and runtime footprint minimal.
 */
@Composable
fun RatioRing(fraction: Float, centerText: String, modifier: Modifier = Modifier) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val arcColor = MaterialTheme.colorScheme.primary
    Box(modifier = modifier.size(132.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(132.dp)) {
            val stroke = 14.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            val sweep = fraction.coerceIn(0f, 1f) * 360f
            if (sweep > 0f) {
                drawArc(
                    color = arcColor,
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
        Text(
            text = centerText,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}

enum class TabIconKind { HOME, DASHBOARD, LOG, SETTINGS }

/**
 * Minimal line icons drawn on Canvas, so the app needs no material-icons
 * dependency (which would add megabytes for four glyphs).
 */
@Composable
fun TabIcon(kind: TabIconKind, color: Color) {
    Canvas(modifier = Modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        when (kind) {
            TabIconKind.HOME -> {
                // Roof + walls.
                drawLine(color, Offset(w * 0.12f, h * 0.48f), Offset(w * 0.5f, h * 0.14f), stroke.width, StrokeCap.Round)
                drawLine(color, Offset(w * 0.5f, h * 0.14f), Offset(w * 0.88f, h * 0.48f), stroke.width, StrokeCap.Round)
                drawLine(color, Offset(w * 0.24f, h * 0.42f), Offset(w * 0.24f, h * 0.86f), stroke.width, StrokeCap.Round)
                drawLine(color, Offset(w * 0.76f, h * 0.42f), Offset(w * 0.76f, h * 0.86f), stroke.width, StrokeCap.Round)
                drawLine(color, Offset(w * 0.24f, h * 0.86f), Offset(w * 0.76f, h * 0.86f), stroke.width, StrokeCap.Round)
            }
            TabIconKind.DASHBOARD -> {
                // Three bars.
                val base = h * 0.86f
                drawLine(color, Offset(w * 0.24f, base), Offset(w * 0.24f, h * 0.52f), stroke.width * 1.6f, StrokeCap.Round)
                drawLine(color, Offset(w * 0.5f, base), Offset(w * 0.5f, h * 0.22f), stroke.width * 1.6f, StrokeCap.Round)
                drawLine(color, Offset(w * 0.76f, base), Offset(w * 0.76f, h * 0.38f), stroke.width * 1.6f, StrokeCap.Round)
            }
            TabIconKind.LOG -> {
                // List lines with dots.
                for ((index, y) in listOf(0.26f, 0.5f, 0.74f).withIndex()) {
                    drawCircle(color, radius = 2.dp.toPx(), center = Offset(w * 0.2f, h * y))
                    val endX = if (index == 1) 0.68f else 0.84f
                    drawLine(color, Offset(w * 0.36f, h * y), Offset(w * endX, h * y), stroke.width, StrokeCap.Round)
                }
            }
            TabIconKind.SETTINGS -> {
                // Gear: circle + spokes.
                drawCircle(color, radius = w * 0.2f, center = center, style = stroke)
                for (i in 0 until 8) {
                    val angle = Math.toRadians(i * 45.0)
                    val inner = w * 0.3f
                    val outer = w * 0.42f
                    drawLine(
                        color,
                        Offset(center.x + (inner * kotlin.math.cos(angle)).toFloat(), center.y + (inner * kotlin.math.sin(angle)).toFloat()),
                        Offset(center.x + (outer * kotlin.math.cos(angle)).toFloat(), center.y + (outer * kotlin.math.sin(angle)).toFloat()),
                        stroke.width,
                        StrokeCap.Round,
                    )
                }
            }
        }
    }
}
