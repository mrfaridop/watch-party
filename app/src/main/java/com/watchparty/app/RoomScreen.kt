package com.watchparty.app

import android.app.Activity
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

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
fun RoomScreen(vm: MainViewModel, code: String, name: String) {
    val peers by vm.peers.collectAsState()
    val messages by vm.messages.collectAsState()
    val connection by vm.connection.collectAsState()
    val currentVideoId by vm.currentVideoId.collectAsState()
    val links by vm.links.collectAsState()

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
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

    // Video title/author from resolver
    var videoTitle by remember { mutableStateOf("") }
    var videoAuthor by remember { mutableStateOf("") }
    player.onMeta = { title, author ->
        videoTitle = title
        videoAuthor = author
    }

    // Video ended handling — show Replay button or auto-play next from queue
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
    var lastT by remember { mutableDoubleStateOf(0.0) }
    var lastPaused by remember { mutableStateOf(true) }
    var refT by remember { mutableDoubleStateOf(0.0) }
    var refAt by remember { mutableLongStateOf(0L) }
    var refPlaying by remember { mutableStateOf(false) }
    var intendedPlaying by remember { mutableStateOf(false) }
    var pendingSince by remember { mutableLongStateOf(0L) }
    var loadedVideoId by remember { mutableStateOf("") }
    player.onVideoEnded = {
        showReplay = true
        // Auto-play next from queue if available
        val next = vm.pollNextVideo()
        if (next != null) {
            loadedVideoId = next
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
            suppressUntil = SystemClock.elapsedRealtime() + 1500
            loadAt = SystemClock.elapsedRealtime()
            player.load(next)
            vm.loadVideo(next)
            vm.sendPlay(0.0)
            showReplay = false
            vm.addSystemMessage("Next from queue: $next")
        }
    }

    // Android freezes a backgrounded app (especially a cloned/dual app), so it
    // can miss QoS-0 chat while the user is in the other copy. On resume, pull
    // the retained video state and chat logs back from the broker.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    var tab by remember { mutableIntStateOf(1) } // 0 = Browse, 1 = Party

    var leaderId by remember { mutableStateOf("") }
    var lastLeaderSeenAt by remember { mutableLongStateOf(0L) }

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
        suppressUntil = nowMs() + 1500
        loadAt = nowMs() // new video just started loading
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

    fun skipBy(delta: Double) {
        if (currentVideoId.isBlank()) return
        val maxT = if (duration > 0) duration else Double.MAX_VALUE
        val t = (position + delta).coerceIn(0.0, maxT)
        leaderId = vm.clientId
        doSeek(t, vm.clientId)
        vm.sendSeek(t)
    }

    LaunchedEffect(currentVideoId) {
        if (currentVideoId.isNotBlank()) {
            player.load(currentVideoId)
            doPlay(0.0, vm.clientId)
        }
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
                            vm.addSystemMessage("${peerName(cmd.by)} started watching: $videoTitle")
                        } else {
                            vm.addSystemMessage("You loaded: $videoTitle")
                        }
                    }
                }
                is PlayerCmd.Play -> {
                    leaderId = cmd.by; lastLeaderSeenAt = nowMs()
                    if (paused || abs(position - cmd.t) > 2.5) {
                        doPlay(cmd.t, cmd.by)
                    }
                }
                is PlayerCmd.Pause -> {
                    leaderId = cmd.by; lastLeaderSeenAt = nowMs()
                    if (!paused || abs(position - cmd.t) > 2.5) {
                        doPause(cmd.t, cmd.by)
                    }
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
                        vm.addSystemMessage("Previous video: $videoTitle")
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
                        vm.addSystemMessage("Next video: $videoTitle")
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
                if (n - lastStatePushAt < 3_000L) return@collectLatest
                lastStatePushAt = n
                val playing = if (paused != !intendedPlaying) intendedPlaying else !paused
                repeat(2) { attempt ->
                    vm.sendState(currentVideoId, position, playing)
                    if (attempt == 0) delay(1_200L)
                }
            }
        }
    }

    // Follower recovery: if this phone is connected to a peer but still has no
    // video, keep asking for the current state. This covers a missed/raced
    // load command (e.g. joining just as the friend pressed Load).
    LaunchedEffect(currentVideoId, connection, peers.size) {
        while (true) {
            delay(3_000L)
            if (connection == "Connected" && peers.size > 1 && currentVideoId.isBlank()) {
                vm.requestState()
            }
        }
    }

    LaunchedEffect(player, currentVideoId, connection, leaderId) {
        while (true) {
            delay(2_500L)
            if (currentVideoId.isBlank() || connection != "Connected") continue
            if (leaderId != vm.clientId) continue
            val n = nowMs()
            val loadGrace = n - loadAt <= 8_000L
            if (n <= suppressUntil && !loadGrace) continue
            if (!loadGrace && duration <= 0.0) continue
            if (!loadGrace && paused != !intendedPlaying) continue
            // Right after a new video load, republish state even while paused /
            // not-yet-ready so a peer that briefly went offline still gets the
            // new video id from the retained state topic.
            val effectivePlaying = if (duration <= 0.0) intendedPlaying else !paused
            vm.sendSync(currentVideoId, position, effectivePlaying)
        }
    }

    LaunchedEffect(currentVideoId, leaderId, connection) {
        while (true) {
            delay(3_000L)
            if (currentVideoId.isBlank() || connection != "Connected") continue
            if (leaderId.isBlank() || leaderId == vm.clientId) continue
            if (nowMs() - lastLeaderSeenAt > 8_000L) leaderId = vm.clientId
        }
    }

    // Poll player state, keep local/leader sync.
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
                    if (waiting) { lastT = t }
                    else {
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
                    } else { lastT = t }
                } else { lastT = t }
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
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Wa.DarkHeader)
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { vm.leaveRoom() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Wa.DarkMuted)
            }
            StatusDot(online = connected, size = 10.dp)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Room $code",
                    color = Wa.DarkText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                    letterSpacing = 1.sp,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Lock, contentDescription = null, tint = Wa.DarkMuted, modifier = Modifier.size(11.dp))
                    Spacer(Modifier.width(4.dp))
                    val friendHere = connected && peers.size > 1
                    val linkSuffix = if (connected && links > 0) " · $links links" else ""
                    Text(
                        text = when {
                            friendHere -> "${peers.size} people in room$linkSuffix"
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
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Wa.DarkLine.copy(alpha = 0.6f))
                    .clickable {
                        clipboard.setText(AnnotatedString(code))
                        Toast.makeText(context, "Room code copied", Toast.LENGTH_SHORT).show()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Share, contentDescription = "Copy", tint = Wa.DarkMuted, modifier = Modifier.size(17.dp))
            }
            Spacer(Modifier.width(4.dp))
        }

        // Tabs: Browse | Party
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
                onClick = { tab = 0 },
                text = { Text("Browse", color = if (tab == 0) Wa.Green else Wa.DarkMuted, fontWeight = FontWeight.SemiBold) },
            )
            Tab(
                selected = tab == 1,
                onClick = { tab = 1 },
                text = { Text("Party", color = if (tab == 1) Wa.Green else Wa.DarkMuted, fontWeight = FontWeight.SemiBold) },
            )
        }

        if (tab == 0) {
            BrowseScreen(
                onLoadVideo = { id ->
                    vm.loadVideo(id)
                    leaderId = vm.clientId
                    loadedVideoId = id
                    resetForLoad()
                    player.load(id)
                    tab = 1
                },
                onAddToQueue = { id ->
                    vm.addToQueue(id)
                    vm.addSystemMessage("Added to queue: $id")
                }
            )
        } else {
            // ---- Party tab ----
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
                                text = if (connected && peers.size > 1)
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
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            AndroidView(
                                factory = { player.view },
                                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                            )
                            Spacer(Modifier.height(8.dp))
                            Column(modifier = Modifier.padding(horizontal = 8.dp)) {
                                Text(
                                    text = videoTitle,
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.SansSerif,
                                    maxLines = 2,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "by $videoAuthor",
                                    color = Wa.DarkMuted,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.SansSerif,
                                )
                            }
                        }
                        // Replay overlay
                        if (showReplay) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0xFF000000).copy(alpha = 0.4f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = "🔄",
                                        color = Wa.Green,
                                        fontSize = 40.sp,
                                    )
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
                                        onClick = {
                                            showReplay = false
                                            doPlay(0.0, vm.clientId)
                                            vm.sendPlay(0.0)
                                        },
                                        modifier = Modifier.width(120.dp),
                                        height = 40.dp,
                                    )
                                }
                            }
                        }
                        // Queue UI
                        val queue = vm.videoQueue.value
                        if (queue.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = "Up next (${queue.size}):",
                                        color = Wa.DarkMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.SansSerif,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Row(
                                        modifier = Modifier
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        queue.take(5).forEachIndexed { index, vid ->
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(Wa.DarkLine.copy(alpha = 0.6f))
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
                        }
                    }
                }
            }

            // Link input
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    WaTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        placeholder = "Paste YouTube link or video ID",
                        dark = true,
                    )
                }
                Spacer(Modifier.width(8.dp))
                GradientButton(text = "Load", onClick = {
                    val id = extractVideoId(urlInput)
                    if (id != null) {
                        vm.loadVideo(id); leaderId = vm.clientId; loadedVideoId = id; resetForLoad(); player.load(id); urlInput = ""
                    } else Toast.makeText(context, "Invalid YouTube link", Toast.LENGTH_SHORT).show()
                }, enabled = true, height = 40.dp)
            }

            // Controls: skip back, play/pause, skip forward, seek, time
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { vm.sendPrevious(currentVideoId) }, enabled = currentVideoId.isNotBlank() && vm.videoQueue.value.size > 1) {
                    Text(
                        "⏮",
                        color = if (currentVideoId.isNotBlank() && vm.videoQueue.value.size > 1) Wa.DarkMuted else Wa.DarkMuted.copy(alpha = 0.3f),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                IconButton(onClick = { skipBy(-15.0) }, enabled = currentVideoId.isNotBlank()) {
                    Text(
                        "−15",
                        color = if (currentVideoId.isNotBlank()) Wa.DarkMuted else Wa.DarkMuted.copy(alpha = 0.3f),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(if (currentVideoId.isNotBlank()) Wa.Green else Wa.DarkLine)
                        .clickable(enabled = currentVideoId.isNotBlank()) {
                            leaderId = vm.clientId
                            if (paused) { doPlay(position, vm.clientId); vm.sendPlay(position) }
                            else { doPause(position, vm.clientId); vm.sendPause(position) }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (paused) {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = "Play",
                            tint = if (currentVideoId.isNotBlank()) Wa.DarkBg else Wa.DarkMuted,
                            modifier = Modifier.size(24.dp),
                        )
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.size(width = 4.dp, height = 18.dp).background(Wa.DarkBg, RoundedCornerShape(1.dp)))
                            Box(Modifier.size(width = 4.dp, height = 18.dp).background(Wa.DarkBg, RoundedCornerShape(1.dp)))
                        }
                    }
                }
                IconButton(onClick = { skipBy(15.0) }, enabled = currentVideoId.isNotBlank()) {
                    Text(
                        "+15",
                        color = if (currentVideoId.isNotBlank()) Wa.DarkMuted else Wa.DarkMuted.copy(alpha = 0.3f),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }
                IconButton(onClick = { vm.sendNext(currentVideoId) }, enabled = currentVideoId.isNotBlank() && vm.videoQueue.value.size > 1) {
                    Text(
                        "⏭",
                        color = if (currentVideoId.isNotBlank() && vm.videoQueue.value.size > 1) Wa.DarkMuted else Wa.DarkMuted.copy(alpha = 0.3f),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif,
                    )
                }

                if (duration > 0) {
                    Slider(
                        value = if (userSeeking) seekValue else position.toFloat(),
                        onValueChange = { userSeeking = true; seekValue = it },
                        onValueChangeFinished = {
                            val t = seekValue.toDouble()
                            userSeeking = false
                            leaderId = vm.clientId
                            doSeek(t, vm.clientId)
                            vm.sendSeek(t)
                        },
                        valueRange = 0f..duration.toFloat(),
                        modifier = Modifier.weight(1f).height(32.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = Wa.Green,
                            activeTrackColor = Wa.Green,
                            inactiveTrackColor = Wa.DarkLine,
                        ),
                    )
                    Text(
                        text = "${fmt(position)} / ${fmt(duration)}",
                        color = Wa.DarkMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(start = 6.dp, end = 4.dp),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                    if (currentVideoId.isNotBlank()) {
                        Text("Syncing…", color = Wa.DarkMuted, fontSize = 11.sp, fontFamily = FontFamily.SansSerif, modifier = Modifier.padding(end = 8.dp))
                    }
                }
            }

            // Load status + manual Retry. The hybrid player auto-falls back to
            // YouTube's web player when native streams are blocked, so during
            // that brief load we show a neutral hint; a real failure shows red
            // with a Retry button.
            if (currentVideoId.isNotBlank() && duration <= 0.0 && playerStatus.isNotBlank()) {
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
                                .clickable { player.retry() }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("Retry", color = Wa.DarkBg, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.SansSerif)
                        }
                    }
                }
            }

            // Presence
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(peers, key = { it.id }) { peer ->
                    val isYou = peer.id == vm.clientId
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

            Spacer(Modifier.height(4.dp))

            // Chat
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
                            Text("Say hi — messages are synced in real time", color = Wa.DarkMuted, fontSize = 12.sp, textAlign = TextAlign.Center, fontFamily = FontFamily.SansSerif)
                        }
                    }
                }
                items(messages, key = { it.id }) { msg ->
                    val isSystem = msg.name == "System"
                    if (isSystem) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Wa.DarkLine.copy(alpha = 0.7f))
                                    .padding(horizontal = 12.dp, vertical = 5.dp)
                            ) {
                                Text(msg.text, color = Wa.DarkMuted, fontSize = 11.sp, fontFamily = FontFamily.SansSerif, textAlign = TextAlign.Center)
                            }
                        }
                    } else {
                        val isMe = msg.mine
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = if (isMe) Alignment.End else Alignment.Start,
                        ) {
                            Box(
                                modifier = Modifier
                                    .widthIn(max = 300.dp)
                                    .shadow(if (isMe) 2.dp else 1.dp, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = if (isMe) 14.dp else 4.dp, bottomEnd = if (isMe) 4.dp else 14.dp))
                                    .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = if (isMe) 14.dp else 4.dp, bottomEnd = if (isMe) 4.dp else 14.dp))
                                    .background(if (isMe) Wa.OutDark else Wa.InDark)
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Column {
                                    if (!isMe) {
                                        Text(msg.name, color = Wa.Green, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.SansSerif)
                                        Spacer(Modifier.height(2.dp))
                                    }
                                    Text(msg.text, color = Wa.DarkText, fontSize = 14.sp, lineHeight = 19.sp, fontFamily = FontFamily.SansSerif)
                                    Spacer(Modifier.height(2.dp))
                                    Text(chatTime(msg.ts), color = if (isMe) Color(0xFF8CD9BF) else Wa.DarkMuted, fontSize = 10.sp, modifier = Modifier.align(Alignment.End), fontFamily = FontFamily.SansSerif)
                                }
                            }
                        }
                    }
                }
            }

            // Chat composer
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
                        onValueChange = { chatInput = it },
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
                        .clickable(enabled = chatInput.isNotBlank()) {
                            if (chatInput.isNotBlank()) { vm.sendChat(chatInput); chatInput = "" }
                        },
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
}
