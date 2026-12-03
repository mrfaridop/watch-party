package com.watchparty.app

import android.app.Activity
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { vm.leaveRoom() }) {
                Text("←", fontSize = 20.sp)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Room $code",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (connection == "Connected") "$name • Connected" else connection,
                    fontSize = 11.sp,
                    color = if (connection == "Connected") MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "👤 ${peers.size}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
            Spacer(Modifier.width(6.dp))
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(code))
                Toast.makeText(context, "Room code copied", Toast.LENGTH_SHORT).show()
            }) {
                Text("Copy")
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(Color.Black),
        ) {
            AndroidView(
                factory = { player.webView },
                modifier = Modifier.fillMaxSize(),
            )
            if (currentVideoId.isBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = "YouTube link paste karo",
                        color = Color(0xFFE9EDEF),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Neeche link daal ke Load dabao",
                        color = Color(0xFF8696A0),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = urlInput,
                onValueChange = { urlInput = it },
                placeholder = { Text("youtube.com/watch?v=…", fontSize = 13.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            val vid = extractVideoId(urlInput)
            Button(
                onClick = {
                    if (vid != null) {
                        leaderId = vm.clientId
                        resetForLoad()
                        player.load(vid)
                        vm.loadVideo(vid)
                        urlInput = ""
                    }
                },
                enabled = vid != null,
            ) {
                Text("Load")
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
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
                enabled = currentVideoId.isNotBlank(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(if (paused) "▶  Play" else "⏸  Pause")
            }
            Spacer(Modifier.width(10.dp))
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
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "${fmt(if (userSeeking) seekValue.toDouble() * duration else position)} / ${fmt(duration)}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
            )
        }

        if (peers.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(peers, key = { it.id }) { p ->
                    AssistChip(
                        onClick = {},
                        label = {
                            Text(
                                if (p.id == vm.clientId) "${p.name} (you)" else p.name,
                                fontSize = 12.sp,
                            )
                        },
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (messages.isEmpty()) {
                item {
                    Text(
                        text = "Chat yahan aayega…",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                    )
                }
            }
            items(messages, key = { it.id }) { m ->
                ChatBubble(m)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = chatInput,
                onValueChange = { chatInput = it.take(500) },
                placeholder = { Text("Message…") },
                maxLines = 3,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    if (chatInput.isNotBlank()) {
                        vm.sendChat(chatInput)
                        chatInput = ""
                    }
                },
                enabled = chatInput.isNotBlank(),
            ) {
                Text("Send")
            }
        }
    }
}

@Composable
private fun ChatBubble(m: ChatMsg) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start,
    ) {
        Surface(
            color = if (m.mine) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(12.dp),
        ) {
            Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                if (!m.mine) {
                    Text(
                        text = m.name,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = m.text,
                    color = if (m.mine) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                )
            }
        }
    }
}
