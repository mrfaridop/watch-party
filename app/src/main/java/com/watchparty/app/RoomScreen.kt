package com.watchparty.app

import android.app.Activity
import android.os.SystemClock
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

private val REACTION_EMOJIS = listOf("❤️", "😂", "🔥", "👏", "😮")

private data class FloatingReaction(
    val id: String,
    val emoji: String,
    val sender: String,
    val mine: Boolean,
    val xFraction: Float,
    val swaySign: Float,
)

fun extractVideoId(input: String): String? {
    val s = input.trim()
    if (s.matches(Regex("^[A-Za-z0-9_-]{11}$"))) return s
    val p = Regex("(?:v=|/embed/|youtu\\.be/|/shorts/|/live/)([A-Za-z0-9_-]{11})")
    return p.find(s)?.groupValues?.getOrNull(1)
}

private fun fmt(seconds: Double): String {
    if (!seconds.isFinite() || seconds <= 0.0) return "0:00"
    val total = seconds.toLong()
    return "%d:%02d".format(total / 60, total % 60)
}

private fun chatTime(ts: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))

@Composable
fun RoomScreen(vm: MainViewModel, roomTitle: String, name: String) {
    val peers by vm.peers.collectAsState()
    val messages by vm.messages.collectAsState()
    val connection by vm.connection.collectAsState()
    val currentVideoId by vm.currentVideoId.collectAsState()
    val videoQueue by vm.videoQueue.collectAsState()
    val videoHistory by vm.videoHistory.collectAsState()
    val links by vm.links.collectAsState()

    val context = LocalContext.current
    val listState = rememberLazyListState()

    val player = remember { ExoYoutubePlayer(context) }
    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            player.destroy()
        }
    }

    var loadAt by remember { mutableLongStateOf(0L) }
    var suppressUntil by remember { mutableLongStateOf(0L) }
    var playerStatus by remember { mutableStateOf("") }
    var showReplay by remember { mutableStateOf(false) }
    var position by remember { mutableDoubleStateOf(0.0) }
    var duration by remember { mutableDoubleStateOf(0.0) }
    var paused by remember { mutableStateOf(true) }
    var userSeeking by remember { mutableStateOf(false) }
    var seekValue by remember { mutableFloatStateOf(0f) }
    var urlInput by remember { mutableStateOf("") }
    var chatInput by remember { mutableStateOf("") }
    val floatingReactions = remember { mutableStateListOf<FloatingReaction>() }
    var lastT by remember { mutableDoubleStateOf(0.0) }
    var lastPaused by remember { mutableStateOf(true) }
    var refT by remember { mutableDoubleStateOf(0.0) }
    var refAt by remember { mutableLongStateOf(0L) }
    var refPlaying by remember { mutableStateOf(false) }
    var intendedPlaying by remember { mutableStateOf(false) }
    var pendingSince by remember { mutableLongStateOf(0L) }
    var loadedVideoId by remember { mutableStateOf("") }
    var leaderId by remember { mutableStateOf("") }
    var lastLeaderSeenAt by remember { mutableLongStateOf(0L) }
    var tab by remember { mutableIntStateOf(1) } // 0 = Browse, 1 = Party

    fun nowMs() = SystemClock.elapsedRealtime()

    val peerById = peers.associateBy { it.id }
    fun peerName(id: String): String =
        peerById[id]?.name ?: if (id == vm.clientId) name else "Friend"

    fun resetForLoad() {
        position = 0.0
        duration = 0.0
        paused = true
        intendedPlaying = false
        lastPaused = true
        lastT = 0.0
        refT = 0.0
        pendingSince = 0L
        refPlaying = false
        playerStatus = ""
        showReplay = false
        suppressUntil = nowMs() + 1500
        loadAt = nowMs()
    }

    fun doPlay(t: Double, fromId: String?) {
        suppressUntil = nowMs() + 1500
        pendingSince = nowMs()
        intendedPlaying = true
        paused = false
        showReplay = false
        lastT = t; lastPaused = false
        refT = t; refAt = nowMs(); refPlaying = true
        player.play(t)
        if (fromId != null && fromId != vm.clientId) {
            vm.addSystemMessage("${peerName(fromId)} started playing the video")
        } else if (fromId == vm.clientId) {
            vm.addSystemMessage("You started playing the video")
        }
    }

    fun doPause(t: Double, fromId: String?) {
        suppressUntil = nowMs() + 1500
        pendingSince = nowMs()
        intendedPlaying = false
        paused = true
        showReplay = false
        lastT = t; lastPaused = true
        refPlaying = false
        player.pause(t)
        if (fromId != null && fromId != vm.clientId) {
            vm.addSystemMessage("${peerName(fromId)} paused the video")
        } else if (fromId == vm.clientId) {
            vm.addSystemMessage("You paused the video")
        }
    }

    fun doSeek(t: Double, fromId: String?) {
        suppressUntil = nowMs() + 1500
        lastT = t; refT = t; refAt = nowMs()
        showReplay = false
        player.seek(t)
        if (fromId != null && fromId != vm.clientId) {
            vm.addSystemMessage("${peerName(fromId)} jumped to ${fmt(t)}")
        } else if (fromId == vm.clientId) {
            vm.addSystemMessage("You jumped to ${fmt(t)}")
        }
    }

    fun startLocalPlayback(videoId: String) {
        leaderId = vm.clientId
        loadedVideoId = videoId
        resetForLoad()
        player.load(videoId)
        doPlay(0.0, null)
    }

    fun skipBy(delta: Double) {
        if (currentVideoId.isBlank()) return
        val maxT = if (duration > 0) duration else Double.MAX_VALUE
        val t = (position + delta).coerceIn(0.0, maxT)
        leaderId = vm.clientId
        doSeek(t, vm.clientId)
        vm.sendSeek(t)
    }

    player.onVideoEnded = {
        showReplay = true
        val next = vm.playNextFromQueue()
        if (next != null) {
            startLocalPlayback(next)
            vm.addSystemMessage("Next from queue: $next")
        }
    }

    val lifecycleOwner = (context as? LifecycleOwner) ?: LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(player) {
        player.onStatus = { msg -> playerStatus = msg }
    }

    LaunchedEffect(player) {
        vm.playerCmd.collect { cmd ->
            when (cmd) {
                is PlayerCmd.Load -> {
                    leaderId = cmd.by
                    lastLeaderSeenAt = nowMs()
                    if (cmd.videoId != loadedVideoId) {
                        loadedVideoId = cmd.videoId
                        resetForLoad()
                        player.load(cmd.videoId)
                        doPlay(0.0, cmd.by)
                        if (cmd.by != vm.clientId) {
                            vm.addSystemMessage("${peerName(cmd.by)} started watching a video")
                        } else {
                            vm.addSystemMessage("You loaded a video")
                        }
                    }
                }
                is PlayerCmd.Play -> {
                    leaderId = cmd.by; lastLeaderSeenAt = nowMs()
                    if (paused || abs(position - cmd.t) > 2.5) doPlay(cmd.t, cmd.by)
                }
                is PlayerCmd.Pause -> {
                    leaderId = cmd.by; lastLeaderSeenAt = nowMs()
                    if (!paused || abs(position - cmd.t) > 2.5) doPause(cmd.t, cmd.by)
                }
                is PlayerCmd.Seek -> {
                    leaderId = cmd.by; lastLeaderSeenAt = nowMs()
                    doSeek(cmd.t, cmd.by)
                }
                is PlayerCmd.Previous -> {
                    leaderId = cmd.by; lastLeaderSeenAt = nowMs()
                    if (cmd.videoId != loadedVideoId) {
                        loadedVideoId = cmd.videoId
                        resetForLoad()
                        player.load(cmd.videoId)
                        doPlay(0.0, cmd.by)
                        vm.addSystemMessage("Switched to previous video")
                    } else {
                        doPlay(0.0, cmd.by)
                    }
                }
                is PlayerCmd.Next -> {
                    leaderId = cmd.by; lastLeaderSeenAt = nowMs()
                    if (cmd.videoId != loadedVideoId) {
                        loadedVideoId = cmd.videoId
                        resetForLoad()
                        player.load(cmd.videoId)
                        doPlay(0.0, cmd.by)
                        vm.addSystemMessage("Switched to next video")
                    } else {
                        doPlay(0.0, cmd.by)
                    }
                }
                is PlayerCmd.Sync -> {
                    if (cmd.newVideo) {
                        leaderId = cmd.by; lastLeaderSeenAt = nowMs()
                        loadedVideoId = cmd.videoId
                        resetForLoad()
                        player.load(cmd.videoId)
                        if (cmd.playing) doPlay(cmd.t, cmd.by) else doPause(cmd.t, cmd.by)
                    } else if (nowMs() > suppressUntil) {
                        leaderId = cmd.by; lastLeaderSeenAt = nowMs()
                        if (cmd.playing) {
                            if (paused) doPlay(cmd.t, cmd.by)
                            else if (duration > 0.0 && abs(position - cmd.t) > 2.5) doSeek(cmd.t, cmd.by)
                        } else {
                            if (!paused) doPause(cmd.t, cmd.by)
                            else if (duration > 0.0 && abs(position - cmd.t) > 2.5) doSeek(cmd.t, cmd.by)
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        var lastStatePushAt = 0L
        vm.peerJoined.collectLatest {
            if (currentVideoId.isNotBlank()) {
                val n = nowMs()
                if (n - lastStatePushAt < 5_000L) return@collectLatest
                lastStatePushAt = n
                val playing = if (paused != !intendedPlaying) intendedPlaying else !paused
                vm.sendState(currentVideoId, position, playing)
            }
        }
    }

    LaunchedEffect(player, currentVideoId, connection, leaderId) {
        while (true) {
            delay(15_000L)
            if (currentVideoId.isBlank() || connection != "Connected") continue
            if (leaderId != vm.clientId) continue
            val n = nowMs()
            val loadGrace = n - loadAt <= 8_000L
            if (n <= suppressUntil && !loadGrace) continue
            if (!loadGrace && duration <= 0.0) continue
            if (!loadGrace && paused != !intendedPlaying) continue
            val effectivePlaying = if (duration <= 0.0) intendedPlaying else !paused
            if (!effectivePlaying) continue
            vm.sendSync(currentVideoId, position, true)
        }
    }

    LaunchedEffect(currentVideoId, leaderId, connection) {
        while (true) {
            delay(5_000L)
            if (currentVideoId.isBlank() || connection != "Connected") continue
            if (leaderId.isBlank() || leaderId == vm.clientId) continue
            if (nowMs() - lastLeaderSeenAt > 35_000L) leaderId = vm.clientId
        }
    }

    LaunchedEffect(player, currentVideoId) {
        while (true) {
            delay(500)
            if (currentVideoId.isBlank()) continue
            player.readState { t, d, p ->
                position = t
                if (d.isFinite() && d > 0.0) duration = d
                paused = p
                val n = nowMs()
                if (n <= suppressUntil) { lastT = t; return@readState }
                val isLeader = leaderId == vm.clientId
                if (p != lastPaused) {
                    val wantedPaused = !intendedPlaying
                    val waiting = p != wantedPaused && (
                        (pendingSince > 0L && n - pendingSince < 12_000L) ||
                            (intendedPlaying && p && duration <= 0.0)
                        )
                    if (waiting) {
                        lastT = t
                    } else {
                        intendedPlaying = !p; pendingSince = 0L; lastPaused = p; lastT = t
                        if (p) {
                            refPlaying = false
                            if (isLeader) vm.sendPause(t)
                        } else {
                            refT = t; refAt = n; refPlaying = true
                            if (isLeader) vm.sendPlay(t)
                        }
                    }
                } else if (duration > 0.0 && abs(t - lastT) > 2.0) {
                    lastT = t; refT = t; refAt = n
                    if (isLeader) vm.sendSeek(t)
                } else if (refPlaying) {
                    val expected = refT + (n - refAt) / 1000.0
                    if (abs(t - expected) > 2.5) {
                        suppressUntil = n + 1200; lastT = expected; player.seek(expected)
                    } else {
                        lastT = t
                    }
                } else {
                    lastT = t
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        vm.reactions.collect { ev ->
            val item = FloatingReaction(
                id = ev.id,
                emoji = ev.emoji,
                sender = if (ev.mine) "You" else ev.name,
                mine = ev.mine,
                xFraction = 0.14f + Random.nextFloat() * 0.72f,
                swaySign = if (Random.nextBoolean()) 1f else -1f,
            )
            if (floatingReactions.size >= 18) floatingReactions.removeAt(0)
            floatingReactions.add(item)
            launch {
                delay(2_200L)
                floatingReactions.removeAll { it.id == item.id }
            }
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    BackHandler { vm.leaveRoom() }

    SystemBars(light = false, color = Wa.DarkHeader)

    val connected = connection == "Connected"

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
            links = links,
            onBack = { vm.leaveRoom() },
        )

        RoomTabs(tab = tab, onSelect = { tab = it })

        if (tab == 0) {
            BrowseScreen(
                onLoadVideo = { id ->
                    vm.loadVideo(id)
                    startLocalPlayback(id)
                    vm.addSystemMessage("You loaded: $id")
                    tab = 1
                },
                onAddToQueue = { id ->
                    vm.addToQueue(id)
                    vm.addSystemMessage("Added to queue: $id")
                },
            )
        } else {
            PartyVideoCard(
                player = player,
                currentVideoId = currentVideoId,
                connected = connected,
                peerCount = peers.size,
                canPrev = currentVideoId.isNotBlank() && videoHistory.isNotEmpty(),
                canNext = currentVideoId.isNotBlank() && videoQueue.isNotEmpty(),
                paused = paused,
                position = position,
                duration = duration,
                userSeeking = userSeeking,
                seekValue = seekValue,
                showReplay = showReplay,
                videoQueue = videoQueue,
                floatingReactions = floatingReactions,
                onPrev = {
                    val prev = vm.playPreviousFromHistory()
                    if (prev != null) {
                        startLocalPlayback(prev)
                        vm.addSystemMessage("Previous video: $prev")
                    }
                },
                onNext = {
                    val next = vm.playNextFromQueue()
                    if (next != null) {
                        startLocalPlayback(next)
                        vm.addSystemMessage("Next video: $next")
                    }
                },
                onTogglePlay = {
                    leaderId = vm.clientId
                    if (paused) {
                        doPlay(position, vm.clientId)
                        vm.sendPlay(position)
                    } else {
                        doPause(position, vm.clientId)
                        vm.sendPause(position)
                    }
                },
                onSkipBack10 = { skipBy(-10.0) },
                onSkipForward10 = { skipBy(10.0) },
                onSeekChange = {
                    userSeeking = true
                    seekValue = it
                },
                onSeekFinished = {
                    val t = seekValue.toDouble()
                    userSeeking = false
                    leaderId = vm.clientId
                    doSeek(t, vm.clientId)
                    vm.sendSeek(t)
                },
                onReplay = {
                    showReplay = false
                    doPlay(0.0, vm.clientId)
                    vm.sendPlay(0.0)
                },
                onPlayFromQueue = { vid ->
                    vm.removeFromQueue(vid)
                    vm.loadVideo(vid)
                    startLocalPlayback(vid)
                    vm.addSystemMessage("Playing from queue: $vid")
                },
            )

            PartyLinkBar(
                urlInput = urlInput,
                onUrlChange = { urlInput = it },
                onLoad = {
                    val id = extractVideoId(urlInput)
                    if (id != null) {
                        vm.loadVideo(id)
                        startLocalPlayback(id)
                        vm.addSystemMessage("You loaded: $id")
                        urlInput = ""
                    } else {
                        Toast.makeText(context, "Invalid YouTube link", Toast.LENGTH_SHORT).show()
                    }
                },
            )

            PlayerStatusBanner(
                visible = currentVideoId.isNotBlank() && duration <= 0.0 && playerStatus.isNotBlank(),
                playerStatus = playerStatus,
                onRetry = { player.retry() },
            )

            ReactionsBar(onReact = { vm.sendReaction(it) })

            PeersStrip(peers = peers, clientId = vm.clientId)

            Spacer(Modifier.height(4.dp))

            RoomChatSection(
                messages = messages,
                listState = listState,
                chatInput = chatInput,
                onChatInputChange = { chatInput = it },
                onSendChat = {
                    if (chatInput.isNotBlank()) {
                        vm.sendChat(chatInput)
                        chatInput = ""
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun RoomHeader(
    title: String,
    connected: Boolean,
    connection: String,
    peerCount: Int,
    links: Int,
    onBack: () -> Unit,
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
                val linkSuffix = if (connected && links > 0) " · Google Sync" else ""
                Text(
                    text = when {
                        friendHere -> "$peerCount people in room$linkSuffix"
                        connected -> "Waiting for friend…$linkSuffix"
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
        Spacer(Modifier.width(8.dp))
    }
}

@Composable
private fun RoomTabs(tab: Int, onSelect: (Int) -> Unit) {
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
            text = { Text("Party", color = if (tab == 1) Wa.Green else Wa.DarkMuted, fontWeight = FontWeight.SemiBold) },
        )
    }
}

@Composable
private fun PartyVideoCard(
    player: ExoYoutubePlayer,
    currentVideoId: String,
    connected: Boolean,
    peerCount: Int,
    canPrev: Boolean,
    canNext: Boolean,
    paused: Boolean,
    position: Double,
    duration: Double,
    userSeeking: Boolean,
    seekValue: Float,
    showReplay: Boolean,
    videoQueue: List<String>,
    floatingReactions: List<FloatingReaction>,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipBack10: () -> Unit,
    onSkipForward10: () -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    onReplay: () -> Unit,
    onPlayFromQueue: (String) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .shadow(8.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF111111))
            .border(1.dp, Wa.DarkLine, RoundedCornerShape(14.dp)),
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
                            "Paste a YouTube link below",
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
                            videoId = currentVideoId,
                            canPrev = canPrev,
                            canNext = canNext,
                            paused = paused,
                            position = position,
                            duration = duration,
                            userSeeking = userSeeking,
                            seekValue = seekValue,
                            onPrev = onPrev,
                            onNext = onNext,
                            onTogglePlay = onTogglePlay,
                            onSkipBack10 = onSkipBack10,
                            onSkipForward10 = onSkipForward10,
                            onSeekChange = onSeekChange,
                            onSeekFinished = onSeekFinished,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                }
                if (videoQueue.isNotEmpty()) {
                    QueueStrip(videoQueue = videoQueue, onPlayFromQueue = onPlayFromQueue)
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
private fun VideoPlayerOverlay(
    videoId: String,
    canPrev: Boolean,
    canNext: Boolean,
    paused: Boolean,
    position: Double,
    duration: Double,
    userSeeking: Boolean,
    seekValue: Float,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onTogglePlay: () -> Unit,
    onSkipBack10: () -> Unit,
    onSkipForward10: () -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var controlsVisible by remember(videoId) { mutableStateOf(true) }
    var interactionTick by remember(videoId) { mutableIntStateOf(0) }

    LaunchedEffect(paused) {
        if (paused) controlsVisible = true
    }

    LaunchedEffect(controlsVisible, paused, userSeeking, interactionTick) {
        if (controlsVisible && !paused && !userSeeking) {
            delay(3_000L)
            controlsVisible = false
        }
    }

    val tapInteraction = remember { MutableInteractionSource() }

    Box(
        modifier = modifier.clickable(
            interactionSource = tapInteraction,
            indication = null,
        ) {
            controlsVisible = !controlsVisible
            if (controlsVisible) interactionTick++
        },
    ) {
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
                // Center YouTube-style controls: Prev | -10s | Play/Pause | +10s | Next
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = if (canPrev) 0.55f else 0.28f))
                            .clickable(enabled = canPrev) {
                                interactionTick++
                                onPrev()
                            },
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
                            .clickable {
                                interactionTick++
                                onSkipBack10()
                            },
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
                            .clickable {
                                interactionTick++
                                onTogglePlay()
                            },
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
                            .clickable {
                                interactionTick++
                                onSkipForward10()
                            },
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
                            .clickable(enabled = canNext) {
                                interactionTick++
                                onNext()
                            },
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

                // Bottom interactive YouTube-style seek slider & live timestamp
                if (duration > 0.0) {
                    val displayPos = if (userSeeking) seekValue.toDouble() else position
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))
                                )
                            )
                            .padding(horizontal = 10.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "${fmt(displayPos)} / ${fmt(duration)}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                        )
                        Slider(
                            value = (if (userSeeking) seekValue else position.toFloat())
                                .coerceIn(0f, duration.toFloat()),
                            onValueChange = {
                                interactionTick++
                                onSeekChange(it)
                            },
                            onValueChangeFinished = {
                                interactionTick++
                                onSeekFinished()
                            },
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
        }
    }
}

@Composable
private fun ReplayOverlay(onReplay: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(Color(0xFF000000).copy(alpha = 0.4f)),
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
private fun QueueStrip(videoQueue: List<String>, onPlayFromQueue: (String) -> Unit) {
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
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            videoQueue.take(10).forEachIndexed { index, vid ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Wa.DarkLine.copy(alpha = 0.6f))
                        .clickable { onPlayFromQueue(vid) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Q${index + 1}: $vid",
                        color = Wa.DarkText,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
private fun PartyLinkBar(
    urlInput: String,
    onUrlChange: (String) -> Unit,
    onLoad: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f)) {
            WaTextField(
                value = urlInput,
                onValueChange = onUrlChange,
                placeholder = "Paste YouTube link or video ID",
                dark = true,
            )
        }
        Spacer(Modifier.width(8.dp))
        GradientButton(text = "Load", onClick = onLoad, enabled = true, height = 40.dp)
    }
}

@Composable
private fun PlayerStatusBanner(
    visible: Boolean,
    playerStatus: String,
    onRetry: () -> Unit,
) {
    if (!visible) return
    val infoOnly = playerStatus.contains("web player", ignoreCase = true) ||
        playerStatus.contains("load ho rahi", ignoreCase = true)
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
                    .clip(RoundedCornerShape(17.dp))
                    .background(Wa.DarkCard)
                    .border(1.dp, Wa.DarkLine, RoundedCornerShape(17.dp))
                    .clickable { onReact(emoji) },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = emoji, fontSize = 17.sp)
            }
        }
    }
}

@Composable
private fun PeersStrip(peers: List<Peer>, clientId: String) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(peers, key = { it.id }) { peer ->
            val isYou = peer.id == clientId
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (isYou) Wa.Green.copy(alpha = 0.10f) else Wa.DarkCard)
                    .border(1.dp, if (isYou) Wa.Green.copy(alpha = 0.22f) else Wa.DarkLine, RoundedCornerShape(20.dp))
                    .padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InitialsAvatar(name = peer.name, size = 22.dp, fontSize = 9f)
                Spacer(Modifier.width(6.dp))
                StatusDot(online = System.currentTimeMillis() - peer.lastSeen < 70_000L, size = 6.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    text = if (isYou) "${peer.name} (you)" else peer.name,
                    color = if (isYou) Wa.Green else Wa.DarkText,
                    fontSize = 12.sp,
                    fontWeight = if (isYou) FontWeight.SemiBold else FontWeight.Normal,
                    fontFamily = FontFamily.SansSerif,
                )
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
                item {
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
            items(messages, key = { it.id }) { msg ->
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
                    placeholder = "Message",
                    dark = true,
                    cornerRadius = 23.dp,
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

@Composable
private fun FloatingReactionsOverlay(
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
