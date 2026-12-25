package com.watchparty.app.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.watchparty.app.ChatMsg
import com.watchparty.app.HyperSquircleShape
import com.watchparty.app.IosGlass
import com.watchparty.app.IosSegmentedBar
import com.watchparty.app.LocalWpColors
import com.watchparty.app.R
import com.watchparty.app.TabularNumStyle
import com.watchparty.app.Wa
import com.watchparty.app.WaTextField
import com.watchparty.app.iosGlassSurface
import com.watchparty.app.onAccentInk
import com.watchparty.app.core.chat.ChatProtocol
import com.watchparty.app.core.chat.ChatWallpaper
import com.watchparty.app.core.chat.MessageStatus
import com.watchparty.app.core.db.StarredMessageRecord
import com.watchparty.app.hyperClickable
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val INFO_TIME_FMT = object : ThreadLocal<Pair<String, SimpleDateFormat>>() {
    override fun initialValue(): Pair<String, SimpleDateFormat> {
        val loc = Locale.getDefault()
        return loc.toLanguageTag() to SimpleDateFormat("dd MMM, HH:mm", loc)
    }
}

fun formatMessageFullTime(ts: Long): String {
    val loc = Locale.getDefault()
    val tag = loc.toLanguageTag()
    val cached = INFO_TIME_FMT.get()
    val fmt = if (cached != null && cached.first == tag) {
        cached.second
    } else {
        SimpleDateFormat("dd MMM, HH:mm", loc).also { INFO_TIME_FMT.set(tag to it) }
    }
    return fmt.format(Date(ts))
}

fun formatMmSs(totalSec: Int): String {
    val s = totalSec.coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/** Crisp WhatsApp-style single/double/blue read-receipt tick icon drawn on Canvas. */
@Composable
fun MessageTickIcon(
    status: MessageStatus,
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
    defaultTint: Color = Color(0xFFD6E9FF),
    readTint: Color = Color(0xFF7CE7FF),
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.105f
        when (status) {
            MessageStatus.SENDING -> {
                val r = w * 0.34f
                val cx = w * 0.5f
                val cy = h * 0.5f
                drawCircle(
                    color = defaultTint.copy(alpha = 0.85f),
                    radius = r,
                    center = Offset(cx, cy),
                    style = Stroke(width = sw),
                )
                drawLine(
                    color = defaultTint.copy(alpha = 0.85f),
                    start = Offset(cx, cy),
                    end = Offset(cx, cy - r * 0.55f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = defaultTint.copy(alpha = 0.85f),
                    start = Offset(cx, cy),
                    end = Offset(cx + r * 0.4f, cy + r * 0.25f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            MessageStatus.FAILED -> {
                val c = Wa.Red
                drawCircle(color = c, radius = w * 0.38f, center = Offset(w * 0.5f, h * 0.5f))
                drawLine(
                    color = Color.White,
                    start = Offset(w * 0.5f, h * 0.28f),
                    end = Offset(w * 0.5f, h * 0.56f),
                    strokeWidth = sw * 1.15f,
                    cap = StrokeCap.Round,
                )
                drawCircle(color = Color.White, radius = sw * 0.6f, center = Offset(w * 0.5f, h * 0.72f))
            }
            MessageStatus.SENT -> {
                val p = Path().apply {
                    moveTo(w * 0.18f, h * 0.54f)
                    lineTo(w * 0.40f, h * 0.76f)
                    lineTo(w * 0.84f, h * 0.28f)
                }
                drawPath(p, color = defaultTint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            MessageStatus.DELIVERED, MessageStatus.READ -> {
                val c = if (status == MessageStatus.READ) readTint else defaultTint
                val p1 = Path().apply {
                    moveTo(w * 0.06f, h * 0.55f)
                    lineTo(w * 0.27f, h * 0.76f)
                    lineTo(w * 0.65f, h * 0.28f)
                }
                val p2 = Path().apply {
                    moveTo(w * 0.34f, h * 0.58f)
                    lineTo(w * 0.51f, h * 0.76f)
                    lineTo(w * 0.93f, h * 0.28f)
                }
                drawPath(p1, color = c, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(p2, color = c, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** Crisp custom Canvas microphone icon for voice notes. */
@Composable
fun VoiceNoteMicIcon(
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.1f
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.34f, h * 0.12f),
            size = Size(w * 0.32f, h * 0.48f),
            cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
        )
        drawArc(
            color = tint,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.20f, h * 0.26f),
            size = Size(w * 0.60f, h * 0.46f),
            style = Stroke(width = sw, cap = StrokeCap.Round),
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.5f, h * 0.72f),
            end = Offset(w * 0.5f, h * 0.89f),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.34f, h * 0.89f),
            end = Offset(w * 0.66f, h * 0.89f),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
    }
}

/** Subtle original chat wallpaper backgrounds (gradients + geometric doodle dots/play marks). */
@Composable
fun ChatWallpaperBackdrop(
    wallpaper: ChatWallpaper,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val brush = remember(wallpaper, isDark) {
        when (wallpaper) {
            ChatWallpaper.CLASSIC -> if (isDark) {
                Brush.verticalGradient(listOf(Color(0x55080D11), Color(0x77091016)))
            } else {
                Brush.verticalGradient(listOf(Color(0xFFEFEAE2), Color(0xFFE8E1D7)))
            }
            ChatWallpaper.MIDNIGHT_TEAL -> if (isDark) {
                Brush.verticalGradient(listOf(Color(0xCC061E24), Color(0xDD0A1419)))
            } else {
                Brush.verticalGradient(listOf(Color(0xFFD6ECE9), Color(0xFFC9E3DE)))
            }
            ChatWallpaper.DOODLE_EMERALD -> if (isDark) {
                Brush.verticalGradient(listOf(Color(0xCC081D18), Color(0xDD081214)))
            } else {
                Brush.verticalGradient(listOf(Color(0xFFDFF4EA), Color(0xFFD2EBE0)))
            }
            ChatWallpaper.WARM_GRAPHITE -> if (isDark) {
                Brush.verticalGradient(listOf(Color(0xCC1E1A18), Color(0xDD111112)))
            } else {
                Brush.verticalGradient(listOf(Color(0xFFF3ECE4), Color(0xFFEBE2D7)))
            }
            ChatWallpaper.OCEAN_MIST -> if (isDark) {
                Brush.verticalGradient(listOf(Color(0xCC0A1828), Color(0xDD070E18)))
            } else {
                Brush.verticalGradient(listOf(Color(0xFFDBEAF7), Color(0xFFCEE0F0)))
            }
            ChatWallpaper.AMOLED_BLACK -> if (isDark) {
                Brush.verticalGradient(listOf(Color(0xFF000000), Color(0xFF020406)))
            } else {
                Brush.verticalGradient(listOf(Color(0xFFF5F6F8), Color(0xFFECEFF2)))
            }
        }
    }
    Box(modifier = modifier.background(brush)) {
        if (wallpaper == ChatWallpaper.DOODLE_EMERALD || wallpaper == ChatWallpaper.CLASSIC) {
            val dotColor = if (isDark) Color.White.copy(alpha = 0.032f) else Color.Black.copy(alpha = 0.045f)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val step = 54.dp.toPx()
                val cols = (size.width / step).toInt() + 1
                val rows = (size.height / step).toInt() + 1
                for (r in 0..rows) {
                    for (c in 0..cols) {
                        val ox = c * step + if (r % 2 == 0) 0f else step * 0.5f
                        val oy = r * step
                        when ((r + c) % 4) {
                            0 -> drawCircle(dotColor, radius = 3.dp.toPx(), center = Offset(ox, oy))
                            1 -> {
                                val p = Path().apply {
                                    moveTo(ox - 4.dp.toPx(), oy - 4.dp.toPx())
                                    lineTo(ox + 4.dp.toPx(), oy)
                                    lineTo(ox - 4.dp.toPx(), oy + 4.dp.toPx())
                                    close()
                                }
                                drawPath(p, color = dotColor, style = Stroke(1.2.dp.toPx()))
                            }
                            2 -> drawRoundRect(
                                color = dotColor,
                                topLeft = Offset(ox - 5.dp.toPx(), oy - 3.dp.toPx()),
                                size = Size(10.dp.toPx(), 6.dp.toPx()),
                                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                                style = Stroke(1.1.dp.toPx()),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun WallpaperPickerRow(
    selectedId: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ChatWallpaper.entries.forEach { preset ->
            val active = preset.id == selectedId
            val previewColors = when (preset) {
                ChatWallpaper.CLASSIC -> if (wp.isDark) listOf(Color(0xFF0E161B), Color(0xFF1A262D)) else listOf(Color(0xFFEFEAE2), Color(0xFFE2DACF))
                ChatWallpaper.MIDNIGHT_TEAL -> if (wp.isDark) listOf(Color(0xFF06252B), Color(0xFF0D3A40)) else listOf(Color(0xFFD6ECE9), Color(0xFFC2DFDA))
                ChatWallpaper.DOODLE_EMERALD -> if (wp.isDark) listOf(Color(0xFF0A2B22), Color(0xFF124133)) else listOf(Color(0xFFDFF4EA), Color(0xFFCBE8DB))
                ChatWallpaper.WARM_GRAPHITE -> if (wp.isDark) listOf(Color(0xFF28221F), Color(0xFF3A302B)) else listOf(Color(0xFFF3ECE4), Color(0xFFE5DBCF))
                ChatWallpaper.OCEAN_MIST -> if (wp.isDark) listOf(Color(0xFF0E2238), Color(0xFF183654)) else listOf(Color(0xFFDBEAF7), Color(0xFFC5DAF0))
                ChatWallpaper.AMOLED_BLACK -> if (wp.isDark) listOf(Color(0xFF000000), Color(0xFF111316)) else listOf(Color(0xFFF5F6F8), Color(0xFFE4E8EE))
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(78.dp)
                    .hyperClickable(pressedScale = 0.94f) { onSelect(preset.id) },
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 68.dp, height = 50.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Brush.verticalGradient(previewColors))
                        .border(
                            width = if (active) 2.dp else 1.dp,
                            color = if (active) wp.accent else wp.line,
                            shape = RoundedCornerShape(12.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (active) {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(wp.accent),
                            contentAlignment = Alignment.Center,
                        ) {
                            MessageTickIcon(
                                status = MessageStatus.SENT,
                                size = 11.dp,
                                defaultTint = wp.accent.onAccentInk(),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = preset.label,
                    color = if (active) wp.accent else wp.muted,
                    fontSize = 10.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessageReactionsRow(
    reactions: Map<String, List<String>>,
    accentColor: Color,
    isMe: Boolean,
    onToggleReaction: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (reactions.isEmpty()) return
    val wp = LocalWpColors.current
    val chipBg = if (wp.isDark) IosGlass.DarkGlassElevated else Color(0xE8FFFFFF)
    val chipBorder = if (wp.isDark) Color.White.copy(alpha = 0.14f) else Wa.LightLine
    val countInk = if (wp.isDark) {
        if (isMe) Color(0xFFD6E9FF) else Wa.DarkText
    } else {
        Wa.Ink
    }
    FlowRow(
        modifier = modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        reactions.entries.forEach { (emoji, actors) ->
            val mineReacted = "me" in actors
            Row(
                modifier = Modifier
                    .heightIn(min = 28.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (mineReacted) accentColor.copy(alpha = 0.22f) else chipBg)
                    .border(
                        0.8.dp,
                        if (mineReacted) accentColor.copy(alpha = 0.7f) else chipBorder,
                        RoundedCornerShape(12.dp),
                    )
                    .clickable { onToggleReaction(emoji) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(text = emoji, fontSize = 12.sp)
                if (actors.size > 1) {
                    Text(
                        text = actors.size.toString(),
                        color = countInk,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        style = TabularNumStyle,
                    )
                }
            }
        }
    }
}

@Composable
fun VoiceNoteBubble(
    msgId: String,
    durationSec: Int,
    localPath: String?,
    isPlaying: Boolean,
    playbackProgress: Float,
    playbackSpeed: Float,
    accentColor: Color,
    isMe: Boolean,
    onTogglePlay: () -> Unit,
    onCycleSpeed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    val dark = wp.isDark
    val bars = remember(msgId) {
        val seed = abs(msgId.hashCode())
        List(22) { idx ->
            val v = ((seed * (idx + 3) + idx * 97) ushr 3) % 100
            0.22f + (v / 100f) * 0.78f
        }
    }
    val hasLocal = !localPath.isNullOrBlank()
    val useLightOnBubble = isMe && dark
    val playBtnBg = when {
        !hasLocal -> if (dark || isMe) Color(0x28FFFFFF) else Color(0x140F172A)
        useLightOnBubble -> Color.White
        else -> accentColor
    }
    val playIconTint = when {
        !hasLocal -> wp.muted
        useLightOnBubble -> Wa.OutDark
        else -> accentColor.onAccentInk()
    }
    val inactiveBarColor = when {
        useLightOnBubble -> Color.White.copy(alpha = 0.42f)
        isMe -> accentColor.copy(alpha = 0.36f)
        dark -> Wa.DarkMuted.copy(alpha = 0.55f)
        else -> Wa.Muted.copy(alpha = 0.40f)
    }
    val activeBarColor = if (useLightOnBubble) Color.White else accentColor
    val smoothProgress by animateFloatAsState(
        targetValue = if (isPlaying) playbackProgress.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(durationMillis = 85),
        label = "vnProgress",
    )
    Column(modifier = modifier.width(226.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 42.dp, minHeight = 42.dp)
                    .clip(CircleShape)
                    .clickable(enabled = hasLocal, onClick = onTogglePlay),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(playBtnBg),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isPlaying) {
                        Canvas(Modifier.size(12.dp)) {
                            drawRoundRect(
                                color = playIconTint,
                                topLeft = Offset(size.width * 0.12f, size.height * 0.08f),
                                size = Size(size.width * 0.28f, size.height * 0.84f),
                                cornerRadius = CornerRadius(2f, 2f),
                            )
                            drawRoundRect(
                                color = playIconTint,
                                topLeft = Offset(size.width * 0.60f, size.height * 0.08f),
                                size = Size(size.width * 0.28f, size.height * 0.84f),
                                cornerRadius = CornerRadius(2f, 2f),
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "Play voice note",
                            tint = playIconTint,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(26.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                bars.forEachIndexed { idx, amp ->
                    val frac = (idx + 0.5f) / bars.size.toFloat()
                    val active = isPlaying && smoothProgress > 0.005f && frac <= smoothProgress
                    val barTint by animateColorAsState(
                        targetValue = if (active) activeBarColor else inactiveBarColor,
                        animationSpec = tween(durationMillis = 90),
                        label = "vnBarTint$idx",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height((amp * 24f).dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(barTint),
                    )
                }
            }
            if (hasLocal) {
                Box(
                    modifier = Modifier
                        .heightIn(min = 32.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            when {
                                isMe && dark -> Color.Black.copy(alpha = 0.34f)
                                dark -> Color.White.copy(alpha = 0.14f)
                                else -> Color(0x180F172A)
                            },
                        )
                        .clickable(onClick = onCycleSpeed)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (playbackSpeed == 1.5f) "1.5×" else "${playbackSpeed.toInt()}×",
                        color = if (useLightOnBubble || dark) Color.White else Wa.Ink,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        style = TabularNumStyle,
                    )
                }
            }
        }
        Spacer(Modifier.height(3.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            VoiceNoteMicIcon(
                tint = if (useLightOnBubble) Color(0xFFD6E9FF) else accentColor,
                size = 12.dp,
            )
            Text(
                text = if (hasLocal) {
                    formatMmSs(durationSec)
                } else {
                    "${formatMmSs(durationSec)} · Stored on sender's device"
                },
                color = when {
                    useLightOnBubble -> Color(0xFFD6E9FF)
                    isMe && !dark -> wp.outMeta
                    dark -> Wa.DarkText.copy(alpha = 0.72f)
                    else -> Wa.Muted
                },
                fontSize = 10.5.sp,
                style = TabularNumStyle,
            )
        }
    }
}

@Composable
fun VoiceRecordBar(
    elapsedSec: Int,
    liveAmplitude: Float,
    accentColor: Color,
    onCancel: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    val pulseState = rememberInfiniteTransition(label = "recPulse").animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(550), RepeatMode.Reverse),
        label = "recPulseAlpha",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 7.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(if (wp.isDark) Color(0xF0151F26) else IosGlass.LightSheet)
            .border(1.dp, Wa.Red.copy(alpha = 0.55f), RoundedCornerShape(28.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onCancel, modifier = Modifier.size(44.dp)) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = "Discard voice note",
                tint = Wa.Red,
                modifier = Modifier.size(20.dp),
            )
        }
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(Wa.Red.copy(alpha = pulseState.value)),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = formatMmSs(elapsedSec),
            color = wp.ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            style = TabularNumStyle,
        )
        Spacer(Modifier.width(10.dp))
        Row(
            modifier = Modifier
                .weight(1f)
                .height(22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            for (i in 0 until 14) {
                val factor = (0.28f + ((i * 37) % 100) / 140f)
                val targetBarH = (4f + liveAmplitude * 18f * factor).coerceIn(4f, 22f).dp
                val animatedBarH by animateDpAsState(
                    targetValue = targetBarH,
                    animationSpec = tween(durationMillis = 85),
                    label = "recBar$i",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(animatedBarH)
                        .clip(RoundedCornerShape(2.dp))
                        .background(accentColor.copy(alpha = 0.45f + liveAmplitude * 0.55f)),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(44.dp)
                .hyperClickable(pressedScale = 0.90f, onClick = onSend)
                .clip(CircleShape)
                .background(accentColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Send,
                contentDescription = "Send voice note",
                tint = accentColor.onAccentInk(),
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
fun RoomSearchBar(
    visible: Boolean,
    query: String,
    matchCount: Int,
    accentColor: Color,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val wp = LocalWpColors.current
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(170)) + fadeIn(tween(170)),
        exit = shrinkVertically(tween(140)) + fadeOut(tween(140)),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet)
                .border(0.5.dp, wp.line)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                WaTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    placeholder = stringResource(R.string.room_search_hint),
                    dark = wp.isDark,
                    height = 40.dp,
                    cornerRadius = 19.dp,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                )
            }
            if (query.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "$matchCount",
                    color = accentColor,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    style = TabularNumStyle,
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.size(42.dp)) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_close), tint = wp.muted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageActionSheet(
    msg: ChatMsg,
    accentColor: Color,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onToggleStar: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val wp = LocalWpColors.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    fun hideAndDismiss(after: () -> Unit = {}) {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            onDismiss()
            after()
        }
    }
    ModalBottomSheet(
        onDismissRequest = { hideAndDismiss() },
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
        contentColor = wp.ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 6.dp)
                .padding(bottom = 22.dp),
        ) {
            if (!msg.deleted) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .iosGlassSurface(RoundedCornerShape(24.dp), dark = wp.isDark)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    ChatProtocol.quickReactions.forEach { emoji ->
                        val active = msg.reactions[emoji]?.contains("me") == true
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(if (active) accentColor.copy(alpha = 0.25f) else Color.Transparent)
                                .clickable {
                                    hideAndDismiss { onReact(emoji) }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(emoji, fontSize = 22.sp)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            // Message info header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (wp.isDark) Color(0xFF0E161C) else wp.field)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Info, contentDescription = null, tint = accentColor, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = if (msg.mine) {
                            when (msg.status) {
                                MessageStatus.READ -> "Read"
                                MessageStatus.DELIVERED -> "Delivered"
                                MessageStatus.SENDING -> "Sending…"
                                MessageStatus.FAILED -> "Failed to send"
                                MessageStatus.SENT -> "Sent"
                            } + if (msg.edited) " · Edited" else ""
                        } else {
                            "From ${msg.name}" + if (msg.edited) " · Edited" else ""
                        },
                        color = wp.ink,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = formatMessageFullTime(msg.ts),
                        color = wp.muted,
                        fontSize = 11.sp,
                        style = TabularNumStyle,
                    )
                }
                if (msg.mine && !msg.deleted) {
                    MessageTickIcon(status = msg.status, size = 18.dp, defaultTint = wp.muted)
                }
            }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = wp.line)
            Spacer(Modifier.height(6.dp))

            if (!msg.deleted) {
                ActionSheetRow("Reply", accentColor) { hideAndDismiss { onReply() } }
                if (ChatProtocol.parseVoiceNote(msg.text) == null) {
                    ActionSheetRow("Copy text", wp.ink) { hideAndDismiss { onCopy() } }
                }
                ActionSheetRow(if (msg.starred) "Unstar message" else "Star message", wp.amber) {
                    hideAndDismiss { onToggleStar() }
                }
                if (msg.mine && ChatProtocol.parseVoiceNote(msg.text) == null) {
                    ActionSheetRow("Edit message", accentColor) { hideAndDismiss { onEdit() } }
                }
                if (msg.mine) {
                    ActionSheetRow("Delete for everyone", Wa.Red) { hideAndDismiss { onDelete() } }
                }
            }
        }
    }
}

@Composable
private fun ActionSheetRow(label: String, tint: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = tint,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun EditMessageDialog(
    initialText: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val wp = LocalWpColors.current
    var draft by remember(initialText) { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
        titleContentColor = wp.ink,
        textContentColor = wp.ink,
        title = { Text("Edit message") },
        text = {
            WaTextField(
                value = draft,
                onValueChange = { draft = it.take(440) },
                placeholder = "Updated message…",
                dark = wp.isDark,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (draft.isNotBlank()) onConfirm(draft.trim())
                    },
                ),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (draft.isNotBlank()) onConfirm(draft.trim()) },
                enabled = draft.isNotBlank(),
            ) {
                Text("Save", color = wp.accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel), color = wp.muted)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomInfoAndMediaSheet(
    roomTitle: String,
    roomCode: String,
    peerCount: Int,
    messages: List<ChatMsg>,
    starredMessages: List<StarredMessageRecord>,
    isMuted: Boolean,
    wallpaperId: Int,
    accentColor: Color,
    onCopyRoomCode: () -> Unit,
    onToggleMute: () -> Unit,
    onSelectWallpaper: (Int) -> Unit,
    onPlayLink: (String) -> Unit,
    onClearChat: () -> Unit,
    onDismiss: () -> Unit,
) {
    val wp = LocalWpColors.current
    val sheetScope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    fun hideAndDismiss(after: () -> Unit = {}) {
        sheetScope.launch { sheetState.hide() }.invokeOnCompletion {
            onDismiss()
            after()
        }
    }
    var activeTab by remember { mutableIntStateOf(0) }
    val sharedLinks = remember(messages) {
        messages
            .filter { !it.deleted && it.name != "System" }
            .mapNotNull { msg ->
                val lower = msg.text.lowercase(Locale.US)
                if ("youtube.com" in lower || "youtu.be" in lower || "spotify.com" in lower) {
                    msg
                } else null
            }
            .reversed()
    }
    val roomStarred = remember(starredMessages, roomCode) {
        starredMessages.filter { it.roomCode == roomCode }
    }
    val initials = roomTitle.trim().split(" ").filter { it.isNotBlank() }.take(2)
        .joinToString("") { it.first().uppercase() }.ifBlank { "WP" }

    ModalBottomSheet(
        onDismissRequest = { hideAndDismiss() },
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
        contentColor = wp.ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(HyperSquircleShape)
                        .background(Brush.linearGradient(listOf(accentColor, Wa.AccentDeep)))
                        .border(1.dp, Color(0x33FFFFFF), HyperSquircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(roomTitle, color = wp.ink, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = "$peerCount online · Code: $roomCode",
                        color = wp.muted,
                        fontSize = 12.sp,
                        style = TabularNumStyle,
                    )
                }
                Box(
                    modifier = Modifier
                        .heightIn(min = 38.dp)
                        .iosGlassSurface(
                            RoundedCornerShape(10.dp),
                            dark = wp.isDark,
                            accentBorder = accentColor.copy(alpha = 0.36f),
                        )
                        .clickable(onClick = onCopyRoomCode)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Copy", color = accentColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                        .iosGlassSurface(RoundedCornerShape(14.dp), dark = wp.isDark)
                        .clickable(onClick = onToggleMute)
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isMuted) "Unmute Room" else "Mute Room",
                        color = if (isMuted) wp.amber else wp.ink,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                        .iosGlassSurface(
                            RoundedCornerShape(14.dp),
                            dark = wp.isDark,
                            accentBorder = Wa.Red.copy(alpha = 0.35f),
                        )
                        .clickable { hideAndDismiss { onClearChat() } }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Clear Chat",
                        color = Wa.Red,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("Chat Wallpaper", color = wp.muted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            WallpaperPickerRow(selectedId = wallpaperId, onSelect = onSelectWallpaper)

            Spacer(Modifier.height(16.dp))
            IosSegmentedBar(
                labels = listOf("Links (${sharedLinks.size})", "Starred (${roomStarred.size})"),
                selectedIndex = activeTab,
                onSelect = { activeTab = it },
                dark = wp.isDark,
                height = 34.dp,
            )

            Spacer(Modifier.height(10.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (activeTab == 0) {
                    if (sharedLinks.isEmpty()) {
                        item(key = "empty-links") {
                            Text(
                                "No shared YouTube or Spotify links yet.",
                                color = wp.muted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(vertical = 18.dp),
                            )
                        }
                    } else {
                        items(sharedLinks, key = { it.id }) { m ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .iosGlassSurface(RoundedCornerShape(14.dp), dark = wp.isDark)
                                    .clickable {
                                        hideAndDismiss { onPlayLink(m.text) }
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = ChatProtocol.humanPreview(m.text),
                                        color = wp.ink,
                                        fontSize = 12.5.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${m.name} · ${formatMessageFullTime(m.ts)}",
                                        color = wp.muted,
                                        fontSize = 10.5.sp,
                                        style = TabularNumStyle,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    if (roomStarred.isEmpty()) {
                        item(key = "empty-starred") {
                            Text(
                                "Long-press any message and tap Star to save it here.",
                                color = wp.muted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(vertical = 18.dp),
                            )
                        }
                    } else {
                        items(roomStarred, key = { it.msgId }) { sm ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .iosGlassSurface(RoundedCornerShape(14.dp), dark = wp.isDark)
                                    .padding(12.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(Icons.Filled.Star, contentDescription = null, tint = wp.amber, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(ChatProtocol.humanPreview(sm.text), color = wp.ink, fontSize = 12.5.sp)
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = "${sm.senderName} · ${formatMessageFullTime(sm.ts)}",
                                        color = wp.muted,
                                        fontSize = 10.5.sp,
                                        style = TabularNumStyle,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
