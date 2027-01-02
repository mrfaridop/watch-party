package com.watchparty.app.feature.dj

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.watchparty.app.DjMixStyle
import com.watchparty.app.ExoYoutubePlayer
import com.watchparty.app.RoomPlaybackController
import com.watchparty.app.core.dj.DjSubtitleCue
import com.watchparty.app.core.dj.DjSubtitleCueLoader
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private val ConsoleBg = Color(0xFF070A0F)
private val ConsoleCard = Color(0xFF0F141D)
private val ConsoleCardInner = Color(0xFF151C28)
private val ConsoleBorder = Color(0xFF232E40)
private val DeckAColor = Color(0xFF2EE59D)
private val DeckBColor = Color(0xFF38BDF8)
private val AlertRose = Color(0xFFFF5C7C)
private val WarnAmber = Color(0xFFFBBF24)
private val InkPrimary = Color(0xFFF5F8FC)
private val InkMuted = Color(0xFF8C9BB2)

/**
 * Dedicated full-screen dual-deck DJ Console wired directly into [DjAudioProcessor]
 * biquad EQ, resonant filter sweep, stereo Echo-Out, ambient Reverb, BPM tempo match,
 * beat loops, Hot Cue pads, vinyl nudge platters, live peak VU meters, real-time peak
 * waveform recording, and synced tap-to-jump subtitles.
 */
@Composable
fun DjConsoleOverlay(
    controller: RoomPlaybackController,
    currentVideoId: String,
    currentTitle: String,
    nextVideoId: String,
    nextTitle: String,
    onOpenAddSong: () -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler { onDismiss() }
    val haptic = LocalHapticFeedback.current
    val hasDeckB = nextVideoId.isNotBlank()

    var deckATime by remember { mutableStateOf(controller.readDeckATimeMs()) }
    var deckBTime by remember { mutableStateOf(controller.readDeckBTimeMs()) }
    var deckBpms by remember { mutableStateOf(controller.readDeckBpms()) }
    var deckAPlaying by remember { mutableStateOf(controller.isDeckAPlaying()) }
    var meterPair by remember { mutableStateOf(0f to 0f) }
    var deckACtrl by remember { mutableStateOf(controller.getDjDeckControls(0)) }
    var deckBCtrl by remember { mutableStateOf(controller.getDjDeckControls(1)) }
    var deckACaptionUrl by remember { mutableStateOf(controller.readDeckACaptionUrl()) }
    var deckBCaptionUrl by remember { mutableStateOf(controller.readDeckBCaptionUrl()) }
    var spinA by remember { mutableFloatStateOf(0f) }
    var spinB by remember { mutableFloatStateOf(0f) }
    var hotCuesVersion by remember { mutableIntStateOf(0) }
    var glideSec by remember(controller.crossfadeSeconds) {
        mutableStateOf(
            if (controller.crossfadeSeconds in 1..12) controller.crossfadeSeconds.toDouble() else 8.0,
        )
    }
    var showLyricsDrawer by remember { mutableStateOf(false) }
    var lyricsDeck by remember { mutableIntStateOf(0) }
    var deckACues by remember(currentTitle) { mutableStateOf<List<DjSubtitleCue>>(emptyList()) }
    var deckBCues by remember(nextVideoId) { mutableStateOf<List<DjSubtitleCue>>(emptyList()) }
    var deckALoadingCues by remember(currentTitle) { mutableStateOf(false) }
    var deckBLoadingCues by remember(nextVideoId) { mutableStateOf(false) }
    var showAutoDjDrawer by remember { mutableStateOf(false) }
    var autoDjInput by remember { mutableStateOf("") }
    var autoDjBusy by remember { mutableStateOf(false) }
    var autoDjStatus by remember { mutableStateOf("") }
    var autoDjError by remember { mutableStateOf(false) }
    val videoQueue by controller.vm.videoQueue.collectAsState()
    val videoTitles by controller.vm.videoTitles.collectAsState()

    // Pre-buffer Deck B immediately if available when Console opens
    LaunchedEffect(nextVideoId) {
        if (nextVideoId.isNotBlank()) {
            controller.prepareManualDeckB(nextVideoId)
        }
    }

    // Track-seeded waveform baseline overlaid with REAL captured live peaks as each track plays
    val waveA = remember(currentVideoId, currentTitle, deckATime.second) {
        buildWaveformBaseline(currentTitle.ifBlank { currentVideoId }, deckATime.second)
    }
    val realRecordedA = remember(currentVideoId, deckATime.second) {
        BooleanArray(waveA.size)
    }
    val waveB = remember(nextVideoId, nextTitle, deckBTime.second) {
        buildWaveformBaseline(nextVideoId.ifBlank { nextTitle }, deckBTime.second)
    }
    val realRecordedB = remember(nextVideoId, deckBTime.second) {
        BooleanArray(waveB.size)
    }

    // 20 Hz live engine telemetry loop (only runs while full-screen DJ Console is open)
    LaunchedEffect(controller, currentVideoId, nextVideoId) {
        var tick = 0
        while (true) {
            val tA = controller.readDeckATimeMs()
            val tB = if (hasDeckB) controller.readDeckBTimeMs() else (0L to 0L)
            val m = controller.readLiveMeters()
            val aPlay = controller.isDeckAPlaying()
            deckATime = tA
            deckBTime = tB
            meterPair = m
            deckAPlaying = aPlay
            deckACtrl = controller.getDjDeckControls(0)
            deckBCtrl = controller.getDjDeckControls(1)
            if (aPlay) spinA = (spinA + 4.8f * deckACtrl.tempo) % 360f
            if (controller.manualDeckBPlaying) spinB = (spinB + 4.8f * deckBCtrl.tempo) % 360f

            // Stamp real DSP peak energy into the live waveform array as audio plays
            if (aPlay && tA.second > 0L && m.first > 0.01f && waveA.isNotEmpty()) {
                val idx = ((tA.first.toFloat() / tA.second.toFloat()) * (waveA.size - 1))
                    .roundToInt().coerceIn(0, waveA.lastIndex)
                val peak = (m.first * 1.15f).coerceIn(0.10f, 0.98f)
                waveA[idx] = if (realRecordedA[idx]) maxOf(waveA[idx], peak) else peak
                realRecordedA[idx] = true
            }
            if (controller.manualDeckBPlaying && tB.second > 0L && m.second > 0.01f && waveB.isNotEmpty()) {
                val idx = ((tB.first.toFloat() / tB.second.toFloat()) * (waveB.size - 1))
                    .roundToInt().coerceIn(0, waveB.lastIndex)
                val peak = (m.second * 1.15f).coerceIn(0.10f, 0.98f)
                waveB[idx] = if (realRecordedB[idx]) maxOf(waveB[idx], peak) else peak
                realRecordedB[idx] = true
            }

            if (tick % 6 == 0) {
                val bpms = controller.readDeckBpms()
                deckBpms = bpms
                if (bpms.first > 0) controller.vm.recordDetectedBpm(currentVideoId, bpms.first)
                if (bpms.second > 0 && hasDeckB) controller.vm.recordDetectedBpm(nextVideoId, bpms.second)
                deckACaptionUrl = controller.readDeckACaptionUrl()
                deckBCaptionUrl = if (hasDeckB) controller.readDeckBCaptionUrl() else null
            }
            tick++
            delay(50L)
        }
    }

    // Load synced subtitles lazily for active track(s)
    LaunchedEffect(currentTitle, deckACaptionUrl, deckATime.second) {
        if (deckACues.isEmpty() && (currentTitle.isNotBlank() || !deckACaptionUrl.isNullOrBlank())) {
            deckALoadingCues = true
            val res = DjSubtitleCueLoader.fetchCuesWithFallback(
                captionUrl = deckACaptionUrl,
                trackTitle = currentTitle,
                trackDurationMs = deckATime.second,
            )
            deckACues = res.cues
            deckALoadingCues = false
        }
    }
    LaunchedEffect(nextVideoId, nextTitle, deckBCaptionUrl, showLyricsDrawer, lyricsDeck) {
        if (hasDeckB && showLyricsDrawer && lyricsDeck == 1 && deckBCues.isEmpty() &&
            (nextTitle.isNotBlank() || !deckBCaptionUrl.isNullOrBlank())
        ) {
            deckBLoadingCues = true
            val res = DjSubtitleCueLoader.fetchCuesWithFallback(
                captionUrl = deckBCaptionUrl,
                trackTitle = nextTitle,
                trackDurationMs = deckBTime.second,
            )
            deckBCues = res.cues
            deckBLoadingCues = false
        }
    }

    val hotCuesA = remember(currentVideoId, hotCuesVersion) { controller.getHotCues(currentVideoId) }
    val hotCuesB = remember(nextVideoId, hotCuesVersion) { controller.getHotCues(nextVideoId) }
    val deckAPct = if (hasDeckB) ((1f - controller.manualMixPos) * 100f).roundToInt().coerceIn(0, 100) else 100
    val deckBPct = if (hasDeckB) (controller.manualMixPos * 100f).roundToInt().coerceIn(0, 100) else 0

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color(0xFF0A141D),
                        ConsoleBg,
                        Color(0xFF05070B),
                    ),
                ),
            )
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "PRO DJ DECK",
                            color = InkPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 1.sp,
                        )
                        val bpmTxt = when {
                            deckBpms.first > 0 && deckBpms.second > 0 -> "${deckBpms.first} / ${deckBpms.second} BPM"
                            deckBpms.first > 0 -> "${deckBpms.first} BPM"
                            deckBpms.second > 0 -> "${deckBpms.second} BPM"
                            else -> "LIVE DSP"
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(DeckAColor.copy(alpha = 0.14f))
                                .border(1.dp, DeckAColor.copy(alpha = 0.45f), CircleShape)
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = bpmTxt,
                                color = DeckAColor,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }
                    }
                    Text(
                        text = if (hasDeckB) {
                            if (controller.manualDeckBReady) "Deck B ready · Live room sync" else "Buffering Deck B…"
                        } else {
                            "Deck B empty · Tap + Add B to mix"
                        },
                        color = if (controller.manualDeckBFailed && !controller.manualDeckBReady) AlertRose else InkMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                    )
                }

                if (hasDeckB && deckBpms.first > 0 && deckBpms.second > 0) {
                    CompactConsolePill(
                        label = "SYNC",
                        tint = DeckBColor,
                        filled = abs(deckBCtrl.tempo - (deckBpms.first.toFloat() / deckBpms.second.toFloat())) < 0.015f,
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        controller.matchDeckBBpmToA()
                        deckBCtrl = controller.getDjDeckControls(1)
                    }
                }
                CompactConsolePill(
                    label = "AUTO-DJ",
                    tint = DeckAColor,
                    filled = showAutoDjDrawer,
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    showAutoDjDrawer = !showAutoDjDrawer
                }
                CompactConsolePill(label = "RESET", tint = WarnAmber, filled = false) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    controller.resetDjDeckControls(-1)
                    deckACtrl = controller.getDjDeckControls(0)
                    deckBCtrl = controller.getDjDeckControls(1)
                }
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(ConsoleCardInner)
                        .border(1.dp, ConsoleBorder, CircleShape)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onDismiss()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close DJ Console",
                        tint = InkPrimary,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }

            // Scrollable Studio Surface (waveforms, platters, EQ, FX)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AnimatedVisibility(
                    visible = showAutoDjDrawer,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    val rankedQueue = remember(
                        videoQueue,
                        videoTitles,
                        currentVideoId,
                        currentTitle,
                        deckBpms.first,
                        showAutoDjDrawer,
                    ) {
                        if (showAutoDjDrawer) {
                            controller.vm.rankQueueByVibe(
                                anchorVideoId = currentVideoId,
                                anchorTitle = currentTitle,
                                anchorBpm = deckBpms.first,
                            )
                        } else {
                            emptyList()
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(ConsoleCard)
                            .border(1.dp, DeckAColor.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "YOUTUBE PLAYLIST AUTO-DJ",
                                color = DeckAColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 0.8.sp,
                            )
                            if (videoQueue.size >= 2) {
                                CompactConsolePill(label = "SMART SORT", tint = DeckBColor, filled = false) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    val count = controller.vm.smartSortQueueByVibe(
                                        anchorVideoId = currentVideoId,
                                        anchorTitle = currentTitle,
                                        anchorBpm = deckBpms.first,
                                    )
                                    autoDjError = false
                                    autoDjStatus = "Sorted $count songs by vibe & BPM flow"
                                }
                            }
                        }
                        CompactConsolePill(
                            label = if (controller.highlightMixEnabled) "HIGHLIGHT MIX ON" else "HIGHLIGHT MIX OFF",
                            tint = DeckAColor,
                            filled = controller.highlightMixEnabled,
                        ) {
                            controller.highlightMixEnabled = !controller.highlightMixEnabled
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(ConsoleCardInner)
                                    .border(1.dp, ConsoleBorder, RoundedCornerShape(9.dp))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                if (autoDjInput.isEmpty()) {
                                    Text(
                                        text = "Paste YouTube playlist link or ID…",
                                        color = InkMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                    )
                                }
                                BasicTextField(
                                    value = autoDjInput,
                                    onValueChange = {
                                        autoDjInput = it
                                        if (autoDjStatus.isNotEmpty()) autoDjStatus = ""
                                    },
                                    singleLine = true,
                                    textStyle = TextStyle(color = InkPrimary, fontSize = 11.sp),
                                    cursorBrush = SolidColor(DeckAColor),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            CompactConsolePill(
                                label = if (autoDjBusy) "…" else "MATCH",
                                tint = if (autoDjBusy || autoDjInput.isBlank()) InkMuted else DeckAColor,
                                filled = !autoDjBusy && autoDjInput.isNotBlank(),
                            ) {
                                if (autoDjBusy || autoDjInput.isBlank()) return@CompactConsolePill
                                autoDjBusy = true
                                autoDjError = false
                                autoDjStatus = "Loading & ranking playlist…"
                                controller.vm.loadAndAutoDjPlaylist(
                                    rawUrlOrId = autoDjInput.trim(),
                                    anchorTitle = currentTitle,
                                    anchorBpm = deckBpms.first,
                                    onPlayVideo = { vid -> controller.startLocalPlayback(vid) },
                                ) { res ->
                                    autoDjBusy = false
                                    res.onSuccess { msg ->
                                        autoDjError = false
                                        autoDjStatus = msg
                                        autoDjInput = ""
                                    }.onFailure { err ->
                                        autoDjError = true
                                        autoDjStatus = err.message ?: "Failed to load playlist"
                                    }
                                }
                            }
                        }
                        if (autoDjStatus.isNotEmpty()) {
                            Text(
                                text = autoDjStatus,
                                color = if (autoDjError) AlertRose else DeckAColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        if (rankedQueue.isNotEmpty()) {
                            Text(
                                text = "BEST MATCHES FOR DECK A (Tap #1 to load onto Deck B)",
                                color = InkMuted,
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp,
                            )
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 148.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                itemsIndexed(rankedQueue.take(15), key = { i, t -> "${t.videoId}_$i" }) { _, track ->
                                    val isTop = videoQueue.firstOrNull() == track.videoId
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (isTop) DeckBColor.copy(alpha = 0.16f) else ConsoleCardInner)
                                            .border(
                                                1.dp,
                                                if (isTop) DeckBColor.copy(alpha = 0.7f) else ConsoleBorder,
                                                RoundedCornerShape(8.dp),
                                            )
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = track.title,
                                                color = InkPrimary,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${track.reason} · ${track.scorePct}% match",
                                                color = if (track.scorePct >= 75) DeckAColor else InkMuted,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                style = TextStyle(fontFeatureSettings = "tnum"),
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (isTop) DeckBColor else DeckAColor.copy(alpha = 0.18f))
                                                .border(1.dp, if (isTop) DeckBColor else DeckAColor, RoundedCornerShape(6.dp))
                                                .clickable(enabled = !isTop) {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    controller.vm.addToQueue(track.videoId)
                                                    controller.prepareManualDeckB(track.videoId)
                                                }
                                                .padding(horizontal = 7.dp, vertical = 3.dp),
                                        ) {
                                            Text(
                                                text = if (isTop) "NEXT" else "#1",
                                                color = if (isTop) ConsoleBg else DeckAColor,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Black,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                // Stacked Deck A & Deck B Real-Peak Scrolling Waveforms
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(ConsoleCard)
                        .border(1.dp, ConsoleBorder, RoundedCornerShape(16.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DeckWaveformStrip(
                        label = "A",
                        title = currentTitle.ifBlank { "No Track Loaded" },
                        accent = DeckAColor,
                        posMs = deckATime.first,
                        durationMs = deckATime.second,
                        bars = waveA,
                        realMask = realRecordedA,
                        hotCues = hotCuesA,
                        loopStartMs = if (deckACtrl.loopBeats > 0) deckACtrl.loopStartMs else -1L,
                        loopEndMs = if (deckACtrl.loopBeats > 0) deckACtrl.loopEndMs else -1L,
                        enabled = deckATime.second > 0L,
                        onSeek = { ms -> controller.seekDeckA(ms) },
                    )
                    DeckWaveformStrip(
                        label = "B",
                        title = if (hasDeckB) nextTitle else "Queue empty — tap + Add B below",
                        accent = DeckBColor,
                        posMs = if (hasDeckB) deckBTime.first else 0L,
                        durationMs = if (hasDeckB) deckBTime.second else 0L,
                        bars = waveB,
                        realMask = realRecordedB,
                        hotCues = hotCuesB,
                        loopStartMs = if (deckBCtrl.loopBeats > 0) deckBCtrl.loopStartMs else -1L,
                        loopEndMs = if (deckBCtrl.loopBeats > 0) deckBCtrl.loopEndMs else -1L,
                        enabled = hasDeckB && controller.manualDeckBReady && deckBTime.second > 0L,
                        onSeek = { ms -> controller.seekDeckB(ms, nextVideoId, true) },
                    )

                    // Compact live subtitle strip (expandable full cue drawer)
                    val activeCueA = deckACues.indexOfLast { deckATime.first >= it.startMs }
                    val liveLine = when {
                        lyricsDeck == 1 && hasDeckB -> {
                            val idx = deckBCues.indexOfLast { deckBTime.first >= it.startMs }
                            if (idx >= 0) deckBCues[idx].text else if (deckBLoadingCues) "Loading Deck B lyrics…" else "Deck B lyrics"
                        }
                        activeCueA >= 0 -> deckACues[activeCueA].text
                        deckALoadingCues -> "Loading synced lyrics…"
                        else -> "Subtitles · Tap to browse & jump cues"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ConsoleCardInner)
                            .border(1.dp, ConsoleBorder, RoundedCornerShape(10.dp))
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                showLyricsDrawer = !showLyricsDrawer
                            }
                            .padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (lyricsDeck == 1 && hasDeckB) DeckBColor else DeckAColor),
                        )
                        Text(
                            text = liveLine,
                            color = InkPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (showLyricsDrawer) "Hide ▴" else "Lyrics ▾",
                            color = DeckBColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    AnimatedVisibility(
                        visible = showLyricsDrawer,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        ConsoleLyricsDrawer(
                            hasDeckB = hasDeckB,
                            activeDeck = if (!hasDeckB) 0 else lyricsDeck,
                            cues = if (lyricsDeck == 1 && hasDeckB) deckBCues else deckACues,
                            isLoading = if (lyricsDeck == 1 && hasDeckB) deckBLoadingCues else deckALoadingCues,
                            posMs = if (lyricsDeck == 1 && hasDeckB) deckBTime.first else deckATime.first,
                            onSelectDeck = { lyricsDeck = it },
                            onJump = { ms ->
                                if (lyricsDeck == 1 && hasDeckB) controller.seekDeckB(ms, nextVideoId, true)
                                else controller.seekDeckA(ms)
                            },
                        )
                    }
                }

                // Dual Vinyl Jog Platters + Transport + Hot Cues + Loops
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DeckPlatterCard(
                        deck = 0,
                        label = "DECK A",
                        accent = DeckAColor,
                        bpm = deckBpms.first,
                        playing = deckAPlaying,
                        spinDeg = spinA,
                        tempo = deckACtrl.tempo,
                        loopBeats = deckACtrl.loopBeats,
                        hotCues = hotCuesA,
                        enabled = deckATime.second > 0L,
                        primaryBtnLabel = if (deckAPlaying) "PAUSE" else "PLAY",
                        secondaryBtnLabel = "BRAKE",
                        modifier = Modifier.weight(1f),
                        onNudge = { dMs -> controller.nudgeDeckPosition(0, dMs) },
                        onPrimary = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            controller.togglePlay()
                        },
                        onSecondary = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            controller.triggerDjBrakeStop()
                        },
                        onHotCueTap = { slot ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val saved = hotCuesA.getOrElse(slot) { -1L }
                            if (saved >= 0L) {
                                controller.seekDeckA(saved)
                            } else {
                                controller.setHotCue(currentVideoId, slot, deckATime.first)
                                hotCuesVersion++
                            }
                        },
                        onHotCueLong = { slot ->
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            controller.clearHotCue(currentVideoId, slot)
                            hotCuesVersion++
                        },
                        onToggleLoop = { beats ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            controller.toggleDjDeckLoop(0, beats, deckBpms.first)
                            deckACtrl = controller.getDjDeckControls(0)
                        },
                    )
                    DeckPlatterCard(
                        deck = 1,
                        label = "DECK B",
                        accent = DeckBColor,
                        bpm = deckBpms.second,
                        playing = controller.manualDeckBPlaying,
                        spinDeg = spinB,
                        tempo = deckBCtrl.tempo,
                        loopBeats = deckBCtrl.loopBeats,
                        hotCues = hotCuesB,
                        enabled = hasDeckB && controller.manualDeckBReady,
                        primaryBtnLabel = when {
                            !hasDeckB -> "+ ADD B"
                            controller.manualDeckBFailed && !controller.manualDeckBReady -> "RETRY B"
                            controller.manualDeckBPlaying -> "PAUSE B"
                            controller.manualCuePending -> "CUE…"
                            else -> "CUE B"
                        },
                        secondaryBtnLabel = "↺ TOP",
                        modifier = Modifier.weight(1f),
                        onNudge = { dMs -> if (hasDeckB) controller.nudgeDeckPosition(1, dMs) },
                        onPrimary = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            when {
                                !hasDeckB -> onOpenAddSong()
                                controller.manualDeckBFailed && !controller.manualDeckBReady -> controller.retryManualDeckB(nextVideoId)
                                else -> controller.toggleManualDeckBCue(nextVideoId)
                            }
                        },
                        onSecondary = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (hasDeckB) controller.restartManualDeckB()
                        },
                        onHotCueTap = { slot ->
                            if (!hasDeckB) return@DeckPlatterCard
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val saved = hotCuesB.getOrElse(slot) { -1L }
                            if (saved >= 0L) {
                                controller.seekDeckB(saved, nextVideoId, true)
                            } else {
                                controller.setHotCue(nextVideoId, slot, deckBTime.first)
                                hotCuesVersion++
                            }
                        },
                        onHotCueLong = { slot ->
                            if (!hasDeckB) return@DeckPlatterCard
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            controller.clearHotCue(nextVideoId, slot)
                            hotCuesVersion++
                        },
                        onToggleLoop = { beats ->
                            if (!hasDeckB) return@DeckPlatterCard
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            controller.toggleDjDeckLoop(1, beats, deckBpms.second)
                            deckBCtrl = controller.getDjDeckControls(1)
                        },
                    )
                }

                // Pro Club Mixer: Deck A 3-Band EQ + Filter | Channel Faders + Live Real VU Meters | Deck B 3-Band EQ + Filter
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(ConsoleCard)
                        .border(1.dp, ConsoleBorder, RoundedCornerShape(16.dp))
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DeckEqColumn(
                        accent = DeckAColor,
                        ctrl = deckACtrl,
                        enabled = true,
                        modifier = Modifier.weight(1f),
                        onEq = { band, db ->
                            controller.setDjDeckEq(0, band, db)
                            deckACtrl = controller.getDjDeckControls(0)
                        },
                        onFilter = { f ->
                            controller.setDjDeckFilter(0, f)
                            deckACtrl = controller.getDjDeckControls(0)
                        },
                        onTempo = { t ->
                            controller.setDjDeckTempo(0, t)
                            deckACtrl = controller.getDjDeckControls(0)
                        },
                    )

                    // Dual Vertical Channel Faders + Real Live Peak VU Meters
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.width(88.dp),
                    ) {
                        Text(
                            text = "MIXER",
                            color = InkMuted,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 1.sp,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.height(142.dp),
                        ) {
                            VerticalFader(
                                value = deckACtrl.fader,
                                accent = DeckAColor,
                                enabled = true,
                                onChange = {
                                    controller.setDjDeckFader(0, it)
                                    deckACtrl = controller.getDjDeckControls(0)
                                },
                            )
                            LiveVuBar(level = meterPair.first, accent = DeckAColor)
                            LiveVuBar(level = meterPair.second, accent = DeckBColor)
                            VerticalFader(
                                value = deckBCtrl.fader,
                                accent = DeckBColor,
                                enabled = hasDeckB,
                                onChange = {
                                    controller.setDjDeckFader(1, it)
                                    deckBCtrl = controller.getDjDeckControls(1)
                                },
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "A ${(deckACtrl.fader * 100f).roundToInt()}%",
                                color = DeckAColor,
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.Bold,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                            Text(
                                text = "B ${(deckBCtrl.fader * 100f).roundToInt()}%",
                                color = DeckBColor,
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.Bold,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }
                    }

                    DeckEqColumn(
                        accent = DeckBColor,
                        ctrl = deckBCtrl,
                        enabled = hasDeckB,
                        modifier = Modifier.weight(1f),
                        onEq = { band, db ->
                            controller.setDjDeckEq(1, band, db)
                            deckBCtrl = controller.getDjDeckControls(1)
                        },
                        onFilter = { f ->
                            controller.setDjDeckFilter(1, f)
                            deckBCtrl = controller.getDjDeckControls(1)
                        },
                        onTempo = { t ->
                            controller.setDjDeckTempo(1, t)
                            deckBCtrl = controller.getDjDeckControls(1)
                        },
                    )
                }

                // Live Performance FX Pads (real Echo, Reverb, Bass Swap)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FxPad("ECHO A", DeckAColor, deckACtrl.echoOn, true, Modifier.weight(1f)) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        controller.toggleDjDeckEcho(0)
                        deckACtrl = controller.getDjDeckControls(0)
                    }
                    FxPad("REV A", DeckAColor, deckACtrl.reverbOn, true, Modifier.weight(1f)) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        controller.toggleDjDeckReverb(0)
                        deckACtrl = controller.getDjDeckControls(0)
                    }
                    FxPad(
                        label = "BASS SWAP",
                        accent = WarnAmber,
                        active = deckACtrl.lowDb <= -12f,
                        enabled = true,
                        modifier = Modifier.weight(1.35f),
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        controller.triggerDjBassSwap()
                        deckACtrl = controller.getDjDeckControls(0)
                        deckBCtrl = controller.getDjDeckControls(1)
                    }
                    FxPad("ECHO B", DeckBColor, deckBCtrl.echoOn, hasDeckB, Modifier.weight(1f)) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        controller.toggleDjDeckEcho(1)
                        deckBCtrl = controller.getDjDeckControls(1)
                    }
                    FxPad("REV B", DeckBColor, deckBCtrl.reverbOn, hasDeckB, Modifier.weight(1f)) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        controller.toggleDjDeckReverb(1)
                        deckBCtrl = controller.getDjDeckControls(1)
                    }
                }
                Spacer(Modifier.height(4.dp))
            }

            // Pinned Bottom Club Crossfader Dock
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0A0E15))
                    .border(1.dp, ConsoleBorder, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "DECK A · $deckAPct%",
                        color = DeckAColor,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Black,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                    Text(
                        text = if (controller.manualGliding) "GLIDING…" else DjMixStyle.shortLabel(controller.djMixStyle).uppercase(),
                        color = if (controller.manualGliding) WarnAmber else InkMuted,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp,
                    )
                    Text(
                        text = "$deckBPct% · DECK B",
                        color = DeckBColor,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Black,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }

                ConsoleHorizontalFader(
                    value = if (hasDeckB) controller.manualMixPos.coerceIn(0f, 1f) else 0f,
                    enabled = hasDeckB && !controller.manualGliding,
                    leftColor = DeckAColor,
                    rightColor = DeckBColor,
                    height = 36.dp,
                    trackHeight = 8.dp,
                    thumbWidth = 30.dp,
                    thumbHeight = 28.dp,
                    onValueChange = { pos -> controller.setManualMixPosition(pos, nextVideoId) },
                    onValueChangeFinished = { controller.finishManualMix(nextVideoId) },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        DjMixStyle.ALL.forEach { style ->
                            val sel = DjMixStyle.coerce(controller.djMixStyle) == style
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (sel) DeckAColor.copy(alpha = 0.2f) else ConsoleCardInner)
                                    .border(1.dp, if (sel) DeckAColor else ConsoleBorder, RoundedCornerShape(8.dp))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        controller.setDjMixStylePref(style)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = DjMixStyle.shortLabel(style),
                                    color = if (sel) DeckAColor else InkMuted,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    if (hasDeckB) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf(2.0, 4.0, 8.0, 12.0).forEach { sec ->
                                val sel = abs(glideSec - sec) < 0.5
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(if (sel) DeckBColor.copy(alpha = 0.22f) else ConsoleCardInner)
                                        .clickable { glideSec = sec }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = "${sec.roundToInt()}s",
                                        color = if (sel) DeckBColor else InkMuted,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                        if (controller.manualDeckBReady && controller.manualMixPos > 0.05f && !controller.manualGliding) {
                            CompactConsolePill(
                                label = if (controller.manualMixPos >= 0.85f) "DROP" else "FINISH",
                                tint = DeckBColor,
                                filled = true,
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                controller.forceDropManualMix(nextVideoId)
                            }
                        }
                        CompactConsolePill(
                            label = if (controller.manualGliding) "STOP" else "GLIDE",
                            tint = if (controller.manualGliding) AlertRose else DeckAColor,
                            filled = true,
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (controller.manualGliding) controller.cancelManualMixGlide()
                            else controller.startManualMixAutoGlide(nextVideoId, glideSec)
                        }
                    } else {
                        CompactConsolePill(label = "+ ADD B", tint = DeckBColor, filled = true) {
                            onOpenAddSong()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeckWaveformStrip(
    label: String,
    title: String,
    accent: Color,
    posMs: Long,
    durationMs: Long,
    bars: FloatArray,
    realMask: BooleanArray,
    hotCues: List<Long>,
    loopStartMs: Long,
    loopEndMs: Long,
    enabled: Boolean,
    onSeek: (Long) -> Unit,
) {
    val safeDur = durationMs.coerceAtLeast(0L)
    var dragging by remember(label, safeDur) { mutableStateOf(false) }
    var dragPosMs by remember(label, safeDur) { mutableLongStateOf(0L) }
    val curPos by rememberUpdatedState(posMs)
    val curOnSeek by rememberUpdatedState(onSeek)
    val displayPos = (if (dragging) dragPosMs else posMs).coerceIn(0L, safeDur.coerceAtLeast(0L))

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(accent.copy(alpha = 0.22f))
                    .border(1.dp, accent, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = accent, fontSize = 9.5.sp, fontWeight = FontWeight.Black)
            }
            Text(
                text = title,
                color = InkPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${fmtClock(displayPos)} / ${if (safeDur > 0L) fmtClock(safeDur) else "--:--"}",
                color = if (dragging) accent else InkMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(accent.copy(alpha = 0.11f), Color(0xFF06090F)),
                    ),
                )
                .border(1.dp, ConsoleBorder, RoundedCornerShape(10.dp))
                .pointerInput(enabled, safeDur, bars.size) {
                    if (!enabled || safeDur <= 0L) return@pointerInput
                    val stepPx = 5.5.dp.toPx()
                    val totalW = ((bars.size - 1).coerceAtLeast(1) * stepPx)
                    val msPerPx = safeDur.toFloat() / totalW
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragging = true
                            dragPosMs = curPos.coerceIn(0L, safeDur)
                        },
                        onDragEnd = {
                            val target = dragPosMs.coerceIn(0L, safeDur)
                            dragging = false
                            curOnSeek(target)
                        },
                        onDragCancel = { dragging = false },
                    ) { change, dragAmount ->
                        change.consume()
                        dragPosMs = (dragPosMs - (dragAmount * msPerPx).toLong()).coerceIn(0L, safeDur)
                    }
                },
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                val cx = w / 2f
                val midY = h * 0.50f
                val maxBarH = h * 0.78f
                val barW = 2.8.dp.toPx()
                val stepPx = 5.5.dp.toPx()
                val corner = CornerRadius(barW / 2f, barW / 2f)
                val totalW = ((bars.size - 1).coerceAtLeast(1) * stepPx)
                val frac = if (safeDur > 0L) (displayPos.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f) else 0f
                val offsetX = cx - frac * totalW

                // Active Beat Loop Highlight Zone
                if (safeDur > 0L && loopStartMs >= 0L && loopEndMs > loopStartMs) {
                    val x1 = (cx + ((loopStartMs.toFloat() / safeDur) - frac) * totalW).coerceIn(0f, w)
                    val x2 = (cx + ((loopEndMs.toFloat() / safeDur) - frac) * totalW).coerceIn(0f, w)
                    if (x2 > x1) {
                        drawRect(
                            color = WarnAmber.copy(alpha = 0.18f),
                            topLeft = Offset(x1, 0f),
                            size = Size(x2 - x1, h),
                        )
                    }
                }

                for (i in bars.indices) {
                    val bx = offsetX + i * stepPx
                    if (bx < -stepPx || bx > w + stepPx) continue
                    val bh = (bars[i] * maxBarH).coerceAtLeast(4.dp.toPx())
                    val played = bx < cx
                    val real = i < realMask.size && realMask[i]
                    val col = when {
                        played && real -> accent.copy(alpha = 0.55f)
                        played -> Color.White.copy(alpha = 0.22f)
                        real -> accent.copy(alpha = 0.96f)
                        else -> Color.White.copy(alpha = 0.86f)
                    }
                    drawRoundRect(
                        color = col,
                        topLeft = Offset(bx - barW / 2f, midY - bh / 2f),
                        size = Size(barW, bh),
                        cornerRadius = corner,
                    )
                }

                // Hot Cue Pins
                if (safeDur > 0L) {
                    hotCues.forEach { ms ->
                        if (ms >= 0L) {
                            val hx = cx + ((ms.toFloat() / safeDur) - frac) * totalW
                            if (hx in 4f..(w - 4f)) {
                                drawRect(
                                    color = WarnAmber,
                                    topLeft = Offset(hx - 1.dp.toPx(), 0f),
                                    size = Size(2.dp.toPx(), h),
                                )
                            }
                        }
                    }
                }

                // Fixed Center Playhead Hairline
                drawRect(
                    color = Color.White.copy(alpha = 0.35f),
                    topLeft = Offset(cx - 1.4.dp.toPx(), 0f),
                    size = Size(2.8.dp.toPx(), h),
                )
                drawRect(
                    color = Color.White,
                    topLeft = Offset(cx - 0.7.dp.toPx(), 0f),
                    size = Size(1.4.dp.toPx(), h),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeckPlatterCard(
    deck: Int,
    label: String,
    accent: Color,
    bpm: Int,
    playing: Boolean,
    spinDeg: Float,
    tempo: Float,
    loopBeats: Int,
    hotCues: List<Long>,
    enabled: Boolean,
    primaryBtnLabel: String,
    secondaryBtnLabel: String,
    modifier: Modifier = Modifier,
    onNudge: (Long) -> Unit,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
    onHotCueTap: (Int) -> Unit,
    onHotCueLong: (Int) -> Unit,
    onToggleLoop: (Int) -> Unit,
) {
    val curOnNudge by rememberUpdatedState(onNudge)
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(ConsoleCard)
            .border(1.dp, if (playing) accent.copy(alpha = 0.50f) else ConsoleBorder, RoundedCornerShape(16.dp))
            .padding(9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = accent, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 0.8.sp)
            Text(
                text = if (abs(tempo - 1f) >= 0.005f) "${(((tempo - 1f) * 100f).roundToInt()).let { if (it >= 0) "+$it%" else "$it%" }}" else if (bpm > 0) "$bpm BPM" else "1.00×",
                color = if (abs(tempo - 1f) >= 0.005f) WarnAmber else InkMuted,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }

        // Spinning Vinyl Jog Platter (horizontal drag nudges beat position!)
        Box(
            modifier = Modifier
                .size(92.dp)
                .clip(CircleShape)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    var accum = 0f
                    detectHorizontalDragGestures(
                        onDragEnd = { accum = 0f },
                        onDragCancel = { accum = 0f },
                    ) { change, dragAmount ->
                        change.consume()
                        accum += dragAmount
                        if (abs(accum) >= 12f) {
                            val deltaMs = (accum * 18f).toLong().coerceIn(-1_800L, 1_800L)
                            accum = 0f
                            curOnNudge(deltaMs)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = size.minDimension / 2f
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(color = Color(0xFF0A0D12), radius = r, center = center)
                drawCircle(color = ConsoleBorder, radius = r - 2.dp.toPx(), center = center, style = Stroke(2.dp.toPx()))
                // Vinyl grooves
                drawCircle(color = Color.White.copy(alpha = 0.06f), radius = r * 0.78f, center = center, style = Stroke(1.dp.toPx()))
                drawCircle(color = Color.White.copy(alpha = 0.05f), radius = r * 0.62f, center = center, style = Stroke(1.dp.toPx()))
                drawCircle(color = if (playing) accent else ConsoleBorder, radius = r - 6.dp.toPx(), center = center, style = Stroke(2.5.dp.toPx()))
                // Rotating cue indicator arm & dot
                val rad = (spinDeg - 90f) * (PI / 180.0)
                val dotX = center.x + (cos(rad) * (r * 0.70f)).toFloat()
                val dotY = center.y + (sin(rad) * (r * 0.70f)).toFloat()
                drawLine(color = accent.copy(alpha = 0.7f), start = center, end = Offset(dotX, dotY), strokeWidth = 2.dp.toPx())
                drawCircle(color = Color.White, radius = 4.dp.toPx(), center = Offset(dotX, dotY))
                // Center spindle label
                drawCircle(color = ConsoleCardInner, radius = r * 0.30f, center = center)
                drawCircle(color = accent.copy(alpha = 0.55f), radius = r * 0.30f, center = center, style = Stroke(1.5.dp.toPx()))
            }
            Text(
                text = if (deck == 0) "A" else "B",
                color = if (playing) accent else InkMuted,
                fontSize = 14.sp,
                fontWeight = FontWeight.Black,
            )
        }

        // Transport row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1.3f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (playing) accent else accent.copy(alpha = 0.18f))
                    .border(1.dp, accent, RoundedCornerShape(9.dp))
                    .clickable(onClick = onPrimary)
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = primaryBtnLabel,
                    color = if (playing) ConsoleBg else accent,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                )
            }
            Box(
                modifier = Modifier
                    .weight(0.9f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(ConsoleCardInner)
                    .border(1.dp, ConsoleBorder, RoundedCornerShape(9.dp))
                    .clickable(enabled = enabled, onClick = onSecondary)
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = secondaryBtnLabel,
                    color = if (enabled) InkPrimary else InkMuted.copy(alpha = 0.5f),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }

        // Hot Cues (tap = set/jump, long-press = clear)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (slot in 0..2) {
                val saved = hotCues.getOrElse(slot) { -1L } >= 0L
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (saved) WarnAmber.copy(alpha = 0.22f) else ConsoleCardInner)
                        .border(1.dp, if (saved) WarnAmber else ConsoleBorder, RoundedCornerShape(7.dp))
                        .combinedClickable(
                            enabled = enabled,
                            onClick = { onHotCueTap(slot) },
                            onLongClick = { onHotCueLong(slot) },
                        )
                        .padding(vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (saved) "C${slot + 1}●" else "C${slot + 1}",
                        color = if (saved) WarnAmber else InkMuted,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // Beat Loop Pads (4B / 8B)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(4, 8).forEach { beats ->
                val active = loopBeats == beats
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (active) accent.copy(alpha = 0.25f) else ConsoleCardInner)
                        .border(1.dp, if (active) accent else ConsoleBorder, RoundedCornerShape(7.dp))
                        .clickable(enabled = enabled) { onToggleLoop(beats) }
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (active) "LOOP ${beats}B" else "${beats}B",
                        color = if (active) accent else InkMuted,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun DeckEqColumn(
    accent: Color,
    ctrl: ExoYoutubePlayer.DjDeckControls,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onEq: (Int, Float) -> Unit,
    onFilter: (Float) -> Unit,
    onTempo: (Float) -> Unit,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        EqBandSlider("HIGH", ctrl.highDb, accent, enabled, onChange = { onEq(2, it) }, onKill = {
            onEq(2, if (ctrl.highDb <= -12f) 0f else -24f)
        })
        EqBandSlider("MID", ctrl.midDb, accent, enabled, onChange = { onEq(1, it) }, onKill = {
            onEq(1, if (ctrl.midDb <= -12f) 0f else -24f)
        })
        EqBandSlider("LOW", ctrl.lowDb, accent, enabled, onChange = { onEq(0, it) }, onKill = {
            onEq(0, if (ctrl.lowDb <= -12f) 0f else -24f)
        })

        // Filter Sweep (-1 LPF .. 0 OFF .. +1 HPF)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = when {
                        ctrl.filter < -0.04f -> "LPF"
                        ctrl.filter > 0.04f -> "HPF"
                        else -> "FILTER"
                    },
                    color = if (abs(ctrl.filter) > 0.04f) WarnAmber else InkMuted,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "0",
                    color = InkMuted,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable(enabled = enabled) { onFilter(0f) },
                )
            }
            ConsoleHorizontalFader(
                value = ((ctrl.filter + 1f) / 2f).coerceIn(0f, 1f),
                enabled = enabled,
                leftColor = WarnAmber,
                rightColor = accent,
                height = 18.dp,
                trackHeight = 4.dp,
                thumbWidth = 10.dp,
                thumbHeight = 14.dp,
                onValueChange = { f -> onFilter((f * 2f) - 1f) },
                onValueChangeFinished = {},
            )
        }

        // Tempo / Pitch (0.80x .. 1.20x)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("TEMPO", color = InkMuted, fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "${String.format(java.util.Locale.US, "%.2f", ctrl.tempo)}×",
                    color = if (abs(ctrl.tempo - 1f) >= 0.005f) accent else InkMuted,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Bold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    modifier = Modifier.clickable(enabled = enabled) { onTempo(1.0f) },
                )
            }
            ConsoleHorizontalFader(
                value = ((ctrl.tempo - 0.80f) / 0.40f).coerceIn(0f, 1f),
                enabled = enabled,
                leftColor = accent,
                rightColor = ConsoleBorder,
                height = 18.dp,
                trackHeight = 4.dp,
                thumbWidth = 10.dp,
                thumbHeight = 14.dp,
                onValueChange = { f -> onTempo(0.80f + f * 0.40f) },
                onValueChangeFinished = {},
            )
        }
    }
}

@Composable
private fun EqBandSlider(
    label: String,
    db: Float,
    accent: Color,
    enabled: Boolean,
    onChange: (Float) -> Unit,
    onKill: () -> Unit,
) {
    val killed = db <= -12f
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "$label ${if (db >= 0f) "+${db.roundToInt()}" else "${db.roundToInt()}"}",
                color = if (killed) AlertRose else InkPrimary,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.Bold,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier.clickable(enabled = enabled) { onChange(0f) },
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (killed) AlertRose.copy(alpha = 0.28f) else ConsoleCardInner)
                    .border(1.dp, if (killed) AlertRose else ConsoleBorder, RoundedCornerShape(4.dp))
                    .clickable(enabled = enabled, onClick = onKill)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) {
                Text("K", color = if (killed) AlertRose else InkMuted, fontSize = 8.sp, fontWeight = FontWeight.Black)
            }
        }
        ConsoleHorizontalFader(
            value = ((db + 24f) / 30f).coerceIn(0f, 1f),
            enabled = enabled,
            leftColor = if (killed) AlertRose else accent,
            rightColor = ConsoleBorder,
            height = 18.dp,
            trackHeight = 4.dp,
            thumbWidth = 10.dp,
            thumbHeight = 14.dp,
            onValueChange = { f -> onChange(-24f + f * 30f) },
            onValueChangeFinished = {},
        )
    }
}

@Composable
private fun VerticalFader(
    value: Float,
    accent: Color,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    val curOnChange by rememberUpdatedState(onChange)
    val clamped = value.coerceIn(0f, 1f)
    Box(
        modifier = Modifier
            .width(24.dp)
            .height(140.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    curOnChange((1f - offset.y / h).coerceIn(0f, 1f))
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        curOnChange((1f - offset.y / h).coerceIn(0f, 1f))
                    },
                ) { change, _ ->
                    change.consume()
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    curOnChange((1f - change.position.y / h).coerceIn(0f, 1f))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val trackW = 5.dp.toPx()
            val x = (w - trackW) / 2f
            drawRoundRect(
                color = Color(0xFF1A2331),
                topLeft = Offset(x, 6.dp.toPx()),
                size = Size(trackW, h - 12.dp.toPx()),
                cornerRadius = CornerRadius(trackW / 2f, trackW / 2f),
            )
            val usableH = h - 22.dp.toPx()
            val thumbY = 11.dp.toPx() + (1f - clamped) * usableH
            drawRoundRect(
                color = (if (enabled) accent else InkMuted.copy(alpha = 0.4f)),
                topLeft = Offset(x, thumbY),
                size = Size(trackW, (h - 6.dp.toPx() - thumbY).coerceAtLeast(0f)),
                cornerRadius = CornerRadius(trackW / 2f, trackW / 2f),
            )
            val capW = 20.dp.toPx()
            val capH = 12.dp.toPx()
            drawRoundRect(
                color = Color(0xFFEBF2FA),
                topLeft = Offset((w - capW) / 2f, thumbY - capH / 2f),
                size = Size(capW, capH),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
            )
            drawRect(
                color = Color(0xFF0A0F18),
                topLeft = Offset((w - capW) / 2f + 2.dp.toPx(), thumbY - 1.dp.toPx()),
                size = Size(capW - 4.dp.toPx(), 2.dp.toPx()),
            )
        }
    }
}

@Composable
private fun LiveVuBar(level: Float, accent: Color) {
    val segs = 12
    val clamped = level.coerceIn(0f, 1f)
    Column(
        modifier = Modifier
            .width(8.dp)
            .height(132.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (i in segs - 1 downTo 0) {
            val thresh = (i + 1).toFloat() / segs.toFloat()
            val lit = clamped >= thresh * 0.85f
            val segCol = when {
                i >= 10 -> AlertRose
                i >= 7 -> WarnAmber
                else -> accent
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (lit) segCol else Color(0xFF17202D)),
            )
        }
    }
}

@Composable
private fun ConsoleHorizontalFader(
    value: Float,
    enabled: Boolean,
    leftColor: Color,
    rightColor: Color,
    height: Dp,
    trackHeight: Dp,
    thumbWidth: Dp,
    thumbHeight: Dp,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val curOnChange by rememberUpdatedState(onValueChange)
    val curOnFinish by rememberUpdatedState(onValueChangeFinished)
    val clamped = value.coerceIn(0f, 1f)
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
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
        val usable = (maxWidth - thumbWidth).coerceAtLeast(0.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .clip(CircleShape)
                .background(rightColor.copy(alpha = if (enabled) 0.45f else 0.2f)),
        )
        Box(
            modifier = Modifier
                .width((usable * clamped + thumbWidth / 2).coerceIn(0.dp, maxWidth))
                .height(trackHeight)
                .clip(CircleShape)
                .background(leftColor.copy(alpha = if (enabled) 1f else 0.4f)),
        )
        Box(
            modifier = Modifier
                .padding(start = usable * clamped)
                .size(width = thumbWidth, height = thumbHeight)
                .clip(RoundedCornerShape(5.dp))
                .background(if (enabled) Color(0xFFEFF4FA) else Color(0xFF475569))
                .border(1.dp, Color(0xFF0A0F18), RoundedCornerShape(5.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(thumbHeight * 0.62f)
                    .background(Color(0xFF0A0F18)),
            )
        }
    }
}

@Composable
private fun FxPad(
    label: String,
    accent: Color,
    active: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) accent.copy(alpha = 0.26f) else ConsoleCard)
            .border(1.dp, if (active) accent else ConsoleBorder, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = when {
                active -> accent
                !enabled -> InkMuted.copy(alpha = 0.42f)
                else -> InkPrimary
            },
            fontSize = 9.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
        )
    }
}

@Composable
private fun CompactConsolePill(
    label: String,
    tint: Color,
    filled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (filled) tint else ConsoleCardInner)
            .border(1.dp, tint.copy(alpha = if (filled) 1f else 0.6f), RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            color = if (filled) ConsoleBg else tint,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Black,
            maxLines = 1,
        )
    }
}

@Composable
private fun ConsoleLyricsDrawer(
    hasDeckB: Boolean,
    activeDeck: Int,
    cues: List<DjSubtitleCue>,
    isLoading: Boolean,
    posMs: Long,
    onSelectDeck: (Int) -> Unit,
    onJump: (Long) -> Unit,
) {
    val activeCueIdx = cues.indexOfLast { posMs >= it.startMs }
    val listState = rememberLazyListState()
    LaunchedEffect(activeCueIdx, cues.size) {
        if (activeCueIdx >= 0 && cues.isNotEmpty()) {
            listState.animateScrollToItem((activeCueIdx - 1).coerceAtLeast(0))
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0 to "Deck A", 1 to "Deck B").forEach { (idx, lbl) ->
                val enabled = idx == 0 || hasDeckB
                val sel = activeDeck == idx
                val col = if (idx == 0) DeckAColor else DeckBColor
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (sel) col.copy(alpha = 0.18f) else ConsoleCardInner)
                        .border(1.dp, if (sel) col else ConsoleBorder, RoundedCornerShape(7.dp))
                        .clickable(enabled = enabled) { onSelectDeck(idx) }
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(lbl, color = if (sel) col else InkMuted, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        when {
            isLoading -> Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = DeckBColor)
                Spacer(Modifier.width(7.dp))
                Text("Loading synced lyrics…", color = InkMuted, fontSize = 10.sp)
            }
            cues.isEmpty() -> Text(
                "No synced lyrics found — drag waveforms above to cue.",
                color = InkMuted,
                fontSize = 10.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            )
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().heightIn(max = 120.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                itemsIndexed(cues, key = { i, c -> "${c.startMs}_$i" }) { idx, cue ->
                    val isCur = idx == activeCueIdx
                    val col = if (activeDeck == 0) DeckAColor else DeckBColor
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (isCur) col.copy(alpha = 0.18f) else Color.Transparent)
                            .clickable { onJump(cue.startMs) }
                            .padding(horizontal = 7.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = fmtClock(cue.startMs),
                            color = if (isCur) col else InkMuted,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                        Text(
                            text = cue.text,
                            color = if (isCur) InkPrimary else InkPrimary.copy(alpha = 0.78f),
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

private fun buildWaveformBaseline(key: String, durationMs: Long): FloatArray {
    val count = if (durationMs > 0L) {
        ((durationMs / 1000.0) * 1.1).toInt().coerceIn(80, 420)
    } else {
        96
    }
    val seed = (key.hashCode() and 0x7FFFFFFF) % 997 + 17
    var state = seed * 9301 + 49297
    return FloatArray(count) { i ->
        state = (state * 9301 + 49297) % 233280
        val rand = state / 233280f
        val p = i.toFloat() / count.toFloat()
        val env = sin(p * PI).toFloat() * 0.55f + 0.45f
        val section = 0.68f + 0.32f * sin(p * PI * 5.2 + seed).toFloat()
        val pulse = 0.45f + 0.55f * rand.toDouble().pow(0.75).toFloat()
        (env * section * pulse).coerceIn(0.14f, 0.94f)
    }
}

private fun fmtClock(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val m = totalSec / 60L
    val s = totalSec % 60L
    return String.format(java.util.Locale.US, "%d:%02d", m, s)
}
