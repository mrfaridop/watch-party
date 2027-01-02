package com.watchparty.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import com.watchparty.app.core.dj.DjSubtitleCue
import com.watchparty.app.core.dj.DjSubtitleCueLoader
import com.watchparty.app.core.drive.GoogleDriveManager
import com.watchparty.app.feature.drive.DriveTriangleLogo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Animated 5-bar live voice waveform indicator driven by real WebRTC audioLevel.
 */
@Composable
internal fun LiveVoiceWaveform(
    active: Boolean,
    level: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val weights = listOf(0.55f, 1.0f, 0.78f, 0.92f, 0.50f)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        weights.forEachIndexed { idx, w ->
            val targetFrac = if (active) {
                (0.28f + (level.coerceIn(0.08f, 1f) * w * 0.72f)).coerceIn(0.22f, 1f)
            } else {
                0.20f
            }
            val animatedH by animateFloatAsState(
                targetValue = targetFrac,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
                label = "waveBar$idx",
            )
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height((16.dp * animatedH).coerceAtLeast(3.dp))
                    .clip(CircleShape)
                    .background(if (active) color else color.copy(alpha = 0.35f)),
            )
        }
    }
}

/**
 * Clean WhatsApp-style Audio bottom sheet: Music Volume, Friend's Voice,
 * Auto-Duck, Crossfade, and quick Mute/Start Voice control.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AudioMixerBottomSheet(
    musicVolume: Float,
    musicMuted: Boolean,
    voiceEnabled: Boolean,
    voiceStatus: VoiceStatus,
    voiceMuted: Boolean,
    voiceGain: Float,
    autoDuckEnabled: Boolean,
    volumeNormalizationEnabled: Boolean,
    crossfadeMode: Int,
    crossfadeSeconds: Int,
    djMixStyle: Int,
    djBeatmatchEnabled: Boolean,
    djSmartSkipEnabled: Boolean,
    djBrakeEnabled: Boolean,
    remoteSpeaking: Boolean,
    remoteAudioLevel: Float,
    remoteVoiceName: String,
    voicePingMs: Int? = null,
    voicePacketLossPct: Int = 0,
    voiceQualityMode: String = "auto",
    voiceQualityKbps: Int = 18,
    voiceQualityLabel: String = "Saver",
    onSelectVoiceQualityMode: (String) -> Unit = {},
    bluetoothHeadsetConnected: Boolean,
    bluetoothMicEnabled: Boolean,
    onMusicVolumeChange: (Float) -> Unit,
    onMusicVolumeFinished: () -> Unit,
    onToggleMusicMute: () -> Unit,
    onVoiceGainChange: (Float) -> Unit,
    onToggleAutoDuck: (Boolean) -> Unit,
    onToggleBluetoothMic: (Boolean) -> Unit,
    onToggleVolumeNormalization: (Boolean) -> Unit,
    onSelectCrossfadeMode: (Int) -> Unit,
    onChangeCrossfadeSeconds: (Int) -> Unit,
    onChangeCrossfadeSecondsFinished: () -> Unit,
    onSelectDjMixStyle: (Int) -> Unit,
    onToggleDjBeatmatch: (Boolean) -> Unit,
    onToggleDjSmartSkip: (Boolean) -> Unit,
    onToggleDjBrake: (Boolean) -> Unit,
    manualMixCurrentTitle: String = "",
    manualMixNextVideoId: String = "",
    manualMixNextTitle: String = "",
    manualMixActive: Boolean = false,
    manualDeckBReady: Boolean = false,
    manualDeckBPlaying: Boolean = false,
    manualGliding: Boolean = false,
    manualCuePending: Boolean = false,
    manualDeckBFailed: Boolean = false,
    manualMixPos: Float = 0f,
    readDeckATimeMs: () -> Pair<Long, Long> = { 0L to 0L },
    readDeckBTimeMs: () -> Pair<Long, Long> = { 0L to 0L },
    readDeckBpms: () -> Pair<Int, Int> = { 0 to 0 },
    readDeckACaptionUrl: () -> String? = { null },
    readDeckBCaptionUrl: () -> String? = { null },
    onSeekDeckA: (Long) -> Unit = {},
    onSeekDeckB: (Long, Boolean) -> Unit = { _, _ -> },
    onPrepareManualDeckB: () -> Unit = {},
    onRetryManualDeckB: () -> Unit = {},
    onManualMixPosChange: (Float) -> Unit = {},
    onManualMixPosFinished: () -> Unit = {},
    onForceDropManualMix: () -> Unit = {},
    onToggleManualDeckBCue: () -> Unit = {},
    onRestartManualDeckB: () -> Unit = {},
    onStartManualMixAutoGlide: (Double) -> Unit = {},
    onCancelManualMixGlide: () -> Unit = {},
    onResetManualMix: () -> Unit = {},
    onOpenAddSong: () -> Unit = {},
    onOpenDjConsole: () -> Unit = {},
    onToggleVoiceMute: () -> Unit,
    onEnableOrRetryVoice: () -> Unit,
    onDismiss: () -> Unit,
) {
    val wp = LocalWpColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val accent = wp.accent
    val dark = wp.isDark
    val friendLabel = remoteVoiceName.ifBlank { "Friend" }
    val isLive = voiceEnabled && voiceStatus == VoiceStatus.CONNECTED
    var showingCrossfade by remember { mutableStateOf(false) }
    var showingQualityPicker by remember { mutableStateOf(false) }
    val qualityTint = when (voiceQualityKbps) {
        96 -> Color(0xFF4ADE80)
        48 -> Color(0xFF60A5FA)
        else -> Color(0xFFFBBF24)
    }
    val qualityModeTag = if (voiceQualityMode == "auto") "Auto" else "Lock"
    val qualityShortChip = "${voiceQualityKbps}k · $qualityModeTag"
    val qualityFullChip = "$voiceQualityKbps kbps $voiceQualityLabel · $qualityModeTag" +
        if (showingQualityPicker) " ▴" else " ▾"
    val showHighLossWarning = isLive &&
        voiceQualityMode != "auto" &&
        voiceQualityKbps >= 48 &&
        voicePacketLossPct >= 15

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = Color.White,
        checkedTrackColor = accent,
        uncheckedThumbColor = wp.muted,
        uncheckedTrackColor = wp.line.copy(alpha = 0.72f),
        uncheckedBorderColor = wp.muted.copy(alpha = 0.45f),
    )

    // Pre-buffer Deck B when Audio sheet opens with any queued track ready (YouTube, Spotify, or Drive)
    LaunchedEffect(manualMixNextVideoId) {
        if (manualMixNextVideoId.isNotBlank()) {
            onPrepareManualDeckB()
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (showingCrossfade) {
                showingCrossfade = false
            } else {
                onDismiss()
            }
        },
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = if (dark) IosGlass.DarkSheet else IosGlass.LightSheet,
        contentColor = wp.ink,
        dragHandle = { BottomSheetDefaults.DragHandle(color = wp.muted.copy(alpha = 0.45f)) },
    ) {
        BackHandler(enabled = showingCrossfade) { showingCrossfade = false }

        AnimatedContent(
            targetState = showingCrossfade,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
            label = "mixerCrossfadeSwitch",
        ) { inCrossfade ->
            if (inCrossfade) {
                CrossfadeSettingsPanel(
                    crossfadeMode = crossfadeMode,
                    crossfadeSeconds = crossfadeSeconds,
                    djMixStyle = djMixStyle,
                    djBeatmatchEnabled = djBeatmatchEnabled,
                    djSmartSkipEnabled = djSmartSkipEnabled,
                    djBrakeEnabled = djBrakeEnabled,
                    accent = accent,
                    dark = dark,
                    onSelectMode = { mode ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectCrossfadeMode(mode)
                    },
                    onChangeSeconds = onChangeCrossfadeSeconds,
                    onChangeSecondsFinished = onChangeCrossfadeSecondsFinished,
                    onSelectDjMixStyle = { style ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectDjMixStyle(style)
                    },
                    onToggleDjBeatmatch = { enabled ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleDjBeatmatch(enabled)
                    },
                    onToggleDjSmartSkip = { enabled ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleDjSmartSkip(enabled)
                    },
                    onToggleDjBrake = { enabled ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleDjBrake(enabled)
                    },
                    onBack = { showingCrossfade = false },
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // Clean Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.sheet_mixer_title),
                                color = wp.ink,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = if (bluetoothHeadsetConnected) {
                                    "Bluetooth earbuds connected"
                                } else {
                                    "Music & voice balance"
                                },
                                color = if (bluetoothHeadsetConnected) (if (wp.isDark) Wa.Green else Wa.GreenDark) else wp.muted,
                                fontSize = 12.sp,
                            )
                        }
                        if (isLive) {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(accent.copy(alpha = 0.16f))
                                    .border(1.dp, accent.copy(alpha = 0.45f), CircleShape)
                                    .clickable { showingQualityPicker = !showingQualityPicker }
                                    .padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                LiveVoiceWaveform(
                                    active = remoteSpeaking,
                                    level = remoteAudioLevel,
                                    color = accent,
                                )
                                Text(
                                    text = when {
                                        remoteSpeaking && voicePingMs != null -> "$friendLabel · ${voicePingMs}ms"
                                        remoteSpeaking -> friendLabel
                                        voicePingMs != null -> "India · ${voicePingMs}ms"
                                        else -> "India Live"
                                    },
                                    color = accent,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = qualityShortChip,
                                    color = qualityTint,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(qualityTint.copy(alpha = 0.18f))
                                        .border(1.dp, qualityTint.copy(alpha = 0.48f), CircleShape)
                                        .padding(horizontal = 6.dp, vertical = 1.5.dp),
                                )
                            }
                        }
                    }

                    // Music Volume Card
                    val musicPct = if (musicMuted) 0 else (musicVolume * 100f).roundToInt().coerceIn(0, 100)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .iosGlassSurface(RoundedCornerShape(22.dp), dark = dark)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(accent.copy(alpha = 0.18f))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onToggleMusicMute()
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (musicPct == 0) {
                                    SpeakerVectorIcon(
                                        muted = true,
                                        color = accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                } else {
                                    MusicNoteVectorIcon(
                                        color = accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Music",
                                    color = wp.ink,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Synced playback volume",
                                    color = wp.muted,
                                    fontSize = 11.sp,
                                )
                            }
                            Text(
                                text = "$musicPct%",
                                color = accent,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Slider(
                            value = if (musicMuted) 0f else musicVolume.coerceIn(0f, 1f),
                            onValueChange = onMusicVolumeChange,
                            onValueChangeFinished = onMusicVolumeFinished,
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = accent,
                                activeTrackColor = accent,
                                inactiveTrackColor = wp.ink.copy(alpha = 0.16f),
                            ),
                        )
                    }

                    // Friend Voice Volume Card
                    val voicePct = (voiceGain * 100f).roundToInt().coerceIn(20, 200)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .iosGlassSurface(RoundedCornerShape(22.dp), dark = dark)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background((if (wp.isDark) Wa.Green else Wa.GreenDark).copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                MicVectorIcon(
                                    color = (if (wp.isDark) Wa.Green else Wa.GreenDark),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "$friendLabel's Voice",
                                    color = wp.ink,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = when {
                                        isLive && voicePingMs != null -> "India server · ${voicePingMs} ms ping"
                                        isLive -> "India server · Connected"
                                        else -> "Clear voice over music"
                                    },
                                    color = if (isLive && voicePingMs != null) (if (wp.isDark) Wa.Green else Wa.GreenDark) else wp.muted,
                                    fontSize = 11.sp,
                                )
                                if (isLive) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = qualityFullChip,
                                        color = qualityTint,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(qualityTint.copy(alpha = 0.18f))
                                            .border(1.dp, qualityTint.copy(alpha = 0.50f), CircleShape)
                                            .clickable { showingQualityPicker = !showingQualityPicker }
                                            .padding(horizontal = 8.dp, vertical = 2.5.dp),
                                    )
                                    if (showHighLossWarning) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = "High loss (${voicePacketLossPct}%) · Tap for Auto",
                                            color = Color(0xFFFBBF24),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(Color(0xFFFBBF24).copy(alpha = 0.18f))
                                                .border(1.dp, Color(0xFFFBBF24).copy(alpha = 0.55f), CircleShape)
                                                .clickable {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    onSelectVoiceQualityMode("auto")
                                                }
                                                .padding(horizontal = 8.dp, vertical = 2.5.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                text = "$voicePct%",
                                color = (if (wp.isDark) Wa.Green else Wa.GreenDark),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Slider(
                            value = voiceGain.coerceIn(0.2f, 2.0f),
                            onValueChange = onVoiceGainChange,
                            valueRange = 0.2f..2.0f,
                            colors = SliderDefaults.colors(
                                thumbColor = (if (wp.isDark) Wa.Green else Wa.GreenDark),
                                activeTrackColor = (if (wp.isDark) Wa.Green else Wa.GreenDark),
                                inactiveTrackColor = wp.ink.copy(alpha = 0.16f),
                            ),
                        )
                        AnimatedVisibility(
                            visible = isLive && showingQualityPicker,
                            enter = expandVertically(tween(200)) + fadeIn(tween(180)),
                        ) {
                            val autoGreen = if (wp.isDark) Color(0xFF4ADE80) else Wa.GreenDark
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(wp.ink.copy(alpha = if (dark) 0.06f else 0.04f))
                                    .border(1.dp, wp.ink.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "VOICE QUALITY MODE",
                                        color = wp.muted,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "Hide",
                                        color = accent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .clickable { showingQualityPicker = false }
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                                data class QualityOption(
                                    val mode: String,
                                    val title: String,
                                    val subtitle: String,
                                    val badge: String,
                                    val tint: Color,
                                )
                                val options = listOf(
                                    QualityOption("auto", "Auto Switch", "18 → 48 → 96 kbps (12s cooldown)", "AUTO", autoGreen),
                                    QualityOption("saver", "Saver · Lock 18 kbps", "Lowest data, max stability", "18 kbps", Color(0xFFFBBF24)),
                                    QualityOption("hd", "HD · Lock 48 kbps", "Fixed balanced voice clarity", "48 kbps", Color(0xFF60A5FA)),
                                    QualityOption("studio", "Studio · Lock 96 kbps", "Fixed max quality (ignores network)", "96 kbps", Color(0xFF4ADE80)),
                                )
                                options.forEach { opt ->
                                    val selected = voiceQualityMode == opt.mode
                                    val rowTint = if (opt.mode == "auto") autoGreen else opt.tint
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(
                                                if (selected) rowTint.copy(alpha = 0.16f)
                                                else wp.ink.copy(alpha = if (dark) 0.04f else 0.02f),
                                            )
                                            .border(
                                                1.dp,
                                                if (selected) rowTint.copy(alpha = 0.58f)
                                                else wp.ink.copy(alpha = 0.10f),
                                                RoundedCornerShape(12.dp),
                                            )
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onSelectVoiceQualityMode(opt.mode)
                                            }
                                            .padding(horizontal = 11.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = opt.title,
                                                color = wp.ink,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Text(
                                                text = opt.subtitle,
                                                color = wp.muted,
                                                fontSize = 10.5.sp,
                                            )
                                        }
                                        Text(
                                            text = opt.badge,
                                            color = opt.tint,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(opt.tint.copy(alpha = 0.18f))
                                                .border(1.dp, opt.tint.copy(alpha = 0.48f), CircleShape)
                                                .padding(horizontal = 7.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = if (voiceQualityMode == "auto") {
                                        "Auto active · Live: $voiceQualityKbps kbps $voiceQualityLabel · Synced live with friend"
                                    } else {
                                        "Locked at $voiceQualityKbps kbps $voiceQualityLabel · Synced live with friend"
                                    },
                                    color = wp.muted,
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                    }

                    // Minimal Preferences Card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .iosGlassSurface(RoundedCornerShape(22.dp), dark = dark),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleAutoDuck(!autoDuckEnabled) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Auto-Duck",
                                    color = wp.ink,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Lower music automatically while speaking",
                                    color = wp.muted,
                                    fontSize = 11.5.sp,
                                )
                            }
                            Switch(
                                checked = autoDuckEnabled,
                                onCheckedChange = onToggleAutoDuck,
                                colors = switchColors,
                            )
                        }
                        HorizontalDivider(color = wp.line.copy(alpha = 0.6f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleVolumeNormalization(!volumeNormalizationEnabled) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Volume Normalization",
                                    color = wp.ink,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Balance quiet & loud videos automatically",
                                    color = wp.muted,
                                    fontSize = 11.5.sp,
                                )
                            }
                            Switch(
                                checked = volumeNormalizationEnabled,
                                onCheckedChange = onToggleVolumeNormalization,
                                colors = switchColors,
                            )
                        }
                        if (bluetoothHeadsetConnected) {
                            HorizontalDivider(color = wp.line.copy(alpha = 0.6f))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleBluetoothMic(!bluetoothMicEnabled) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Bluetooth Mic",
                                        color = wp.ink,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "Use headset mic · Off keeps phone mic + HD stereo music",
                                        color = wp.muted,
                                        fontSize = 11.5.sp,
                                    )
                                }
                                Switch(
                                    checked = bluetoothMicEnabled,
                                    onCheckedChange = onToggleBluetoothMic,
                                    colors = switchColors,
                                )
                            }
                        }
                        HorizontalDivider(color = wp.line.copy(alpha = 0.6f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    showingCrossfade = true
                                }
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Crossfade",
                                    color = wp.ink,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Smoothly blend one song into the next",
                                    color = wp.muted,
                                    fontSize = 11.5.sp,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (crossfadeMode != CrossfadeMode.OFF) accent.copy(alpha = 0.16f)
                                        else wp.field,
                                    )
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = if (crossfadeMode != CrossfadeMode.OFF) {
                                        "${CrossfadeMode.badgeLabel(crossfadeMode, crossfadeSeconds)} · ${DjMixStyle.shortLabel(djMixStyle)}"
                                    } else {
                                        "Off"
                                    },
                                    color = if (crossfadeMode != CrossfadeMode.OFF) accent else wp.muted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = "Open Crossfade",
                                tint = wp.muted,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    // Manual Mix Deck stays visible while playing even if the queue empties
                    val hasDeckB = manualMixNextVideoId.isNotBlank()
                    val deckAvailable = manualMixCurrentTitle.isNotBlank() || hasDeckB
                    AnimatedVisibility(
                        visible = deckAvailable,
                        enter = expandVertically(tween(200)) + fadeIn(tween(180)),
                        exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
                    ) {
                        val deckAPct = if (hasDeckB) ((1f - manualMixPos) * 100f).roundToInt().coerceIn(0, 100) else 100
                        val deckBPct = if (hasDeckB) (manualMixPos * 100f).roundToInt().coerceIn(0, 100) else 0
                        var glideSec by remember(manualMixNextVideoId, crossfadeSeconds) {
                            mutableStateOf(
                                when {
                                    crossfadeSeconds in 1..12 -> crossfadeSeconds.toDouble()
                                    else -> 8.0
                                },
                            )
                        }
                        var deckATime by remember { mutableStateOf(readDeckATimeMs()) }
                        var deckBTime by remember(manualMixNextVideoId) { mutableStateOf(readDeckBTimeMs()) }
                        var deckBpms by remember(manualMixNextVideoId) { mutableStateOf(readDeckBpms()) }
                        var draggingDeckA by remember { mutableStateOf(false) }
                        var dragDeckAFrac by remember { mutableStateOf(0f) }
                        var draggingDeckB by remember { mutableStateOf(false) }
                        var dragDeckBFrac by remember { mutableStateOf(0f) }
                        var showSubtitlesPanel by remember { mutableStateOf(false) }
                        var activeSubDeck by remember { mutableIntStateOf(if (hasDeckB) 1 else 0) } // 0 = A, 1 = B
                        val effectiveSubDeck = if (!hasDeckB) 0 else activeSubDeck
                        var deckACaptionUrl by remember { mutableStateOf(readDeckACaptionUrl()) }
                        var deckBCaptionUrl by remember { mutableStateOf(readDeckBCaptionUrl()) }
                        var deckACues by remember(manualMixCurrentTitle) { mutableStateOf<List<DjSubtitleCue>>(emptyList()) }
                        var deckBCues by remember(manualMixNextVideoId) { mutableStateOf<List<DjSubtitleCue>>(emptyList()) }
                        var deckACuesSource by remember(manualMixCurrentTitle) { mutableStateOf("") }
                        var deckBCuesSource by remember(manualMixNextVideoId) { mutableStateOf("") }
                        var deckACuesLoading by remember(manualMixCurrentTitle) { mutableStateOf(false) }
                        var deckBCuesLoading by remember(manualMixNextVideoId) { mutableStateOf(false) }
                        val deckBTint = if (dark) IosGlass.BlueIce else Color(0xFF0066DD)

                        LaunchedEffect(manualMixNextVideoId, manualDeckBReady, manualMixActive, djBeatmatchEnabled) {
                            while (true) {
                                deckATime = readDeckATimeMs()
                                deckBTime = if (hasDeckB) readDeckBTimeMs() else (0L to 0L)
                                deckBpms = readDeckBpms()
                                deckACaptionUrl = readDeckACaptionUrl()
                                deckBCaptionUrl = if (hasDeckB) readDeckBCaptionUrl() else null
                                delay(250L)
                            }
                        }

                        LaunchedEffect(showSubtitlesPanel, effectiveSubDeck, hasDeckB) {
                            if (!showSubtitlesPanel) return@LaunchedEffect
                            while (true) {
                                if (effectiveSubDeck == 0) {
                                    deckATime = readDeckATimeMs()
                                } else if (hasDeckB) {
                                    deckBTime = readDeckBTimeMs()
                                }
                                delay(50L)
                            }
                        }

                        LaunchedEffect(showSubtitlesPanel, effectiveSubDeck, deckACaptionUrl, manualMixCurrentTitle) {
                            if (showSubtitlesPanel && effectiveSubDeck == 0 &&
                                (deckACues.isEmpty() || deckACuesSource.isEmpty()) &&
                                (!deckACaptionUrl.isNullOrBlank() || manualMixCurrentTitle.isNotBlank())
                            ) {
                                deckACuesLoading = true
                                val res = DjSubtitleCueLoader.fetchCuesWithFallback(
                                    captionUrl = deckACaptionUrl,
                                    trackTitle = manualMixCurrentTitle,
                                    trackDurationMs = deckATime.second,
                                )
                                deckACues = res.cues
                                deckACuesSource = res.source
                                deckACuesLoading = false
                            }
                        }
                        LaunchedEffect(showSubtitlesPanel, effectiveSubDeck, hasDeckB, deckBCaptionUrl, manualMixNextTitle) {
                            if (showSubtitlesPanel && effectiveSubDeck == 1 && hasDeckB &&
                                (deckBCues.isEmpty() || deckBCuesSource.isEmpty()) &&
                                (!deckBCaptionUrl.isNullOrBlank() || manualMixNextTitle.isNotBlank())
                            ) {
                                deckBCuesLoading = true
                                val res = DjSubtitleCueLoader.fetchCuesWithFallback(
                                    captionUrl = deckBCaptionUrl,
                                    trackTitle = manualMixNextTitle,
                                    trackDurationMs = deckBTime.second,
                                )
                                deckBCues = res.cues
                                deckBCuesSource = res.source
                                deckBCuesLoading = false
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .iosGlassSurface(
                                    shape = RoundedCornerShape(22.dp),
                                    dark = dark,
                                    accentBorder = if (manualMixActive) accent.copy(alpha = 0.55f) else null,
                                )
                                .padding(horizontal = 15.dp, vertical = 13.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Manual Mix Deck",
                                        color = wp.ink,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = when {
                                            !hasDeckB -> "Deck B empty · Add a song to mix"
                                            manualGliding -> "Gliding to Deck B…"
                                            manualDeckBFailed && !manualDeckBReady -> "Deck B load failed"
                                            manualCuePending -> "Buffering Cue B…"
                                            manualDeckBReady -> "Deck B ready · ${DjMixStyle.shortLabel(djMixStyle)}"
                                            else -> "Buffering Deck B…"
                                        },
                                        color = when {
                                            !hasDeckB -> wp.muted
                                            manualDeckBFailed && !manualDeckBReady -> wp.danger
                                            manualDeckBReady || manualGliding -> accent
                                            else -> wp.muted
                                        },
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .iosGlassSurface(
                                                shape = RoundedCornerShape(10.dp),
                                                dark = dark,
                                                accentBorder = IosGlass.BlueIce.copy(alpha = 0.65f),
                                            )
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onOpenDjConsole()
                                            }
                                            .padding(horizontal = 9.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = "Pro DJ ↗",
                                            color = deckBTint,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    if (!hasDeckB) {
                                        Box(
                                            modifier = Modifier
                                                .iosGlassSurface(
                                                    shape = RoundedCornerShape(10.dp),
                                                    dark = dark,
                                                    accentBorder = accent.copy(alpha = 0.55f),
                                                )
                                                .clickable {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    onOpenAddSong()
                                                }
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                        ) {
                                            Text(
                                                text = "+ Add B",
                                                color = accent,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    } else {
                                        if (manualDeckBFailed && !manualDeckBReady) {
                                            Box(
                                                modifier = Modifier
                                                    .iosGlassSurface(
                                                        shape = RoundedCornerShape(10.dp),
                                                        dark = dark,
                                                        accentBorder = wp.danger.copy(alpha = 0.55f),
                                                    )
                                                    .clickable {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        onRetryManualDeckB()
                                                    }
                                                    .padding(horizontal = 9.dp, vertical = 6.dp),
                                            ) {
                                                Text(
                                                    text = "Retry B",
                                                    color = wp.danger,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                        }
                                        if (manualDeckBReady) {
                                            Box(
                                                modifier = Modifier
                                                    .size(30.dp)
                                                    .iosGlassSurface(RoundedCornerShape(9.dp), dark = dark)
                                                    .clickable {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        onRestartManualDeckB()
                                                    },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = "↺",
                                                    color = wp.ink,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .iosGlassSurface(
                                                    shape = RoundedCornerShape(10.dp),
                                                    dark = dark,
                                                    accentBorder = if (manualDeckBPlaying || manualCuePending) accent else null,
                                                )
                                                .clickable {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    onToggleManualDeckBCue()
                                                }
                                                .padding(horizontal = 9.dp, vertical = 6.dp),
                                        ) {
                                            Text(
                                                text = when {
                                                    manualDeckBPlaying -> "Pause B"
                                                    manualCuePending -> "Cue…"
                                                    else -> "Cue B"
                                                },
                                                color = if (manualDeckBPlaying || manualCuePending) accent else wp.ink,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                        val glideBg = if (manualGliding) IosGlass.Rose.copy(alpha = 0.20f) else accent
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(glideBg)
                                                .border(
                                                    width = if (manualGliding) 1.dp else 0.75.dp,
                                                    color = if (manualGliding) IosGlass.Rose else wp.line,
                                                    shape = RoundedCornerShape(10.dp),
                                                )
                                                .clickable {
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    if (manualGliding) {
                                                        onCancelManualMixGlide()
                                                    } else {
                                                        onStartManualMixAutoGlide(glideSec)
                                                    }
                                                }
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                        ) {
                                            Text(
                                                text = if (manualGliding) stringResource(R.string.action_cancel) else "Glide",
                                                color = if (manualGliding) IosGlass.Rose else glideBg.onAccentInk(),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    val aBpmTag = if (deckBpms.first > 0) " · ${deckBpms.first} BPM" else ""
                                    Text(
                                        text = "DECK A · $deckAPct%$aBpmTag",
                                        color = accent.copy(alpha = 0.92f),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.5.sp,
                                    )
                                    Text(
                                        text = manualMixCurrentTitle.ifBlank { "No track loaded" },
                                        color = wp.ink,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = formatMixClock(deckATime.first, deckATime.second),
                                        color = wp.muted,
                                        fontSize = 10.sp,
                                        style = TextStyle(fontFeatureSettings = "tnum"),
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.End,
                                ) {
                                    val bBpmTag = if (hasDeckB && deckBpms.second > 0) "${deckBpms.second} BPM · " else ""
                                    Text(
                                        text = "$bBpmTag$deckBPct% · DECK B",
                                        color = if (hasDeckB) IosGlass.BlueIce else wp.muted,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.5.sp,
                                    )
                                    Text(
                                        text = if (hasDeckB) manualMixNextTitle else "Queue empty",
                                        color = if (hasDeckB) wp.ink else wp.muted,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (hasDeckB) formatMixClock(deckBTime.first, deckBTime.second) else "--:-- / --:--",
                                        color = wp.muted,
                                        fontSize = 10.sp,
                                        style = TextStyle(fontFeatureSettings = "tnum"),
                                    )
                                }
                            }

                            // Slim iOS-style per-deck scrub bars: tap/drag anywhere on Deck A or Deck B
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val aDur = deckATime.second.coerceAtLeast(1L)
                                val aFrac = if (draggingDeckA) dragDeckAFrac else (deckATime.first.toFloat() / aDur.toFloat()).coerceIn(0f, 1f)
                                SlimDjSlider(
                                    value = aFrac,
                                    enabled = deckATime.second > 0L,
                                    activeColor = accent,
                                    inactiveColor = if (dark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.12f),
                                    thumbColor = if (dark) Color.White else accent,
                                    thumbBorderColor = accent,
                                    trackHeight = 5.dp,
                                    thumbSize = 14.dp,
                                    modifier = Modifier.weight(1f),
                                    onValueChange = { f ->
                                        draggingDeckA = true
                                        dragDeckAFrac = f
                                    },
                                    onValueChangeFinished = {
                                        if (deckATime.second > 0L) {
                                            onSeekDeckA((dragDeckAFrac * deckATime.second).toLong())
                                        }
                                        draggingDeckA = false
                                    },
                                )
                                val bDur = deckBTime.second.coerceAtLeast(1L)
                                val bFrac = if (!hasDeckB) 0f else if (draggingDeckB) dragDeckBFrac else (deckBTime.first.toFloat() / bDur.toFloat()).coerceIn(0f, 1f)
                                SlimDjSlider(
                                    value = bFrac,
                                    enabled = hasDeckB && manualDeckBReady && deckBTime.second > 0L,
                                    activeColor = deckBTint,
                                    inactiveColor = if (dark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.12f),
                                    thumbColor = if (dark) Color.White else deckBTint,
                                    thumbBorderColor = deckBTint,
                                    trackHeight = 5.dp,
                                    thumbSize = 14.dp,
                                    modifier = Modifier.weight(1f),
                                    onValueChange = { f ->
                                        draggingDeckB = true
                                        dragDeckBFrac = f
                                    },
                                    onValueChangeFinished = {
                                        if (deckBTime.second > 0L) {
                                            onSeekDeckB((dragDeckBFrac * deckBTime.second).toLong(), false)
                                        }
                                        draggingDeckB = false
                                    },
                                )
                            }

                            // Collapsible Tap-to-Jump Subtitles panel (YouTube captions + LRCLIB synced lyrics fallback)
                            val activeSubSource = if (effectiveSubDeck == 0) deckACuesSource else deckBCuesSource
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (dark) Color.White.copy(alpha = 0.06f) else wp.field)
                                    .border(1.dp, wp.line.copy(alpha = 0.55f), RoundedCornerShape(14.dp)),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            showSubtitlesPanel = !showSubtitlesPanel
                                        }
                                        .padding(horizontal = 11.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = if (showSubtitlesPanel && activeSubSource.isNotEmpty()) {
                                            "Subtitles · $activeSubSource · Tap to jump"
                                        } else {
                                            "Subtitles · Tap line to jump & cue"
                                        },
                                        color = wp.ink,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = if (showSubtitlesPanel) "Hide ▴" else "Show ▾",
                                        color = deckBTint,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                AnimatedVisibility(
                                    visible = showSubtitlesPanel,
                                    enter = expandVertically(tween(180)) + fadeIn(tween(160)),
                                    exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            listOf(0 to "Deck A Subtitles", 1 to "Deck B Subtitles").forEach { (idx, lbl) ->
                                                val tabEnabled = idx == 0 || hasDeckB
                                                val sel = effectiveSubDeck == idx
                                                val tint = if (idx == 0) accent else deckBTint
                                                Box(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .clip(RoundedCornerShape(9.dp))
                                                        .background(
                                                            if (sel) tint.copy(alpha = if (dark) 0.22f else 0.14f)
                                                            else if (dark) Color.White.copy(alpha = 0.04f) else Color.White.copy(alpha = 0.55f),
                                                        )
                                                        .border(
                                                            1.dp,
                                                            if (sel) tint.copy(alpha = 0.7f) else wp.line.copy(alpha = 0.55f),
                                                            RoundedCornerShape(9.dp),
                                                        )
                                                        .clickable(enabled = tabEnabled) {
                                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            activeSubDeck = idx
                                                        }
                                                        .padding(vertical = 6.dp),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(
                                                        text = lbl,
                                                        color = when {
                                                            sel -> tint
                                                            !tabEnabled -> wp.muted.copy(alpha = 0.55f)
                                                            else -> wp.ink.copy(alpha = 0.72f)
                                                        },
                                                        fontSize = 10.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                    )
                                                }
                                            }
                                        }

                                        val cues = if (effectiveSubDeck == 0) deckACues else deckBCues
                                        val isLoadingCues = if (effectiveSubDeck == 0) deckACuesLoading else deckBCuesLoading
                                        val deckTimePair = if (effectiveSubDeck == 0) deckATime else deckBTime
                                        val tint = if (effectiveSubDeck == 0) accent else deckBTint
                                        val trackKey = if (effectiveSubDeck == 0) {
                                            manualMixCurrentTitle
                                        } else {
                                            manualMixNextVideoId.ifBlank { manualMixNextTitle }
                                        }
                                        val deckWaiting = effectiveSubDeck == 1 && !manualDeckBReady

                                        SubtitleWaveformStage(
                                            trackKey = trackKey,
                                            posMs = deckTimePair.first,
                                            durationMs = deckTimePair.second,
                                            cues = cues,
                                            isLoadingCues = isLoadingCues,
                                            waitingMessage = if (deckWaiting) "Buffering Deck B track…" else null,
                                            tint = tint,
                                            dark = dark,
                                            onSeek = { targetMs ->
                                                if (effectiveSubDeck == 0) {
                                                    onSeekDeckA(targetMs)
                                                } else {
                                                    onSeekDeckB(targetMs, true)
                                                }
                                            },
                                        )
                                    }
                                }
                            }

                            // Slim iOS-style Crossfader (Deck A accent | Deck B ice blue); disabled when Deck B empty or Auto-Glide drives
                            SlimDjSlider(
                                value = if (hasDeckB) manualMixPos.coerceIn(0f, 1f) else 0f,
                                enabled = hasDeckB && !manualGliding,
                                activeColor = accent,
                                inactiveColor = deckBTint.copy(alpha = if (dark) 0.42f else 0.34f),
                                thumbColor = if (manualGliding) accent else if (dark) Color.White else Color.White,
                                thumbBorderColor = if (manualGliding) accent else accent.copy(alpha = 0.9f),
                                trackHeight = 6.dp,
                                thumbSize = 19.dp,
                                onValueChange = { onManualMixPosChange(it) },
                                onValueChangeFinished = { onManualMixPosFinished() },
                            )

                            // Quick inline DJ mix style selector
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                DjMixStyle.ALL.forEach { style ->
                                    val selected = DjMixStyle.coerce(djMixStyle) == style
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (selected) accent.copy(alpha = 0.2f) else wp.field)
                                            .border(
                                                width = 1.dp,
                                                color = if (selected) accent.copy(alpha = 0.85f) else wp.line.copy(alpha = 0.65f),
                                                shape = RoundedCornerShape(8.dp),
                                            )
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                onSelectDjMixStyle(style)
                                            }
                                            .padding(horizontal = 9.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            text = DjMixStyle.shortLabel(style),
                                            color = if (selected) accent else wp.muted,
                                            fontSize = 10.5.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Glide:",
                                        color = wp.muted,
                                        fontSize = 10.5.sp,
                                    )
                                    listOf(2.0, 4.0, 6.0, 8.0, 12.0).forEach { sec ->
                                        val selected = kotlin.math.abs(glideSec - sec) < 0.5
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (selected) accent.copy(alpha = 0.2f) else wp.field)
                                                .clickable {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    glideSec = sec
                                                }
                                                .padding(horizontal = 6.5.dp, vertical = 2.dp),
                                        ) {
                                            Text(
                                                text = "${sec.roundToInt()}s",
                                                color = if (selected) accent else wp.muted,
                                                fontSize = 10.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            )
                                        }
                                    }
                                }
                                AnimatedContent(
                                    targetState = hasDeckB && (manualMixActive || manualMixPos > 0.02f),
                                    label = "mixFooterAction",
                                ) { showActions ->
                                    if (showActions) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if (manualDeckBReady && manualMixPos > 0.05f && !manualGliding) {
                                                Box(
                                                    modifier = Modifier
                                                        .iosGlassSurface(
                                                            shape = RoundedCornerShape(8.dp),
                                                            dark = dark,
                                                            accentBorder = IosGlass.BlueIce.copy(alpha = 0.55f),
                                                        )
                                                        .clickable {
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            onForceDropManualMix()
                                                        }
                                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                                ) {
                                                    Text(
                                                        text = if (manualMixPos >= 0.85f) "Drop" else "Finish",
                                                        color = IosGlass.BlueIce,
                                                        fontSize = 10.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        maxLines = 1,
                                                    )
                                                }
                                            }
                                            Text(
                                                text = "Reset",
                                                color = IosGlass.Rose,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        onResetManualMix()
                                                    }
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    } else if (!hasDeckB) {
                                        Text(
                                            text = "Add next song",
                                            color = accent,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .clickable {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    onOpenAddSong()
                                                }
                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    } else {
                                        Text(
                                            text = "Release ≥90%",
                                            color = wp.muted,
                                            fontSize = 10.5.sp,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Primary Mic Button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (voiceEnabled) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (voiceMuted) wp.danger.copy(alpha = 0.2f) else accent.copy(alpha = 0.18f))
                                    .border(
                                        1.dp,
                                        if (voiceMuted) wp.danger else accent.copy(alpha = 0.55f),
                                        RoundedCornerShape(16.dp),
                                    )
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onToggleVoiceMute()
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (voiceMuted) "Unmute Mic" else "Mute Mic",
                                    color = if (voiceMuted) wp.danger else wp.ink,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(accent)
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onEnableOrRetryVoice()
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Start Voice",
                                    color = accent.onAccentInk(),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubtitleWaveformStage(
    trackKey: String,
    posMs: Long,
    durationMs: Long,
    cues: List<DjSubtitleCue>,
    isLoadingCues: Boolean,
    waitingMessage: String?,
    tint: Color,
    dark: Boolean,
    onSeek: (Long) -> Unit,
) {
    val wp = LocalWpColors.current
    val haptic = LocalHapticFeedback.current
    val safeDurMs = durationMs.coerceAtLeast(0L)
    val canScrub = safeDurMs > 0L

    val bars = remember(trackKey, safeDurMs) {
        val count = if (safeDurMs > 0L) {
            ((safeDurMs / 1000.0) * 1.1).toInt().coerceIn(80, 420)
        } else {
            96
        }
        val seed = (trackKey.hashCode() and 0x7FFFFFFF) % 997 + 17
        var state = seed * 9301 + 49297
        FloatArray(count) { i ->
            state = (state * 9301 + 49297) % 233280
            val rand = state / 233280f
            val p = i.toFloat() / count.toFloat()
            val env = sin(p * PI).toFloat() * 0.55f + 0.45f
            val section = 0.68f + 0.32f * sin(p * PI * 5.2 + seed).toFloat()
            val pulse = 0.45f + 0.55f * rand.toDouble().pow(0.75).toFloat()
            (env * section * pulse).coerceIn(0.14f, 0.96f)
        }
    }

    var dragging by remember(trackKey) { mutableStateOf(false) }
    var dragPosMs by remember(trackKey) { mutableStateOf(0L) }
    val displayPosMs = (if (dragging) dragPosMs else posMs).coerceIn(0L, safeDurMs.coerceAtLeast(0L))
    val activeCueIdx = cues.indexOfLast { displayPosMs >= it.startMs }
    val curOnSeek by rememberUpdatedState(onSeek)
    val curPosMs by rememberUpdatedState(posMs)

    val listState = rememberLazyListState()
    LaunchedEffect(activeCueIdx, cues.size, dragging) {
        if (!dragging && activeCueIdx >= 0 && cues.isNotEmpty()) {
            val targetIdx = (activeCueIdx - 1).coerceAtLeast(0)
            listState.animateScrollToItem(targetIdx)
        }
    }

    val stageBg = if (dark) Color.Black.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.62f)
    val pillBg = if (dark) Color(0xFF05070A) else Color(0xFF0F172A)
    val pillInk = Color.White
    val dimBar = if (dark) Color.White.copy(alpha = 0.22f) else Color(0xFF0F172A).copy(alpha = 0.18f)
    val brightBar = if (dark) Color.White.copy(alpha = 0.92f) else Color(0xFF0F172A).copy(alpha = 0.86f)
    val needleColor = if (dark) Color(0xFF05080C) else Color(0xFF0F172A)
    val needleHalo = if (dark) Color.White.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.72f)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 3-line Live Synced Subtitle Stage
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(stageBg)
                .border(1.dp, wp.line.copy(alpha = 0.50f), RoundedCornerShape(12.dp))
                .padding(horizontal = 11.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when {
                isLoadingCues -> {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(vertical = 4.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = tint,
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = "Loading synced lyrics…",
                            color = wp.muted,
                            fontSize = 10.5.sp,
                        )
                    }
                }
                cues.isEmpty() -> {
                    Text(
                        text = waitingMessage ?: "No synced lyrics found — drag waveform to scrub",
                        color = wp.muted,
                        fontSize = 10.5.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 3.dp),
                    )
                }
                else -> {
                    val prevText = if (activeCueIdx > 0) cues[activeCueIdx - 1].text else ""
                    val currText = if (activeCueIdx >= 0) cues[activeCueIdx].text else cues.first().text
                    val nextText = if (activeCueIdx in 0 until cues.lastIndex) {
                        cues[activeCueIdx + 1].text
                    } else if (activeCueIdx < 0 && cues.size > 1) {
                        cues[1].text
                    } else {
                        ""
                    }
                    if (prevText.isNotBlank()) {
                        Text(
                            text = prevText,
                            color = wp.muted.copy(alpha = 0.70f),
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(tint),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = currText,
                            color = wp.ink,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 16.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                    if (nextText.isNotBlank()) {
                        Text(
                            text = nextText,
                            color = wp.muted.copy(alpha = 0.70f),
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }

        // Poweramp-style Scrolling Vertical Waveform Scrubber
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(108.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    Brush.verticalGradient(
                        if (dark) {
                            listOf(
                                tint.copy(alpha = 0.14f),
                                Color.Black.copy(alpha = 0.28f),
                            )
                        } else {
                            listOf(
                                tint.copy(alpha = 0.10f),
                                Color.White.copy(alpha = 0.50f),
                            )
                        },
                    ),
                )
                .border(1.dp, wp.line.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                .pointerInput(canScrub, safeDurMs, bars.size) {
                    if (!canScrub) return@pointerInput
                    val stepPx = 6.8.dp.toPx()
                    val totalW = ((bars.size - 1).coerceAtLeast(1) * stepPx)
                    val msPerPx = safeDurMs.toFloat() / totalW
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragging = true
                            dragPosMs = curPosMs.coerceIn(0L, safeDurMs)
                        },
                        onDragEnd = {
                            val target = dragPosMs.coerceIn(0L, safeDurMs)
                            dragging = false
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            curOnSeek(target)
                        },
                        onDragCancel = {
                            dragging = false
                        },
                    ) { change, dragAmount ->
                        change.consume()
                        // Pull right -> rewind, pull left -> forward (Poweramp scrolling physics)
                        dragPosMs = (dragPosMs - (dragAmount * msPerPx).toLong()).coerceIn(0L, safeDurMs)
                    }
                },
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                val cx = w / 2f
                val midY = h * 0.47f
                val maxBarH = h * 0.68f
                val barW = 3.2.dp.toPx()
                val stepPx = 6.8.dp.toPx()
                val corner = CornerRadius(barW / 2f, barW / 2f)
                val totalW = ((bars.size - 1).coerceAtLeast(1) * stepPx)
                val frac = if (safeDurMs > 0L) (displayPosMs.toFloat() / safeDurMs.toFloat()).coerceIn(0f, 1f) else 0f
                val offsetX = cx - frac * totalW
                val edgeFadePx = 28.dp.toPx()

                for (i in bars.indices) {
                    val bx = offsetX + i * stepPx
                    if (bx < -stepPx || bx > w + stepPx) continue
                    val distEdge = minOf(bx, w - bx)
                    val edgeAlpha = (distEdge / edgeFadePx).coerceIn(0.18f, 1f)
                    val bh = (bars[i] * maxBarH).coerceAtLeast(6.dp.toPx())
                    val played = bx < cx
                    drawRoundRect(
                        color = (if (played) dimBar else brightBar).let { it.copy(alpha = it.alpha * edgeAlpha) },
                        topLeft = Offset(bx - barW / 2f, midY - bh / 2f),
                        size = Size(barW, bh),
                        cornerRadius = corner,
                    )
                }

                // Subtitle cue marker dots along the bottom edge
                if (safeDurMs > 0L && cues.isNotEmpty()) {
                    val dotY = h - 10.dp.toPx()
                    for (idx in cues.indices) {
                        val cf = (cues[idx].startMs.toFloat() / safeDurMs.toFloat()).coerceIn(0f, 1f)
                        val dx = cx + (cf - frac) * totalW
                        if (dx < 8.dp.toPx() || dx > w - 8.dp.toPx()) continue
                        val isCur = idx == activeCueIdx
                        drawCircle(
                            color = when {
                                isCur -> tint
                                dx < cx -> dimBar
                                else -> brightBar
                            },
                            radius = (if (isCur) 3.4.dp else 2.0.dp).toPx(),
                            center = Offset(dx, dotY),
                        )
                    }
                }

                // Fixed center vertical playhead needle
                val topPad = 7.dp.toPx()
                val bottomPad = 18.dp.toPx()
                val needleH = (h - topPad - bottomPad).coerceAtLeast(10f)
                drawRect(
                    color = needleHalo,
                    topLeft = Offset(cx - 1.5.dp.toPx(), topPad),
                    size = Size(3.dp.toPx(), needleH),
                )
                drawRect(
                    color = needleColor,
                    topLeft = Offset(cx - 0.85.dp.toPx(), topPad),
                    size = Size(1.7.dp.toPx(), needleH),
                )
            }

            if (dragging) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 5.dp)
                        .clip(CircleShape)
                        .background(pillBg)
                        .padding(horizontal = 9.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = formatMixClock(displayPosMs, safeDurMs).substringBefore(" /"),
                        color = tint,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
            }

            // Bottom-left current position pill (Poweramp style)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 6.dp, bottom = 5.dp)
                    .clip(CircleShape)
                    .background(pillBg)
                    .padding(horizontal = 8.dp, vertical = 2.5.dp),
            ) {
                Text(
                    text = formatMixClock(displayPosMs, safeDurMs).substringBefore(" /"),
                    color = pillInk,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }

            // Bottom-right duration pill
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 6.dp, bottom = 5.dp)
                    .clip(CircleShape)
                    .background(pillBg)
                    .padding(horizontal = 8.dp, vertical = 2.5.dp),
            ) {
                Text(
                    text = if (safeDurMs > 0L) formatMixClock(safeDurMs, safeDurMs).substringBefore(" /") else "--:--",
                    color = pillInk,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }

        // Auto-scrolling tappable cue list
        if (cues.isNotEmpty()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 136.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                itemsIndexed(
                    items = cues,
                    key = { i, c -> "${c.startMs}_$i" },
                ) { idx, cue ->
                    val isCurrent = idx == activeCueIdx
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (isCurrent) tint.copy(alpha = 0.2f)
                                else Color.Transparent,
                            )
                            .border(
                                width = if (isCurrent) 1.dp else 0.dp,
                                color = if (isCurrent) tint.copy(alpha = 0.55f) else Color.Transparent,
                                shape = RoundedCornerShape(8.dp),
                            )
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                curOnSeek(cue.startMs)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Text(
                            text = formatMixClock(cue.startMs, cue.startMs).substringBefore(" /"),
                            color = if (isCurrent) tint else wp.muted,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                        Text(
                            text = cue.text,
                            color = if (isCurrent) wp.ink else wp.ink.copy(alpha = 0.82f),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (isCurrent) "LIVE" else "Jump",
                            color = if (isCurrent) tint else wp.muted,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SlimDjSlider(
    value: Float,
    enabled: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    thumbColor: Color,
    thumbBorderColor: Color,
    trackHeight: Dp,
    thumbSize: Dp,
    modifier: Modifier = Modifier,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val curOnChange by rememberUpdatedState(onValueChange)
    val curOnFinish by rememberUpdatedState(onValueChangeFinished)
    val clamped = value.coerceIn(0f, 1f)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    curOnChange((offset.x / w).coerceIn(0f, 1f))
                    curOnFinish()
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        curOnChange((offset.x / w).coerceIn(0f, 1f))
                    },
                    onDragEnd = { curOnFinish() },
                    onDragCancel = { curOnFinish() },
                ) { change, _ ->
                    change.consume()
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    curOnChange((change.position.x / w).coerceIn(0f, 1f))
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val usableWidth = (maxWidth - thumbSize).coerceAtLeast(0.dp)
        // Inactive track
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .clip(CircleShape)
                .background(inactiveColor),
        )
        // Active fill
        Box(
            modifier = Modifier
                .width((usableWidth * clamped + thumbSize / 2).coerceIn(0.dp, maxWidth))
                .height(trackHeight)
                .clip(CircleShape)
                .background(activeColor),
        )
        // Slim circular iOS thumb
        Box(
            modifier = Modifier
                .padding(start = usableWidth * clamped)
                .size(thumbSize)
                .clip(CircleShape)
                .background(thumbColor)
                .border(1.5.dp, thumbBorderColor, CircleShape),
        )
    }
}

@Composable
private fun CrossfadeSettingsPanel(
    crossfadeMode: Int,
    crossfadeSeconds: Int,
    djMixStyle: Int,
    djBeatmatchEnabled: Boolean,
    djSmartSkipEnabled: Boolean,
    djBrakeEnabled: Boolean,
    accent: Color,
    dark: Boolean,
    onSelectMode: (Int) -> Unit,
    onChangeSeconds: (Int) -> Unit,
    onChangeSecondsFinished: () -> Unit,
    onSelectDjMixStyle: (Int) -> Unit,
    onToggleDjBeatmatch: (Boolean) -> Unit,
    onToggleDjSmartSkip: (Boolean) -> Unit,
    onToggleDjBrake: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val wp = LocalWpColors.current
    val haptic = LocalHapticFeedback.current
    val controlAccent = accent
    val clampedSec = CrossfadeMode.clampSeconds(crossfadeSeconds)
    val secLabel = if (clampedSec == 1) "1 Second" else "$clampedSec Seconds"
    val panelSwitchColors = SwitchDefaults.colors(
        checkedThumbColor = Color.White,
        checkedTrackColor = controlAccent,
        uncheckedThumbColor = wp.muted,
        uncheckedTrackColor = wp.line.copy(alpha = 0.72f),
        uncheckedBorderColor = wp.muted.copy(alpha = 0.45f),
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
    ) {
        // Apple Music-inspired header: circular back button + centered title
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 18.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(wp.field)
                    .border(1.dp, wp.line, CircleShape)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to Mixer",
                    tint = wp.ink,
                    modifier = Modifier.size(19.dp),
                )
            }
            Text(
                text = "Crossfade",
                color = wp.ink,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(wp.card)
                .border(1.dp, wp.line, RoundedCornerShape(22.dp)),
        ) {
            // 1. Automatic
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectMode(CrossfadeMode.AUTOMATIC) }
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Automatic",
                        color = wp.ink,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "Set crossfade length automatically based on what's playing",
                        color = wp.muted,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                }
                Spacer(Modifier.width(14.dp))
                CrossfadeRadioRing(
                    selected = crossfadeMode == CrossfadeMode.AUTOMATIC,
                    activeColor = controlAccent,
                    inactiveRingColor = wp.muted.copy(alpha = 0.45f),
                )
            }

            HorizontalDivider(
                color = wp.line.copy(alpha = 0.7f),
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            // 2. Manual + expandable 1s..15s slider
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectMode(CrossfadeMode.MANUAL) }
                    .padding(horizontal = 18.dp, vertical = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Manual",
                            color = wp.ink,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(3.dp))
                        AnimatedCounterText(
                            count = clampedSec,
                            suffix = if (clampedSec == 1) " Second" else " Seconds",
                            color = if (crossfadeMode == CrossfadeMode.MANUAL) controlAccent else wp.muted,
                            fontSize = 13.5.sp,
                            fontWeight = if (crossfadeMode == CrossfadeMode.MANUAL) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    CrossfadeRadioRing(
                        selected = crossfadeMode == CrossfadeMode.MANUAL,
                        activeColor = controlAccent,
                        inactiveRingColor = wp.muted.copy(alpha = 0.45f),
                    )
                }

                AnimatedVisibility(
                    visible = crossfadeMode == CrossfadeMode.MANUAL,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "1s",
                            color = wp.muted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                        Spacer(Modifier.width(10.dp))
                        Slider(
                            value = clampedSec.toFloat(),
                            onValueChange = { raw ->
                                val next = raw.roundToInt().coerceIn(1, CrossfadeMode.MAX_MANUAL_SECONDS)
                                if (next != clampedSec) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onChangeSeconds(next)
                                }
                            },
                            onValueChangeFinished = onChangeSecondsFinished,
                            valueRange = 1f..CrossfadeMode.MAX_MANUAL_SECONDS.toFloat(),
                            steps = CrossfadeMode.MAX_MANUAL_SECONDS - 2,
                            modifier = Modifier.weight(1f),
                            colors = SliderDefaults.colors(
                                thumbColor = controlAccent,
                                activeTrackColor = controlAccent,
                                inactiveTrackColor = wp.ink.copy(alpha = 0.16f),
                                activeTickColor = Color.Transparent,
                                inactiveTickColor = Color.Transparent,
                            ),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "${CrossfadeMode.MAX_MANUAL_SECONDS}s",
                            color = wp.muted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                }
            }

            HorizontalDivider(
                color = wp.line.copy(alpha = 0.7f),
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            // 3. Off
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectMode(CrossfadeMode.OFF) }
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Off",
                    color = wp.ink,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                CrossfadeRadioRing(
                    selected = crossfadeMode == CrossfadeMode.OFF,
                    activeColor = controlAccent,
                    inactiveRingColor = wp.muted.copy(alpha = 0.45f),
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = when (CrossfadeMode.coerce(crossfadeMode)) {
                CrossfadeMode.AUTOMATIC -> "Auto-blends YouTube & Spotify songs cleanly across both phones without cutting short clips or long videos."
                CrossfadeMode.MANUAL -> "Fades out the ending song while fading in the next song over $secLabel · synced across both phones."
                else -> "Songs will play back-to-back with no overlap · synced across both phones."
            },
            color = accent.copy(alpha = 0.90f),
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 6.dp),
        )

        Spacer(Modifier.height(18.dp))
        Text(
            text = "DJ Mix Style · Room-Synced",
            color = wp.ink,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DjMixStyle.ALL.forEach { style ->
                val selected = DjMixStyle.coerce(djMixStyle) == style
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (selected) controlAccent.copy(alpha = 0.2f)
                            else wp.card,
                        )
                        .border(
                            width = if (selected) 1.3.dp else 1.dp,
                            color = if (selected) controlAccent else wp.line,
                            shape = RoundedCornerShape(14.dp),
                        )
                        .clickable { onSelectDjMixStyle(style) }
                        .padding(horizontal = 13.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = DjMixStyle.label(style),
                        color = if (selected) wp.ink else wp.muted,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = DjMixStyle.description(djMixStyle),
            color = wp.muted,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 6.dp),
        )

        Spacer(Modifier.height(16.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(wp.card)
                .border(1.dp, wp.line, RoundedCornerShape(22.dp)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleDjSmartSkip(!djSmartSkipEnabled) }
                    .padding(horizontal = 18.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Smart Intro / Outro Skip",
                        color = wp.ink,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Auto-skips non-music intros, loud trailers/credits (SponsorBlock + lyrics tail + fade detection) & blends seamlessly",
                        color = wp.muted,
                        fontSize = 11.5.sp,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = djSmartSkipEnabled,
                    onCheckedChange = onToggleDjSmartSkip,
                    colors = panelSwitchColors,
                )
            }

            HorizontalDivider(
                color = wp.line.copy(alpha = 0.7f),
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleDjBeatmatch(!djBeatmatchEnabled) }
                    .padding(horizontal = 18.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto BPM Beatmatch",
                        color = wp.ink,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Matches incoming song tempo (±7%) · optional CPU",
                        color = wp.muted,
                        fontSize = 11.5.sp,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = djBeatmatchEnabled,
                    onCheckedChange = onToggleDjBeatmatch,
                    colors = panelSwitchColors,
                )
            }

            HorizontalDivider(
                color = wp.line.copy(alpha = 0.7f),
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleDjBrake(!djBrakeEnabled) }
                    .padding(horizontal = 18.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Tape-Stop Brake Effect",
                        color = wp.ink,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Turntable spin-down on Echo Cut transitions",
                        color = wp.muted,
                        fontSize = 11.5.sp,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = djBrakeEnabled,
                    onCheckedChange = onToggleDjBrake,
                    colors = panelSwitchColors,
                )
            }
        }
    }
}

@Composable
private fun CrossfadeRadioRing(
    selected: Boolean,
    activeColor: Color,
    inactiveRingColor: Color = Color.White.copy(alpha = 0.24f),
) {
    val ringColor by animateColorAsState(
        targetValue = if (selected) activeColor else inactiveRingColor,
        animationSpec = tween(180),
        label = "radioRingColor",
    )
    val dotScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.56f, stiffness = 520f),
        label = "radioDotScale",
    )
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .border(
                width = 2.dp,
                color = ringColor,
                shape = CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (dotScale > 0.01f) {
            Box(
                modifier = Modifier
                    .size(11.dp)
                    .graphicsLayer {
                        scaleX = dotScale
                        scaleY = dotScale
                        alpha = dotScale.coerceIn(0f, 1f)
                    }
                    .clip(CircleShape)
                    .background(activeColor),
            )
        }
    }
}

/**
 * Swipeable Material 3 Up Next Queue Bottom Sheet.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun QueueBottomSheet(
    currentVideoId: String,
    currentSongTitle: String,
    isSpotifyTrack: Boolean,
    playing: Boolean = true,
    crossfadeActive: Boolean = false,
    videoQueue: List<String>,
    videoTitles: Map<String, String>,
    spotifyVideoIds: Set<String>,
    relatedVideos: List<YoutubeResolver.RelatedVideo> = emptyList(),
    onPlayFromQueue: (String) -> Unit,
    onRemoveFromQueue: (String) -> Unit,
    onReorderQueue: (List<String>) -> Unit = {},
    onClearQueue: () -> Unit,
    onPlayRecommended: (YoutubeResolver.RelatedVideo) -> Unit = {},
    onQueueRecommended: (YoutubeResolver.RelatedVideo) -> Unit = {},
    onOpenAddSong: () -> Unit,
    onSmartSortQueue: () -> Unit = {},
    onAutoDjPlaylist: (String, (Result<String>) -> Unit) -> Unit = { _, _ -> },
    onDismiss: () -> Unit,
) {
    val wp = LocalWpColors.current
    val dark = wp.isDark
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetScope = rememberCoroutineScope()
    val accent = wp.accent
    var showAutoDjPanel by remember { mutableStateOf(false) }
    var autoDjInput by remember { mutableStateOf("") }
    var autoDjBusy by remember { mutableStateOf(false) }
    var autoDjStatus by remember { mutableStateOf("") }
    var autoDjError by remember { mutableStateOf(false) }

    fun dismissAnd(then: () -> Unit) {
        sheetScope.launch {
            runCatching { sheetState.hide() }
            onDismiss()
            then()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = if (dark) IosGlass.DarkSheet else IosGlass.LightSheet,
        contentColor = wp.ink,
        dragHandle = { BottomSheetDefaults.DragHandle(color = wp.muted.copy(alpha = 0.45f)) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 22.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.sheet_queue_title),
                        color = wp.ink,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (videoQueue.isEmpty()) {
                        Text(
                            text = "Queue is empty",
                            color = wp.muted,
                            fontSize = 12.sp,
                        )
                    } else {
                        AnimatedCounterText(
                            count = videoQueue.size,
                            suffix = if (videoQueue.size == 1) " song in synced queue" else " songs in synced queue",
                            color = wp.muted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                        )
                    }
                }
                if (videoQueue.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(wp.card)
                            .border(1.dp, wp.line, CircleShape)
                            .clickable(onClick = onClearQueue)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.action_clear),
                            color = wp.danger,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (showAutoDjPanel) accent.copy(alpha = 0.22f) else wp.card)
                        .border(1.dp, if (showAutoDjPanel) accent else wp.line, CircleShape)
                        .clickable { showAutoDjPanel = !showAutoDjPanel }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "Auto-DJ",
                        color = if (showAutoDjPanel) accent else wp.ink,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(accent)
                        .clickable { dismissAnd(onOpenAddSong) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "+ Add",
                        color = accent.onAccentInk(),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            AnimatedVisibility(
                visible = showAutoDjPanel,
                enter = expandVertically(tween(180)) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .iosGlassSurface(
                            shape = RoundedCornerShape(18.dp),
                            dark = dark,
                            accentBorder = accent.copy(alpha = 0.42f),
                        )
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "YouTube Playlist Auto-DJ",
                        color = wp.ink,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "Paste a YouTube playlist link or ID — orders songs by matching artist, mood (Party/Sad/Romantic/Lo-Fi/Desi) & live BPM.",
                        color = wp.muted,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        WaTextField(
                            value = autoDjInput,
                            onValueChange = {
                                autoDjInput = it
                                if (autoDjStatus.isNotEmpty()) autoDjStatus = ""
                            },
                            placeholder = "youtube.com/playlist?list=PL…",
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (autoDjBusy || autoDjInput.isBlank()) wp.field else accent)
                                .clickable(enabled = !autoDjBusy && autoDjInput.isNotBlank()) {
                                    autoDjBusy = true
                                    autoDjError = false
                                    autoDjStatus = "Matching playlist…"
                                    onAutoDjPlaylist(autoDjInput.trim()) { res ->
                                        autoDjBusy = false
                                        res.onSuccess { msg ->
                                            autoDjError = false
                                            autoDjStatus = msg
                                            autoDjInput = ""
                                        }.onFailure { err ->
                                            autoDjError = true
                                            autoDjStatus = err.message ?: "Could not load playlist"
                                        }
                                    }
                                }
                                .padding(horizontal = 11.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (autoDjBusy) "…" else "Match",
                                color = if (autoDjBusy || autoDjInput.isBlank()) wp.muted else accent.onAccentInk(),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    if (videoQueue.size >= 2) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(accent.copy(alpha = 0.16f))
                                .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                .clickable {
                                    onSmartSortQueue()
                                    autoDjError = false
                                    autoDjStatus = "Queue sorted by vibe & BPM flow!"
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "Smart-Sort Current Queue (${videoQueue.size})",
                                color = accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    if (autoDjStatus.isNotEmpty()) {
                        Text(
                            text = autoDjStatus,
                            color = if (autoDjError) wp.danger else accent,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            if (currentVideoId.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .iosGlassSurface(
                            RoundedCornerShape(18.dp),
                            dark = dark,
                            accentBorder = accent.copy(alpha = 0.45f),
                        )
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedEqualizerBars(
                            playing = playing,
                            color = accent,
                            barCount = 3,
                            maxHeight = 14.dp,
                            barWidth = 3.dp,
                            barSpacing = 2.5.dp,
                            crossfading = crossfadeActive,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        val isDriveNow = GoogleDriveManager.isDriveVideoKey(currentVideoId)
                        Text(
                            text = when {
                                isDriveNow -> "NOW PLAYING · GOOGLE DRIVE"
                                isSpotifyTrack -> "NOW PLAYING · SPOTIFY MATCH"
                                else -> "NOW PLAYING · YOUTUBE"
                            },
                            color = accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = currentSongTitle.ifBlank { currentVideoId },
                            color = wp.ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            val listState = rememberLazyListState()
            val haptic = LocalHapticFeedback.current
            val density = LocalDensity.current
            // Unique entry id per queue position so duplicate videoIds in queue never crash LazyColumn keys
            data class QueueRowEntry(val uid: String, val vid: String)
            val localEntries = remember { mutableStateListOf<QueueRowEntry>() }
            var draggingUid by remember { mutableStateOf<String?>(null) }
            val dragDeltaAnim = remember { Animatable(0f) }
            var didReorderInDrag by remember { mutableStateOf(false) }

            // Keep local entries synced with Firestore queue whenever no drag/release animation is active
            LaunchedEffect(videoQueue, draggingUid) {
                if (draggingUid == null) {
                    if (localEntries.map { it.vid } != videoQueue) {
                        val counts = HashMap<String, Int>()
                        localEntries.clear()
                        videoQueue.forEach { vid ->
                            val occ = counts[vid] ?: 0
                            counts[vid] = occ + 1
                            localEntries.add(QueueRowEntry("${vid}#$occ", vid))
                        }
                    }
                }
            }

            fun trySwapDraggedItem(activeUid: String) {
                val visibleQueueItems = listState.layoutInfo.visibleItemsInfo.filter {
                    (it.key as? String)?.startsWith("q_") == true
                }
                val draggedInfo = visibleQueueItems.firstOrNull { it.key == "q_$activeUid" } ?: return
                val currentIdx = localEntries.indexOfFirst { it.uid == activeUid }
                if (currentIdx < 0) return
                val draggedCenter = draggedInfo.offset + draggedInfo.size / 2f + dragDeltaAnim.value
                val targetInfo = visibleQueueItems.firstOrNull { other ->
                    other.key != draggedInfo.key &&
                        draggedCenter in other.offset.toFloat()..(other.offset + other.size).toFloat()
                } ?: return
                val targetUid = (targetInfo.key as? String)?.removePrefix("q_") ?: return
                val targetIdx = localEntries.indexOfFirst { it.uid == targetUid }
                if (targetIdx < 0 || targetIdx == currentIdx) return

                val firstIdx = listState.firstVisibleItemIndex
                val firstOffset = listState.firstVisibleItemScrollOffset
                val itemStep = (targetInfo.offset - draggedInfo.offset).toFloat()
                val moved = localEntries.removeAt(currentIdx)
                localEntries.add(targetIdx, moved)
                sheetScope.launch {
                    dragDeltaAnim.snapTo(dragDeltaAnim.value - itemStep)
                }
                didReorderInDrag = true
                if (currentIdx == 0 || targetIdx == 0) {
                    listState.requestScrollToItem(firstIdx, firstOffset)
                }
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }

            // Smooth auto-scroll while dragging near the top or bottom edge of the queue list
            LaunchedEffect(draggingUid) {
                val activeUid = draggingUid ?: return@LaunchedEffect
                val edgeThresholdPx = with(density) { 52.dp.toPx() }
                while (draggingUid == activeUid) {
                    val info = listState.layoutInfo
                    val draggedInfo = info.visibleItemsInfo.firstOrNull { it.key == "q_$activeUid" }
                    if (draggedInfo != null) {
                        val visualTop = draggedInfo.offset + dragDeltaAnim.value
                        val visualBottom = visualTop + draggedInfo.size
                        val scrollStep = when {
                            visualTop < info.viewportStartOffset + edgeThresholdPx -> {
                                val ratio = ((info.viewportStartOffset + edgeThresholdPx - visualTop) / edgeThresholdPx)
                                    .coerceIn(0f, 1.35f)
                                -14f * ratio
                            }
                            visualBottom > info.viewportEndOffset - edgeThresholdPx -> {
                                val ratio = ((visualBottom - (info.viewportEndOffset - edgeThresholdPx)) / edgeThresholdPx)
                                    .coerceIn(0f, 1.35f)
                                14f * ratio
                            }
                            else -> 0f
                        }
                        if (abs(scrollStep) > 0.5f) {
                            val consumed = listState.scrollBy(scrollStep)
                            if (abs(consumed) > 0.25f) {
                                dragDeltaAnim.snapTo(dragDeltaAnim.value + consumed)
                                trySwapDraggedItem(activeUid)
                            }
                        }
                    }
                    delay(16L)
                }
            }

            val recommendedToShow = remember(relatedVideos, videoQueue, currentVideoId) {
                relatedVideos.filter { it.videoId != currentVideoId && it.videoId !in videoQueue }
            }

            LazyColumn(
                state = listState,
                userScrollEnabled = draggingUid == null,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Invisible anchor so swapping index 0 doesn't confuse LazyColumn scroll pinning
                item(key = "queue_top_anchor") {
                    Spacer(Modifier.height(0.dp))
                }
                if (localEntries.isEmpty()) {
                    item(key = "empty_queue_card") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(wp.card)
                                .border(1.dp, wp.line, RoundedCornerShape(18.dp))
                                .padding(vertical = 18.dp, horizontal = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "No songs queued yet",
                                color = wp.ink,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = "Add songs or pick from Recommended below.",
                                color = wp.muted,
                                fontSize = 11.5.sp,
                            )
                        }
                    }
                } else {
                    itemsIndexed(
                        items = localEntries,
                        key = { _, entry -> "q_${entry.uid}" },
                    ) { index, entry ->
                        val vid = entry.vid
                        val uid = entry.uid
                        val isDragging = draggingUid == uid
                        val title = videoTitles[vid]?.takeIf { it.isNotBlank() }
                            ?: GoogleDriveManager.getCachedTitle(vid)
                            ?: vid
                        val fromSp = vid in spotifyVideoIds
                        val fromDrive = GoogleDriveManager.isDriveVideoKey(vid)
                        val rowScale by animateFloatAsState(
                            targetValue = if (isDragging) 1.025f else 1f,
                            animationSpec = spring(stiffness = Spring.StiffnessMedium),
                            label = "queueDragScale",
                        )
                        val rowModifier = if (isDragging) {
                            Modifier
                                .zIndex(10f)
                                .graphicsLayer {
                                    translationY = dragDeltaAnim.value
                                    scaleX = rowScale
                                    scaleY = rowScale
                                    shadowElevation = 14f
                                    shape = RoundedCornerShape(16.dp)
                                    clip = false
                                }
                        } else {
                            Modifier
                                .zIndex(0f)
                                .animateItem(
                                    placementSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                )
                        }
                        SwipeToRemoveQueueRow(
                            key = uid,
                            enabled = draggingUid == null,
                            onRemove = { onRemoveFromQueue(vid) },
                            modifier = rowModifier,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .iosGlassSurface(
                                        RoundedCornerShape(16.dp),
                                        dark = dark,
                                        accentBorder = if (isDragging) accent.copy(alpha = 0.78f) else null,
                                        strong = isDragging,
                                    )
                                    .clickable(enabled = draggingUid == null) {
                                        dismissAnd { onPlayFromQueue(vid) }
                                    }
                                    .padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Dedicated vertical-only "=" handle that blocks horizontal swipe conflicts & springs cleanly on drop
                                Box(
                                    modifier = Modifier
                                        .size(width = 36.dp, height = 44.dp)
                                        .pointerInput(uid) {
                                            awaitEachGesture {
                                                val down = awaitFirstDown(requireUnconsumed = false)
                                                val dragStart = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ ->
                                                    change.consume()
                                                }
                                                if (dragStart != null) {
                                                    draggingUid = uid
                                                    didReorderInDrag = false
                                                    sheetScope.launch { dragDeltaAnim.snapTo(0f) }
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    val finished = try {
                                                        verticalDrag(dragStart.id) { change ->
                                                            if (draggingUid != uid) return@verticalDrag
                                                            val dy = change.position.y - change.previousPosition.y
                                                            change.consume()
                                                            sheetScope.launch {
                                                                dragDeltaAnim.snapTo(dragDeltaAnim.value + dy)
                                                                trySwapDraggedItem(uid)
                                                            }
                                                        }
                                                    } catch (_: Throwable) {
                                                        false
                                                    }
                                                    val _keepUsed = finished
                                                    if (draggingUid == uid) {
                                                        val shouldCommit = didReorderInDrag
                                                        val finalOrder = localEntries.map { it.vid }
                                                        if (shouldCommit) {
                                                            onReorderQueue(finalOrder)
                                                        }
                                                        didReorderInDrag = false
                                                        sheetScope.launch {
                                                            dragDeltaAnim.animateTo(
                                                                0f,
                                                                spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
                                                            )
                                                            if (draggingUid == uid) draggingUid = null
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val handleTint = if (isDragging) accent else wp.muted.copy(alpha = 0.78f)
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(width = 15.dp, height = 2.dp)
                                                .clip(CircleShape)
                                                .background(handleTint),
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(width = 15.dp, height = 2.dp)
                                                .clip(CircleShape)
                                                .background(handleTint),
                                        )
                                    }
                                }
                                val badgeBg = when {
                                    fromDrive -> if (dark) Color(0xFF4285F4) else Color(0xFF1A5FD6)
                                    fromSp -> Color(0xFF1DB954)
                                    else -> accent
                                }
                                val badgeTextColor = when {
                                    fromDrive -> if (dark) Color(0xFF84B8FF) else Color(0xFF1557C0)
                                    fromSp -> if (dark) Color(0xFF39D974) else Color(0xFF0E7A36)
                                    else -> accent
                                }
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(badgeBg.copy(alpha = 0.18f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${index + 1}",
                                        color = badgeTextColor,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        style = TextStyle(fontFeatureSettings = "tnum"),
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = title,
                                        color = wp.ink,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = when {
                                            fromDrive -> "Google Drive · Drag = to reorder"
                                            fromSp -> "Spotify · Drag = to reorder"
                                            else -> "YouTube · Drag = to reorder"
                                        },
                                        color = wp.muted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = draggingUid == null) { onRemoveFromQueue(vid) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Remove from queue",
                                        tint = wp.muted,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                if (recommendedToShow.isNotEmpty()) {
                    item(key = "recommended_header") {
                        Text(
                            text = "RECOMMENDED",
                            color = wp.muted,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp,
                            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                        )
                    }
                    items(
                        items = recommendedToShow,
                        key = { rec -> "rec_${rec.videoId}" },
                    ) { rec ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(wp.card)
                                .border(1.dp, wp.line.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
                                .clickable { dismissAnd { onPlayRecommended(rec) } }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(76.dp)
                                    .height(44.dp)
                                    .clip(RoundedCornerShape(9.dp)),
                            ) {
                                YoutubeThumbnailImage(
                                    videoId = rec.videoId,
                                    contentDescription = rec.title,
                                    modifier = Modifier.matchParentSize(),
                                )
                                if (rec.durationText.isNotBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(3.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color.Black.copy(alpha = 0.80f))
                                            .padding(horizontal = 4.dp, vertical = 1.dp),
                                    ) {
                                        Text(
                                            text = rec.durationText,
                                            color = Color.White,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            style = TextStyle(fontFeatureSettings = "tnum"),
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = rec.title,
                                    color = wp.ink,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 16.sp,
                                )
                                if (rec.author.isNotBlank()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = rec.author,
                                        color = wp.muted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(wp.field)
                                    .border(1.dp, accent.copy(alpha = 0.45f), CircleShape)
                                    .clickable { onQueueRecommended(rec) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = "Add to queue",
                                    tint = accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Unified Google-style "+ Add Song" Bottom Sheet:
 * Search YouTube & Spotify music instantly, paste any YouTube/Spotify track or playlist link,
 * tap curated Spotify charts, or jump directly to the full Browse tab.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UnifiedAddSongSheet(
    onPlayLink: (String) -> Unit,
    onQueueLink: (String) -> Unit,
    onPlaySearchResult: (MusicSearchResult) -> Unit,
    onQueueSearchResult: (MusicSearchResult) -> Unit,
    onPlayFeaturedPlaylist: (FeaturedSpotifyPlaylist) -> Unit,
    onOpenFullBrowse: () -> Unit,
    onOpenGoogleDrive: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val wp = LocalWpColors.current
    val dark = wp.isDark
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val accent = wp.accent

    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searchGen by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<List<MusicSearchResult>>(emptyList()) }
    var hasSearched by remember { mutableStateOf(false) }

    val detectedYt = remember(query) { parseYoutubeMessageLink(query) }
    val detectedSp = remember(query) { if (detectedYt == null) SpotifyResolver.parseSpotifyLink(query) else null }
    val detectedDrive = remember(query) {
        if (detectedYt == null && detectedSp == null) GoogleDriveManager.parseDriveLink(query) else null
    }
    val hasDetectedLink = detectedYt != null || detectedSp != null || detectedDrive != null

    fun dismissAnd(then: () -> Unit) {
        scope.launch {
            runCatching { sheetState.hide() }
            onDismiss()
            then()
        }
    }

    fun runSearch(raw: String) {
        val q = raw.trim()
        if (q.length < 2 ||
            parseYoutubeMessageLink(q) != null ||
            SpotifyResolver.parseSpotifyLink(q) != null ||
            GoogleDriveManager.parseDriveLink(q) != null
        ) {
            return
        }
        val myGen = ++searchGen
        scope.launch {
            searching = true
            hasSearched = true
            val found = withContext(Dispatchers.IO) {
                SpotifyResolver.searchMusicSongs(q, limit = 14)
            }
            if (myGen == searchGen) {
                if (query.trim() == q) {
                    results = found
                }
                searching = false
            }
        }
    }

    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            searchGen++
            results = emptyList()
            hasSearched = false
            searching = false
            return@LaunchedEffect
        }
        if (hasDetectedLink) {
            searchGen++
            searching = false
            return@LaunchedEffect
        }
        if (trimmed.length < 3) {
            searchGen++
            results = emptyList()
            hasSearched = false
            searching = false
            return@LaunchedEffect
        }
        delay(420L)
        runSearch(trimmed)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = if (dark) IosGlass.DarkSheet else IosGlass.LightSheet,
        contentColor = wp.ink,
        dragHandle = { BottomSheetDefaults.DragHandle(color = wp.muted.copy(alpha = 0.45f)) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.sheet_add_song_title),
                        color = wp.ink,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "YouTube, Spotify, or Google Drive media",
                        color = wp.muted,
                        fontSize = 12.sp,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(wp.card)
                        .border(1.dp, wp.line, CircleShape)
                        .clickable { dismissAnd(onOpenGoogleDrive) }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DriveTriangleLogo(size = 14.dp)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Drive",
                            color = wp.ink,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(wp.card)
                        .border(1.dp, wp.line, CircleShape)
                        .clickable { dismissAnd(onOpenFullBrowse) }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "Full Browse",
                        color = accent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            WaTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Search song or paste YouTube / Spotify / Drive link…",
                dark = dark,
                height = 50.dp,
                cornerRadius = 25.dp,
                leading = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(19.dp),
                    )
                },
                trailing = {
                    if (searching) {
                        CircularProgressIndicator(
                            color = accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                    } else if (query.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable { query = "" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Clear",
                                tint = wp.muted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        if (hasDetectedLink) {
                            dismissAnd { onPlayLink(query.trim()) }
                        } else {
                            runSearch(query)
                        }
                    },
                ),
            )

            if (hasDetectedLink) {
                val isSp = detectedSp != null
                val isDrive = detectedDrive != null
                val linkBadge = when {
                    isDrive -> "Google Drive Link Detected"
                    isSp -> "Spotify Link Detected"
                    else -> "YouTube Link Detected"
                }
                val linkColor = when {
                    isDrive -> Color(0xFF4285F4)
                    isSp -> Color(0xFF1DB954)
                    else -> Color(0xFFFF3B30)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(linkColor.copy(alpha = 0.14f))
                        .border(1.dp, linkColor.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(linkColor),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = linkBadge,
                            color = wp.ink,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(linkColor)
                                .clickable { dismissAnd { onPlayLink(query.trim()) } },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Play Now",
                                color = linkColor.onAccentInk(),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(wp.card)
                                .border(1.dp, wp.line, RoundedCornerShape(14.dp))
                                .clickable { dismissAnd { onQueueLink(query.trim()) } },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "+ Add to Queue",
                                color = wp.ink,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            if (results.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items = results, key = { it.videoId }) { song ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateItem()
                                .iosGlassSurface(RoundedCornerShape(16.dp), dark = dark)
                                .clickable { dismissAnd { onPlaySearchResult(song) } }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(accent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = "Play",
                                    tint = accent,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = song.title,
                                    color = wp.ink,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (song.subtitle.isNotBlank()) {
                                    Text(
                                        text = song.subtitle,
                                        color = wp.muted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(wp.card)
                                    .border(1.dp, accent.copy(alpha = 0.45f), CircleShape)
                                    .clickable {
                                        onQueueSearchResult(song)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = "Add to queue",
                                    tint = accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            } else if (searching && !hasDetectedLink) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    repeat(3) {
                        ShimmerLoadingRow(accent = accent, dark = dark)
                    }
                }
            } else if (hasSearched && !searching && !hasDetectedLink) {
                Text(
                    text = "No results found — try the Browse tab",
                    color = wp.muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else if (!hasDetectedLink) {
                Text(
                    text = "TRENDING SPOTIFY CHARTS",
                    color = wp.muted,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.9.sp,
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                ) {
                    items(items = SpotifyResolver.featuredPlaylists, key = { it.playlistId }) { chart ->
                        Column(
                            modifier = Modifier
                                .width(142.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(
                                    Brush.linearGradient(
                                        if (dark) listOf(Color(0xFF152920), Color(0xFF121C24))
                                        else listOf(Color(0xFFE4F6EC), Color(0xFFE9F0FA)),
                                    ),
                                )
                                .border(1.dp, Color(0xFF1DB954).copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                                .clickable { dismissAnd { onPlayFeaturedPlaylist(chart) } }
                                .padding(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF1DB954).copy(alpha = 0.22f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    tint = Color(0xFF1DB954),
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = chart.title,
                                color = wp.ink,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = chart.subtitle,
                                color = wp.muted,
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatMixClock(posMs: Long, durMs: Long): String {
    fun fmt(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return "$min:${sec.toString().padStart(2, '0')}"
    }
    return if (durMs > 0L) "${fmt(posMs)} / ${fmt(durMs)}" else fmt(posMs)
}

