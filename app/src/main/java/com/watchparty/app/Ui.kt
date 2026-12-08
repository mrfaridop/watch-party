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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.style.TextAlign
import android.graphics.Matrix
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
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
    colors: List<Color> = listOf(Wa.Green, Wa.GreenDark),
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

/** Smooth pulsing status indicator dot. */
@Composable
fun StatusDot(online: Boolean, size: Dp = 8.dp, color: Color? = null) {
    val dotColor = color ?: if (online) Wa.Green else Wa.Amber
    val transition = rememberInfiniteTransition(label = "status-dot")
    val alpha by transition.animateFloat(
        initialValue = if (online) 0.48f else 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (online) 950 else 1500),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "status-dot-alpha",
    )
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(dotColor.copy(alpha = alpha)),
    )
}

@Composable
fun SectionLabel(text: String, dark: Boolean = false, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.05.sp,
        color = if (dark) Wa.Green else Wa.Muted,
    )
}

/**
 * HyperOS / MIUIX soft-filled rounded input field for both light Home and OLED dark Room.
 */
@Composable
fun WaTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    dark: Boolean = false,
    height: Dp = 52.dp,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    textStyle: TextStyle? = null,
    cornerRadius: Dp = 16.dp,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val background = if (dark) Wa.DarkCard else Wa.LightField
    val line = if (dark) Wa.DarkLine else Wa.LightLine
    val ink = if (dark) Wa.DarkText else Wa.Ink
    val hint = if (dark) Wa.DarkMuted else Wa.Hint

    Row(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(background)
            .border(BorderStroke(1.dp, line), shape)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(10.dp))
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, color = hint, fontSize = 14.sp, maxLines = 1)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                textStyle = textStyle ?: TextStyle(
                    color = ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
                singleLine = true,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                visualTransformation = visualTransformation,
                cursorBrush = SolidColor(Wa.Green),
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
    colors: List<Color> = listOf(Wa.Green, Wa.GreenDark),
) {
    val shape = RoundedCornerShape(16.dp)
    val brush = if (enabled) {
        Brush.linearGradient(colors)
    } else {
        Brush.linearGradient(listOf(Color(0xFFBFC9C6), Color(0xFFB0BCB8)))
    }
    Box(
        modifier = modifier
            .widthIn(min = 64.dp)
            .height(height)
            .hyperClickable(enabled = enabled, pressedScale = 0.96f, onClick = onClick)
            .shadow(
                elevation = if (enabled) 4.dp else 0.dp,
                shape = shape,
                clip = false,
                ambientColor = Wa.Green.copy(alpha = 0.22f),
                spotColor = Wa.Green.copy(alpha = 0.26f),
            )
            .clip(shape)
            .background(brush)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (leadingIcon != null) {
                Icon(leadingIcon, contentDescription = null, tint = Color.White, modifier = Modifier.size(19.dp))
            }
            Text(
                text = text,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.5.sp,
            )
        }
    }
}

/**
 * MIUIX-style soft-cornered elevated container card (24dp radius, hairline border, minimal shadow).
 */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    dark: Boolean = false,
    padding: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .shadow(
                elevation = if (dark) 0.dp else 2.dp,
                shape = shape,
                clip = false,
                ambientColor = Color(0x0D000000),
                spotColor = Color(0x14000000),
            )
            .clip(shape)
            .background(if (dark) Wa.DarkCard else Wa.LightCard)
            .border(1.dp, if (dark) Wa.DarkLine else Wa.LightLine.copy(alpha = 0.7f), shape)
            .padding(padding),
        content = content,
    )
}

@Composable
fun FeaturePill(text: String, icon: ImageVector?, dark: Boolean = true) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (dark) Color(0x1AFFFFFF) else Wa.Mint)
            .border(
                1.dp,
                if (dark) Color(0x24FFFFFF) else Color(0xFFB8E4CF),
                CircleShape,
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (dark) Wa.Green else Wa.GreenDark,
                modifier = Modifier.size(13.dp),
            )
        }
        Text(
            text = text,
            color = if (dark) Color(0xFFD8F3EA) else Wa.GreenDark,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun MiniFeature(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Wa.LightCard)
            .border(1.dp, Wa.LightLine, RoundedCornerShape(20.dp))
            .padding(horizontal = 10.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(Wa.Mint),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Wa.GreenDark, modifier = Modifier.size(17.dp))
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = title,
            color = Wa.Ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(
            text = subtitle,
            color = Wa.Muted,
            fontSize = 9.5.sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}
