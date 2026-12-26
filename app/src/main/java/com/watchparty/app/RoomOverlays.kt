package com.watchparty.app

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.util.LruCache
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal val REACTION_EMOJIS = listOf("❤️", "😂", "🔥", "👏", "😮")
private val SPEED_OPTIONS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

internal data class FloatingReaction(
    val id: String,
    val emoji: String,
    val sender: String,
    val mine: Boolean,
    val xFraction: Float,
    val swaySign: Float,
)

internal class PlayerProgressState {
    var position by mutableDoubleStateOf(0.0)
    var duration by mutableDoubleStateOf(0.0)
    var bufferedPosition by mutableDoubleStateOf(0.0)
    var userSeeking by mutableStateOf(false)
    var seekValue by mutableFloatStateOf(0f)
    var pendingSeekTarget by mutableDoubleStateOf(-1.0)
    var pendingSeekUntilMs by mutableLongStateOf(0L)

    fun beginPendingSeek(targetSec: Double) {
        val safe = targetSec.coerceAtLeast(0.0)
        position = safe
        pendingSeekTarget = safe
        pendingSeekUntilMs = android.os.SystemClock.elapsedRealtime() + 1_800L
        userSeeking = false
    }

    fun reset() {
        position = 0.0
        duration = 0.0
        bufferedPosition = 0.0
        userSeeking = false
        seekValue = 0f
        pendingSeekTarget = -1.0
        pendingSeekUntilMs = 0L
    }
}

internal fun fmtDuration(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0.0) return "0:00"
    val total = seconds.toLong()
    val hrs = total / 3600
    val mins = (total % 3600) / 60
    val secs = total % 60
    return if (hrs > 0) "%d:%02d:%02d".format(hrs, mins, secs) else "%d:%02d".format(mins, secs)
}

private fun formatSpeed(speed: Float): String = when {
    speed == 1.0f -> "1x"
    speed == 2.0f -> "2x"
    speed * 100f % 10f == 0f -> "%.1fx".format(speed)
    else -> "%.2fx".format(speed)
}

@Composable
internal fun VideoPlayerOverlay(
    videoId: String,
    songTitle: String,
    canPrev: Boolean,
    canNext: Boolean,
    paused: Boolean,
    buffering: Boolean,
    muted: Boolean,
    musicVolume: Float,
    isFullscreen: Boolean,
    progress: PlayerProgressState,
    availableQualities: List<Int>,
    selectedQuality: Int,
    activeQuality: Int,
    selectedAudioQuality: Int,
    activeAudioKbps: Int,
    activeAudioCodec: String,
    isSpotifyTrack: Boolean,
    isDriveTrack: Boolean = false,
    zoomFill: Boolean,
    captionsAvailable: Boolean,
    captionsEnabled: Boolean,
    playbackSpeed: Float,
    tempBoost2x: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipBack10: () -> Unit,
    onSkipForward10: () -> Unit,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onVolumeFinished: () -> Unit,
    onToggleCaptions: () -> Unit,
    onToggleScaleMode: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onSelectQuality: (Int) -> Unit,
    onSelectAudioQuality: (Int) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSetTempBoost2x: (Boolean) -> Unit,
    onReact: ((String) -> Unit)? = null,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    accentColor: Color = Wa.Green,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var controlsVisible by remember(videoId) { mutableStateOf(true) }
    var interactionTick by remember(videoId) { mutableIntStateOf(0) }
    var seekFeedback by remember(videoId) { mutableStateOf<String?>(null) }
    var seekFeedbackTick by remember(videoId) { mutableIntStateOf(0) }
    var seekAccumSec by remember(videoId) { mutableIntStateOf(0) }
    var lastSeekWasLeft by remember(videoId) { mutableStateOf(false) }
    var showQualitySheet by remember(videoId) { mutableStateOf(false) }
    var showSpeedSheet by remember(videoId) { mutableStateOf(false) }

    // Gesture feedback for Fullscreen Brightness/Volume swipe and Long-Press 2x speed
    var swipeIndicator by remember(videoId, isFullscreen) { mutableStateOf<String?>(null) }
    var swipeDragging by remember(videoId, isFullscreen) { mutableStateOf(false) }
    var volumeDragging by remember(videoId) { mutableStateOf(false) }
    var suppressNextTap by remember(videoId, isFullscreen) { mutableStateOf(false) }

    LaunchedEffect(paused) {
        if (paused) controlsVisible = true
    }

    LaunchedEffect(controlsVisible, paused, interactionTick, volumeDragging, showQualitySheet, showSpeedSheet) {
        while (controlsVisible && !paused) {
            delay(3_000L)
            if (!progress.userSeeking && !volumeDragging && !showQualitySheet && !showSpeedSheet) {
                controlsVisible = false
            }
        }
    }

    LaunchedEffect(seekFeedbackTick) {
        if (seekFeedback != null) {
            delay(750L)
            seekFeedback = null
            seekAccumSec = 0
        }
    }

    DisposableEffect(videoId) {
        onDispose { onSetTempBoost2x(false) }
    }

    val gestureMod = Modifier
        .pointerInput(videoId, isFullscreen) {
            if (!isFullscreen) return@pointerInput
            val activity = context.findActivity()
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val maxVol = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
            var brightnessLevel = activity?.window?.attributes?.screenBrightness
                ?.takeIf { it in 0f..1f } ?: 0.5f
            var volumeFloat = (audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 7).toFloat()

            detectVerticalDragGestures(
                onDragStart = {
                    swipeDragging = true
                    onSetTempBoost2x(false)
                    brightnessLevel = activity?.window?.attributes?.screenBrightness
                        ?.takeIf { it in 0f..1f } ?: brightnessLevel
                    volumeFloat = (audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 7).toFloat()
                },
                onDragEnd = {
                    swipeDragging = false
                    swipeIndicator = null
                },
                onDragCancel = {
                    swipeDragging = false
                    swipeIndicator = null
                },
                onVerticalDrag = { change, dragAmount ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    val deltaRatio = -dragAmount / (h * 0.85f)
                    if (change.position.x < w * 0.48f) {
                        // Left side: Brightness
                        brightnessLevel = (brightnessLevel + deltaRatio).coerceIn(0.03f, 1.0f)
                        activity?.window?.let { win ->
                            val lp = win.attributes
                            lp.screenBrightness = brightnessLevel
                            win.attributes = lp
                        }
                        swipeIndicator = "Brightness ${(brightnessLevel * 100).roundToInt()}%"
                    } else {
                        // Right side: Volume
                        volumeFloat = (volumeFloat + deltaRatio * maxVol).coerceIn(0f, maxVol.toFloat())
                        val targetVol = volumeFloat.roundToInt().coerceIn(0, maxVol)
                        audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                        val pct = ((targetVol.toFloat() / maxVol) * 100).roundToInt()
                        swipeIndicator = if (targetVol == 0) "Muted" else "Volume $pct%"
                    }
                },
            )
        }
        .pointerInput(videoId, isFullscreen) {
            detectTapGestures(
                onPress = {
                    suppressNextTap = false
                    var boostActive = false
                    val timerJob = scope.launch {
                        delay(420L)
                        if (!swipeDragging) {
                            boostActive = true
                            suppressNextTap = true
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSetTempBoost2x(true)
                        }
                    }
                    try {
                        tryAwaitRelease()
                    } finally {
                        timerJob.cancel()
                        if (boostActive) {
                            onSetTempBoost2x(false)
                        }
                    }
                },
                onTap = {
                    if (suppressNextTap) {
                        suppressNextTap = false
                        return@detectTapGestures
                    }
                    controlsVisible = !controlsVisible
                    if (controlsVisible) interactionTick++
                },
                onDoubleTap = { offset ->
                    suppressNextTap = false
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val ratio = offset.x / w
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    when {
                        ratio < 0.38f -> {
                            onSkipBack10()
                            seekAccumSec = if (lastSeekWasLeft) seekAccumSec + 10 else 10
                            lastSeekWasLeft = true
                            seekFeedback = "−${seekAccumSec}s"
                            seekFeedbackTick++
                        }
                        ratio > 0.62f -> {
                            onSkipForward10()
                            seekAccumSec = if (!lastSeekWasLeft) seekAccumSec + 10 else 10
                            lastSeekWasLeft = false
                            seekFeedback = "+${seekAccumSec}s"
                            seekFeedbackTick++
                        }
                        else -> {
                            onTogglePlay()
                        }
                    }
                },
            )
        }

    BoxWithConstraints(modifier = modifier.then(gestureMod)) {
        val compactHeight = maxHeight < 155.dp
        val narrowWidth = maxWidth < 335.dp
        // Temporary 2x hold pill
        AnimatedVisibility(
            visible = tempBoost2x,
            enter = fadeIn(tween(100)),
            exit = fadeOut(tween(140)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = if (isFullscreen) 18.dp else 10.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .border(1.dp, accentColor.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 5.dp),
            ) {
                Text(
                    text = "2x speed ▶▶",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                )
            }
        }

        // Music volume & fullscreen brightness/volume feedback pill (above play/pause)
        AnimatedVisibility(
            visible = swipeIndicator != null,
            enter = fadeIn(tween(80)),
            exit = fadeOut(tween(160)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = if (isFullscreen) 56.dp else if (tempBoost2x) 42.dp else 10.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .border(1.dp, accentColor.copy(alpha = 0.60f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 5.dp),
            ) {
                Text(
                    text = swipeIndicator ?: "",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                )
            }
        }

        // YouTube-style double-tap seek ripple arc + animated chevrons (keyed per side so left<->right never teleports)
        key(lastSeekWasLeft) {
            AnimatedVisibility(
                visible = seekFeedback != null,
                enter = fadeIn(tween(90)),
                exit = fadeOut(tween(180)),
                modifier = Modifier
                    .align(if (lastSeekWasLeft) Alignment.CenterStart else Alignment.CenterEnd),
            ) {
                SeekRippleOverlay(
                    isLeft = lastSeekWasLeft,
                    tick = seekFeedbackTick,
                    accentColor = accentColor,
                    secondsLabel = "${seekAccumSec.coerceAtLeast(10)}s",
                )
            }
        }

        // Centered loading/buffering spinner when controls are hidden (controls already show one)
        AnimatedVisibility(
            visible = buffering && !controlsVisible && !paused,
            enter = fadeIn(tween(durationMillis = 150, delayMillis = 150)),
            exit = fadeOut(tween(durationMillis = 100)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.56f)),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    color = accentColor,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(30.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = controlsVisible || paused,
            enter = fadeIn(animationSpec = tween(180)),
            exit = fadeOut(animationSpec = tween(220)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.44f)),
            ) {
                // Fullscreen top bar: Back button + Song Title + Compact Emoji Reactions
                if (isFullscreen) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopStart)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                                ),
                            )
                            .displayCutoutPadding()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleFullscreen()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Exit fullscreen",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = songTitle.ifBlank { "Watch Party" },
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.SansSerif,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (onReact != null) {
                            Spacer(Modifier.width(10.dp))
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(Color.Black.copy(alpha = 0.48f))
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                REACTION_EMOJIS.forEach { emoji ->
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                interactionTick++
                                                onReact(emoji)
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(text = emoji, fontSize = 14.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                CenterTransportControls(
                    canPrev = canPrev,
                    canNext = canNext,
                    paused = paused,
                    buffering = buffering,
                    compact = compactHeight || narrowWidth,
                    accentColor = accentColor,
                    onPrev = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        onPrev()
                    },
                    onSkipBack10 = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        onSkipBack10()
                    },
                    onTogglePlay = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        onTogglePlay()
                    },
                    onSkipForward10 = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        onSkipForward10()
                    },
                    onNext = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        onNext()
                    },
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(bottom = if (compactHeight) 28.dp else 0.dp),
                )

                if (!compactHeight && !narrowWidth) {
                    VerticalMusicVolumeSlider(
                        volume = if (muted) 0f else musicVolume,
                        dragging = volumeDragging,
                        accentColor = accentColor,
                        onDragStart = {
                            volumeDragging = true
                            interactionTick++
                        },
                        onVolumeChange = { newVol ->
                            interactionTick++
                            onVolumeChange(newVol)
                            val pct = (newVol * 100f).roundToInt().coerceIn(0, 100)
                            swipeIndicator = if (pct == 0) "Music Muted · Sync" else "Music $pct% · Sync"
                        },
                        onDragEnd = {
                            volumeDragging = false
                            swipeIndicator = null
                            interactionTick++
                            onVolumeFinished()
                        },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .then(if (isFullscreen) Modifier.displayCutoutPadding() else Modifier)
                            .padding(
                                end = if (isFullscreen) 14.dp else 6.dp,
                                top = if (isFullscreen) 56.dp else 8.dp,
                                bottom = if (isFullscreen) 70.dp else 56.dp,
                            ),
                    )
                }

                BottomPlayerBar(
                    progress = progress,
                    muted = muted,
                    isFullscreen = isFullscreen,
                    compact = compactHeight || narrowWidth,
                    zoomFill = zoomFill,
                    selectedQuality = selectedQuality,
                    activeQuality = activeQuality,
                    selectedAudioQuality = selectedAudioQuality,
                    activeAudioCodec = activeAudioCodec,
                    isSpotifyTrack = isSpotifyTrack,
                    isDriveTrack = isDriveTrack,
                    hasQualities = availableQualities.isNotEmpty(),
                    captionsAvailable = captionsAvailable,
                    captionsEnabled = captionsEnabled,
                    playbackSpeed = playbackSpeed,
                    accentColor = accentColor,
                    onOpenQuality = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        showQualitySheet = true
                    },
                    onOpenSpeed = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        showSpeedSheet = true
                    },
                    onToggleCaptions = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        onToggleCaptions()
                    },
                    onToggleMute = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        onToggleMute()
                    },
                    onToggleScaleMode = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        onToggleScaleMode()
                    },
                    onToggleFullscreen = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        onToggleFullscreen()
                    },
                    onSeekChange = { interactionTick++; onSeekChange(it) },
                    onSeekFinished = { interactionTick++; onSeekFinished() },
                    modifier = Modifier.align(Alignment.BottomStart),
                )
            }
        }
    }

    if (showQualitySheet) {
        QualityPickerDialog(
            qualities = availableQualities,
            selectedQuality = selectedQuality,
            activeQuality = activeQuality,
            selectedAudioQuality = selectedAudioQuality,
            activeAudioKbps = activeAudioKbps,
            activeAudioCodec = activeAudioCodec,
            isSpotifyTrack = isSpotifyTrack,
            isDriveTrack = isDriveTrack,
            accentColor = accentColor,
            onSelect = { h ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                showQualitySheet = false
                onSelectQuality(h)
            },
            onSelectAudio = { preset ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                showQualitySheet = false
                onSelectAudioQuality(preset)
            },
            onDismiss = { showQualitySheet = false },
        )
    }

    if (showSpeedSheet) {
        SpeedPickerDialog(
            currentSpeed = playbackSpeed,
            accentColor = accentColor,
            onSelect = { s ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                showSpeedSheet = false
                onSelectSpeed(s)
            },
            onDismiss = { showSpeedSheet = false },
        )
    }
}

@Composable
private fun VerticalMusicVolumeSlider(
    volume: Float,
    dragging: Boolean,
    accentColor: Color = Wa.Green,
    onDragStart: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clamped = volume.coerceIn(0f, 1f)
    val pct = (clamped * 100f).roundToInt().coerceIn(0, 100)

    Column(
        modifier = modifier
            .width(30.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(15.dp))
            .background(Color.Black.copy(alpha = if (dragging) 0.66f else 0.42f))
            .border(
                width = 0.75.dp,
                color = if (dragging) accentColor.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape(15.dp),
            )
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SpeakerVectorIcon(
            muted = pct == 0,
            low = pct in 1..49,
            color = Color.White,
            modifier = Modifier.size(13.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        onDragStart()
                        try {
                            fun updateFromY(y: Float) {
                                val pad = 8.dp.toPx()
                                val usable = (size.height - pad * 2f).coerceAtLeast(1f)
                                val frac = 1f - ((y - pad) / usable)
                                onVolumeChange(frac.coerceIn(0f, 1f))
                            }

                            updateFromY(down.position.y)
                            drag(down.id) { change ->
                                change.consume()
                                updateFromY(change.position.y)
                            }
                        } finally {
                            onDragEnd()
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val pad = 8.dp.toPx()
                val cx = size.width / 2f
                val topY = pad
                val bottomY = (size.height - pad).coerceAtLeast(topY + 1f)
                val trackH = bottomY - topY
                val thumbY = bottomY - trackH * clamped
                val strokeW = 3.5.dp.toPx()

                // Inactive vertical track
                drawLine(
                    color = Color.White.copy(alpha = 0.25f),
                    start = Offset(cx, topY),
                    end = Offset(cx, bottomY),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round,
                )
                // Active filled track (bottom -> thumb)
                if (clamped > 0.005f) {
                    drawLine(
                        color = accentColor,
                        start = Offset(cx, bottomY),
                        end = Offset(cx, thumbY),
                        strokeWidth = strokeW,
                        cap = StrokeCap.Round,
                    )
                }
                // Draggable thumb matching the bottom seek bar
                val thumbR = (if (dragging) 7.5.dp else 6.dp).toPx()
                drawCircle(
                    color = accentColor,
                    radius = thumbR,
                    center = Offset(cx, thumbY),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.9f),
                    radius = thumbR,
                    center = Offset(cx, thumbY),
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }
        }
        Text(
            text = "$pct%",
            fontSize = 8.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            color = if (dragging) accentColor else Color.White.copy(alpha = 0.85f),
            maxLines = 1,
        )
    }
}

@Composable
private fun CenterTransportControls(
    canPrev: Boolean,
    canNext: Boolean,
    paused: Boolean,
    buffering: Boolean,
    compact: Boolean = false,
    accentColor: Color = Wa.Green,
    onPrev: () -> Unit,
    onSkipBack10: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipForward10: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val navSize = if (compact) 30.dp else 38.dp
    val skipSize = if (compact) 34.dp else 42.dp
    val playSize = if (compact) 46.dp else 58.dp
    val spacing = if (compact) 6.dp else 12.dp
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(navSize)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = if (canPrev) 0.55f else 0.28f))
                .clickable(enabled = canPrev, onClick = onPrev),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "⏮",
                color = if (canPrev) Color.White else Color.White.copy(alpha = 0.35f),
                fontSize = if (compact) 14.sp else 17.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
            )
        }

        Box(
            modifier = Modifier
                .size(skipSize)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(onClick = onSkipBack10),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "−10s",
                color = Color.White,
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
            )
        }

        Box(
            modifier = Modifier
                .size(playSize)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.68f))
                .border(1.2.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                .clickable(onClick = onTogglePlay),
            contentAlignment = Alignment.Center,
        ) {
            if (buffering && !paused) {
                CircularProgressIndicator(
                    color = accentColor,
                    strokeWidth = if (compact) 2.5.dp else 3.dp,
                    modifier = Modifier.size(if (compact) 22.dp else 28.dp),
                )
            } else {
                AnimatedPlayPauseIcon(
                    paused = paused,
                    tint = Color.White,
                    playIconSize = if (compact) 26.dp else 34.dp,
                    pauseBarWidth = if (compact) 5.dp else 6.dp,
                    pauseBarHeight = if (compact) 17.dp else 22.dp,
                    pauseBarGap = if (compact) 4.dp else 6.dp,
                )
            }
        }

        Box(
            modifier = Modifier
                .size(skipSize)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(onClick = onSkipForward10),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "+10s",
                color = Color.White,
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
            )
        }

        Box(
            modifier = Modifier
                .size(navSize)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = if (canNext) 0.55f else 0.28f))
                .clickable(enabled = canNext, onClick = onNext),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "⏭",
                color = if (canNext) Color.White else Color.White.copy(alpha = 0.35f),
                fontSize = if (compact) 14.sp else 17.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
            )
        }
    }
}

@Composable
private fun BottomPlayerBar(
    progress: PlayerProgressState,
    muted: Boolean,
    isFullscreen: Boolean,
    compact: Boolean = false,
    zoomFill: Boolean,
    selectedQuality: Int,
    activeQuality: Int,
    selectedAudioQuality: Int,
    activeAudioCodec: String = "",
    isSpotifyTrack: Boolean,
    isDriveTrack: Boolean = false,
    hasQualities: Boolean,
    captionsAvailable: Boolean,
    captionsEnabled: Boolean,
    playbackSpeed: Float,
    accentColor: Color = Wa.Green,
    onOpenQuality: () -> Unit,
    onOpenSpeed: () -> Unit,
    onToggleCaptions: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleScaleMode: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val position = progress.position
    val duration = progress.duration
    val buffered = progress.bufferedPosition
    val userSeeking = progress.userSeeking
    val seekValue = progress.seekValue
    val displayPos = if (userSeeking) seekValue.toDouble() else position
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                ),
            )
            .then(if (isFullscreen) Modifier.displayCutoutPadding() else Modifier)
            .padding(horizontal = 10.dp, vertical = if (compact) 2.dp else 4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (duration > 0.0) "${fmtDuration(displayPos)} / ${fmtDuration(duration)}" else "Loading…",
                color = Color.White,
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .widthIn(min = 68.dp),
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 5.dp),
            ) {
                run {
                    val qLabel = when {
                        isDriveTrack && hasQualities ->
                            if (selectedQuality == 0 && activeQuality > 0) "Original (${activeQuality}p)"
                            else if (selectedQuality > 0) "${selectedQuality}p"
                            else "Original"
                        isDriveTrack ->
                            activeAudioCodec.substringBefore(" ·").ifBlank { "Original" }
                        isSpotifyTrack && selectedAudioQuality != AudioQualityPreset.AUTO ->
                            AudioQualityPreset.shortLabel(selectedAudioQuality)
                        !hasQualities ->
                            if (selectedAudioQuality == AudioQualityPreset.AUTO) "Audio" else AudioQualityPreset.shortLabel(selectedAudioQuality)
                        selectedQuality == 0 && activeQuality > 0 -> "Auto (${activeQuality}p)"
                        selectedQuality == 0 -> "Auto"
                        else -> "${selectedQuality}p"
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.55f))
                            .border(1.dp, accentColor.copy(alpha = 0.62f), RoundedCornerShape(8.dp))
                            .clickable(onClick = onOpenQuality)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = qLabel,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.SansSerif,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.48f))
                        .border(
                            1.dp,
                            if (playbackSpeed != 1.0f) accentColor.copy(alpha = 0.65f) else Color.Transparent,
                            RoundedCornerShape(8.dp),
                        )
                        .clickable(onClick = onOpenSpeed)
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = formatSpeed(playbackSpeed),
                        color = if (playbackSpeed != 1.0f) accentColor else Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                if (captionsAvailable) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (captionsEnabled) accentColor.copy(alpha = 0.25f) else Color.Black.copy(alpha = 0.48f))
                            .border(
                                1.dp,
                                if (captionsEnabled) accentColor else Color.White.copy(alpha = 0.2f),
                                RoundedCornerShape(8.dp),
                            )
                            .clickable(onClick = onToggleCaptions)
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "CC",
                            color = if (captionsEnabled) accentColor else Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.SansSerif,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.45f))
                        .clickable(onClick = onToggleMute)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    SpeakerVectorIcon(
                        muted = muted,
                        color = if (muted) Color(0xFFFF8AA1) else Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                }
                if (!compact) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.45f))
                            .clickable(onClick = onToggleScaleMode)
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = if (zoomFill) "Fill" else "Fit",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.SansSerif,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.45f))
                        .clickable(onClick = onToggleFullscreen)
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (isFullscreen) "Exit" else "Full",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.SansSerif,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        if (duration > 0.0 && duration.isFinite()) {
            val safeDuration = duration.toFloat().coerceAtLeast(0.01f)
            val safePos = (if (userSeeking) seekValue else position.toFloat())
                .let { if (it.isFinite()) it else 0f }
                .coerceIn(0f, safeDuration)
            val posFraction = (safePos / safeDuration).coerceIn(0f, 1f)
            val bufferedFraction = (buffered / duration).let {
                if (it.isFinite()) it.toFloat().coerceIn(0f, 1f) else 0f
            }
            var seekBarDragging by remember { mutableStateOf(false) }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (compact) 22.dp else 28.dp)
                    .pointerInput(safeDuration) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            seekBarDragging = true
                            fun notifyAtX(x: Float) {
                                val pad = 8.dp.toPx()
                                val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                                val frac = ((x - pad) / usable).coerceIn(0f, 1f)
                                onSeekChange(frac * safeDuration)
                            }
                            notifyAtX(down.position.x)
                            try {
                                drag(down.id) { change ->
                                    change.consume()
                                    notifyAtX(change.position.x)
                                }
                            } finally {
                                seekBarDragging = false
                                onSeekFinished()
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val pad = 8.dp.toPx()
                    val leftX = pad
                    val rightX = (size.width - pad).coerceAtLeast(leftX + 1f)
                    val trackW = rightX - leftX
                    val cy = size.height / 2f
                    val trackH = 3.5.dp.toPx()
                    val bufX = leftX + trackW * bufferedFraction
                    val activeX = leftX + trackW * posFraction
                    // Background track
                    drawLine(
                        color = Color.White.copy(alpha = 0.22f),
                        start = Offset(leftX, cy),
                        end = Offset(rightX, cy),
                        strokeWidth = trackH,
                        cap = StrokeCap.Round,
                    )
                    // Buffered track aligned identically
                    if (bufferedFraction > 0.002f) {
                        drawLine(
                            color = Color.White.copy(alpha = 0.45f),
                            start = Offset(leftX, cy),
                            end = Offset(bufX, cy),
                            strokeWidth = trackH,
                            cap = StrokeCap.Round,
                        )
                    }
                    // Active played track
                    if (posFraction > 0.001f) {
                        drawLine(
                            color = accentColor,
                            start = Offset(leftX, cy),
                            end = Offset(activeX, cy),
                            strokeWidth = trackH,
                            cap = StrokeCap.Round,
                        )
                    }
                    // Aligned unclipped thumb
                    val thumbR = (if (seekBarDragging || userSeeking) 7.5.dp else 5.5.dp).toPx()
                    drawCircle(
                        color = accentColor,
                        radius = thumbR,
                        center = Offset(activeX, cy),
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.92f),
                        radius = thumbR,
                        center = Offset(activeX, cy),
                        style = Stroke(width = 1.2.dp.toPx()),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QualityPickerDialog(
    qualities: List<Int>,
    selectedQuality: Int,
    activeQuality: Int,
    selectedAudioQuality: Int,
    activeAudioKbps: Int,
    activeAudioCodec: String,
    isSpotifyTrack: Boolean,
    isDriveTrack: Boolean = false,
    accentColor: Color = Wa.Green,
    onSelect: (Int) -> Unit,
    onSelectAudio: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val wp = LocalWpColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetScope = rememberCoroutineScope()
    val hasVideoOptions = qualities.isNotEmpty()
    // Default to Audio tab when a Spotify/Drive audio song is playing (or when no video tiers exist);
    // user can still 1-tap toggle between Video & Audio inside the exact same bottom sheet.
    var activeTab by remember(isSpotifyTrack, isDriveTrack, hasVideoOptions) {
        mutableIntStateOf(if (isSpotifyTrack || (isDriveTrack && !hasVideoOptions) || !hasVideoOptions) 1 else 0)
    }
    val spotifyGreen = Color(0xFF1DB954)
    val youtubeRed = Color(0xFFFF3B30)
    val videoAccent = wp.accent
    val audioAccent = if (isSpotifyTrack) spotifyGreen else wp.accent
    val sourceDotColor = when {
        isDriveTrack -> wp.accent
        isSpotifyTrack -> spotifyGreen
        else -> youtubeRed
    }
    val audioTabTitle = when {
        isDriveTrack -> "Google Drive"
        isSpotifyTrack -> "Spotify Audio"
        else -> "YouTube Audio"
    }
    val autoHint = stringResource(R.string.quality_auto_hint)
    val lowHint = stringResource(R.string.quality_low_hint)

    fun closeWith(after: () -> Unit) {
        sheetScope.launch {
            runCatching { sheetState.hide() }
            after()
        }
    }

    data class AudioTierRow(
        val preset: Int,
        val title: String,
        val tag: String,
        val subtitle: String,
    )

    val audioRows = remember(isSpotifyTrack, activeAudioKbps, activeAudioCodec, selectedAudioQuality, autoHint, lowHint) {
        val liveSuffix = buildString {
            if (activeAudioKbps > 0) {
                append(" · ${activeAudioKbps} kbps")
                if (activeAudioCodec.isNotBlank()) append(" $activeAudioCodec")
            }
        }
        listOf(
            AudioTierRow(
                preset = AudioQualityPreset.AUTO,
                title = "Auto",
                tag = if (selectedAudioQuality == AudioQualityPreset.AUTO && liveSuffix.isNotBlank()) {
                    "Recommended$liveSuffix"
                } else {
                    "Recommended"
                },
                subtitle = autoHint,
            ),
            AudioTierRow(
                preset = AudioQualityPreset.HIGHEST,
                title = if (isSpotifyTrack) "Highest (Very High)" else "Highest",
                tag = "Max · ~160+ kbps",
                subtitle = if (isSpotifyTrack) {
                    "Best Spotify clarity · Opus 48 kHz"
                } else {
                    "Max YouTube audio clarity · Opus 48 kHz"
                },
            ),
            AudioTierRow(
                preset = AudioQualityPreset.HIGH,
                title = "High",
                tag = "~128 kbps",
                subtitle = "Clear music & vocals · AAC / Opus",
            ),
            AudioTierRow(
                preset = AudioQualityPreset.MEDIUM,
                title = "Normal",
                tag = "~70 kbps",
                subtitle = "Balanced audio & data usage",
            ),
            AudioTierRow(
                preset = AudioQualityPreset.LOW,
                title = "Low",
                tag = "Data saver · ~48 kbps",
                subtitle = lowHint,
            ),
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
        contentColor = wp.ink,
        dragHandle = { BottomSheetDefaults.DragHandle(color = wp.muted.copy(alpha = 0.45f)) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
        ) {
            // Header row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (activeTab == 0) "Video quality" else audioTabTitle,
                    color = wp.ink,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                )
                val badge = if (activeTab == 0) {
                    when {
                        selectedQuality == 0 && activeQuality > 0 -> "  ·  Auto (${activeQuality}p)"
                        selectedQuality == 0 -> "  ·  Auto"
                        else -> "  ·  ${selectedQuality}p"
                    }
                } else if (isDriveTrack) {
                    buildString {
                        append("  ·  Original")
                        if (activeAudioCodec.isNotBlank()) append(" · $activeAudioCodec")
                        if (activeAudioKbps > 0) append(" ($activeAudioKbps kbps)")
                    }
                } else {
                    val presetName = AudioQualityPreset.shortLabel(selectedAudioQuality)
                    if (activeAudioKbps > 0) "  ·  $presetName (${activeAudioKbps} kbps)" else "  ·  $presetName"
                }
                Text(
                    text = badge,
                    color = if (activeTab == 0) videoAccent else audioAccent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.SansSerif,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            // Segmented Video | YouTube/Spotify Audio tab switcher inside the same sheet
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .clip(CircleShape)
                    .background(wp.field)
                    .border(1.dp, wp.line, CircleShape)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (hasVideoOptions) {
                    val videoSel = activeTab == 0
                    val videoBadge = when {
                        selectedQuality == 0 && activeQuality > 0 -> "${activeQuality}p"
                        selectedQuality == 0 -> "Auto"
                        else -> "${selectedQuality}p"
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(if (videoSel) videoAccent.copy(alpha = if (wp.isDark) 0.24f else 0.16f) else Color.Transparent)
                            .border(
                                1.dp,
                                if (videoSel) videoAccent.copy(alpha = 0.72f) else Color.Transparent,
                                CircleShape,
                            )
                            .clickable { activeTab = 0 }
                            .padding(vertical = 9.dp, horizontal = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Video · $videoBadge",
                            color = if (videoSel) (if (wp.isDark) Color.White else wp.ink) else wp.muted,
                            fontSize = 12.5.sp,
                            fontWeight = if (videoSel) FontWeight.Bold else FontWeight.Medium,
                            fontFamily = FontFamily.SansSerif,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                val audioSel = activeTab == 1
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (audioSel) audioAccent.copy(alpha = if (wp.isDark) 0.24f else 0.16f) else Color.Transparent)
                        .border(
                            1.dp,
                            if (audioSel) audioAccent.copy(alpha = 0.72f) else Color.Transparent,
                            CircleShape,
                        )
                        .clickable { activeTab = 1 }
                        .padding(vertical = 9.dp, horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(sourceDotColor),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = audioTabTitle,
                        color = if (audioSel) (if (wp.isDark) Color.White else wp.ink) else wp.muted,
                        fontSize = 12.5.sp,
                        fontWeight = if (audioSel) FontWeight.Bold else FontWeight.Medium,
                        fontFamily = FontFamily.SansSerif,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            HorizontalDivider(color = wp.line.copy(alpha = 0.7f))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                if (activeTab == 0 && hasVideoOptions) {
                    val autoSelected = selectedQuality == 0
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (autoSelected) videoAccent.copy(alpha = 0.14f) else Color.Transparent)
                            .clickable { closeWith { onSelect(0) } }
                            .padding(horizontal = 20.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                            if (autoSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "Selected",
                                    tint = videoAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "Auto (ABR)",
                                    color = if (autoSelected) videoAccent else wp.ink,
                                    fontSize = 15.sp,
                                    fontWeight = if (autoSelected) FontWeight.Bold else FontWeight.Medium,
                                    fontFamily = FontFamily.SansSerif,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (activeQuality > 0 && autoSelected) "Recommended · ${activeQuality}p" else "Recommended",
                                    color = wp.muted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.SansSerif,
                                )
                            }
                            Text(
                                text = autoHint,
                                color = wp.muted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.SansSerif,
                            )
                        }
                    }
                    HorizontalDivider(color = wp.line.copy(alpha = 0.5f))

                    qualities.forEach { h ->
                        val isSelected = h == selectedQuality
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (isSelected) videoAccent.copy(alpha = 0.14f) else Color.Transparent)
                                .clickable { closeWith { onSelect(h) } }
                                .padding(horizontal = 20.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(modifier = Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = "Selected",
                                        tint = videoAccent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Text(
                                text = "${h}p",
                                color = if (isSelected) videoAccent else wp.ink,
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
                                    color = wp.muted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.SansSerif,
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(wp.field)
                            .padding(horizontal = 20.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(sourceDotColor),
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = when {
                                isDriveTrack -> "Google Drive Original File"
                                isSpotifyTrack -> "Spotify Song Audio"
                                else -> "YouTube Song Audio"
                            },
                            color = wp.ink,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.SansSerif,
                        )
                        Spacer(Modifier.weight(1f))
                        if (activeAudioKbps > 0 || (isDriveTrack && activeAudioCodec.isNotBlank())) {
                            val liveText = when {
                                activeAudioKbps > 0 && activeAudioCodec.isNotBlank() ->
                                    "Live: $activeAudioKbps kbps · $activeAudioCodec"
                                activeAudioKbps > 0 -> "Live: $activeAudioKbps kbps"
                                else -> "Live: $activeAudioCodec"
                            }
                            Text(
                                text = liveText,
                                color = audioAccent,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.SansSerif,
                            )
                        }
                    }
                    HorizontalDivider(color = wp.line.copy(alpha = 0.5f))

                    if (isDriveTrack) {
                        val codecBase = activeAudioCodec.substringBefore(" ·")
                        val driveTitle = if (codecBase.isNotBlank()) "Original $codecBase" else "Original Quality"
                        val driveTag = when {
                            activeAudioKbps > 0 -> "Direct · $activeAudioKbps kbps"
                            else -> "Direct · No Compression"
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(audioAccent.copy(alpha = 0.14f))
                                .clickable { closeWith {} }
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(modifier = Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "Selected",
                                    tint = audioAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = driveTitle,
                                        color = audioAccent,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.SansSerif,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = driveTag,
                                        color = wp.muted,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = FontFamily.SansSerif,
                                    )
                                }
                                Text(
                                    text = "Raw file streamed directly from Google Drive (32-bit Float pipeline)",
                                    color = wp.muted,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.SansSerif,
                                )
                            }
                        }
                    } else {
                        audioRows.forEachIndexed { idx, row ->
                            val isSelected = row.preset == selectedAudioQuality
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (isSelected) audioAccent.copy(alpha = 0.14f) else Color.Transparent)
                                    .clickable { closeWith { onSelectAudio(row.preset) } }
                                    .padding(horizontal = 20.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(modifier = Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = "Selected",
                                            tint = audioAccent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = row.title,
                                            color = if (isSelected) audioAccent else wp.ink,
                                            fontSize = 15.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            fontFamily = FontFamily.SansSerif,
                                        )
                                        if (row.tag.isNotBlank()) {
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = row.tag,
                                                color = wp.muted,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                fontFamily = FontFamily.SansSerif,
                                            )
                                        }
                                    }
                                    Text(
                                        text = row.subtitle,
                                        color = wp.muted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.SansSerif,
                                    )
                                }
                            }
                            if (idx == 0) {
                                HorizontalDivider(color = wp.line.copy(alpha = 0.5f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeedPickerDialog(
    currentSpeed: Float,
    accentColor: Color = Wa.Green,
    onSelect: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val wp = LocalWpColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetScope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = if (wp.isDark) IosGlass.DarkSheet else IosGlass.LightSheet,
        contentColor = wp.ink,
        dragHandle = { BottomSheetDefaults.DragHandle(color = wp.muted.copy(alpha = 0.45f)) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
        ) {
            Text(
                text = "Playback speed",
                color = wp.ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            HorizontalDivider(color = wp.line.copy(alpha = 0.7f))
            SPEED_OPTIONS.forEach { spd ->
                val isSelected = kotlin.math.abs(spd - currentSpeed) < 0.01f
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isSelected) wp.accent.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable {
                            sheetScope.launch {
                                runCatching { sheetState.hide() }
                                onSelect(spd)
                            }
                        }
                        .padding(horizontal = 20.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.width(28.dp), contentAlignment = Alignment.CenterStart) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Selected",
                                tint = wp.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Text(
                        text = if (spd == 1.0f) "1x (Normal)" else formatSpeed(spd),
                        color = if (isSelected) wp.accent else wp.ink,
                        fontSize = 15.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            }
        }
    }
}

/**
 * Hosts [ExoYoutubePlayer.view] inside an isolated container per composition slot so
 * Compose `onRelease` of an outgoing slot (e.g. Room <-> PiP <-> Fullscreen) only
 * clears its own container and NEVER rips the player view out of the new active slot.
 */
@Composable
internal fun PlayerSurfaceHost(
    player: ExoYoutubePlayer,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = { ctx ->
            FrameLayout(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                val v = player.view
                (v.parent as? ViewGroup)?.removeView(v)
                addView(
                    v,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
                player.ensureViewAttached()
            }
        },
        update = { container ->
            val v = player.view
            if (v.parent !== container) {
                (v.parent as? ViewGroup)?.removeView(v)
                container.addView(
                    v,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
            player.ensureViewAttached()
        },
        onRelease = { container ->
            container.removeAllViews()
        },
        modifier = modifier,
    )
}

@Composable
internal fun FullscreenPlayerScreen(
    player: ExoYoutubePlayer,
    videoId: String,
    songTitle: String,
    canPrev: Boolean,
    canNext: Boolean,
    paused: Boolean,
    buffering: Boolean,
    muted: Boolean,
    musicVolume: Float,
    progress: PlayerProgressState,
    showReplay: Boolean,
    availableQualities: List<Int>,
    selectedQuality: Int,
    activeQuality: Int,
    selectedAudioQuality: Int,
    activeAudioKbps: Int,
    activeAudioCodec: String,
    isSpotifyTrack: Boolean,
    isDriveTrack: Boolean = false,
    zoomFill: Boolean,
    captionsAvailable: Boolean,
    captionsEnabled: Boolean,
    playbackSpeed: Float,
    tempBoost2x: Boolean,
    floatingReactions: List<FloatingReaction>,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipBack10: () -> Unit,
    onSkipForward10: () -> Unit,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onVolumeFinished: () -> Unit,
    onToggleCaptions: () -> Unit,
    onToggleScaleMode: () -> Unit,
    onSelectQuality: (Int) -> Unit,
    onSelectAudioQuality: (Int) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSetTempBoost2x: (Boolean) -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    onReplay: () -> Unit,
    relatedVideos: List<YoutubeResolver.RelatedVideo> = emptyList(),
    canAutoplay: Boolean = true,
    onPlayRecommended: (YoutubeResolver.RelatedVideo, Boolean) -> Unit = { _, _ -> },
    onReact: (String) -> Unit,
    onExitFullscreen: () -> Unit,
    accentColor: Color = Wa.Green,
    videoSurface: (@Composable (Modifier) -> Unit)? = null,
) {
    val context = LocalContext.current
    val view = LocalView.current

    BackHandler(onBack = onExitFullscreen)

    DisposableEffect(Unit) {
        val activity = context.findActivity()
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
                val lp = window.attributes
                lp.screenBrightness = -1.0f // restore system auto-brightness
                window.attributes = lp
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
        if (videoSurface != null) {
            videoSurface(Modifier.fillMaxSize())
        } else {
            PlayerSurfaceHost(
                player = player,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (showReplay) {
            ReplayOverlay(
                onReplay = onReplay,
                relatedVideos = relatedVideos,
                canAutoplay = canAutoplay,
                onPlayRecommended = onPlayRecommended,
                isFullscreen = true,
                onExitFullscreen = onExitFullscreen,
                accentColor = accentColor,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            VideoPlayerOverlay(
                videoId = videoId,
                songTitle = songTitle,
                canPrev = canPrev,
                canNext = canNext,
                paused = paused,
                buffering = buffering,
                muted = muted,
                musicVolume = musicVolume,
                isFullscreen = true,
                progress = progress,
                availableQualities = availableQualities,
                selectedQuality = selectedQuality,
                activeQuality = activeQuality,
                selectedAudioQuality = selectedAudioQuality,
                activeAudioKbps = activeAudioKbps,
                activeAudioCodec = activeAudioCodec,
                isSpotifyTrack = isSpotifyTrack,
                isDriveTrack = isDriveTrack,
                zoomFill = zoomFill,
                captionsAvailable = captionsAvailable,
                captionsEnabled = captionsEnabled,
                playbackSpeed = playbackSpeed,
                tempBoost2x = tempBoost2x,
                onPrev = onPrev,
                onNext = onNext,
                onTogglePlay = onTogglePlay,
                onSkipBack10 = onSkipBack10,
                onSkipForward10 = onSkipForward10,
                onToggleMute = onToggleMute,
                onVolumeChange = onVolumeChange,
                onVolumeFinished = onVolumeFinished,
                onToggleCaptions = onToggleCaptions,
                onToggleScaleMode = onToggleScaleMode,
                onToggleFullscreen = onExitFullscreen,
                onSelectQuality = onSelectQuality,
                onSelectAudioQuality = onSelectAudioQuality,
                onSelectSpeed = onSelectSpeed,
                onSetTempBoost2x = onSetTempBoost2x,
                onReact = onReact,
                onSeekChange = onSeekChange,
                onSeekFinished = onSeekFinished,
                accentColor = accentColor,
                modifier = Modifier.matchParentSize(),
            )
        }

        if (floatingReactions.isNotEmpty()) {
            FloatingReactionsOverlay(
                reactions = floatingReactions,
                accentColor = accentColor,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

private object YoutubeThumbnailCache {
    private val cache = object : LruCache<String, ImageBitmap>(48) {}

    fun get(videoId: String): ImageBitmap? = synchronized(cache) { cache.get(videoId) }

    fun put(videoId: String, bmp: ImageBitmap) = synchronized(cache) { cache.put(videoId, bmp) }

    fun fetchSync(videoId: String): ImageBitmap? {
        get(videoId)?.let { return it }
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://i.ytimg.com/vi/$videoId/mqdefault.jpg")
            conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 4500
            conn.readTimeout = 4500
            conn.instanceFollowRedirects = true
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) return null
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            if (bmp != null) put(videoId, bmp)
            bmp
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}

@Composable
internal fun YoutubeThumbnailImage(
    videoId: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    var image by remember(videoId) { mutableStateOf(YoutubeThumbnailCache.get(videoId)) }
    LaunchedEffect(videoId) {
        if (image == null && videoId.length == 11) {
            val loaded = withContext(Dispatchers.IO) {
                YoutubeThumbnailCache.fetchSync(videoId)
            }
            if (loaded != null) {
                image = loaded
            }
        }
    }
    Box(
        modifier = modifier.background(Color(0xFF131C23)),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = image
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
internal fun ReplayOverlay(
    onReplay: () -> Unit,
    relatedVideos: List<YoutubeResolver.RelatedVideo> = emptyList(),
    canAutoplay: Boolean = true,
    onPlayRecommended: (YoutubeResolver.RelatedVideo, Boolean) -> Unit = { _, _ -> },
    isFullscreen: Boolean = false,
    compact: Boolean = false,
    onExitFullscreen: (() -> Unit)? = null,
    accentColor: Color = Wa.Green,
    modifier: Modifier = Modifier,
) {
    val gridVideos = remember(relatedVideos) { relatedVideos.take(4) }
    val showGrid = gridVideos.isNotEmpty() && !compact

    if (!showGrid) {
        Box(
            modifier = modifier
                .background(Color(0xFF000000).copy(alpha = 0.52f))
                .then(if (isFullscreen) Modifier.displayCutoutPadding() else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            if (onExitFullscreen != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(10.dp))
                        .clickable(onClick = onExitFullscreen)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "Exit Fullscreen",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            }
            BoxWithConstraints(contentAlignment = Alignment.Center) {
                val compactTile = maxHeight < 150.dp
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = if (compactTile) Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp) else Modifier,
                ) {
                    Box(
                        modifier = Modifier
                            .size(if (compactTile) 36.dp else 56.dp)
                            .clip(CircleShape)
                            .background(accentColor.copy(alpha = 0.20f))
                            .border(1.5.dp, accentColor.copy(alpha = 0.65f), CircleShape)
                            .clickable(onClick = onReplay),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Replay",
                            tint = accentColor,
                            modifier = Modifier.size(if (compactTile) 20.dp else 30.dp),
                        )
                    }
                    Spacer(Modifier.height(if (compactTile) 5.dp else 10.dp))
                    if (!compactTile) {
                        Text(
                            "Video ended",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.SansSerif,
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(accentColor)
                            .clickable(onClick = onReplay)
                            .padding(horizontal = if (compactTile) 18.dp else 24.dp, vertical = if (compactTile) 6.dp else 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Replay",
                            color = accentColor.onAccentInk(),
                            fontSize = if (compactTile) 12.sp else 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.SansSerif,
                        )
                    }
                }
            }
        }
        return
    }

    val firstVideoId = gridVideos.first().videoId
    var autoplayCancelled by remember(firstVideoId) { mutableStateOf(false) }
    var remainingSec by remember(firstVideoId) { mutableIntStateOf(10) }
    val ringProgress = remember(firstVideoId) { Animatable(1f) }

    LaunchedEffect(firstVideoId, autoplayCancelled) {
        if (autoplayCancelled) return@LaunchedEffect
        remainingSec = 10
        ringProgress.snapTo(1f)
        launch {
            ringProgress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 10_000, easing = LinearEasing),
            )
        }
        for (sec in 10 downTo 1) {
            remainingSec = sec
            delay(1_000L)
        }
        remainingSec = 0
        if (!canAutoplay) {
            // Give the room leader full time to resolve & sync autoplay before falling back.
            delay(8_000L)
        }
        if (!autoplayCancelled) {
            onPlayRecommended(gridVideos.first(), true)
        }
    }

    Column(
        modifier = modifier
            .background(Color(0xEB090E13))
            .then(if (isFullscreen) Modifier.displayCutoutPadding() else Modifier)
            .padding(
                horizontal = if (isFullscreen) 18.dp else 8.dp,
                vertical = if (isFullscreen) 12.dp else 6.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(if (isFullscreen) 10.dp else 6.dp),
    ) {
        // Top header bar: Replay | Circular Autoplay Countdown Ring | Cancel (+ Exit Fullscreen)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .iosGlassSurface(CircleShape, dark = true)
                    .clickable {
                        autoplayCancelled = true
                        onReplay()
                    }
                    .padding(
                        horizontal = if (isFullscreen) 12.dp else 9.dp,
                        vertical = if (isFullscreen) 6.dp else 4.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Replay",
                    tint = Color.White,
                    modifier = Modifier.size(if (isFullscreen) 15.dp else 13.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "Replay",
                    color = Color.White,
                    fontSize = if (isFullscreen) 12.sp else 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.SansSerif,
                )
            }

            Spacer(Modifier.weight(1f))

            if (!autoplayCancelled) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { autoplayCancelled = true }
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.size(if (isFullscreen) 34.dp else 28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val strokeW = (if (isFullscreen) 3.dp else 2.5.dp).toPx()
                            drawArc(
                                color = Color.White.copy(alpha = 0.18f),
                                startAngle = -90f,
                                sweepAngle = 360f,
                                useCenter = false,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round),
                            )
                            drawArc(
                                color = accentColor,
                                startAngle = -90f,
                                sweepAngle = 360f * ringProgress.value.coerceIn(0f, 1f),
                                useCenter = false,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round),
                            )
                        }
                        Text(
                            text = if (remainingSec > 0) "$remainingSec" else "…",
                            color = Color.White,
                            fontSize = if (isFullscreen) 12.sp else 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.SansSerif,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Up Next",
                        color = Wa.DarkText,
                        fontSize = if (isFullscreen) 12.sp else 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            } else {
                Text(
                    text = "Recommended",
                    color = Wa.DarkMuted,
                    fontSize = if (isFullscreen) 12.5.sp else 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.SansSerif,
                )
            }

            Spacer(Modifier.weight(1f))

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!autoplayCancelled) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFF152028))
                            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                            .clickable { autoplayCancelled = true }
                            .padding(
                                horizontal = if (isFullscreen) 11.dp else 8.dp,
                                vertical = if (isFullscreen) 6.dp else 4.dp,
                            ),
                    ) {
                        Text(
                            text = "Cancel",
                            color = Wa.DarkMuted,
                            fontSize = if (isFullscreen) 11.5.sp else 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.SansSerif,
                        )
                    }
                }
                if (onExitFullscreen != null) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.65f))
                            .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                            .clickable(onClick = onExitFullscreen)
                            .padding(horizontal = 11.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = "Exit",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.SansSerif,
                        )
                    }
                }
            }
        }

        // 2x2 Grid of 4 Recommended Videos
        val topRow = gridVideos.take(2)
        val bottomRow = gridVideos.drop(2).take(2)
        val gap = if (isFullscreen) 10.dp else 6.dp

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                topRow.forEachIndexed { idx, video ->
                    RecommendedEndScreenTile(
                        video = video,
                        isAutoplayNext = idx == 0 && !autoplayCancelled,
                        isFullscreen = isFullscreen,
                        accentColor = accentColor,
                        onClick = {
                            autoplayCancelled = true
                            onPlayRecommended(video, false)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
                if (topRow.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
            if (bottomRow.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    bottomRow.forEach { video ->
                        RecommendedEndScreenTile(
                            video = video,
                            isAutoplayNext = false,
                            isFullscreen = isFullscreen,
                            accentColor = accentColor,
                            onClick = {
                                autoplayCancelled = true
                                onPlayRecommended(video, false)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                    if (bottomRow.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun RecommendedEndScreenTile(
    video: YoutubeResolver.RelatedVideo,
    isAutoplayNext: Boolean,
    isFullscreen: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val corner = RoundedCornerShape(if (isFullscreen) 12.dp else 8.dp)
    BoxWithConstraints(
        modifier = modifier
            .clip(corner)
            .border(
                width = if (isAutoplayNext) 1.5.dp else 1.dp,
                color = if (isAutoplayNext) accentColor else Color.White.copy(alpha = 0.14f),
                shape = corner,
            )
            .clickable(onClick = onClick),
    ) {
        val tinyTile = maxHeight < 78.dp
        YoutubeThumbnailImage(
            videoId = video.videoId,
            contentDescription = video.title,
            modifier = Modifier.fillMaxSize(),
        )
        // Bottom readability scrim
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.14f),
                        0.45f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.88f),
                    ),
                ),
        )
        if (isAutoplayNext) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(if (isFullscreen) 7.dp else 4.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(accentColor)
                    .padding(horizontal = 5.dp, vertical = 1.5.dp),
            ) {
                Text(
                    text = "NEXT",
                    color = accentColor.onAccentInk(),
                    fontSize = if (isFullscreen) 9.5.sp else 7.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = FontFamily.SansSerif,
                )
            }
        }
        if (video.durationText.isNotBlank() && !(tinyTile && isAutoplayNext)) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(if (isFullscreen) 7.dp else 4.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 5.dp, vertical = 1.5.dp),
            ) {
                Text(
                    text = video.durationText,
                    color = Color.White,
                    fontSize = if (isFullscreen) 10.sp else 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.SansSerif,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
        Text(
            text = video.title,
            color = Color.White,
            fontSize = if (isFullscreen) 12.sp else if (tinyTile) 9.sp else 10.sp,
            lineHeight = if (isFullscreen) 15.sp else 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = if (tinyTile) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            fontFamily = FontFamily.SansSerif,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = if (isFullscreen) 9.dp else 6.dp, vertical = if (isFullscreen) 7.dp else 4.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun QueueStrip(
    videoQueue: List<String>,
    videoTitles: Map<String, String>,
    accentColor: Color = Wa.Green,
    onPlayFromQueue: (String) -> Unit,
    onRemoveFromQueue: (String) -> Unit,
    onClearQueue: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Up next (${videoQueue.size}):",
                color = Wa.DarkMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.SansSerif,
            )
            if (videoQueue.size > 1) {
                Text(
                    text = "Clear all",
                    color = accentColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.SansSerif,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onClearQueue() }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(
                items = videoQueue,
                key = { index, vid ->
                    val occ = videoQueue.take(index).count { it == vid }
                    "$vid#$occ"
                },
            ) { index, vid ->
                val title = videoTitles[vid]?.takeIf { it.isNotBlank() } ?: vid
                Row(
                    modifier = Modifier
                        .animateItem(
                            placementSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                        )
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF1A222E))
                        .padding(start = 8.dp, end = 2.dp, top = 3.dp, bottom = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "#${index + 1} · $title",
                        color = Wa.DarkText,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.SansSerif,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .widthIn(max = 170.dp)
                            .clickable { onPlayFromQueue(vid) }
                            .padding(vertical = 3.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .clickable { onRemoveFromQueue(vid) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Remove from queue",
                            tint = Wa.DarkMuted,
                            modifier = Modifier.size(14.dp),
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
    accentColor: Color = Wa.Green,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val swayAmpPx = with(density) { 18.dp.toPx() }
        val minEdgePx = with(density) { 24.dp.toPx() }
        val rightEdgePx = with(density) { 64.dp.toPx() }
        val bottomEdgePx = with(density) { 52.dp.toPx() }

        reactions.forEach { reaction ->
            key(reaction.id) {
                val progress = remember { Animatable(0f) }
                LaunchedEffect(reaction.id) {
                    progress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = 2000, easing = LinearEasing),
                    )
                }
                val startX = (widthPx * reaction.xFraction).coerceIn(
                    minEdgePx,
                    (widthPx - rightEdgePx).coerceAtLeast(minEdgePx),
                )
                val risePx = heightPx * 0.78f

                Column(
                    modifier = Modifier
                        .offset(
                            x = with(density) { startX.toDp() },
                            y = with(density) { (heightPx - bottomEdgePx).coerceAtLeast(0f).toDp() },
                        )
                        .graphicsLayer {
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
                            translationX = sin(p * PI * 2.0).toFloat() * swayAmpPx * reaction.swaySign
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
                            color = if (reaction.mine) accentColor else Color.White,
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
