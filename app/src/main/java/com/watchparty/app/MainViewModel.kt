package com.watchparty.app

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.UUID

sealed interface Screen {
    object Home : Screen
    data class Room(val code: String, val name: String, val title: String = "Watch Party") : Screen
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("watchparty", 0)

    private val _screen = MutableStateFlow<Screen>(Screen.Home)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    private val _activeRoom = MutableStateFlow<Screen.Room?>(null)
    val activeRoom: StateFlow<Screen.Room?> = _activeRoom.asStateFlow()

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMsg>>(emptyList())
    val messages: StateFlow<List<ChatMsg>> = _messages.asStateFlow()

    private val _connection = MutableStateFlow("Offline")
    val connection: StateFlow<String> = _connection.asStateFlow()

    private val _currentVideoId = MutableStateFlow("")
    val currentVideoId: StateFlow<String> = _currentVideoId.asStateFlow()

    /** Shared watch queue — videos added by either phone play one after another. */
    private val _videoQueue = MutableStateFlow(emptyList<String>())
    val videoQueue: StateFlow<List<String>> = _videoQueue.asStateFlow()

    /** Previously played videos in this room for the Previous button. */
    private val _videoHistory = MutableStateFlow(emptyList<String>())
    val videoHistory: StateFlow<List<String>> = _videoHistory.asStateFlow()

    /** Cached human-readable YouTube titles keyed by 11-char videoId. */
    private val _videoTitles = MutableStateFlow<Map<String, String>>(emptyMap())
    val videoTitles: StateFlow<Map<String, String>> = _videoTitles.asStateFlow()

    /** Synced music volume (0.0..1.0) shared between both devices in the room. */
    private val _musicVolume = MutableStateFlow(1.0f)
    val musicVolume: StateFlow<Float> = _musicVolume.asStateFlow()

    val playerCmd = MutableSharedFlow<PlayerCmd>(extraBufferCapacity = 64)
    val peerJoined = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val reactions = MutableSharedFlow<ReactionEvent>(extraBufferCapacity = 32)
    val voiceSignals = MutableSharedFlow<VoiceSignal>(extraBufferCapacity = 64)

    private val googleSync = GoogleSyncManager(app.applicationContext)
    val googleAccount: StateFlow<GoogleAccountState> = googleSync.account
    val savedFriends: StateFlow<List<SavedFriendPair>> = googleSync.friends

    private var client: RoomClient? = null
    private var nameSyncJob: Job? = null
    private val titleInFlight = Collections.synchronizedSet(HashSet<String>())

    // Per-launch identity so dual-app / cloned installs never collide.
    val clientId: String = UUID.randomUUID().toString()

    private val msgSeen = HashSet<String>()

    private fun addMessage(msg: ChatMsg) {
        addMessages(listOf(msg))
    }

    private fun addMessages(batch: List<ChatMsg>) {
        if (batch.isEmpty()) return
        val fresh = ArrayList<ChatMsg>(batch.size)
        synchronized(msgSeen) {
            if (msgSeen.size > 1000) msgSeen.clear()
            for (msg in batch) {
                if (msgSeen.add(msg.id)) fresh.add(msg)
            }
        }
        if (fresh.isEmpty()) return
        _messages.value = (_messages.value + fresh).takeLast(300)
    }

    var savedName: String
        get() = prefs.getString("name", "") ?: ""
        set(value) {
            prefs.edit().putString("name", value).apply()
        }

    /** Immediately saves edited display name locally and syncs to Firestore (debounced). */
    fun updateDisplayName(raw: String) {
        val clean = raw.take(24)
        savedName = clean
        nameSyncJob?.cancel()
        val trimmed = clean.trim()
        if (trimmed.isNotBlank()) {
            nameSyncJob = viewModelScope.launch {
                delay(1_200L)
                googleSync.updateProfileDisplayName(trimmed)
            }
        }
    }

    fun cacheVideoTitle(videoId: String, title: String) {
        val clean = title.trim().take(120)
        if (videoId.isBlank() || clean.isBlank()) return
        if (_videoTitles.value[videoId] == clean) return
        _videoTitles.value = _videoTitles.value + (videoId to clean)
    }

    fun displayTitle(videoId: String): String =
        _videoTitles.value[videoId]?.takeIf { it.isNotBlank() } ?: videoId

    fun resolveVideoTitle(videoId: String) {
        if (videoId.length != 11) return
        if (_videoTitles.value.containsKey(videoId)) return
        YoutubeResolver.getCachedTitle(videoId)?.let {
            cacheVideoTitle(videoId, it)
            return
        }
        if (!titleInFlight.add(videoId)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val title = YoutubeResolver.fetchVideoTitle(videoId)
                if (!title.isNullOrBlank()) {
                    cacheVideoTitle(videoId, title)
                }
            } finally {
                titleInFlight.remove(videoId)
            }
        }
    }

    fun joinRoom(
        code: String,
        name: String,
        memberEmails: List<String>,
        title: String = "Watch Party",
    ) {
        val firestore = googleSync.firestore
        val firebaseAuth = googleSync.firebaseAuth
        if (firestore == null || firebaseAuth == null) return

        val cleanCode = code.trim().uppercase()
        val cleanName = name.trim().ifBlank { "Guest" }
        savedName = cleanName
        googleSync.updateProfileDisplayName(cleanName)

        val existing = _activeRoom.value
        if (existing != null && existing.code == cleanCode && client != null) {
            val reopened = existing.copy(name = cleanName, title = title.ifBlank { existing.title })
            _activeRoom.value = reopened
            _screen.value = reopened
            return
        }

        stopClient()
        synchronized(msgSeen) { msgSeen.clear() }
        lastSysAtByText.clear()
        _messages.value = emptyList()
        _peers.value = emptyList()
        _currentVideoId.value = ""
        _videoQueue.value = emptyList()
        _videoHistory.value = emptyList()
        _musicVolume.value = 1.0f
        _connection.value = "Connecting…"

        val c = RoomClient(
            firestore = firestore,
            auth = firebaseAuth,
            roomCode = cleanCode,
            memberEmails = memberEmails,
            clientId = clientId,
            displayName = cleanName,
            onPeers = { _peers.value = it },
            onChat = { batch -> addMessages(batch) },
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
            onQueue = { queue ->
                _videoQueue.value = queue
                queue.take(12).forEach { resolveVideoTitle(it) }
            },
            onReaction = { reactions.tryEmit(it) },
            onChatCleared = { clearedAt ->
                synchronized(msgSeen) { msgSeen.clear() }
                _messages.value = _messages.value.filter { it.ts > clearedAt }
            },
            onVoiceSignal = { sig -> voiceSignals.tryEmit(sig) },
            onMusicVolume = { vol -> _musicVolume.value = vol.coerceIn(0f, 1f) },
        )
        client = c
        c.start()

        val room = Screen.Room(cleanCode, cleanName, title.ifBlank { "Watch Party" })
        _activeRoom.value = room
        _screen.value = room
    }

    fun signInWithGoogle(activity: Activity, onSignedInName: (String) -> Unit = {}) {
        googleSync.signInWithGoogle(activity) { googleName ->
            if (savedName.isBlank()) {
                savedName = googleName
            }
            onSignedInName(googleName)
        }
    }

    fun signOutGoogle(activity: Activity? = null) {
        if (_activeRoom.value != null) {
            leaveRoom()
        }
        googleSync.signOut(activity)
    }

    fun addGoogleFriend(email: String, label: String = "", onDone: (String?) -> Unit = {}) {
        googleSync.addFriend(email, label, onDone)
    }

    fun removeGoogleFriend(friendId: String) {
        googleSync.removeFriend(friendId)
    }

    fun clearGoogleError() {
        googleSync.clearError()
    }

    /** 1-tap sync room for two devices signed into the same Google account. */
    fun joinGoogleSelfRoom(name: String) {
        val acc = googleAccount.value
        if (!acc.signedIn || acc.selfRoomCode.isBlank() || acc.email.isBlank()) return
        val effectiveName = name.trim().ifBlank { acc.displayName.ifBlank { "Guest" } }
        joinRoom(
            code = acc.selfRoomCode,
            name = effectiveName,
            memberEmails = listOf(acc.email),
            title = "Watch Party",
        )
    }

    /** 1-tap shared private room for two friends signed into their own Google accounts. */
    fun joinGoogleFriendRoom(friend: SavedFriendPair, name: String) {
        val acc = googleAccount.value
        if (!acc.signedIn || acc.email.isBlank()) return
        val effectiveName = name.trim().ifBlank { acc.displayName.ifBlank { "Guest" } }
        val members = listOf(acc.email, friend.friendEmail).sorted()
        joinRoom(
            code = friend.roomCode,
            name = effectiveName,
            memberEmails = members,
            title = friend.friendLabel.ifBlank { "Watch Party" },
        )
    }

    /** Minimizes the room back to Home while keeping ExoPlayer & Firestore sync alive. */
    fun minimizeRoom() {
        if (_activeRoom.value != null) {
            _screen.value = Screen.Home
        }
    }

    /** Returns immediately to the minimized active room without interrupting playback. */
    fun reopenRoom() {
        _activeRoom.value?.let { _screen.value = it }
    }

    fun leaveRoom() {
        stopClient()
        synchronized(msgSeen) { msgSeen.clear() }
        lastSysAtByText.clear()
        _activeRoom.value = null
        _screen.value = Screen.Home
        _peers.value = emptyList()
        _messages.value = emptyList()
        _currentVideoId.value = ""
        _videoQueue.value = emptyList()
        _videoHistory.value = emptyList()
        _connection.value = "Offline"
    }

    fun retryConnection() {
        client?.retryConnect()
    }

    fun clearChat() {
        client?.clearChat()
    }

    fun sendChat(text: String) {
        if (text.isNotBlank()) client?.sendChat(text)
    }

    fun sendReaction(emoji: String) {
        if (emoji.isNotBlank()) client?.sendReaction(emoji)
    }

    fun setVoiceActive(active: Boolean) {
        client?.setVoiceActive(active)
    }

    fun sendVoiceSignal(
        targetClientId: String,
        sessionId: String,
        type: String,
        sdp: String = "",
        candidates: List<String> = emptyList(),
    ) {
        client?.sendVoiceSignal(
            targetClientId = targetClientId,
            sessionId = sessionId,
            type = type,
            sdp = sdp,
            candidates = candidates,
        )
    }

    fun clearVoiceSignals() {
        client?.clearMyVoiceSignals()
    }

    private val lastSysAtByText = HashMap<String, Long>()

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

    /** Posts a system message with the real human-readable song title instead of raw 11-char IDs. */
    fun addVideoSystemMessage(videoId: String, prefix: String) {
        if (videoId.isBlank()) return
        val cached = _videoTitles.value[videoId]?.takeIf { it.isNotBlank() }
            ?: YoutubeResolver.getCachedTitle(videoId)?.takeIf { it.isNotBlank() }?.also {
                cacheVideoTitle(videoId, it)
            }
        if (cached != null) {
            addSystemMessage("$prefix: $cached")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val fetched = YoutubeResolver.fetchVideoTitle(videoId)?.takeIf { it.isNotBlank() }
            withContext(Dispatchers.Main) {
                if (fetched != null) {
                    cacheVideoTitle(videoId, fetched)
                    addSystemMessage("$prefix: $fetched")
                } else {
                    addSystemMessage(prefix)
                }
            }
        }
    }

    private fun switchCurrentVideo(videoId: String, recordHistory: Boolean = true) {
        if (videoId.isBlank()) return
        val prev = _currentVideoId.value
        if (recordHistory && prev.isNotBlank() && prev != videoId) {
            _videoHistory.value = (_videoHistory.value + prev).takeLast(30)
        }
        _currentVideoId.value = videoId
        resolveVideoTitle(videoId)
    }

    fun loadVideo(videoId: String) {
        if (videoId.isBlank()) return
        switchCurrentVideo(videoId)
        client?.sendLoad(videoId)
    }

    fun addToQueue(videoId: String) {
        if (videoId.isBlank()) return
        val updated = (_videoQueue.value + videoId).distinct().take(50)
        _videoQueue.value = updated
        resolveVideoTitle(videoId)
        client?.sendQueue(updated)
    }

    fun addManyToQueue(videoIds: List<String>, replaceExisting: Boolean = false) {
        val current = _currentVideoId.value
        val valid = videoIds.filter { it.length == 11 && it != current }
        if (valid.isEmpty()) return
        val merged = if (replaceExisting) valid else (_videoQueue.value + valid)
        val updated = merged.distinct().take(50)
        _videoQueue.value = updated
        updated.take(12).forEach { resolveVideoTitle(it) }
        client?.sendQueue(updated)
    }

    /**
     * Resolves a YouTube playlist or Mix link, starts playing the first/seed video
     * immediately, and pushes the rest of the playlist into the shared room queue.
     */
    fun loadPlaylist(
        playlistId: String,
        seedVideoId: String?,
        onPlayVideo: (String) -> Unit,
    ) {
        if (!seedVideoId.isNullOrBlank() && seedVideoId.length == 11) {
            loadVideo(seedVideoId)
            onPlayVideo(seedVideoId)
            addSystemMessage("Playlist load ho rahi hai…")
        } else {
            addSystemMessage("Playlist load ho rahi hai…")
        }

        viewModelScope.launch(Dispatchers.IO) {
            val result = YoutubeResolver.fetchPlaylist(
                playlistId = playlistId,
                seedVideoId = seedVideoId,
                maxVideos = 30,
            )
            withContext(Dispatchers.Main) {
                if (result.items.isEmpty()) {
                    if (seedVideoId.isNullOrBlank()) {
                        addSystemMessage("Playlist load nahi ho payi (private ya invalid link)")
                    }
                    return@withContext
                }
                result.items.forEach { item ->
                    if (!item.title.isNullOrBlank()) {
                        cacheVideoTitle(item.videoId, item.title)
                    }
                }
                val firstId = result.items.first().videoId
                val restIds = result.items.drop(1).map { it.videoId }
                if (seedVideoId.isNullOrBlank() || firstId != seedVideoId) {
                    loadVideo(firstId)
                    onPlayVideo(firstId)
                }
                if (restIds.isNotEmpty()) {
                    addManyToQueue(restIds, replaceExisting = true)
                }
                val label = result.title?.takeIf { it.isNotBlank() } ?: "YouTube Playlist"
                val count = result.items.size
                addSystemMessage("Playlist loaded: $label ($count songs)")
            }
        }
    }

    /** Resolves a YouTube playlist/Mix and appends its songs to the shared room queue. */
    fun addPlaylistToQueue(playlistId: String, seedVideoId: String?) {
        addSystemMessage("Playlist queue me add ho rahi hai…")
        viewModelScope.launch(Dispatchers.IO) {
            val result = YoutubeResolver.fetchPlaylist(
                playlistId = playlistId,
                seedVideoId = seedVideoId,
                maxVideos = 30,
            )
            withContext(Dispatchers.Main) {
                if (result.items.isEmpty()) {
                    addSystemMessage("Playlist queue me add nahi ho payi")
                    return@withContext
                }
                result.items.forEach { item ->
                    if (!item.title.isNullOrBlank()) {
                        cacheVideoTitle(item.videoId, item.title)
                    }
                }
                val ids = result.items.map { it.videoId }
                addManyToQueue(ids, replaceExisting = false)
                val label = result.title?.takeIf { it.isNotBlank() } ?: "YouTube Playlist"
                addSystemMessage("Added to queue: $label (${ids.size} songs)")
            }
        }
    }

    fun removeFromQueue(videoId: String) {
        val updated = _videoQueue.value.filterNot { it == videoId }
        _videoQueue.value = updated
        client?.sendQueue(updated)
    }

    fun pollNextVideo(): String? {
        val current = _videoQueue.value
        if (current.isEmpty()) return null
        val next = current.first()
        val remaining = current.drop(1)
        _videoQueue.value = remaining
        client?.sendQueue(remaining)
        return next
    }

    fun playNextFromQueue(): String? {
        val next = pollNextVideo() ?: return null
        switchCurrentVideo(next)
        client?.sendNext(next)
        return next
    }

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
        resolveVideoTitle(prev)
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

    fun sendState(videoId: String, t: Double, playing: Boolean) {
        client?.sendState(videoId, t, playing)
    }

    fun sendSync(videoId: String, t: Double, playing: Boolean) {
        client?.sendSync(videoId, t, playing)
    }

    fun sendMusicVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _musicVolume.value = clamped
        client?.sendMusicVolume(clamped)
    }

    fun refresh() {
        client?.refresh()
    }

    private fun stopClient() {
        client?.stop()
        client = null
    }

    override fun onCleared() {
        nameSyncJob?.cancel()
        stopClient()
        googleSync.close()
        super.onCleared()
    }
}
