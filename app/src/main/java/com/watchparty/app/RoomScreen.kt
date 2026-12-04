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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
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

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()

    val player = remember { YoutubePlayerView(context) }
    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            player.destroy()
        }
    }

    var position by remember { mutableDoubleStateOf(0.0) }
    var duration by remember { mutableDoubleStateOf(0.0) }
    var paused by remember { mutableStateOf(true) }
    var userSeeking by remember { mutableStateOf(false) }
    var seekValue by remember { mutableFloatStateOf(0f) }
    var urlInput by remember { mutableStateOf("") }
    var chatInput by remember { mutableStateOf("") }

    var suppressUntil by remember { mutableLongStateOf(0L) }
    var lastT by remember { mutableDoubleStateOf(0.0) }
    var lastPaused by remember { mutableStateOf(true) }
    var refT by remember { mutableDoubleStateOf(0.0) }
    var refAt by remember { mutableLongStateOf(0L) }
    var refPlaying by remember { mutableStateOf(false) }
    var intendedPlaying by remember { mutableStateOf(false) }
    var pendingSince by remember { mutableLongStateOf(0L) }

    // The peer that did the last load/play/pause/seek owns the sync heartbeat.
    // Without this both phones broadcast state while one is still loading and
    // keep pausing each other.
    var leaderId by remember { mutableStateOf("") }
    var lastLeaderSeenAt by remember { mutableLongStateOf(0L) }

    fun nowMs() = SystemClock.elapsedRealtime()

    fun resetForLoad() {
        intendedPlaying = false
        lastPaused = true
        pendingSince = 0L
        refPlaying = false
        // Ignore the old video's state while WebView navigates to the new one.
        suppressUntil = nowMs() + 1500
    }

    fun doPlay(t: Double) {
        suppressUntil = nowMs() + 1500
        pendingSince = nowMs()
        intendedPlaying = true
        lastT = t
        lastPaused = false
        refT = t
        refAt = nowMs()
        refPlaying = true
        player.play(t)
    }

    fun doPause(t: Double) {
        suppressUntil = nowMs() + 1500
        pendingSince = nowMs()
        intendedPlaying = false
        lastT = t
        lastPaused = true
        refPlaying = false
        player.pause(t)
    }

    fun doSeek(t: Double) {
        suppressUntil = nowMs() + 1500
        lastT = t
        refT = t
        refAt = nowMs()
        player.seek(t)
    }

    LaunchedEffect(currentVideoId) {
        if (currentVideoId.isNotBlank()) player.load(currentVideoId)
    }

    LaunchedEffect(player) {
        vm.playerCmd.collect { cmd ->
            when (cmd) {
                is PlayerCmd.Load -> {
                    leaderId = cmd.by
                    lastLeaderSeenAt = nowMs()
                    resetForLoad()
                    player.load(cmd.videoId)
                }

                is PlayerCmd.Play -> {
                    leaderId = cmd.by
                    lastLeaderSeenAt = nowMs()
                    doPlay(cmd.t)
                }

                is PlayerCmd.Pause -> {
                    leaderId = cmd.by
                    lastLeaderSeenAt = nowMs()
                    doPause(cmd.t)
                }

                is PlayerCmd.Seek -> {
                    leaderId = cmd.by
                    lastLeaderSeenAt = nowMs()
                    doSeek(cmd.t)
                }

                is PlayerCmd.Sync -> {
                    if (cmd.newVideo) {
                        leaderId = cmd.by
                        lastLeaderSeenAt = nowMs()
                        resetForLoad()
                        player.load(cmd.videoId)
                        if (cmd.playing) doPlay(cmd.t) else doPause(cmd.t)
                    } else if (nowMs() > suppressUntil) {
                        // Ignore a heartbeat that arrives while we are still
                        // applying our own action; otherwise an old leader's
                        // in-flight heartbeat can steal leadership back.
                        leaderId = cmd.by
                        lastLeaderSeenAt = nowMs()
                        if (cmd.playing) {
                            if (paused) {
                                doPlay(cmd.t)
                            } else if (duration > 0.0 && abs(position - cmd.t) > 2.5) {
                                doSeek(cmd.t)
                            }
                        } else {
                            if (!paused) {
                                doPause(cmd.t)
                            } else if (duration > 0.0 && abs(position - cmd.t) > 2.5) {
                                doSeek(cmd.t)
                            }
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        vm.peerJoined.collect {
            // Only the leader owns the state. Resend a few times because the
            // newcomer's SUBSCRIBE and QoS-0 delivery can race.
            if (currentVideoId.isNotBlank() && leaderId == vm.clientId) {
                val playing = if (paused != !intendedPlaying) intendedPlaying else !paused
                repeat(3) { attempt ->
                    vm.sendState(currentVideoId, position, playing)
                    if (attempt < 2) delay(900L)
                }
            }
        }
    }

    LaunchedEffect(player, currentVideoId, connection, leaderId) {
        while (true) {
            delay(2_500L)
            if (currentVideoId.isBlank() || connection != "Connected") continue
            if (leaderId != vm.clientId) continue
            val n = nowMs()
            if (n <= suppressUntil) continue
            if (duration <= 0.0) continue
            // Wait until the player actually reaches the intended state, so a
            // slow load doesn't publish a wrong "paused" heartbeat.
            if (paused != !intendedPlaying) continue
            vm.sendSync(currentVideoId, position, !paused)
        }
    }

    LaunchedEffect(currentVideoId, leaderId, connection) {
        while (true) {
            delay(3_000L)
            if (currentVideoId.isBlank() || connection != "Connected") continue
            if (leaderId.isBlank() || leaderId == vm.clientId) continue
            // Leader went offline or both peers acted at the same moment.
            // Take over so sync doesn't freeze without a heartbeat.
            if (nowMs() - lastLeaderSeenAt > 8_000L) {
                leaderId = vm.clientId
            }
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
                if (n <= suppressUntil) {
                    lastT = t
                    return@readState
                }

                val isLeader = leaderId == vm.clientId
                if (p != lastPaused) {
                    val wantedPaused = !intendedPlaying
                    val waiting = p != wantedPaused && (
                        (pendingSince > 0L && n - pendingSince < 12_000L) ||
                            (intendedPlaying && p && duration <= 0.0)
                        )
                    if (waiting) {
                        // The play/pause command is still being applied to a
                        // slow YouTube player. Do not echo a wrong state.
                        lastT = t
                    } else {
                        intendedPlaying = !p
                        pendingSince = 0L
                        lastPaused = p
                        lastT = t
                        if (p) {
                            refPlaying = false
                            if (isLeader) vm.sendPause(t)
                        } else {
                            refT = t
                            refAt = n
                            refPlaying = true
                            if (isLeader) vm.sendPlay(t)
                        }
                    }
                } else if (duration > 0.0 && abs(t - lastT) > 2.0) {
                    lastT = t
                    refT = t
                    refAt = n
                    if (isLeader) vm.sendSeek(t)
                } else if (refPlaying) {
                    val expected = refT + (n - refAt) / 1000.0
                    if (abs(t - expected) > 2.5) {
                        suppressUntil = n + 1200
                        lastT = expected
                        player.seek(expected)
                    } else {
                        lastT = t
                    }
                } else {
                    lastT = t
                }
            }
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    BackHandler { vm.leaveRoom() }

    SystemBars(light = false, color = Wa.DarkHeader)

    val connected = connection == "Connected"
    val syncLabel = when {
        connected -> "SYNC ON"
        connection.startsWith("Connect") -> "CONNECTING"
        connection.startsWith("Reconnect") -> "RECONNECTING"
        else -> connection.uppercase()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Wa.DarkBg)
            .imePadding(),
    ) {
        // ---- DuoCall-style room header -------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Wa.DarkHeader)
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { vm.leaveRoom() }) {
                Icon(
                    Icons.Filled.ArrowBack,
                    contentDescription = "Leave room",
                    tint = Wa.Green,
                    modifier = Modifier.size(22.dp),
                )
            }
            Box {
                InitialsAvatar(name = name, size = 42.dp)
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(13.dp)
                        .clip(CircleShape)
                        .background(Wa.DarkHeader)
                        .padding(2.dp),
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(if (connected) Wa.Green else Wa.Amber),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Room $code",
                    color = Wa.DarkText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.3.sp,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = if (connected) "$name • Connected" else connection,
                        color = if (connected) Wa.Green else Wa.Amber,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(text = "•", color = Wa.DarkMuted, fontSize = 11.sp)
                    Text(
                        text = "${peers.size} online",
                        color = Wa.DarkMuted,
                        fontSize = 11.sp,
                    )
                }
            }
            HeaderAction(
                icon = Icons.Filled.Share,
                description = "Copy room code",
                onClick = {
                    clipboard.setText(AnnotatedString(code))
                    Toast.makeText(context, "Room code copied", Toast.LENGTH_SHORT).show()
                },
            )
            Spacer(Modifier.width(6.dp))
        }

        // ---- Now playing label ---------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel("Now playing", dark = true)
            if (currentVideoId.isNotBlank()) {
                Text(
                    text = "  •  ${currentVideoId.take(6)}…",
                    color = Wa.DarkMuted,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.weight(1f))
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Wa.DarkCard)
                    .border(1.dp, Wa.DarkLine, CircleShape)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                StatusDot(online = connected, size = 6.dp)
                Text(
                    text = syncLabel,
                    color = if (connected) Wa.Green else Wa.Amber,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.7.sp,
                )
            }
        }

        // ---- Player --------------------------------------------------------
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Black)
                .border(1.dp, Wa.DarkLine, RoundedCornerShape(18.dp))
                .aspectRatio(16f / 9f),
        ) {
            AndroidView(
                factory = { player.webView },
                modifier = Modifier.fillMaxSize(),
            )
            if (currentVideoId.isBlank()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF0E3B33), Color(0xFF070C10)),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(Wa.Green.copy(alpha = 0.18f))
                                .border(1.dp, Wa.Green.copy(alpha = 0.5f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = Wa.Green,
                                modifier = Modifier.size(30.dp),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "YouTube link paste karo",
                            color = Wa.DarkText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Neeche link daal ke Load dabao",
                            color = Wa.DarkMuted,
                            fontSize = 10.5.sp,
                        )
                    }
                }
            }
        }

        // ---- Link composer -------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WaTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                placeholder = "youtube.com/watch?v=…",
                modifier = Modifier.weight(1f),
                dark = true,
                height = 46.dp,
                leading = {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = Wa.Green,
                        modifier = Modifier.size(18.dp),
                    )
                },
                textStyle = androidx.compose.ui.text.TextStyle(
                    color = Wa.DarkText,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
            Spacer(Modifier.width(8.dp))
            val vid = extractVideoId(urlInput)
            GradientButton(
                text = "Load",
                enabled = vid != null,
                onClick = {
                    if (vid != null) {
                        leaderId = vm.clientId
                        resetForLoad()
                        player.load(vid)
                        vm.loadVideo(vid)
                        urlInput = ""
                    }
                },
                modifier = Modifier.width(78.dp),
                height = 46.dp,
            )
        }

        // ---- Play / pause + seek -------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayPauseButton(
                playing = !paused,
                enabled = currentVideoId.isNotBlank(),
                onClick = {
                    if (currentVideoId.isNotBlank()) {
                        leaderId = vm.clientId
                        if (paused) {
                            doPlay(position)
                            vm.sendPlay(position)
                        } else {
                            doPause(position)
                            vm.sendPause(position)
                        }
                    }
                },
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                val progress = if (userSeeking) {
                    seekValue
                } else if (duration > 0.0) {
                    (position / duration).coerceIn(0.0, 1.0).toFloat()
                } else {
                    0f
                }
                Slider(
                    value = progress,
                    onValueChange = {
                        userSeeking = true
                        seekValue = it
                    },
                    onValueChangeFinished = {
                        val t = seekValue.toDouble() * duration
                        userSeeking = false
                        if (duration > 0.0) {
                            leaderId = vm.clientId
                            doSeek(t)
                            vm.sendSeek(t)
                        }
                    },
                    enabled = currentVideoId.isNotBlank() && duration > 0.0,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = Wa.Green,
                        activeTrackColor = Wa.Green,
                        inactiveTrackColor = Wa.DarkLine,
                    ),
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        text = "${fmt(if (userSeeking) seekValue.toDouble() * duration else position)} / ${fmt(duration)}",
                        color = Wa.DarkMuted,
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = if (paused) "PAUSED" else "PLAYING",
                        color = if (paused) Wa.DarkMuted else Wa.Green,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                    )
                }
            }
        }

        // ---- Presence chips ------------------------------------------------
        if (peers.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(peers, key = { it.id }) { p ->
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Wa.DarkCard)
                            .border(1.dp, Wa.DarkLine, CircleShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StatusDot(online = true, size = 6.dp)
                        Text(
                            text = if (p.id == vm.clientId) "${p.name} (you)" else p.name,
                            color = Wa.DarkText,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }

        // ---- Chat header ---------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionLabel("Room chat", dark = true)
            if (messages.isNotEmpty()) {
                Text(
                    text = "  ${messages.size}",
                    color = Wa.DarkMuted,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // ---- Messages ------------------------------------------------------
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Wa.DarkBg),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (messages.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Wa.DarkCard),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.Send,
                                contentDescription = null,
                                tint = Wa.DarkMuted,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        Spacer(Modifier.height(7.dp))
                        Text(
                            text = "Chat yahan aayega…",
                            color = Wa.DarkMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "Message bhejo — dono phones par turant dikhega.",
                            color = Wa.DarkMuted.copy(alpha = 0.7f),
                            fontSize = 9.5.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            items(messages, key = { it.id }) { m ->
                ChatBubble(m)
            }
        }

        // ---- Composer ------------------------------------------------------
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Wa.DarkHeader)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WaTextField(
                value = chatInput,
                onValueChange = { chatInput = it.take(500) },
                placeholder = "Message…",
                modifier = Modifier.weight(1f),
                dark = true,
                height = 46.dp,
            )
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .shadow(
                        elevation = if (chatInput.isNotBlank()) 6.dp else 0.dp,
                        shape = CircleShape,
                        clip = false,
                        ambientColor = Wa.Green.copy(alpha = 0.3f),
                        spotColor = Wa.Green.copy(alpha = 0.35f),
                    )
                    .clip(CircleShape)
                    .background(
                        if (chatInput.isNotBlank()) {
                            Brush.linearGradient(listOf(Wa.Green, Wa.GreenDark))
                        } else {
                            Brush.linearGradient(listOf(Wa.DarkCard, Wa.DarkCard))
                        },
                    )
                    .clickable(enabled = chatInput.isNotBlank()) {
                        vm.sendChat(chatInput)
                        chatInput = ""
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Send,
                    contentDescription = "Send message",
                    tint = if (chatInput.isNotBlank()) Color.White else Wa.DarkMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun HeaderAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(Wa.DarkCard)
            .border(1.dp, Wa.DarkLine, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = Wa.Green,
            modifier = Modifier.size(17.dp),
        )
    }
}

@Composable
private fun PlayPauseButton(
    playing: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(50.dp)
            .shadow(
                elevation = if (enabled) 8.dp else 0.dp,
                shape = CircleShape,
                clip = false,
                ambientColor = Wa.Green.copy(alpha = 0.3f),
                spotColor = Wa.Green.copy(alpha = 0.35f),
            )
            .clip(CircleShape)
            .background(
                if (enabled) {
                    Brush.linearGradient(listOf(Wa.Green, Wa.GreenDark))
                } else {
                    Brush.linearGradient(listOf(Wa.DarkCard, Wa.DarkCard))
                },
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (playing) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier
                        .width(4.dp)
                        .height(18.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White),
                )
                Box(
                    Modifier
                        .width(4.dp)
                        .height(18.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White),
                )
            }
        } else {
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = "Play",
                tint = if (enabled) Color.White else Wa.DarkMuted,
                modifier = Modifier.size(30.dp),
            )
        }
    }
}

@Composable
private fun ChatBubble(m: ChatMsg) {
    val shape = if (m.mine) {
        RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomEnd = 14.dp, bottomStart = 3.dp)
    } else {
        RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomEnd = 3.dp, bottomStart = 14.dp)
    }
    val time = remember(m.ts) { chatTime(m.ts) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(shape)
                .background(if (m.mine) Wa.OutDark else Wa.InDark)
                .border(
                    BorderStroke(
                        1.dp,
                        if (m.mine) Color(0x1AFFFFFF) else Color(0x14FFFFFF),
                    ),
                    shape,
                )
                .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 5.dp),
        ) {
            if (!m.mine) {
                Text(
                    text = m.name,
                    color = Wa.Green,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.2.sp,
                )
                Spacer(Modifier.height(1.dp))
            }
            Text(
                text = m.text,
                color = if (m.mine) Color(0xFFE9FFF7) else Wa.DarkText,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = time,
                modifier = Modifier.align(Alignment.End),
                color = if (m.mine) Color(0x99E9FFF7) else Wa.DarkMuted,
                fontSize = 8.5.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}
