package com.watchparty.app

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.rectangle
import androidx.graphics.shapes.toPath

/**
 * Edge-to-edge transparent system bars with automatic dark/light icon contrast,
 * matching Xiaomi HyperOS / MIUI native system apps.
 */
@Composable
fun SystemBars(light: Boolean, color: Color) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        DisposableEffect(light, color) {
            val window = view.context.findActivity()?.window
            if (window != null) {
                window.statusBarColor = Color.Transparent.toArgb()
                window.navigationBarColor = Color.Transparent.toArgb()
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
            onDispose { }
        }
    }
}

/**
 * Tactile HyperOS / MIUIX spring press scale + light haptic feedback.
 */
fun Modifier.hyperClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.965f,
    haptic: Boolean = true,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "hyperPressScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = {
                if (haptic) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            },
        )
}

/**
 * Tactile HyperOS spring press scale + light haptic feedback with optional long-press support.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.hyperCombinedClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.985f,
    haptic: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "hyperCombinedPressScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = {
                if (haptic) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            },
            onLongClick = if (onLongClick != null) {
                {
                    if (haptic) {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                    onLongClick()
                }
            } else {
                null
            },
        )
}

/**
 * Continuous-curvature HyperOS squircle powered by Jetpack Graphics Shapes.
 */
object HyperSquircleShape : Shape {
    private val unitPolygon = RoundedPolygon.rectangle(
        width = 1f,
        height = 1f,
        rounding = CornerRounding(radius = 0.34f, smoothing = 0.72f),
    )

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val path = unitPolygon.toPath()
        val matrix = Matrix().apply {
            setScale(size.width, size.height)
            postTranslate(size.width * 0.5f, size.height * 0.5f)
        }
        path.transform(matrix)
        return Outline.Generic(path.asComposePath())
    }
}

/** Crisp HyperOS continuous-squircle gradient avatar with initials. */
@Composable
fun InitialsAvatar(
    name: String,
    size: Dp,
    modifier: Modifier = Modifier,
    colors: List<Color> = listOf(Wa.Accent, Wa.AccentDeep),
    fontSize: Float = size.value * 0.36f,
) {
    val initials = name.trim()
        .split(Regex("\\s+"))
        .mapNotNull { it.firstOrNull()?.uppercaseChar() }
        .take(2)
        .joinToString("")
        .ifBlank { "W" }
    Box(
        modifier = modifier
            .size(size)
            .clip(HyperSquircleShape)
            .background(Brush.linearGradient(colors)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initials,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = fontSize.sp,
        )
    }
}

/** Smooth pulsing status indicator dot (pulses only when [online] is true; zero allocation per frame). */
@Composable
fun StatusDot(online: Boolean, size: Dp = 8.dp, color: Color? = null) {
    val dotColor = color ?: if (online) Wa.Green else Wa.Amber
    val alphaState = if (online) {
        val transition = rememberInfiniteTransition(label = "status-dot")
        transition.animateFloat(
            initialValue = 0.48f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(950),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "status-dot-alpha",
        )
    } else {
        null
    }
    Box(
        Modifier
            .size(size)
            .graphicsLayer { alpha = alphaState?.value ?: 0.85f }
            .clip(CircleShape)
            .background(dotColor),
    )
}

@Composable
fun SectionLabel(
    text: String,
    dark: Boolean = true,
    modifier: Modifier = Modifier,
    muted: Boolean = false,
) {
    Text(
        text = text.uppercase(),
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        letterSpacing = if (muted) 0.85.sp else 1.05.sp,
        color = when {
            muted && dark -> Wa.DarkMuted
            muted -> Wa.Muted
            dark -> Wa.Sky
            else -> Wa.AccentLight
        },
    )
}

/**
 * Soft-filled rounded input field for dark and light glass surfaces.
 */
@Composable
fun WaTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    dark: Boolean = true,
    height: Dp = 52.dp,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else 4,
    minHeight: Dp? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    textStyle: TextStyle? = null,
    cornerRadius: Dp = 16.dp,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val background = if (dark) Color(0x14FFFFFF) else Color(0xCCFFFFFF)
    val line = if (dark) Color(0x22FFFFFF) else Wa.LightLine
    val ink = if (dark) Wa.DarkText else Wa.Ink
    val hint = if (dark) Wa.DarkMuted else Wa.Hint
    val isMultiline = !singleLine || minHeight != null
    val sizeModifier = modifier.heightIn(min = minHeight ?: height)
    val resolvedFontSize = textStyle?.fontSize?.takeIf { it != TextUnit.Unspecified } ?: 14.sp

    Row(
        modifier = sizeModifier
            .clip(shape)
            .background(background)
            .border(BorderStroke(1.dp, line), shape)
            .padding(horizontal = 14.dp, vertical = if (isMultiline) 10.dp else 6.dp),
        verticalAlignment = if (isMultiline) Alignment.Top else Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(10.dp))
        }
        Box(
            Modifier.weight(1f),
            contentAlignment = if (isMultiline) Alignment.TopStart else Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = hint,
                    fontSize = resolvedFontSize,
                    maxLines = if (isMultiline) maxLines else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                textStyle = textStyle ?: TextStyle(
                    color = ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = if (isMultiline) 20.sp else TextUnit.Unspecified,
                ),
                singleLine = singleLine,
                maxLines = if (singleLine) 1 else maxLines,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                visualTransformation = visualTransformation,
                cursorBrush = SolidColor(if (dark) Wa.Accent else Wa.AccentLight),
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

@Composable
fun GradientButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 52.dp,
    leadingIcon: ImageVector? = null,
    colors: List<Color> = listOf(Wa.Accent, Wa.AccentDeep),
    dark: Boolean = LocalWpColors.current.isDark,
) {
    val shape = RoundedCornerShape(16.dp)
    val brush = when {
        enabled -> Brush.linearGradient(colors)
        dark -> Brush.linearGradient(listOf(Color(0xFF1D222B), Color(0xFF161A22)))
        else -> Brush.linearGradient(listOf(Color(0xFFDCE3EE), Color(0xFFCFD8E6)))
    }
    val contentTint = when {
        enabled -> Color.White
        dark -> Wa.DarkMuted
        else -> Wa.Muted
    }
    Box(
        modifier = modifier
            .widthIn(min = 64.dp)
            .heightIn(min = height)
            .hyperClickable(enabled = enabled, pressedScale = 0.96f, onClick = onClick)
            .shadow(
                elevation = if (enabled) 4.dp else 0.dp,
                shape = shape,
                clip = false,
                ambientColor = Wa.Accent.copy(alpha = 0.22f),
                spotColor = Wa.Accent.copy(alpha = 0.28f),
            )
            .clip(shape)
            .background(brush)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (leadingIcon != null) {
                Icon(leadingIcon, contentDescription = null, tint = contentTint, modifier = Modifier.size(19.dp))
            }
            Text(
                text = text,
                color = contentTint,
                fontWeight = FontWeight.Bold,
                fontSize = 14.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
        }
    }
}

/**
 * Frosted Quiet iOS Glass card (22dp radius, specular hairline border).
 */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    dark: Boolean = true,
    padding: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (dark) {
                    Modifier
                } else {
                    Modifier.shadow(
                        elevation = 4.dp,
                        shape = shape,
                        clip = false,
                        ambientColor = Color(0x140F172A),
                        spotColor = Color(0x1A0F172A),
                    )
                },
            )
            .iosGlassSurface(shape = shape, dark = dark)
            .padding(padding),
        content = content,
    )
}

@Composable
fun FeaturePill(text: String, icon: ImageVector?, dark: Boolean = true) {
    Row(
        modifier = Modifier
            .iosGlassSurface(CircleShape, dark = dark)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (dark) Wa.Sky else Wa.AccentLight,
                modifier = Modifier.size(13.dp),
            )
        }
        Text(
            text = text,
            color = if (dark) Color(0xFFD8E9FF) else Wa.AccentDeep,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
        )
    }
}

/** Crisp custom beamed music note vector icon (replaces raw emoji). */
@Composable
fun MusicNoteVectorIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = (w * 0.11f).coerceAtLeast(1.8f)

        // Two note heads
        drawOval(
            color = color,
            topLeft = Offset(w * 0.14f, h * 0.66f),
            size = Size(w * 0.25f, h * 0.20f),
        )
        drawOval(
            color = color,
            topLeft = Offset(w * 0.60f, h * 0.58f),
            size = Size(w * 0.25f, h * 0.20f),
        )
        // Stems and top beam
        val stems = Path().apply {
            moveTo(w * 0.36f, h * 0.75f)
            lineTo(w * 0.36f, h * 0.22f)
            lineTo(w * 0.82f, h * 0.14f)
            lineTo(w * 0.82f, h * 0.67f)
        }
        drawPath(
            path = stems,
            color = color,
            style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        // Inner secondary beam
        drawLine(
            color = color,
            start = Offset(w * 0.36f, h * 0.35f),
            end = Offset(w * 0.82f, h * 0.27f),
            strokeWidth = strokeW * 0.9f,
            cap = StrokeCap.Round,
        )
    }
}

/** Crisp custom speaker / mute vector icon (replaces raw emoji). */
@Composable
fun SpeakerVectorIcon(
    muted: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    low: Boolean = false,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = (w * 0.105f).coerceAtLeast(1.6f)

        val cone = Path().apply {
            moveTo(w * 0.12f, h * 0.38f)
            lineTo(w * 0.30f, h * 0.38f)
            lineTo(w * 0.52f, h * 0.18f)
            lineTo(w * 0.52f, h * 0.82f)
            lineTo(w * 0.30f, h * 0.62f)
            lineTo(w * 0.12f, h * 0.62f)
            close()
        }
        drawPath(path = cone, color = color)

        if (muted) {
            drawLine(
                color = color,
                start = Offset(w * 0.64f, h * 0.36f),
                end = Offset(w * 0.88f, h * 0.64f),
                strokeWidth = strokeW,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = color,
                start = Offset(w * 0.88f, h * 0.36f),
                end = Offset(w * 0.64f, h * 0.64f),
                strokeWidth = strokeW,
                cap = StrokeCap.Round,
            )
        } else {
            val innerArc = Path().apply {
                moveTo(w * 0.64f, h * 0.36f)
                cubicTo(w * 0.74f, h * 0.44f, w * 0.74f, h * 0.56f, w * 0.64f, h * 0.64f)
            }
            drawPath(
                path = innerArc,
                color = color,
                style = Stroke(width = strokeW, cap = StrokeCap.Round),
            )
            if (!low) {
                val outerArc = Path().apply {
                    moveTo(w * 0.75f, h * 0.24f)
                    cubicTo(w * 0.90f, h * 0.38f, w * 0.90f, h * 0.62f, w * 0.75f, h * 0.76f)
                }
                drawPath(
                    path = outerArc,
                    color = color,
                    style = Stroke(width = strokeW, cap = StrokeCap.Round),
                )
            }
        }
    }
}

/** Crisp custom studio microphone vector icon (replaces raw emoji). */
@Composable
fun MicVectorIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = (w * 0.105f).coerceAtLeast(1.7f)

        // Capsule body
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.34f, h * 0.12f),
            size = Size(w * 0.32f, h * 0.44f),
            cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
        )
        // Cradle U-arc
        val cradle = Path().apply {
            moveTo(w * 0.22f, h * 0.46f)
            cubicTo(w * 0.22f, h * 0.74f, w * 0.78f, h * 0.74f, w * 0.78f, h * 0.46f)
        }
        drawPath(
            path = cradle,
            color = color,
            style = Stroke(width = strokeW, cap = StrokeCap.Round),
        )
        // Stand stem + base
        drawLine(
            color = color,
            start = Offset(w * 0.50f, h * 0.68f),
            end = Offset(w * 0.50f, h * 0.86f),
            strokeWidth = strokeW,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(w * 0.34f, h * 0.86f),
            end = Offset(w * 0.66f, h * 0.86f),
            strokeWidth = strokeW,
            cap = StrokeCap.Round,
        )
    }
}

