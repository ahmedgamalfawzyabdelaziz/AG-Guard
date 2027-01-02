package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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

/**
 * True when the user turned system animations off (animator duration
 * scale 0, the Android reduced-motion signal). Decorative motion then
 * snaps instead of animating, and the home ring stops rotating.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    // Re-read on every resume: toggling system animations in Android
    // settings and coming back must take effect without a restart.
    var resumeTick by remember { mutableIntStateOf(0) }
    val lifecycle = (context as? androidx.activity.ComponentActivity)
        ?.lifecycle
    DisposableEffect(lifecycle) {
        if (lifecycle == null) {
            onDispose { }
        } else {
            val observer = androidx.lifecycle.LifecycleEventObserver {
                    _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                    resumeTick++
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
    }
    return remember(context, resumeTick) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

// ------------------------------------------------------------ responsive
// Layout adapts to the AVAILABLE width and the EFFECTIVE font scale
// (system scale x in-app text size, already folded into LocalDensity
// by the theme) — never to a device model. Text grows with fontScale
// while dp width does not, so the width that matters for whether a
// row fits is width / fontScale.

/** Width in "normal-font dp" for fit decisions. */
internal fun effectiveWidthDp(widthDp: Int, fontScale: Float): Float =
    widthDp / fontScale.coerceAtLeast(0.5f)

/** True when a side-by-side row would squeeze/clip its text. */
internal fun shouldStackRow(
    widthDp: Int,
    fontScale: Float,
    minEffectiveWidthDp: Float = 320f,
): Boolean = effectiveWidthDp(widthDp, fontScale) <= minEffectiveWidthDp

/** Screen side padding: tighter on narrow phones, roomy otherwise. */
internal fun screenHorizontalPaddingDp(widthDp: Int): Int =
    if (widthDp < 360) 12 else 20

/** Card inner padding, same idea one step down. */
internal fun cardPaddingDp(widthDp: Int): Int =
    if (widthDp < 360) 14 else 18

/**
 * Home hero diameter: the full 292dp when it fits, otherwise bounded
 * by the available width and by about half the available height so a
 * short/landscape screen still shows status and counters below it.
 */
internal fun heroSizeDp(availableWidthDp: Int, availableHeightDp: Int): Int {
    val cap = minOf(292, availableWidthDp, (availableHeightDp * 0.52f).toInt())
    // Floor of 160 only where it fits: a narrower/shorter window
    // (split-screen) must shrink below it, never overflow/clip.
    return cap.coerceAtLeast(minOf(160, cap)).coerceAtLeast(0)
}

/**
 * Display text (brand/status) that may grow with font scale up to a
 * point, then holds: at effective scale 2.6 a literal 34sp wordmark
 * is wider than a narrow phone and clips. Body text is never capped
 * this way — only the fixed-size display lines.
 */
internal fun cappedDisplaySp(baseSp: Float, fontScale: Float): Float =
    baseSp / maxOf(1f, fontScale / 1.3f)

/** Bottom-nav labels: all shown unless narrow/large-font, where only
 *  the selected tab is labelled (icons + selected label stay clear). */
internal fun showAllNavLabels(widthDp: Int, fontScale: Float): Boolean =
    effectiveWidthDp(widthDp, fontScale) >= 290f

@Composable
fun rememberShouldStackRow(minEffectiveWidthDp: Float = 320f): Boolean =
    shouldStackRow(
        LocalConfiguration.current.screenWidthDp,
        LocalDensity.current.fontScale,
        minEffectiveWidthDp,
    )

@Composable
fun screenHorizontalPadding(): androidx.compose.ui.unit.Dp =
    screenHorizontalPaddingDp(
        LocalConfiguration.current.screenWidthDp,
    ).dp

/** Motion duration honoring reduced motion: 0 = snap, no animation. */
@Composable
fun motionMillis(defaultMillis: Int): Int =
    if (rememberReducedMotion()) 0 else defaultMillis

/** Cap content width on tablets/foldables; phones are unaffected. */
fun Modifier.screenContent(): Modifier = this.widthIn(max = 680.dp)

/**
 * One settings toggle as a full-width row: the whole row (not just the
 * switch) is the touch target and a single switch node for screen
 * readers, so title + explanation + state are read together.
 */
@Composable
fun SettingSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .semantics(mergeDescendants = true) {}
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // The row owns the toggle semantics; the switch is visual only.
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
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
            modifier = Modifier.padding(
                cardPaddingDp(LocalConfiguration.current.screenWidthDp).dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.clearAndSetSemantics {
            contentDescription = "$label: $value"
        },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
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

/** Label on the start side, LTR-isolated value on the end side. */
@Composable
fun ValueRow(label: String, value: String) {
    // At large system font sizes side-by-side columns squeeze the
    // Arabic label into wrapped fragments; stack label over value so
    // each keeps the full width and stays on one line where possible.
    if (LocalDensity.current.fontScale >= 1.3f) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .clearAndSetSemantics { contentDescription = "$label: $value" },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .clearAndSetSemantics { contentDescription = "$label: $value" },
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            // Equal shares: a wider value share squeezed the label
            // column until Arabic wrapped ("total requests" broke in
            // two even at normal font size).
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Small colored dot + text, for CA/inspection status lines. */
@Composable
fun StatusRow(text: String, ok: Boolean) {
    Row(
        modifier = Modifier
            .heightIn(min = 32.dp)
            .clearAndSetSemantics { contentDescription = text },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val dotColor by animateColorAsState(
            targetValue = if (ok) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outline
            },
            animationSpec = tween(motionMillis(300)),
            label = "status-dot",
        )
        // Shape carries the state too, not color alone: filled disc
        // when ok, hollow ring when not.
        Canvas(modifier = Modifier.size(10.dp)) {
            if (ok) {
                drawCircle(color = dotColor, radius = size.minDimension / 2f)
            } else {
                drawCircle(
                    color = dotColor,
                    radius = size.minDimension / 2f - 1.dp.toPx(),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }
        Text(text = text, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Blocked-ratio ring drawn with plain Compose Canvas — no chart library,
 * keeping the APK and runtime footprint minimal.
 */
@Composable
fun RatioRing(
    fraction: Float,
    centerText: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    ringSize: androidx.compose.ui.unit.Dp = 132.dp,
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val arcColor = MaterialTheme.colorScheme.primary
    // 350ms: statistics refresh every 500ms while a screen is open, so
    // a longer tween never settles and the ring animates forever.
    val animatedFraction by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = tween(motionMillis(350)),
        label = "ratio-ring",
    )
    Box(
        modifier = modifier
            .size(ringSize)
            .then(
                if (contentDescription != null) {
                    Modifier.clearAndSetSemantics {
                        this.contentDescription = contentDescription
                    }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(ringSize)) {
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
            val sweep = animatedFraction * 360f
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

/** Human download speed, e.g. 20 KB/s or 1.4 MB/s. */
fun formatSpeed(bytesPerSecond: Long): String = when {
    bytesPerSecond >= 1024 * 1024 ->
        String.format(java.util.Locale.US, "%.1f MB/s", bytesPerSecond / 1048576.0)
    bytesPerSecond >= 1024 -> "${bytesPerSecond / 1024} KB/s"
    else -> "$bytesPerSecond B/s"
}
