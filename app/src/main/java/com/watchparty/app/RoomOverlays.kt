package com.watchparty.app

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

internal val REACTION_EMOJIS = listOf("❤️", "😂", "🔥", "👏", "😮")

internal data class FloatingReaction(
    val id: String,
    val emoji: String,
    val sender: String,
    val mine: Boolean,
    val xFraction: Float,
    val swaySign: Float,
)

internal fun fmtDuration(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0.0) return "0:00"
    val total = seconds.toLong()
    val hrs = total / 3600
    val mins = (total % 3600) / 60
    val secs = total % 60
    return if (hrs > 0) "%d:%02d:%02d".format(hrs, mins, secs) else "%d:%02d".format(mins, secs)
}

@Composable
internal fun VideoPlayerOverlay(
    videoId: String,
    canPrev: Boolean,
    canNext: Boolean,
    paused: Boolean,
    muted: Boolean,
    isFullscreen: Boolean,
    position: Double,
    duration: Double,
    userSeeking: Boolean,
    seekValue: Float,
    availableQualities: List<Int>,
    selectedQuality: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipBack10: () -> Unit,
    onSkipForward10: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onSelectQuality: (Int) -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var controlsVisible by remember(videoId) { mutableStateOf(true) }
    var interactionTick by remember(videoId) { mutableIntStateOf(0) }
    var seekFeedback by remember(videoId) { mutableStateOf<String?>(null) }
    var seekFeedbackTick by remember(videoId) { mutableIntStateOf(0) }
    var showQualitySheet by remember(videoId) { mutableStateOf(false) }

    LaunchedEffect(paused) {
        if (paused) controlsVisible = true
    }

    LaunchedEffect(controlsVisible, paused, userSeeking, interactionTick) {
        if (controlsVisible && !paused && !userSeeking) {
            delay(3_000L)
            controlsVisible = false
        }
    }

    LaunchedEffect(seekFeedbackTick) {
        if (seekFeedback != null) {
            delay(750L)
            seekFeedback = null
        }
    }

    Box(
        modifier = modifier.pointerInput(videoId) {
            detectTapGestures(
                onTap = {
                    controlsVisible = !controlsVisible
                    if (controlsVisible) interactionTick++
                },
                onDoubleTap = { offset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val ratio = offset.x / w
                    when {
                        ratio < 0.38f -> {
                            onSkipBack10()
                            seekFeedback = "« 10s"
                            seekFeedbackTick++
                        }
                        ratio > 0.62f -> {
                            onSkipForward10()
                            seekFeedback = "10s »"
                            seekFeedbackTick++
                        }
                        else -> {
                            onTogglePlay()
                        }
                    }
                },
            )
        },
    ) {
        // Double-tap seek visual feedback pill
        val fb = seekFeedback
        if (fb != null) {
            val isLeft = fb.startsWith("«")
            Box(
                modifier = Modifier
                    .align(if (isLeft) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 24.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = fb,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                )
            }
        }

        AnimatedVisibility(
            visible = controlsVisible || paused || userSeeking,
            enter = fadeIn(animationSpec = tween(180)),
            exit = fadeOut(animationSpec = tween(220)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.44f)),
            ) {
                CenterTransportControls(
                    canPrev = canPrev,
                    canNext = canNext,
                    paused = paused,
                    onPrev = { interactionTick++; onPrev() },
                    onSkipBack10 = { interactionTick++; onSkipBack10() },
                    onTogglePlay = { interactionTick++; onTogglePlay() },
                    onSkipForward10 = { interactionTick++; onSkipForward10() },
                    onNext = { interactionTick++; onNext() },
                    modifier = Modifier.align(Alignment.Center),
                )

                BottomPlayerBar(
                    position = position,
                    duration = duration,
                    userSeeking = userSeeking,
                    seekValue = seekValue,
                    muted = muted,
                    isFullscreen = isFullscreen,
                    selectedQuality = selectedQuality,
                    hasQualities = availableQualities.isNotEmpty(),
                    onOpenQuality = {
                        interactionTick++
                        showQualitySheet = true
                    },
                    onToggleMute = { interactionTick++; onToggleMute() },
                    onToggleFullscreen = { interactionTick++; onToggleFullscreen() },
                    onSeekChange = { interactionTick++; onSeekChange(it) },
                    onSeekFinished = { interactionTick++; onSeekFinished() },
                    modifier = Modifier.align(Alignment.BottomStart),
                )
            }
        }
    }

    if (showQualitySheet && availableQualities.isNotEmpty()) {
        QualityPickerDialog(
            qualities = availableQualities,
            selectedQuality = selectedQuality,
            onSelect = { h ->
                showQualitySheet = false
                onSelectQuality(h)
            },
            onDismiss = { showQualitySheet = false },
        )
    }
}

@Composable
private fun CenterTransportControls(
    canPrev: Boolean,
    canNext: Boolean,
    paused: Boolean,
    onPrev: () -> Unit,
    onSkipBack10: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipForward10: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = if (canPrev) 0.55f else 0.28f))
                .clickable(enabled = canPrev, onClick = onPrev),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "⏮",
                color = if (canPrev) Color.White else Color.White.copy(alpha = 0.35f),
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
            )
        }

        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(onClick = onSkipBack10),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "−10s",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
            )
        }

        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.68f))
                .border(1.2.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                .clickable(onClick = onTogglePlay),
            contentAlignment = Alignment.Center,
        ) {
            if (paused) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "Play",
                    tint = Color.White,
                    modifier = Modifier.size(34.dp),
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        Modifier
                            .size(width = 6.dp, height = 22.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White),
                    )
                    Box(
                        Modifier
                            .size(width = 6.dp, height = 22.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color.White),
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(onClick = onSkipForward10),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "+10s",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
            )
        }

        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = if (canNext) 0.55f else 0.28f))
                .clickable(enabled = canNext, onClick = onNext),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "⏭",
                color = if (canNext) Color.White else Color.White.copy(alpha = 0.35f),
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
            )
        }
    }
}

@Composable
private fun BottomPlayerBar(
    position: Double,
    duration: Double,
    userSeeking: Boolean,
    seekValue: Float,
    muted: Boolean,
    isFullscreen: Boolean,
    selectedQuality: Int,
    hasQualities: Boolean,
    onOpenQuality: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayPos = if (userSeeking) seekValue.toDouble() else position
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                ),
            )
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (duration > 0.0) "${fmtDuration(displayPos)} / ${fmtDuration(duration)}" else "Loading…",
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f),
            )
            if (hasQualities && selectedQuality > 0) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(1.dp, Wa.Green.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .clickable(onClick = onOpenQuality)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "${selectedQuality}p ⚙",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                Spacer(Modifier.width(6.dp))
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(onClick = onToggleMute)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = if (muted) "🔇" else "🔊",
                    fontSize = 13.sp,
                )
            }
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(onClick = onToggleFullscreen)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = if (isFullscreen) "⤓ Exit" else "⛶ Full",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.SansSerif,
                )
            }
        }
        if (duration > 0.0) {
            Slider(
                value = (if (userSeeking) seekValue else position.toFloat())
                    .coerceIn(0f, duration.toFloat()),
                onValueChange = onSeekChange,
                onValueChangeFinished = onSeekFinished,
                valueRange = 0f..duration.toFloat(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp),
                colors = SliderDefaults.colors(
                    thumbColor = Wa.Green,
                    activeTrackColor = Wa.Green,
                    inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                ),
            )
        }
    }
}

@Composable
internal fun QualityPickerDialog(
    qualities: List<Int>,
    selectedQuality: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF141C22))
                .border(1.dp, Wa.DarkLine, RoundedCornerShape(18.dp))
                .padding(vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Quality for current video",
                    color = Wa.DarkText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                )
                if (selectedQuality > 0) {
                    Text(
                        text = "  ·  ${selectedQuality}p",
                        color = Wa.Green,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                Spacer(Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close",
                        tint = Wa.DarkMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            HorizontalDivider(color = Wa.DarkLine)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                qualities.forEach { h ->
                    val isSelected = h == selectedQuality
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) Wa.Green.copy(alpha = 0.12f) else Color.Transparent)
                            .clickable { onSelect(h) }
                            .padding(horizontal = 18.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "Selected",
                                    tint = Wa.Green,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        Text(
                            text = "${h}p",
                            color = if (isSelected) Wa.Green else Wa.DarkText,
                            fontSize = 15.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            fontFamily = FontFamily.SansSerif,
                        )
                        val tag = when {
                            h >= 2160 -> "4K"
                            h >= 1440 -> "2K"
                            h >= 720 -> "HD"
                            h == qualities.minOrNull() -> "Data saver"
                            else -> ""
                        }
                        if (tag.isNotBlank()) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = tag,
                                color = Wa.DarkMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.SansSerif,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun FullscreenPlayerScreen(
    player: ExoYoutubePlayer,
    videoId: String,
    canPrev: Boolean,
    canNext: Boolean,
    paused: Boolean,
    muted: Boolean,
    position: Double,
    duration: Double,
    userSeeking: Boolean,
    seekValue: Float,
    showReplay: Boolean,
    availableQualities: List<Int>,
    selectedQuality: Int,
    floatingReactions: List<FloatingReaction>,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipBack10: () -> Unit,
    onSkipForward10: () -> Unit,
    onToggleMute: () -> Unit,
    onSelectQuality: (Int) -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    onReplay: () -> Unit,
    onReact: (String) -> Unit,
    onExitFullscreen: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current

    BackHandler(onBack = onExitFullscreen)

    DisposableEffect(Unit) {
        val activity = context as? Activity
        val prevOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val window = activity?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            activity?.requestedOrientation = prevOrientation
            if (window != null) {
                WindowCompat.getInsetsController(window, view)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            factory = {
                val v = player.view
                (v.parent as? ViewGroup)?.removeView(v)
                v
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (showReplay) {
            ReplayOverlay(onReplay = onReplay, modifier = Modifier.matchParentSize())
        } else {
            VideoPlayerOverlay(
                videoId = videoId,
                canPrev = canPrev,
                canNext = canNext,
                paused = paused,
                muted = muted,
                isFullscreen = true,
                position = position,
                duration = duration,
                userSeeking = userSeeking,
                seekValue = seekValue,
                availableQualities = availableQualities,
                selectedQuality = selectedQuality,
                onPrev = onPrev,
                onNext = onNext,
                onTogglePlay = onTogglePlay,
                onSkipBack10 = onSkipBack10,
                onSkipForward10 = onSkipForward10,
                onToggleMute = onToggleMute,
                onToggleFullscreen = onExitFullscreen,
                onSelectQuality = onSelectQuality,
                onSeekChange = onSeekChange,
                onSeekFinished = onSeekFinished,
                modifier = Modifier.matchParentSize(),
            )
        }

        // Compact floating emoji bar in fullscreen top-end
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color.Black.copy(alpha = 0.45f))
                .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            REACTION_EMOJIS.forEach { emoji ->
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable { onReact(emoji) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = emoji, fontSize = 15.sp)
                }
            }
        }

        if (floatingReactions.isNotEmpty()) {
            FloatingReactionsOverlay(
                reactions = floatingReactions,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

@Composable
internal fun ReplayOverlay(onReplay: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(Color(0xFF000000).copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = "🔄", color = Wa.Green, fontSize = 40.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                "Video ended",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.SansSerif,
            )
            Spacer(Modifier.height(8.dp))
            GradientButton(
                text = "Replay",
                enabled = true,
                onClick = onReplay,
                modifier = Modifier.width(120.dp),
                height = 40.dp,
            )
        }
    }
}

@Composable
internal fun QueueStrip(
    videoQueue: List<String>,
    videoTitles: Map<String, String>,
    onPlayFromQueue: (String) -> Unit,
    onRemoveFromQueue: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Text(
            text = "Up next (${videoQueue.size}):",
            color = Wa.DarkMuted,
            fontSize = 11.sp,
            fontFamily = FontFamily.SansSerif,
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            videoQueue.take(12).forEachIndexed { index, vid ->
                val title = videoTitles[vid]?.takeIf { it.isNotBlank() } ?: vid
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Wa.DarkLine.copy(alpha = 0.65f))
                        .clickable { onPlayFromQueue(vid) }
                        .padding(start = 8.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "#${index + 1} · $title",
                        color = Wa.DarkText,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.SansSerif,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 170.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .clickable { onRemoveFromQueue(vid) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Remove from queue",
                            tint = Wa.DarkMuted,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun FloatingReactionsOverlay(
    reactions: List<FloatingReaction>,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }

        reactions.forEach { reaction ->
            key(reaction.id) {
                val progress = remember { Animatable(0f) }
                LaunchedEffect(reaction.id) {
                    progress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = 2000, easing = LinearEasing),
                    )
                }
                val p = progress.value
                val scale = when {
                    p < 0.14f -> 0.55f + (p / 0.14f) * 0.65f
                    p < 0.28f -> 1.2f - ((p - 0.14f) / 0.14f) * 0.2f
                    else -> 1f
                }
                val alpha = when {
                    p < 0.1f -> p / 0.1f
                    p > 0.72f -> ((1f - p) / 0.28f).coerceIn(0f, 1f)
                    else -> 1f
                }
                val swayPx = sin(p * PI * 2.0).toFloat() * 18f * reaction.swaySign
                val startX = (widthPx * reaction.xFraction).coerceIn(24f, (widthPx - 64f).coerceAtLeast(24f))
                val risePx = heightPx * 0.78f

                Column(
                    modifier = Modifier
                        .offset(
                            x = with(density) { startX.toDp() },
                            y = with(density) { (heightPx - 52f).coerceAtLeast(0f).toDp() },
                        )
                        .graphicsLayer {
                            translationX = swayPx
                            translationY = -risePx * p
                            scaleX = scale
                            scaleY = scale
                            this.alpha = alpha
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(text = reaction.emoji, fontSize = 28.sp)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = reaction.sender.take(10),
                            color = if (reaction.mine) Wa.Green else Color.White,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.SansSerif,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
