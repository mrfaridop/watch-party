package com.watchparty.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Unified Style 2 ("Quiet iOS Glass") tokens and composable primitives.
 * Lightweight draw-phase frosted fills + hairline specular borders so every screen runs
 * smoothly across Android 8–16 without RenderEffect frame drops.
 */
object IosGlass {
    val DarkBg = Color(0xFF0D1015)
    val DarkGlass = Color(0x11FFFFFF)
    val DarkGlassElevated = Color(0x17FFFFFF)
    val DarkGlassStrong = Color(0xCC161A22)
    val DarkSheet = Color(0xF2141820)

    val LightBg = Color(0xFFEEF2F7)
    val LightGlass = Color(0xCCFFFFFF)
    val LightGlassElevated = Color(0xE8FFFFFF)
    val LightGlassStrong = Color(0xE6F8FAFD)
    val LightSheet = Color(0xFAFFFFFF)

    val Blue = Color(0xFF0A84FF)
    val BlueLight = Color(0xFF007AFF)
    val BlueDeep = Color(0xFF005FC4)
    val BlueIce = Color(0xFF64B5FF)
    val OnlineGreen = Color(0xFF30D158)
    val Amber = Color(0xFFFF9F0A)
    val Rose = Color(0xFFFF453A)
    val Purple = Color(0xFFBF5AF2)
    val Cyan = Color(0xFF64D2FF)

    private val DarkSheen = Brush.verticalGradient(
        colors = listOf(Color(0x18FFFFFF), Color(0x05FFFFFF), Color.Transparent),
    )
    private val DarkSpecular = Brush.verticalGradient(
        colors = listOf(Color(0x28FFFFFF), Color(0x12FFFFFF)),
    )
    private val DarkStrongSpecular = Brush.verticalGradient(
        colors = listOf(Color(0x36FFFFFF), Color(0x18FFFFFF)),
    )
    private val LightSheen = Brush.verticalGradient(
        colors = listOf(Color(0xAAFFFFFF), Color(0x33FFFFFF)),
    )
    private val LightSpecular = Brush.verticalGradient(
        colors = listOf(Color(0xFFFFFFFF), Color(0x220F172A)),
    )

    fun sheen(dark: Boolean): Brush = if (dark) DarkSheen else LightSheen
    fun specular(dark: Boolean, strong: Boolean): Brush = when {
        dark && strong -> DarkStrongSpecular
        dark -> DarkSpecular
        else -> LightSpecular
    }
}

/** High-contrast foreground ink for vibrant or pastel accent buttons/pills. */
fun Color.onAccentInk(): Color = if (luminance() > 0.45f) Color(0xFF06130F) else Color.White

/**
 * Quiet charcoal-slate / cool-frost ambient backdrop with a subtle iOS Blue top-right glow.
 */
@Composable
fun IosGlassBackdrop(
    dark: Boolean = true,
    accent: Color? = null,
    modifier: Modifier = Modifier,
) {
    val base = if (dark) IosGlass.DarkBg else IosGlass.LightBg
    val topGlow = accent ?: if (dark) IosGlass.Blue else IosGlass.BlueLight
    val bottomGlow = if (dark) Color(0xFF64748B) else Color(0xFF93C5FD)

    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(base)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(topGlow.copy(alpha = if (dark) 0.15f else 0.11f), Color.Transparent),
                center = Offset(size.width * 0.84f, size.height * 0.04f),
                radius = size.width * 0.88f,
            ),
            radius = size.width * 0.88f,
            center = Offset(size.width * 0.84f, size.height * 0.04f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(bottomGlow.copy(alpha = if (dark) 0.09f else 0.14f), Color.Transparent),
                center = Offset(size.width * 0.12f, size.height * 0.92f),
                radius = size.width * 0.92f,
            ),
            radius = size.width * 0.92f,
            center = Offset(size.width * 0.12f, size.height * 0.92f),
        )
    }
}

/**
 * Quiet frosted glass container: translucent fill + gentle top sheen + hairline specular border.
 */
fun Modifier.iosGlassSurface(
    shape: Shape,
    dark: Boolean = true,
    accentBorder: Color? = null,
    strong: Boolean = false,
): Modifier {
    val fill = when {
        dark && strong -> IosGlass.DarkGlassStrong
        dark -> IosGlass.DarkGlass
        strong -> IosGlass.LightGlassStrong
        else -> IosGlass.LightGlass
    }
    val borderBrush = if (accentBorder != null) {
        Brush.verticalGradient(
            listOf(
                accentBorder.copy(alpha = if (dark) 0.56f else 0.48f),
                accentBorder.copy(alpha = if (dark) 0.22f else 0.20f),
            ),
        )
    } else {
        IosGlass.specular(dark = dark, strong = strong)
    }
    return this
        .clip(shape)
        .background(fill)
        .background(IosGlass.sheen(dark))
        .border(width = 1.dp, brush = borderBrush, shape = shape)
}

@Composable
fun IosGlassCircleIcon(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = true,
    tint: Color? = null,
    size: Dp = 38.dp,
    iconSize: Dp = 18.dp,
    enabled: Boolean = true,
) {
    val resolvedTint = tint ?: if (dark) Wa.DarkText else Wa.Ink
    Box(
        modifier = modifier
            .size(size)
            .iosGlassSurface(CircleShape, dark = dark, strong = false)
            .hyperClickable(enabled = enabled, pressedScale = 0.92f, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = resolvedTint,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
fun IosSegmentedBar(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = true,
    pillStyle: Boolean = false,
    height: Dp = 34.dp,
    fontSize: TextUnit = 12.sp,
) {
    if (labels.isEmpty()) return
    val haptic = LocalHapticFeedback.current
    val safeSelected = selectedIndex.coerceIn(0, labels.lastIndex)
    val outerCorner = if (pillStyle) 999.dp else 12.dp
    val innerCorner = if (pillStyle) 999.dp else 9.dp
    val outerShape = RoundedCornerShape(outerCorner)
    val thumbShape = RoundedCornerShape(innerCorner)
    val thumbBg = if (dark) Color(0x28FFFFFF) else Color.White
    val thumbBorder = if (dark) Color(0x2EFFFFFF) else Color(0x180F172A)
    val activeText = if (dark) Color.White else Wa.Ink
    val inactiveText = if (dark) Wa.DarkMuted else Wa.Muted

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .iosGlassSurface(outerShape, dark = dark, strong = false)
            .padding(3.dp),
    ) {
        val slotWidth = maxWidth / labels.size
        val thumbOffset by animateDpAsState(
            targetValue = slotWidth * safeSelected,
            animationSpec = spring(dampingRatio = 0.80f, stiffness = 430f),
            label = "iosSegOffset",
        )
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .width(slotWidth)
                .height(height)
                .then(
                    if (!dark) Modifier.shadow(2.dp, thumbShape, clip = false) else Modifier,
                )
                .clip(thumbShape)
                .background(thumbBg)
                .border(0.75.dp, thumbBorder, thumbShape),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(height),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { idx, label ->
                val selected = idx == safeSelected
                val txtColor by animateColorAsState(
                    targetValue = if (selected) activeText else inactiveText,
                    animationSpec = tween(160),
                    label = "iosSegText$idx",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(thumbShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (!selected) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(idx)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = txtColor,
                        fontSize = fontSize,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
