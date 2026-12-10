package com.watchparty.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.core.content.ContextCompat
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
    inPipMode: Boolean = false,
    onEnterPip: () -> Boolean = { false },
) {
    val peers by vm.peers.collectAsState()
    val messages by vm.messages.collectAsState()
    val connection by vm.connection.collectAsState()
    val currentVideoId by vm.currentVideoId.collectAsState()
    val videoQueue by vm.videoQueue.collectAsState()
    val videoHistory by vm.videoHistory.collectAsState()
    val videoTitles by vm.videoTitles.collectAsState()
    val spotifyVideoIds by vm.spotifyVideoIds.collectAsState()
    val isSpotifyTrack = currentVideoId.isNotBlank() && currentVideoId in spotifyVideoIds

    val context = LocalContext.current
    val listState = rememberLazyListState()
    val player = controller.player
    val browseHolder = controller.browseHolder
    val progress = controller.progress

    DisposableEffect(Unit) {
        val window = context.findActivity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    var showClearChatDialog by remember { mutableStateOf(false) }
    var chatInput by remember { mutableStateOf("") }
    var micPermError by remember { mutableStateOf("") }

    val voiceManager = controller.voiceManager
    fun requiredVoicePermissions(): Array<String> {
        val perms = ArrayList<String>(3)
        perms.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return perms.toTypedArray()
    }

    val voicePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            micPermError = ""
            if (voiceManager.voiceEnabled) {
                voiceManager.refreshAudioRouting()
            } else {
                voiceManager.setVoiceCallEnabled(true)
            }
        } else {
            micPermError = "Clear voice ke liye Mic & Bluetooth audio permission allow karo"
        }
    }

    fun ensureVoiceStarted() {
        micPermError = ""
        val micGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        val missingVoicePerms = requiredVoicePermissions().filter { perm ->
            ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
        }
        if (voiceManager.voiceEnabled) {
            if (voiceManager.voiceStatus == VoiceStatus.ERROR) {
                voiceManager.retryVoice()
            } else if (missingVoicePerms.isNotEmpty()) {
                voicePermLauncher.launch(missingVoicePerms.toTypedArray())
            }
            return
        }
        if (micGranted) {
            voiceManager.setVoiceCallEnabled(true)
            if (missingVoicePerms.isNotEmpty()) {
                voicePermLauncher.launch(missingVoicePerms.toTypedArray())
            }
        } else {
            voicePermLauncher.launch(missingVoicePerms.toTypedArray())
        }
    }

    fun onMicButtonClick() {
        micPermError = ""
        if (voiceManager.voiceEnabled) {
            if (voiceManager.voiceStatus == VoiceStatus.ERROR) {
                voiceManager.retryVoice()
            } else {
                voiceManager.toggleMute()
            }
        } else {
            ensureVoiceStarted()
        }
    }

    // Auto-enable mic immediately when entering the music room so both friends can talk right away.
    LaunchedEffect(controller) {
        if (!controller.autoVoiceAttempted) {
            controller.autoVoiceAttempted = true
            ensureVoiceStarted()
        }
    }

    val lifecycleOwner = (context.findActivity() as? LifecycleOwner) ?: (context as? LifecycleOwner)
    DisposableEffect(lifecycleOwner) {
        val owner = lifecycleOwner
        if (owner == null) {
            onDispose { }
        } else {
            val obs = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) vm.refresh()
            }
            owner.lifecycle.addObserver(obs)
            onDispose { owner.lifecycle.removeObserver(obs) }
        }
    }

    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0

    val lastMessageId = messages.lastOrNull()?.id
    LaunchedEffect(lastMessageId, controller.tab, controller.isFullscreen, inPipMode, imeVisible) {
        if (!inPipMode && !controller.isFullscreen && controller.tab == 1 && messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    fun handleMinimizeOrLeave() {
        if (currentVideoId.isNotBlank() || videoQueue.isNotEmpty() || voiceManager.voiceEnabled) {
            vm.minimizeRoom()
        } else {
            vm.leaveRoom()
        }
    }

    // Picture-in-Picture mode: keep RoomScreen composed so chat draft & scroll position survive PiP
    if (inPipMode && currentVideoId.isNotBlank()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            PlayerSurfaceHost(
                player = player,
                modifier = Modifier.fillMaxSize(),
            )
        }
        return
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
            musicVolume = controller.musicVolume,
            progress = progress,
            showReplay = controller.showReplay,
            availableQualities = controller.availableQualities,
            selectedQuality = controller.selectedQuality,
            activeQuality = controller.activeQuality,
            selectedAudioQuality = controller.selectedAudioQuality,
            activeAudioKbps = controller.activeAudioKbps,
            activeAudioCodec = controller.activeAudioCodec,
            isSpotifyTrack = isSpotifyTrack,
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
            onVolumeChange = {
                controller.userAdjustingVolume = true
                controller.setLocalMusicVolume(it)
            },
            onVolumeFinished = { controller.commitMusicVolume() },
            onToggleCaptions = { controller.toggleCaptions() },
            onToggleScaleMode = { controller.toggleScaleMode() },
            onSelectQuality = { controller.handleSelectQuality(it) },
            onSelectAudioQuality = { controller.handleSelectAudioQuality(it, isSpotifyTrack) },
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
            if (browseHolder.canGoBack) {
                browseHolder.goBack()
            } else {
                controller.tab = 1
            }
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
            .background(Wa.DarkBg),
    ) {
        val otherPeerName = peers.firstOrNull { it.id != vm.clientId }?.name?.takeIf { it.isNotBlank() }
        val headerTitle = otherPeerName ?: roomTitle.ifBlank { "Watch Party" }

        RoomHeader(
            title = headerTitle,
            connected = connected,
            connection = connection,
            peerCount = peers.size,
            voiceStatus = voiceManager.voiceStatus,
            showRetry = showRetryConnect,
            canPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && currentVideoId.isNotBlank(),
            canClearChat = messages.isNotEmpty(),
            onBack = { handleMinimizeOrLeave() },
            onRetryConnect = { vm.retryConnection() },
            onEnterPip = { onEnterPip() },
            onClearChat = { showClearChatDialog = true },
        )

        if (!imeVisible || controller.tab == 0) {
            RoomTabs(
                tab = controller.tab,
                unreadCount = controller.unreadChatCount,
                onSelect = {
                    controller.tab = it
                    if (it == 1) controller.unreadChatCount = 0
                },
            )
        }

        if (controller.tab == 0) {
            BrowseScreen(
                holder = browseHolder,
                onLoadVideo = { id ->
                    vm.markYoutubeVideo(id)
                    vm.loadVideo(id)
                    controller.startLocalPlayback(id)
                    vm.addVideoSystemMessage(id, "You loaded")
                    controller.tab = 1
                },
                onAddToQueue = { id ->
                    vm.markYoutubeVideo(id)
                    when (vm.addToQueue(id)) {
                        MainViewModel.QueueAddResult.ADDED ->
                            vm.addVideoSystemMessage(id, "Added to queue")
                        MainViewModel.QueueAddResult.ALREADY_IN_QUEUE ->
                            vm.addSystemMessage("Song pehle se queue me hai")
                        MainViewModel.QueueAddResult.QUEUE_FULL ->
                            vm.addSystemMessage("Queue full hai (max ${vm.effectiveQueueCap()} songs)")
                    }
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
                onLoadSpotifyLink = { sp, fallbackTracks, fallbackTitle ->
                    vm.loadSpotifyLink(sp, fallbackTracks, fallbackTitle) { vid ->
                        controller.startLocalPlayback(vid)
                    }
                    controller.tab = 1
                },
                onAddSpotifyLinkToQueue = { sp, fallbackTracks, fallbackTitle ->
                    vm.addSpotifyToQueue(sp, fallbackTracks, fallbackTitle)
                },
                onLoadSpotifyTrackList = { tracks, label ->
                    vm.loadSpotifyTrackList(tracks, label) { vid ->
                        controller.startLocalPlayback(vid)
                    }
                    controller.tab = 1
                },
                onAddSpotifyTrackListToQueue = { tracks, label ->
                    vm.addSpotifyTrackListToQueue(tracks, label)
                },
                onLoadSpotifyTrack = { track ->
                    vm.loadSpotifyTrackMeta(track) { vid ->
                        controller.startLocalPlayback(vid)
                    }
                    controller.tab = 1
                },
                onAddSpotifyTrackToQueue = { track ->
                    vm.addSpotifyTrackMetaToQueue(track)
                },
                onLoadSearchSong = { song ->
                    vm.loadSearchMusicSong(song) { vid ->
                        controller.startLocalPlayback(vid)
                    }
                    controller.tab = 1
                },
                onAddSearchSongToQueue = { song ->
                    vm.addSearchMusicSongToQueue(song)
                },
            )
        } else {
            val currentSongTitle = videoTitles[currentVideoId]?.takeIf { it.isNotBlank() } ?: headerTitle
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Wa.DarkHeader)
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
            ) {
                if (!imeVisible || currentVideoId.isNotBlank()) {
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
                        musicVolume = controller.musicVolume,
                        progress = progress,
                        showReplay = controller.showReplay,
                        availableQualities = controller.availableQualities,
                        selectedQuality = controller.selectedQuality,
                        activeQuality = controller.activeQuality,
                        selectedAudioQuality = controller.selectedAudioQuality,
                        activeAudioKbps = controller.activeAudioKbps,
                        activeAudioCodec = controller.activeAudioCodec,
                        isSpotifyTrack = isSpotifyTrack,
                        zoomFill = controller.zoomFill,
                        captionsAvailable = controller.captionsAvailable,
                        captionsEnabled = controller.captionsEnabled,
                        playbackSpeed = controller.playbackSpeed,
                        tempBoost2x = controller.tempBoost2x,
                        videoQueue = videoQueue,
                        videoTitles = videoTitles,
                        floatingReactions = controller.floatingReactions,
                        compactForKeyboard = imeVisible,
                        showQueueStrip = !imeVisible,
                        onPrev = { controller.handlePrev() },
                        onNext = { controller.handleNext() },
                        onTogglePlay = { controller.togglePlay() },
                        onSkipBack10 = { controller.skipBy(-10.0) },
                        onSkipForward10 = { controller.skipBy(10.0) },
                        onToggleMute = { controller.toggleMute() },
                        onVolumeChange = {
                            controller.userAdjustingVolume = true
                            controller.setLocalMusicVolume(it)
                        },
                        onVolumeFinished = { controller.commitMusicVolume() },
                        onToggleCaptions = { controller.toggleCaptions() },
                        onToggleScaleMode = { controller.toggleScaleMode() },
                        onEnterFullscreen = { controller.isFullscreen = true },
                        onSelectQuality = { controller.handleSelectQuality(it) },
                        onSelectAudioQuality = { controller.handleSelectAudioQuality(it, isSpotifyTrack) },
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
                            vm.playFromQueue(vid)
                            controller.startLocalPlayback(vid)
                            vm.addVideoSystemMessage(vid, "Playing from queue")
                        },
                        onRemoveFromQueue = { vid ->
                            vm.removeFromQueue(vid)
                        },
                        onClearQueue = {
                            vm.clearQueue()
                            vm.addSystemMessage("Queue cleared")
                        },
                    )
                }

                if (!imeVisible) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Wa.DarkBg),
                    ) {
                        PlayerStatusBanner(
                            hasVideo = currentVideoId.isNotBlank(),
                            progress = progress,
                            playerStatus = controller.playerStatus,
                            onRetry = { player.retry() },
                        )

                        ReactionsBar(onReact = { vm.sendReaction(it) })

                        Spacer(Modifier.height(4.dp))
                    }
                }

                RoomChatSection(
                    messages = messages,
                    listState = listState,
                    chatInput = chatInput,
                    voiceEnabled = voiceManager.voiceEnabled,
                    voiceStatus = voiceManager.voiceStatus,
                    voiceMuted = voiceManager.selfMuted,
                    voiceBoostEnabled = voiceManager.voiceBoostEnabled,
                    remoteSpeaking = voiceManager.remoteSpeaking,
                    remoteVoiceName = voiceManager.remoteVoiceName,
                    voiceStatusText = voiceManager.statusMessage,
                    micPermissionError = micPermError,
                    onDismissMicError = {
                        micPermError = ""
                        voiceManager.clearError()
                    },
                    onRequestMicPermission = { ensureVoiceStarted() },
                    onMicButtonClick = { onMicButtonClick() },
                    onToggleVoiceMute = { voiceManager.toggleMute() },
                    onToggleVoiceBoost = { voiceManager.toggleVoiceBoost() },
                    onRetryVoice = { ensureVoiceStarted() },
                    onChatInputChange = { chatInput = it },
                    onSendChat = {
                        val text = chatInput.trim()
                        if (text.isNotBlank()) {
                            val yt = parseYoutubeMessageLink(text)
                            val sp = if (yt == null) SpotifyResolver.parseSpotifyLink(text) else null
                            if (yt != null) {
                                if (yt.playlistId != null) {
                                    vm.loadPlaylist(yt.playlistId, yt.videoId) { vid ->
                                        controller.startLocalPlayback(vid)
                                    }
                                } else if (yt.videoId != null) {
                                    vm.markYoutubeVideo(yt.videoId)
                                    vm.loadVideo(yt.videoId)
                                    controller.startLocalPlayback(yt.videoId)
                                    vm.addVideoSystemMessage(yt.videoId, "You loaded")
                                }
                                val extraMsg = text.replace(yt.matchedUrl, "").trim()
                                if (extraMsg.isNotBlank()) {
                                    vm.sendChat(extraMsg)
                                }
                            } else if (sp != null) {
                                vm.loadSpotifyLink(sp) { vid ->
                                    controller.startLocalPlayback(vid)
                                }
                                val extraMsg = text.replace(sp.matchedUrl, "").trim()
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
    voiceStatus: VoiceStatus,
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
            .statusBarsPadding()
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
                val voiceTag = when (voiceStatus) {
                    VoiceStatus.CONNECTED -> " · Voice Live"
                    VoiceStatus.CONNECTING -> " · Voice connecting…"
                    VoiceStatus.WAITING_FRIEND -> " · Mic ON"
                    else -> ""
                }
                Text(
                    text = when {
                        friendHere -> "$peerCount people in room$voiceTag"
                        connected -> "Waiting for friend…$voiceTag"
                        else -> connection
                    },
                    color = when {
                        voiceStatus == VoiceStatus.CONNECTED -> Wa.Green
                        friendHere -> Wa.Green
                        connected -> Wa.DarkMuted
                        else -> Wa.Red
                    },
                    fontSize = 12.sp,
                    fontFamily = FontFamily.SansSerif,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
    zoomFill: Boolean,
    captionsAvailable: Boolean,
    captionsEnabled: Boolean,
    playbackSpeed: Float,
    tempBoost2x: Boolean,
    videoQueue: List<String>,
    videoTitles: Map<String, String>,
    floatingReactions: List<FloatingReaction>,
    compactForKeyboard: Boolean = false,
    showQueueStrip: Boolean = true,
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
    onEnterFullscreen: () -> Unit,
    onSelectQuality: (Int) -> Unit,
    onSelectAudioQuality: (Int) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSetTempBoost2x: (Boolean) -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    onReplay: () -> Unit,
    onPlayFromQueue: (String) -> Unit,
    onRemoveFromQueue: (String) -> Unit,
    onClearQueue: () -> Unit = {},
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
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
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (compactForKeyboard) {
                                Modifier.height(116.dp)
                            } else {
                                Modifier.aspectRatio(16f / 9f)
                            }
                        ),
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
                            musicVolume = musicVolume,
                            isFullscreen = false,
                            progress = progress,
                            availableQualities = availableQualities,
                            selectedQuality = selectedQuality,
                            activeQuality = activeQuality,
                            selectedAudioQuality = selectedAudioQuality,
                            activeAudioKbps = activeAudioKbps,
                            activeAudioCodec = activeAudioCodec,
                            isSpotifyTrack = isSpotifyTrack,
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
                            onToggleFullscreen = onEnterFullscreen,
                            onSelectQuality = onSelectQuality,
                            onSelectAudioQuality = onSelectAudioQuality,
                            onSelectSpeed = onSelectSpeed,
                            onSetTempBoost2x = onSetTempBoost2x,
                            onSeekChange = onSeekChange,
                            onSeekFinished = onSeekFinished,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = showQueueStrip && videoQueue.isNotEmpty(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Box(modifier = Modifier.fillMaxWidth().background(Wa.DarkBg)) {
                    QueueStrip(
                        videoQueue = videoQueue,
                        videoTitles = videoTitles,
                        onPlayFromQueue = onPlayFromQueue,
                        onRemoveFromQueue = onRemoveFromQueue,
                        onClearQueue = onClearQueue,
                    )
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
    if (!hasVideo || playerStatus.isBlank()) return
    val infoOnly = playerStatus.contains("load ho rahi", ignoreCase = true) ||
        playerStatus.contains("reconnect ho rahi", ignoreCase = true) ||
        playerStatus.contains("retry ho rahi", ignoreCase = true)
    if (infoOnly && progress.duration > 0.0) return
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
                    .hyperClickable(pressedScale = 0.90f, haptic = true) {
                        onReact(emoji)
                    }
                    .clip(RoundedCornerShape(17.dp))
                    .background(Wa.DarkCard)
                    .border(1.dp, Wa.DarkLine, RoundedCornerShape(17.dp)),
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
    voiceEnabled: Boolean,
    voiceStatus: VoiceStatus,
    voiceMuted: Boolean,
    voiceBoostEnabled: Boolean,
    remoteSpeaking: Boolean,
    remoteVoiceName: String,
    voiceStatusText: String,
    micPermissionError: String,
    onDismissMicError: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onMicButtonClick: () -> Unit,
    onToggleVoiceMute: () -> Unit,
    onToggleVoiceBoost: () -> Unit,
    onRetryVoice: () -> Unit,
    onChatInputChange: (String) -> Unit,
    onSendChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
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

        VoiceStatusStrip(
            voiceEnabled = voiceEnabled,
            voiceStatus = voiceStatus,
            voiceMuted = voiceMuted,
            voiceBoostEnabled = voiceBoostEnabled,
            remoteSpeaking = remoteSpeaking,
            remoteVoiceName = remoteVoiceName,
            voiceStatusText = voiceStatusText,
            micPermissionError = micPermissionError,
            onDismissError = onDismissMicError,
            onRequestMicPermission = onRequestMicPermission,
            onToggleMute = onToggleVoiceMute,
            onToggleVoiceBoost = onToggleVoiceBoost,
            onRetryVoice = onRetryVoice,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Wa.DarkHeader)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VoiceMicButton(
                voiceEnabled = voiceEnabled,
                voiceStatus = voiceStatus,
                voiceMuted = voiceMuted,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onMicButtonClick()
                },
            )
            Spacer(Modifier.width(8.dp))
            Box(modifier = Modifier.weight(1f)) {
                WaTextField(
                    value = chatInput,
                    onValueChange = onChatInputChange,
                    placeholder = "Message, YouTube or Spotify link",
                    dark = true,
                    height = 48.dp,
                    cornerRadius = 24.dp,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSendChat() }),
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .hyperClickable(enabled = chatInput.isNotBlank(), pressedScale = 0.90f, onClick = onSendChat)
                    .clip(CircleShape)
                    .background(if (chatInput.isNotBlank()) Wa.Green else Wa.DarkLine),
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
private fun VoiceMicButton(
    voiceEnabled: Boolean,
    voiceStatus: VoiceStatus,
    voiceMuted: Boolean,
    onClick: () -> Unit,
) {
    val pulseTransition = rememberInfiniteTransition(label = "micPulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(780),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "micPulseAlpha",
    )

    val isLive = voiceEnabled && voiceStatus == VoiceStatus.CONNECTED
    val isConnectingOrWaiting = voiceEnabled && !isLive && voiceStatus != VoiceStatus.ERROR
    val isError = voiceStatus == VoiceStatus.ERROR
    val bgColor = when {
        voiceEnabled && voiceMuted -> Color(0xFF3E1822)
        isError -> Color(0xFF3E1822)
        isLive -> Wa.Green
        isConnectingOrWaiting -> Wa.Green.copy(alpha = 0.20f)
        else -> Wa.DarkCard
    }
    val borderColor = when {
        voiceEnabled && voiceMuted -> Wa.Red
        isError -> Wa.Red
        isLive -> Wa.Green
        isConnectingOrWaiting -> Wa.Green.copy(alpha = pulseAlpha)
        else -> Wa.DarkLine
    }
    val iconColor = when {
        voiceEnabled && voiceMuted -> Color(0xFFFF8AA1)
        isError -> Color(0xFFFF8AA1)
        isLive -> Color.White
        isConnectingOrWaiting -> Wa.Green
        else -> Wa.DarkText
    }

    Box(
        modifier = Modifier
            .size(48.dp)
            .hyperClickable(pressedScale = 0.90f, haptic = false, onClick = onClick)
            .shadow(if (isLive) 6.dp else 2.dp, CircleShape)
            .clip(CircleShape)
            .background(bgColor)
            .border(1.5.dp, borderColor, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        MicVectorIcon(
            color = iconColor,
            muted = voiceEnabled && voiceMuted,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun VoiceStatusStrip(
    voiceEnabled: Boolean,
    voiceStatus: VoiceStatus,
    voiceMuted: Boolean,
    voiceBoostEnabled: Boolean,
    remoteSpeaking: Boolean,
    remoteVoiceName: String,
    voiceStatusText: String,
    micPermissionError: String,
    onDismissError: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleVoiceBoost: () -> Unit,
    onRetryVoice: () -> Unit,
) {
    val hasPermError = micPermissionError.isNotBlank()
    val hasVoiceError = voiceStatus == VoiceStatus.ERROR && voiceStatusText.isNotBlank()
    val visible = hasPermError || hasVoiceError || voiceEnabled
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        if (hasPermError) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF281219))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = micPermissionError,
                    color = Color(0xFFFF9DB0),
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.SansSerif,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Wa.Green)
                        .clickable(onClick = onRequestMicPermission)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("Allow", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Wa.DarkCard)
                        .clickable(onClick = onDismissError)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("OK", color = Wa.DarkText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        } else if (hasVoiceError) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF281219))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(online = false, size = 8.dp, color = Wa.Red)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = voiceStatusText,
                    color = Color(0xFFFF9DB0),
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.SansSerif,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Wa.Green)
                        .clickable(onClick = onRetryVoice)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("Retry", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else if (voiceEnabled) {
            val isLive = voiceStatus == VoiceStatus.CONNECTED
            val dotColor = when {
                voiceMuted -> Wa.Red
                isLive -> Wa.Green
                else -> Wa.Amber
            }
            val friendLabel = remoteVoiceName.ifBlank { "Friend" }
            val label = when {
                isLive && remoteSpeaking -> "🔊 $friendLabel speaking…"
                isLive && voiceMuted -> "Voice Live ($friendLabel) · Muted"
                voiceMuted -> "Mic Muted"
                voiceStatusText.isNotBlank() -> voiceStatusText
                isLive -> "Voice Live · $friendLabel"
                else -> "Mic ON"
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (isLive && remoteSpeaking) Color(0xFF103127) else Color(0xFF0E221D))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(online = isLive && !voiceMuted, size = 8.dp, color = dotColor)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = label,
                    color = if (isLive && remoteSpeaking) Wa.Green else Wa.DarkText,
                    fontSize = 12.sp,
                    fontWeight = if (isLive && remoteSpeaking) FontWeight.Bold else FontWeight.Medium,
                    fontFamily = FontFamily.SansSerif,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (voiceBoostEnabled) Wa.Green.copy(alpha = 0.22f) else Wa.DarkCard)
                        .border(
                            1.dp,
                            if (voiceBoostEnabled) Wa.Green.copy(alpha = 0.7f) else Wa.DarkLine,
                            RoundedCornerShape(8.dp),
                        )
                        .clickable(onClick = onToggleVoiceBoost)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (voiceBoostEnabled) "Boost ON" else "Boost",
                        color = if (voiceBoostEnabled) Wa.Green else Wa.DarkMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (voiceMuted) Wa.Red.copy(alpha = 0.24f) else Wa.DarkCard)
                        .border(1.dp, if (voiceMuted) Wa.Red else Wa.DarkLine, RoundedCornerShape(8.dp))
                        .clickable(onClick = onToggleMute)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (voiceMuted) "Unmute" else "Mute",
                        color = if (voiceMuted) Color(0xFFFF8AA1) else Wa.DarkText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            }
        }
    }
}

@Composable
private fun MicVectorIcon(
    color: Color,
    muted: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = (w * 0.105f).coerceAtLeast(1.8f)

        // Capsule mic head
        val headW = w * 0.34f
        val headH = h * 0.48f
        val headLeft = (w - headW) / 2f
        val headTop = h * 0.11f
        drawRoundRect(
            color = color,
            topLeft = Offset(headLeft, headTop),
            size = Size(headW, headH),
            cornerRadius = CornerRadius(headW / 2f, headW / 2f),
        )

        // Cradle arc around mic head
        val arcW = w * 0.56f
        val arcH = h * 0.42f
        val arcLeft = (w - arcW) / 2f
        val arcTop = h * 0.27f
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(arcLeft, arcTop),
            size = Size(arcW, arcH),
            style = Stroke(width = strokeW, cap = StrokeCap.Round),
        )

        // Vertical stem & base foot
        val cx = w / 2f
        val stemTop = arcTop + arcH
        val baseY = h * 0.87f
        drawLine(
            color = color,
            start = Offset(cx, stemTop),
            end = Offset(cx, baseY),
            strokeWidth = strokeW,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(w * 0.34f, baseY),
            end = Offset(w * 0.66f, baseY),
            strokeWidth = strokeW,
            cap = StrokeCap.Round,
        )

        if (muted) {
            drawLine(
                color = color,
                start = Offset(w * 0.18f, h * 0.16f),
                end = Offset(w * 0.82f, h * 0.84f),
                strokeWidth = strokeW * 1.15f,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun ChatMessageRow(msg: ChatMsg) {
    if (msg.name == "System") {
        val isJoined = msg.text.startsWith("✅")
        val isCancelled = msg.text.startsWith("❌")
        val pillBg = when {
            isJoined -> Wa.Green.copy(alpha = 0.2f)
            isCancelled -> Color(0xFFEF5350).copy(alpha = 0.2f)
            else -> Wa.DarkLine.copy(alpha = 0.7f)
        }
        val pillTextColor = when {
            isJoined -> Color(0xFF8EF0CE)
            isCancelled -> Color(0xFFFFB4B4)
            else -> Wa.DarkMuted
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(pillBg)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                Text(
                    msg.text,
                    color = pillTextColor,
                    fontSize = 11.sp,
                    fontWeight = if (isJoined || isCancelled) FontWeight.SemiBold else FontWeight.Normal,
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
