package com.watchparty.app

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun extractVideoId(input: String): String? {
    val s = input.trim()
    if (s.matches(Regex("^[A-Za-z0-9_-]{11}$"))) return s
    val p = Regex("(?:[?&]v=|/embed/|youtu\\.be/|/shorts/|/live/)([A-Za-z0-9_-]{11})")
    return p.find(s)?.groupValues?.getOrNull(1)
}

data class ParsedYoutubeLink(
    val videoId: String?,
    val playlistId: String?,
    val matchedUrl: String,
)

private val YT_URL_REGEX = Regex(
    "(?:https?://)?(?:(?:www|m|music)\\.)?(?:youtube\\.com|youtu\\.be)/\\S+",
    RegexOption.IGNORE_CASE,
)
private val YT_PLAYLIST_REGEX = Regex("[?&]list=([A-Za-z0-9_-]{10,})")

fun parseYoutubeMessageLink(input: String): ParsedYoutubeLink? {
    val urlMatch = YT_URL_REGEX.find(input) ?: return null
    val url = urlMatch.value.trimEnd('.', ',', ')', ']', '>', '"', '\'')
    val videoId = extractVideoId(url)
    val playlistId = YT_PLAYLIST_REGEX.find(url)?.groupValues?.getOrNull(1)
    if (videoId == null && playlistId == null) return null
    return ParsedYoutubeLink(videoId = videoId, playlistId = playlistId, matchedUrl = url)
}

private fun chatTime(ts: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))

@Composable
fun RoomScreen(
    vm: MainViewModel,
    controller: RoomPlaybackController,
    roomTitle: String,
    onEnterPip: () -> Boolean = { false },
) {
    val peers by vm.peers.collectAsState()
    val messages by vm.messages.collectAsState()
    val connection by vm.connection.collectAsState()
    val currentVideoId by vm.currentVideoId.collectAsState()
    val videoQueue by vm.videoQueue.collectAsState()
    val videoHistory by vm.videoHistory.collectAsState()
    val videoTitles by vm.videoTitles.collectAsState()

    val context = LocalContext.current
    val listState = rememberLazyListState()
    val player = controller.player
    val browseHolder = controller.browseHolder
    val progress = controller.progress

    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    var showClearChatDialog by remember { mutableStateOf(false) }
    var chatInput by remember { mutableStateOf("") }

    val lifecycleOwner = (context as? LifecycleOwner) ?: LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(messages.size, controller.tab) {
        if (controller.tab == 1 && messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    fun handleMinimizeOrLeave() {
        if (currentVideoId.isNotBlank() || videoQueue.isNotEmpty()) {
            vm.minimizeRoom()
        } else {
            vm.leaveRoom()
        }
    }

    // Fullscreen landscape mode
    if (controller.isFullscreen && currentVideoId.isNotBlank()) {
        val currentSongTitle = videoTitles[currentVideoId]?.takeIf { it.isNotBlank() } ?: roomTitle
        FullscreenPlayerScreen(
            player = player,
            videoId = currentVideoId,
            songTitle = currentSongTitle,
            canPrev = videoHistory.isNotEmpty(),
            canNext = videoQueue.isNotEmpty(),
            paused = controller.paused,
            buffering = controller.buffering,
            muted = controller.muted,
            progress = progress,
            showReplay = controller.showReplay,
            availableQualities = controller.availableQualities,
            selectedQuality = controller.selectedQuality,
            activeQuality = controller.activeQuality,
            zoomFill = controller.zoomFill,
            captionsAvailable = controller.captionsAvailable,
            captionsEnabled = controller.captionsEnabled,
            playbackSpeed = controller.playbackSpeed,
            tempBoost2x = controller.tempBoost2x,
            floatingReactions = controller.floatingReactions,
            onPrev = { controller.handlePrev() },
            onNext = { controller.handleNext() },
            onTogglePlay = { controller.togglePlay() },
            onSkipBack10 = { controller.skipBy(-10.0) },
            onSkipForward10 = { controller.skipBy(10.0) },
            onToggleMute = { controller.toggleMute() },
            onToggleCaptions = { controller.toggleCaptions() },
            onToggleScaleMode = { controller.toggleScaleMode() },
            onSelectQuality = { controller.handleSelectQuality(it) },
            onSelectSpeed = { controller.setSpeed(it) },
            onSetTempBoost2x = { controller.setTempSpeedBoost2x(it) },
            onSeekChange = { progress.userSeeking = true; progress.seekValue = it },
            onSeekFinished = {
                val t = progress.seekValue.toDouble()
                progress.userSeeking = false
                controller.seekTo(t)
            },
            onReplay = { controller.replay() },
            onReact = { vm.sendReaction(it) },
            onExitFullscreen = { controller.isFullscreen = false },
        )
        return
    }

    BackHandler {
        if (controller.tab == 0) {
            if (browseHolder.canGoBack) browseHolder.goBack() else controller.tab = 1
        } else {
            handleMinimizeOrLeave()
        }
    }

    SystemBars(light = false, color = Wa.DarkHeader)

    val connected = connection == "Connected"
    val showRetryConnect = connection == "Connection error" || connection == "Reconnecting…"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Wa.DarkBg)
            .imePadding(),
    ) {
        val otherPeerName = peers.firstOrNull { it.id != vm.clientId }?.name?.takeIf { it.isNotBlank() }
        val headerTitle = otherPeerName ?: roomTitle.ifBlank { "Watch Party" }

        RoomHeader(
            title = headerTitle,
            connected = connected,
            connection = connection,
            peerCount = peers.size,
            showRetry = showRetryConnect,
            canPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && currentVideoId.isNotBlank(),
            canClearChat = messages.isNotEmpty(),
            onBack = { handleMinimizeOrLeave() },
            onRetryConnect = { vm.retryConnection() },
            onEnterPip = { onEnterPip() },
            onClearChat = { showClearChatDialog = true },
        )

        RoomTabs(
            tab = controller.tab,
            unreadCount = controller.unreadChatCount,
            onSelect = {
                controller.tab = it
                if (it == 1) controller.unreadChatCount = 0
            },
        )

        if (controller.tab == 0) {
            BrowseScreen(
                holder = browseHolder,
                onLoadVideo = { id ->
                    vm.loadVideo(id)
                    controller.startLocalPlayback(id)
                    vm.addVideoSystemMessage(id, "You loaded")
                    controller.tab = 1
                },
                onAddToQueue = { id ->
                    vm.addToQueue(id)
                    vm.addVideoSystemMessage(id, "Added to queue")
                },
                onLoadPlaylist = { playlistId, seedId ->
                    vm.loadPlaylist(playlistId, seedId) { vid ->
                        controller.startLocalPlayback(vid)
                    }
                    controller.tab = 1
                },
                onAddPlaylistToQueue = { playlistId, seedId ->
                    vm.addPlaylistToQueue(playlistId, seedId)
                },
            )
        } else {
            val currentSongTitle = videoTitles[currentVideoId]?.takeIf { it.isNotBlank() } ?: headerTitle
            PartyVideoCard(
                player = player,
                currentVideoId = currentVideoId,
                songTitle = currentSongTitle,
                connected = connected,
                peerCount = peers.size,
                canPrev = currentVideoId.isNotBlank() && videoHistory.isNotEmpty(),
                canNext = currentVideoId.isNotBlank() && videoQueue.isNotEmpty(),
                paused = controller.paused,
                buffering = controller.buffering,
                muted = controller.muted,
                progress = progress,
                showReplay = controller.showReplay,
                availableQualities = controller.availableQualities,
                selectedQuality = controller.selectedQuality,
                activeQuality = controller.activeQuality,
                zoomFill = controller.zoomFill,
                captionsAvailable = controller.captionsAvailable,
                captionsEnabled = controller.captionsEnabled,
                playbackSpeed = controller.playbackSpeed,
                tempBoost2x = controller.tempBoost2x,
                videoQueue = videoQueue,
                videoTitles = videoTitles,
                floatingReactions = controller.floatingReactions,
                onPrev = { controller.handlePrev() },
                onNext = { controller.handleNext() },
                onTogglePlay = { controller.togglePlay() },
                onSkipBack10 = { controller.skipBy(-10.0) },
                onSkipForward10 = { controller.skipBy(10.0) },
                onToggleMute = { controller.toggleMute() },
                onToggleCaptions = { controller.toggleCaptions() },
                onToggleScaleMode = { controller.toggleScaleMode() },
                onEnterFullscreen = { controller.isFullscreen = true },
                onSelectQuality = { controller.handleSelectQuality(it) },
                onSelectSpeed = { controller.setSpeed(it) },
                onSetTempBoost2x = { controller.setTempSpeedBoost2x(it) },
                onSeekChange = {
                    progress.userSeeking = true
                    progress.seekValue = it
                },
                onSeekFinished = {
                    val t = progress.seekValue.toDouble()
                    progress.userSeeking = false
                    controller.seekTo(t)
                },
                onReplay = { controller.replay() },
                onPlayFromQueue = { vid ->
                    vm.removeFromQueue(vid)
                    vm.loadVideo(vid)
                    controller.startLocalPlayback(vid)
                    vm.addVideoSystemMessage(vid, "Playing from queue")
                },
                onRemoveFromQueue = { vid ->
                    vm.removeFromQueue(vid)
                },
            )

            PlayerStatusBanner(
                hasVideo = currentVideoId.isNotBlank(),
                progress = progress,
                playerStatus = controller.playerStatus,
                onRetry = { player.retry() },
            )

            ReactionsBar(onReact = { vm.sendReaction(it) })

            Spacer(Modifier.height(4.dp))

            RoomChatSection(
                messages = messages,
                listState = listState,
                chatInput = chatInput,
                onChatInputChange = { chatInput = it },
                onSendChat = {
                    val text = chatInput.trim()
                    if (text.isNotBlank()) {
                        val yt = parseYoutubeMessageLink(text)
                        if (yt != null) {
                            if (yt.playlistId != null) {
                                vm.loadPlaylist(yt.playlistId, yt.videoId) { vid ->
                                    controller.startLocalPlayback(vid)
                                }
                            } else if (yt.videoId != null) {
                                vm.loadVideo(yt.videoId)
                                controller.startLocalPlayback(yt.videoId)
                                vm.addVideoSystemMessage(yt.videoId, "You loaded")
                            }
                            val extraMsg = text.replace(yt.matchedUrl, "").trim()
                            if (extraMsg.isNotBlank()) {
                                vm.sendChat(extraMsg)
                            }
                        } else {
                            vm.sendChat(text)
                        }
                        chatInput = ""
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (showClearChatDialog) {
        AlertDialog(
            onDismissRequest = { showClearChatDialog = false },
            title = { Text("Chat clear karein?") },
            text = { Text("Is room ki purani chat dono phones se clear ho jayegi.") },
            confirmButton = {
                TextButton(onClick = {
                    showClearChatDialog = false
                    vm.clearChat()
                }) {
                    Text("Clear", color = Wa.Red)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearChatDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun RoomHeader(
    title: String,
    connected: Boolean,
    connection: String,
    peerCount: Int,
    showRetry: Boolean,
    canPip: Boolean,
    canClearChat: Boolean,
    onBack: () -> Unit,
    onRetryConnect: () -> Unit,
    onEnterPip: () -> Unit,
    onClearChat: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Wa.DarkHeader)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Wa.DarkMuted)
        }
        StatusDot(online = connected, size = 10.dp)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Wa.DarkText,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Lock, contentDescription = null, tint = Wa.DarkMuted, modifier = Modifier.size(11.dp))
                Spacer(Modifier.width(4.dp))
                val friendHere = connected && peerCount > 1
                Text(
                    text = when {
                        friendHere -> "$peerCount people in room · Google Sync"
                        connected -> "Waiting for friend… · Google Sync"
                        else -> connection
                    },
                    color = when {
                        friendHere -> Wa.Green
                        connected -> Wa.DarkMuted
                        else -> Wa.Red
                    },
                    fontSize = 12.sp,
                    fontFamily = FontFamily.SansSerif,
                )
            }
        }
        if (showRetry) {
            IconButton(onClick = onRetryConnect) {
                Icon(Icons.Filled.Refresh, contentDescription = "Retry connection", tint = Wa.Green)
            }
        }
        if (canPip) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Wa.DarkCard)
                    .border(1.dp, Wa.DarkLine, RoundedCornerShape(8.dp))
                    .clickable(onClick = onEnterPip)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(
                    text = "PiP",
                    color = Wa.DarkText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                )
            }
            Spacer(Modifier.width(4.dp))
        }
        if (canClearChat) {
            IconButton(onClick = onClearChat) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "Clear chat",
                    tint = Wa.DarkMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun RoomTabs(tab: Int, unreadCount: Int, onSelect: (Int) -> Unit) {
    TabRow(
        selectedTabIndex = tab,
        containerColor = Wa.DarkHeader,
        contentColor = Wa.Green,
        indicator = { tabPositions ->
            if (tab < tabPositions.size) {
                TabRowDefaults.SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(tabPositions[tab]),
                    color = Wa.Green,
                )
            }
        },
    ) {
        Tab(
            selected = tab == 0,
            onClick = { onSelect(0) },
            text = { Text("Browse", color = if (tab == 0) Wa.Green else Wa.DarkMuted, fontWeight = FontWeight.SemiBold) },
        )
        Tab(
            selected = tab == 1,
            onClick = { onSelect(1) },
            text = {
                val label = if (unreadCount > 0 && tab != 1) "Party ($unreadCount)" else "Party"
                Text(label, color = if (tab == 1) Wa.Green else Wa.DarkMuted, fontWeight = FontWeight.SemiBold)
            },
        )
    }
}

@Composable
private fun PartyVideoCard(
    player: ExoYoutubePlayer,
    currentVideoId: String,
    songTitle: String,
    connected: Boolean,
    peerCount: Int,
    canPrev: Boolean,
    canNext: Boolean,
    paused: Boolean,
    buffering: Boolean,
    muted: Boolean,
    progress: PlayerProgressState,
    showReplay: Boolean,
    availableQualities: List<Int>,
    selectedQuality: Int,
    activeQuality: Int,
    zoomFill: Boolean,
    captionsAvailable: Boolean,
    captionsEnabled: Boolean,
    playbackSpeed: Float,
    tempBoost2x: Boolean,
    videoQueue: List<String>,
    videoTitles: Map<String, String>,
    floatingReactions: List<FloatingReaction>,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipBack10: () -> Unit,
    onSkipForward10: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleCaptions: () -> Unit,
    onToggleScaleMode: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onSelectQuality: (Int) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSetTempBoost2x: (Boolean) -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    onReplay: () -> Unit,
    onPlayFromQueue: (String) -> Unit,
    onRemoveFromQueue: (String) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black),
    ) {
        if (currentVideoId.isBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xFF141414), Color(0xFF0A0A0A))
                        )
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(Wa.Green.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Wa.Green, modifier = Modifier.size(30.dp))
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("No video loaded", color = Wa.DarkText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.SansSerif)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (connected && peerCount > 1)
                            "Waiting for friend to load a video…"
                        else
                            "Paste a YouTube link in chat or open Browse",
                        color = Wa.DarkMuted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f),
                ) {
                    PlayerSurfaceHost(
                        player = player,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (showReplay) {
                        ReplayOverlay(onReplay = onReplay, modifier = Modifier.matchParentSize())
                    } else {
                        VideoPlayerOverlay(
                            videoId = currentVideoId,
                            songTitle = songTitle,
                            canPrev = canPrev,
                            canNext = canNext,
                            paused = paused,
                            buffering = buffering,
                            muted = muted,
                            isFullscreen = false,
                            progress = progress,
                            availableQualities = availableQualities,
                            selectedQuality = selectedQuality,
                            activeQuality = activeQuality,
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
                            onToggleCaptions = onToggleCaptions,
                            onToggleScaleMode = onToggleScaleMode,
                            onToggleFullscreen = onEnterFullscreen,
                            onSelectQuality = onSelectQuality,
                            onSelectSpeed = onSelectSpeed,
                            onSetTempBoost2x = onSetTempBoost2x,
                            onSeekChange = onSeekChange,
                            onSeekFinished = onSeekFinished,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                }
                AnimatedVisibility(
                    visible = videoQueue.isNotEmpty(),
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Box(modifier = Modifier.fillMaxWidth().background(Wa.DarkBg)) {
                        QueueStrip(
                            videoQueue = videoQueue,
                            videoTitles = videoTitles,
                            onPlayFromQueue = onPlayFromQueue,
                            onRemoveFromQueue = onRemoveFromQueue,
                        )
                    }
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
private fun PlayerStatusBanner(
    hasVideo: Boolean,
    progress: PlayerProgressState,
    playerStatus: String,
    onRetry: () -> Unit,
) {
    if (!hasVideo || progress.duration > 0.0 || playerStatus.isBlank()) return
    val infoOnly = playerStatus.contains("load ho rahi", ignoreCase = true) ||
        playerStatus.contains("reconnect ho rahi", ignoreCase = true) ||
        playerStatus.contains("retry ho rahi", ignoreCase = true)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = playerStatus,
            color = if (infoOnly) Wa.DarkMuted else Wa.Red,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            fontFamily = FontFamily.SansSerif,
            modifier = Modifier.weight(1f),
        )
        if (!infoOnly) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Wa.Green)
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text("Retry", color = Wa.DarkBg, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.SansSerif)
            }
        }
    }
}

@Composable
private fun ReactionsBar(onReact: (String) -> Unit) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        REACTION_EMOJIS.forEach { emoji ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(17.dp))
                    .background(Wa.DarkCard)
                    .border(1.dp, Wa.DarkLine, RoundedCornerShape(17.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onReact(emoji)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = emoji, fontSize = 17.sp)
            }
        }
    }
}

@Composable
private fun RoomChatSection(
    messages: List<ChatMsg>,
    listState: LazyListState,
    chatInput: String,
    onChatInputChange: (String) -> Unit,
    onSendChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF0A1217)),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (messages.isEmpty()) {
                item(key = "empty-chat", contentType = "empty") {
                    Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            "Say hi — messages are synced in real time",
                            color = Wa.DarkMuted,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            fontFamily = FontFamily.SansSerif,
                        )
                    }
                }
            }
            items(
                items = messages,
                key = { it.id },
                contentType = { if (it.name == "System") "system" else "chat" },
            ) { msg ->
                ChatMessageRow(msg = msg)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Wa.DarkHeader)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                WaTextField(
                    value = chatInput,
                    onValueChange = onChatInputChange,
                    placeholder = "Message or YouTube link",
                    dark = true,
                    cornerRadius = 23.dp,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSendChat() }),
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(if (chatInput.isNotBlank()) Wa.Green else Wa.DarkLine)
                    .clickable(enabled = chatInput.isNotBlank(), onClick = onSendChat),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Send",
                    tint = if (chatInput.isNotBlank()) Color.White else Wa.DarkMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun ChatMessageRow(msg: ChatMsg) {
    if (msg.name == "System") {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Wa.DarkLine.copy(alpha = 0.7f))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                Text(
                    msg.text,
                    color = Wa.DarkMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.SansSerif,
                    textAlign = TextAlign.Center,
                )
            }
        }
    } else {
        val isMe = msg.mine
        val bubbleShape = RoundedCornerShape(
            topStart = 14.dp,
            topEnd = 14.dp,
            bottomStart = if (isMe) 14.dp else 4.dp,
            bottomEnd = if (isMe) 4.dp else 14.dp,
        )
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = if (isMe) Alignment.End else Alignment.Start,
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .shadow(if (isMe) 2.dp else 1.dp, bubbleShape)
                    .clip(bubbleShape)
                    .background(if (isMe) Wa.OutDark else Wa.InDark)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Column {
                    if (!isMe) {
                        Text(msg.name, color = Wa.Green, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.SansSerif)
                        Spacer(Modifier.height(2.dp))
                    }
                    Text(msg.text, color = Wa.DarkText, fontSize = 14.sp, lineHeight = 19.sp, fontFamily = FontFamily.SansSerif)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        chatTime(msg.ts),
                        color = if (isMe) Color(0xFF8CD9BF) else Wa.DarkMuted,
                        fontSize = 10.sp,
                        modifier = Modifier.align(Alignment.End),
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            }
        }
    }
}
