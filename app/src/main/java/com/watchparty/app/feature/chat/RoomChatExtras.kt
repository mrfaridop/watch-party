package com.watchparty.app.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.watchparty.app.ChatMsg
import com.watchparty.app.HyperSquircleShape
import com.watchparty.app.LocalWpColors
import com.watchparty.app.TabularNumStyle
import com.watchparty.app.Wa
import com.watchparty.app.WaTextField
import com.watchparty.app.core.chat.ChatProtocol
import com.watchparty.app.core.chat.ChatWallpaper
import com.watchparty.app.core.chat.MessageStatus
import com.watchparty.app.core.db.StarredMessageRecord
import com.watchparty.app.hyperClickable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val INFO_TIME_FMT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
}

fun formatMessageFullTime(ts: Long): String = INFO_TIME_FMT.get()?.format(Date(ts)).orEmpty()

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
    defaultTint: Color = Color(0xFF8CD9BF),
    readTint: Color = Wa.Sky,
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
                ChatWallpaper.CLASSIC -> listOf(Color(0xFF0E161B), Color(0xFF1A262D))
                ChatWallpaper.MIDNIGHT_TEAL -> listOf(Color(0xFF06252B), Color(0xFF0D3A40))
                ChatWallpaper.DOODLE_EMERALD -> listOf(Color(0xFF0A2B22), Color(0xFF124133))
                ChatWallpaper.WARM_GRAPHITE -> listOf(Color(0xFF28221F), Color(0xFF3A302B))
                ChatWallpaper.OCEAN_MIST -> listOf(Color(0xFF0E2238), Color(0xFF183654))
                ChatWallpaper.AMOLED_BLACK -> listOf(Color(0xFF000000), Color(0xFF111316))
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(68.dp)
                    .hyperClickable(pressedScale = 0.94f) { onSelect(preset.id) },
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 64.dp, height = 50.dp)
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
                                defaultTint = Color(0xFF052218),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = preset.label.substringBefore(" "),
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

@Composable
fun MessageReactionsRow(
    reactions: Map<String, List<String>>,
    accentColor: Color,
    isMe: Boolean,
    onToggleReaction: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (reactions.isEmpty()) return
    Row(
        modifier = modifier.padding(top = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        reactions.entries.take(5).forEach { (emoji, actors) ->
            val mineReacted = "me" in actors
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (mineReacted) accentColor.copy(alpha = 0.22f) else Color(0xEE182229))
                    .border(
                        0.8.dp,
                        if (mineReacted) accentColor.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.14f),
                        RoundedCornerShape(12.dp),
                    )
                    .clickable { onToggleReaction(emoji) }
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(text = emoji, fontSize = 12.sp)
                if (actors.size > 1) {
                    Text(
                        text = actors.size.toString(),
                        color = if (isMe) Color(0xFFD5F5E7) else Wa.DarkText,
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
    val bars = remember(msgId) {
        val seed = abs(msgId.hashCode())
        List(22) { idx ->
            val v = ((seed * (idx + 3) + idx * 97) ushr 3) % 100
            0.22f + (v / 100f) * 0.78f
        }
    }
    val hasLocal = !localPath.isNullOrBlank()
    Column(modifier = modifier.width(220.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(if (hasLocal) accentColor else Wa.DarkLine)
                    .clickable(enabled = hasLocal, onClick = onTogglePlay),
                contentAlignment = Alignment.Center,
            ) {
                if (isPlaying) {
                    Canvas(Modifier.size(12.dp)) {
                        drawRoundRect(
                            color = Color(0xFF06130F),
                            topLeft = Offset(size.width * 0.12f, size.height * 0.08f),
                            size = Size(size.width * 0.28f, size.height * 0.84f),
                            cornerRadius = CornerRadius(2f, 2f),
                        )
                        drawRoundRect(
                            color = Color(0xFF06130F),
                            topLeft = Offset(size.width * 0.60f, size.height * 0.08f),
                            size = Size(size.width * 0.28f, size.height * 0.84f),
                            cornerRadius = CornerRadius(2f, 2f),
                        )
                    }
                } else {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Play voice note",
                        tint = if (hasLocal) Color(0xFF06130F) else Wa.DarkMuted,
                        modifier = Modifier.size(20.dp),
                    )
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
                    val frac = idx.toFloat() / bars.size.toFloat()
                    val active = isPlaying && frac <= playbackProgress
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height((amp * 24f).dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(
                                when {
                                    active -> accentColor
                                    isMe -> Color.White.copy(alpha = 0.42f)
                                    else -> Wa.DarkMuted.copy(alpha = 0.55f)
                                },
                            ),
                    )
                }
            }
            if (hasLocal) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.28f))
                        .clickable(onClick = onCycleSpeed)
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = if (playbackSpeed == 1.5f) "1.5×" else "${playbackSpeed.toInt()}×",
                        color = Wa.DarkText,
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
            VoiceNoteMicIcon(tint = accentColor, size = 12.dp)
            Text(
                text = if (hasLocal) {
                    formatMmSs(durationSec)
                } else {
                    "${formatMmSs(durationSec)} · Stored on sender's device"
                },
                color = Wa.DarkText.copy(alpha = 0.72f),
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
    val pulse by rememberInfiniteTransition(label = "recPulse").animateFloat(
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
            .background(Color(0xF0151F26))
            .border(1.dp, Wa.Red.copy(alpha = 0.55f), RoundedCornerShape(28.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onCancel, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = "Discard voice note",
                tint = Wa.Red,
                modifier = Modifier.size(19.dp),
            )
        }
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(Wa.Red.copy(alpha = pulse)),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = formatMmSs(elapsedSec),
            color = Wa.DarkText,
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
                val barH = (4f + liveAmplitude * 18f * factor).coerceIn(4f, 22f)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(barH.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(accentColor.copy(alpha = 0.45f + liveAmplitude * 0.55f)),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(40.dp)
                .hyperClickable(pressedScale = 0.90f, onClick = onSend)
                .clip(CircleShape)
                .background(accentColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Send,
                contentDescription = "Send voice note",
                tint = Color(0xFF06130F),
                modifier = Modifier.size(18.dp),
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
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(170)) + fadeIn(tween(170)),
        exit = shrinkVertically(tween(140)) + fadeOut(tween(140)),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xEE0E161C))
                .border(0.5.dp, Wa.DarkLine)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                WaTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    placeholder = "Search messages…",
                    dark = true,
                    height = 38.dp,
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
            IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Filled.Close, contentDescription = "Close search", tint = Wa.DarkMuted, modifier = Modifier.size(18.dp))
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
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF121B22),
        contentColor = Wa.DarkText,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 6.dp)
                .padding(bottom = 22.dp),
        ) {
            if (!msg.deleted) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xFF1C2730))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    ChatProtocol.quickReactions.forEach { emoji ->
                        val active = msg.reactions[emoji]?.contains("me") == true
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(if (active) accentColor.copy(alpha = 0.25f) else Color.Transparent)
                                .clickable {
                                    onReact(emoji)
                                    onDismiss()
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
                    .background(Color(0xFF0E161C))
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
                        color = Wa.DarkText,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = formatMessageFullTime(msg.ts),
                        color = Wa.DarkMuted,
                        fontSize = 11.sp,
                        style = TabularNumStyle,
                    )
                }
                if (msg.mine && !msg.deleted) {
                    MessageTickIcon(status = msg.status, size = 18.dp, defaultTint = Wa.DarkMuted)
                }
            }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = Wa.DarkLine)
            Spacer(Modifier.height(6.dp))

            if (!msg.deleted) {
                ActionSheetRow("Reply", accentColor) { onReply(); onDismiss() }
                if (ChatProtocol.parseVoiceNote(msg.text) == null) {
                    ActionSheetRow("Copy text", Wa.DarkText) { onCopy(); onDismiss() }
                }
                ActionSheetRow(if (msg.starred) "Unstar message" else "Star message", Wa.Amber) {
                    onToggleStar()
                    onDismiss()
                }
                if (msg.mine && ChatProtocol.parseVoiceNote(msg.text) == null) {
                    ActionSheetRow("Edit message", accentColor) { onEdit(); onDismiss() }
                }
                if (msg.mine) {
                    ActionSheetRow("Delete for everyone", Wa.Red) { onDelete(); onDismiss() }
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
    var draft by remember(initialText) { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Wa.DarkHeader,
        titleContentColor = Color.White,
        textContentColor = Wa.DarkText,
        title = { Text("Edit message") },
        text = {
            WaTextField(
                value = draft,
                onValueChange = { draft = it.take(440) },
                placeholder = "Updated message…",
                dark = true,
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
                Text("Save", color = Wa.Green, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Wa.DarkMuted)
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
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF0E161C),
        contentColor = Wa.DarkText,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(HyperSquircleShape)
                        .background(Brush.linearGradient(listOf(accentColor, Wa.GreenDeep))),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(roomTitle, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = "$peerCount online · Code: $roomCode",
                        color = Wa.DarkMuted,
                        fontSize = 12.sp,
                        style = TabularNumStyle,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF1A252E))
                        .clickable(onClick = onCopyRoomCode)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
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
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF152028))
                        .clickable(onClick = onToggleMute)
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isMuted) "Unmute Room" else "Mute Room",
                        color = if (isMuted) Wa.Amber else Wa.DarkText,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF28171B))
                        .clickable { onDismiss(); onClearChat() }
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
            Text("Chat Wallpaper", color = Wa.DarkMuted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            WallpaperPickerRow(selectedId = wallpaperId, onSelect = onSelectWallpaper)

            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF141E26))
                    .padding(4.dp),
            ) {
                listOf("Links (${sharedLinks.size})", "Starred (${roomStarred.size})").forEachIndexed { idx, label ->
                    val sel = activeTab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (sel) accentColor.copy(alpha = 0.22f) else Color.Transparent)
                            .clickable { activeTab = idx }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            color = if (sel) accentColor else Wa.DarkMuted,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            style = TabularNumStyle,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (activeTab == 0) {
                    if (sharedLinks.isEmpty()) {
                        item {
                            Text(
                                "No shared YouTube or Spotify links yet.",
                                color = Wa.DarkMuted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(vertical = 18.dp),
                            )
                        }
                    } else {
                        items(sharedLinks, key = { it.id }) { m ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF152028))
                                    .clickable {
                                        onPlayLink(m.text)
                                        onDismiss()
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = ChatProtocol.humanPreview(m.text),
                                        color = Wa.DarkText,
                                        fontSize = 12.5.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${m.name} · ${formatMessageFullTime(m.ts)}",
                                        color = Wa.DarkMuted,
                                        fontSize = 10.5.sp,
                                        style = TabularNumStyle,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    if (roomStarred.isEmpty()) {
                        item {
                            Text(
                                "Long-press any message and tap Star to save it here.",
                                color = Wa.DarkMuted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(vertical = 18.dp),
                            )
                        }
                    } else {
                        items(roomStarred, key = { it.msgId }) { sm ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF152028))
                                    .padding(12.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(Icons.Filled.Star, contentDescription = null, tint = Wa.Amber, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(ChatProtocol.humanPreview(sm.text), color = Wa.DarkText, fontSize = 12.5.sp)
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = "${sm.senderName} · ${formatMessageFullTime(sm.ts)}",
                                        color = Wa.DarkMuted,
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
