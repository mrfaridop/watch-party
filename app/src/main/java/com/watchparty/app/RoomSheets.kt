package com.watchparty.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import com.watchparty.app.core.drive.GoogleDriveManager
import com.watchparty.app.feature.drive.DriveTriangleLogo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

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
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioMixerBottomSheet(
    palette: AmbientPalette,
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
    onToggleVoiceMute: () -> Unit,
    onEnableOrRetryVoice: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val haptic = LocalHapticFeedback.current
    val accent by animateColorAsState(palette.accent, tween(350), label = "mixerAccent")
    val friendLabel = remoteVoiceName.ifBlank { "Friend" }
    val isLive = voiceEnabled && voiceStatus == VoiceStatus.CONNECTED
    var showingCrossfade by remember { mutableStateOf(false) }

    // Pre-buffer Deck B when Audio sheet opens with a queued track ready
    LaunchedEffect(manualMixNextVideoId) {
        if (manualMixNextVideoId.length == 11) {
            onPrepareManualDeckB()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = IosGlass.DarkSheet,
        contentColor = Wa.DarkText,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Wa.DarkMuted.copy(alpha = 0.45f)) },
    ) {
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
                        text = "Audio",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = if (bluetoothHeadsetConnected) {
                            "Bluetooth earbuds connected"
                        } else {
                            "Music & voice balance"
                        },
                        color = if (bluetoothHeadsetConnected) Wa.Green else Wa.DarkMuted,
                        fontSize = 12.sp,
                    )
                }
                if (isLive) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.16f))
                            .border(1.dp, accent.copy(alpha = 0.45f), CircleShape)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                    }
                }
            }

            // Music Volume Card
            val musicPct = if (musicMuted) 0 else (musicVolume * 100f).roundToInt().coerceIn(0, 100)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(palette.container.copy(alpha = 0.52f))
                    .border(1.dp, palette.border.copy(alpha = 0.48f), RoundedCornerShape(22.dp))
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
                            color = Color.White,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Synced playback volume",
                            color = Wa.DarkMuted,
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
                        inactiveTrackColor = Color.White.copy(alpha = 0.14f),
                    ),
                )
            }

            // Friend Voice Volume Card
            val voicePct = (voiceGain * 100f).roundToInt().coerceIn(20, 200)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .iosGlassSurface(RoundedCornerShape(22.dp), dark = true)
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
                            .background(Wa.Green.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        MicVectorIcon(
                            color = Wa.Green,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "$friendLabel's Voice",
                            color = Color.White,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = when {
                                isLive && voicePingMs != null -> "India server · ${voicePingMs} ms ping"
                                isLive -> "India server · Connected"
                                else -> "Clear voice over music"
                            },
                            color = if (isLive && voicePingMs != null) Wa.Green else Wa.DarkMuted,
                            fontSize = 11.sp,
                        )
                    }
                    Text(
                        text = "$voicePct%",
                        color = Wa.Green,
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
                        thumbColor = Wa.Green,
                        activeTrackColor = Wa.Green,
                        inactiveTrackColor = Color.White.copy(alpha = 0.14f),
                    ),
                )
            }

            // Minimal Preferences Card (Auto-Duck + Crossfade only)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .iosGlassSurface(RoundedCornerShape(22.dp), dark = true),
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
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Lower music automatically while speaking",
                            color = Wa.DarkMuted,
                            fontSize = 11.5.sp,
                        )
                    }
                    Switch(
                        checked = autoDuckEnabled,
                        onCheckedChange = onToggleAutoDuck,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = accent,
                        ),
                    )
                }
                HorizontalDivider(color = Wa.DarkLine.copy(alpha = 0.6f))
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
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Balance quiet & loud videos automatically",
                            color = Wa.DarkMuted,
                            fontSize = 11.5.sp,
                        )
                    }
                    Switch(
                        checked = volumeNormalizationEnabled,
                        onCheckedChange = onToggleVolumeNormalization,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = accent,
                        ),
                    )
                }
                if (bluetoothHeadsetConnected) {
                    HorizontalDivider(color = Wa.DarkLine.copy(alpha = 0.6f))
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
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Use headset mic · Off keeps phone mic + HD stereo music",
                                color = Wa.DarkMuted,
                                fontSize = 11.5.sp,
                            )
                        }
                        Switch(
                            checked = bluetoothMicEnabled,
                            onCheckedChange = onToggleBluetoothMic,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = accent,
                            ),
                        )
                    }
                }
                HorizontalDivider(color = Wa.DarkLine.copy(alpha = 0.6f))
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
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Smoothly blend one song into the next",
                            color = Wa.DarkMuted,
                            fontSize = 11.5.sp,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (crossfadeMode != CrossfadeMode.OFF) accent.copy(alpha = 0.16f)
                                else Color.White.copy(alpha = 0.08f),
                            )
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = if (crossfadeMode != CrossfadeMode.OFF) {
                                "${CrossfadeMode.badgeLabel(crossfadeMode, crossfadeSeconds)} · ${DjMixStyle.shortLabel(djMixStyle)}"
                            } else {
                                "Off"
                            },
                            color = if (crossfadeMode != CrossfadeMode.OFF) accent else Wa.DarkMuted,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Open Crossfade",
                        tint = Wa.DarkMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Manual Mix Deck (Deck A <-> Deck B live crossfader + Cue B + Restart B + Auto-Glide + Drop B + Retry + BPM)
            if (manualMixNextVideoId.length == 11 && manualMixCurrentTitle.isNotBlank()) {
                val deckAPct = ((1f - manualMixPos) * 100f).roundToInt().coerceIn(0, 100)
                val deckBPct = (manualMixPos * 100f).roundToInt().coerceIn(0, 100)
                var glideSec by remember { mutableStateOf(crossfadeSeconds.toDouble().coerceIn(2.0, 12.0)) }
                var deckATime by remember { mutableStateOf(readDeckATimeMs()) }
                var deckBTime by remember { mutableStateOf(readDeckBTimeMs()) }
                var deckBpms by remember { mutableStateOf(readDeckBpms()) }

                LaunchedEffect(manualMixNextVideoId, manualDeckBReady, manualMixActive, djBeatmatchEnabled) {
                    while (true) {
                        deckATime = readDeckATimeMs()
                        deckBTime = readDeckBTimeMs()
                        deckBpms = readDeckBpms()
                        delay(250L)
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .iosGlassSurface(
                            shape = RoundedCornerShape(22.dp),
                            dark = true,
                            accentBorder = if (manualMixActive) accent.copy(alpha = 0.55f) else null,
                        )
                        .padding(horizontal = 15.dp, vertical = 13.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Manual Mix Deck",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = when {
                                    manualGliding -> "Gliding to Deck B…"
                                    manualDeckBFailed && !manualDeckBReady -> "Deck B load failed"
                                    manualCuePending -> "Buffering Cue B…"
                                    manualDeckBReady -> "Deck B ready · ${DjMixStyle.shortLabel(djMixStyle)}"
                                    else -> "Buffering Deck B…"
                                },
                                color = when {
                                    manualDeckBFailed && !manualDeckBReady -> Wa.Red
                                    manualDeckBReady || manualGliding -> accent
                                    else -> Wa.DarkMuted
                                },
                                fontSize = 11.5.sp,
                            )
                        }
                        if (manualDeckBFailed && !manualDeckBReady) {
                            Box(
                                modifier = Modifier
                                    .iosGlassSurface(
                                        shape = RoundedCornerShape(10.dp),
                                        dark = true,
                                        accentBorder = Wa.Red.copy(alpha = 0.55f),
                                    )
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onRetryManualDeckB()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = "Retry B",
                                    color = Wa.Red,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                        }
                        if (manualDeckBReady) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .iosGlassSurface(RoundedCornerShape(9.dp), dark = true)
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onRestartManualDeckB()
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "↺",
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                        }
                        Box(
                            modifier = Modifier
                                .iosGlassSurface(
                                    shape = RoundedCornerShape(10.dp),
                                    dark = true,
                                    accentBorder = if (manualDeckBPlaying || manualCuePending) accent else null,
                                )
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleManualDeckBCue()
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = when {
                                    manualDeckBPlaying -> "Pause B"
                                    manualCuePending -> "Cue…"
                                    else -> "Cue B"
                                },
                                color = if (manualDeckBPlaying || manualCuePending) accent else Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        val glideBg = if (manualGliding) IosGlass.Rose.copy(alpha = 0.20f) else accent
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(glideBg)
                                .border(
                                    width = if (manualGliding) 1.dp else 0.75.dp,
                                    color = if (manualGliding) IosGlass.Rose else Color(0x33FFFFFF),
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
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = if (manualGliding) "Cancel" else "Glide",
                                color = if (manualGliding) IosGlass.Rose else accent.onAccentInk(),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                            )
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
                                text = manualMixCurrentTitle,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = formatMixClock(deckATime.first, deckATime.second),
                                color = Wa.DarkMuted,
                                fontSize = 10.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.End,
                        ) {
                            val bBpmTag = if (deckBpms.second > 0) "${deckBpms.second} BPM · " else ""
                            Text(
                                text = "$bBpmTag$deckBPct% · DECK B",
                                color = IosGlass.BlueIce,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp,
                            )
                            Text(
                                text = manualMixNextTitle,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = formatMixClock(deckBTime.first, deckBTime.second),
                                color = Wa.DarkMuted,
                                fontSize = 10.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }
                    }

                    // Active track (left side = Deck A accent) | Inactive track (right side = Deck B blue)
                    Slider(
                        value = manualMixPos.coerceIn(0f, 1f),
                        onValueChange = { onManualMixPosChange(it) },
                        onValueChangeFinished = { onManualMixPosFinished() },
                        valueRange = 0f..1f,
                        colors = SliderDefaults.colors(
                            thumbColor = Color.White,
                            activeTrackColor = accent,
                            inactiveTrackColor = IosGlass.BlueIce.copy(alpha = 0.45f),
                        ),
                    )

                    // Quick inline DJ mix style selector so user can swap FX mid-mix without leaving sheet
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
                                    .background(if (selected) accent.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.06f))
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) accent.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.08f),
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
                                    color = if (selected) accent else Color(0xFFB5BCC4),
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
                                color = Wa.DarkMuted,
                                fontSize = 10.5.sp,
                            )
                            listOf(2.0, 4.0, 8.0, 12.0).forEach { sec ->
                                val selected = kotlin.math.abs(glideSec - sec) < 0.5
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(if (selected) accent.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.06f))
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            glideSec = sec
                                        }
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = "${sec.roundToInt()}s",
                                        color = if (selected) accent else Wa.DarkMuted,
                                        fontSize = 10.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                        if (manualMixActive || manualMixPos > 0.02f) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (manualDeckBReady && manualMixPos > 0.05f && !manualGliding) {
                                    Box(
                                        modifier = Modifier
                                            .iosGlassSurface(
                                                shape = RoundedCornerShape(8.dp),
                                                dark = true,
                                                accentBorder = IosGlass.BlueIce.copy(alpha = 0.55f),
                                            )
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                onForceDropManualMix()
                                            }
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                    ) {
                                        Text(
                                            text = if (manualMixPos >= 0.85f) "Drop Now" else "Finish Mix",
                                            color = IosGlass.BlueIce,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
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
                        } else {
                            Text(
                                text = "Release ≥90% to drop",
                                color = Wa.DarkMuted,
                                fontSize = 10.5.sp,
                            )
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
                            .background(if (voiceMuted) Wa.Red.copy(alpha = 0.2f) else accent.copy(alpha = 0.18f))
                            .border(
                                1.dp,
                                if (voiceMuted) Wa.Red else accent.copy(alpha = 0.55f),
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
                            color = if (voiceMuted) Color(0xFFFF8AA1) else Color.White,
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
                            color = Color(0xFF061A12),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }

    if (showingCrossfade) {
        val crossfadeSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showingCrossfade = false },
            sheetState = crossfadeSheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = IosGlass.DarkSheet,
            contentColor = Wa.DarkText,
            dragHandle = { BottomSheetDefaults.DragHandle(color = Wa.DarkMuted.copy(alpha = 0.45f)) },
        ) {
            CrossfadeSettingsPanel(
                crossfadeMode = crossfadeMode,
                crossfadeSeconds = crossfadeSeconds,
                djMixStyle = djMixStyle,
                djBeatmatchEnabled = djBeatmatchEnabled,
                djSmartSkipEnabled = djSmartSkipEnabled,
                djBrakeEnabled = djBrakeEnabled,
                accent = accent,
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
        }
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
    onSelectMode: (Int) -> Unit,
    onChangeSeconds: (Int) -> Unit,
    onChangeSecondsFinished: () -> Unit,
    onSelectDjMixStyle: (Int) -> Unit,
    onToggleDjBeatmatch: (Boolean) -> Unit,
    onToggleDjSmartSkip: (Boolean) -> Unit,
    onToggleDjBrake: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val controlAccent = accent
    val clampedSec = CrossfadeMode.clampSeconds(crossfadeSeconds)
    val secLabel = if (clampedSec == 1) "1 Second" else "$clampedSec Seconds"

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
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1A1E24))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to Mixer",
                    tint = Color.White,
                    modifier = Modifier.size(19.dp),
                )
            }
            Text(
                text = "Crossfade",
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Grouped dark card matching Apple Music Crossfade layout
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF171A1F))
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(22.dp)),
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
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "Set crossfade length automatically based on what's playing",
                        color = Color(0xFF8E959E),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                }
                Spacer(Modifier.width(14.dp))
                CrossfadeRadioRing(
                    selected = crossfadeMode == CrossfadeMode.AUTOMATIC,
                    activeColor = controlAccent,
                )
            }

            HorizontalDivider(
                color = Color.White.copy(alpha = 0.07f),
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
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(3.dp))
                        AnimatedCounterText(
                            count = clampedSec,
                            suffix = if (clampedSec == 1) " Second" else " Seconds",
                            color = if (crossfadeMode == CrossfadeMode.MANUAL) controlAccent else Color(0xFF8E959E),
                            fontSize = 13.5.sp,
                            fontWeight = if (crossfadeMode == CrossfadeMode.MANUAL) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    CrossfadeRadioRing(
                        selected = crossfadeMode == CrossfadeMode.MANUAL,
                        activeColor = controlAccent,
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
                            color = Color(0xFF8E959E),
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
                                inactiveTrackColor = Color.White.copy(alpha = 0.16f),
                                activeTickColor = Color.Transparent,
                                inactiveTickColor = Color.Transparent,
                            ),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "${CrossfadeMode.MAX_MANUAL_SECONDS}s",
                            color = Color(0xFF8E959E),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                }
            }

            HorizontalDivider(
                color = Color.White.copy(alpha = 0.07f),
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
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                CrossfadeRadioRing(
                    selected = crossfadeMode == CrossfadeMode.OFF,
                    activeColor = controlAccent,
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
            color = accent.copy(alpha = 0.85f),
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 6.dp),
        )

        Spacer(Modifier.height(18.dp))
        Text(
            text = "DJ Mix Style · Room-Synced",
            color = Color.White,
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
                            else Color(0xFF171A1F),
                        )
                        .border(
                            width = if (selected) 1.3.dp else 1.dp,
                            color = if (selected) controlAccent else Color.White.copy(alpha = 0.10f),
                            shape = RoundedCornerShape(14.dp),
                        )
                        .clickable { onSelectDjMixStyle(style) }
                        .padding(horizontal = 13.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = DjMixStyle.label(style),
                        color = if (selected) Color.White else Color(0xFFB5BCC4),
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
            color = Color(0xFF8E959E),
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(horizontal = 6.dp),
        )

        Spacer(Modifier.height(16.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF171A1F))
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(22.dp)),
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
                        color = Color.White,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Skips dead silence & starts on first energy hit",
                        color = Color(0xFF8E959E),
                        fontSize = 11.5.sp,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = djSmartSkipEnabled,
                    onCheckedChange = onToggleDjSmartSkip,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = controlAccent,
                    ),
                )
            }

            HorizontalDivider(
                color = Color.White.copy(alpha = 0.07f),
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
                        color = Color.White,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Matches incoming song tempo (±7%) · optional CPU",
                        color = Color(0xFF8E959E),
                        fontSize = 11.5.sp,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = djBeatmatchEnabled,
                    onCheckedChange = onToggleDjBeatmatch,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = controlAccent,
                    ),
                )
            }

            HorizontalDivider(
                color = Color.White.copy(alpha = 0.07f),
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
                        color = Color.White,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Turntable spin-down on Echo Cut transitions",
                        color = Color(0xFF8E959E),
                        fontSize = 11.5.sp,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = djBrakeEnabled,
                    onCheckedChange = onToggleDjBrake,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = controlAccent,
                    ),
                )
            }
        }
    }
}

@Composable
private fun CrossfadeRadioRing(
    selected: Boolean,
    activeColor: Color,
) {
    val ringColor by animateColorAsState(
        targetValue = if (selected) activeColor else Color.White.copy(alpha = 0.24f),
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
    palette: AmbientPalette,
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
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent by animateColorAsState(palette.accent, tween(350), label = "queueAccent")

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = IosGlass.DarkSheet,
        contentColor = Wa.DarkText,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Wa.DarkMuted.copy(alpha = 0.45f)) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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
                        text = "Up Next",
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (videoQueue.isEmpty()) {
                        Text(
                            text = "Queue is empty",
                            color = Wa.DarkMuted,
                            fontSize = 12.sp,
                        )
                    } else {
                        AnimatedCounterText(
                            count = videoQueue.size,
                            suffix = if (videoQueue.size == 1) " song in synced queue" else " songs in synced queue",
                            color = Wa.DarkMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                        )
                    }
                }
                if (videoQueue.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Wa.DarkCard)
                            .border(1.dp, Wa.DarkLine, CircleShape)
                            .clickable(onClick = onClearQueue)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = "Clear all",
                            color = Color(0xFFFF8AA1),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(accent)
                        .clickable {
                            onDismiss()
                            onOpenAddSong()
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "+ Add",
                        color = Color(0xFF061A12),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            if (currentVideoId.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .iosGlassSurface(
                            RoundedCornerShape(18.dp),
                            dark = true,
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
                            color = Color.White,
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
            val localQueue = remember { mutableStateListOf<String>() }
            var draggingVid by remember { mutableStateOf<String?>(null) }
            var dragDeltaY by remember { mutableFloatStateOf(0f) }
            var didReorderInDrag by remember { mutableStateOf(false) }

            // Keep local visual queue synced with Firestore queue whenever no drag is active
            LaunchedEffect(videoQueue, draggingVid) {
                if (draggingVid == null) {
                    if (localQueue.toList() != videoQueue) {
                        localQueue.clear()
                        localQueue.addAll(videoQueue)
                    }
                }
            }

            fun trySwapDraggedItem(activeVid: String) {
                val visibleQueueItems = listState.layoutInfo.visibleItemsInfo.filter {
                    (it.key as? String)?.startsWith("q_") == true
                }
                val draggedInfo = visibleQueueItems.firstOrNull { it.key == "q_$activeVid" } ?: return
                val currentIdx = localQueue.indexOf(activeVid)
                if (currentIdx < 0) return
                val draggedCenter = draggedInfo.offset + draggedInfo.size / 2f + dragDeltaY
                val targetInfo = visibleQueueItems.firstOrNull { other ->
                    other.key != draggedInfo.key &&
                        draggedCenter in other.offset.toFloat()..(other.offset + other.size).toFloat()
                } ?: return
                val targetVid = (targetInfo.key as? String)?.removePrefix("q_") ?: return
                val targetIdx = localQueue.indexOf(targetVid)
                if (targetIdx < 0 || targetIdx == currentIdx) return

                val firstIdx = listState.firstVisibleItemIndex
                val firstOffset = listState.firstVisibleItemScrollOffset
                val itemStep = (targetInfo.offset - draggedInfo.offset).toFloat()
                val moved = localQueue.removeAt(currentIdx)
                localQueue.add(targetIdx, moved)
                dragDeltaY -= itemStep
                didReorderInDrag = true
                if (currentIdx == 0 || targetIdx == 0) {
                    listState.requestScrollToItem(firstIdx, firstOffset)
                }
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }

            // Smooth auto-scroll while dragging near the top or bottom edge of the queue list
            LaunchedEffect(draggingVid) {
                val activeVid = draggingVid ?: return@LaunchedEffect
                val edgeThresholdPx = with(density) { 52.dp.toPx() }
                while (draggingVid == activeVid) {
                    val info = listState.layoutInfo
                    val draggedInfo = info.visibleItemsInfo.firstOrNull { it.key == "q_$activeVid" }
                    if (draggedInfo != null) {
                        val visualTop = draggedInfo.offset + dragDeltaY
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
                                dragDeltaY += consumed
                                trySwapDraggedItem(activeVid)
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
                userScrollEnabled = draggingVid == null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Invisible anchor so swapping index 0 doesn't confuse LazyColumn scroll pinning
                item(key = "queue_top_anchor") {
                    Spacer(Modifier.height(0.dp))
                }
                if (localQueue.isEmpty()) {
                    item(key = "empty_queue_card") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xFF141D24))
                                .border(1.dp, Wa.DarkLine, RoundedCornerShape(18.dp))
                                .padding(vertical = 18.dp, horizontal = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "No songs queued yet",
                                color = Wa.DarkText,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = "Add songs or pick from Recommended below.",
                                color = Wa.DarkMuted,
                                fontSize = 11.5.sp,
                            )
                        }
                    }
                } else {
                    itemsIndexed(
                        items = localQueue,
                        key = { _, vid -> "q_$vid" },
                    ) { index, vid ->
                        val isDragging = draggingVid == vid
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
                                    translationY = dragDeltaY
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
                            key = vid,
                            enabled = draggingVid == null,
                            onRemove = { onRemoveFromQueue(vid) },
                            modifier = rowModifier,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .iosGlassSurface(
                                        RoundedCornerShape(16.dp),
                                        dark = true,
                                        accentBorder = if (isDragging) accent.copy(alpha = 0.78f) else null,
                                        strong = isDragging,
                                    )
                                    .clickable(enabled = draggingVid == null) {
                                        onPlayFromQueue(vid)
                                        onDismiss()
                                    }
                                    .padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // YouTube-style two-bar "=" drag handle for reordering
                                Box(
                                    modifier = Modifier
                                        .size(width = 34.dp, height = 44.dp)
                                        .pointerInput(vid) {
                                            detectVerticalDragGestures(
                                                onDragStart = {
                                                    draggingVid = vid
                                                    dragDeltaY = 0f
                                                    didReorderInDrag = false
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                },
                                                onVerticalDrag = { change, dragAmount ->
                                                    if (draggingVid != vid) return@detectVerticalDragGestures
                                                    change.consume()
                                                    dragDeltaY += dragAmount
                                                    trySwapDraggedItem(vid)
                                                },
                                                onDragEnd = {
                                                    if (draggingVid == vid) {
                                                        val shouldCommit = didReorderInDrag
                                                        val finalOrder = localQueue.toList()
                                                        if (shouldCommit) {
                                                            onReorderQueue(finalOrder)
                                                        }
                                                        draggingVid = null
                                                        dragDeltaY = 0f
                                                        didReorderInDrag = false
                                                    }
                                                },
                                                onDragCancel = {
                                                    if (draggingVid == vid) {
                                                        val shouldCommit = didReorderInDrag
                                                        val finalOrder = localQueue.toList()
                                                        if (shouldCommit) {
                                                            onReorderQueue(finalOrder)
                                                        }
                                                        draggingVid = null
                                                        dragDeltaY = 0f
                                                        didReorderInDrag = false
                                                    }
                                                },
                                            )
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val handleTint = if (isDragging) accent else Wa.DarkMuted.copy(alpha = 0.78f)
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
                                val badgeColor = when {
                                    fromDrive -> Color(0xFF4285F4)
                                    fromSp -> Color(0xFF1DB954)
                                    else -> accent
                                }
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(badgeColor.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${index + 1}",
                                        color = badgeColor,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        style = TextStyle(fontFeatureSettings = "tnum"),
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = title,
                                        color = Wa.DarkText,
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
                                        color = Wa.DarkMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = draggingVid == null) { onRemoveFromQueue(vid) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Remove from queue",
                                        tint = Wa.DarkMuted,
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
                            color = Wa.DarkMuted,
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
                                .background(Color(0xFF131C23))
                                .border(1.dp, Wa.DarkLine.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                                .clickable {
                                    onPlayRecommended(rec)
                                    onDismiss()
                                }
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
                                    color = Wa.DarkText,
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
                                        color = Wa.DarkMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(Wa.DarkCard)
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
    palette: AmbientPalette,
    onPlayLink: (String) -> Unit,
    onQueueLink: (String) -> Unit,
    onPlaySearchResult: (MusicSearchResult) -> Unit,
    onQueueSearchResult: (MusicSearchResult) -> Unit,
    onPlayFeaturedPlaylist: (FeaturedSpotifyPlaylist) -> Unit,
    onOpenFullBrowse: () -> Unit,
    onOpenGoogleDrive: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val accent by animateColorAsState(palette.accent, tween(350), label = "addAccent")

    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<MusicSearchResult>>(emptyList()) }
    var hasSearched by remember { mutableStateOf(false) }

    val detectedYt = remember(query) { parseYoutubeMessageLink(query) }
    val detectedSp = remember(query) { if (detectedYt == null) SpotifyResolver.parseSpotifyLink(query) else null }
    val detectedDrive = remember(query) {
        if (detectedYt == null && detectedSp == null) GoogleDriveManager.parseDriveLink(query) else null
    }
    val hasDetectedLink = detectedYt != null || detectedSp != null || detectedDrive != null

    fun runSearch(raw: String) {
        val q = raw.trim()
        if (q.length < 2 ||
            parseYoutubeMessageLink(q) != null ||
            SpotifyResolver.parseSpotifyLink(q) != null ||
            GoogleDriveManager.parseDriveLink(q) != null
        ) {
            return
        }
        scope.launch {
            searching = true
            hasSearched = true
            val found = withContext(Dispatchers.IO) {
                SpotifyResolver.searchMusicSongs(q, limit = 14)
            }
            if (query.trim() == q) {
                results = found
            }
            searching = false
        }
    }

    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            results = emptyList()
            hasSearched = false
            searching = false
            return@LaunchedEffect
        }
        if (hasDetectedLink) {
            searching = false
            return@LaunchedEffect
        }
        if (trimmed.length >= 3) {
            delay(420L)
            runSearch(trimmed)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = IosGlass.DarkSheet,
        contentColor = Wa.DarkText,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Wa.DarkMuted.copy(alpha = 0.45f)) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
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
                        text = "Add Song or Video",
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "YouTube, Spotify, or Google Drive media",
                        color = Wa.DarkMuted,
                        fontSize = 12.sp,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Wa.DarkCard)
                        .border(1.dp, Wa.DarkLine, CircleShape)
                        .clickable {
                            onDismiss()
                            onOpenGoogleDrive()
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DriveTriangleLogo(size = 14.dp)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Drive",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Wa.DarkCard)
                        .border(1.dp, Wa.DarkLine, CircleShape)
                        .clickable {
                            onDismiss()
                            onOpenFullBrowse()
                        }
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
                dark = true,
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
                                .size(24.dp)
                                .clip(CircleShape)
                                .clickable { query = "" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Clear",
                                tint = Wa.DarkMuted,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        if (hasDetectedLink) {
                            onPlayLink(query.trim())
                            onDismiss()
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
                            color = Color.White,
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
                                .clickable {
                                    onPlayLink(query.trim())
                                    onDismiss()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Play Now",
                                color = if (isSp) Color(0xFF041D0D) else Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Wa.DarkCard)
                                .border(1.dp, Wa.DarkLine, RoundedCornerShape(14.dp))
                                .clickable {
                                    onQueueLink(query.trim())
                                    onDismiss()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "+ Add to Queue",
                                color = Color.White,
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
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items = results, key = { it.videoId }) { song ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .iosGlassSurface(RoundedCornerShape(16.dp), dark = true)
                                .clickable {
                                    onPlaySearchResult(song)
                                    onDismiss()
                                }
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
                                    color = Color.White,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (song.subtitle.isNotBlank()) {
                                    Text(
                                        text = song.subtitle,
                                        color = Wa.DarkMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(Wa.DarkCard)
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
                        ShimmerLoadingRow(accent = accent)
                    }
                }
            } else if (hasSearched && !searching && !hasDetectedLink) {
                Text(
                    text = "No results found — try the Browse tab",
                    color = Wa.DarkMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else if (!hasDetectedLink) {
                Text(
                    text = "TRENDING SPOTIFY CHARTS",
                    color = Wa.DarkMuted,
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
                                        listOf(Color(0xFF152920), Color(0xFF121C24)),
                                    ),
                                )
                                .border(1.dp, Color(0xFF1DB954).copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                                .clickable {
                                    onPlayFeaturedPlaylist(chart)
                                    onDismiss()
                                }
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
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = chart.subtitle,
                                color = Wa.DarkMuted,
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

