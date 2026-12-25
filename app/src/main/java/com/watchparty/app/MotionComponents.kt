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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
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
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val EQ_RESTING_HEIGHTS = floatArrayOf(0.32f, 0.52f, 0.36f, 0.44f)
private val EQ_FREQ_MULTS = floatArrayOf(1.0f, 1.35f, 0.85f, 1.15f)
private val EQ_PHASE_OFFSETS = floatArrayOf(0.0f, 1.65f, 3.35f, 4.9f)
private val AURORA_BG_COLORS = listOf(Color(0xFF0E1622), Color(0xFF0B1016), Wa.DarkBg)

/**
 * Lightweight animated music equalizer bars.
 * Preserves continuous phase across pause/crossfade and reads animated state in draw phase only.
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
    val phaseState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        var lastNanos = 0L
        val twoPi = (2.0 * PI).toFloat()
        while (true) {
            withFrameNanos { nanos ->
                if (lastNanos != 0L) {
                    val dt = ((nanos - lastNanos).coerceIn(0L, 64_000_000L)) / 1_000_000_000f
                    val speed = twoPi / (if (crossfading) 0.76f else 1.15f)
                    phaseState.floatValue = (phaseState.floatValue + dt * speed) % twoPi
                }
                lastNanos = nanos
            }
        }
    }

    val activeWeightState = animateFloatAsState(
        targetValue = if (playing) 1f else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "eqActiveWeight",
    )

    val totalW = barWidth * barCount + barSpacing * (barCount - 1).coerceAtLeast(0)
    Canvas(modifier = modifier.size(width = totalW, height = maxHeight)) {
        val phase = phaseState.floatValue
        val activeWeight = activeWeightState.value
        val bw = barWidth.toPx()
        val gap = barSpacing.toPx()
        val maxH = size.height
        val radius = bw / 2f

        for (i in 0 until barCount) {
            val rest = EQ_RESTING_HEIGHTS[i % EQ_RESTING_HEIGHTS.size]
            val wave = 0.24f + 0.74f * ((sin((phase * EQ_FREQ_MULTS[i % EQ_FREQ_MULTS.size]) + EQ_PHASE_OFFSETS[i % EQ_PHASE_OFFSETS.size]) + 1f) * 0.5f)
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
            .background(trackBg, RoundedCornerShape(cornerRadius))
            .border(1.dp, trackBorder, RoundedCornerShape(cornerRadius))
            .padding(3.dp),
    ) {
        val density = LocalDensity.current
        val count = labels.size
        val slotWidth = maxWidth / count
        val slotWidthPx = with(density) { slotWidth.toPx() }
        val indicatorOffsetPx = animateFloatAsState(
            targetValue = slotWidthPx * safeSelected,
            animationSpec = spring(
                dampingRatio = 0.78f,
                stiffness = 430f,
            ),
            label = "tabIndicatorSlide",
        )

        // Sliding elevated active capsule
        Box(
            modifier = Modifier
                .offset { IntOffset(indicatorOffsetPx.value.roundToInt(), 0) }
                .width(slotWidth)
                .heightIn(min = height)
                .shadow(3.dp, RoundedCornerShape(innerCorner), clip = false)
                .clip(RoundedCornerShape(innerCorner))
                .background(activeBg)
                .border(1.dp, activeBorder, RoundedCornerShape(innerCorner)),
        )

        // Foreground labels
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = height),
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
                        .heightIn(min = height)
                        .clip(RoundedCornerShape(innerCorner))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (!selected) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            onSelect(index)
                        }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = textColor,
                        fontSize = fontSize,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/**
 * Draw-phase GPU shimmer skeleton card for music search loading states (zero per-frame recomposition).
 */
@Composable
internal fun ShimmerLoadingRow(
    accent: Color = Wa.Accent,
    modifier: Modifier = Modifier,
    dark: Boolean = LocalWpColors.current.isDark,
) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val shimmerState = transition.animateFloat(
        initialValue = -0.45f,
        targetValue = 1.45f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerOffset",
    )

    val baseTone = if (dark) Color.White.copy(alpha = 0.06f) else Color(0x140F172A)
    val sweepTone = accent.copy(alpha = if (dark) 0.18f else 0.22f)

    fun Modifier.shimmerDraw(): Modifier = this.drawWithCache {
        val w = size.width.coerceAtLeast(1f)
        val h = size.height.coerceAtLeast(1f)
        val sweepW = (w * 0.65f).coerceAtLeast(80f)
        val brush = Brush.linearGradient(
            colors = listOf(baseTone, sweepTone, baseTone),
            start = Offset(-sweepW, 0f),
            end = Offset(sweepW, h),
        )
        onDrawBehind {
            drawRect(baseTone)
            val travel = w + sweepW * 2f
            val dx = shimmerState.value * travel - sweepW * 0.5f
            translate(left = dx, top = 0f) {
                drawRect(brush)
            }
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .iosGlassSurface(RoundedCornerShape(16.dp), dark = dark)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .shimmerDraw(),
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
                    .shimmerDraw(),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.46f)
                    .height(9.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .shimmerDraw(),
            )
        }
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .shimmerDraw(),
        )
    }
}

/**
 * Draw-phase breathing ambient aurora behind the Room screen.
 * Preserves drift angle cleanly across pause/resume and caches radial brushes to eliminate per-frame allocations.
 */
internal fun Modifier.ambientAuroraBackground(
    playing: Boolean,
    crossfading: Boolean,
    dark: Boolean = true,
): Modifier = composed {
    val driftState = remember { mutableFloatStateOf(0f) }
    val active = playing || crossfading
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        var lastNanos = 0L
        val twoPi = (2.0 * PI).toFloat()
        while (true) {
            withFrameNanos { nanos ->
                if (lastNanos != 0L) {
                    val dt = ((nanos - lastNanos).coerceIn(0L, 64_000_000L)) / 1_000_000_000f
                    val speed = twoPi / (if (crossfading) 4.8f else 11.0f)
                    driftState.floatValue = (driftState.floatValue + dt * speed) % twoPi
                }
                lastNanos = nanos
            }
        }
    }

    val boostAlphaState = animateFloatAsState(
        targetValue = when {
            crossfading -> 0.24f
            playing -> 0.13f
            else -> 0.07f
        },
        animationSpec = tween(650),
        label = "auroraBoost",
    )

    drawWithCache {
        val w = size.width
        val h = size.height
        val bgBrush = Brush.verticalGradient(
            colors = if (dark) AURORA_BG_COLORS else listOf(Color(0xFFF3F7FC), Color(0xFFEEF2F7), Wa.LightBg),
        )
        val r1 = (w * 0.72f).coerceAtLeast(1f)
        val r2 = (w * 0.58f).coerceAtLeast(1f)
        val accentColor = if (dark) Wa.Accent else Wa.AccentLight
        val glowBrush1 = Brush.radialGradient(
            colors = listOf(accentColor, Color.Transparent),
            center = Offset.Zero,
            radius = r1,
        )
        val glowBrush2 = Brush.radialGradient(
            colors = listOf(accentColor, Color.Transparent),
            center = Offset.Zero,
            radius = r2,
        )
        onDrawBehind {
            drawRect(brush = bgBrush)
            val drift = driftState.floatValue
            val alpha = boostAlphaState.value
            val cx1 = w * (0.25f + 0.14f * cos(drift))
            val cy1 = h * (0.14f + 0.05f * sin(drift))
            translate(left = cx1, top = cy1) {
                drawCircle(brush = glowBrush1, radius = r1, center = Offset.Zero, alpha = alpha)
            }
            val cx2 = w * (0.80f - 0.12f * sin(drift))
            val cy2 = h * (0.36f + 0.06f * cos(drift))
            translate(left = cx2, top = cy2) {
                drawCircle(brush = glowBrush2, radius = r2, center = Offset.Zero, alpha = alpha * 0.65f)
            }
        }
    }
}

/**
 * Audio-reactive concentric sonar pulse rings around the live Voice Mic button.
 * Smoothed enter/exit fade and post-wrap easing with zero per-frame allocations.
 */
@Composable
internal fun SonarPulseRings(
    active: Boolean,
    speaking: Boolean,
    audioLevel: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val activeFadeState = animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "sonarFade",
    )
    if (!active && activeFadeState.value <= 0.01f) return

    val phaseState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                if (lastNanos != 0L) {
                    val dt = ((nanos - lastNanos).coerceIn(0L, 64_000_000L)) / 1_000_000_000f
                    val period = if (speaking) 0.95f else 1.70f
                    phaseState.floatValue = (phaseState.floatValue + dt / period) % 1f
                }
                lastNanos = nanos
            }
        }
    }

    val amp = if (speaking) (0.55f + audioLevel.coerceIn(0f, 1f) * 0.45f) else 0.28f

    Canvas(modifier = modifier) {
        val masterAlpha = activeFadeState.value
        if (masterAlpha <= 0.01f) return@Canvas
        val baseR = size.minDimension * 0.36f
        val maxExtra = size.minDimension * 0.22f * (0.7f + 0.3f * amp)
        val center = Offset(size.width / 2f, size.height / 2f)
        val strokeBasePx = 2.2.dp.toPx()
        val rawBase = phaseState.floatValue
        val maxPeakAlpha = if (speaking) 0.55f else 0.28f

        for (ringIdx in 0 until 2) {
            val wrapped = if (ringIdx == 0) rawBase else (rawBase + 0.5f) % 1f
            val p = FastOutSlowInEasing.transform(wrapped)
            val r = baseR + maxExtra * p
            val alpha = ((1f - p) * maxPeakAlpha * masterAlpha).coerceIn(0f, 1f)
            drawCircle(
                color = color,
                radius = r,
                center = center,
                alpha = alpha,
                style = Stroke(width = (strokeBasePx * (1f - p * 0.45f)).coerceAtLeast(1f)),
            )
        }
    }
}

/**
 * YouTube-style double-tap seek ripple arc + animated sequential chevron arrows.
 * Zero recomposition during animation & pre-cached brushes/paths.
 */
@Composable
internal fun SeekRippleOverlay(
    isLeft: Boolean,
    tick: Int,
    accentColor: Color,
    modifier: Modifier = Modifier,
    secondsLabel: String = "10s",
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(tick) {
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 560, easing = FastOutSlowInEasing),
        )
    }
    val progressState: State<Float> = progress.asState()
    val chevronPaths = remember { Array(3) { Path() } }

    Box(
        modifier = modifier
            .fillMaxHeight()
            .fillMaxWidth(0.42f),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val originX = if (isLeft) -w * 0.18f else w * 1.18f
                    val origin = Offset(originX, h * 0.5f)
                    val maxR = maxOf(w * 1.15f, h * 0.85f).coerceAtLeast(1f)
                    val glowBrush = Brush.radialGradient(
                        colors = listOf(
                            accentColor.copy(alpha = 0.7f),
                            Color.Black,
                            Color.Transparent,
                        ),
                        center = Offset.Zero,
                        radius = maxR,
                    )
                    val ringStroke = Stroke(width = 2.dp.toPx())
                    onDrawBehind {
                        val p = progressState.value
                        val scaleFrac = 0.35f + 0.65f * p
                        val rippleR = maxR * scaleFrac
                        val bgAlpha = (0.32f * (1f - p * 0.55f)).coerceIn(0f, 0.32f)
                        translate(left = origin.x, top = origin.y) {
                            scale(scale = scaleFrac, pivot = Offset.Zero) {
                                drawCircle(
                                    brush = glowBrush,
                                    radius = maxR,
                                    center = Offset.Zero,
                                    alpha = bgAlpha,
                                )
                            }
                        }
                        val ringAlpha = ((1f - p) * 0.55f).coerceIn(0f, 0.55f)
                        drawCircle(
                            color = accentColor,
                            radius = rippleR * 0.82f,
                            center = origin,
                            alpha = ringAlpha,
                            style = ringStroke,
                        )
                    }
                },
        ) { }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer {
                val p = progressState.value
                alpha = if (p > 0.78f) ((1f - p) / 0.22f).coerceIn(0f, 1f) else 1f
                val sc = 0.90f + 0.12f * (1f - abs(p - 0.35f)).coerceIn(0f, 1f)
                scaleX = sc
                scaleY = sc
            },
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (i in 0 until 3) {
                    val stepIdx = if (isLeft) (2 - i) else i
                    val chevronPath = chevronPaths[i]
                    Canvas(modifier = Modifier.size(width = 9.dp, height = 14.dp)) {
                        val p = progressState.value
                        val wave = (p * 2.2f - stepIdx * 0.25f).coerceIn(0f, 1f)
                        val cAlpha = (0.28f + 0.72f * sin(wave * PI).toFloat()).coerceIn(0.22f, 1f)
                        val cw = size.width
                        val ch = size.height
                        chevronPath.reset()
                        if (isLeft) {
                            chevronPath.moveTo(cw * 0.78f, ch * 0.14f)
                            chevronPath.lineTo(cw * 0.22f, ch * 0.50f)
                            chevronPath.lineTo(cw * 0.78f, ch * 0.86f)
                        } else {
                            chevronPath.moveTo(cw * 0.22f, ch * 0.14f)
                            chevronPath.lineTo(cw * 0.78f, ch * 0.50f)
                            chevronPath.lineTo(cw * 0.22f, ch * 0.86f)
                        }
                        drawPath(
                            path = chevronPath,
                            color = Color.White,
                            alpha = cAlpha,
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
                text = secondsLabel,
                color = Color.White,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
    }
}

/**
 * Smooth swipe-left-to-remove wrapper for Up Next queue items with spring snap-back
 * and zero drag-frame recomposition or race conditions.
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
    val offsetX = remember(key) { Animatable(0f) }
    val dismissThresholdPx = with(density) { 96.dp.toPx() }
    val maxDragPx = with(density) { 150.dp.toPx() }
    val removeLabel = stringResource(R.string.action_remove)
    val releaseLabel = stringResource(R.string.action_release)
    val showReveal by remember(key) {
        derivedStateOf { offsetX.value < -2f }
    }
    val crossedThreshold by remember(key) {
        derivedStateOf { -offsetX.value >= dismissThresholdPx }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp)),
    ) {
        if (showReveal) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawBehind {
                        val frac = (-offsetX.value / dismissThresholdPx).coerceIn(0f, 1f)
                        drawRect(Wa.Red.copy(alpha = 0.22f + 0.55f * frac))
                    }
                    .padding(end = 18.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.graphicsLayer {
                        val frac = (-offsetX.value / dismissThresholdPx).coerceIn(0f, 1f)
                        val s = 0.82f + 0.22f * frac
                        scaleX = s
                        scaleY = s
                        alpha = frac.coerceIn(0.25f, 1f)
                    },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = if (crossedThreshold) releaseLabel else removeLabel,
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .pointerInput(key, enabled) {
                    if (!enabled) return@pointerInput
                    coroutineScope {
                        var currentDragPx = 0f
                        var crossedHaptic = false
                        detectHorizontalDragGestures(
                            onDragStart = {
                                currentDragPx = offsetX.value
                                crossedHaptic = currentDragPx <= -dismissThresholdPx
                            },
                            onDragEnd = {
                                val latest = currentDragPx
                                launch {
                                    if (latest <= -dismissThresholdPx) {
                                        offsetX.animateTo(
                                            targetValue = -maxDragPx * 2.2f,
                                            animationSpec = tween(170, easing = FastOutSlowInEasing),
                                        )
                                        onRemove()
                                        // Recover gracefully if onRemove fails/delays leaving row present
                                        delay(450)
                                        if (offsetX.value < -maxDragPx) {
                                            offsetX.animateTo(
                                                targetValue = 0f,
                                                animationSpec = spring(
                                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                                    stiffness = Spring.StiffnessMedium,
                                                ),
                                            )
                                        }
                                    } else {
                                        offsetX.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                                stiffness = Spring.StiffnessMedium,
                                            ),
                                        )
                                    }
                                    currentDragPx = 0f
                                    crossedHaptic = false
                                }
                            },
                            onDragCancel = {
                                launch {
                                    offsetX.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMedium,
                                        ),
                                    )
                                    currentDragPx = 0f
                                    crossedHaptic = false
                                }
                            },
                            onHorizontalDrag = { _, dragAmount ->
                                val next = (currentDragPx + dragAmount).coerceIn(-maxDragPx, 0f)
                                currentDragPx = next
                                launch(start = CoroutineStart.UNDISPATCHED) {
                                    offsetX.snapTo(next)
                                }
                                val nowCrossed = next <= -dismissThresholdPx
                                if (nowCrossed && !crossedHaptic) {
                                    crossedHaptic = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                } else if (!nowCrossed && crossedHaptic) {
                                    crossedHaptic = false
                                }
                            },
                        )
                    }
                },
        ) {
            content()
        }
    }
}
