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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.ui.text.style.TextOverflow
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
    val DarkGlassStrong = Color(0xD1141922)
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

    val GroupGradient = listOf(Color(0xFF0A84FF), Color(0xFF6366F1))

    private val AvatarGradients: List<List<Color>> = listOf(
        listOf(Color(0xFF0A84FF), Color(0xFF005FC4)),
        listOf(Color(0xFF8B5CF6), Color(0xFFEC4899)),
        listOf(Color(0xFF10B981), Color(0xFF0284C7)),
        listOf(Color(0xFF0A84FF), Color(0xFF6366F1)),
        listOf(Color(0xFF6366F1), Color(0xFF0EA5E9)),
        listOf(Color(0xFFF43F5E), Color(0xFFF59E0B)),
    )

    fun avatarGradient(seed: String): List<Color> {
        val idx = (seed.hashCode() and 0x7FFFFFFF) % AvatarGradients.size
        return AvatarGradients[idx]
    }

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
fun Color.onAccentInk(): Color = if (luminance() > 0.30f) Color(0xFF06130F) else Color.White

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
                colors = listOf(topGlow.copy(alpha = if (dark) 0.19f else 0.12f), Color.Transparent),
                center = Offset(size.width * 0.88f, size.height * 0.05f),
                radius = size.width * 0.86f,
            ),
            radius = size.width * 0.86f,
            center = Offset(size.width * 0.88f, size.height * 0.05f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(bottomGlow.copy(alpha = if (dark) 0.12f else 0.14f), Color.Transparent),
                center = Offset(size.width * 0.08f, size.height * 0.36f),
                radius = size.width * 0.78f,
            ),
            radius = size.width * 0.78f,
            center = Offset(size.width * 0.08f, size.height * 0.36f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(topGlow.copy(alpha = if (dark) 0.10f else 0.08f), Color.Transparent),
                center = Offset(size.width * 0.86f, size.height * 0.90f),
                radius = size.width * 0.82f,
            ),
            radius = size.width * 0.82f,
            center = Offset(size.width * 0.86f, size.height * 0.90f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF38BDF8).copy(alpha = if (dark) 0.07f else 0.06f), Color.Transparent),
                center = Offset(size.width * 0.44f, size.height * 0.74f),
                radius = size.width * 0.56f,
            ),
            radius = size.width * 0.56f,
            center = Offset(size.width * 0.44f, size.height * 0.74f),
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
    clipContent: Boolean = true,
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
        .then(if (clipContent) Modifier.clip(shape) else Modifier)
        .background(fill, shape)
        .background(IosGlass.sheen(dark), shape)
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
    accentBorder: Color? = null,
    minTouchTarget: Dp = 44.dp,
) {
    val resolvedTint = (tint ?: if (dark) Wa.DarkText else Wa.Ink).let {
        if (enabled) it else it.copy(alpha = 0.42f)
    }
    val hitSize = maxOf(size, minTouchTarget)
    Box(
        modifier = modifier
            .sizeIn(minWidth = hitSize, minHeight = hitSize)
            .hyperClickable(enabled = enabled, pressedScale = 0.92f, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .iosGlassSurface(CircleShape, dark = dark, accentBorder = accentBorder, strong = false),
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
    val outerCorner = if (pillStyle) 999.dp else 14.dp
    val innerCorner = if (pillStyle) 999.dp else 11.dp
    val outerShape = RoundedCornerShape(outerCorner)
    val thumbShape = RoundedCornerShape(innerCorner)
    val thumbBg = if (dark) Color(0x2EFFFFFF) else Color.White
    val thumbBorder = if (dark) Color(0x38FFFFFF) else Color(0x180F172A)
    val activeText = if (dark) Color.White else Wa.Ink
    val inactiveText = if (dark) Wa.DarkMuted else Wa.Muted

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .iosGlassSurface(outerShape, dark = dark, strong = false, clipContent = false)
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
                .heightIn(min = height)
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
                .heightIn(min = height),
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
                        .heightIn(min = height)
                        .clip(thumbShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (!selected) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(idx)
                        }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = txtColor,
                        fontSize = fontSize,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
