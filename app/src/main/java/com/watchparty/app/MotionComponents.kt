package com.watchparty.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Lightweight animated music equalizer bars.
 * Only runs an infinite transition when [playing] is true; calmly settles when paused.
 */
@Composable
internal fun AnimatedEqualizerBars(
    playing: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    barCount: Int = 3,
    maxHeight: Dp = 14.dp,
    barWidth: Dp = 3.dp,
    barSpacing: Dp = 2.dp,
    crossfading: Boolean = false,
) {
    val phase = if (playing) {
        val transition = rememberInfiniteTransition(label = "eqPhase")
        val p by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = if (crossfading) 760 else 1150,
                    easing = LinearEasing,
                ),
                repeatMode = RepeatMode.Restart,
            ),
            label = "eqWave",
        )
        p
    } else {
        0f
    }

    val activeWeight by animateFloatAsState(
        targetValue = if (playing) 1f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "eqActiveWeight",
    )

    val totalW = barWidth * barCount + barSpacing * (barCount - 1).coerceAtLeast(0)
    Canvas(modifier = modifier.size(width = totalW, height = maxHeight)) {
        val bw = barWidth.toPx()
        val gap = barSpacing.toPx()
        val maxH = size.height
        val radius = bw / 2f
        val restingHeights = floatArrayOf(0.32f, 0.52f, 0.36f, 0.44f)
        val freqMults = floatArrayOf(1.0f, 1.35f, 0.85f, 1.15f)
        val phaseOffsets = floatArrayOf(0.0f, 1.65f, 3.35f, 4.9f)

        for (i in 0 until barCount) {
            val rest = restingHeights[i % restingHeights.size]
            val wave = 0.24f + 0.74f * ((sin((phase * freqMults[i % freqMults.size]) + phaseOffsets[i % phaseOffsets.size]) + 1f) * 0.5f)
            val frac = (rest + (wave - rest) * activeWeight).coerceIn(0.22f, 1f)
            val h = (maxH * frac).coerceAtLeast(bw)
            val x = i * (bw + gap)
            drawRoundRect(
                color = color,
                topLeft = Offset(x, maxH - h),
                size = Size(bw, h),
                cornerRadius = CornerRadius(radius, radius),
            )
        }
    }
}

/**
 * Odometer-style vertical rolling integer counter with tabular numerals.
 */
@Composable
internal fun AnimatedCounterText(
    count: Int,
    color: Color,
    fontSize: TextUnit,
    fontWeight: FontWeight = FontWeight.Bold,
    fontFamily: FontFamily = FontFamily.SansSerif,
    prefix: String = "",
    suffix: String = "",
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (prefix.isNotEmpty()) {
            Text(
                text = prefix,
                color = color,
                fontSize = fontSize,
                fontWeight = fontWeight,
                fontFamily = fontFamily,
                maxLines = 1,
            )
        }
        AnimatedContent(
            targetState = count,
            transitionSpec = {
                if (targetState >= initialState) {
                    (slideInVertically(tween(190)) { it / 2 } + fadeIn(tween(170))) togetherWith
                        (slideOutVertically(tween(170)) { -it / 2 } + fadeOut(tween(140)))
                } else {
                    (slideInVertically(tween(190)) { -it / 2 } + fadeIn(tween(170))) togetherWith
                        (slideOutVertically(tween(170)) { it / 2 } + fadeOut(tween(140)))
                }.using(SizeTransform(clip = false))
            },
            label = "counterRoll",
        ) { value ->
            Text(
                text = value.toString(),
                color = color,
                fontSize = fontSize,
                fontWeight = fontWeight,
                fontFamily = fontFamily,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
            )
        }
        if (suffix.isNotEmpty()) {
            Text(
                text = suffix,
                color = color,
                fontSize = fontSize,
                fontWeight = fontWeight,
                fontFamily = fontFamily,
                maxLines = 1,
            )
        }
    }
}

/**
 * Smooth scale + fade morph between Play arrow and Pause bars.
 */
@Composable
internal fun AnimatedPlayPauseIcon(
    paused: Boolean,
    tint: Color,
    playIconSize: Dp = 32.dp,
    pauseBarWidth: Dp = 5.5.dp,
    pauseBarHeight: Dp = 20.dp,
    pauseBarGap: Dp = 5.5.dp,
) {
    AnimatedContent(
        targetState = paused,
        transitionSpec = {
            (scaleIn(initialScale = 0.66f, animationSpec = spring(dampingRatio = 0.68f, stiffness = 520f)) +
                fadeIn(tween(150))) togetherWith
                (scaleOut(targetScale = 0.66f, animationSpec = tween(110)) + fadeOut(tween(110)))
        },
        label = "playPauseMorph",
    ) { isPaused ->
        if (isPaused) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = "Play",
                tint = tint,
                modifier = Modifier.size(playIconSize),
            )
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(pauseBarGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(width = pauseBarWidth, height = pauseBarHeight)
                        .clip(RoundedCornerShape(2.dp))
                        .background(tint),
                )
                Box(
                    Modifier
                        .size(width = pauseBarWidth, height = pauseBarHeight)
                        .clip(RoundedCornerShape(2.dp))
                        .background(tint),
                )
            }
        }
    }
}

/**
 * Spring-animated sliding capsule segmented control (Browse/Party & Admin tabs).
 */
@Composable
internal fun SlidingSegmentedTabs(
    labels: List<String>,
    selectedIndex: Int,
    activeBg: Color,
    activeBorder: Color,
    activeTextColor: Color,
    inactiveTextColor: Color,
    trackBg: Color,
    trackBorder: Color,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 36.dp,
    cornerRadius: Dp = 18.dp,
    fontSize: TextUnit = 13.sp,
) {
    if (labels.isEmpty()) return
    val haptic = LocalHapticFeedback.current
    val safeSelected = selectedIndex.coerceIn(0, labels.lastIndex)
    val innerCorner = (cornerRadius - 3.dp).coerceAtLeast(8.dp)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(cornerRadius))
            .background(trackBg)
            .border(1.dp, trackBorder, RoundedCornerShape(cornerRadius))
            .padding(3.dp),
    ) {
        val count = labels.size
        val slotWidth = maxWidth / count
        val indicatorOffset by animateDpAsState(
            targetValue = slotWidth * safeSelected,
            animationSpec = spring(
                dampingRatio = 0.78f,
                stiffness = 430f,
            ),
            label = "tabIndicatorSlide",
        )

        // Sliding elevated active capsule
        Box(
            modifier = Modifier
                .offset(x = indicatorOffset)
                .width(slotWidth)
                .height(height)
                .shadow(3.dp, RoundedCornerShape(innerCorner))
                .clip(RoundedCornerShape(innerCorner))
                .background(activeBg)
                .border(1.dp, activeBorder, RoundedCornerShape(innerCorner)),
        )

        // Foreground labels
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(height),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { index, label ->
                val selected = index == safeSelected
                val textColor by animateColorAsState(
                    targetValue = if (selected) activeTextColor else inactiveTextColor,
                    animationSpec = tween(180),
                    label = "tabLabelColor$index",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(innerCorner))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (!selected) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            onSelect(index)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = textColor,
                        fontSize = fontSize,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        fontFamily = FontFamily.SansSerif,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Lightweight GPU shimmer skeleton card for music search loading states.
 */
@Composable
internal fun ShimmerLoadingRow(
    accent: Color = Wa.Green,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val shimmerX by transition.animateFloat(
        initialValue = -0.6f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerOffset",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF151F27))
            .border(1.dp, Wa.DarkLine.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.06f),
                accent.copy(alpha = 0.16f),
                Color.White.copy(alpha = 0.06f),
            ),
            start = Offset(shimmerX * 420f - 180f, 0f),
            end = Offset(shimmerX * 420f + 180f, 80f),
        )
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(brush),
        )
        Spacer(Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.76f)
                    .height(12.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(brush),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.46f)
                    .height(9.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(brush),
            )
        }
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(brush),
        )
    }
}

/**
 * Draw-phase breathing ambient aurora behind the Room screen.
 * Intensifies softly during Crossfade blends while staying ultra-lightweight.
 */
internal fun Modifier.ambientAuroraBackground(
    palette: AmbientPalette,
    playing: Boolean,
    crossfading: Boolean,
): Modifier = composed {
    val drift = if (playing || crossfading) {
        val inf = rememberInfiniteTransition(label = "auroraDrift")
        val v by inf.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = if (crossfading) 4_800 else 11_000,
                    easing = LinearEasing,
                ),
                repeatMode = RepeatMode.Restart,
            ),
            label = "auroraAngle",
        )
        v
    } else {
        0f
    }

    val boostAlpha by animateFloatAsState(
        targetValue = when {
            crossfading -> 0.24f
            playing -> 0.13f
            else -> 0.07f
        },
        animationSpec = tween(650),
        label = "auroraBoost",
    )

    drawBehind {
        // Base ambient vertical gradient
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(palette.surfaceTop, palette.surfaceMid, Wa.DarkBg),
            ),
        )
        val w = size.width
        val h = size.height
        val cx1 = w * (0.25f + 0.14f * cos(drift))
        val cy1 = h * (0.14f + 0.05f * sin(drift))
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(palette.accent.copy(alpha = boostAlpha), Color.Transparent),
                center = Offset(cx1, cy1),
                radius = w * 0.72f,
            ),
            radius = w * 0.72f,
            center = Offset(cx1, cy1),
        )
        val cx2 = w * (0.80f - 0.12f * sin(drift))
        val cy2 = h * (0.36f + 0.06f * cos(drift))
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(palette.accent.copy(alpha = boostAlpha * 0.65f), Color.Transparent),
                center = Offset(cx2, cy2),
                radius = w * 0.58f,
            ),
            radius = w * 0.58f,
            center = Offset(cx2, cy2),
        )
    }
}

/**
 * Audio-reactive concentric sonar pulse rings around the live Voice Mic button.
 */
@Composable
internal fun SonarPulseRings(
    active: Boolean,
    speaking: Boolean,
    audioLevel: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    if (!active) return
    val transition = rememberInfiniteTransition(label = "sonarPulse")
    val ring1 by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (speaking) 950 else 1700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sonarR1",
    )
    val ring2 by transition.animateFloat(
        initialValue = 0.5f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (speaking) 950 else 1700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sonarR2",
    )

    val amp = if (speaking) (0.55f + audioLevel.coerceIn(0f, 1f) * 0.45f) else 0.28f

    Canvas(modifier = modifier) {
        val baseR = size.minDimension * 0.36f
        val maxExtra = size.minDimension * 0.22f * (0.7f + 0.3f * amp)
        val center = Offset(size.width / 2f, size.height / 2f)

        listOf(ring1, ring2 % 1f).forEach { p ->
            val r = baseR + maxExtra * p
            val alpha = ((1f - p) * (if (speaking) 0.55f else 0.28f)).coerceIn(0f, 1f)
            drawCircle(
                color = color.copy(alpha = alpha),
                radius = r,
                center = center,
                style = Stroke(width = (2.2.dp.toPx() * (1f - p * 0.45f)).coerceAtLeast(1f)),
            )
        }
    }
}

/**
 * YouTube-style double-tap seek ripple arc + animated sequential chevron arrows.
 */
@Composable
internal fun SeekRippleOverlay(
    isLeft: Boolean,
    tick: Int,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(tick) {
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 560, easing = FastOutSlowInEasing),
        )
    }

    val p = progress.value
    Box(
        modifier = modifier
            .fillMaxHeight()
            .fillMaxWidth(0.42f),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val originX = if (isLeft) -w * 0.18f else w * 1.18f
            val center = Offset(originX, h * 0.5f)
            val maxR = maxOf(w * 1.15f, h * 0.85f)
            val rippleR = maxR * (0.35f + 0.65f * p)
            val bgAlpha = (0.32f * (1f - p * 0.55f)).coerceIn(0f, 0.32f)

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentColor.copy(alpha = bgAlpha * 0.7f),
                        Color.Black.copy(alpha = bgAlpha),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = rippleR,
                ),
                radius = rippleR,
                center = center,
            )

            // Expanding subtle accent arc ring
            val ringAlpha = ((1f - p) * 0.55f).coerceIn(0f, 0.55f)
            drawCircle(
                color = accentColor.copy(alpha = ringAlpha),
                radius = rippleR * 0.82f,
                center = center,
                style = Stroke(width = 2.dp.toPx()),
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer {
                alpha = if (p > 0.78f) ((1f - p) / 0.22f).coerceIn(0f, 1f) else 1f
                val sc = 0.90f + 0.12f * (1f - abs(p - 0.35f)).coerceIn(0f, 1f)
                scaleX = sc
                scaleY = sc
            },
        ) {
            // 3 staggered animated chevrons
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val order = if (isLeft) listOf(2, 1, 0) else listOf(0, 1, 2)
                order.forEach { stepIdx ->
                    val wave = ((p * 2.2f - stepIdx * 0.25f).coerceIn(0f, 1f))
                    val cAlpha = (0.28f + 0.72f * sin(wave * PI).toFloat()).coerceIn(0.22f, 1f)
                    Canvas(modifier = Modifier.size(width = 9.dp, height = 14.dp)) {
                        val cw = size.width
                        val ch = size.height
                        val path = Path().apply {
                            if (isLeft) {
                                moveTo(cw * 0.78f, ch * 0.14f)
                                lineTo(cw * 0.22f, ch * 0.50f)
                                lineTo(cw * 0.78f, ch * 0.86f)
                            } else {
                                moveTo(cw * 0.22f, ch * 0.14f)
                                lineTo(cw * 0.78f, ch * 0.50f)
                                lineTo(cw * 0.22f, ch * 0.86f)
                            }
                        }
                        drawPath(
                            path = path,
                            color = Color.White.copy(alpha = cAlpha),
                            style = Stroke(
                                width = 2.3.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                        )
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "10s",
                color = Color.White,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
    }
}

/**
 * Smooth swipe-left-to-remove wrapper for Up Next queue items with spring snap-back
 * and a crisp red delete reveal behind the row.
 */
@Composable
internal fun SwipeToRemoveQueueRow(
    key: Any,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val offsetX = remember(key) { Animatable(0f) }
    val dismissThresholdPx = with(density) { 96.dp.toPx() }
    val maxDragPx = with(density) { 150.dp.toPx() }
    var crossedHaptic by remember(key) { mutableStateOf(false) }

    val dragFraction = (-offsetX.value / dismissThresholdPx).coerceIn(0f, 1.2f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp)),
    ) {
        // Red delete reveal layer behind the swiping card
        if (offsetX.value < -2f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(Wa.Red.copy(alpha = (0.22f + 0.55f * dragFraction.coerceAtMost(1f))))
                    .padding(end = 18.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.graphicsLayer {
                        val s = 0.82f + 0.22f * dragFraction.coerceAtMost(1f)
                        scaleX = s
                        scaleY = s
                        alpha = dragFraction.coerceIn(0.25f, 1f)
                    },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = if (dragFraction >= 1f) "Release" else "Remove",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // Foreground draggable content
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .pointerInput(key, enabled) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            scope.launch {
                                if (offsetX.value <= -dismissThresholdPx) {
                                    offsetX.animateTo(
                                        targetValue = -maxDragPx * 2.2f,
                                        animationSpec = tween(170, easing = FastOutSlowInEasing),
                                    )
                                    onRemove()
                                } else {
                                    offsetX.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMedium,
                                        ),
                                    )
                                }
                                crossedHaptic = false
                            }
                        },
                        onDragCancel = {
                            scope.launch {
                                offsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMedium,
                                    ),
                                )
                                crossedHaptic = false
                            }
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            scope.launch {
                                val next = (offsetX.value + dragAmount).coerceIn(-maxDragPx, 0f)
                                offsetX.snapTo(next)
                                val nowCrossed = next <= -dismissThresholdPx
                                if (nowCrossed && !crossedHaptic) {
                                    crossedHaptic = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                } else if (!nowCrossed && crossedHaptic) {
                                    crossedHaptic = false
                                }
                            }
                        },
                    )
                },
        ) {
            content()
        }
    }
}
