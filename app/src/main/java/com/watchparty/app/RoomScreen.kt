package com.watchparty.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import com.watchparty.app.core.chat.ChatProtocol
import com.watchparty.app.core.chat.ChatWallpaper
import com.watchparty.app.core.drive.GoogleDriveManager
import com.watchparty.app.core.voice.VoiceNoteEngine
import com.watchparty.app.feature.chat.ChatWallpaperBackdrop
import com.watchparty.app.feature.chat.EditMessageDialog
import com.watchparty.app.feature.chat.MessageActionSheet
import com.watchparty.app.feature.chat.MessageReactionsRow
import com.watchparty.app.feature.chat.MessageTickIcon
import com.watchparty.app.feature.chat.RoomInfoAndMediaSheet
import com.watchparty.app.feature.chat.RoomSearchBar
import com.watchparty.app.feature.chat.VoiceNoteBubble
import com.watchparty.app.feature.chat.VoiceRecordBar
import com.watchparty.app.feature.drive.GoogleDriveSheet
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.launch
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.compose.ui.text.TextStyle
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
import java.util.Calendar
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

private val CHAT_TIME_FMT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
}

private fun chatTime(ts: Long): String =
    CHAT_TIME_FMT.get()?.format(Date(ts)) ?: ""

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
    val relatedVideos by vm.relatedVideos.collectAsState()
    val peerTypingName by vm.peerTypingName.collectAsState()
    val roomMetaMap by vm.roomMetaMap.collectAsState()
    val starredMessages by vm.starredMessages.collectAsState()
    val loadingHistoryMsgId by vm.loadingHistoryMsgId.collectAsState()
    val globalWallpaperId by vm.chatWallpaperIdFlow.collectAsState()
    val googleAccount by vm.googleAccount.collectAsState()
    val driveState by vm.driveState.collectAsState()
    val isDriveTrack = GoogleDriveManager.isDriveVideoKey(currentVideoId)
    val isSpotifyTrack = !isDriveTrack && currentVideoId.isNotBlank() && currentVideoId in spotifyVideoIds
    val roomMeta = roomMetaMap[controller.roomCode]
    val effectiveWallpaperId = roomMeta?.wallpaperId?.takeIf { it >= 0 } ?: globalWallpaperId
    val chatWallpaper = remember(effectiveWallpaperId) { ChatWallpaper.fromId(effectiveWallpaperId) }
    val friendEmailForRoom = remember(controller.roomCode, roomMeta) { roomMeta?.friendEmail.orEmpty() }

    LaunchedEffect(currentVideoId) {
        vm.prefetchRelatedVideos(currentVideoId)
    }

    val canAutoplayRecommended = remember(peers, controller.leaderId, vm.clientId) {
        val friendOnline = peers.any { it.id != vm.clientId }
        controller.leaderId.isBlank() || controller.leaderId == vm.clientId || !friendOnline
    }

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
    var showAudioMixerSheet by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showAddSongSheet by remember { mutableStateOf(false) }
    var showDriveSheet by remember { mutableStateOf(false) }
    var showRoomInfoSheet by remember { mutableStateOf(false) }
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var reactionsExpanded by remember { mutableStateOf(true) }
    var selectedActionMsg by remember { mutableStateOf<ChatMsg?>(null) }
    var editingMsg by remember { mutableStateOf<ChatMsg?>(null) }
    var replyingTo by remember { mutableStateOf<ChatMsg?>(null) }
    var chatInput by remember { mutableStateOf("") }
    var micPermError by remember { mutableStateOf("") }
    var micPermPermanentlyDenied by remember { mutableStateOf(false) }
    var micPermRequested by remember { mutableStateOf(false) }

    val voiceNoteEngine = remember(context) { VoiceNoteEngine(context) }
    DisposableEffect(voiceNoteEngine) {
        voiceNoteEngine.onAutoStop = { rec ->
            if (rec != null) {
                vm.sendVoiceNote(rec.durationSec, rec.filePath)
                Toast.makeText(context, "Max 3 min voice note sent", Toast.LENGTH_SHORT).show()
            }
        }
        onDispose {
            voiceNoteEngine.onAutoStop = null
            voiceNoteEngine.release()
        }
    }
    val vnRecording by voiceNoteEngine.recording.collectAsState()
    val vnElapsedSec by voiceNoteEngine.recordingElapsedSec.collectAsState()
    val vnLiveAmp by voiceNoteEngine.liveAmplitude.collectAsState()
    val vnPlayingPath by voiceNoteEngine.playingPath.collectAsState()
    val vnPlayProgress by voiceNoteEngine.playbackProgress.collectAsState()
    val vnPlaySpeed by voiceNoteEngine.playbackSpeed.collectAsState()

    fun playPastedLink(rawText: String): Boolean {
        val text = rawText.trim()
        val yt = parseYoutubeMessageLink(text)
        val sp = if (yt == null) SpotifyResolver.parseSpotifyLink(text) else null
        val gd = if (yt == null && sp == null) GoogleDriveManager.parseDriveLink(text) else null
        return if (yt != null) {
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
            true
        } else if (sp != null) {
            vm.loadSpotifyLink(sp) { vid ->
                controller.startLocalPlayback(vid)
            }
            true
        } else if (gd != null) {
            val vid = vm.playDriveLinkId(gd.fileId)
            controller.startLocalPlayback(vid)
            true
        } else {
            false
        }
    }

    fun queuePastedLink(rawText: String): Boolean {
        val text = rawText.trim()
        val yt = parseYoutubeMessageLink(text)
        val sp = if (yt == null) SpotifyResolver.parseSpotifyLink(text) else null
        val gd = if (yt == null && sp == null) GoogleDriveManager.parseDriveLink(text) else null
        return if (yt != null) {
            if (yt.playlistId != null) {
                vm.addPlaylistToQueue(yt.playlistId, yt.videoId)
            } else if (yt.videoId != null) {
                vm.markYoutubeVideo(yt.videoId)
                when (vm.addToQueue(yt.videoId)) {
                    MainViewModel.QueueAddResult.ADDED ->
                        vm.addVideoSystemMessage(yt.videoId, "Added to queue")
                    MainViewModel.QueueAddResult.ALREADY_IN_QUEUE ->
                        vm.addSystemMessage("Song is already in the queue")
                    MainViewModel.QueueAddResult.QUEUE_FULL ->
                        vm.addSystemMessage("Queue is full (max ${vm.effectiveQueueCap()} songs)")
                }
            }
            true
        } else if (sp != null) {
            vm.addSpotifyToQueue(sp)
            true
        } else if (gd != null) {
            vm.queueDriveLinkId(gd.fileId)
            true
        } else {
            false
        }
    }

    val voiceManager = controller.voiceManager
    fun requiredVoicePermissions(): Array<String> {
        val perms = ArrayList<String>(2)
        perms.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        return perms.toTypedArray()
    }

    fun openMicAppSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Throwable) {
        }
    }

    fun canStillAskMicPermission(): Boolean {
        val activity = context.findActivity() ?: return true
        return ActivityCompat.shouldShowRequestPermissionRationale(
            activity,
            Manifest.permission.RECORD_AUDIO,
        )
    }

    val voicePermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            micPermError = ""
            micPermPermanentlyDenied = false
            if (voiceManager.voiceEnabled) {
                voiceManager.refreshAudioRouting()
            } else {
                voiceManager.setVoiceCallEnabled(true)
            }
        } else {
            val blocked = micPermRequested && !canStillAskMicPermission()
            micPermPermanentlyDenied = blocked
            micPermError = if (blocked) {
                "Microphone blocked · Enable it in App Settings"
            } else {
                "Allow Microphone & Bluetooth audio permissions for clear voice"
            }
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
            micPermPermanentlyDenied = false
            voiceManager.setVoiceCallEnabled(true)
            if (missingVoicePerms.isNotEmpty()) {
                voicePermLauncher.launch(missingVoicePerms.toTypedArray())
            }
        } else if (micPermRequested && !canStillAskMicPermission()) {
            // Android stopped showing the permission dialog after repeated denials.
            micPermPermanentlyDenied = true
            micPermError = "Microphone blocked · Enable it in App Settings"
        } else {
            micPermRequested = true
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
                if (event == Lifecycle.Event.ON_RESUME) {
                    vm.refresh()
                    if (micPermError.isNotBlank() &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        micPermError = ""
                        micPermPermanentlyDenied = false
                        if (!voiceManager.voiceEnabled) ensureVoiceStarted()
                    }
                }
            }
            owner.lifecycle.addObserver(obs)
            onDispose { owner.lifecycle.removeObserver(obs) }
        }
    }

    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0

    val filteredChatMessages = remember(messages, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.US)
        if (q.isBlank()) messages
        else messages.filter {
            !it.deleted && (
                it.text.lowercase(Locale.US).contains(q) ||
                    it.name.lowercase(Locale.US).contains(q)
                )
        }
    }
    val chatEntries = remember(filteredChatMessages) { buildChatEntries(filteredChatMessages) }
    val lastMessageId = messages.lastOrNull()?.id
    LaunchedEffect(lastMessageId, chatEntries.size, controller.tab, controller.isFullscreen, inPipMode, imeVisible) {
        if (!inPipMode && !controller.isFullscreen && controller.tab == 1) {
            vm.markRoomChatRead()
            if (chatEntries.isNotEmpty() && searchQuery.isBlank()) {
                listState.animateScrollToItem(chatEntries.lastIndex)
            }
        }
    }
    LaunchedEffect(controller.unreadChatCount, controller.roomCode) {
        vm.updateRoomUnreadCount(controller.roomCode, controller.unreadChatCount)
    }

    fun playRecommendedVideo(video: YoutubeResolver.RelatedVideo, isAutoplay: Boolean) {
        if (video.title.isNotBlank()) {
            vm.cacheVideoTitle(video.videoId, video.title)
        }
        vm.markYoutubeVideo(video.videoId)
        vm.loadVideo(video.videoId)
        controller.startLocalPlayback(video.videoId)
        vm.addVideoSystemMessage(
            video.videoId,
            if (isAutoplay) "Autoplay next" else "Playing recommended",
        )
    }

    fun queueRecommendedVideo(video: YoutubeResolver.RelatedVideo) {
        if (video.title.isNotBlank()) {
            vm.cacheVideoTitle(video.videoId, video.title)
        }
        vm.markYoutubeVideo(video.videoId)
        when (vm.addToQueue(video.videoId)) {
            MainViewModel.QueueAddResult.ADDED ->
                vm.addVideoSystemMessage(video.videoId, "Added to queue")
            MainViewModel.QueueAddResult.ALREADY_IN_QUEUE ->
                vm.addSystemMessage("Already in queue")
            MainViewModel.QueueAddResult.QUEUE_FULL ->
                vm.addSystemMessage("Queue is full (max ${vm.effectiveQueueCap()} songs)")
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
            relatedVideos = relatedVideos,
            canAutoplay = canAutoplayRecommended,
            onPlayRecommended = { rec, auto -> playRecommendedVideo(rec, auto) },
            onReact = { vm.sendReaction(it) },
            onExitFullscreen = { controller.isFullscreen = false },
            accentColor = Wa.Accent,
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
        } else if (showSearchBar || searchQuery.isNotBlank()) {
            showSearchBar = false
            searchQuery = ""
        } else {
            handleMinimizeOrLeave()
        }
    }

    SystemBars(light = false, color = Color(0xFF0E1622))

    val connected = connection == "Connected"
    val showRetryConnect = connection == "Connection error" || connection == "Reconnecting…"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .ambientAuroraBackground(
                playing = currentVideoId.isNotBlank() && !controller.paused,
                crossfading = controller.crossfadeActive,
            ),
    ) {
        val otherPeerName = peers.firstOrNull { it.id != vm.clientId }?.name?.takeIf { it.isNotBlank() }
        val headerTitle = otherPeerName ?: roomTitle.ifBlank { "Watch Party" }

        RoomHeader(
            title = headerTitle,
            connected = connected,
            connection = connection,
            peerCount = peers.size,
            typingName = peerTypingName,
            voiceStatus = voiceManager.voiceStatus,
            voiceMuted = voiceManager.selfMuted,
            remoteSpeaking = voiceManager.remoteSpeaking,
            microSyncActive = controller.microSyncActive,
            mixerHighlight = voiceManager.voiceEnabled || controller.crossfadeMode != CrossfadeMode.OFF,
            showRetry = showRetryConnect,
            canPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && currentVideoId.isNotBlank(),
            onBack = { handleMinimizeOrLeave() },
            onHeaderClick = { showRoomInfoSheet = true },
            onToggleSearch = {
                showSearchBar = !showSearchBar
                if (!showSearchBar) searchQuery = ""
            },
            onRetryConnect = { vm.retryConnection() },
            onOpenMixer = { showAudioMixerSheet = true },
            onEnterPip = { onEnterPip() },
        )

        RoomSearchBar(
            visible = showSearchBar && controller.tab == 1,
            query = searchQuery,
            matchCount = filteredChatMessages.size,
            accentColor = Wa.Accent,
            onQueryChange = { searchQuery = it.take(80) },
            onClose = {
                showSearchBar = false
                searchQuery = ""
            },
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

        AnimatedContent(
            targetState = controller.tab,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            transitionSpec = {
                (fadeIn(tween(180)) + scaleIn(initialScale = 0.985f, animationSpec = tween(180))) togetherWith
                    fadeOut(tween(130))
            },
            label = "roomTabContent",
        ) { activeTab ->
            if (activeTab == 0) {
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
                                vm.addSystemMessage("Song is already in the queue")
                            MainViewModel.QueueAddResult.QUEUE_FULL ->
                                vm.addSystemMessage("Queue is full (max ${vm.effectiveQueueCap()} songs)")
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
                        .fillMaxSize()
                        .background(Color.Transparent)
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
                            crossfadeActive = controller.crossfadeActive,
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
                        showQueueStrip = false,
                        onOpenAddSong = { showAddSongSheet = true },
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
                        relatedVideos = relatedVideos,
                        canAutoplay = canAutoplayRecommended,
                        onPlayRecommended = { rec, auto -> playRecommendedVideo(rec, auto) },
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
                            .background(Color.Transparent),
                    ) {
                        NowPlayingActionStrip(
                            hasVideo = currentVideoId.isNotBlank(),
                            playing = currentVideoId.isNotBlank() && !controller.paused,
                            songTitle = currentSongTitle,
                            isSpotifyTrack = isSpotifyTrack,
                            isDriveTrack = isDriveTrack,
                            crossfadeActive = controller.crossfadeActive,
                            manualMixActive = controller.manualMixActive,
                            manualMixPos = controller.manualMixPos,
                            queueCount = videoQueue.size,
                            onOpenQueue = { showQueueSheet = true },
                            onOpenAddSong = { showAddSongSheet = true },
                            onOpenAudioMixer = { showAudioMixerSheet = true },
                        )

                        PlayerStatusBanner(
                            hasVideo = currentVideoId.isNotBlank(),
                            progress = progress,
                            playerStatus = controller.playerStatus,
                            onRetry = { player.retry() },
                            onOpenYoutubeSignIn = {
                                controller.tab = 0
                                browseHolder.openYoutubeSignIn()
                            },
                            onOpenGoogleDrive = { showDriveSheet = true },
                        )

                        ReactionsBar(
                            expanded = reactionsExpanded,
                            onToggleExpanded = { reactionsExpanded = !reactionsExpanded },
                            onReact = { vm.sendReaction(it) },
                        )
                    }
                }

                RoomChatSection(
                    chatEntries = chatEntries,
                    listState = listState,
                    chatInput = chatInput,
                    replyingTo = replyingTo,
                    wallpaper = chatWallpaper,
                    vnRecording = vnRecording,
                    vnElapsedSec = vnElapsedSec,
                    vnLiveAmp = vnLiveAmp,
                    vnPlayingPath = vnPlayingPath,
                    vnPlayProgress = vnPlayProgress,
                    vnPlaySpeed = vnPlaySpeed,
                    loadingHistoryMsgId = loadingHistoryMsgId,
                    voiceEnabled = voiceManager.voiceEnabled,
                    voiceStatus = voiceManager.voiceStatus,
                    voiceMuted = voiceManager.selfMuted,
                    remoteSpeaking = voiceManager.remoteSpeaking,
                    remoteAudioLevel = voiceManager.remoteAudioLevel,
                    remoteVoiceName = voiceManager.remoteVoiceName,
                    voiceStatusText = voiceManager.statusMessage,
                    micPermissionError = micPermError,
                    micPermissionBlocked = micPermPermanentlyDenied,
                    onDismissMicError = {
                        micPermError = ""
                        micPermPermanentlyDenied = false
                        voiceManager.clearError()
                    },
                    onRequestMicPermission = {
                        if (micPermPermanentlyDenied) openMicAppSettings() else ensureVoiceStarted()
                    },
                    onMicButtonClick = { onMicButtonClick() },
                    onOpenAddSong = { showAddSongSheet = true },
                    onOpenMixer = { showAudioMixerSheet = true },
                    onToggleVoiceMute = { voiceManager.toggleMute() },
                    onRetryVoice = { ensureVoiceStarted() },
                    onReplyToMessage = { replyingTo = it },
                    onLongPressMessage = { selectedActionMsg = it },
                    onToggleReaction = { msgId, emoji -> vm.sendReactionOnMessage(msgId, emoji) },
                    onPlaySongHistory = { msg ->
                        vm.playSongHistoryMessage(msg) { vid ->
                            controller.startLocalPlayback(vid)
                        }
                    },
                    onToggleVoiceNotePlay = { path -> voiceNoteEngine.togglePlayback(path) },
                    onCycleVoiceNoteSpeed = { voiceNoteEngine.cycleSpeed() },
                    onStartVoiceNoteRecord = {
                        val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                        if (!micOk) {
                            ensureVoiceStarted()
                        } else if (!voiceNoteEngine.startRecording()) {
                            Toast.makeText(context, "Unable to record voice note right now", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onCancelVoiceNoteRecord = { voiceNoteEngine.stopRecording(save = false) },
                    onSendVoiceNoteRecord = {
                        val rec = voiceNoteEngine.stopRecording(save = true)
                        if (rec != null) {
                            vm.sendVoiceNote(rec.durationSec, rec.filePath)
                        } else {
                            Toast.makeText(context, "Hold a little longer to record", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onClearReply = { replyingTo = null },
                    onChatInputChange = {
                        chatInput = it
                        vm.sendTypingState(it.isNotBlank())
                    },
                    onSendChat = {
                        val text = chatInput.trim()
                        if (text.isNotBlank()) {
                            val replyTarget = replyingTo
                            val yt = parseYoutubeMessageLink(text)
                            val sp = if (yt == null) SpotifyResolver.parseSpotifyLink(text) else null
                            val gd = if (yt == null && sp == null) GoogleDriveManager.parseDriveLink(text) else null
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
                                    vm.sendChat(formatChatWithReply(extraMsg, replyTarget))
                                }
                            } else if (sp != null) {
                                vm.loadSpotifyLink(sp) { vid ->
                                    controller.startLocalPlayback(vid)
                                }
                                val extraMsg = text.replace(sp.matchedUrl, "").trim()
                                if (extraMsg.isNotBlank()) {
                                    vm.sendChat(formatChatWithReply(extraMsg, replyTarget))
                                }
                            } else if (gd != null) {
                                val vid = vm.playDriveLinkId(gd.fileId)
                                controller.startLocalPlayback(vid)
                                val extraMsg = text.replace(gd.matchedUrl, "").trim()
                                if (extraMsg.isNotBlank()) {
                                    vm.sendChat(formatChatWithReply(extraMsg, replyTarget))
                                }
                            } else {
                                vm.sendChat(formatChatWithReply(text, replyTarget))
                            }
                            chatInput = ""
                            replyingTo = null
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        }
    }

    if (showAudioMixerSheet) {
        val mixCurrentTitle = videoTitles[currentVideoId]?.takeIf { it.isNotBlank() } ?: currentVideoId
        val mixNextVid = videoQueue.firstOrNull().orEmpty()
        val mixNextTitle = if (mixNextVid.isNotBlank()) {
            videoTitles[mixNextVid]?.takeIf { it.isNotBlank() }
                ?: GoogleDriveManager.getCachedTitle(mixNextVid)
                ?: mixNextVid
        } else ""
        AudioMixerBottomSheet(
            musicVolume = controller.musicVolume,
            musicMuted = controller.muted,
            voiceEnabled = voiceManager.voiceEnabled,
            voiceStatus = voiceManager.voiceStatus,
            voiceMuted = voiceManager.selfMuted,
            voiceGain = voiceManager.voiceGain,
            autoDuckEnabled = voiceManager.autoDuckEnabled,
            volumeNormalizationEnabled = controller.volumeNormalizationEnabled,
            crossfadeMode = controller.crossfadeMode,
            crossfadeSeconds = controller.crossfadeSeconds,
            djMixStyle = controller.djMixStyle,
            djBeatmatchEnabled = controller.djBeatmatchEnabled,
            djSmartSkipEnabled = controller.djSmartSkipEnabled,
            djBrakeEnabled = controller.djBrakeEnabled,
            remoteSpeaking = voiceManager.remoteSpeaking,
            remoteAudioLevel = voiceManager.remoteAudioLevel,
            remoteVoiceName = voiceManager.remoteVoiceName,
            voicePingMs = voiceManager.voicePingMs,
            bluetoothHeadsetConnected = voiceManager.bluetoothHeadsetConnected,
            bluetoothMicEnabled = voiceManager.bluetoothMicEnabled,
            onMusicVolumeChange = {
                controller.userAdjustingVolume = true
                controller.setLocalMusicVolume(it)
            },
            onMusicVolumeFinished = { controller.commitMusicVolume() },
            onToggleMusicMute = { controller.toggleMute() },
            onVoiceGainChange = { voiceManager.setVoiceGainLevel(it) },
            onToggleAutoDuck = { voiceManager.setAutoDuck(it) },
            onToggleBluetoothMic = { voiceManager.setBluetoothMic(it) },
            onToggleVolumeNormalization = { controller.setVolumeNormalization(it) },
            onSelectCrossfadeMode = { controller.setCrossfadeModePref(it) },
            onChangeCrossfadeSeconds = { controller.setCrossfadeSecondsPref(it) },
            onChangeCrossfadeSecondsFinished = { controller.commitCrossfadeSettings() },
            onSelectDjMixStyle = { controller.setDjMixStylePref(it) },
            onToggleDjBeatmatch = { controller.setDjBeatmatchPref(it) },
            onToggleDjSmartSkip = { controller.setDjSmartSkipPref(it) },
            onToggleDjBrake = { controller.setDjBrakePref(it) },
            manualMixCurrentTitle = mixCurrentTitle,
            manualMixNextVideoId = mixNextVid,
            manualMixNextTitle = mixNextTitle,
            manualMixActive = controller.manualMixActive,
            manualDeckBReady = controller.manualDeckBReady,
            manualDeckBPlaying = controller.manualDeckBPlaying,
            manualGliding = controller.manualGliding,
            manualCuePending = controller.manualCuePending,
            manualDeckBFailed = controller.manualDeckBFailed,
            manualMixPos = controller.manualMixPos,
            readDeckATimeMs = { controller.readDeckATimeMs() },
            readDeckBTimeMs = { controller.readDeckBTimeMs() },
            readDeckBpms = { controller.readDeckBpms() },
            onPrepareManualDeckB = { controller.prepareManualDeckB(mixNextVid) },
            onRetryManualDeckB = { controller.retryManualDeckB(mixNextVid) },
            onManualMixPosChange = { pos -> controller.setManualMixPosition(pos, mixNextVid) },
            onManualMixPosFinished = { controller.finishManualMix(mixNextVid) },
            onForceDropManualMix = { controller.forceDropManualMix(mixNextVid) },
            onToggleManualDeckBCue = { controller.toggleManualDeckBCue(mixNextVid) },
            onRestartManualDeckB = { controller.restartManualDeckB() },
            onStartManualMixAutoGlide = { sec -> controller.startManualMixAutoGlide(mixNextVid, sec) },
            onCancelManualMixGlide = { controller.cancelManualMixGlide() },
            onResetManualMix = { controller.resetManualMix() },
            onToggleVoiceMute = { voiceManager.toggleMute() },
            onEnableOrRetryVoice = { ensureVoiceStarted() },
            onDismiss = { showAudioMixerSheet = false },
        )
    }

    if (showQueueSheet) {
        val currentSongTitle = videoTitles[currentVideoId]?.takeIf { it.isNotBlank() } ?: currentVideoId
        QueueBottomSheet(
            currentVideoId = currentVideoId,
            currentSongTitle = currentSongTitle,
            isSpotifyTrack = isSpotifyTrack,
            playing = currentVideoId.isNotBlank() && !controller.paused,
            crossfadeActive = controller.crossfadeActive,
            videoQueue = videoQueue,
            videoTitles = videoTitles,
            spotifyVideoIds = spotifyVideoIds,
            relatedVideos = relatedVideos,
            onPlayFromQueue = { vid ->
                vm.playFromQueue(vid)
                controller.startLocalPlayback(vid)
                vm.addVideoSystemMessage(vid, "Playing from queue")
            },
            onRemoveFromQueue = { vid -> vm.removeFromQueue(vid) },
            onReorderQueue = { newOrder -> vm.reorderQueue(newOrder) },
            onClearQueue = {
                vm.clearQueue()
                vm.addSystemMessage("Queue cleared")
            },
            onPlayRecommended = { rec -> playRecommendedVideo(rec, false) },
            onQueueRecommended = { rec -> queueRecommendedVideo(rec) },
            onOpenAddSong = { showAddSongSheet = true },
            onDismiss = { showQueueSheet = false },
        )
    }

    if (showAddSongSheet) {
        UnifiedAddSongSheet(
            onPlayLink = { link ->
                playPastedLink(link)
                controller.tab = 1
            },
            onQueueLink = { link ->
                queuePastedLink(link)
            },
            onPlaySearchResult = { song ->
                vm.loadSearchMusicSong(song) { vid ->
                    controller.startLocalPlayback(vid)
                }
                controller.tab = 1
            },
            onQueueSearchResult = { song ->
                vm.addSearchMusicSongToQueue(song)
            },
            onPlayFeaturedPlaylist = { chart ->
                vm.loadSpotifyLink(chart.toParsedLink(), fallbackTitle = chart.title) { vid ->
                    controller.startLocalPlayback(vid)
                }
                controller.tab = 1
            },
            onOpenFullBrowse = { controller.tab = 0 },
            onOpenGoogleDrive = { showDriveSheet = true },
            onDismiss = { showAddSongSheet = false },
        )
    }

    if (showDriveSheet) {
        GoogleDriveSheet(
            state = driveState,
            firebaseSignedIn = googleAccount.signedIn,
            inRoom = true,
            accentColor = Wa.Accent,
            onConnectDrive = {
                val act = context.findActivity()
                if (act != null) {
                    vm.connectGoogleDrive(act) {
                        if (GoogleDriveManager.isDriveVideoKey(currentVideoId)) {
                            player.retry()
                        }
                    }
                } else {
                    Toast.makeText(context, "Unable to open Google sign-in right now", Toast.LENGTH_SHORT).show()
                }
            },
            onDisconnectDrive = { vm.disconnectGoogleDrive() },
            onRefresh = { vm.refreshDriveFiles() },
            onOpenFolder = { folder -> vm.openDriveFolder(folder) },
            onNavigateBreadcrumb = { idx -> vm.navigateDriveBreadcrumb(idx) },
            onSearchQueryChange = { q -> vm.setDriveSearchQuery(q) },
            onSearchSubmit = { q -> vm.searchDriveFiles(q) },
            onSelectFilter = { filter -> vm.setDriveFilter(filter) },
            onPlayFile = { file ->
                val vid = vm.playDriveFile(file)
                controller.startLocalPlayback(vid)
                controller.tab = 1
            },
            onQueueFile = { file ->
                val res = vm.queueDriveFile(file)
                val msg = when (res) {
                    MainViewModel.QueueAddResult.ADDED -> "Added ${file.name} to queue"
                    MainViewModel.QueueAddResult.ALREADY_IN_QUEUE -> "Already in queue"
                    MainViewModel.QueueAddResult.QUEUE_FULL -> "Queue is full"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            },
            onCreateFolder = { folderName, onDone -> vm.createDriveFolder(folderName, onDone) },
            onRenameFile = { file, newName, onDone -> vm.renameDriveFile(file, newName, onDone) },
            onShareFilePublic = { file, onDone -> vm.shareDriveFilePublic(file, onDone) },
            onShareFileToChat = { file, makePublic, onDone -> vm.shareDriveFileToChat(file, makePublic, onDone) },
            onBackupRoom = { onDone -> vm.backupActiveRoomToDrive(onDone) },
            onTrashFile = { file, onDone -> vm.trashDriveFile(file, onDone) },
            onDeleteFile = { file, onDone -> vm.deleteDriveFile(file, onDone) },
            onDismiss = {
                vm.clearDriveNotices()
                showDriveSheet = false
            },
        )
    }

    if (showClearChatDialog) {
        AlertDialog(
            onDismissRequest = { showClearChatDialog = false },
            shape = RoundedCornerShape(28.dp),
            containerColor = IosGlass.DarkSheet,
            titleContentColor = Color.White,
            textContentColor = Wa.DarkText,
            title = { Text("Clear chat?") },
            text = { Text("Previous messages in this room will be cleared on both devices.") },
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
                    Text("Cancel", color = Wa.DarkMuted)
                }
            },
        )
    }

    val actionTarget = selectedActionMsg
    if (actionTarget != null) {
        val parsedAction = remember(actionTarget.id, actionTarget.text) { parseQuotedChatMessage(actionTarget.text) }
        MessageActionSheet(
            msg = actionTarget,
            accentColor = Wa.Accent,
            onReact = { emoji -> vm.sendReactionOnMessage(actionTarget.id, emoji) },
            onReply = {
                replyingTo = actionTarget
                controller.tab = 1
            },
            onCopy = {
                try {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Message", parsedAction.body))
                    Toast.makeText(context, "Message copied", Toast.LENGTH_SHORT).show()
                } catch (_: Throwable) {
                }
            },
            onToggleStar = { vm.toggleStarMessage(actionTarget.id) },
            onEdit = { editingMsg = actionTarget },
            onDelete = { vm.deleteChatMessage(actionTarget.id) },
            onDismiss = { selectedActionMsg = null },
        )
    }

    val editTarget = editingMsg
    if (editTarget != null) {
        EditMessageDialog(
            initialText = parseQuotedChatMessage(editTarget.text).body,
            onConfirm = { newText ->
                vm.editChatMessage(editTarget.id, newText)
                editingMsg = null
            },
            onDismiss = { editingMsg = null },
        )
    }

    if (showRoomInfoSheet) {
        val infoTitle = peers.firstOrNull { it.id != vm.clientId }?.name?.takeIf { it.isNotBlank() } ?: roomTitle.ifBlank { "Watch Party" }
        RoomInfoAndMediaSheet(
            roomTitle = infoTitle,
            roomCode = controller.roomCode,
            peerCount = peers.size,
            messages = messages,
            starredMessages = starredMessages,
            isMuted = roomMeta?.muted == true,
            wallpaperId = effectiveWallpaperId,
            accentColor = Wa.Accent,
            onCopyRoomCode = {
                try {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Room Code", controller.roomCode))
                    Toast.makeText(context, "Room code copied", Toast.LENGTH_SHORT).show()
                } catch (_: Throwable) {
                }
            },
            onToggleMute = {
                vm.toggleMuteRoom(controller.roomCode, !(roomMeta?.muted == true), infoTitle, friendEmailForRoom)
            },
            onSelectWallpaper = { wpId ->
                vm.setRoomWallpaper(controller.roomCode, wpId, infoTitle, friendEmailForRoom)
            },
            onPlayLink = { link ->
                playPastedLink(link)
                controller.tab = 1
            },
            onClearChat = { showClearChatDialog = true },
            onDismiss = { showRoomInfoSheet = false },
        )
    }
}

@Composable
private fun RoomHeader(
    title: String,
    connected: Boolean,
    connection: String,
    peerCount: Int,
    typingName: String = "",
    voiceStatus: VoiceStatus,
    voiceMuted: Boolean,
    remoteSpeaking: Boolean,
    microSyncActive: Boolean,
    mixerHighlight: Boolean,
    showRetry: Boolean,
    canPip: Boolean,
    onBack: () -> Unit,
    onHeaderClick: () -> Unit = {},
    onToggleSearch: () -> Unit = {},
    onRetryConnect: () -> Unit,
    onOpenMixer: () -> Unit,
    onEnterPip: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Transparent)
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IosGlassCircleIcon(
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "Back",
            onClick = onBack,
            dark = true,
            tint = Wa.DarkText,
            size = 36.dp,
            iconSize = 18.dp,
        )
        Spacer(Modifier.width(8.dp))
        Box(modifier = Modifier.size(36.dp)) {
            InitialsAvatar(
                name = title,
                size = 34.dp,
                colors = listOf(Wa.Accent, Color(0xFF0B1016)),
                modifier = Modifier.align(Alignment.Center),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(11.dp)
                    .clip(CircleShape)
                    .background(IosGlass.DarkBg)
                    .padding(1.5.dp),
                contentAlignment = Alignment.Center,
            ) {
                StatusDot(
                    online = connected,
                    size = 8.dp,
                    color = when {
                        remoteSpeaking -> Wa.Accent
                        connected -> Wa.Green
                        else -> Wa.Red
                    },
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onHeaderClick)
                .padding(horizontal = 2.dp, vertical = 2.dp),
        ) {
            Text(
                text = title,
                color = Wa.DarkText,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Lock, contentDescription = null, tint = Wa.DarkMuted, modifier = Modifier.size(10.dp))
                Spacer(Modifier.width(4.dp))
                val friendHere = connected && peerCount > 1
                val voiceTag = when {
                    voiceMuted && (voiceStatus == VoiceStatus.CONNECTED || voiceStatus == VoiceStatus.WAITING_FRIEND) -> " · Muted"
                    voiceStatus == VoiceStatus.CONNECTED && remoteSpeaking -> " · Speaking"
                    voiceStatus == VoiceStatus.CONNECTED -> " · Live"
                    voiceStatus == VoiceStatus.CONNECTING -> " · Joining…"
                    voiceStatus == VoiceStatus.WAITING_FRIEND -> " · Ready"
                    else -> ""
                }
                val syncTag = if (microSyncActive && connected) " · Syncing" else ""
                Text(
                    text = when {
                        typingName.isNotBlank() -> "$typingName is typing…"
                        friendHere -> "$peerCount in room$voiceTag$syncTag"
                        connected -> "Waiting…$voiceTag"
                        else -> connection
                    },
                    color = when {
                        typingName.isNotBlank() -> Wa.Green
                        voiceMuted && (voiceStatus == VoiceStatus.CONNECTED || voiceStatus == VoiceStatus.WAITING_FRIEND) -> Wa.Amber
                        remoteSpeaking || microSyncActive -> Wa.Accent
                        voiceStatus == VoiceStatus.CONNECTED -> Wa.Green
                        friendHere -> Wa.Green
                        connected -> Wa.DarkMuted
                        else -> Wa.Red
                    },
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.SansSerif,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IosGlassCircleIcon(
            icon = Icons.Filled.Search,
            contentDescription = "Search chat",
            onClick = onToggleSearch,
            dark = true,
            tint = Wa.DarkMuted,
            size = 36.dp,
            iconSize = 18.dp,
        )
        Spacer(Modifier.width(6.dp))
        if (showRetry) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .hyperClickable(pressedScale = 0.92f, onClick = onRetryConnect)
                    .iosGlassSurface(
                        CircleShape,
                        dark = true,
                        accentBorder = Wa.Accent.copy(alpha = 0.44f),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = "Retry connection",
                    tint = Wa.Accent,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
        }
        // Compact Mixer icon button (saves ~45dp so room status never clips)
        Box(
            modifier = Modifier
                .size(36.dp)
                .hyperClickable(pressedScale = 0.92f, onClick = onOpenMixer)
                .iosGlassSurface(
                    CircleShape,
                    dark = true,
                    accentBorder = if (mixerHighlight) Wa.Accent else null,
                ),
            contentAlignment = Alignment.Center,
        ) {
            MixerVectorIcon(
                color = Wa.Accent,
                modifier = Modifier.size(18.dp),
            )
            if (mixerHighlight) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(Wa.Accent),
                )
            }
        }
        if (canPip) {
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .hyperClickable(pressedScale = 0.92f, onClick = onEnterPip)
                    .iosGlassSurface(CircleShape, dark = true),
                contentAlignment = Alignment.Center,
            ) {
                PipVectorIcon(
                    color = Wa.DarkText,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

@Composable
private fun RoomTabs(
    tab: Int,
    unreadCount: Int,
    onSelect: (Int) -> Unit,
) {
    val partyLabel = if (unreadCount > 0 && tab != 1) "Party · $unreadCount" else "Party"
    SlidingSegmentedTabs(
        labels = listOf("Browse", partyLabel),
        selectedIndex = tab,
        activeBg = Color(0x28FFFFFF),
        activeBorder = Wa.Accent.copy(alpha = 0.48f),
        activeTextColor = Color.White,
        inactiveTextColor = Wa.DarkMuted,
        trackBg = IosGlass.DarkGlass,
        trackBorder = Color(0x22FFFFFF),
        onSelect = onSelect,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        height = 36.dp,
        cornerRadius = 20.dp,
        fontSize = 13.sp,
    )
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
    crossfadeActive: Boolean = false,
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
    onOpenAddSong: () -> Unit = {},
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
    relatedVideos: List<YoutubeResolver.RelatedVideo> = emptyList(),
    canAutoplay: Boolean = true,
    onPlayRecommended: (YoutubeResolver.RelatedVideo, Boolean) -> Unit = { _, _ -> },
    onPlayFromQueue: (String) -> Unit,
    onRemoveFromQueue: (String) -> Unit,
    onClearQueue: () -> Unit = {},
) {
    val cfGlowAlpha = if (crossfadeActive) {
        val inf = rememberInfiniteTransition(label = "cfPlayerGlow")
        val a by inf.animateFloat(
            initialValue = 0.25f,
            targetValue = 0.85f,
            animationSpec = infiniteRepeatable(tween(780), RepeatMode.Reverse),
            label = "cfGlowAlpha",
        )
        a
    } else {
        0f
    }

    val videoShape = if (compactForKeyboard) RoundedCornerShape(0.dp) else RoundedCornerShape(18.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (compactForKeyboard) 0.dp else 10.dp)
            .clip(videoShape)
            .background(Color.Black)
            .border(
                width = if (crossfadeActive) 1.5.dp else 1.dp,
                color = if (crossfadeActive) Wa.Accent.copy(alpha = cfGlowAlpha) else Color(0x24FFFFFF),
                shape = videoShape,
            ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (currentVideoId.isBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xFF0E1622), IosGlass.DarkBg),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .iosGlassSurface(
                                    CircleShape,
                                    dark = true,
                                    accentBorder = Wa.Accent.copy(alpha = 0.34f),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = Wa.Accent,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Start your watch party",
                            color = Wa.DarkText,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.SansSerif,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = if (connected && peerCount > 1)
                                "Search songs or paste a YouTube / Spotify link"
                            else
                                "Pick a track — friend joins in live sync",
                            color = Wa.DarkMuted,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            fontFamily = FontFamily.SansSerif,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier
                                .hyperClickable(pressedScale = 0.94f, onClick = onOpenAddSong)
                                .clip(RoundedCornerShape(18.dp))
                                .background(Wa.Accent)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Filled.Add,
                                contentDescription = null,
                                tint = Wa.Accent.onAccentInk(),
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                "Add Song or Link",
                                color = Wa.Accent.onAccentInk(),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.SansSerif,
                            )
                        }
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
                        ReplayOverlay(
                            onReplay = onReplay,
                            relatedVideos = relatedVideos,
                            canAutoplay = canAutoplay,
                            onPlayRecommended = onPlayRecommended,
                            isFullscreen = false,
                            compact = compactForKeyboard,
                            accentColor = Wa.Accent,
                            modifier = Modifier.matchParentSize(),
                        )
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
                            accentColor = Wa.Accent,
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
                        accentColor = Wa.Accent,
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
                accentColor = Wa.Accent,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

@Composable
private fun NowPlayingActionStrip(
    hasVideo: Boolean,
    playing: Boolean,
    songTitle: String,
    isSpotifyTrack: Boolean,
    isDriveTrack: Boolean = false,
    crossfadeActive: Boolean,
    manualMixActive: Boolean = false,
    manualMixPos: Float = 0f,
    queueCount: Int,
    onOpenQueue: () -> Unit,
    onOpenAddSong: () -> Unit,
    onOpenAudioMixer: () -> Unit = {},
) {
    val djStyle by AppSettingsStore.djMixStyleFlow.collectAsState()
    val mixVisualActive = crossfadeActive || manualMixActive
    val eqColor = when {
        mixVisualActive -> Wa.Accent
        isDriveTrack -> Color(0xFF4285F4)
        isSpotifyTrack -> Color(0xFF1DB954)
        else -> Wa.Accent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .iosGlassSurface(
                shape = RoundedCornerShape(18.dp),
                dark = true,
                accentBorder = if (mixVisualActive) Wa.Accent else null,
            )
            .clickable(enabled = manualMixActive) { onOpenAudioMixer() }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasVideo) {
            AnimatedEqualizerBars(
                playing = playing,
                color = eqColor,
                barCount = 3,
                maxHeight = 14.dp,
                barWidth = 3.dp,
                barSpacing = 2.dp,
                crossfading = mixVisualActive,
            )
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Wa.DarkMuted),
            )
        }
        Spacer(Modifier.width(9.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (hasVideo) songTitle.ifBlank { "Now Playing" } else "Ready for music",
                color = Wa.DarkText,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = FontFamily.SansSerif,
            )
            Text(
                text = when {
                    !hasVideo -> "Tap + Add for YouTube, Spotify, or Drive"
                    manualMixActive && manualMixPos <= 0.01f -> "Cueing Deck B · Tap to adjust"
                    manualMixActive -> "Deck B mixed · ${(manualMixPos * 100f).toInt().coerceIn(0, 100)}% · Tap to adjust"
                    crossfadeActive -> "Mixing · ${DjMixStyle.label(djStyle)}"
                    isDriveTrack -> "Google Drive · Live Sync"
                    isSpotifyTrack -> "Spotify Sync · High Clarity"
                    else -> "YouTube Sync · Live"
                },
                color = if (mixVisualActive) Wa.Accent else Wa.DarkMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontFamily = FontFamily.SansSerif,
            )
        }
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .hyperClickable(pressedScale = 0.93f, onClick = onOpenQueue)
                .iosGlassSurface(
                    shape = RoundedCornerShape(12.dp),
                    dark = true,
                    accentBorder = if (queueCount > 0) Wa.Accent.copy(alpha = 0.36f) else null,
                )
                .padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            if (queueCount > 0) {
                AnimatedCounterText(
                    count = queueCount,
                    prefix = "Queue · ",
                    color = Wa.Accent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.SansSerif,
                )
            } else {
                Text(
                    text = "Queue",
                    color = Wa.DarkText,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.SansSerif,
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .hyperClickable(pressedScale = 0.93f, onClick = onOpenAddSong)
                .clip(RoundedCornerShape(12.dp))
                .background(Wa.Accent)
                .padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            Text(
                text = "+ Add",
                color = Wa.Accent.onAccentInk(),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.SansSerif,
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
    onOpenYoutubeSignIn: () -> Unit,
    onOpenGoogleDrive: () -> Unit = {},
) {
    if (!hasVideo || playerStatus.isBlank()) return
    val infoOnly = playerStatus.contains("loading", ignoreCase = true) ||
        playerStatus.contains("reconnecting", ignoreCase = true) ||
        playerStatus.contains("retrying", ignoreCase = true)
    if (infoOnly && progress.duration > 0.0) return
    val isDrivePrompt = playerStatus.contains("drive", ignoreCase = true)
    val isBlockMsg = !isDrivePrompt && (playerStatus.contains("block", ignoreCase = true) ||
        playerStatus.contains("sign-in", ignoreCase = true))
    val bannerBg = if (infoOnly) Color(0xFF0B1016).copy(alpha = 0.72f) else Color(0xFF281219)
    val bannerBorder = if (infoOnly) Color(0xFF24364E) else Wa.Red.copy(alpha = 0.45f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bannerBg)
            .border(1.dp, bannerBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = playerStatus,
            color = if (infoOnly) Wa.DarkMuted else Color(0xFFFFB0BE),
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            fontFamily = FontFamily.SansSerif,
            modifier = Modifier.weight(1f),
        )
        if (!infoOnly) {
            if (isDrivePrompt) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color(0xFF4285F4))
                        .clickable(onClick = onOpenGoogleDrive)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "Connect Drive",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            } else if (isBlockMsg) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color(0xFF20303C))
                        .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(9.dp))
                        .clickable(onClick = onOpenYoutubeSignIn)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "Sign-In",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(Wa.Accent)
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text("Retry", color = Wa.Accent.onAccentInk(), fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.SansSerif)
            }
        }
    }
}

private sealed interface ChatListEntry {
    val key: String
    data class DateHeader(override val key: String, val label: String) : ChatListEntry
    data class MessageItem(val msg: ChatMsg) : ChatListEntry {
        override val key: String get() = msg.id
    }
}

private val CHAT_DATE_FMT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
}

private fun formatChatDateLabel(tsMs: Long, todayCal: Calendar): String {
    val msgCal = Calendar.getInstance().apply { timeInMillis = tsMs }
    val sameDay = msgCal.get(Calendar.YEAR) == todayCal.get(Calendar.YEAR) &&
        msgCal.get(Calendar.DAY_OF_YEAR) == todayCal.get(Calendar.DAY_OF_YEAR)
    if (sameDay) return "Today"
    val yesterdayCal = (todayCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    val isYesterday = msgCal.get(Calendar.YEAR) == yesterdayCal.get(Calendar.YEAR) &&
        msgCal.get(Calendar.DAY_OF_YEAR) == yesterdayCal.get(Calendar.DAY_OF_YEAR)
    if (isYesterday) return "Yesterday"
    return CHAT_DATE_FMT.get()?.format(Date(tsMs)).orEmpty()
}

private fun buildChatEntries(messages: List<ChatMsg>): List<ChatListEntry> {
    if (messages.isEmpty()) return emptyList()
    val todayCal = Calendar.getInstance()
    val out = ArrayList<ChatListEntry>(messages.size + 4)
    var lastDayKey = ""
    val seenDayKeys = HashMap<String, Int>()
    for (msg in messages) {
        if (msg.ts > 0L) {
            val c = Calendar.getInstance().apply { timeInMillis = msg.ts }
            val dayKey = "${c.get(Calendar.YEAR)}-${c.get(Calendar.DAY_OF_YEAR)}"
            if (dayKey != lastDayKey) {
                lastDayKey = dayKey
                val occ = seenDayKeys.getOrDefault(dayKey, 0)
                seenDayKeys[dayKey] = occ + 1
                val entryKey = if (occ == 0) "day-$dayKey" else "day-$dayKey-$occ"
                out.add(
                    ChatListEntry.DateHeader(
                        key = entryKey,
                        label = formatChatDateLabel(msg.ts, todayCal),
                    ),
                )
            }
        }
        out.add(ChatListEntry.MessageItem(msg))
    }
    return out
}

@Composable
private fun ChatDatePill(label: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xD9151F28))
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 3.dp),
        ) {
            Text(
                text = label,
                color = Wa.DarkMuted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.SansSerif,
            )
        }
    }
}

@Composable
private fun ReactionsBar(
    expanded: Boolean = true,
    onToggleExpanded: () -> Unit = {},
    onReact: (String) -> Unit,
) {
    if (!expanded) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF0B1016).copy(alpha = 0.65f))
                    .border(1.dp, Color(0xFF24364E), RoundedCornerShape(12.dp))
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text("Reactions", color = Wa.DarkMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = "Expand reactions",
                    tint = Wa.DarkMuted,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        REACTION_EMOJIS.forEach { emoji ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(32.dp)
                    .hyperClickable(pressedScale = 0.90f, haptic = true) {
                        onReact(emoji)
                    }
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF0B1016).copy(alpha = 0.75f))
                    .border(1.dp, Color(0xFF24364E), RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = emoji, fontSize = 15.5.sp)
            }
        }
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(Color(0xFF0B1016).copy(alpha = 0.65f))
                .border(1.dp, Color(0xFF24364E), CircleShape)
                .clickable(onClick = onToggleExpanded),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowUp,
                contentDescription = "Collapse reactions",
                tint = Wa.DarkMuted,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RoomChatSection(
    chatEntries: List<ChatListEntry>,
    listState: LazyListState,
    chatInput: String,
    replyingTo: ChatMsg?,
    wallpaper: ChatWallpaper,
    vnRecording: Boolean,
    vnElapsedSec: Int,
    vnLiveAmp: Float,
    vnPlayingPath: String?,
    vnPlayProgress: Float,
    vnPlaySpeed: Float,
    loadingHistoryMsgId: String? = null,
    voiceEnabled: Boolean,
    voiceStatus: VoiceStatus,
    voiceMuted: Boolean,
    remoteSpeaking: Boolean,
    remoteAudioLevel: Float,
    remoteVoiceName: String,
    voiceStatusText: String,
    micPermissionError: String,
    micPermissionBlocked: Boolean,
    onDismissMicError: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onMicButtonClick: () -> Unit,
    onOpenAddSong: () -> Unit,
    onOpenMixer: () -> Unit,
    onToggleVoiceMute: () -> Unit,
    onRetryVoice: () -> Unit,
    onReplyToMessage: (ChatMsg) -> Unit,
    onLongPressMessage: (ChatMsg) -> Unit,
    onToggleReaction: (String, String) -> Unit,
    onPlaySongHistory: (ChatMsg) -> Unit = {},
    onToggleVoiceNotePlay: (String) -> Unit,
    onCycleVoiceNoteSpeed: () -> Unit,
    onStartVoiceNoteRecord: () -> Unit,
    onCancelVoiceNoteRecord: () -> Unit,
    onSendVoiceNoteRecord: () -> Unit,
    onClearReply: () -> Unit,
    onChatInputChange: (String) -> Unit,
    onSendChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val chatScope = rememberCoroutineScope()
    val showScrollToBottom by remember(chatEntries.size) {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 4 && lastVisible < total - 2
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds(),
        ) {
            ChatWallpaperBackdrop(
                wallpaper = wallpaper,
                isDark = true,
                modifier = Modifier.fillMaxSize(),
            )
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (chatEntries.isEmpty()) {
                    item(key = "empty-chat", contentType = "empty") {
                        Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                            Text(
                                "Say hi or paste a YouTube / Spotify link",
                                color = Wa.DarkMuted,
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center,
                                fontFamily = FontFamily.SansSerif,
                            )
                        }
                    }
                }
                items(
                    items = chatEntries,
                    key = { it.key },
                    contentType = { entry ->
                        when (entry) {
                            is ChatListEntry.DateHeader -> "date"
                            is ChatListEntry.MessageItem -> if (entry.msg.name == "System") "system" else "chat"
                        }
                    },
                ) { entry ->
                    when (entry) {
                        is ChatListEntry.DateHeader -> ChatDatePill(label = entry.label)
                        is ChatListEntry.MessageItem -> {
                            val msg = entry.msg
                            ChatMessageRow(
                                msg = msg,
                                accentColor = Wa.Accent,
                                vnPlayingPath = vnPlayingPath,
                                vnPlayProgress = vnPlayProgress,
                                vnPlaySpeed = vnPlaySpeed,
                                isHistoryLoading = loadingHistoryMsgId == msg.id,
                                onPlaySongHistory = { onPlaySongHistory(msg) },
                                onSwipeReply = { onReplyToMessage(msg) },
                                onLongPress = { onLongPressMessage(msg) },
                                onToggleReaction = { emoji -> onToggleReaction(msg.id, emoji) },
                                onToggleVoiceNotePlay = onToggleVoiceNotePlay,
                                onCycleVoiceNoteSpeed = onCycleVoiceNoteSpeed,
                                modifier = Modifier.animateItem(
                                    placementSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                ),
                            )
                        }
                    }
                }
            }

            // Subtle top fade so scrolled bubbles tuck cleanly beneath the reactions bar
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(10.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.28f), Color.Transparent),
                        ),
                    ),
            )

            // WhatsApp/Telegram-style floating scroll-to-latest pill
            androidx.compose.animation.AnimatedVisibility(
                visible = showScrollToBottom,
                enter = fadeIn(tween(150)) + scaleIn(initialScale = 0.8f),
                exit = fadeOut(tween(150)),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 12.dp, bottom = 10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .shadow(6.dp, CircleShape)
                        .iosGlassSurface(CircleShape, dark = true, strong = true)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (chatEntries.isNotEmpty()) {
                                chatScope.launch {
                                    listState.animateScrollToItem(chatEntries.lastIndex)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = "Jump to latest",
                        tint = Wa.Accent,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }

        VoiceStatusStrip(
            voiceEnabled = voiceEnabled,
            voiceStatus = voiceStatus,
            voiceMuted = voiceMuted,
            remoteSpeaking = remoteSpeaking,
            remoteAudioLevel = remoteAudioLevel,
            remoteVoiceName = remoteVoiceName,
            voiceStatusText = voiceStatusText,
            micPermissionError = micPermissionError,
            micPermissionBlocked = micPermissionBlocked,
            onDismissError = onDismissMicError,
            onRequestMicPermission = onRequestMicPermission,
            onOpenMixer = onOpenMixer,
            onToggleMute = onToggleVoiceMute,
            onRetryVoice = onRetryVoice,
        )

        // WhatsApp/Telegram-style Replying-To Preview Banner
        AnimatedVisibility(
            visible = replyingTo != null,
            enter = expandVertically(tween(160)) + fadeIn(tween(160)),
            exit = shrinkVertically(tween(140)) + fadeOut(tween(140)),
        ) {
            val target = replyingTo
            if (target != null) {
                val parsedTarget = remember(target.id, target.text) { parseQuotedChatMessage(target.text) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 3.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF0B1016).copy(alpha = 0.92f))
                        .border(1.dp, Color(0xFF24364E), RoundedCornerShape(14.dp))
                        .padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(30.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Wa.Accent),
                    )
                    Spacer(Modifier.width(9.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (target.mine) "Replying to yourself" else "Replying to ${target.name}",
                            color = Wa.Accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontFamily = FontFamily.SansSerif,
                        )
                        Text(
                            text = parsedTarget.body,
                            color = Wa.DarkMuted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontFamily = FontFamily.SansSerif,
                        )
                    }
                    IconButton(
                        onClick = onClearReply,
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Cancel reply",
                            tint = Wa.DarkMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        if (vnRecording) {
            VoiceRecordBar(
                elapsedSec = vnElapsedSec,
                liveAmplitude = vnLiveAmp,
                accentColor = Wa.Accent,
                onCancel = onCancelVoiceNoteRecord,
                onSend = onSendVoiceNoteRecord,
            )
        } else {
            // Material 3 Expressive Floating Pill Dock (WhatsApp-style Send / Voice Note toggle)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Transparent)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(10.dp, RoundedCornerShape(28.dp))
                        .iosGlassSurface(RoundedCornerShape(28.dp), dark = true, strong = true)
                        .padding(horizontal = 6.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VoiceMicButton(
                        voiceEnabled = voiceEnabled,
                        voiceStatus = voiceStatus,
                        voiceMuted = voiceMuted,
                        remoteSpeaking = remoteSpeaking,
                        remoteAudioLevel = remoteAudioLevel,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onMicButtonClick()
                        },
                    )
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .hyperClickable(pressedScale = 0.90f, onClick = onOpenAddSong)
                            .iosGlassSurface(
                                CircleShape,
                                dark = true,
                                accentBorder = Wa.Accent.copy(alpha = 0.32f),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.Add,
                            contentDescription = "Add song",
                            tint = Wa.Accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        WaTextField(
                            value = chatInput,
                            onValueChange = onChatInputChange,
                            placeholder = "Message or song link…",
                            dark = true,
                            height = 42.dp,
                            cornerRadius = 21.dp,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { onSendChat() }),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    val hasText = chatInput.isNotBlank()
                    val onActionInk = Wa.Accent.onAccentInk()
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .hyperClickable(
                                pressedScale = 0.90f,
                                onClick = {
                                    if (hasText) {
                                        onSendChat()
                                    } else {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onStartVoiceNoteRecord()
                                    }
                                },
                            )
                            .clip(CircleShape)
                            .background(Wa.Accent)
                            .border(0.75.dp, Color(0x38FFFFFF), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (hasText) {
                            Icon(
                                Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send",
                                tint = onActionInk,
                                modifier = Modifier.size(19.dp),
                            )
                        } else {
                            VoiceNoteWaveformIcon(tint = onActionInk, size = 19.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceMicButton(
    voiceEnabled: Boolean,
    voiceStatus: VoiceStatus,
    voiceMuted: Boolean,
    remoteSpeaking: Boolean,
    remoteAudioLevel: Float,
    onClick: () -> Unit,
) {
    val isLive = voiceEnabled && voiceStatus == VoiceStatus.CONNECTED
    val isConnectingOrWaiting = voiceEnabled && !isLive && voiceStatus != VoiceStatus.ERROR
    val isError = voiceStatus == VoiceStatus.ERROR

    val pulseAlpha = if (isLive && remoteSpeaking || isConnectingOrWaiting) {
        val pulseTransition = rememberInfiniteTransition(label = "micPulse")
        val a by pulseTransition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(720),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "micPulseAlpha",
        )
        a
    } else {
        1.0f
    }

    val bgColor = when {
        voiceEnabled && voiceMuted -> Color(0xFF3E1822)
        isError -> Color(0xFF3E1822)
        isLive -> Wa.Accent
        isConnectingOrWaiting -> Wa.Accent.copy(alpha = 0.22f)
        else -> Color(0x16FFFFFF)
    }
    val borderColor = when {
        voiceEnabled && voiceMuted -> Wa.Red
        isError -> Wa.Red
        isLive && remoteSpeaking -> Color.White.copy(alpha = pulseAlpha)
        isLive -> Wa.Accent
        isConnectingOrWaiting -> Wa.Accent.copy(alpha = pulseAlpha)
        else -> Color(0x28FFFFFF)
    }
    val iconColor = when {
        voiceEnabled && voiceMuted -> Color(0xFFFF8AA1)
        isError -> Color(0xFFFF8AA1)
        isLive -> Wa.Accent.onAccentInk()
        isConnectingOrWaiting -> Wa.Accent
        else -> Wa.DarkText
    }

    Box(
        modifier = Modifier.size(46.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (isLive && !voiceMuted) {
            SonarPulseRings(
                active = true,
                speaking = remoteSpeaking,
                audioLevel = remoteAudioLevel,
                color = Wa.Accent,
                modifier = Modifier.size(56.dp),
            )
        }
        Box(
            modifier = Modifier
                .size(42.dp)
                .hyperClickable(pressedScale = 0.90f, haptic = false, onClick = onClick)
                .shadow(if (isLive) 6.dp else 1.dp, CircleShape)
                .clip(CircleShape)
                .background(bgColor)
                .border(if (isLive && remoteSpeaking) 2.dp else 1.5.dp, borderColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            MicVectorIcon(
                color = iconColor,
                muted = voiceEnabled && voiceMuted,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun VoiceStatusStrip(
    voiceEnabled: Boolean,
    voiceStatus: VoiceStatus,
    voiceMuted: Boolean,
    remoteSpeaking: Boolean,
    remoteAudioLevel: Float,
    remoteVoiceName: String,
    voiceStatusText: String,
    micPermissionError: String,
    micPermissionBlocked: Boolean,
    onDismissError: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onOpenMixer: () -> Unit,
    onToggleMute: () -> Unit,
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
                        .background(Wa.Accent)
                        .clickable(onClick = onRequestMicPermission)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        if (micPermissionBlocked) "Settings" else "Allow",
                        color = Wa.Accent.onAccentInk(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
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
                        .background(Wa.Accent)
                        .clickable(onClick = onRetryVoice)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("Retry", color = Wa.Accent.onAccentInk(), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else if (voiceEnabled) {
            val isLive = voiceStatus == VoiceStatus.CONNECTED
            val dotColor = when {
                voiceMuted -> Wa.Red
                isLive -> Wa.Accent
                else -> Wa.Amber
            }
            val friendLabel = remoteVoiceName.ifBlank { "Friend" }
            val label = when {
                isLive && remoteSpeaking && voiceMuted -> "$friendLabel speaking… · Muted"
                isLive && remoteSpeaking -> "$friendLabel speaking…"
                isLive && voiceMuted -> "Voice Live ($friendLabel) · Muted"
                voiceMuted -> "Mic Muted"
                voiceStatusText.isNotBlank() -> voiceStatusText
                isLive -> "Voice Live · $friendLabel"
                else -> "Mic ON"
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 3.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isLive && remoteSpeaking) Color(0xFF142132) else Color(0xFF0B1016).copy(alpha = 0.85f))
                    .border(1.dp, if (isLive && remoteSpeaking) Wa.Accent.copy(alpha = 0.55f) else Color(0xFF24364E), RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(onClick = onOpenMixer),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isLive) {
                        LiveVoiceWaveform(
                            active = remoteSpeaking,
                            level = remoteAudioLevel,
                            color = if (remoteSpeaking) Wa.Accent else Wa.DarkMuted,
                            modifier = Modifier.height(16.dp),
                        )
                    } else {
                        StatusDot(online = false, size = 8.dp, color = dotColor)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = label,
                        color = if (isLive && remoteSpeaking) Wa.Accent else Wa.DarkText,
                        fontSize = 11.5.sp,
                        fontWeight = if (isLive && remoteSpeaking) FontWeight.Bold else FontWeight.Medium,
                        fontFamily = FontFamily.SansSerif,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (voiceMuted) Wa.Red.copy(alpha = 0.24f) else Wa.DarkCard)
                        .border(1.dp, if (voiceMuted) Wa.Red else Wa.DarkLine, RoundedCornerShape(10.dp))
                        .clickable(onClick = onToggleMute)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (voiceMuted) "Unmute" else "Mute",
                        color = if (voiceMuted) Color(0xFFFF8AA1) else Wa.DarkText,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceNoteWaveformIcon(
    tint: Color,
    size: androidx.compose.ui.unit.Dp = 19.dp,
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val barW = w * 0.105f
        val heights = floatArrayOf(0.32f, 0.62f, 0.84f, 0.56f, 0.34f)
        val xs = floatArrayOf(0.14f, 0.32f, 0.50f, 0.68f, 0.86f)
        for (i in heights.indices) {
            val bh = h * heights[i]
            val cy = h * 0.5f
            drawLine(
                color = tint,
                start = Offset(w * xs[i], cy - bh * 0.5f),
                end = Offset(w * xs[i], cy + bh * 0.5f),
                strokeWidth = barW,
                cap = StrokeCap.Round,
            )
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
private fun MixerVectorIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = (w * 0.11f).coerceAtLeast(1.8f)
        val knobR = (w * 0.13f).coerceAtLeast(2.2f)
        val rows = listOf(
            0.22f to 0.34f,
            0.50f to 0.68f,
            0.78f to 0.42f,
        )
        rows.forEach { (yFrac, knobXFrac) ->
            val y = h * yFrac
            val kx = w * knobXFrac
            drawLine(
                color = color.copy(alpha = 0.55f),
                start = Offset(w * 0.12f, y),
                end = Offset(w * 0.88f, y),
                strokeWidth = strokeW,
                cap = StrokeCap.Round,
            )
            drawCircle(
                color = color,
                radius = knobR,
                center = Offset(kx, y),
            )
        }
    }
}

@Composable
private fun PipVectorIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = (w * 0.105f).coerceAtLeast(1.7f)
        drawRoundRect(
            color = color.copy(alpha = 0.90f),
            topLeft = Offset(w * 0.10f, h * 0.18f),
            size = Size(w * 0.80f, h * 0.64f),
            cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
            style = Stroke(width = strokeW),
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.48f, h * 0.46f),
            size = Size(w * 0.34f, h * 0.26f),
            cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
        )
    }
}

private data class ParsedChatMessage(
    val replyAuthor: String?,
    val replySnippet: String?,
    val body: String,
)

private fun parseQuotedChatMessage(raw: String): ParsedChatMessage {
    if (!raw.startsWith("↩ ")) return ParsedChatMessage(null, null, raw)
    val nl = raw.indexOf('\n')
    if (nl <= 2 || nl >= raw.length - 1) return ParsedChatMessage(null, null, raw)
    val header = raw.substring(2, nl)
    val sep = header.indexOf(": ")
    if (sep <= 0) return ParsedChatMessage(null, null, raw)
    val author = header.substring(0, sep).trim()
    val snippet = header.substring(sep + 2).trim()
    val body = raw.substring(nl + 1).trim()
    if (author.isBlank() || body.isBlank()) return ParsedChatMessage(null, null, raw)
    return ParsedChatMessage(author, snippet, body)
}

private fun formatChatWithReply(text: String, replyTo: ChatMsg?): String {
    if (replyTo == null) return text
    val author = replyTo.name.replace('\n', ' ').replace(':', ' ').trim().take(28).ifBlank { "Friend" }
    val cleanTargetBody = parseQuotedChatMessage(replyTo.text).body
        .replace('\n', ' ')
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(72)
    val prefix = "↩ $author: $cleanTargetBody\n"
    val maxBodyLen = (495 - prefix.length).coerceAtLeast(32)
    return prefix + text.take(maxBodyLen)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatMessageRow(
    msg: ChatMsg,
    accentColor: Color = Wa.Green,
    vnPlayingPath: String? = null,
    vnPlayProgress: Float = 0f,
    vnPlaySpeed: Float = 1f,
    isHistoryLoading: Boolean = false,
    onPlaySongHistory: () -> Unit = {},
    onSwipeReply: () -> Unit = {},
    onLongPress: () -> Unit = {},
    onToggleReaction: (String) -> Unit = {},
    onToggleVoiceNotePlay: (String) -> Unit = {},
    onCycleVoiceNoteSpeed: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val shouldPopIn = remember(msg.id) {
        val age = System.currentTimeMillis() - msg.ts
        age in -5_000L..3_500L
    }
    val enterAnim = remember(msg.id) { Animatable(if (shouldPopIn) 0f else 1f) }
    LaunchedEffect(msg.id) {
        if (shouldPopIn) {
            enterAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.78f,
                    stiffness = 460f,
                ),
            )
        }
    }
    val enterProgress = enterAnim.value
    val rowModifier = modifier.graphicsLayer {
        alpha = enterProgress.coerceIn(0f, 1f)
        val inv = 1f - enterProgress
        translationY = inv * 18f
        val sc = 0.94f + 0.06f * enterProgress
        scaleX = sc
        scaleY = sc
    }

    if (msg.name == "System") {
        val songHistory = remember(msg.id, msg.text) { ChatProtocol.parseSongHistory(msg.text) }
        if (songHistory != null) {
            Box(rowModifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Row(
                    modifier = Modifier
                        .widthIn(max = 316.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xE0111824))
                        .border(
                            width = 1.dp,
                            color = if (isHistoryLoading) Wa.Sky else Wa.Accent.copy(alpha = 0.38f),
                            shape = RoundedCornerShape(14.dp),
                        )
                        .clickable(enabled = !isHistoryLoading) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onPlaySongHistory()
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Wa.Accent.copy(alpha = 0.20f))
                            .border(1.dp, Wa.Accent.copy(alpha = 0.45f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isHistoryLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(13.dp),
                                color = Wa.Sky,
                                strokeWidth = 1.8.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = "Play song",
                                tint = Wa.Sky,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f, fill = false)) {
                        Text(
                            text = if (isHistoryLoading) "${songHistory.actionLabel} · Loading…" else "${songHistory.actionLabel} · Tap to play",
                            color = Wa.Sky,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontFamily = FontFamily.SansSerif,
                        )
                        Text(
                            text = songHistory.songTitle,
                            color = Wa.DarkText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 16.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            fontFamily = FontFamily.SansSerif,
                        )
                    }
                }
            }
        } else {
            val isJoined = msg.text.contains("joined the room", ignoreCase = true) || msg.text.startsWith("✅")
            val isCancelled = msg.text.contains("declined the invite", ignoreCase = true) || msg.text.startsWith("❌")
            val pillBg = when {
                isJoined -> Wa.Green.copy(alpha = 0.22f)
                isCancelled -> Color(0xFFEF5350).copy(alpha = 0.22f)
                else -> Color(0xD8141A24)
            }
            val pillBorder = when {
                isJoined -> Wa.Green.copy(alpha = 0.36f)
                isCancelled -> Color(0xFFEF5350).copy(alpha = 0.36f)
                else -> Color(0x24FFFFFF)
            }
            val pillTextColor = when {
                isJoined -> Wa.Green
                isCancelled -> Color(0xFFFFB4B4)
                else -> Color(0xFFD5DCE6)
            }
            Box(rowModifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(pillBg)
                        .border(0.75.dp, pillBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    Text(
                        msg.text,
                        color = pillTextColor,
                        fontSize = 11.sp,
                        fontWeight = if (isJoined || isCancelled) FontWeight.SemiBold else FontWeight.Medium,
                        fontFamily = FontFamily.SansSerif,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    } else {
        val isMe = msg.mine
        val parsed = remember(msg.id, msg.text) { parseQuotedChatMessage(msg.text) }
        val maxSwipePx = with(density) { 54.dp.toPx() }
        val triggerSwipePx = with(density) { 36.dp.toPx() }
        var swipeOffsetPx by remember(msg.id) { mutableFloatStateOf(0f) }
        var swipeHapticFired by remember(msg.id) { mutableStateOf(false) }

        val bubbleShape = RoundedCornerShape(
            topStart = 15.dp,
            topEnd = 15.dp,
            bottomStart = if (isMe) 15.dp else 4.dp,
            bottomEnd = if (isMe) 4.dp else 15.dp,
        )
        val latestOnSwipeReply by rememberUpdatedState(onSwipeReply)
        val latestDeleted by rememberUpdatedState(msg.deleted)
        Box(
            modifier = rowModifier
                .fillMaxWidth()
                .pointerInput(msg.id) {
                    detectHorizontalDragGestures(
                        onDragStart = { swipeHapticFired = false },
                        onHorizontalDrag = { _, dragAmount ->
                            if (latestDeleted) return@detectHorizontalDragGestures
                            val next = (swipeOffsetPx + dragAmount).coerceIn(0f, maxSwipePx)
                            swipeOffsetPx = next
                            if (!swipeHapticFired && next >= triggerSwipePx) {
                                swipeHapticFired = true
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                        onDragEnd = {
                            if (!latestDeleted && swipeOffsetPx >= triggerSwipePx) {
                                latestOnSwipeReply()
                            }
                            swipeOffsetPx = 0f
                            swipeHapticFired = false
                        },
                        onDragCancel = {
                            swipeOffsetPx = 0f
                            swipeHapticFired = false
                        },
                    )
                },
        ) {
            if (swipeOffsetPx > 6f) {
                val badgeAlpha = (swipeOffsetPx / triggerSwipePx).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 6.dp)
                        .size(28.dp)
                        .graphicsLayer {
                            alpha = badgeAlpha
                            val s = 0.7f + 0.3f * badgeAlpha
                            scaleX = s
                            scaleY = s
                        }
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.22f))
                        .border(1.dp, accentColor.copy(alpha = 0.65f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "↩",
                        color = accentColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { translationX = swipeOffsetPx },
                horizontalAlignment = if (isMe) Alignment.End else Alignment.Start,
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 300.dp)
                        .shadow(if (isMe) 2.dp else 1.dp, bubbleShape)
                        .then(
                            if (isMe) {
                                Modifier
                                    .clip(bubbleShape)
                                    .background(Wa.OutDark)
                                    .border(0.75.dp, Color.White.copy(alpha = 0.16f), bubbleShape)
                            } else {
                                Modifier.iosGlassSurface(shape = bubbleShape, dark = true)
                            },
                        )
                        .combinedClickable(
                            onClick = {},
                            onDoubleClick = {
                                if (!msg.deleted) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSwipeReply()
                                }
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onLongPress()
                            },
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Column {
                        if (!isMe) {
                            Text(
                                msg.name,
                                color = if (accentColor == Wa.Accent) IosGlass.BlueIce else accentColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.SansSerif,
                            )
                            Spacer(Modifier.height(2.dp))
                        }
                        if (parsed.replyAuthor != null && parsed.replySnippet != null) {
                            val replyTint = if (isMe) Color(0xFFD6E9FF) else accentColor
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 5.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.Black.copy(alpha = 0.22f))
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(2.5.dp)
                                        .height(26.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(replyTint),
                                )
                                Spacer(Modifier.width(7.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = parsed.replyAuthor,
                                        color = replyTint,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontFamily = FontFamily.SansSerif,
                                    )
                                    Text(
                                        text = parsed.replySnippet,
                                        color = Color.White.copy(alpha = 0.80f),
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontFamily = FontFamily.SansSerif,
                                    )
                                }
                            }
                        }
                        val parsedVn = remember(msg.id, msg.text) { ChatProtocol.parseVoiceNote(msg.text) }
                        if (msg.deleted) {
                            Text(
                                text = ChatProtocol.DELETED_PLACEHOLDER,
                                color = if (isMe) Color(0xFFD6E9FF) else Wa.DarkMuted,
                                fontSize = 13.sp,
                                fontFamily = FontFamily.SansSerif,
                            )
                        } else if (parsedVn != null) {
                            VoiceNoteBubble(
                                msgId = msg.id,
                                durationSec = parsedVn.durationSec.takeIf { it > 0 } ?: msg.voiceDurationSec,
                                localPath = msg.voiceLocalPath,
                                isPlaying = msg.voiceLocalPath != null && vnPlayingPath == msg.voiceLocalPath,
                                playbackProgress = vnPlayProgress,
                                playbackSpeed = vnPlaySpeed,
                                accentColor = accentColor,
                                isMe = isMe,
                                onTogglePlay = { msg.voiceLocalPath?.let(onToggleVoiceNotePlay) },
                                onCycleSpeed = onCycleVoiceNoteSpeed,
                            )
                        } else {
                            Text(
                                parsed.body,
                                color = Wa.DarkText,
                                fontSize = 14.sp,
                                lineHeight = 19.sp,
                                fontFamily = FontFamily.SansSerif,
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Row(
                            modifier = Modifier.align(Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (msg.starred && !msg.deleted) {
                                Icon(
                                    imageVector = Icons.Filled.Star,
                                    contentDescription = "Starred",
                                    tint = Wa.Amber,
                                    modifier = Modifier.size(10.dp),
                                )
                            }
                            val outMetaTint = Color(0xFFD6E9FF)
                            if (msg.edited && !msg.deleted) {
                                Text(
                                    text = "edited",
                                    color = if (isMe) outMetaTint else Wa.DarkMuted,
                                    fontSize = 9.5.sp,
                                    fontFamily = FontFamily.SansSerif,
                                )
                            }
                            Text(
                                chatTime(msg.ts),
                                color = if (isMe) outMetaTint else Wa.DarkMuted,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.SansSerif,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                            if (isMe && !msg.deleted) {
                                MessageTickIcon(
                                    status = msg.status,
                                    size = 14.dp,
                                    defaultTint = outMetaTint,
                                )
                            }
                        }
                    }
                }
                if (msg.reactions.isNotEmpty() && !msg.deleted) {
                    MessageReactionsRow(
                        reactions = msg.reactions,
                        accentColor = accentColor,
                        isMe = isMe,
                        onToggleReaction = onToggleReaction,
                    )
                }
            }
        }
    }
}
