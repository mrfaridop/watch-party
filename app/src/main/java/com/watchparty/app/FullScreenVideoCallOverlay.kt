package com.watchparty.app

import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.watchparty.app.core.voice.AdminLiveTalkManager
import com.watchparty.app.core.voice.AdminLiveTalkState
import com.watchparty.app.core.voice.LiveVideoQuality
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * WhatsApp-style edge-to-edge full-screen Live Video Call overlay.
 * - Single tap anywhere toggles top bar & bottom rounded pill dock for immersive full-screen view.
 * - Local camera preview PiP smoothly glides above the dock when controls are visible,
 *   tucks down cleanly to the corner when hidden, and can be dragged to any corner.
 * - Back button minimizes the call back to the compact banner/dialog without hanging up.
 */
@Composable
internal fun FullScreenVideoCallOverlay(
    liveTalkState: AdminLiveTalkState,
    onMinimize: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleVideo: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onFlipCamera: () -> Unit,
    onSelectQuality: (LiveVideoQuality) -> Unit,
    onEndCall: () -> Unit,
) {
    BackHandler { onMinimize() }

    var controlsVisible by remember { mutableStateOf(true) }
    var showQualityPicker by remember { mutableStateOf(false) }
    LaunchedEffect(controlsVisible) {
        if (!controlsVisible) showQualityPicker = false
    }
    var elapsedSec by remember(liveTalkState.callId, liveTalkState.startedAtMs) {
        mutableLongStateOf(
            if (liveTalkState.startedAtMs > 0L) {
                ((System.currentTimeMillis() - liveTalkState.startedAtMs) / 1000L).coerceAtLeast(0L)
            } else {
                0L
            },
        )
    }

    LaunchedEffect(liveTalkState.callId, liveTalkState.startedAtMs) {
        val base = if (liveTalkState.startedAtMs > 0L) liveTalkState.startedAtMs else System.currentTimeMillis()
        while (true) {
            elapsedSec = ((System.currentTimeMillis() - base) / 1000L).coerceAtLeast(0L)
            delay(1_000L)
        }
    }

    // Draggable corner state for the local camera PiP (defaults to WhatsApp bottom-right).
    var pipOnRight by remember { mutableStateOf(true) }
    var pipOnTop by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A1115))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { controlsVisible = !controlsVisible },
    ) {
        // ---- Full-screen Remote Video / Waiting Backdrop ----
        if (liveTalkState.remoteVideoActive && liveTalkState.remoteVideoUid != 0) {
            val remoteUid = liveTalkState.remoteVideoUid
            DisposableEffect(remoteUid) {
                onDispose {
                    AdminLiveTalkManager.attachRemoteVideoView(null, remoteUid)
                }
            }
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).also { tv ->
                        AdminLiveTalkManager.attachRemoteVideoView(tv, remoteUid)
                    }
                },
                update = { tv ->
                    AdminLiveTalkManager.attachRemoteVideoView(tv, remoteUid)
                },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0xFF0F2027),
                                Color(0xFF0A1419),
                                Color(0xFF071014),
                            ),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(horizontal = 32.dp),
                ) {
                    val initials = liveTalkState.peerName
                        .trim()
                        .split(Regex("\\s+"))
                        .filter { it.isNotBlank() }
                        .take(2)
                        .joinToString("") { it.first().uppercaseChar().toString() }
                        .ifBlank { "WP" }
                    Box(
                        modifier = Modifier
                            .size(96.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1A2D36))
                            .border(1.5.dp, Color(0x5538BDF8), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = initials,
                            color = Color.White,
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        text = liveTalkState.peerName.ifBlank { "Friend" },
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = when {
                            liveTalkState.peerVideoOn -> "Connecting video…"
                            liveTalkState.localVideoOn -> "Waiting for ${liveTalkState.peerName.ifBlank { "friend" }}'s camera…"
                            else -> liveTalkState.statusText.ifBlank { "Video call active" }
                        },
                        color = Color(0xFFB3C7CD),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // ---- Subtle top/bottom gradient scrims for crisp legibility ----
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (showQualityPicker) 190.dp else 145.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xB8000000), Color.Transparent),
                        ),
                    ),
            )
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0xB8000000)),
                        ),
                    ),
            )
        }

        // ---- Floating Local Camera PiP (WhatsApp draggable corner preview) ----
        if (liveTalkState.localVideoOn) {
            DisposableEffect(Unit) {
                onDispose {
                    AdminLiveTalkManager.attachLocalVideoView(null)
                }
            }
            val topPad by animateDpAsState(
                targetValue = if (controlsVisible) 86.dp else 16.dp,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "pipTopPad",
            )
            val bottomPad by animateDpAsState(
                targetValue = if (controlsVisible) 106.dp else 18.dp,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "pipBottomPad",
            )
            val pipAlign = when {
                pipOnTop && pipOnRight -> Alignment.TopEnd
                pipOnTop && !pipOnRight -> Alignment.TopStart
                !pipOnTop && pipOnRight -> Alignment.BottomEnd
                else -> Alignment.BottomStart
            }
            val maxWpx = with(density) { maxWidth.toPx() }
            val maxHpx = with(density) { maxHeight.toPx() }

            Box(
                modifier = Modifier
                    .align(pipAlign)
                    .then(
                        if (pipOnTop) Modifier.statusBarsPadding().padding(top = topPad)
                        else Modifier.navigationBarsPadding().padding(bottom = bottomPad),
                    )
                    .padding(horizontal = 14.dp)
                    .offset { IntOffset(dragX.roundToInt(), dragY.roundToInt()) }
                    .size(width = 104.dp, height = 148.dp)
                    .shadow(12.dp, RoundedCornerShape(18.dp), clip = false)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF101B21))
                    .border(1.dp, Color(0x45FFFFFF), RoundedCornerShape(18.dp))
                    .pointerInput(pipOnRight, pipOnTop, maxWpx, maxHpx) {
                        detectDragGestures(
                            onDragEnd = {
                                // Decide target corner from current position + drag delta
                                val curX = (if (pipOnRight) maxWpx else 0f) + dragX
                                val curY = (if (pipOnTop) 0f else maxHpx) + dragY
                                pipOnRight = curX >= maxWpx * 0.5f
                                pipOnTop = curY <= maxHpx * 0.45f
                                dragX = 0f
                                dragY = 0f
                            },
                            onDragCancel = {
                                dragX = 0f
                                dragY = 0f
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                dragX = (dragX + dragAmount.x).coerceIn(-maxWpx * 0.7f, maxWpx * 0.7f)
                                dragY = (dragY + dragAmount.y).coerceIn(-maxHpx * 0.7f, maxHpx * 0.7f)
                            },
                        )
                    },
            ) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).also { tv ->
                            AdminLiveTalkManager.attachLocalVideoView(tv)
                        }
                    },
                    update = { tv ->
                        AdminLiveTalkManager.attachLocalVideoView(tv)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // ---- Top Overlay Bar (Minimize · Name + Timer · Flip Camera) ----
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Minimize / collapse button
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color(0x9E192226))
                            .clickable { onMinimize() },
                        contentAlignment = Alignment.Center,
                    ) {
                        MinimizeArrowsIcon(
                            color = Color.White,
                            modifier = Modifier.size(21.dp),
                        )
                    }

                    // Peer name, live duration timer, and mid-call quality chip
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = liveTalkState.peerName.ifBlank { "Friend" },
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = formatCallDuration(elapsedSec),
                                color = Color(0xE0FFFFFF),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Normal,
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (showQualityPicker) Color.White else Color(0x99192226))
                                    .border(
                                        width = 1.dp,
                                        color = if (showQualityPicker) Color.White else Color(0x3DFFFFFF),
                                        shape = RoundedCornerShape(10.dp),
                                    )
                                    .clickable { showQualityPicker = !showQualityPicker }
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${liveTalkState.videoQuality.shortLabel} ▾",
                                    color = if (showQualityPicker) Color(0xFF10191D) else Color.White,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    // Flip camera button (visible when local camera is ON; keep slot balanced otherwise)
                    if (liveTalkState.localVideoOn) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color(0x9E192226))
                                .clickable { onFlipCamera() },
                            contentAlignment = Alignment.Center,
                        ) {
                            FlipCameraVectorIcon(
                                color = Color.White,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    } else {
                        Box(modifier = Modifier.size(44.dp))
                    }
                }

                AnimatedVisibility(
                    visible = showQualityPicker,
                    enter = fadeIn() + slideInVertically { -it / 2 },
                    exit = fadeOut() + slideOutVertically { -it / 2 },
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(22.dp))
                                .background(Color(0xDE141D21))
                                .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(22.dp))
                                .horizontalScroll(rememberScrollState())
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {}
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LiveVideoQuality.entries.forEach { q ->
                                val selected = liveTalkState.videoQuality == q
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(if (selected) Color.White else Color(0xFF283338))
                                        .clickable {
                                            onSelectQuality(q)
                                            showQualityPicker = false
                                        }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = q.shortLabel,
                                        color = if (selected) Color(0xFF10191D) else Color.White,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // ---- Bottom WhatsApp Floating Pill Control Dock ----
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 18.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(36.dp))
                    .background(Color(0xDE141D21))
                    .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(36.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {}, // Consume taps inside dock so video doesn't toggle controls
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Speaker toggle (White active pill like WhatsApp)
                CallDockCircleButton(
                    active = liveTalkState.speakerOn,
                    onClick = onToggleSpeaker,
                ) { tint ->
                    SpeakerWaveIcon(
                        color = tint,
                        muted = !liveTalkState.speakerOn,
                        modifier = Modifier.size(23.dp),
                    )
                }

                // Video camera toggle (White active pill when camera ON)
                CallDockCircleButton(
                    active = liveTalkState.localVideoOn,
                    onClick = onToggleVideo,
                ) { tint ->
                    VideoToggleIcon(
                        color = tint,
                        off = !liveTalkState.localVideoOn,
                        modifier = Modifier.size(24.dp),
                    )
                }

                // Mic mute toggle (White pill when muted, matching WhatsApp)
                CallDockCircleButton(
                    active = liveTalkState.selfMuted,
                    onClick = onToggleMute,
                ) { tint ->
                    MicToggleIcon(
                        color = tint,
                        muted = liveTalkState.selfMuted,
                        modifier = Modifier.size(23.dp),
                    )
                }

                // End Call red circle button
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFEA3535))
                        .clickable { onEndCall() },
                    contentAlignment = Alignment.Center,
                ) {
                    HangupPhoneIcon(
                        color = Color.White,
                        modifier = Modifier.size(25.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CallDockCircleButton(
    active: Boolean,
    onClick: () -> Unit,
    content: @Composable (Color) -> Unit,
) {
    val bg = if (active) Color.White else Color(0xFF283338)
    val tint = if (active) Color(0xFF10191D) else Color.White
    Box(
        modifier = Modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(bg)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        content(tint)
    }
}

private fun formatCallDuration(totalSec: Long): String {
    val s = totalSec.coerceAtLeast(0L)
    val hrs = s / 3600L
    val mins = (s % 3600L) / 60L
    val secs = s % 60L
    return if (hrs > 0L) {
        "$hrs:${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
    } else {
        "$mins:${secs.toString().padStart(2, '0')}"
    }
}

@Composable
private fun MinimizeArrowsIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = (size.minDimension * 0.105f).coerceAtLeast(1.6f)
        // Top-right arrow pointing down-left toward center
        drawLine(color, Offset(w * 0.84f, h * 0.16f), Offset(w * 0.56f, h * 0.44f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.56f, h * 0.22f), Offset(w * 0.56f, h * 0.44f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.78f, h * 0.44f), Offset(w * 0.56f, h * 0.44f), stroke, StrokeCap.Round)
        // Bottom-left arrow pointing up-right toward center
        drawLine(color, Offset(w * 0.16f, h * 0.84f), Offset(w * 0.44f, h * 0.56f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.44f, h * 0.78f), Offset(w * 0.44f, h * 0.56f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.22f, h * 0.56f), Offset(w * 0.44f, h * 0.56f), stroke, StrokeCap.Round)
    }
}

@Composable
private fun SpeakerWaveIcon(
    color: Color,
    muted: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = (size.minDimension * 0.095f).coerceAtLeast(1.5f)
        val body = Path().apply {
            moveTo(w * 0.16f, h * 0.38f)
            lineTo(w * 0.34f, h * 0.38f)
            lineTo(w * 0.56f, h * 0.18f)
            lineTo(w * 0.56f, h * 0.82f)
            lineTo(w * 0.34f, h * 0.62f)
            lineTo(w * 0.16f, h * 0.62f)
            close()
        }
        drawPath(body, color = color)
        if (muted) {
            drawLine(color, Offset(w * 0.68f, h * 0.36f), Offset(w * 0.90f, h * 0.64f), stroke, StrokeCap.Round)
            drawLine(color, Offset(w * 0.90f, h * 0.36f), Offset(w * 0.68f, h * 0.64f), stroke, StrokeCap.Round)
        } else {
            drawArc(
                color = color,
                startAngle = -48f,
                sweepAngle = 96f,
                useCenter = false,
                topLeft = Offset(w * 0.48f, h * 0.31f),
                size = Size(w * 0.26f, h * 0.38f),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            drawArc(
                color = color,
                startAngle = -52f,
                sweepAngle = 104f,
                useCenter = false,
                topLeft = Offset(w * 0.54f, h * 0.18f),
                size = Size(w * 0.36f, h * 0.64f),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
private fun VideoToggleIcon(
    color: Color,
    off: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = (size.minDimension * 0.095f).coerceAtLeast(1.5f)
        if (off) {
            drawRoundRect(
                color = color,
                topLeft = Offset(w * 0.10f, h * 0.26f),
                size = Size(w * 0.56f, h * 0.48f),
                cornerRadius = CornerRadius(w * 0.11f, w * 0.11f),
                style = Stroke(width = stroke),
            )
            val lens = Path().apply {
                moveTo(w * 0.68f, h * 0.42f)
                lineTo(w * 0.90f, h * 0.28f)
                lineTo(w * 0.90f, h * 0.72f)
                lineTo(w * 0.68f, h * 0.58f)
                close()
            }
            drawPath(lens, color = color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawLine(color, Offset(w * 0.16f, h * 0.16f), Offset(w * 0.84f, h * 0.84f), stroke * 1.1f, StrokeCap.Round)
        } else {
            drawRoundRect(
                color = color,
                topLeft = Offset(w * 0.09f, h * 0.25f),
                size = Size(w * 0.58f, h * 0.50f),
                cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
            )
            val lens = Path().apply {
                moveTo(w * 0.67f, h * 0.41f)
                lineTo(w * 0.91f, h * 0.27f)
                lineTo(w * 0.91f, h * 0.73f)
                lineTo(w * 0.67f, h * 0.59f)
                close()
            }
            drawPath(lens, color = color)
        }
    }
}

@Composable
private fun MicToggleIcon(
    color: Color,
    muted: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = (size.minDimension * 0.095f).coerceAtLeast(1.5f)
        // Mic capsule
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.36f, h * 0.12f),
            size = Size(w * 0.28f, h * 0.46f),
            cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
        )
        // Cradle arc
        drawArc(
            color = color,
            startAngle = 15f,
            sweepAngle = 150f,
            useCenter = false,
            topLeft = Offset(w * 0.22f, h * 0.28f),
            size = Size(w * 0.56f, h * 0.44f),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        // Stem + base
        drawLine(color, Offset(w * 0.50f, h * 0.72f), Offset(w * 0.50f, h * 0.88f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.34f, h * 0.88f), Offset(w * 0.66f, h * 0.88f), stroke, StrokeCap.Round)
        if (muted) {
            drawLine(color, Offset(w * 0.18f, h * 0.16f), Offset(w * 0.82f, h * 0.84f), stroke * 1.15f, StrokeCap.Round)
        }
    }
}

@Composable
private fun HangupPhoneIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(w * 0.10f, h * 0.56f)
            cubicTo(w * 0.28f, h * 0.30f, w * 0.72f, h * 0.30f, w * 0.90f, h * 0.56f)
            lineTo(w * 0.82f, h * 0.70f)
            cubicTo(w * 0.78f, h * 0.74f, w * 0.70f, h * 0.72f, w * 0.66f, h * 0.66f)
            lineTo(w * 0.64f, h * 0.56f)
            cubicTo(w * 0.54f, h * 0.50f, w * 0.46f, h * 0.50f, w * 0.36f, h * 0.56f)
            lineTo(w * 0.34f, h * 0.66f)
            cubicTo(w * 0.30f, h * 0.72f, w * 0.22f, h * 0.74f, w * 0.18f, h * 0.70f)
            close()
        }
        drawPath(p, color = color)
    }
}
