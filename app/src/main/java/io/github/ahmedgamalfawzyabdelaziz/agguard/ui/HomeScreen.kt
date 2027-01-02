package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import androidx.compose.animation.Crossfade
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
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
import androidx.compose.ui.unit.sp
import io.github.ahmedgamalfawzyabdelaziz.agguard.R
import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CaStatus
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.DataSaved
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterStats
import kotlin.math.cos
import kotlin.math.sin

/**
 * Home hero uses a FIXED brand palette matching the user's reference
 * image exactly, independent of Material You / AMOLED (which washed
 * the neon out). Other screens keep the device theme. Ring animation
 * only runs while composed and protection is on.
 */
private val BrandBgTop = Color(0xFF0A2A33)
private val BrandBgMid = Color(0xFF071826)
private val BrandBgBottom = Color(0xFF040D16)
private val BrandCyan = Color(0xFF22C8F5)
private val BrandGreen = Color(0xFF2EE6A8)
private val BrandText = Color(0xFFF4FAFF)
private val BrandMuted = Color(0xFF9FB3C8)
private val BrandGlass = Color(0xB3122A3D)
private val BrandBorder = Color(0xFF2A4A5E)
private val BrandDisc = Color(0xFF0B2233)
@Composable
fun HomeScreen(
    stats: FilterStats.Snapshot,
    caStatus: CaStatus?,
    loadedRules: Int,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenSettings: () -> Unit,
    amoled: Boolean = false,
) {
    val running = stats.running
    val configuration = LocalConfiguration.current
    val fontScale = LocalDensity.current.fontScale
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                // AMOLED: solid black, no gradient glow over it.
                if (amoled) {
                    Brush.verticalGradient(listOf(Color.Black, Color.Black))
                } else {
                    Brush.verticalGradient(
                        listOf(BrandBgTop, BrandBgMid, BrandBgBottom),
                    )
                },
            ),
        contentAlignment = Alignment.TopCenter,
    ) {
    Column(
        modifier = Modifier
            .screenContent()
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                horizontal = screenHorizontalPadding(),
                vertical = 20.dp,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Brand lockup is always LTR (shield left, "AG-Guard") even in
        // Arabic RTL, where the split Row otherwise reversed to Guard-AG.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ShieldGlyph(
                    color = BrandCyan,
                    active = running,
                    modifier = Modifier.size(42.dp),
                )
                Row(modifier = Modifier.semantics { heading() }) {
                    // Wordmark grows with font scale only to a point;
                    // literal 34sp at effective scale 2.6 is wider
                    // than a narrow phone and clips.
                    val brandSp = cappedDisplaySp(34f, fontScale).sp
                    Text("AG-", color = BrandCyan, fontSize = brandSp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text("Guard", color = BrandText, fontSize = brandSp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
        Text(
            text = stringResource(R.string.home_tap_toggle),
            style = MaterialTheme.typography.bodyMedium,
            color = BrandMuted,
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
            sizeDp = heroSizeDp(
                availableWidthDp = configuration.screenWidthDp -
                    2 * screenHorizontalPaddingDp(configuration.screenWidthDp),
                availableHeightDp = configuration.screenHeightDp,
            ),
        )

        Crossfade(
            targetState = running,
            animationSpec = tween(motionMillis(350)),
            label = "protection-status",
        ) { isRunning ->
            Text(
                text = stringResource(
                    if (isRunning) R.string.home_protection_on else R.string.home_protection_off,
                ),
                fontSize = cappedDisplaySp(28f, fontScale).sp,
                // No letter-spacing: it can disconnect Arabic script.
                fontWeight = FontWeight.Bold,
                color = if (isRunning) BrandGreen else BrandMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(
                if (running) R.string.home_status_running_sub else R.string.home_status_stopped_sub,
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = BrandMuted,
            textAlign = TextAlign.Center,
            lineHeight = 26.sp,
        )

        Spacer(Modifier.height(6.dp))
        // Real counters only: blocked / allowed / estimated data saved.
        // Three cards side by side only while each keeps a readable
        // share; narrow/large-font stacks them full-width instead of
        // clipping values like "186.0 MB".
        if (rememberShouldStackRow(minEffectiveWidthDp = 330f)) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiniStat(
                    label = stringResource(R.string.label_blocked),
                    value = animatedCount(stats.totalBlocked),
                    accent = BrandCyan,
                    modifier = Modifier.fillMaxWidth(),
                )
                MiniStat(
                    label = stringResource(R.string.label_allowed),
                    value = animatedCount(stats.totalAllowed),
                    accent = BrandGreen,
                    modifier = Modifier.fillMaxWidth(),
                )
                MiniStat(
                    label = stringResource(R.string.home_data_saved),
                    value = ltr(DataSaved.format(stats.savedBytesTotal)),
                    accent = BrandCyan,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MiniStat(
                    label = stringResource(R.string.label_blocked),
                    value = animatedCount(stats.totalBlocked),
                    accent = BrandCyan,
                    modifier = Modifier.weight(1f),
                )
                MiniStat(
                    label = stringResource(R.string.label_allowed),
                    value = animatedCount(stats.totalAllowed),
                    accent = BrandGreen,
                    modifier = Modifier.weight(1f),
                )
                MiniStat(
                    label = stringResource(R.string.home_data_saved),
                    value = ltr(DataSaved.format(stats.savedBytesTotal)),
                    accent = BrandCyan,
                    modifier = Modifier.weight(1f),
                )
            }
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
        Surface(
            onClick = onOpenSettings,
            shape = RoundedCornerShape(999.dp),
            color = BrandGlass,
            border = BorderStroke(1.dp, BrandBorder),
            modifier = Modifier.heightIn(min = 48.dp)
                .semantics { contentDescription = "$httpsStatus. $httpsHint" },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            ) {
                Box(Modifier.size(10.dp).clip(CircleShape)
                    .background(if (httpsActive) BrandGreen else BrandMuted))
                Text(
                    text = if (httpsActive) stringResource(R.string.home_secure_pill) else httpsStatus,
                    color = BrandText, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
            }
        }
        val shownRules = stats.blocklistRules
        if (shownRules > 0) {
            Text(
                text = stringResource(R.string.home_loaded_rules, formatCount(shownRules)),
                style = MaterialTheme.typography.bodySmall,
                color = BrandMuted,
                textAlign = TextAlign.Center,
            )
        }
        Text(
            text = stringResource(R.string.home_tagline),
            style = MaterialTheme.typography.bodySmall,
            color = BrandMuted,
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
}

/**
 * Glowing shield button: tick ring + gradient arc (rotating slowly
 * while running), inner disc, shield-with-power glyph, action label.
 * One Canvas + one infinite transition; static when stopped.
 */
@Composable
private fun ShieldHero(running: Boolean, buttonLabel: String, onClick: () -> Unit, sizeDp: Int = 292) {
    val primary = BrandCyan
    val secondary = BrandGreen
    val dim = BrandBorder
    val disc = BrandDisc
    // Idle drain rule: the infinite transition exists only while
    // protection is on and this screen is composed (foreground).
    // Stopped or backgrounded = zero animation work.
    // Animation states are read only inside the Canvas draw lambda
    // (and the press graphicsLayer below), never in composition:
    // each frame then redraws the ring without recomposing the
    // whole hero. Same values, same visuals.
    var rotationState: State<Float>? = null
    var pulseState: State<Float>? = null
    val reducedMotion = rememberReducedMotion()
    if (running && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "shield-ring")
        rotationState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 24_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "ring-rotation",
        )
        pulseState = transition.animateFloat(
            initialValue = 0.55f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 4_800, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "ring-pulse",
        )
    }
    // State transition: ring sweep + accent color animate on toggle.
    val sweepState = animateFloatAsState(
        targetValue = if (running) 300f else 0f,
        animationSpec = tween(durationMillis = motionMillis(700)),
        label = "ring-sweep",
    )
    val accentState = animateColorAsState(
        targetValue = if (running) primary else dim,
        animationSpec = tween(durationMillis = motionMillis(500)),
        label = "ring-accent",
    )
    // Press feedback: scale down + ripple + haptic tick.
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScaleState = animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = tween(durationMillis = motionMillis(120)),
        label = "press-scale",
    )
    val haptics = LocalHapticFeedback.current
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .graphicsLayer {
                val scale = pressScaleState.value
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = false, radius = (sizeDp / 2).dp),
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
            val rotation = if (running) rotationState?.value ?: 0f else 0f
            val pulse = pulseState?.value ?: 0.7f
            val sweep = sweepState.value
            val accent = accentState.value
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
            drawArc(
                brush = Brush.sweepGradient(listOf(primary, secondary, primary), center = center),
                startAngle = -rotation, sweepAngle = if (running) 300f else 120f,
                useCenter = false,
                topLeft = Offset(center.x - (arcR - 12.dp.toPx()), center.y - (arcR - 12.dp.toPx())),
                size = Size((arcR - 12.dp.toPx()) * 2, (arcR - 12.dp.toPx()) * 2),
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
            )
            // Inner disc.
            drawCircle(color = disc, radius = arcR - 24.dp.toPx(), center = center)
            drawCircle(
                color = accent.copy(alpha = 0.7f),
                radius = arcR - 14.dp.toPx(),
                center = center,
                style = Stroke(width = 2.dp.toPx()),
            )
        }
        ShieldGlyph(
            color = if (running) BrandGreen else BrandMuted,
            active = false,
            modifier = Modifier.size((sizeDp * 0.315f).dp),
        )
    }
}

/** Counter that rolls to its new value; settles and stops (no idle
 * animation) once reached. Clamped to Int range for the animation. */
@Composable
private fun animatedCount(value: Long): String {
    // 350ms so the roll settles between 500ms statistics refreshes
    // instead of animating continuously while home is open.
    val animated by animateIntAsState(
        targetValue = value.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        animationSpec = tween(durationMillis = motionMillis(350)),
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
            containerColor = BrandGlass,
        ),
        border = BorderStroke(1.dp, BrandBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 84.dp)
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = BrandMuted,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = value,
                // One type step down at large system fonts so values
                // like "186.0 MB" fit their third of the row instead
                // of clipping; semantics above carry the full text.
                style = if (LocalDensity.current.fontScale >= 1.3f) {
                    MaterialTheme.typography.titleMedium
                } else {
                    MaterialTheme.typography.titleLarge
                },
                fontWeight = FontWeight.Bold,
                color = BrandText,
                textAlign = TextAlign.Center,
                maxLines = 2,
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
