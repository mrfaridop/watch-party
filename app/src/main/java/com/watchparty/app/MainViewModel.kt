package com.watchparty.app

import android.app.Application
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

sealed interface Screen {
    object Home : Screen
    data class Room(val code: String, val name: String) : Screen
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("watchparty", 0)

    private val _screen = MutableStateFlow<Screen>(Screen.Home)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMsg>>(emptyList())
    val messages: StateFlow<List<ChatMsg>> = _messages.asStateFlow()

    private val _connection = MutableStateFlow("Offline")
    val connection: StateFlow<String> = _connection.asStateFlow()

    /** Number of live broker/transport links (raw + WebSocket). */
    private val _links = MutableStateFlow(0)
    val links: StateFlow<Int> = _links.asStateFlow()

    private val _currentVideoId = MutableStateFlow("")
    val currentVideoId: StateFlow<String> = _currentVideoId.asStateFlow()

    /** Shared watch queue — videos added by either phone play one after another. */
    private val _videoQueue = MutableStateFlow(emptyList<String>())
    val videoQueue: StateFlow<List<String>> = _videoQueue.asStateFlow()

    /** Previously played videos in this room for the Previous button. */
    private val _videoHistory = MutableStateFlow(emptyList<String>())
    val videoHistory: StateFlow<List<String>> = _videoHistory.asStateFlow()

    val playerCmd = MutableSharedFlow<PlayerCmd>(extraBufferCapacity = 64)
    val peerJoined = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val reactions = MutableSharedFlow<ReactionEvent>(extraBufferCapacity = 32)

    private var client: RoomClient? = null

    // Per-launch identity. Deliberately NOT persisted: if two copies of the app
    // run on one phone (app cloner / dual-app) they must not share an id, or
    // every message from one copy is dropped as "from myself". A fresh id per
    // launch also avoids stale MQTT session takeovers after a crash.
    val clientId: String = UUID.randomUUID().toString()

    // Persistent device ID (like DuoCall). Uses the real Android ID
    // (Settings.Secure.ANDROID_ID) so it's the same across reinstalls on the
    // same device — no permissions needed. Shown on the home screen so a friend
    // can join by entering this ID instead of a room code.
    private val deviceIdKey = "deviceId"
    private val _deviceId: String = {
        val stored = prefs.getString(deviceIdKey, null)
        if (stored != null && stored.isNotBlank()) stored
        else {
            val androidId = Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID)
            val id = if (androidId != null && androidId.isNotBlank() && androidId != "0000000000000000") {
                androidId.uppercase()
            } else {
                (1..8).map { "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".random() }.joinToString("")
            }
            prefs.edit().putString(deviceIdKey, id).apply()
            id
        }
    }()
    val deviceId: String = _deviceId

    // De-duplicate chat by stable message id so retained catch-up + live copies
    // never show the same message twice.
    private val msgSeen = HashSet<String>()

    private fun addMessage(msg: ChatMsg) {
        synchronized(msgSeen) {
            if (msgSeen.size > 1000) msgSeen.clear()
            if (!msgSeen.add(msg.id)) return
        }
        _messages.value = (_messages.value + msg).takeLast(300)
    }

    var savedName: String
        get() = prefs.getString("name", "") ?: ""
        set(value) {
            prefs.edit().putString("name", value).apply()
        }

    fun createRoom(name: String): String {
        val code = generateCode()
        joinRoom(code, name)
        return code
    }

    fun joinRoom(code: String, name: String) {
        val cleanCode = code.trim().uppercase()
        val cleanName = name.trim().ifBlank { "Guest" }
        savedName = cleanName

        stopClient()
        synchronized(msgSeen) { msgSeen.clear() }
        lastSysAtByText.clear()
        _messages.value = emptyList()
        _peers.value = emptyList()
        _currentVideoId.value = ""
        _videoQueue.value = emptyList()
        _videoHistory.value = emptyList()
        _connection.value = "Connecting…"
        _links.value = 0

        val c = RoomClient(
            roomCode = cleanCode,
            clientId = clientId,
            displayName = cleanName,
            onPeers = { _peers.value = it },
            onChat = { msg -> addMessage(msg) },
            onPlayer = { cmd ->
                var out = cmd
                when (cmd) {
                    is PlayerCmd.Load -> switchCurrentVideo(cmd.videoId)
                    is PlayerCmd.Previous -> switchCurrentVideo(cmd.videoId, recordHistory = false)
                    is PlayerCmd.Next -> switchCurrentVideo(cmd.videoId)
                    is PlayerCmd.Sync -> {
                        val changed = cmd.videoId.isNotBlank() &&
                            cmd.videoId != _currentVideoId.value
                        if (changed) {
                            switchCurrentVideo(cmd.videoId)
                            out = cmd.copy(newVideo = true)
                        }
                    }
                    else -> Unit
                }
                playerCmd.tryEmit(out)
            },
            onStatus = { _connection.value = it },
            onPeerJoined = { peerJoined.tryEmit(it) },
            onLinks = { _links.value = it },
            onQueue = { _videoQueue.value = it },
            onReaction = { reactions.tryEmit(it) },
        )
        client = c
        c.start()

        _screen.value = Screen.Room(cleanCode, cleanName)
    }

    /** Join using a friend's device ID (treated as the room code). */
    fun joinByDeviceId(deviceId: String, name: String) {
        val cleanCode = deviceId.trim().uppercase().filter { it.isLetterOrDigit() }
        if (cleanCode.isNotBlank()) joinRoom(cleanCode, name)
    }

    fun leaveRoom() {
        stopClient()
        synchronized(msgSeen) { msgSeen.clear() }
        lastSysAtByText.clear()
        _screen.value = Screen.Home
        _peers.value = emptyList()
        _messages.value = emptyList()
        _currentVideoId.value = ""
        _videoQueue.value = emptyList()
        _videoHistory.value = emptyList()
        _connection.value = "Offline"
        _links.value = 0
    }

    fun sendChat(text: String) {
        if (text.isNotBlank()) client?.sendChat(text)
    }

    fun sendReaction(emoji: String) {
        if (emoji.isNotBlank()) client?.sendReaction(emoji)
    }

    private val lastSysAtByText = HashMap<String, Long>()

    /** Local-only system message (Teleparty-style "started playing / jumped to").
     *  Not sent over MQTT; each phone adds it when it processes a peer command
     *  or a local action, so both sides see the same timeline. */
    fun addSystemMessage(text: String) {
        val now = System.currentTimeMillis()
        val prev = lastSysAtByText[text] ?: 0L
        if (now - prev < 6_000L) return
        if (lastSysAtByText.size > 50) lastSysAtByText.clear()
        lastSysAtByText[text] = now
        val msg = ChatMsg(
            id = "sys-${System.nanoTime()}",
            name = "System",
            text = text,
            ts = now,
            mine = false,
        )
        addMessage(msg)
    }

    private fun switchCurrentVideo(videoId: String, recordHistory: Boolean = true) {
        if (videoId.isBlank()) return
        val prev = _currentVideoId.value
        if (recordHistory && prev.isNotBlank() && prev != videoId) {
            _videoHistory.value = (_videoHistory.value + prev).takeLast(30)
        }
        _currentVideoId.value = videoId
    }

    fun loadVideo(videoId: String) {
        if (videoId.isBlank()) return
        switchCurrentVideo(videoId)
        client?.sendLoad(videoId)
    }

    /** Add a video to the shared watch queue and sync it to peers. */
    fun addToQueue(videoId: String) {
        if (videoId.isBlank()) return
        val updated = (_videoQueue.value + videoId).distinct()
        _videoQueue.value = updated
        client?.sendQueue(updated)
    }

    /** Remove a video from the shared watch queue and sync it to peers. */
    fun removeFromQueue(videoId: String) {
        val updated = _videoQueue.value.filterNot { it == videoId }
        _videoQueue.value = updated
        client?.sendQueue(updated)
    }

    /** Poll the next video from the queue (returns null if empty) and sync. */
    fun pollNextVideo(): String? {
        val current = _videoQueue.value
        if (current.isEmpty()) return null
        val next = current.first()
        val remaining = current.drop(1)
        _videoQueue.value = remaining
        client?.sendQueue(remaining)
        return next
    }

    /** Advance to the next queued video and notify peers. */
    fun playNextFromQueue(): String? {
        val next = pollNextVideo() ?: return null
        switchCurrentVideo(next)
        client?.sendNext(next)
        return next
    }

    /** Go back to the previous video in room history and notify peers. */
    fun playPreviousFromHistory(): String? {
        val hist = _videoHistory.value
        if (hist.isEmpty()) return null
        val prev = hist.last()
        val cur = _currentVideoId.value
        _videoHistory.value = hist.dropLast(1)
        if (cur.isNotBlank() && cur != prev) {
            val updatedQueue = (listOf(cur) + _videoQueue.value).distinct()
            _videoQueue.value = updatedQueue
            client?.sendQueue(updatedQueue)
        }
        _currentVideoId.value = prev
        client?.sendPrevious(prev)
        return prev
    }

    fun sendPlay(t: Double) {
        client?.sendPlay(t)
    }

    fun sendPause(t: Double) {
        client?.sendPause(t)
    }

    fun sendSeek(t: Double) {
        client?.sendSeek(t)
    }

    /** Previous video in queue */
    fun sendPrevious(videoId: String) {
        client?.sendPrevious(videoId)
    }

    /** Next video in queue */
    fun sendNext(videoId: String) {
        client?.sendNext(videoId)
    }

    fun sendState(videoId: String, t: Double, playing: Boolean) {
        client?.sendState(videoId, t, playing)
    }

    fun sendSync(videoId: String, t: Double, playing: Boolean) {
        client?.sendSync(videoId, t, playing)
    }

    /** Ask the peer to resend the video/position (used by a follower that has none). */
    fun requestState() {
        client?.requestState()
    }

    /** Called when the app returns to the foreground: re-pull retained state/chat. */
    fun refresh() {
        client?.refresh()
    }

    private fun stopClient() {
        client?.stop()
        client = null
    }

    override fun onCleared() {
        stopClient()
        super.onCleared()
    }

    private fun generateCode(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..6).map { alphabet.random() }.joinToString("")
    }
}
